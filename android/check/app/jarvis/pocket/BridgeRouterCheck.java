package app.jarvis.pocket;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Banc PC (java pur) de {@link BridgeRouter} avec un faux {@link PhoneActions} : hello, schémas exacts, bornes,
 * lectures de L3 (limites, tris, permission absente -> 403 permission, écouteur absent -> 503 listener_off, jamais de
 * liste vide trompeuse), envoi de SMS de L4 (numéro, longueur, découpage, pas de rejeu, permission absente), aucune
 * variante de chemin hors contrat (les routes de L5 ont leur banc : BridgeScreenCheck), refus du téléphone rendus tels
 * quels, exception sans fuite.
 */
public final class BridgeRouterCheck {
    private static final String SECRET = "Q".repeat(30) + "r-_" + "s".repeat(10);
    private static final String NONCE = "0123456789abcdef0123456789abcdef";
    private static int failures;

    public static void main(String[] args) throws Exception {
        Fake fake = new Fake();
        BridgeAuth auth = new BridgeAuth(SECRET);
        BridgeRouter router = new BridgeRouter(fake, "1.21", auth, ZoneOffset.UTC, new SmsRules.Ledger(64));

        BridgeRouter.Reply hello = get(router, "/v1/hello?nonce=" + NONCE);
        Map<?, ?> result = result(hello);
        expect("hello : 200, version 1, app", hello.status == 200 && Long.valueOf(1).equals(result.get("version"))
                && "1.21".equals(result.get("app")));
        expect("hello : preuve = HMAC('hello\\n' + nonce)", auth.helloProof(NONCE).equals(result.get("proof")));
        expect("hello : routes servies (L2 à L5)", new ArrayList<>(BridgeRouter.ROUTES).equals(result.get("routes")));
        expect("hello : lectures de L3, envoi de SMS (L4), écran (L5) et accès (A1) annoncés, sans /v1/hello",
                ((List<?>) result.get("routes")).containsAll(
                Arrays.asList("/v1/contacts", "/v1/call-log", "/v1/sms", "/v1/notifications", "/v1/sms/send",
                        "/v1/state", "/v1/call", "/v1/screenshot", "/v1/access", "/v1/access/open"))
                && !((List<?>) result.get("routes")).contains("/v1/hello")
                && ((List<?>) result.get("routes")).size() == 28);   // 1.61 : + /v1/media/key
        expect("hello (1.52) : les 4 chemins neufs annoncés, /v1/volume une seule fois",
                ((List<?>) result.get("routes")).containsAll(
                        Arrays.asList("/v1/media", "/v1/media/search", "/v1/clock", "/v1/maps"))
                && Collections.frequency((List<?>) result.get("routes"), "/v1/volume") == 1
                && Collections.frequency((List<?>) result.get("routes"), "/v1/media") == 1);
        expect("hello (A1) : access_version entier >= 0", result.get("access_version") instanceof Long
                && (Long) result.get("access_version") >= 0);
        expect("hello : a11y, listener, permissions", Boolean.FALSE.equals(result.get("a11y"))
                && Boolean.FALSE.equals(result.get("listener"))
                && Boolean.TRUE.equals(((Map<?, ?>) result.get("permissions")).get("SET_WALLPAPER")));
        expect("hello : nonce de requête différent -> 400", get(router, "/v1/hello?nonce=" + "f".repeat(32)).status == 400);
        expect("hello : sans nonce -> 400", get(router, "/v1/hello").status == 400);
        expect("hello : paramètre en plus -> 400", get(router, "/v1/hello?nonce=" + NONCE + "&x=1").status == 400);

        BridgeRouter.Reply battery = get(router, "/v1/battery");
        Map<?, ?> charge = result(battery);
        expect("batterie : clés et types Termux", battery.status == 200 && Long.valueOf(50).equals(charge.get("percentage"))
                && "CHARGING".equals(charge.get("status")) && "PLUGGED_AC".equals(charge.get("plugged"))
                && "GOOD".equals(charge.get("health")) && Double.valueOf(30.5).equals(charge.get("temperature")));
        expect("batterie : paramètre inattendu -> 400", get(router, "/v1/battery?x=1").status == 400);
        expect("GET avec corps -> 400", router.route(request("GET", "/v1/battery", "{}", null), NONCE).status == 400);

        expect("volume : 200 {level,max}", post(router, "/v1/volume", "{\"stream\":\"music\",\"level\":7}").status == 200
                && fake.lastStream == 3 && fake.lastLevel == 7);
        expect("volume : flux call -> STREAM_VOICE_CALL",
                post(router, "/v1/volume", "{\"stream\":\"call\",\"level\":1}").status == 200 && fake.lastStream == 0);
        String[] badVolumes = {"{\"stream\":\"radio\",\"level\":3}", "{\"stream\":\"music\",\"level\":-1}",
            "{\"stream\":\"music\",\"level\":1001}", "{\"stream\":\"music\",\"level\":2.5}",
            "{\"stream\":\"music\",\"level\":\"3\"}", "{\"stream\":\"music\"}", "{\"level\":3}",
            "{\"stream\":\"music\",\"level\":3,\"x\":1}", "[1]", "pas du json", "", "{\"stream\":null,\"level\":3}"};
        for (String body : badVolumes) {
            BridgeRouter.Reply reply = post(router, "/v1/volume", body);
            expect("volume refusé : " + (body.isEmpty() ? "(vide)" : body), reply.status == 400
                    && code(reply).equals("bad_request"));
        }
        fake.refuse = new PhoneActions.Failure("dnd", null);
        BridgeRouter.Reply dnd = post(router, "/v1/volume", "{\"stream\":\"ring\",\"level\":3}");
        expect("Ne pas déranger : 403 dnd", dnd.status == 403 && "dnd".equals(code(dnd)));
        fake.refuse = null;

        expect("lampe : 200 {on}", Boolean.TRUE.equals(result(post(router, "/v1/torch", "{\"on\":true}")).get("on")));
        expect("lampe : on non booléen -> 400", post(router, "/v1/torch", "{\"on\":1}").status == 400);
        fake.refuse = new PhoneActions.Failure("not_found", "Aucune lampe sur ce téléphone.");
        BridgeRouter.Reply noTorch = post(router, "/v1/torch", "{\"on\":false}");
        expect("pas de lampe : 404 not_found avec phrase", noTorch.status == 404
                && body(noTorch).contains("Aucune lampe"));
        fake.refuse = null;

        String max = "x".repeat(19_999) + "😀";
        expect("presse-papiers : 20 000 caractères acceptés (emoji = 1)",
                post(router, "/v1/clipboard", BridgeJson.write(Collections.singletonMap("text", max))).status == 200
                        && max.equals(fake.clip));
        expect("presse-papiers : 20 001 caractères refusés", post(router, "/v1/clipboard",
                BridgeJson.write(Collections.singletonMap("text", max + "y"))).status == 400);
        expect("presse-papiers : aucune route de lecture", get(router, "/v1/clipboard").status == 404);

        String png = Base64.getEncoder().encodeToString(new byte[] {(byte) 0x89, 'P', 'N', 'G'});
        expect("fond d'écran : 200, image décodée, écran de verrouillage", post(router, "/v1/wallpaper",
                "{\"image_base64\":\"" + png + "\",\"lockscreen\":true}").status == 200 && fake.wallpaperBytes == 4
                && fake.lock);
        expect("fond d'écran : base64 invalide -> 400", post(router, "/v1/wallpaper",
                "{\"image_base64\":\"@@@\",\"lockscreen\":false}").status == 400);
        expect("fond d'écran : image vide -> 400", post(router, "/v1/wallpaper",
                "{\"image_base64\":\"\",\"lockscreen\":false}").status == 400);
        fake.refuse = new PhoneActions.Failure("permission", "Fond d'écran");
        BridgeRouter.Reply permission = post(router, "/v1/wallpaper", "{\"image_base64\":\"" + png
                + "\",\"lockscreen\":false}");
        expect("permission manquante : 403, error = nom lisible", permission.status == 403
                && "permission".equals(code(permission)) && body(permission).contains("\"error\":\"Fond d'écran\""));
        fake.refuse = null;
        expect("limite du corps : 64 Kio, 16 Mio pour le fond d'écran",
                BridgeRouter.bodyLimit("POST", "/v1/torch") == 65536
                        && BridgeRouter.bodyLimit("POST", "/v1/wallpaper") == 16 * 1024 * 1024
                        && BridgeRouter.bodyLimit("GET", "/v1/wallpaper") == 65536);

        expect("POST sans JSON : 415 media_type", router.route(request("POST", "/v1/torch", "{\"on\":true}",
                "text/plain"), NONCE).status == 415);
        expect("POST JSON ; charset=utf-8 accepté", router.route(request("POST", "/v1/torch", "{\"on\":true}",
                "application/json; charset=utf-8"), NONCE).status == 200);
        expect("POST avec requête -> 400", router.route(request("POST", "/v1/torch?x=1", "{\"on\":true}",
                "application/json"), NONCE).status == 400);
        expect("méthode inattendue (GET /v1/torch) -> 404", get(router, "/v1/torch").status == 404);
        expect("méthode inconnue -> 404", router.route(request("PUT", "/v1/torch", "", null), NONCE).status == 404);

        reads(router, fake);
        sends(auth, fake);

        String[] later = {"/v1/state/", "/v1/STATE", "/v1/packages/", "/v1/screenshot/", "/v1/clipboard", "/",
            "/v1/battery/", "/v1/BATTERY", "/v1/contacts/", "/v1/CONTACTS", "/v1/call_log", "/v1/sms/send",
            "/v1/tap", "/v1/call", "/v1/app", "/v1/text"};
        for (String path : later) {
            expect("GET " + path + " -> 404", get(router, path).status == 404);
        }
        String[] laterPosts = {"/v1/sms/send/", "/v1/SMS/send", "/v1/sms-send", "/v1/tap/", "/v1/TAP", "/v1/swipes",
            "/v1/keyboard/input", "/v1/keyboard/key", "/v1/app/deep-link", "/v1/call/", "/v1/state",
            "/v1/packages", "/v1/screenshot", "/v1/hello", "/v1/battery", "/v1/contacts", "/v1/call-log", "/v1/sms",
            "/v1/notifications"};
        for (String path : laterPosts) {
            expect("POST " + path + " -> 404", post(router, path, "{}").status == 404);
        }

        fake.crash = true;
        BridgeRouter.Reply crash = get(router, "/v1/battery");
        expect("exception : 500 internal, classe seulement, aucun message", crash.status == 500
                && "internal".equals(code(crash)) && "IllegalStateException".equals(crash.failure)
                && !body(crash).contains("zorba"));
        fake.crash = false;
        fake.refuse = new PhoneActions.Failure("inconnu", "x");
        expect("code de refus hors contrat -> internal", "internal".equals(code(get(router, "/v1/battery"))));
        fake.refuse = null;

        mediaCases(fake, auth);

        System.out.println(failures == 0 ? "BridgeRouterCheck OK" : "BridgeRouterCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Lectures du sous-lot L3 à travers le routeur (formats détaillés : BridgeFormatCheck). */
    private static void reads(BridgeRouter router, Fake fake) throws Exception {
        fake.contacts = Arrays.asList(new PhoneRows.Contact("zoé Inventée", "0470 00 00 02"),
                new PhoneRows.Contact("Albert Fictif", "+32 470 00 00 01"));
        BridgeRouter.Reply contacts = get(router, "/v1/contacts");
        List<?> book = list(contacts);
        expect("contacts : 200, 2 entrées dans l'ordre du fournisseur (comme Termux), clés {name, number}",
                contacts.status == 200
                && book.size() == 2 && "zoé Inventée".equals(((Map<?, ?>) book.get(0)).get("name"))
                && ((Map<?, ?>) book.get(0)).keySet().equals(new HashSet<>(Arrays.asList("name", "number"))));
        expect("contacts : paramètre inattendu -> 400", get(router, "/v1/contacts?limit=5").status == 400);
        fake.contacts = Collections.emptyList();
        expect("contacts : carnet vide -> liste vide (vraie, 200)", get(router, "/v1/contacts").status == 200
                && list(get(router, "/v1/contacts")).isEmpty());

        List<PhoneRows.Call> calls = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            calls.add(new PhoneRows.Call(i % 2 == 0 ? "" : "Nom Inventé", "04700000" + (10 + i), 1 + i % 7,
                    1_700_000_000_000L + i * 60_000L, i, "1"));
        }
        fake.calls = calls;
        BridgeRouter.Reply log = get(router, "/v1/call-log?limit=5");
        List<?> entries = list(log);
        expect("journal : limit=5 transmis et appliqué, les 5 plus récents en ordre croissant", log.status == 200
                && fake.lastLimit == 5 && entries.size() == 5
                && "0470000017".equals(((Map<?, ?>) entries.get(0)).get("phone_number"))
                && "0470000021".equals(((Map<?, ?>) entries.get(4)).get("phone_number")));
        expect("journal : durée texte MM:SS", "00:11".equals(((Map<?, ?>) entries.get(4)).get("duration")));
        expect("journal : sans limit -> 30 (défaut de phone.py)", get(router, "/v1/call-log").status == 200
                && fake.lastLimit == 30);
        expect("journal : limit=500 accepté", get(router, "/v1/call-log?limit=500").status == 200
                && fake.lastLimit == 500);
        String[] badLimits = {"limit=0", "limit=501", "limit=-1", "limit=abc", "limit=", "limit=5&x=1", "x=5",
            "limit=5&limit=6", "limit=1e2", "limit=0005"};
        for (String query : badLimits) {
            BridgeRouter.Reply reply = get(router, "/v1/call-log?" + query);
            expect("journal : " + query + " -> 400 bad_request", reply.status == 400 && "bad_request".equals(code(reply)));
        }

        fake.sms = Arrays.asList(new PhoneRows.Sms("0470000031", 1, "texte inventé un", 1_700_000_000_000L, 3, true),
                new PhoneRows.Sms("0470000032", 2, "texte inventé deux", 1_700_000_100_000L, 4, false));
        BridgeRouter.Reply sms = get(router, "/v1/sms?limit=1");
        List<?> texts = list(sms);
        expect("SMS : limit=1, le plus récent, type sent", sms.status == 200 && fake.lastLimit == 1 && texts.size() == 1
                && "sent".equals(((Map<?, ?>) texts.get(0)).get("type")));
        expect("SMS : sans limit -> 50", get(router, "/v1/sms").status == 200 && fake.lastLimit == 50);
        expect("SMS : limit=501 -> 400", get(router, "/v1/sms?limit=501").status == 400);

        fake.notices = Collections.singletonList(new PhoneRows.Notice("0|org.exemple|5|null|10", 5, null, "org.exemple",
                "Titre inventé", "texte inventé", null, 1_700_000_000_000L));
        BridgeRouter.Reply notices = get(router, "/v1/notifications");
        expect("notifications : 200, 1 entrée, sans lignes -> pas de clé lines, group vide", notices.status == 200
                && list(notices).size() == 1 && !((Map<?, ?>) list(notices).get(0)).containsKey("lines")
                && "".equals(((Map<?, ?>) list(notices).get(0)).get("group")));
        expect("notifications : paramètre inattendu -> 400", get(router, "/v1/notifications?x=1").status == 400);

        String[][] refusals = {{"/v1/contacts", "Contacts"}, {"/v1/call-log?limit=5", "Journal d'appels"},
            {"/v1/sms?limit=5", "SMS"}};
        for (String[] row : refusals) {
            fake.refuse = new PhoneActions.Failure("permission", row[1]);
            BridgeRouter.Reply reply = get(router, row[0]);
            expect("permission absente " + row[0] + " : 403 permission, nom lisible, pas de liste",
                    reply.status == 403 && "permission".equals(code(reply))
                            && body(reply).contains("\"error\":" + BridgeJson.write(row[1]))
                            && !body(reply).contains("\"result\""));
        }
        fake.refuse = new PhoneActions.Failure("listener_off", null);
        BridgeRouter.Reply off = get(router, "/v1/notifications");
        expect("écouteur non relié : 503 listener_off, pas de liste", off.status == 503
                && "listener_off".equals(code(off)) && !body(off).contains("\"result\""));
        fake.refuse = null;
        fake.crash = true;
        BridgeRouter.Reply crash = get(router, "/v1/sms?limit=5");
        expect("lecture qui plante : 500 internal sans message", crash.status == 500 && "internal".equals(code(crash))
                && !body(crash).contains("zorba"));
        fake.crash = false;
        fake.calls = null;
        expect("lecture qui rend null : 500 internal (jamais [] trompeur)", get(router, "/v1/call-log").status == 500);
        fake.calls = Collections.emptyList();
    }

    /** Envoi de SMS du sous-lot L4 à travers le routeur (règles détaillées : SmsRulesCheck). */
    private static void sends(BridgeAuth auth, Fake fake) throws Exception {
        BridgeRouter router = new BridgeRouter(fake, "1.21", auth, ZoneOffset.UTC, new SmsRules.Ledger(64));
        int[] serial = {0};
        java.util.function.Function<String, BridgeRouter.Reply> send = body -> {
            try {
                return router.route(request("POST", "/v1/sms/send", body, "application/json"),
                        String.format("%032x", 0x5a5a0000 + ++serial[0]));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };

        fake.smsCalls = 0;
        BridgeRouter.Reply ok = send.apply("{\"number\":\"+32 (470) 00.00-01\",\"text\":\"Texte inventé court\"}");
        expect("SMS : 200 {parts:1}, numéro nettoyé, une seule partie", ok.status == 200
                && Long.valueOf(1).equals(result(ok).get("parts")) && result(ok).size() == 1
                && "+32470000001".equals(fake.smsNumber) && fake.smsParts.size() == 1 && fake.smsCalls == 1);
        expect("SMS : texte transmis tel quel", "Texte inventé court".equals(fake.smsParts.get(0)));

        String long161 = "a".repeat(161);
        BridgeRouter.Reply multi = send.apply(BridgeJson.write(sms("0470000001", long161)));
        expect("SMS : 161 caractères GSM -> 2 parties (153 + 8)", multi.status == 200
                && Long.valueOf(2).equals(result(multi).get("parts")) && fake.smsParts.size() == 2
                && fake.smsParts.get(0).length() == 153 && String.join("", fake.smsParts).equals(long161));
        String accents = "ç".repeat(71);
        BridgeRouter.Reply ucs = send.apply(BridgeJson.write(sms("0470000001", accents)));
        expect("SMS : 71 caractères hors GSM -> 2 parties UCS-2 (67 + 4)", ucs.status == 200
                && Long.valueOf(2).equals(result(ucs).get("parts")) && fake.smsParts.get(0).length() == 67);
        String max = "ê".repeat(1600);
        expect("SMS : 1 600 caractères acceptés", send.apply(BridgeJson.write(sms("0470000001", max))).status == 200);

        int before = fake.smsCalls;
        String[] badNumbers = {"*123#", "#31#0470000001", "12*34", "1", "+", "", "   ", "+32 470 abc",
            "++32470000001", "0".repeat(21), "0470000001;", "tel:0470000001", "0470\n000001", "0470/000001",
            "\u0660\u0664\u0667\u0660"};
        for (String number : badNumbers) {
            BridgeRouter.Reply reply = send.apply(BridgeJson.write(sms(number, "texte inventé")));
            expect("SMS : numéro refusé (" + number.length() + " car.) -> 400", reply.status == 400
                    && "bad_request".equals(code(reply)) && (number.trim().length() < 4 || !body(reply).contains(number)));
        }
        String[] badBodies = {BridgeJson.write(sms("0470000001", "")), BridgeJson.write(sms("0470000001", "   ")),
            BridgeJson.write(sms("0470000001", max + "x")), "{\"number\":\"0470000001\"}", "{\"text\":\"x\"}",
            "{\"number\":470000001,\"text\":\"x\"}", "{\"number\":\"0470000001\",\"text\":5}",
            "{\"number\":\"0470000001\",\"text\":\"x\",\"retry\":true}", "[]", "pas du json"};
        for (String body : badBodies) {
            BridgeRouter.Reply reply = send.apply(body);
            expect("SMS : corps refusé (" + Math.min(body.length(), 40) + " car.) -> 400", reply.status == 400
                    && "bad_request".equals(code(reply)));
        }
        expect("SMS : aucun envoi pour une requête refusée", fake.smsCalls == before);
        expect("SMS : numéro accepté aux bornes (2 et 20 chiffres, + en tête)",
                send.apply(BridgeJson.write(sms("12", "x"))).status == 200
                        && send.apply(BridgeJson.write(sms("+" + "9".repeat(20), "x"))).status == 200);

        String nonce = "abcdef0123456789abcdef0123456789";
        before = fake.smsCalls;
        BridgeRouter.Reply first = router.route(request("POST", "/v1/sms/send",
                BridgeJson.write(sms("0470000001", "texte inventé")), "application/json"), nonce);
        BridgeRouter.Reply again = router.route(request("POST", "/v1/sms/send",
                BridgeJson.write(sms("0470000001", "texte inventé")), "application/json"), nonce);
        expect("pas de rejeu : même identifiant -> 401 signature, un seul envoi", first.status == 200
                && again.status == 401 && "signature".equals(code(again)) && fake.smsCalls == before + 1);
        BridgeRouter twin = new BridgeRouter(fake, "1.21", auth, ZoneOffset.UTC);
        BridgeRouter rebuilt = new BridgeRouter(fake, "1.21", auth, ZoneOffset.UTC);
        String shared = "44444444444444444444444444444444";
        before = fake.smsCalls;
        twin.route(request("POST", "/v1/sms/send", BridgeJson.write(sms("0470000001", "x")), "application/json"), shared);
        BridgeRouter.Reply afterRebuild = rebuilt.route(request("POST", "/v1/sms/send",
                BridgeJson.write(sms("0470000001", "x")), "application/json"), shared);
        expect("pas de rejeu : routeur recréé (registre du processus) -> 401, un seul envoi",
                afterRebuild.status == 401 && fake.smsCalls == before + 1);

        fake.refuse = new PhoneActions.Failure("timeout", SmsRules.TIMEOUT_TEXT);
        String late = "11111111111111111111111111111111";
        before = fake.smsCalls;
        BridgeRouter.Reply timeout = router.route(request("POST", "/v1/sms/send",
                BridgeJson.write(sms("0470000001", "texte inventé")), "application/json"), late);
        fake.refuse = null;
        BridgeRouter.Reply retry = router.route(request("POST", "/v1/sms/send",
                BridgeJson.write(sms("0470000001", "texte inventé")), "application/json"), late);
        expect("pas de rejeu : délai -> 504 timeout, un seul appel au téléphone", timeout.status == 504
                && "timeout".equals(code(timeout)) && fake.smsCalls == before + 1);
        expect("pas de rejeu : même identifiant après un délai -> 401, aucun nouvel envoi", retry.status == 401
                && fake.smsCalls == before + 1);
        fake.refuse = new PhoneActions.Failure("internal", SmsRules.failureText(4));
        before = fake.smsCalls;
        BridgeRouter.Reply network = send.apply(BridgeJson.write(sms("0470000001", "texte inventé")));
        fake.refuse = null;
        expect("refus du réseau : 500 internal avec phrase, un seul appel", network.status == 500
                && "internal".equals(code(network)) && body(network).contains("pas de réseau")
                && fake.smsCalls == before + 1);

        fake.refuse = new PhoneActions.Failure("permission", "Envoi de SMS");
        BridgeRouter.Reply denied = send.apply(BridgeJson.write(sms("0470000001", "texte inventé")));
        fake.refuse = null;
        expect("permission absente : 403 permission, nom lisible, pas de résultat", denied.status == 403
                && "permission".equals(code(denied)) && body(denied).contains("\"error\":\"Envoi de SMS\"")
                && !body(denied).contains("\"result\""));
        fake.crash = true;
        BridgeRouter.Reply crash = send.apply(BridgeJson.write(sms("0470000001", "texte inventé")));
        fake.crash = false;
        expect("envoi qui plante : 500 internal, classe seulement", crash.status == 500
                && "IllegalStateException".equals(crash.failure) && !body(crash).contains("zorba"));
        expect("SMS : GET -> 404 (aucune lecture sur cette route)", get(router, "/v1/sms/send").status == 404);
        expect("SMS : requête en plus -> 400", router.route(request("POST", "/v1/sms/send?x=1",
                BridgeJson.write(sms("0470000001", "x")), "application/json"), "22222222222222222222222222222222")
                .status == 400);
        expect("SMS : sans JSON -> 415", router.route(request("POST", "/v1/sms/send",
                BridgeJson.write(sms("0470000001", "x")), "text/plain"), "33333333333333333333333333333333")
                .status == 415);
    }

    private static Map<String, Object> sms(String number, String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("number", number);
        body.put("text", text);
        return body;
    }

    // ------------------------------------------------------------------ 1.52 : média, horloge, guidage, niveaux

    /**
     * Aiguillage par méthode (GET puis POST sur /v1/media, GET puis POST sur /v1/volume, autre méthode -> 400
     * bad_request, jamais 404), schémas exacts et bornes des routes de la 1.52, verrouillage, refus rendus tels quels.
     */
    private static void mediaCases(Fake fake, BridgeAuth auth) throws Exception {
        FakeMedia media = new FakeMedia();
        BridgeRouter router = new BridgeRouter(fake, ScreenActions.OFF, AccessActions.NONE, media,
                ScreenRules.PROCESS_WINDOW, "1.52", auth, ZoneOffset.UTC, new SmsRules.Ledger(64));

        // aiguillage par méthode
        BridgeRouter.Reply state = get(router, "/v1/media");
        Map<?, ?> st = result(state);
        expect("média : GET /v1/media -> 200 état", state.status == 200 && Boolean.TRUE.equals(st.get("active"))
                && "playing".equals(st.get("state")) && media.stateCalls == 1 && media.controlCalls == 0);
        BridgeRouter.Reply control = post(router, "/v1/media", "{\"action\":\"pause\"}");
        expect("média : POST /v1/media -> 200 {state, package}", control.status == 200
                && "paused".equals(result(control).get("state")) && "pause".equals(media.lastAction)
                && media.stateCalls == 1 && media.controlCalls == 1);
        BridgeRouter.Reply levels = get(router, "/v1/volume");
        Map<?, ?> lv = result(levels);
        expect("volume : GET /v1/volume -> niveaux music, ring, alarm", levels.status == 200
                && lv.keySet().equals(new HashSet<Object>(Arrays.asList("music", "ring", "alarm")))
                && ((Map<?, ?>) lv.get("music")).get("max") instanceof Long && media.levelCalls == 1);
        fake.lastStream = -1;
        BridgeRouter.Reply set = post(router, "/v1/volume", "{\"stream\":\"music\",\"level\":4}");
        expect("volume : POST /v1/volume reste l'écriture (aucun appel de lecture)", set.status == 200
                && fake.lastStream == 3 && media.levelCalls == 1);
        for (String method : new String[] {"PUT", "DELETE", "PATCH", "HEAD"}) {
            for (String path : new String[] {"/v1/media", "/v1/volume"}) {
                BridgeRouter.Reply other = router.route(request(method, path, "", null), NONCE);
                expect(method + " " + path + " -> 400 bad_request (pas 404)", other.status == 400
                        && "bad_request".equals(code(other)));
            }
        }
        expect("autre méthode sur un chemin à méthode unique : 404", router.route(request("PUT", "/v1/clock", "", null),
                NONCE).status == 404 && get(router, "/v1/clock").status == 404 && get(router, "/v1/maps").status == 404
                && get(router, "/v1/media/search").status == 404);
        expect("known : /v1/media et /v1/volume en GET et en POST", BridgeRouter.known("GET", "/v1/media")
                && BridgeRouter.known("POST", "/v1/media") && BridgeRouter.known("GET", "/v1/volume")
                && BridgeRouter.known("POST", "/v1/volume") && !BridgeRouter.known("PUT", "/v1/media")
                && BridgeRouter.known("POST", "/v1/clock") && !BridgeRouter.known("GET", "/v1/clock"));
        expect("GET /v1/media : paramètre ou corps -> 400", get(router, "/v1/media?x=1").status == 400
                && get(router, "/v1/volume?x=1").status == 400
                && router.route(request("GET", "/v1/media", "{}", null), NONCE).status == 400);

        // télécommande
        for (String bad : new String[] {"{}", "{\"action\":\"stop\"}", "{\"action\":3}", "{\"action\":\"play\",\"x\":1}",
                "{\"action\":\"PLAY\"}", "[]"}) {
            expect("média : corps refusé " + bad, post(router, "/v1/media", bad).status == 400);
        }
        for (String action : new String[] {"play", "pause", "toggle", "next", "previous"}) {
            expect("média : action " + action, post(router, "/v1/media", "{\"action\":\"" + action + "\"}").status == 200);
        }
        media.refuse = new PhoneActions.Failure("no_media", "Rien ne joue.");
        BridgeRouter.Reply none = post(router, "/v1/media", "{\"action\":\"next\"}");
        expect("média : aucune session -> 409 no_media", none.status == 409 && "no_media".equals(code(none)));
        media.refuse = new PhoneActions.Failure("listener_off", null);
        BridgeRouter.Reply off = get(router, "/v1/media");
        expect("média : accès aux notifications absent -> 503 listener_off + need", off.status == 503
                && "listener_off".equals(code(off)) && "notifications".equals(envelope(off).get("need")));
        expect("média : POST aussi -> 503", post(router, "/v1/media", "{\"action\":\"play\"}").status == 503);
        media.refuse = null;
        media.locked = true;
        expect("média : verrouillé, la télécommande reste permise", get(router, "/v1/media").status == 200
                && post(router, "/v1/media", "{\"action\":\"play\"}").status == 200);
        expect("volume : verrouillé, la lecture des niveaux reste permise", get(router, "/v1/volume").status == 200);

        // recherche (verrouillé : la voie « session » passe ; le refus 423 des voies intent et default vient de l'app)
        BridgeRouter.Reply search = post(router, "/v1/media/search", "{\"query\":\"Stromae\",\"package\":\"\"}");
        expect("recherche : 200 {via, package}, permise verrouillé", search.status == 200
                && "session".equals(result(search).get("via")) && "Stromae".equals(media.lastQuery)
                && "".equals(media.lastPackage));
        for (String bad : new String[] {"{}", "{\"query\":\"a\"}", "{\"package\":\"\"}",
                "{\"query\":\"\",\"package\":\"\"}", "{\"query\":\"   \",\"package\":\"\"}",
                "{\"query\":\"a\",\"package\":\"mauvais\"}", "{\"query\":\"a\",\"package\":\"\",\"x\":1}",
                "{\"query\":\"a\\nb\",\"package\":\"\"}", "{\"query\":1,\"package\":\"\"}",
                "{\"query\":\"" + "x".repeat(201) + "\",\"package\":\"\"}"}) {
            expect("recherche : corps refusé " + (bad.length() > 60 ? bad.substring(0, 60) : bad),
                    post(router, "/v1/media/search", bad).status == 400);
        }
        expect("recherche : 200 caractères permis", post(router, "/v1/media/search",
                "{\"query\":\"" + "x".repeat(200) + "\",\"package\":\"com.spotify.music\"}").status == 200
                && "com.spotify.music".equals(media.lastPackage));
        for (String[] refusal : new String[][] {{"no_app", "404"}, {"locked", "423"}, {"a11y_off", "503"},
                {"listener_off", "503"}, {"blocked", "403"}}) {
            media.refuse = new PhoneActions.Failure(refusal[0], null);
            BridgeRouter.Reply reply = post(router, "/v1/media/search", "{\"query\":\"a\",\"package\":\"\"}");
            expect("recherche : refus " + refusal[0] + " -> " + refusal[1], reply.status == Integer.parseInt(refusal[1])
                    && refusal[0].equals(code(reply)));
        }
        media.refuse = null;
        media.locked = false;

        // horloge
        BridgeRouter.Reply timer = post(router, "/v1/clock",
                "{\"kind\":\"timer\",\"seconds\":300,\"hour\":0,\"minute\":0,\"label\":\"pâtes\",\"skip_ui\":true}");
        expect("horloge : minuteur 200 {kind}", timer.status == 200 && "timer".equals(result(timer).get("kind"))
                && media.lastPlan != null && media.lastPlan.lengthSeconds == 300 && media.lastPlan.skipUi);
        BridgeRouter.Reply alarm = post(router, "/v1/clock",
                "{\"kind\":\"alarm\",\"seconds\":0,\"hour\":7,\"minute\":30,\"label\":\"\",\"skip_ui\":false}");
        expect("horloge : alarme 200", alarm.status == 200 && media.lastPlan.hour == 7 && media.lastPlan.minute == 30
                && !media.lastPlan.skipUi);
        expect("horloge : champs facultatifs absents : défauts (skip_ui vrai)",
                post(router, "/v1/clock", "{\"kind\":\"timer\",\"seconds\":10}").status == 200 && media.lastPlan.skipUi
                && media.lastPlan.message.isEmpty());
        for (String bad : new String[] {"{}", "{\"kind\":\"calendar\",\"seconds\":5}", "{\"kind\":\"timer\"}",
                "{\"kind\":\"timer\",\"seconds\":0}", "{\"kind\":\"timer\",\"seconds\":86401}",
                "{\"kind\":\"timer\",\"seconds\":-1}", "{\"kind\":\"timer\",\"seconds\":5,\"x\":1}",
                "{\"kind\":\"timer\",\"seconds\":\"5\"}", "{\"kind\":\"alarm\",\"hour\":7}",
                "{\"kind\":\"alarm\",\"minute\":7}", "{\"kind\":\"alarm\",\"hour\":24,\"minute\":0}",
                "{\"kind\":\"alarm\",\"hour\":0,\"minute\":60}", "{\"kind\":\"alarm\",\"hour\":-1,\"minute\":0}",
                "{\"kind\":\"timer\",\"seconds\":5,\"label\":\"" + "x".repeat(41) + "\"}",
                "{\"kind\":\"timer\",\"seconds\":5,\"label\":\"a\\nb\"}", "{\"kind\":\"timer\",\"seconds\":5,\"skip_ui\":1}",
                "{\"kind\":\"timer\",\"seconds\":5,\"hour\":24}"}) {
            expect("horloge : corps refusé " + bad, post(router, "/v1/clock", bad).status == 400);
        }
        expect("horloge : 40 caractères d'étiquette permis", post(router, "/v1/clock",
                "{\"kind\":\"timer\",\"seconds\":5,\"label\":\"" + "x".repeat(40) + "\"}").status == 200);
        media.locked = true;
        BridgeRouter.Reply lockedTimer = post(router, "/v1/clock", "{\"kind\":\"timer\",\"seconds\":5,\"skip_ui\":false}");
        expect("horloge : verrouillé et skip_ui faux -> 423 locked", lockedTimer.status == 423
                && "locked".equals(code(lockedTimer)));
        media.lastPlan = null;
        expect("horloge : verrouillé et skip_ui vrai -> permis (À MESURER)", post(router, "/v1/clock",
                "{\"kind\":\"timer\",\"seconds\":5,\"skip_ui\":true}").status == 200 && media.lastPlan != null);
        media.locked = false;
        media.refuse = new PhoneActions.Failure("permission", "Alarme");
        BridgeRouter.Reply noPermission = post(router, "/v1/clock", "{\"kind\":\"timer\",\"seconds\":5}");
        expect("horloge : SecurityException -> 403 permission SANS champ need", noPermission.status == 403
                && "permission".equals(code(noPermission)) && !envelope(noPermission).containsKey("need"));
        for (String[] refusal : new String[][] {{"no_app", "404"}, {"a11y_off", "503"}}) {
            media.refuse = new PhoneActions.Failure(refusal[0], null);
            BridgeRouter.Reply reply = post(router, "/v1/clock", "{\"kind\":\"timer\",\"seconds\":5}");
            expect("horloge : refus " + refusal[0] + " -> " + refusal[1], reply.status == Integer.parseInt(refusal[1]));
        }
        media.refuse = null;

        // 1.61 (D3) : touche Lecture, « play » seulement, permise verrouillé
        media.locked = true;
        BridgeRouter.Reply key = post(router, "/v1/media/key", "{\"action\":\"play\"}");
        expect("touche lecture : 200 {via: key}, permise verrouillé", key.status == 200 && "key".equals(result(key).get("via")));
        media.locked = false;
        for (String bad : new String[] {"{}", "{\"action\":\"pause\"}", "{\"action\":\"next\"}", "{\"action\":\"PLAY\"}",
                "{\"action\":\"\"}", "{\"action\":\"play\",\"x\":1}"}) {
            expect("touche lecture : corps refusé " + bad, post(router, "/v1/media/key", bad).status == 400);
        }

        // guidage
        BridgeRouter.Reply maps = post(router, "/v1/maps", "{\"query\":\"Gare du Midi\",\"mode\":\"w\"}");
        expect("guidage : 200 {via}", maps.status == 200 && "maps".equals(result(maps).get("via"))
                && "w".equals(media.lastMode) && "Gare du Midi".equals(media.lastQuery));
        for (String bad : new String[] {"{}", "{\"query\":\"a\"}", "{\"mode\":\"d\"}", "{\"query\":\"a\",\"mode\":\"x\"}",
                "{\"query\":\"a\",\"mode\":\"\"}", "{\"query\":\"\",\"mode\":\"d\"}", "{\"query\":\"a\",\"mode\":\"d\",\"y\":1}",
                "{\"query\":\"" + "x".repeat(201) + "\",\"mode\":\"d\"}", "{\"query\":\"a\\u0000\",\"mode\":\"d\"}"}) {
            expect("guidage : corps refusé " + (bad.length() > 60 ? bad.substring(0, 60) : bad),
                    post(router, "/v1/maps", bad).status == 400);
        }
        media.locked = true;
        BridgeRouter.Reply lockedMaps = post(router, "/v1/maps", "{\"query\":\"a\",\"mode\":\"d\"}");
        expect("guidage : verrouillé -> 423 locked", lockedMaps.status == 423 && "locked".equals(code(lockedMaps)));
        media.locked = false;
        for (String[] refusal : new String[][] {{"no_app", "404"}, {"a11y_off", "503"}}) {
            media.refuse = new PhoneActions.Failure(refusal[0], null);
            BridgeRouter.Reply reply = post(router, "/v1/maps", "{\"query\":\"a\",\"mode\":\"d\"}");
            expect("guidage : refus " + refusal[0] + " -> " + refusal[1], reply.status == Integer.parseInt(refusal[1]));
        }
        media.refuse = null;
        media.crash = true;
        BridgeRouter.Reply crash = get(router, "/v1/media");
        expect("média : exception -> 500 internal sans message", crash.status == 500 && "internal".equals(code(crash))
                && !body(crash).contains("zorba"));
        media.crash = false;

        // sans média (ponts de bancs plus anciens, MediaActions.OFF) : jamais de plantage, 404 propre
        BridgeRouter bare = new BridgeRouter(fake, "1.52", auth, ZoneOffset.UTC, new SmsRules.Ledger(8));
        expect("sans média : GET /v1/media -> 404, POST /v1/maps -> 404", get(bare, "/v1/media").status == 404
                && post(bare, "/v1/maps", "{\"query\":\"a\",\"mode\":\"d\"}").status == 404);
    }

    /** Faux média : retient les derniers arguments ; `refuse` / `crash` / `locked` simulent les cas. */
    static final class FakeMedia implements MediaActions {
        int stateCalls;
        int controlCalls;
        int levelCalls;
        String lastAction;
        String lastQuery;
        String lastPackage;
        String lastMode;
        ClockPlans.Plan lastPlan;
        boolean locked;
        boolean crash;
        PhoneActions.Failure refuse;

        private void maybeFail() throws PhoneActions.Failure {
            if (crash) {
                throw new IllegalStateException("zorba secret");
            }
            if (refuse != null) {
                throw refuse;
            }
        }

        @Override
        public boolean locked() {
            return locked;
        }

        @Override
        public Map<String, Object> state() throws PhoneActions.Failure {
            maybeFail();
            stateCalls++;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("active", Boolean.TRUE);
            out.put("state", "playing");
            out.put("package", MediaRules.DEFAULT_PACKAGE);
            out.put("app", "YT Music");
            out.put("title", "t");
            out.put("artist", "a");
            out.put("position_s", 12L);
            out.put("duration_s", 200L);
            return out;
        }

        @Override
        public Map<String, Object> control(String action) throws PhoneActions.Failure {
            maybeFail();
            controlCalls++;
            lastAction = action;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("state", MediaRules.stateAfter(action, "playing"));
            out.put("package", MediaRules.DEFAULT_PACKAGE);
            return out;
        }

        @Override
        public Map<String, Object> search(String query, String packageName) throws PhoneActions.Failure {
            maybeFail();
            lastQuery = query;
            lastPackage = packageName;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("via", "session");
            out.put("package", MediaRules.targetPackage(packageName));
            return out;
        }

        @Override
        public Map<String, Object> volumeLevels() throws PhoneActions.Failure {
            maybeFail();
            levelCalls++;
            Map<String, Object> out = new LinkedHashMap<>();
            for (String stream : new String[] {"music", "ring", "alarm"}) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("level", 5L);
                one.put("max", 15L);
                out.put(stream, one);
            }
            return out;
        }

        @Override
        public Map<String, Object> clock(ClockPlans.Plan plan) throws PhoneActions.Failure {
            maybeFail();
            lastPlan = plan;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("kind", plan.kind);
            out.put("confirmed", "inconnu");
            return out;
        }

        @Override
        public Map<String, Object> maps(String query, String mode) throws PhoneActions.Failure {
            maybeFail();
            lastQuery = query;
            lastMode = mode;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("via", "maps");
            out.put("confirmed", "oui");
            return out;
        }

        @Override
        public Map<String, Object> mediaKey() throws PhoneActions.Failure {
            maybeFail();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("via", "key");
            return out;
        }
    }

    private static List<?> list(BridgeRouter.Reply reply) throws Exception {
        Map<?, ?> envelope = envelope(reply);
        Object result = envelope.get("result");
        return "success".equals(envelope.get("status")) && result instanceof List ? (List<?>) result
                : Collections.emptyList();
    }

    private static BridgeHttp.Request request(String method, String target, String body, String contentType)
            throws Exception {
        String head = method + " " + target + " HTTP/1.1\r\nHost: 127.0.0.1:8766\r\n"
                + (contentType == null ? "" : "Content-Type: " + contentType + "\r\n") + "\r\n";
        BridgeHttp.Head parsed = BridgeHttp.readHead(new ByteArrayInputStream(head.getBytes(StandardCharsets.US_ASCII)));
        return new BridgeHttp.Request(parsed, body.getBytes(StandardCharsets.UTF_8));
    }

    private static BridgeRouter.Reply get(BridgeRouter router, String target) throws Exception {
        return router.route(request("GET", target, "", null), NONCE);
    }

    private static BridgeRouter.Reply post(BridgeRouter router, String target, String body) throws Exception {
        return router.route(request("POST", target, body, "application/json"), NONCE);
    }

    private static String body(BridgeRouter.Reply reply) {
        return new String(reply.body, StandardCharsets.UTF_8);
    }

    private static Map<?, ?> envelope(BridgeRouter.Reply reply) throws Exception {
        return (Map<?, ?>) BridgeJson.parse(reply.body);
    }

    private static Map<?, ?> result(BridgeRouter.Reply reply) throws Exception {
        Map<?, ?> envelope = envelope(reply);
        return "success".equals(envelope.get("status")) ? (Map<?, ?>) envelope.get("result") : Collections.emptyMap();
    }

    private static String code(BridgeRouter.Reply reply) throws Exception {
        Map<?, ?> envelope = envelope(reply);
        return "error".equals(envelope.get("status")) ? String.valueOf(envelope.get("code")) : "";
    }

    /** Faux téléphone qui retient les derniers arguments ; `refuse` / `crash` simulent les échecs. */
    static final class Fake implements PhoneActions {
        int lastStream = -1;
        int lastLevel = -1;
        String clip;
        int wallpaperBytes;
        boolean lock;
        PhoneActions.Failure refuse;
        boolean crash;

        private void maybeFail() throws Failure {
            if (crash) {
                throw new IllegalStateException("zorba secret");
            }
            if (refuse != null) {
                throw refuse;
            }
        }

        @Override
        public Map<String, Object> battery() throws Failure {
            maybeFail();
            return BridgeFormat.battery(50, 100, 2, 1, 2, 305);
        }

        @Override
        public Map<String, Object> setVolume(int streamType, int level) throws Failure {
            maybeFail();
            lastStream = streamType;
            lastLevel = level;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("level", (long) Math.min(level, 15));
            out.put("max", 15L);
            return out;
        }

        @Override
        public Map<String, Object> torch(boolean on) throws Failure {
            maybeFail();
            return Collections.singletonMap("on", (Object) on);
        }

        @Override
        public void setClipboard(String text) throws Failure {
            maybeFail();
            clip = text;
        }

        @Override
        public void setWallpaper(byte[] image, boolean lockscreen) throws Failure {
            maybeFail();
            wallpaperBytes = image.length;
            lock = lockscreen;
        }

        List<PhoneRows.Contact> contacts = Collections.emptyList();
        List<PhoneRows.Call> calls = Collections.emptyList();
        List<PhoneRows.Sms> sms = Collections.emptyList();
        List<PhoneRows.Notice> notices = Collections.emptyList();
        int lastLimit = -1;

        @Override
        public List<PhoneRows.Contact> contacts() throws Failure {
            maybeFail();
            return contacts;
        }

        @Override
        public List<PhoneRows.Call> callLog(int limit) throws Failure {
            maybeFail();
            lastLimit = limit;
            return calls;
        }

        @Override
        public List<PhoneRows.Sms> smsList(int limit) throws Failure {
            maybeFail();
            lastLimit = limit;
            return sms;
        }

        @Override
        public List<PhoneRows.Notice> notifications() throws Failure {
            maybeFail();
            return notices;
        }

        int smsCalls;
        String smsNumber;
        List<String> smsParts = Collections.emptyList();

        @Override
        public int sendSms(String number, List<String> parts) throws Failure {
            smsCalls++;
            maybeFail();
            smsNumber = number;
            smsParts = new ArrayList<>(parts);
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
