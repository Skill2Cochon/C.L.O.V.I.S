package app.jarvis.pocket;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Passation des données, côté client (java pur, aucune classe Android ; cahier notes internes § 4.2
 * et § 4.4 ; contrat tests/fixtures/handoff_contract.json, qui fait foi pour les formules). Rien ne l'appelle encore.
 * Clé dérivée k = HMAC(secret du pont, "jarvis-handoff-v1") en hexadécimal ; le TEXTE de k est la clé des MAC suivants.
 * Requête : sig = mac(k, "handoff-req\nMÉTHODE\nchemin\ntime\nnonce\nsha256(corps)") ; preuve = HMAC(clé de Termux, nonce).
 * Réponse : sig = mac(k, "handoff-resp\nchemin\nnonce\nstatut\nsha256(corps brut)"), comparée en temps constant.
 * Ni le secret, ni les clés, ni un nom de fichier ne sortent de cette classe (aucun journal, aucun message d'erreur
 * qui cite une valeur lue).
 */
final class HandoffWire {
    static final String PREFIX = "/api/handoff/";
    static final int MAX_FILES = 5000;
    static final long MAX_TOTAL = 512L * 1024 * 1024;
    static final String H_TIME = "X-Handoff-Time";
    static final String H_NONCE = "X-Handoff-Nonce";
    static final String H_SIG = "X-Handoff-Sig";
    static final String H_PROOF = "X-Handoff-Proof";

    private static final String DERIVE_LABEL = "jarvis-handoff-v1";
    private static final Pattern HEX32 = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private HandoffWire() {
    }

    /** Un fichier du manifeste : nom de liste blanche, taille, empreinte SHA-256 (64 hex minuscules). */
    static final class Entry {
        final String name;
        final long size;
        final String sha256;

        Entry(String name, long size, String sha256) {
            this.name = name;
            this.size = size;
            this.sha256 = sha256;
        }
    }

    /** Réponse d'`open`, lue et vérifiée. */
    static final class OpenReply {
        final String session;
        final List<Entry> files;
        final int ignored;
        final long total;
        final String google;

        OpenReply(String session, List<Entry> files, int ignored, long total, String google) {
            this.session = session;
            this.files = files;
            this.ignored = ignored;
            this.total = total;
            this.google = google;
        }
    }

    /** Réponse d'`open` refusée. Le code est court et ne cite jamais le texte lu. */
    static final class Refused extends Exception {
        final String code;

        Refused(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    // ------------------------------------------------------------------ signatures

    /** @throws IllegalArgumentException si le secret n'a pas la forme du pont (le message ne le cite pas). */
    static String deriveKey(String secret) {
        return new BridgeAuth(secret).mac(DERIVE_LABEL);
    }

    /** HMAC-SHA256 en hexadécimal minuscule. (BridgeAuth n'accepte que la forme d'un secret du pont : k et la clé de Termux n'y entrent pas.) */
    private static String hmacHex(String key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] out = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            char[] text = new char[out.length * 2];
            for (int i = 0; i < out.length; i++) {
                text[2 * i] = HEX[(out[i] >> 4) & 0xf];
                text[2 * i + 1] = HEX[out[i] & 0xf];
            }
            return new String(text);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 absent");
        }
    }

    /** Preuve de cohérence : HMAC-SHA256(clé d'appairage de Termux, nonce), hexadécimal minuscule. */
    static String proof(String pairKey, String nonce) {
        if (pairKey == null || pairKey.isEmpty() || nonce == null || !HEX32.matcher(nonce).matches()) {
            throw new IllegalArgumentException("preuve : clé ou nonce mal formé");
        }
        return hmacHex(pairKey, nonce);
    }

    static String requestSig(String key, String method, String path, long timeMs, String nonce, byte[] body) {
        checkRequest(key, method, path, timeMs, nonce);
        return hmacHex(key, "handoff-req\n" + method + "\n" + path + "\n" + timeMs + "\n" + nonce + "\n"
                + BridgeAuth.sha256Hex(body));
    }

    /**
     * Les quatre en-têtes d'une requête (ordre fixe : time, nonce, sig, proof). `key` = clé dérivée.
     * @throws IllegalArgumentException chemin hors de /api/handoff/, avec une query, nonce mal formé, date négative.
     */
    static Map<String, String> requestHeaders(String key, String pairKey, String method, String path, long timeMs,
            String nonce, byte[] body) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(H_TIME, Long.toString(timeMs));
        headers.put(H_NONCE, nonce);
        headers.put(H_SIG, requestSig(key, method, path, timeMs, nonce, body));
        headers.put(H_PROOF, proof(pairKey, nonce));
        return headers;
    }

    private static void checkRequest(String key, String method, String path, long timeMs, String nonce) {
        boolean ok = key != null && !key.isEmpty() && "POST".equals(method) && path != null
                && path.startsWith(PREFIX) && path.length() > PREFIX.length() && path.indexOf('?') < 0
                && timeMs >= 0 && nonce != null && HEX32.matcher(nonce).matches();
        if (!ok) {
            throw new IllegalArgumentException("requête de passation mal formée");
        }
    }

    /**
     * Vrai seulement si `sig` (en-tête X-Handoff-Sig de la réponse) est la signature « handoff-resp » du chemin, du nonce
     * de NOTRE requête, du statut et du corps brut. Réponse non signée, de forme fausse, ou signée avec la formule du
     * pont ou d'une requête : faux. Comparaison à temps constant.
     */
    static boolean verifyResponse(String key, String path, String nonce, int status, byte[] body, String sig) {
        if (key == null || key.isEmpty() || path == null || nonce == null || body == null || sig == null
                || !HEX64.matcher(sig).matches()) {
            return false;
        }
        String expected = hmacHex(key, "handoff-resp\n" + path + "\n" + nonce + "\n" + status + "\n"
                + BridgeAuth.sha256Hex(body));
        return BridgeAuth.sameHex(expected, sig);
    }

    // ------------------------------------------------------------------ manifeste

    /**
     * JSON canonique de la liste `files` : triée par nom, clés triées (name, sha256, size), sans espace, comme
     * json.dumps(sort_keys=True, separators=(",", ":"), ensure_ascii=False). Refuse un nom hors liste blanche, une
     * empreinte qui n'est pas 64 hex minuscules, une taille négative, un doublon.
     */
    static String canonicalJson(List<Entry> files) {
        List<Entry> sorted = new ArrayList<>(files);
        Collections.sort(sorted, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return a.name.compareTo(b.name);
            }
        });
        Set<String> seen = new HashSet<>();
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < sorted.size(); i++) {
            Entry e = sorted.get(i);
            if (!HandoffPlan.validName(e.name) || e.sha256 == null || !HEX64.matcher(e.sha256).matches()
                    || e.size < 0 || !seen.add(e.name)) {
                throw new IllegalArgumentException("manifeste : entrée refusée");
            }
            out.append(i == 0 ? "" : ",").append("{\"name\":").append(jsonString(e.name)).append(",\"sha256\":\"")
                    .append(e.sha256).append("\",\"size\":").append(e.size).append('}');
        }
        return out.append(']').toString();
    }

    /** SHA-256 (hex) du JSON canonique en UTF-8 : le `manifest_sha256` de `finish`. */
    static String manifestSha(List<Entry> files) {
        return BridgeAuth.sha256Hex(canonicalJson(files).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Chaîne JSON comme json.dumps(ensure_ascii=False) : \" \\ \n \r \t \b \f, les autres contrôles en \\u00xx
     * (minuscules), tout le reste tel quel. Un surrogat isolé est refusé (Python ne saurait pas l'encoder en UTF-8).
     */
    static String jsonString(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                out.append(c).append(text.charAt(++i));
                continue;
            }
            if (Character.isSurrogate(c)) {
                throw new IllegalArgumentException("surrogat isolé");
            }
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.append('"').toString();
    }

    // ------------------------------------------------------------------ réponse d'open

    /**
     * Lecture stricte de la réponse d'`open` : {session (32 hex), expires (facultatif), files, ignored, total, google}, rien
     * d'autre. Refus : JSON invalide, clé en trop ou manquante, type faux (taille décimale, texte), session mal formée,
     * nom hors liste blanche, doublon, taille négative, empreinte autre que 64 hex minuscules, plus de 5 000 fichiers,
     * total différent de la somme ou au-delà de 512 Mio, `google` hors copie / colle / absent.
     */
    static OpenReply parseOpen(byte[] body) throws Refused {
        Object root;
        try {
            root = BridgeJson.parse(body);
        } catch (BridgeJson.ParseError e) {
            throw new Refused("json");
        }
        if (!(root instanceof Map)) {
            throw new Refused("forme");
        }
        Map<?, ?> map = (Map<?, ?>) root;
        for (Object key : map.keySet()) {
            if (!("session".equals(key) || "expires".equals(key) || "files".equals(key) || "ignored".equals(key)
                    || "total".equals(key) || "google".equals(key))) {
                throw new Refused("cle");
            }
        }
        Object session = map.get("session");
        if (!(session instanceof String) || !HEX32.matcher((String) session).matches()) {
            throw new Refused("session");
        }
        if (map.containsKey("expires")) {
            counter(map.get("expires"), "expires");
        }
        long ignored = counter(map.get("ignored"), "ignored");
        long total = counter(map.get("total"), "total");
        Object google = map.get("google");
        if (!("copie".equals(google) || "colle".equals(google) || "absent".equals(google))) {
            throw new Refused("google");
        }
        List<Entry> files = readFiles(map.get("files"));
        long sum = 0;
        for (Entry e : files) {
            sum += e.size;
        }
        if (total > MAX_TOTAL || sum != total || ignored > Integer.MAX_VALUE) {
            throw new Refused("total");
        }
        return new OpenReply((String) session, Collections.unmodifiableList(files), (int) ignored, total, (String) google);
    }

    private static long counter(Object value, String code) throws Refused {
        if (!(value instanceof Long) || ((Long) value) < 0) {
            throw new Refused(code);
        }
        return (Long) value;
    }

    private static List<Entry> readFiles(Object value) throws Refused {
        if (!(value instanceof List)) {
            throw new Refused("files");
        }
        List<?> raw = (List<?>) value;
        if (raw.size() > MAX_FILES) {
            throw new Refused("plafond");
        }
        List<Entry> files = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        long sum = 0;
        for (Object item : raw) {
            if (!(item instanceof Map) || ((Map<?, ?>) item).size() != 3) {
                throw new Refused("fichier");
            }
            Map<?, ?> m = (Map<?, ?>) item;
            Object name = m.get("name");
            Object sha = m.get("sha256");
            if (!(name instanceof String) || !HandoffPlan.validName((String) name)) {
                throw new Refused("nom");
            }
            if (!(sha instanceof String) || !HEX64.matcher((String) sha).matches()) {
                throw new Refused("sha");
            }
            long size = counter(m.get("size"), "taille");
            sum += size;
            if (sum > MAX_TOTAL) {
                throw new Refused("plafond");
            }
            if (!seen.add((String) name)) {
                throw new Refused("doublon");
            }
            files.add(new Entry((String) name, size, (String) sha));
        }
        return files;
    }
}
