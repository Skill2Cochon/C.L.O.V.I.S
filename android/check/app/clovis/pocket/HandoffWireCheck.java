package app.clovis.pocket;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Banc PC (java pur, n° 26 du cahier notes internes § 9) de {@link HandoffWire} : clé dérivée, signature
 * de requête, preuve, signature de réponse, empreinte du manifeste, lecture de la réponse d'`open`, tous égaux aux
 * vecteurs du contrat tests/fixtures/handoff_contract.json (lu, jamais écrit ; valeurs FACTICES).
 * Usage : HandoffWireCheck &lt;dossier des fixtures&gt;. Sortie 0 = tout est bon.
 */
public final class HandoffWireCheck {
    private static int failures;
    private static int cases;
    private static final String SHA = "8edc3c5effd16dacdb4cc427d9b2fb527fc7d53bc95d53c5433573bc3cf91590";
    private static final String SESSION = "0123456789abcdef0123456789abcdef";

    public static void main(String[] args) throws Exception {
        Path file = Paths.get(args[0], "handoff_contract.json");
        Map<?, ?> c = (Map<?, ?>) BridgeJson.parse(Files.readAllBytes(file));
        expect("contrat lu, version 1", Long.valueOf(1).equals(c.get("version")));

        String bridgeSecret = (String) c.get("secret");
        String pairKey = (String) c.get("pair_key");
        String key = HandoffWire.deriveKey(bridgeSecret);
        expect("clé dérivée = contrat", key.equals(c.get("derived_key")));
        expect("clé dérivée : 64 hex minuscules", key.matches("[0-9a-f]{64}"));
        expect("valeur mal formée refusée sans être citée", refusesSecret("trop-court") && refusesSecret("") && refusesSecret(null));
        expect("autre valeur = autre clé", !HandoffWire.deriveKey(bridgeSecret.replace('F', 'G')).equals(key));

        String nonce = (String) c.get("nonce");
        long time = Long.parseLong((String) c.get("time_ms"));
        expect("preuve = contrat", HandoffWire.proof(pairKey, nonce).equals(c.get("proof")));
        expect("preuve : nonce mal formé refusé", throwsProof(pairKey, "xyz") && throwsProof(pairKey, nonce.toUpperCase()));

        Map<?, ?> rj = (Map<?, ?>) c.get("request_json");
        byte[] bodyJson = ((String) rj.get("body")).getBytes(StandardCharsets.UTF_8);
        expect("corps JSON : sha256 = contrat", BridgeAuth.sha256Hex(bodyJson).equals(rj.get("body_sha256")));
        Map<String, String> h = HandoffWire.requestHeaders(key, pairKey, (String) rj.get("method"), (String) rj.get("path"),
                time, nonce, bodyJson);
        expect("requête JSON : sig = contrat", rj.get("sig").equals(h.get("X-Handoff-Sig")));
        expect("requête JSON : time, nonce, preuve", c.get("time_ms").equals(h.get("X-Handoff-Time"))
                && nonce.equals(h.get("X-Handoff-Nonce")) && c.get("proof").equals(h.get("X-Handoff-Proof")));
        expect("requête : quatre en-têtes, dans l'ordre time, nonce, sig, proof",
                new ArrayList<>(h.keySet()).equals(Arrays.asList("X-Handoff-Time", "X-Handoff-Nonce", "X-Handoff-Sig",
                        "X-Handoff-Proof")));

        Map<?, ?> rb = (Map<?, ?>) c.get("request_binary");
        byte[] bodyBin = hex((String) rb.get("body_hex"));
        expect("corps binaire : sha256 = contrat", BridgeAuth.sha256Hex(bodyBin).equals(rb.get("body_sha256")));
        expect("requête binaire : sig = contrat", HandoffWire.requestHeaders(key, pairKey, "POST", (String) rb.get("path"),
                time, nonce, bodyBin).get("X-Handoff-Sig").equals(rb.get("sig")));
        expect("requête : corps modifié = autre sig", !HandoffWire.requestSig(key, "POST", (String) rj.get("path"), time, nonce,
                "{}".getBytes(StandardCharsets.UTF_8)).equals(rj.get("sig")));

        Map<?, ?> bridgeReq = (Map<?, ?>) ((Map<?, ?>) c.get("bridge_signatures_to_reject")).get("request");
        expect("signature de requête du pont != handoff-req",
                !bridgeReq.get("sig").equals(h.get("X-Handoff-Sig")) && !HandoffWire.requestSig(key, "POST",
                        (String) bridgeReq.get("path"), time, nonce, bodyJson).equals(bridgeReq.get("sig")));
        expect("requête : méthode GET refusée", throwsRequest(key, "GET", "/api/handoff/open", time, nonce));
        expect("requête : chemin avec query refusé", throwsRequest(key, "POST", "/api/handoff/open?a=1", time, nonce));
        expect("requête : chemin hors /api/handoff/ refusé", throwsRequest(key, "POST", "/v1/hello", time, nonce)
                && throwsRequest(key, "POST", "/api/handoff/", time, nonce) && throwsRequest(key, "POST", null, time, nonce));
        expect("requête : nonce mal formé refusé", throwsRequest(key, "POST", "/api/handoff/open", time, "abc")
                && throwsRequest(key, "POST", "/api/handoff/open", time, nonce.toUpperCase())
                && throwsRequest(key, "POST", "/api/handoff/open", time, null));
        expect("requête : date négative refusée", throwsRequest(key, "POST", "/api/handoff/open", -1, nonce));

        // réponses
        Map<?, ?> pj = (Map<?, ?>) c.get("response_json");
        byte[] respJson = ((String) pj.get("body")).getBytes(StandardCharsets.UTF_8);
        String rn = (String) pj.get("nonce");
        String rpath = (String) pj.get("path");
        int rstatus = ((Number) pj.get("status")).intValue();
        String rsig = (String) pj.get("sig");
        expect("réponse JSON (409) signée : acceptée", HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson, rsig));
        Map<?, ?> pb = (Map<?, ?>) c.get("response_binary");
        expect("réponse binaire signée : acceptée", HandoffWire.verifyResponse(key, (String) pb.get("path"),
                (String) pb.get("nonce"), ((Number) pb.get("status")).intValue(), hex((String) pb.get("body_hex")),
                (String) pb.get("sig")));
        expect("réponse : corps changé d'un octet refusé", !HandoffWire.verifyResponse(key, rpath, rn, rstatus,
                "{\"error\":\"occupe \"}".getBytes(StandardCharsets.UTF_8), rsig));
        expect("réponse : statut changé refusé", !HandoffWire.verifyResponse(key, rpath, rn, 200, respJson, rsig));
        expect("réponse : nonce d'une autre requête refusé", !HandoffWire.verifyResponse(key, rpath, nonce, rstatus, respJson, rsig));
        expect("réponse : chemin changé refusé", !HandoffWire.verifyResponse(key, "/api/handoff/chunk", rn, rstatus, respJson, rsig));
        expect("réponse : autre clé refusée", !HandoffWire.verifyResponse(HandoffWire.deriveKey(pairKey), rpath, rn, rstatus,
                respJson, rsig));
        expect("réponse non signée (null, vide) refusée", !HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson, null)
                && !HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson, ""));
        expect("réponse : signature tronquée, majuscule ou non hexadécimale refusée",
                !HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson, rsig.substring(1))
                        && !HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson, rsig.toUpperCase())
                        && !HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson, rsig.substring(0, 63) + "g")
                        && !HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson, rsig + "0"));
        expect("réponse : un seul caractère faux refusé", !HandoffWire.verifyResponse(key, rpath, rn, rstatus, respJson,
                (rsig.charAt(0) == '0' ? "1" : "0") + rsig.substring(1)));
        Map<?, ?> bridgeResp = (Map<?, ?>) ((Map<?, ?>) c.get("bridge_signatures_to_reject")).get("response");
        expect("réponse signée avec la formule du pont refusée", !HandoffWire.verifyResponse(key,
                (String) bridgeResp.get("path"), (String) bridgeResp.get("nonce"), ((Number) bridgeResp.get("status")).intValue(),
                ((String) bridgeResp.get("body")).getBytes(StandardCharsets.UTF_8), (String) bridgeResp.get("sig")));
        expect("réponse : signature d'une REQUÊTE refusée comme réponse", !HandoffWire.verifyResponse(key, rpath, rn, rstatus,
                respJson, HandoffWire.requestSig(key, "POST", rpath, time, rn, respJson)));
        expect("réponse : clé ou champs null refusés sans exception", !HandoffWire.verifyResponse(null, rpath, rn, rstatus, respJson, rsig)
                && !HandoffWire.verifyResponse(key, null, rn, rstatus, respJson, rsig)
                && !HandoffWire.verifyResponse(key, rpath, null, rstatus, respJson, rsig)
                && !HandoffWire.verifyResponse(key, rpath, rn, rstatus, null, rsig));

        // manifeste
        Map<?, ?> m = (Map<?, ?>) c.get("manifest");
        List<HandoffWire.Entry> files = entries((List<?>) m.get("files"));
        expect("manifeste : JSON canonique = contrat", HandoffWire.canonicalJson(files).equals(m.get("canonical_json")));
        expect("manifeste : empreinte = contrat", HandoffWire.manifestSha(files).equals(m.get("manifest_sha256")));
        List<HandoffWire.Entry> shuffled = new ArrayList<>(files);
        Collections.reverse(shuffled);
        expect("manifeste : trié par nom, l'ordre d'entrée n'y change rien", HandoffWire.manifestSha(shuffled).equals(m.get("manifest_sha256")));
        expect("manifeste : liste vide = []", "[]".equals(HandoffWire.canonicalJson(new ArrayList<HandoffWire.Entry>())));
        expect("manifeste : un fichier de plus change l'empreinte", !HandoffWire.manifestSha(plus(files,
                new HandoffWire.Entry("notes.json", 0, SHA))).equals(m.get("manifest_sha256")));
        expect("manifeste : taille changée change l'empreinte", !HandoffWire.manifestSha(Arrays.asList(
                new HandoffWire.Entry("config.json", 5, SHA))).equals(HandoffWire.manifestSha(Arrays.asList(
                new HandoffWire.Entry("config.json", 4, SHA)))));
        for (String bad : new String[] {"../memory.json", "é.json", "Memory.json", "journal/x.jsonl", "a\"b", "", "bridge.json",
            "memory.json\n", "topo/tmp/x.part"}) {
            expect("manifeste : nom refusé « " + bad.replace("\n", "\\n") + " »", throwsManifest(new HandoffWire.Entry(bad, 1, SHA)));
        }
        expect("manifeste : empreinte majuscule, courte ou nulle refusée", throwsManifest(new HandoffWire.Entry("people.json", 1, SHA.toUpperCase()))
                && throwsManifest(new HandoffWire.Entry("people.json", 1, SHA.substring(1)))
                && throwsManifest(new HandoffWire.Entry("people.json", 1, null)));
        expect("manifeste : taille négative refusée", throwsManifest(new HandoffWire.Entry("people.json", -1, SHA)));
        expect("manifeste : doublon refusé", throwsManifest(new HandoffWire.Entry("people.json", 1, SHA),
                new HandoffWire.Entry("people.json", 2, SHA)));

        // échappement JSON = json.dumps(ensure_ascii=False) (vecteurs relevés sur Python)
        expect("jsonString : guillemet et barre", "\"a\\\"b\"".equals(HandoffWire.jsonString("a\"b"))
                && "\"a\\\\b\"".equals(HandoffWire.jsonString("a\\b")));
        expect("jsonString : \\n \\r \\t \\b \\f", "\"\\n\\r\\t\\b\\f\"".equals(HandoffWire.jsonString("\n\r\t\b\f")));
        expect("jsonString : autres contrôles en \\u00xx minuscules", "\"\\u0001\\u001f\"".equals(HandoffWire.jsonString("\u0001\u001f")));
        expect("jsonString : é, 0x7f, U+2028, emoji, barre oblique tels quels", ("\"é\u007f\u2028\uD83D\uDE00/\"")
                .equals(HandoffWire.jsonString("é\u007f\u2028\uD83D\uDE00/")));
        expect("jsonString : surrogat isolé refusé", throwsString("\uD800") && throwsString("a\uDC00b"));

        openCases(files);
        realOpenReply((Map<?, ?>) c.get("open_reply"));
        System.out.println(failures == 0 ? "HandoffWireCheck OK (" + cases + " cas)" : "HandoffWireCheck : " + failures + " échec(s) sur " + cases);
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ réponse d'open

    private static void openCases(List<HandoffWire.Entry> files) throws Exception {
        String good = open(SESSION, fileJson("config.json", "4", SHA) + "," + fileJson("people.json", "12", SHA), "3", "16", "copie");
        HandoffWire.OpenReply r = HandoffWire.parseOpen(bytes(good));
        expect("open : réponse valide lue", r.session.equals(SESSION) && r.files.size() == 2 && r.ignored == 3
                && r.total == 16 && "copie".equals(r.google) && "people.json".equals(r.files.get(1).name) && r.files.get(1).size == 12);
        expect("open : forme réelle du serveur (expires, clés dans l'ordre Python)", refusal(bytes(
                "{\"session\":\"" + SESSION + "\",\"expires\":600,\"files\":[" + fileJson("config.json", "4", SHA)
                        + "],\"ignored\":0,\"total\":4,\"google\":\"absent\"}")) == null);
        expect("open : liste vide, total 0, google colle", refusal(bytes(open(SESSION, "", "0", "0", "colle"))) == null);
        expect("open : session de 31 hex refusée", "session".equals(refusal(bytes(open(SESSION.substring(1), "", "0", "0", "copie")))));
        expect("open : session en majuscules refusée", "session".equals(refusal(bytes(open(SESSION.toUpperCase(), "", "0", "0", "copie")))));
        expect("open : session absente refusée", refusal(bytes("{\"files\":[],\"ignored\":0,\"total\":0,\"google\":\"copie\"}")) != null);
        expect("open : session non textuelle refusée", refusal(bytes("{\"session\":12,\"files\":[],\"ignored\":0,\"total\":0,\"google\":\"copie\"}")) != null);
        expect("open : doublon de nom refusé", "doublon".equals(refusal(bytes(open(SESSION, fileJson("people.json", "1", SHA) + ","
                + fileJson("people.json", "1", SHA), "0", "2", "copie")))));
        expect("open : taille négative refusée", "taille".equals(refusal(bytes(open(SESSION, fileJson("people.json", "-1", SHA), "0", "0", "copie")))));
        expect("open : taille décimale refusée", "taille".equals(refusal(bytes(open(SESSION, fileJson("people.json", "1.0", SHA), "0", "1", "copie")))));
        expect("open : taille en texte refusée", "taille".equals(refusal(bytes(open(SESSION, fileJson("people.json", "\"1\"", SHA), "0", "1", "copie")))));
        expect("open : taille booléenne refusée", "taille".equals(refusal(bytes(open(SESSION, fileJson("people.json", "true", SHA), "0", "1", "copie")))));
        expect("open : sha en majuscules refusé", "sha".equals(refusal(bytes(open(SESSION, fileJson("people.json", "1", SHA.toUpperCase()), "0", "1", "copie")))));
        expect("open : sha de 63 ou 65 caractères refusé", "sha".equals(refusal(bytes(open(SESSION, fileJson("people.json", "1", SHA.substring(1)), "0", "1", "copie"))))
                && "sha".equals(refusal(bytes(open(SESSION, fileJson("people.json", "1", SHA + "0"), "0", "1", "copie")))));
        expect("open : sha non textuel refusé", "sha".equals(refusal(bytes(open(SESSION, "{\"name\":\"people.json\",\"size\":1,\"sha256\":5}", "0", "1", "copie")))));
        expect("open : nom hors liste blanche refusé", "nom".equals(refusal(bytes(open(SESSION, fileJson("../people.json", "1", SHA), "0", "1", "copie"))))
                && "nom".equals(refusal(bytes(open(SESSION, fileJson("bridge.json", "1", SHA), "0", "1", "copie")))));
        expect("open : fichier à clé en trop ou en moins refusé", "fichier".equals(refusal(bytes(open(SESSION,
                "{\"name\":\"people.json\",\"size\":1,\"sha256\":\"" + SHA + "\",\"mode\":600}", "0", "1", "copie"))))
                && "fichier".equals(refusal(bytes(open(SESSION, "{\"name\":\"people.json\",\"size\":1}", "0", "1", "copie")))));
        expect("open : élément de files qui n'est pas un objet refusé", "fichier".equals(refusal(bytes(open(SESSION, "\"people.json\"", "0", "1", "copie")))));
        expect("open : files qui n'est pas une liste refusé", "files".equals(refusal(bytes("{\"session\":\"" + SESSION
                + "\",\"files\":{},\"ignored\":0,\"total\":0,\"google\":\"copie\"}"))));
        expect("open : ignored négatif ou décimal refusé", "ignored".equals(refusal(bytes(open(SESSION, "", "-1", "0", "copie"))))
                && "ignored".equals(refusal(bytes(open(SESSION, "", "1.5", "0", "copie")))));
        expect("open : total différent de la somme refusé", "total".equals(refusal(bytes(open(SESSION, fileJson("people.json", "5", SHA), "0", "6", "copie")))));
        expect("open : google inconnu, vide ou absent de la réponse refusé", "google".equals(refusal(bytes(open(SESSION, "", "0", "0", "oui"))))
                && "google".equals(refusal(bytes(open(SESSION, "", "0", "0", ""))))
                && "google".equals(refusal(bytes("{\"session\":\"" + SESSION + "\",\"files\":[],\"ignored\":0,\"total\":0}"))));
        expect("open : clé inconnue refusée", "cle".equals(refusal(bytes("{\"session\":\"" + SESSION
                + "\",\"files\":[],\"ignored\":0,\"total\":0,\"google\":\"copie\",\"extra\":1}"))));
        expect("open : expires négatif refusé", "expires".equals(refusal(bytes("{\"session\":\"" + SESSION
                + "\",\"expires\":-5,\"files\":[],\"ignored\":0,\"total\":0,\"google\":\"copie\"}"))));
        expect("open : clé JSON en double refusée", "json".equals(refusal(bytes("{\"session\":\"" + SESSION + "\",\"session\":\"" + SESSION
                + "\",\"files\":[],\"ignored\":0,\"total\":0,\"google\":\"copie\"}"))));
        expect("open : pas du JSON, tableau, UTF-8 invalide refusés", "json".equals(refusal(bytes("pas du json")))
                && "forme".equals(refusal(bytes("[]"))) && "json".equals(refusal(new byte[] {'{', (byte) 0xff, '}'}))
                && "json".equals(refusal(new byte[0])));

        // plafonds : 5 000 fichiers = accepté, 5 001 = refus ; 512 Mio = accepté, un octet de plus = refus
        expect("open : 5 000 fichiers acceptés", refusal(bytes(many(5000))) == null);
        expect("open : 5 001 fichiers refusés (plafond)", "plafond".equals(refusal(bytes(many(5001)))));
        long max = 512L * 1024 * 1024;
        expect("open : 512 Mio acceptés", refusal(bytes(open(SESSION, fileJson("topo/state.json", Long.toString(max), SHA), "0", Long.toString(max), "copie"))) == null);
        expect("open : 512 Mio + 1 octet refusés", refusal(bytes(open(SESSION, fileJson("topo/state.json", Long.toString(max + 1), SHA), "0",
                Long.toString(max + 1), "copie"))) != null);
        expect("open : total annoncé trop grand refusé même sans fichier", "total".equals(refusal(bytes(open(SESSION, "", "0", Long.toString(max + 1), "copie")))));
        expect("open : somme trop grande en deux fichiers refusée", "plafond".equals(refusal(bytes(open(SESSION, fileJson("topo/state.json",
                Long.toString(max), SHA) + "," + fileJson("people.json", "1", SHA), "0", Long.toString(max + 1), "copie")))));
        expect("open : entiers énormes refusés sans exception", refusal(bytes(open(SESSION, fileJson("people.json", "99999999999999999999999", SHA), "0",
                "1", "copie"))) != null && refusal(bytes(open(SESSION, "", "99999999999999999999999", "0", "copie"))) != null);
        expect("open : le message du refus ne cite pas le texte lu", refusalMessageClean());
        expect("open : les noms du manifeste du contrat sont tous valides", allValid(files));
    }

    /** Vecteur `open_reply` du contrat : le corps EXACT d'un vrai `open` du serveur Python (json.dumps, avec espaces). */
    private static void realOpenReply(Map<?, ?> vector) throws Exception {
        String text = (String) vector.get("body");
        HandoffWire.OpenReply r = HandoffWire.parseOpen(bytes(text));
        expect("open réel : lu par parseOpen (session du vecteur, google, ignorés)", r.session.equals(vector.get("session"))
                && "copie".equals(r.google) && r.ignored == 3 && r.files.size() == 5);
        expect("open réel : forme de json.dumps (séparateurs avec espace, expires, ordre des clés)",
                text.startsWith("{\"session\": \"" + r.session + "\", \"expires\": 600, \"files\": [{\"name\": ")
                        && text.contains("\"ignored\": 3, \"total\": ") && text.endsWith("\"google\": \"copie\"}"));
        expect("open réel : manifestSha de la liste lue = manifest_sha256 du contrat",
                HandoffWire.manifestSha(r.files).equals(vector.get("manifest_sha256")));
        java.util.Set<String> expected = new java.util.TreeSet<>(((Map<?, ?>) vector.get("files")).keySet().stream()
                .map(Object::toString).collect(java.util.stream.Collectors.toList()));
        expected.add("config.json");
        java.util.Set<String> seen = new java.util.TreeSet<>();
        for (HandoffWire.Entry e : r.files) {
            seen.add(e.name);
        }
        expect("open réel : les noms lus sont ceux des données factices (+ config.json)", seen.equals(expected));
        expect("open réel : tous les noms sont valides pour HandoffPlan", allValid(r.files));
    }

    // ------------------------------------------------------------------ aides

    private static String many(int count) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < count; i++) {
            items.append(i == 0 ? "" : ",").append(fileJson(String.format("journal/%04d-00-00.jsonl", i), "0", SHA));
        }
        return open(SESSION, items.toString(), "0", "0", "copie");
    }

    private static boolean refusalMessageClean() {
        try {
            HandoffWire.parseOpen(bytes(open(SESSION, fileJson("LISIBLE-NOM.json", "1", SHA), "0", "1", "copie")));
            return false;
        } catch (HandoffWire.Refused e) {
            return !e.getMessage().contains("LISIBLE") && "nom".equals(e.code);
        }
    }

    private static boolean allValid(List<HandoffWire.Entry> files) {
        for (HandoffWire.Entry e : files) {
            if (!HandoffPlan.validName(e.name)) {
                return false;
            }
        }
        return true;
    }

    private static String refusal(byte[] body) {
        try {
            HandoffWire.parseOpen(body);
            return null;
        } catch (HandoffWire.Refused e) {
            return e.code;
        }
    }

    private static String open(String session, String files, String ignored, String total, String google) {
        return "{\"session\":\"" + session + "\",\"files\":[" + files + "],\"ignored\":" + ignored + ",\"total\":" + total
                + ",\"google\":\"" + google + "\"}";
    }

    private static String fileJson(String name, String size, String sha) {
        return "{\"name\":\"" + name + "\",\"size\":" + size + ",\"sha256\":\"" + sha + "\"}";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static List<HandoffWire.Entry> entries(List<?> raw) {
        List<HandoffWire.Entry> out = new ArrayList<>();
        for (Object o : raw) {
            Map<?, ?> m = (Map<?, ?>) o;
            out.add(new HandoffWire.Entry((String) m.get("name"), ((Number) m.get("size")).longValue(), (String) m.get("sha256")));
        }
        return out;
    }

    private static List<HandoffWire.Entry> plus(List<HandoffWire.Entry> list, HandoffWire.Entry extra) {
        List<HandoffWire.Entry> out = new ArrayList<>(list);
        out.add(extra);
        return out;
    }

    private static byte[] hex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(text.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static boolean refusesSecret(String value) {
        try {
            HandoffWire.deriveKey(value);
            return false;
        } catch (IllegalArgumentException e) {
            return value == null || value.isEmpty() || !e.getMessage().contains(value);
        }
    }

    private static boolean throwsProof(String pairKey, String nonce) {
        try {
            HandoffWire.proof(pairKey, nonce);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static boolean throwsRequest(String key, String method, String path, long time, String nonce) {
        try {
            HandoffWire.requestSig(key, method, path, time, nonce, new byte[0]);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static boolean throwsManifest(HandoffWire.Entry... entries) {
        try {
            HandoffWire.canonicalJson(Arrays.asList(entries));
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static boolean throwsString(String text) {
        try {
            HandoffWire.jsonString(text);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        cases++;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
