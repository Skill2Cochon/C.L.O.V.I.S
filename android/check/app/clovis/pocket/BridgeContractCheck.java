package app.clovis.pocket;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Banc PC (java pur) : l'app respecte le contrat figé tests/fixtures/bridge_contract.json (lu, jamais écrit).
 * Usage : BridgeContractCheck <dossier des fixtures>. Compare les constantes (adresse, secret, signature, bornes,
 * codes d'erreur, énumérations, liste noire), puis rejoue chaque route du contrat à travers le vrai traitement
 * (BridgeServer.process : HTTP, Host, signature, routeur) : routes de L2 à L5 = 200 aux clés et types du contrat
 * (L3 : liste d'objets aux clés du contrat, une clé « optionnelle » peut manquer ; type vérifié quand le contrat le
 * donne ; durée d'appel au motif format.call_duration_pattern ; L5 : /v1/state rendu par ScreenDump identique à
 * screen.sample_state) ; enfin les refus (403, 401, 415, 413, 400, 423, 503), chacun avec un statut et un code du
 * contrat. Lot 4 (A1) : /v1/access (12 accès dans l'ordre, clés, types, required et page du contrat), /v1/access/open
 * (200, 400 unknown, 423 locked), access_version du hello ; section screen_rules rejouée paquet par paquet et route
 * par route (403 system_screen, fenêtre des Réglages après un /v1/access/open répondu 200, 403 shade, routes permises).
 * Sortie 0 = contrat respecté.
 */
public final class BridgeContractCheck {
    private static final String SECRET = "Q".repeat(30) + "r-_" + "s".repeat(10);
    private static int failures;
    private static int counter;
    private static Map<Integer, Set<String>> contractErrors;
    /** Sous-lots servis par cette version de l'app (1.52 : L2 à L5, A1 et v1.52) ; une route hors de ces sous-lots rendrait 404. */
    private static final Set<Object> SERVED = new HashSet<>(Arrays.asList("L2", "L3", "L4", "L5", "A1", "v1.52", "v1.61"));
    /** Section `screen` du contrat : forme réelle du Portal, que le pont doit rendre à l'identique. */
    private static Map<?, ?> screen;
    /** Section `access` du contrat (lot 4, A1). */
    private static Map<?, ?> accessSection;

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage : BridgeContractCheck <dossier des fixtures>");
            System.exit(2);
        }
        Path file = Paths.get(args[0], "bridge_contract.json");
        Map<?, ?> contract = (Map<?, ?>) BridgeJson.parse(Files.readAllBytes(file));
        expect("fixture lue (" + file.getFileName() + "), version 1", Long.valueOf(1).equals(contract.get("version")));

        Map<?, ?> address = map(contract, "address");
        expect("adresse : 127.0.0.1:8766", Config.BRIDGE_HOST.equals(address.get("host"))
                && Long.valueOf(Config.BRIDGE_PORT).equals(address.get("port"))
                && (Config.BRIDGE_HOST + ":" + Config.BRIDGE_PORT).equals(address.get("host_header")));

        Map<?, ?> secret = map(contract, "secret");
        expect("secret : 32 octets", Long.valueOf(BridgeAuth.SECRET_BYTES).equals(secret.get("bytes")));
        expect("secret : motif du contrat", ("^" + BridgeAuth.SECRET_PATTERN.pattern() + "$").equals(secret.get("pattern")));
        String fresh = BridgeAuth.newSecret(new SecureRandom());
        expect("secret neuf conforme au motif", fresh.matches(String.valueOf(secret.get("pattern"))));

        Map<?, ?> signature = map(contract, "signature");
        expect("signature : HMAC-SHA256, réponses toutes signées", "HMAC-SHA256".equals(signature.get("algorithm"))
                && Boolean.TRUE.equals(signature.get("all_responses_signed")));
        expect("signature : horloge, mémoire et durée des nonces",
                Long.valueOf(BridgeAuth.CLOCK_SKEW_MS).equals(signature.get("clock_skew_max_ms"))
                        && Long.valueOf(BridgeAuth.NONCE_MEMORY).equals(signature.get("nonce_memory"))
                        && Long.valueOf(BridgeAuth.NONCE_TTL_MS).equals(signature.get("nonce_ttl_ms")));

        Map<?, ?> limits = map(contract, "limits");
        expect("bornes : corps 64 Kio / 16 Mio",
                Long.valueOf(BridgeRouter.BODY_MAX_BYTES).equals(limits.get("body_max_bytes"))
                        && Long.valueOf(BridgeRouter.WALLPAPER_BODY_MAX_BYTES).equals(limits.get("wallpaper_body_max_bytes")));
        expect("bornes : débit 20/s, 5 mauvaises par minute, 1 s",
                Long.valueOf(BridgeAuth.SIGNED_PER_S).equals(limits.get("signed_requests_per_s"))
                        && Long.valueOf(BridgeAuth.BAD_PER_MIN).equals(limits.get("bad_signatures_per_min"))
                        && Long.valueOf(BridgeAuth.BAD_DELAY_MS).equals(limits.get("bad_signature_delay_ms")));
        expect("bornes : lecture 5 s, 4 fils, 1 requête par connexion",
                Long.valueOf(BridgeServer.READ_TIMEOUT_MS).equals(limits.get("read_timeout_ms"))
                        && Long.valueOf(BridgeServer.WORKERS).equals(limits.get("worker_threads"))
                        && Long.valueOf(1).equals(limits.get("requests_per_connection")));
        Object serverMax = limits.get("python_response_max_bytes");
        expect("bornes (1.30) : lecture d'écran plafonnée (plafond + 1 nœud de 64 Kio) sous la limite du serveur",
                serverMax instanceof Long && ScreenDump.MAX_BYTES + 64 * 1024 <= (Long) serverMax);

        contractErrors = new HashMap<>();
        for (Object row : list(contract, "errors")) {
            Map<?, ?> error = (Map<?, ?>) row;
            Set<String> codes = new HashSet<>();
            for (Object code : (List<?>) error.get("codes")) {
                codes.add((String) code);
            }
            contractErrors.put(((Long) error.get("http")).intValue(), codes);
        }
        Map<String, Integer> fromContract = new HashMap<>();
        for (Map.Entry<Integer, Set<String>> entry : contractErrors.entrySet()) {
            for (String code : entry.getValue()) {
                fromContract.put(code, entry.getKey());
            }
        }
        expect("codes d'erreur : même table code -> statut", fromContract.equals(BridgeFormat.STATUS_OF_CODE));

        Map<?, ?> enums = map(contract, "enums");
        expect("énumération batterie", new HashSet<>((List<?>) enums.get("battery_status"))
                .equals(new HashSet<>(BridgeFormat.BATTERY_STATUSES)));
        expect("énumération des flux de volume", new HashSet<>((List<?>) enums.get("volume_stream"))
                .equals(new HashSet<>(BridgeFormat.VOLUME_STREAMS)));
        expect("énumération des types d'appel (L3)", new HashSet<>((List<?>) enums.get("call_type"))
                .equals(new HashSet<>(BridgeFormat.CALL_TYPES)));
        expect("énumération des types de SMS (L3)", new HashSet<>((List<?>) enums.get("sms_type"))
                .equals(new HashSet<>(BridgeFormat.SMS_TYPES)));
        expect("nom d'appelant inconnu (L3)", BridgeFormat.UNKNOWN_CALLER.equals(enums.get("unknown_caller_name")));
        expect("format de date AAAA-MM-JJ HH:MM:SS (L3)",
                String.valueOf(enums.get("date_format")).startsWith("AAAA-MM-JJ HH:MM:SS")
                        && BridgeFormat.date(0L, java.time.ZoneOffset.UTC).equals("1970-01-01 00:00:00"));
        Map<?, ?> format = map(contract, "format");
        String durationPattern = String.valueOf(format.get("call_duration_pattern"));
        expect("durée d'appel au motif du contrat (MM:SS, H:MM:SS)", BridgeFormat.elapsedTime(0).matches(durationPattern)
                && BridgeFormat.elapsedTime(3599).matches(durationPattern)
                && BridgeFormat.elapsedTime(3600).matches(durationPattern)
                && BridgeFormat.elapsedTime(360_000).matches(durationPattern));
        Map<?, ?> order = map(format, "lists_order");
        expect("ordre des listes : une règle par lecture (journal et SMS croissants)", order.keySet().equals(
                new HashSet<>(Arrays.asList("call_log", "sms_list", "notifications", "contacts")))
                && String.valueOf(order.get("call_log")).contains("croissant")
                && String.valueOf(order.get("sms_list")).contains("croissant"));
        Map<?, ?> limitParam = map(limits, "limit_param");
        expect("bornes : limit 1 à 500 (L3)", Long.valueOf(BridgeFormat.LIMIT_MIN).equals(limitParam.get("min"))
                && Long.valueOf(BridgeFormat.LIMIT_MAX).equals(limitParam.get("max")));
        Map<?, ?> blocked = map(contract, "blocked");
        expect("liste noire : paquets", BridgeFormat.BLOCKED_PACKAGES.equals(blocked.get("packages")));
        expect("liste noire : mots", BridgeFormat.BLOCKED_KEYWORDS.equals(blocked.get("keywords")));
        expect("liste noire : paquet exact et mot", BridgeFormat.isBlocked("com.ing.banking")
                && BridgeFormat.isBlocked("org.exemple.MyWallet") && !BridgeFormat.isBlocked("com.whatsapp"));

        screen = map(contract, "screen");
        accessSection = map(contract, "access");
        expect("accès (A1) : 12 ids, ordre du contrat", PhoneAccessState.IDS.equals(accessSection.get("ids")));
        expect("accès (A1) : obligatoires du contrat", PhoneAccessState.REQUIRED.equals(accessSection.get("required")));
        expect("accès (A1) : pages du contrat, mot pour mot", PhoneAccessState.PAGES.equals(accessSection.get("pages")));
        Map<?, ?> codeToNeed = map(accessSection, "code_to_need");
        boolean needs = true;
        for (String code : Arrays.asList("a11y_off", "listener_off", "mic_off", "post_notifications_off")) {
            needs &= String.valueOf(codeToNeed.get(code)).equals(BridgeFormat.needOf(code));
        }
        expect("accès (A1) : code -> need du contrat (4 codes fixes)", needs && BridgeFormat.needOf("permission") == null);
        replayRoutes(contract);
        replayRefusals();
        replayMedia(map(contract, "v152"));
        replayV161(map(contract, "v161"));
        replayScreenRules(map(contract, "screen_rules"));

        System.out.println(failures == 0 ? "BridgeContractCheck OK" : "BridgeContractCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ rejeu des routes

    private static void replayRoutes(Map<?, ?> contract) throws Exception {
        String durationPattern = String.valueOf(map(contract, "format").get("call_duration_pattern"));
        Set<String> served = new HashSet<>();
        for (Object item : list(contract, "routes")) {
            Map<?, ?> route = (Map<?, ?>) item;
            String path = (String) route.get("path");
            if (SERVED.contains(route.get("sublot")) && !BridgeRouter.HELLO.equals(path)) {
                served.add(path);
            }
        }
        for (Object item : list(contract, "routes")) {
            Map<?, ?> route = (Map<?, ?>) item;
            BridgeAuth auth = new BridgeAuth(SECRET);       // un pont neuf par route : le débit (20/s) n'interfère pas
            BridgeServer server = server(auth);
            String method = (String) route.get("method");
            String path = (String) route.get("path");
            String nonce = nonce();
            String target = path + query((Map<?, ?>) route.get("query"), nonce);
            String body = route.get("body") instanceof Map ? sampleBody((Map<?, ?>) route.get("body")) : "";
            Reply reply = send(server, auth, method, target, body, nonce, "127.0.0.1:8766", null, "application/json");
            boolean signedOk = reply.signedBy(auth, nonce);
            if (!SERVED.contains(route.get("sublot"))) {
                expect(method + " " + path + " (" + route.get("sublot") + ") : 404 not_found, signée",
                        reply.status == 404 && "not_found".equals(reply.code()) && signedOk);
                continue;
            }
            Object result = reply.result();
            if (BridgeRouter.HELLO.equals(path)) {
                Map<?, ?> hello = (Map<?, ?>) result;
                Map<?, ?> shape = map(map(contract, "hello"), "result");
                expect("hello : 200 signée, clés du contrat", reply.status == 200 && signedOk && hello != null
                        && hello.keySet().equals(shape.keySet()));
                expect("hello (A1) : access_version entier >= 0, même valeur que /v1/access", hello != null
                        && Long.valueOf(SampleAccess.VERSION).equals(hello.get("access_version")));
                expect("hello : types (version int, app/proof str, routes liste, a11y/listener bool, permissions objet)",
                        hello != null && hello.get("version") instanceof Long && hello.get("app") instanceof String
                                && hello.get("proof") instanceof String && hello.get("routes") instanceof List
                                && hello.get("a11y") instanceof Boolean && hello.get("listener") instanceof Boolean
                                && hello.get("permissions") instanceof Map);
                expect("hello : preuve du contrat", hello != null && auth.helloProof(nonce).equals(hello.get("proof")));
                expect("hello : routes annoncées = routes L2 à L5 du contrat", hello != null
                        && new HashSet<>((List<?>) hello.get("routes")).equals(served));
                continue;
            }
            if (route.get("result") instanceof List) {
                Map<?, ?> expected = (Map<?, ?>) ((List<?>) route.get("result")).get(0);
                Set<Object> required = new HashSet<>();
                for (Map.Entry<?, ?> field : expected.entrySet()) {
                    if (!String.valueOf(field.getValue()).contains("optionnelle")) {
                        required.add(field.getKey());
                    }
                }
                boolean typed = result instanceof List && !((List<?>) result).isEmpty();
                for (Object entry : typed ? (List<?>) result : Collections.emptyList()) {
                    typed &= entry instanceof Map && ((Map<?, ?>) entry).keySet().containsAll(required)
                            && expected.keySet().containsAll(((Map<?, ?>) entry).keySet());
                    for (Map.Entry<?, ?> field : typed ? expected.entrySet() : Collections.<Map.Entry<?, ?>>emptySet()) {
                        String type = String.valueOf(field.getValue());
                        if (!((Map<?, ?>) entry).containsKey(field.getKey())) {
                            continue;       // clé optionnelle absente (déjà vérifié : elle n'est pas obligatoire)
                        }
                        Object value = ((Map<?, ?>) entry).get(field.getKey());
                        typed &= type.startsWith("a relever") ? value != null : hasType(value, type);
                    }
                    if (typed && "/v1/call-log".equals(path)) {
                        typed = String.valueOf(((Map<?, ?>) entry).get("duration")).matches(durationPattern);
                    }
                }
                expect(method + " " + path + " (" + route.get("sublot") + ") : 200 signée, clés et types du contrat",
                        reply.status == 200 && signedOk && typed);
                continue;
            }
            if (BridgeRouter.ACCESS.equals(path)) {
                expect("GET /v1/access (A1) : 200 signée, 12 lignes aux clés, types, required et page du contrat",
                        reply.status == 200 && signedOk && result instanceof Map
                                && accessShape((Map<?, ?>) result, (Map<?, ?>) route.get("result")));
                continue;
            }
            if (BridgeRouter.STATE.equals(path)) {
                expect("GET /v1/state (L5) : 200 signée, identique à screen.sample_state (forme du Portal)",
                        reply.status == 200 && signedOk && map(screen, "sample_state").equals(result));
                expect("GET /v1/state (L5) : clés de route.result, de screen.phone_state et de screen.node",
                        result instanceof Map && stateShape((Map<?, ?>) result, (Map<?, ?>) route.get("result")));
                continue;
            }
            Map<?, ?> expected = (Map<?, ?>) route.get("result");
            boolean typed = result instanceof Map && sameShape((Map<?, ?>) result, expected);
            expect(method + " " + path + " (" + route.get("sublot") + ") : 200 signée, clés et types du contrat",
                    reply.status == 200 && signedOk && typed);
        }
    }

    private static void replayRefusals() throws Exception {
        BridgeAuth auth = new BridgeAuth(SECRET);
        BridgeServer server = server(auth);
        String host = "127.0.0.1:8766";
        String n1 = nonce();
        refusal("Host faux", send(server, auth, "GET", "/v1/battery", "", n1, "127.0.0.1:8765", null, null), auth, n1,
                403, "forbidden");
        String n2 = nonce();
        refusal("Origin présent", send(server, auth, "GET", "/v1/battery", "", n2, host, "Origin: null\r\n", null),
                auth, n2, 403, "forbidden");
        String n3 = nonce();
        Reply first = send(server, auth, "GET", "/v1/battery", "", n3, host, null, null);
        refusal("nonce rejoué", send(server, auth, "GET", "/v1/battery", "", n3, host, null, null), auth, n3,
                401, "signature");
        expect("(première requête du rejeu : 200)", first.status == 200);
        BridgeAuth stranger = new BridgeAuth("Z".repeat(40) + "9_-");
        String n4 = nonce();
        refusal("autre secret", send(server, stranger, "GET", "/v1/battery", "", n4, host, null, null), auth, n4,
                401, "signature");
        String n5 = nonce();
        refusal("POST sans JSON", send(server, auth, "POST", "/v1/torch", "{\"on\":true}", n5, host, null,
                "text/plain"), auth, n5, 415, "media_type");
        String n6 = nonce();
        refusal("corps > 64 Kio", send(server, auth, "POST", "/v1/clipboard",
                "{\"text\":\"" + "x".repeat(70_000) + "\"}", n6, host, null, "application/json"), auth, n6,
                413, "too_large");
        String n7 = nonce();
        refusal("schéma refusé (clé en plus)", send(server, auth, "POST", "/v1/torch", "{\"on\":true,\"x\":1}", n7, host,
                null, "application/json"), auth, n7, 400, "bad_request");
        String n8 = nonce();
        String n9 = nonce();
        refusal("SMS vers un code USSD (L4)", send(server, auth, "POST", "/v1/sms/send",
                "{\"number\":\"*123#\",\"text\":\"texte inventé\"}", n9, host, null, "application/json"), auth, n9,
                400, "bad_request");
        refusal("route inconnue", send(server, auth, "GET", "/v1/inconnue", "", n8, host, null, null), auth, n8,
                404, "not_found");
        // L5 : un pont neuf (même secret) pour rester sous le plafond de 20 requêtes signées par seconde.
        auth = new BridgeAuth(SECRET);
        server = server(auth);
        String n10 = nonce();
        refusal("appel vers un code USSD (L5)", send(server, auth, "POST", "/v1/call", "{\"number\":\"*#06#\"}", n10,
                host, null, "application/json"), auth, n10, 400, "bad_request");
        String n11 = nonce();
        refusal("lien hors liste (L5)", send(server, auth, "POST", "/v1/link", "{\"link\":\"javascript:alert(1)\"}",
                n11, host, null, "application/json"), auth, n11, 400, "bad_request");
        String n12 = nonce();
        refusal("appui hors de l'écran (L5)", send(server, auth, "POST", "/v1/tap", "{\"x\":5000,\"y\":1}", n12, host,
                null, "application/json"), auth, n12, 400, "bad_request");
        for (String path : Arrays.asList("/v1/state", "/v1/screenshot")) {
            auth = new BridgeAuth(SECRET);
            String blockedNonce = nonce();
            refusal(path + " sur une app de la liste noire (L5)", send(server(auth, new SampleScreen() {
                @Override
                public String foregroundPackage() {
                    return String.valueOf(BridgeFormat.BLOCKED_PACKAGES.get(0));
                }

                @Override
                public State readScreen() {
                    return new State(Collections.emptyMap(), foregroundPackage());
                }

                @Override
                public Shot screenshot() {
                    return new Shot(new byte[] {1}, foregroundPackage(), foregroundPackage());
                }
            }), auth, "GET", path, "", blockedNonce, host, null, null), auth, blockedNonce, 403, "blocked");
            String lockedNonce = nonce();
            refusal(path + " téléphone verrouillé (L5)", send(server(auth, new SampleScreen() {
                @Override
                public boolean locked() {
                    return true;
                }
            }), auth, "GET", path, "", lockedNonce, host, null, null), auth, lockedNonce, 423, "locked");
            String offNonce = nonce();
            refusal(path + " sans accessibilité (L5)", send(server(auth, ScreenActions.OFF), auth, "GET", path, "",
                    offNonce, host, null, null), auth, offNonce, 503, "a11y_off");
        }
        auth = new BridgeAuth(SECRET);
        server = server(auth);
        String n13 = nonce();
        refusal("ouverture d'un accès inconnu (A1)", send(server, auth, "POST", "/v1/access/open",
                "{\"id\":\"write_settings\"}", n13, host, null, "application/json"), auth, n13, 400, "unknown");
        String n14 = nonce();
        refusal("ouverture : clé en plus (A1)", send(server, auth, "POST", "/v1/access/open",
                "{\"id\":\"mic\",\"x\":1}", n14, host, null, "application/json"), auth, n14, 400, "bad_request");
        SampleAccess nothing = new SampleAccess();
        nothing.nothingDone = true;
        String n15 = nonce();
        refusal("ouverture verrouillé, notifications coupées (A1)", send(server(auth, new SampleScreen(), nothing,
                new ScreenRules.AccessWindow(System::currentTimeMillis)), auth, "POST", "/v1/access/open",
                "{\"id\":\"contacts\"}", n15, host, null, "application/json"), auth, n15, 423, "locked");
        expect("(ouverture refusée : la fenêtre des Réglages reste fermée)", !nothing.window.active());
        String n16 = nonce();
        Reply needReply = send(server(auth, ScreenActions.OFF), auth, "GET", "/v1/state", "", n16, host, null, null);
        expect("enveloppe d'erreur (A1) : need = accessibility pour a11y_off", "accessibility".equals(
                needReply.envelope().get("need")));
    }

    /**
     * Section screen_rules rejouée à travers le vrai traitement : chaque paquet d'écran de permission x chaque route
     * refusée -> 403 system_screen ; Réglages : permis, puis refusés après un POST /v1/access/open répondu 200, permis
     * de nouveau après settings_window_ms ; volet : routes refusées -> 403 shade (phrase du contrat), routes permises.
     */
    private static void replayScreenRules(Map<?, ?> rules) throws Exception {
        String host = "127.0.0.1:8766";
        Map<?, ?> permission = map(rules, "permission_screens");
        expect("screen_rules : paquets des écrans de permission", new HashSet<>(ScreenRules.PERMISSION_PACKAGES)
                .equals(new HashSet<>((List<?>) permission.get("packages"))));
        expect("screen_rules : fenêtre des Réglages", Long.valueOf(ScreenRules.SETTINGS_WINDOW_MS).equals(
                permission.get("settings_window_ms")) && ScreenRules.SETTINGS_PACKAGE.equals(
                permission.get("settings_package")));
        for (Object pkg : (List<?>) permission.get("packages")) {
            for (Object path : (List<?>) permission.get("refused_routes")) {
                BridgeAuth auth = new BridgeAuth(SECRET);
                String nonce = nonce();
                refusal(path + " sur " + pkg, send(server(auth, foreground(String.valueOf(pkg))), auth, "POST",
                        (String) path, gestureBody((String) path), nonce, host, null, "application/json"), auth, nonce,
                        403, "system_screen");
            }
        }
        long[] clock = {9_000_000L};
        SampleAccess access = new SampleAccess();
        ScreenRules.AccessWindow window = new ScreenRules.AccessWindow(() -> clock[0]);
        for (Object path : (List<?>) permission.get("refused_routes")) {
            BridgeAuth auth = new BridgeAuth(SECRET);
            String nonce = nonce();
            Reply free = send(server(auth, foreground(ScreenRules.SETTINGS_PACKAGE), access, window), auth, "POST",
                    (String) path, gestureBody((String) path), nonce, host, null, "application/json");
            expect(path + " dans les Réglages sans page ouverte : 200", free.status == 200 && free.signedBy(auth, nonce));
        }
        BridgeAuth opener = new BridgeAuth(SECRET);
        String openNonce = nonce();
        Reply opened = send(server(opener, foreground(ScreenRules.SETTINGS_PACKAGE), access, window), opener, "POST",
                "/v1/access/open", "{\"id\":\"notifications\"}", openNonce, host, null, "application/json");
        expect("POST /v1/access/open : 200 {opened, reason} du contrat", opened.status == 200
                && opened.signedBy(opener, openNonce) && opened.result() instanceof Map
                && "activity".equals(((Map<?, ?>) opened.result()).get("opened")));
        clock[0] += ScreenRules.SETTINGS_WINDOW_MS - 1;
        for (Object path : (List<?>) permission.get("refused_routes")) {
            BridgeAuth auth = new BridgeAuth(SECRET);
            String nonce = nonce();
            refusal(path + " dans les Réglages pendant la fenêtre", send(server(auth,
                    foreground(ScreenRules.SETTINGS_PACKAGE), access, window), auth, "POST", (String) path,
                    gestureBody((String) path), nonce, host, null, "application/json"), auth, nonce, 403,
                    "system_screen");
        }
        clock[0] += 1;
        BridgeAuth after = new BridgeAuth(SECRET);
        String afterNonce = nonce();
        expect("Réglages après la fenêtre : appui permis", send(server(after, foreground(ScreenRules.SETTINGS_PACKAGE),
                access, window), after, "POST", "/v1/tap", gestureBody("/v1/tap"), afterNonce, host, null,
                "application/json").status == 200);

        Map<?, ?> shade = map(rules, "shade");
        expect("screen_rules : paquet du volet", ScreenRules.SYSTEM_UI.equals(shade.get("package")));
        String shadeText = String.valueOf(shade.get("answer"));
        for (Object path : (List<?>) shade.get("refused_routes")) {
            BridgeAuth auth = new BridgeAuth(SECRET);
            String nonce = nonce();
            boolean get = BridgeRouter.STATE.equals(path);
            Reply reply = send(server(auth, foreground(ScreenRules.SYSTEM_UI)), auth, get ? "GET" : "POST",
                    (String) path, get ? "" : gestureBody((String) path), nonce, host, null,
                    get ? null : "application/json");
            refusal(path + " volet ouvert", reply, auth, nonce, 403, "shade");
            expect("(" + path + " volet ouvert : phrase du contrat)", shadeText.contains(String.valueOf(
                    reply.envelope().get("error")).replaceAll("\\.$", "")));
        }
        for (Object path : (List<?>) shade.get("allowed")) {
            BridgeAuth auth = new BridgeAuth(SECRET);
            String nonce = nonce();
            boolean global = BridgeRouter.GLOBAL.equals(path);
            Reply reply = send(server(auth, foreground(ScreenRules.SYSTEM_UI)), auth, global ? "POST" : "GET",
                    (String) path, global ? gestureBody((String) path) : "", nonce, host, null,
                    global ? "application/json" : null);
            expect(path + " volet ouvert : permis (200 signée)", reply.status == 200 && reply.signedBy(auth, nonce));
        }
    }

    private static ScreenActions foreground(String pkg) {
        return new SampleScreen() {
            @Override
            public String foregroundPackage() {
                return pkg;
            }
        };
    }

    private static String gestureBody(String path) {
        switch (path) {
            case "/v1/tap": return "{\"x\":10,\"y\":10}";
            case "/v1/swipe": return "{\"startX\":10,\"startY\":10,\"endX\":20,\"endY\":500,\"duration\":300}";
            case "/v1/text": return "{\"text\":\"texte inventé\",\"clear\":false}";
            case "/v1/key": return "{\"key\":\"enter\"}";
            default: return "{\"action\":1}";
        }
    }

    /** /v1/access : items = les ids du contrat dans l'ordre, clés de access.item, types, required et page du contrat. */
    private static boolean accessShape(Map<?, ?> result, Map<?, ?> routeResult) {
        if (!result.keySet().equals(routeResult.keySet()) || !(result.get("items") instanceof List)
                || !Long.valueOf(SampleAccess.VERSION).equals(result.get("access_version"))) {
            return false;
        }
        List<?> ids = (List<?>) accessSection.get("ids");
        List<?> items = (List<?>) result.get("items");
        Map<?, ?> itemShape = map(accessSection, "item");
        Map<?, ?> pages = map(accessSection, "pages");
        List<?> required = (List<?>) accessSection.get("required");
        boolean ok = items.size() == ids.size();
        for (int i = 0; ok && i < items.size(); i++) {
            Map<?, ?> item = (Map<?, ?>) items.get(i);
            Object id = ids.get(i);
            ok = item.keySet().equals(itemShape.keySet()) && id.equals(item.get("id"))
                    && item.get("granted") instanceof Boolean && item.get("blocked") instanceof Boolean
                    && Boolean.valueOf(required.contains(id)).equals(item.get("required"))
                    && pages.get(id).equals(item.get("page"));
        }
        return ok;
    }

    private static void refusal(String label, Reply reply, BridgeAuth auth, String nonce, int status, String code) {
        boolean inContract = contractErrors.containsKey(reply.status)
                && contractErrors.get(reply.status).contains(reply.code());
        expect(label + " : " + status + " " + code + " (contrat), signée", reply.status == status
                && code.equals(reply.code()) && inContract && reply.signedBy(auth, nonce));
    }

    // ------------------------------------------------------------------ 1.52 : section v152

    /**
     * Section `v152` du contrat : énumérations, bornes, paquets, chemins annoncés par le hello, puis la matrice d'erreurs
     * rejouée à travers le vrai traitement (404 no_app, 409 no_media, 423 locked, 503 a11y_off / listener_off, 403
     * permission sans `need` pour l'horloge, 400 bad_request, autre méthode -> 400), chaque refus signé et dans la table
     * des codes du contrat.
     */
    /** 1.61 : la route de la touche Lecture et les énumérations du champ confirmed. */
    private static void replayV161(Map<?, ?> v161) {
        expect("v161 : la route de la touche Lecture est annoncée par le hello", BridgeRouter.ROUTES.containsAll(
                (List<?>) v161.get("hello_routes_added")) && ((List<?>) v161.get("hello_routes_added")).size() == 1
                && BridgeRouter.known("POST", "/v1/media/key") && !BridgeRouter.known("GET", "/v1/media/key"));
        expect("v161 : énumérations (confirmed oui|inconnu, action play, via key)",
                map(v161, "enums").get("confirmed").equals(Arrays.asList("oui", "inconnu"))
                && map(v161, "enums").get("media_key_action").equals(Arrays.asList("play"))
                && MediaRules.keyAllowed("play") && !MediaRules.keyAllowed("pause")
                && "inconnu".equals(LaunchProof.timer()) && "inconnu".equals(v161.get("absent_means")));
    }

    private static void replayMedia(Map<?, ?> v152) throws Exception {
        Map<?, ?> enums = map(v152, "enums");
        expect("v152 : énumérations média (état, action, via)", enums.get("media_state").equals(MediaRules.STATES)
                && enums.get("media_action").equals(MediaRules.ACTIONS) && enums.get("media_via").equals(MediaRules.VIAS));
        expect("v152 : énumérations horloge, guidage, flux de volume lus", enums.get("clock_kind").equals(
                Arrays.asList(ClockPlans.TIMER, ClockPlans.ALARM)) && enums.get("maps_mode").equals(MediaIntents.MODES)
                && enums.get("maps_via").equals(Arrays.asList("maps", "geo"))
                && enums.get("volume_levels_streams").equals(Arrays.asList("music", "ring", "alarm")));
        Map<?, ?> limits = map(v152, "limits");
        expect("v152 : bornes (recherche 1..200, étiquette 0..40, minuteur 1..86400, heure, minute)",
                Long.valueOf(MediaRules.QUERY_MAX).equals(map(limits, "query_chars").get("max"))
                && Long.valueOf(1).equals(map(limits, "query_chars").get("min"))
                && Long.valueOf(MediaRules.LABEL_MAX).equals(map(limits, "label_chars").get("max"))
                && Long.valueOf(ClockPlans.SECONDS_MIN).equals(map(limits, "timer_seconds").get("min"))
                && Long.valueOf(ClockPlans.SECONDS_MAX).equals(map(limits, "timer_seconds").get("max"))
                && Long.valueOf(23).equals(map(limits, "hour").get("max"))
                && Long.valueOf(59).equals(map(limits, "minute").get("max")));
        expect("v152 : paquets par défaut (YouTube Music, Maps)",
                MediaRules.DEFAULT_PACKAGE.equals(v152.get("default_media_package"))
                && MediaRules.MAPS_PACKAGE.equals(v152.get("maps_package")));
        expect("v152 : les 4 chemins neufs sont annoncés par le hello", BridgeRouter.ROUTES.containsAll(
                (List<?>) v152.get("hello_routes_added")) && ((List<?>) v152.get("hello_routes_added")).size() == 4);
        expect("v152 : /v1/media et /v1/volume dans GETS et POSTS (aiguillage par méthode)",
                BridgeRouter.known("GET", "/v1/media") && BridgeRouter.known("POST", "/v1/media")
                && BridgeRouter.known("GET", "/v1/volume") && BridgeRouter.known("POST", "/v1/volume"));

        String host = "127.0.0.1:8766";
        SampleMedia media = new SampleMedia();
        BridgeAuth auth = new BridgeAuth(SECRET);
        BridgeServer server = server(auth, media);
        String n1 = nonce();
        Reply none = send(server, auth, "GET", "/v1/media", "", n1, host, null, null);
        Map<?, ?> idle = none.result() instanceof Map ? (Map<?, ?>) none.result() : Collections.emptyMap();
        expect("GET /v1/media rien ne joue : 200 active:false state:none (pas une erreur), clés exactes",
                none.status == 200 && none.signedBy(auth, n1) && Boolean.FALSE.equals(idle.get("active"))
                && "none".equals(idle.get("state")) && idle.keySet().equals(new HashSet<Object>(Arrays.asList("active",
                "state", "package", "app", "title", "artist", "position_s", "duration_s"))));
        String n2 = nonce();
        Reply control = send(server, auth, "POST", "/v1/media", "{\"action\":\"next\"}", n2, host, null, "application/json");
        expect("POST /v1/media : 200 {state, package}, signée", control.status == 200 && control.signedBy(auth, n2)
                && control.result() instanceof Map && ((Map<?, ?>) control.result()).keySet().equals(
                new HashSet<Object>(Arrays.asList("state", "package"))));
        String n3 = nonce();
        Reply put = send(server, auth, "PUT", "/v1/media", "", n3, host, null, null);
        refusal("PUT /v1/media (aiguillage par méthode)", put, auth, n3, 400, "bad_request");
        String n4 = nonce();
        refusal("DELETE /v1/volume (aiguillage par méthode)", send(server, auth, "DELETE", "/v1/volume", "", n4, host,
                null, null), auth, n4, 400, "bad_request");

        String[][] cases = {
            // méthode, chemin, corps, statut, code
            {"POST", "/v1/media", "{\"action\":\"next\"}", "409", "no_media"},
            {"POST", "/v1/media/search", "{\"query\":\"a\",\"package\":\"\"}", "404", "no_app"},
            {"POST", "/v1/media/search", "{\"query\":\"a\",\"package\":\"\"}", "423", "locked"},
            {"POST", "/v1/media/search", "{\"query\":\"a\",\"package\":\"\"}", "503", "a11y_off"},
            {"GET", "/v1/media", "", "503", "listener_off"},
            {"POST", "/v1/media", "{\"action\":\"next\"}", "503", "listener_off"},
            {"POST", "/v1/clock", "{\"kind\":\"timer\",\"seconds\":5}", "403", "permission"},
            {"POST", "/v1/clock", "{\"kind\":\"timer\",\"seconds\":5}", "404", "no_app"},
            {"POST", "/v1/clock", "{\"kind\":\"timer\",\"seconds\":5}", "503", "a11y_off"},
            {"POST", "/v1/maps", "{\"query\":\"a\",\"mode\":\"d\"}", "404", "no_app"},
            {"POST", "/v1/maps", "{\"query\":\"a\",\"mode\":\"d\"}", "503", "a11y_off"},
        };
        for (String[] row : cases) {
            SampleMedia refusing = new SampleMedia();
            refusing.refuse = new PhoneActions.Failure(row[4], null);
            BridgeAuth fresh = new BridgeAuth(SECRET);
            String nonce = nonce();
            Reply reply = send(server(fresh, refusing), fresh, row[0], row[1], row[2], nonce, host, null,
                    "GET".equals(row[0]) ? null : "application/json");
            refusal(row[0] + " " + row[1] + " refus " + row[4], reply, fresh, nonce, Integer.parseInt(row[3]), row[4]);
            if ("permission".equals(row[4])) {
                expect("horloge : 403 permission SANS champ need", !reply.envelope().containsKey("need"));
            }
            if ("listener_off".equals(row[4]) || "a11y_off".equals(row[4])) {
                expect(row[1] + " " + row[4] + " : champ need du contrat", reply.envelope().containsKey("need"));
            }
        }
        SampleMedia lockedMedia = new SampleMedia();
        lockedMedia.locked = true;
        BridgeAuth lockedAuth = new BridgeAuth(SECRET);
        String n5 = nonce();
        refusal("guidage verrouillé", send(server(lockedAuth, lockedMedia), lockedAuth, "POST", "/v1/maps",
                "{\"query\":\"a\",\"mode\":\"d\"}", n5, host, null, "application/json"), lockedAuth, n5, 423, "locked");
        String n6 = nonce();
        refusal("minuteur verrouillé, skip_ui faux", send(server(lockedAuth, lockedMedia), lockedAuth, "POST",
                "/v1/clock", "{\"kind\":\"timer\",\"seconds\":5,\"skip_ui\":false}", n6, host, null,
                "application/json"), lockedAuth, n6, 423, "locked");
        String n7 = nonce();
        Reply allowed = send(server(lockedAuth, lockedMedia), lockedAuth, "POST", "/v1/clock",
                "{\"kind\":\"timer\",\"seconds\":5,\"skip_ui\":true}", n7, host, null, "application/json");
        expect("minuteur verrouillé avec skip_ui : permis", allowed.status == 200 && allowed.signedBy(lockedAuth, n7));
        String[][] bad = {
            {"/v1/media", "{\"action\":\"stop\"}"}, {"/v1/media/search", "{\"query\":\"\",\"package\":\"\"}"},
            {"/v1/clock", "{\"kind\":\"timer\",\"seconds\":0}"}, {"/v1/clock", "{\"kind\":\"alarm\",\"hour\":24,\"minute\":0}"},
            {"/v1/maps", "{\"query\":\"a\",\"mode\":\"z\"}"},
        };
        for (String[] row : bad) {
            BridgeAuth fresh = new BridgeAuth(SECRET);
            String nonce = nonce();
            refusal("POST " + row[0] + " corps invalide", send(server(fresh, new SampleMedia()), fresh, "POST", row[0],
                    row[1], nonce, host, null, "application/json"), fresh, nonce, 400, "bad_request");
        }
    }

    /** Faux média du contrat : rien ne joue, tout réussit, sauf `refuse`. */
    static final class SampleMedia implements MediaActions {
        PhoneActions.Failure refuse;
        boolean locked;

        @Override
        public boolean locked() {
            return locked;
        }

        @Override
        public Map<String, Object> state() throws PhoneActions.Failure {
            if (refuse != null) {
                throw refuse;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("active", Boolean.FALSE);
            out.put("state", "none");
            out.put("package", "");
            out.put("app", "");
            out.put("title", "");
            out.put("artist", "");
            out.put("position_s", 0L);
            out.put("duration_s", 0L);
            return out;
        }

        @Override
        public Map<String, Object> control(String action) throws PhoneActions.Failure {
            if (refuse != null) {
                throw refuse;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("state", "playing");
            out.put("package", MediaRules.DEFAULT_PACKAGE);
            return out;
        }

        @Override
        public Map<String, Object> search(String query, String packageName) throws PhoneActions.Failure {
            if (refuse != null) {
                throw refuse;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("via", "intent");
            out.put("package", MediaRules.targetPackage(packageName));
            out.put("confirmed", "oui");
            return out;
        }

        @Override
        public Map<String, Object> volumeLevels() throws PhoneActions.Failure {
            if (refuse != null) {
                throw refuse;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            for (String stream : new String[] {"music", "ring", "alarm"}) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("level", 4L);
                one.put("max", 15L);
                out.put(stream, one);
            }
            return out;
        }

        @Override
        public Map<String, Object> clock(ClockPlans.Plan plan) throws PhoneActions.Failure {
            if (refuse != null) {
                throw refuse;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("kind", plan.kind);
            out.put("confirmed", "inconnu");
            return out;
        }

        @Override
        public Map<String, Object> maps(String query, String mode) throws PhoneActions.Failure {
            if (refuse != null) {
                throw refuse;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("via", "maps");
            out.put("confirmed", "oui");
            return out;
        }

        @Override
        public Map<String, Object> mediaKey() throws PhoneActions.Failure {
            if (refuse != null) {
                throw refuse;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("via", "key");
            return out;
        }
    }

    // ------------------------------------------------------------------ outils

    private static BridgeServer server(BridgeAuth auth) {
        return server(auth, new SampleScreen());
    }

    private static BridgeServer server(BridgeAuth auth, ScreenActions screenActions) {
        SampleAccess access = new SampleAccess();
        return server(auth, screenActions, access, access.window);
    }

    private static BridgeServer server(BridgeAuth auth, ScreenActions screenActions, SampleAccess access,
                                       ScreenRules.AccessWindow window) {
        access.window = window;
        return server(auth, screenActions, access, window, new SampleMedia());
    }

    private static BridgeServer server(BridgeAuth auth, MediaActions media) {
        SampleAccess access = new SampleAccess();
        return server(auth, new SampleScreen(), access, access.window, media);
    }

    private static BridgeServer server(BridgeAuth auth, ScreenActions screenActions, SampleAccess access,
                                       ScreenRules.AccessWindow window, MediaActions media) {
        access.window = window;
        BridgeRouter router = new BridgeRouter(new Fake(), screenActions, access, media, window, "contrat", auth,
                java.time.ZoneId.systemDefault(), new SmsRules.Ledger(256));
        return new BridgeServer(Config.BRIDGE_HOST, Config.BRIDGE_PORT, auth, router, System::currentTimeMillis,
                line -> { });
    }

    /** Faux accès : contacts accordés, le reste à faire ; ouverture par l'activité, ou rien (verrouillé, muet). */
    static final class SampleAccess implements AccessActions {
        static final long VERSION = 7;
        boolean nothingDone;
        ScreenRules.AccessWindow window = new ScreenRules.AccessWindow(System::currentTimeMillis);

        @Override
        public List<PhoneAccessState.Item> items() {
            List<PhoneAccessState.Item> out = new java.util.ArrayList<>();
            for (String id : PhoneAccessState.IDS) {
                out.add(new PhoneAccessState.Item(id, "contacts".equals(id), "call_log".equals(id)));
            }
            return out;
        }

        @Override
        public long version() {
            return VERSION;
        }

        @Override
        public Map<String, Object> open(String id) throws PhoneActions.Failure {
            if (nothingDone) {
                throw new PhoneActions.Failure(PhoneAccessState.nothingDoneCode(true), null);
            }
            return PhoneAccessState.opened("activity", "");
        }
    }

    /** Clés de `/v1/state` : route.result (device_context optionnelle), screen.phone_state, screen.node (récursif). */
    private static boolean stateShape(Map<?, ?> state, Map<?, ?> routeResult) {
        if (!routeResult.keySet().containsAll(state.keySet()) || !state.containsKey("a11y_tree")
                || !state.containsKey("phone_state") || !(state.get("a11y_tree") instanceof List)
                || ((List<?>) state.get("a11y_tree")).size() != 1) {
            return false;
        }
        Map<?, ?> phone = (Map<?, ?>) state.get("phone_state");
        Map<?, ?> phoneShape = map(screen, "phone_state");
        boolean ok = phoneShape.keySet().containsAll(phone.keySet());
        for (Map.Entry<?, ?> field : phoneShape.entrySet()) {
            if (!String.valueOf(field.getValue()).contains("optionnelle")) {
                ok &= phone.containsKey(field.getKey()) && hasType(phone.get(field.getKey()),
                        String.valueOf(field.getValue()));
            }
        }
        return ok && nodeShape((Map<?, ?>) ((List<?>) state.get("a11y_tree")).get(0), map(screen, "node"));
    }

    private static boolean nodeShape(Map<?, ?> node, Map<?, ?> shape) {
        boolean ok = shape.keySet().containsAll(node.keySet()) && node.get("index") instanceof Long
                && node.get("bounds") instanceof String && node.get("className") instanceof String
                && node.get("resourceId") instanceof String && node.get("text") instanceof String
                && node.get("children") instanceof List;
        for (Object child : ok ? (List<?>) node.get("children") : Collections.emptyList()) {
            ok &= child instanceof Map && nodeShape((Map<?, ?>) child, shape);
        }
        return ok;
    }

    /** Nœud tiré de screen.sample_state (forme du Portal) : ScreenDump doit le rendre à l'identique. */
    private static final class MapNode implements ScreenDump.Node {
        private final Map<?, ?> node;

        MapNode(Map<?, ?> node) {
            this.node = node;
        }

        private String field(String key) {
            Object value = node.get(key);
            return value == null ? null : String.valueOf(value);
        }

        @Override
        public String className() {
            return field("className");
        }

        @Override
        public String text() {
            return field("text");
        }

        @Override
        public String contentDescription() {
            return field("contentDescription");
        }

        @Override
        public String resourceId() {
            return field("resourceId");
        }

        @Override
        public boolean password() {
            return Boolean.TRUE.equals(node.get("password"));
        }

        @Override
        public boolean visible() {
            return true;
        }

        @Override
        public int[] bounds() {
            String[] parts = field("bounds").replace(" ", "").split(",");
            int[] out = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                out[i] = Integer.parseInt(parts[i]);
            }
            return out;
        }

        @Override
        public int childCount() {
            return ((List<?>) node.get("children")).size();
        }

        @Override
        public ScreenDump.Node child(int i) {
            return new MapNode((Map<?, ?>) ((List<?>) node.get("children")).get(i));
        }

        @Override
        public void release() {
        }
    }

    /** Faux écran : l'exemple du contrat (screen.sample_state et sample_packages), relu par les vraies classes. */
    static class SampleScreen implements ScreenActions {
        @Override
        public boolean connected() {
            return true;
        }

        @Override
        public boolean locked() {
            return false;
        }

        @Override
        public int[] screenSize() {
            Map<?, ?> size = map(map(map(screen, "sample_state"), "device_context"), "screen_bounds");
            return new int[] {((Long) size.get("width")).intValue(), ((Long) size.get("height")).intValue()};
        }

        @Override
        public String foregroundPackage() {
            return String.valueOf(map(map(screen, "sample_state"), "phone_state").get("packageName"));
        }

        @Override
        public State readScreen() {
            Map<?, ?> sample = map(screen, "sample_state");
            Map<?, ?> phone = map(sample, "phone_state");
            Map<?, ?> focus = map(phone, "focusedElement");
            ScreenDump.Phone info = new ScreenDump.Phone(String.valueOf(phone.get("packageName")),
                    String.valueOf(phone.get("activityName")), String.valueOf(phone.get("currentApp")),
                    focus == null ? null : String.valueOf(focus.get("resourceId")),
                    Boolean.TRUE.equals(phone.get("isEditable")), Boolean.TRUE.equals(phone.get("keyboardVisible")));
            int[] size = screenSize();
            Map<?, ?> root = (Map<?, ?>) list(sample, "a11y_tree").get(0);
            return new State(ScreenDump.state(new MapNode(root), info, size[0], size[1]), info.packageName);
        }

        @Override
        public void tap(int x, int y) {
        }

        @Override
        public void swipe(int startX, int startY, int endX, int endY, int durationMs) {
        }

        @Override
        public void typeText(String text, boolean clear) {
        }

        @Override
        public void globalAction(int action) {
        }

        @Override
        public void key(String key) {
        }

        @Override
        public List<ScreenRules.App> apps() {
            List<ScreenRules.App> out = new java.util.ArrayList<>();
            for (Object row : list(screen, "sample_packages")) {
                Map<?, ?> app = (Map<?, ?>) row;
                out.add(new ScreenRules.App(String.valueOf(app.get("packageName")), String.valueOf(app.get("label")),
                        Boolean.TRUE.equals(app.get("isSystemApp")), (Long) app.get("versionCode"),
                        String.valueOf(app.get("versionName"))));
            }
            return out;
        }

        @Override
        public void openApp(String packageName) {
        }

        @Override
        public void openLink(String link) {
        }

        @Override
        public void call(String number) {
        }

        @Override
        public Shot screenshot() {
            String pkg = foregroundPackage();
            return new Shot(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}, pkg, pkg);
        }
    }

    private static String query(Map<?, ?> query, String nonce) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (Object key : query.keySet()) {
            out.append(out.length() == 0 ? "?" : "&").append(key).append('=')
                    .append("nonce".equals(key) ? nonce : "limit".equals(key) ? "5" : "x");
        }
        return out.toString();
    }

    /** Corps d'exemple tiré du schéma du contrat (type écrit en tête : str, int, bool). */
    private static String sampleBody(Map<?, ?> schema) {
        Map<String, Object> body = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : schema.entrySet()) {
            String key = (String) entry.getKey();
            String type = String.valueOf(entry.getValue());
            if ("stream".equals(key)) {
                body.put(key, "music");
            } else if ("action".equals(key) && type.startsWith("str")) {
                body.put(key, "play");
            } else if ("kind".equals(key)) {
                body.put(key, "timer");
            } else if ("mode".equals(key)) {
                body.put(key, "d");
            } else if ("query".equals(key)) {
                body.put(key, "essai");
            } else if ("image_base64".equals(key)) {
                body.put(key, Base64.getEncoder().encodeToString(new byte[] {1, 2, 3}));
            } else if ("number".equals(key)) {
                body.put(key, "0470000000");
            } else if ("package".equals(key)) {
                body.put(key, "app.essai");
            } else if ("link".equals(key)) {
                body.put(key, "https://exemple.invalid/page");
            } else if ("key".equals(key)) {
                body.put(key, "enter");
            } else if ("id".equals(key)) {
                body.put(key, String.valueOf(((List<?>) accessSection.get("ids")).get(0)));
            } else if (type.startsWith("str")) {
                body.put(key, "texte inventé");
            } else if (type.startsWith("int")) {
                body.put(key, "duration".equals(key) ? 300L : "action".equals(key) ? 1L : 3L);
            } else if (type.startsWith("bool")) {
                body.put(key, Boolean.TRUE);
            }
        }
        return BridgeJson.write(body);
    }

    /** Mêmes clés et mêmes types que le modèle du contrat ; un modèle imbriqué (niveaux de volume) se compare en profondeur. */
    private static boolean sameShape(Map<?, ?> actual, Map<?, ?> expected) {
        if (!actual.keySet().equals(expected.keySet())) {
            return false;
        }
        for (Map.Entry<?, ?> entry : expected.entrySet()) {
            Object value = actual.get(entry.getKey());
            if (entry.getValue() instanceof Map) {
                if (!(value instanceof Map) || !sameShape((Map<?, ?>) value, (Map<?, ?>) entry.getValue())) {
                    return false;
                }
            } else if (!hasType(value, String.valueOf(entry.getValue()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasType(Object value, String type) {
        if (type.startsWith("list[str]")) {
            if (!(value instanceof List)) {
                return false;
            }
            for (Object item : (List<?>) value) {
                if (!(item instanceof String)) {
                    return false;
                }
            }
            return true;
        }
        if (type.startsWith("int")) {
            return value instanceof Long;
        }
        if (type.startsWith("number")) {
            return value instanceof Long || value instanceof Double;
        }
        if (type.startsWith("str")) {
            return value instanceof String;
        }
        if (type.startsWith("bool")) {
            return value instanceof Boolean;
        }
        return false;
    }

    private static Reply send(BridgeServer server, BridgeAuth signer, String method, String target, String body,
                              String nonce, String host, String extra, String contentType) throws Exception {
        byte[] raw = body.getBytes(StandardCharsets.UTF_8);
        String time = Long.toString(System.currentTimeMillis());
        StringBuilder head = new StringBuilder();
        head.append(method).append(' ').append(target).append(" HTTP/1.1\r\nHost: ").append(host).append("\r\n");
        head.append("X-Bridge-Time: ").append(time).append("\r\nX-Bridge-Nonce: ").append(nonce).append("\r\n");
        head.append("X-Bridge-Sig: ").append(signer.requestSignature(method, target, time, nonce, raw)).append("\r\n");
        if ("POST".equals(method)) {
            head.append("Content-Type: ").append(contentType).append("\r\nContent-Length: ").append(raw.length)
                    .append("\r\n");
        }
        if (extra != null) {
            head.append(extra);
        }
        head.append("\r\n");
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        request.writeBytes(head.toString().getBytes(StandardCharsets.US_ASCII));
        request.writeBytes(raw);
        BridgeServer.Outcome outcome = server.process(new ByteArrayInputStream(request.toByteArray()));
        return Reply.of(server.render(outcome));
    }

    private static final class Reply {
        final int status;
        final String sig;
        final byte[] body;

        private Reply(int status, String sig, byte[] body) {
            this.status = status;
            this.sig = sig;
            this.body = body;
        }

        static Reply of(byte[] all) {
            String text = new String(all, StandardCharsets.ISO_8859_1);
            int split = text.indexOf("\r\n\r\n");
            String sig = null;
            String[] lines = text.substring(0, split).split("\r\n");
            for (String line : lines) {
                if (line.startsWith("X-Bridge-Sig: ")) {
                    sig = line.substring(14);
                }
            }
            return new Reply(Integer.parseInt(lines[0].split(" ")[1]), sig, Arrays.copyOfRange(all, split + 4, all.length));
        }

        boolean signedBy(BridgeAuth auth, String nonce) {
            return auth.responseSignature(nonce, status, body).equals(sig);
        }

        Map<?, ?> envelope() {
            try {
                return (Map<?, ?>) BridgeJson.parse(body);
            } catch (BridgeJson.ParseError e) {
                return Collections.emptyMap();
            }
        }

        Object result() {
            Map<?, ?> envelope = envelope();
            return "success".equals(envelope.get("status")) ? envelope.get("result") : null;
        }

        String code() {
            Map<?, ?> envelope = envelope();
            return "error".equals(envelope.get("status")) && envelope.get("error") instanceof String
                    ? String.valueOf(envelope.get("code")) : "";
        }
    }

    private static Map<?, ?> map(Map<?, ?> parent, String key) {
        return (Map<?, ?>) parent.get(key);
    }

    private static List<?> list(Map<?, ?> parent, String key) {
        return (List<?>) parent.get(key);
    }

    private static String nonce() {
        return String.format("%032x", ++counter);
    }

    /** Faux téléphone : formats réels de BridgeFormat. */
    static final class Fake implements PhoneActions {
        @Override
        public Map<String, Object> battery() {
            return BridgeFormat.battery(50, 100, 2, 1, 2, 305);
        }

        @Override
        public Map<String, Object> setVolume(int streamType, int level) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("level", (long) Math.min(level, 15));
            out.put("max", 15L);
            return out;
        }

        @Override
        public Map<String, Object> torch(boolean on) {
            return Collections.singletonMap("on", (Object) on);
        }

        @Override
        public void setClipboard(String text) {
        }

        @Override
        public void setWallpaper(byte[] image, boolean lockscreen) {
        }

        @Override
        public java.util.List<PhoneRows.Contact> contacts() {
            return Collections.singletonList(new PhoneRows.Contact("Zoé Inventée", "0470 00 00 01"));
        }

        @Override
        public java.util.List<PhoneRows.Call> callLog(int limit) {
            return Collections.singletonList(new PhoneRows.Call("", "0470000002", 3, 1_700_000_000_000L, 0, "1"));
        }

        @Override
        public java.util.List<PhoneRows.Sms> smsList(int limit) {
            return java.util.Arrays.asList(
                    new PhoneRows.Sms(5L, "0470000003", "Zoé Inventée", 1, "texte inventé", 1_700_000_000_000L, 7, false),
                    new PhoneRows.Sms(6L, "0470000004", null, 2, "texte inventé", 1_700_000_100_000L, 8, true));
        }

        @Override
        public java.util.List<PhoneRows.Notice> notifications() {
            return java.util.Arrays.asList(
                    new PhoneRows.Notice("0|org.exemple|1|null|10", 1, null, "groupe-inventé", "org.exemple",
                            "Titre inventé", "texte inventé", Collections.singletonList("ligne inventée"),
                            1_700_000_000_000L),
                    new PhoneRows.Notice("0|org.exemple|2|null|10", 2, null, null, "org.exemple", "Titre inventé",
                            "texte inventé", null, 1_700_000_000_000L));
        }

        @Override
        public int sendSms(String number, java.util.List<String> parts) {
            return parts.size();
        }

        @Override
        public Map<String, Boolean> permissions() {
            return Collections.singletonMap("SET_WALLPAPER", true);
        }

        @Override
        public boolean accessibilityConnected() {
            return false;
        }

        @Override
        public boolean listenerConnected() {
            return false;
        }
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
