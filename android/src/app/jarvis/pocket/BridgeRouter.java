package app.jarvis.pocket;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Routes du pont (java pur), appelées seulement pour une requête déjà bien signée (BridgeServer).
 * Sous-lot L2 : /v1/hello et les fonctions sans risque (batterie, volume, lampe, presse-papiers en écriture,
 * fond d'écran). Sous-lot L3 : lectures (contacts, journal d'appels, SMS, notifications), au format de Termux:API
 * (BridgeFormat), permises écran verrouillé comme avec Termux. Sous-lot L4 : envoi de SMS (numéro et longueur validés
 * ici, découpage par SmsRules, une requête ne part qu'une fois, aucun nouvel essai). Sous-lot L5 : écran, gestes, apps,
 * liens, appel et capture par le service d'accessibilité de Jarvis ({@link ScreenRoutes} : verrouillage, liste noire et
 * bornes y sont vérifiés ; lot 4 et R0 : gardes des écrans de permission, des Réglages et du volet). Lot 4, A1 :
 * état des accès et ouverture de leur page ({@link AccessRoutes}). Les cartes d'accord restent côté serveur
 * (policy.py) : le pont n'en invente pas.
 * Chaque corps est validé contre un schéma exact (clés attendues seulement, types stricts, bornes).
 */
final class BridgeRouter {
    static final int PROTOCOL_VERSION = 1;
    static final String HELLO = "/v1/hello";
    static final String BATTERY = "/v1/battery";
    static final String VOLUME = "/v1/volume";
    static final String TORCH = "/v1/torch";
    static final String CLIPBOARD = "/v1/clipboard";
    static final String WALLPAPER = "/v1/wallpaper";
    static final String CONTACTS = "/v1/contacts";
    static final String CALL_LOG = "/v1/call-log";
    static final String SMS = "/v1/sms";
    static final String NOTIFICATIONS = "/v1/notifications";
    static final String SMS_SEND = "/v1/sms/send";
    static final String STATE = ScreenRoutes.STATE;
    static final String TAP = ScreenRoutes.TAP;
    static final String SWIPE = ScreenRoutes.SWIPE;
    static final String TEXT = ScreenRoutes.TEXT;
    static final String GLOBAL = ScreenRoutes.GLOBAL;
    static final String KEY = ScreenRoutes.KEY;
    static final String PACKAGES = ScreenRoutes.PACKAGES;
    static final String APP = ScreenRoutes.APP;
    static final String LINK = ScreenRoutes.LINK;
    static final String CALL = ScreenRoutes.CALL;
    static final String SCREENSHOT = ScreenRoutes.SCREENSHOT;
    static final String ACCESS = AccessRoutes.ACCESS;
    static final String ACCESS_OPEN = AccessRoutes.OPEN;
    static final String MEDIA = MediaRoutes.MEDIA;
    static final String MEDIA_SEARCH = MediaRoutes.MEDIA_SEARCH;
    static final String MEDIA_KEY = MediaRoutes.MEDIA_KEY;
    static final String CLOCK = MediaRoutes.CLOCK;
    static final String MAPS = MediaRoutes.MAPS;
    /** Identifiants d'envoi (SMS) et d'appel retenus (X-Bridge-Nonce) : bien plus que les requêtes possibles en 10 s d'horloge. */
    static final int SMS_LEDGER_CAPACITY = 1024;
    /** Registre partagé par le processus : un routeur recréé ne renvoie pas un SMS déjà accepté. */
    private static final SmsRules.Ledger PROCESS_SMS_LEDGER = new SmsRules.Ledger(SMS_LEDGER_CAPACITY);
    /** Valeurs de `limit` quand la requête n'en porte pas (mêmes défauts que phone.py). */
    static final int CALL_LOG_DEFAULT_LIMIT = 30;
    static final int SMS_DEFAULT_LIMIT = 50;

    /** Routes annoncées par hello (sans /v1/hello) : ce que cette version de l'app sert. */
    static final List<String> ROUTES = Collections.unmodifiableList(
            Arrays.asList(BATTERY, VOLUME, TORCH, CLIPBOARD, WALLPAPER, CONTACTS, CALL_LOG, SMS, NOTIFICATIONS,
                    SMS_SEND, STATE, TAP, SWIPE, TEXT, GLOBAL, KEY, PACKAGES, APP, LINK, CALL, SCREENSHOT, ACCESS,
                    ACCESS_OPEN, MEDIA, MEDIA_SEARCH, MEDIA_KEY, CLOCK, MAPS));
    /** /v1/media et /v1/volume servent GET ET POST : ils sont dans GETS et dans POSTS, le routeur aiguille selon la méthode. */
    private static final Set<String> GETS = new HashSet<>(Arrays.asList(HELLO, BATTERY, CONTACTS, CALL_LOG, SMS,
            NOTIFICATIONS, STATE, PACKAGES, SCREENSHOT, ACCESS, MEDIA, VOLUME));
    private static final Set<String> MEDIA_POSTS = new HashSet<>(Arrays.asList(MEDIA, MEDIA_SEARCH, MEDIA_KEY, CLOCK, MAPS));
    private static final Set<String> SCREEN_GETS = new HashSet<>(Arrays.asList(STATE, PACKAGES, SCREENSHOT));
    private static final Set<String> SCREEN_POSTS = new HashSet<>(
            Arrays.asList(TAP, SWIPE, TEXT, GLOBAL, KEY, APP, LINK, CALL));
    private static final Set<String> POSTS = new HashSet<>(Arrays.asList(VOLUME, TORCH, CLIPBOARD, WALLPAPER, SMS_SEND,
            TAP, SWIPE, TEXT, GLOBAL, KEY, APP, LINK, CALL, ACCESS_OPEN, MEDIA, MEDIA_SEARCH, MEDIA_KEY, CLOCK, MAPS));

    static final int BODY_MAX_BYTES = 64 * 1024;
    static final int WALLPAPER_BODY_MAX_BYTES = 16 * 1024 * 1024;
    static final int WALLPAPER_IMAGE_MAX_BYTES = 12 * 1024 * 1024;
    static final int CLIPBOARD_MAX_CHARS = 20_000;
    static final int VOLUME_LEVEL_MAX = 1000;

    /** Réponse du routeur : statut, corps JSON (enveloppe), classe d'exception pour le journal (ou null). */
    static final class Reply {
        final int status;
        final byte[] body;
        final String failure;

        Reply(int status, byte[] body, String failure) {
            this.status = status;
            this.body = body;
            this.failure = failure;
        }

        static Reply ok(Object result) {
            return new Reply(200, BridgeFormat.success(result), null);
        }

        static Reply error(String code, String text) {
            return error(code, text, null);
        }

        /** `need` : id d'accès manquant (contrat format.envelope_error) ; null -> déduit du code s'il est fixe. */
        static Reply error(String code, String text, String need) {
            return new Reply(BridgeFormat.statusOf(code), BridgeFormat.error(code, text,
                    need != null ? need : BridgeFormat.needOf(code)), null);
        }
    }

    /** Champ refusé : 400 bad_request, sans recopier la valeur reçue. */
    static final class BadField extends Exception {
        BadField(String field) {
            super(field, null, false, false);
        }
    }

    private final PhoneActions actions;
    private final String appVersion;
    private final BridgeAuth auth;
    private final ZoneId zone;
    private final SmsRules.Ledger smsLedger;
    private final ScreenRoutes screen;
    private final AccessRoutes access;
    private final MediaRoutes mediaRoutes;

    BridgeRouter(PhoneActions actions, String appVersion, BridgeAuth auth) {
        this(actions, appVersion, auth, ZoneId.systemDefault());
    }

    /** `zone` : fuseau des dates locales (bancs : fuseau fixe). */
    BridgeRouter(PhoneActions actions, String appVersion, BridgeAuth auth, ZoneId zone) {
        this(actions, appVersion, auth, zone, PROCESS_SMS_LEDGER);
    }

    /** `smsLedger` : registre des envois déjà acceptés (bancs : registre neuf). Sans écran : routes de L5 en 503. */
    BridgeRouter(PhoneActions actions, String appVersion, BridgeAuth auth, ZoneId zone, SmsRules.Ledger smsLedger) {
        this(actions, ScreenActions.OFF, appVersion, auth, zone, smsLedger);
    }

    /** App réelle : écran et gestes par le service d'accessibilité (L5). */
    BridgeRouter(PhoneActions actions, ScreenActions screen, String appVersion, BridgeAuth auth) {
        this(actions, screen, appVersion, auth, ZoneId.systemDefault(), PROCESS_SMS_LEDGER);
    }

    /** `smsLedger` sert aussi aux appels : un identifiant de requête = un seul envoi ou un seul appel. */
    BridgeRouter(PhoneActions actions, ScreenActions screen, String appVersion, BridgeAuth auth, ZoneId zone,
                 SmsRules.Ledger smsLedger) {
        this(actions, screen, AccessActions.NONE, ScreenRules.PROCESS_WINDOW, appVersion, auth, zone, smsLedger);
    }

    /** App réelle (lot 4, A1) : accès du téléphone et fenêtre de garde des Réglages partagée avec l'accessibilité. */
    BridgeRouter(PhoneActions actions, ScreenActions screen, AccessActions access, String appVersion, BridgeAuth auth) {
        this(actions, screen, access, ScreenRules.PROCESS_WINDOW, appVersion, auth, ZoneId.systemDefault(),
                PROCESS_SMS_LEDGER);
    }

    /** App réelle (1.52) : + télécommande média, recherche musicale, minuteur, guidage et niveaux de volume. */
    BridgeRouter(PhoneActions actions, ScreenActions screen, AccessActions access, MediaActions media,
                 String appVersion, BridgeAuth auth) {
        this(actions, screen, access, media, ScreenRules.PROCESS_WINDOW, appVersion, auth, ZoneId.systemDefault(),
                PROCESS_SMS_LEDGER);
    }

    /** `window` : fenêtre de garde des Réglages (bancs : horloge fausse). Sans média : routes de la 1.52 en 404. */
    BridgeRouter(PhoneActions actions, ScreenActions screen, AccessActions access, ScreenRules.AccessWindow window,
                 String appVersion, BridgeAuth auth, ZoneId zone, SmsRules.Ledger smsLedger) {
        this(actions, screen, access, MediaActions.OFF, window, appVersion, auth, zone, smsLedger);
    }

    /** Constructeur complet (1.52). */
    BridgeRouter(PhoneActions actions, ScreenActions screen, AccessActions access, MediaActions media,
                 ScreenRules.AccessWindow window, String appVersion, BridgeAuth auth, ZoneId zone,
                 SmsRules.Ledger smsLedger) {
        this.actions = actions;
        this.mediaRoutes = new MediaRoutes(media);
        this.appVersion = appVersion == null ? "" : appVersion;
        this.auth = auth;
        this.zone = zone;
        this.smsLedger = smsLedger;
        this.screen = new ScreenRoutes(screen, smsLedger, window);
        this.access = new AccessRoutes(access, window);
    }

    /** Plafond du corps selon la route (avant toute lecture du corps). */
    static long bodyLimit(String method, String path) {
        return "POST".equals(method) && WALLPAPER.equals(path) ? WALLPAPER_BODY_MAX_BYTES : BODY_MAX_BYTES;
    }

    /** Vrai si la route existe (méthode comprise) : sert au journal, qui ne cite que les routes connues. */
    static boolean known(String method, String path) {
        return ("GET".equals(method) && GETS.contains(path)) || ("POST".equals(method) && POSTS.contains(path));
    }

    /** `nonce` = X-Bridge-Nonce déjà vérifié. */
    Reply route(BridgeHttp.Request request, String nonce) {
        BridgeHttp.Head head = request.head;
        if (!known(head.method, head.path)) {
            if (GETS.contains(head.path) && POSTS.contains(head.path)) {
                // Chemin à deux méthodes (/v1/media, /v1/volume), autre méthode : 400 (la table des codes n'a pas de 405).
                return Reply.error("bad_request", UiText.t("err_method_not_allowed", "Méthode non permise."));
            }
            return Reply.error("not_found", UiText.t("err_route_unknown", "Route inconnue."));
        }
        try {
            if ("GET".equals(head.method)) {
                if (request.body.length != 0) {
                    return Reply.error("bad_request", UiText.t("err_body_unexpected", "Corps inattendu."));
                }
                return read(head, nonce);
            }
            if (!isJson(head.header("content-type"))) {
                return Reply.error("media_type", null);
            }
            if (head.query != null) {
                return Reply.error("bad_request", UiText.t("err_unexpected_params", "Paramètres inattendus."));
            }
            Map<String, Object> body = jsonObject(request.body);
            if (SCREEN_POSTS.contains(head.path)) {
                return screen.post(head.path, body, nonce);
            }
            if (ACCESS_OPEN.equals(head.path)) {
                return access.open(body);
            }
            if (MEDIA_POSTS.contains(head.path)) {
                return mediaRoutes.post(head.path, body);
            }
            switch (head.path) {
                case VOLUME: return volume(body);
                case TORCH: return torch(body);
                case CLIPBOARD: return clipboard(body);
                case SMS_SEND: return sendSms(body, nonce);
                default: return wallpaper(body);
            }
        } catch (BadField e) {
            return Reply.error("bad_request", "Champ invalide : " + e.getMessage() + ".");
        } catch (PhoneActions.Failure e) {
            boolean known = BridgeFormat.STATUS_OF_CODE.containsKey(e.code);
            return Reply.error(known ? e.code : "internal", e.text, known ? e.need : null);
        } catch (RuntimeException e) {
            return new Reply(500, BridgeFormat.error("internal", null), e.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ routes

    private Reply hello(BridgeHttp.Head head, String nonce) throws BadField {
        Map<String, String> params;
        try {
            params = BridgeHttp.queryParams(head.query);
        } catch (BridgeHttp.HttpError e) {
            throw new BadField("nonce");
        }
        if (params.size() != 1 || !nonce.equals(params.get("nonce"))) {
            throw new BadField("nonce");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", (long) PROTOCOL_VERSION);
        result.put("app", appVersion);
        result.put("proof", auth.helloProof(nonce));
        result.put("routes", new ArrayList<Object>(ROUTES));
        result.put("a11y", actions.accessibilityConnected());
        result.put("listener", actions.listenerConnected());
        result.put("permissions", new LinkedHashMap<String, Object>(actions.permissions()));
        result.put("access_version", access.version());
        return Reply.ok(result);
    }

    private Reply read(BridgeHttp.Head head, String nonce) throws BadField, PhoneActions.Failure {
        if (SCREEN_GETS.contains(head.path)) {
            return screen.get(head);
        }
        switch (head.path) {
            case HELLO:
                return hello(head, nonce);
            case ACCESS:
                return access.get(head);
            case MEDIA:
            case VOLUME:
                return mediaRoutes.get(head);
            case BATTERY:
                return battery(head);
            case CONTACTS:
                noQuery(head);
                return Reply.ok(BridgeFormat.contacts(actions.contacts()));
            case CALL_LOG: {
                int limit = limit(head, CALL_LOG_DEFAULT_LIMIT);
                return Reply.ok(BridgeFormat.callLog(actions.callLog(limit), limit, zone));
            }
            case SMS: {
                int limit = limit(head, SMS_DEFAULT_LIMIT);
                return Reply.ok(BridgeFormat.smsList(actions.smsList(limit), limit, zone));
            }
            default:
                noQuery(head);
                return Reply.ok(BridgeFormat.notifications(actions.notifications(), zone));
        }
    }

    static void noQuery(BridgeHttp.Head head) throws BadField {
        if (head.query != null) {
            throw new BadField("paramètres inattendus");
        }
    }

    /** `limit` seul paramètre permis, entier décimal de 1 à 500 ; absent -> `fallback`. */
    private static int limit(BridgeHttp.Head head, int fallback) throws BadField {
        if (head.query == null) {
            return fallback;
        }
        Map<String, String> params;
        try {
            params = BridgeHttp.queryParams(head.query);
        } catch (BridgeHttp.HttpError e) {
            throw new BadField("limit");
        }
        String raw = params.get("limit");
        if (params.size() != 1 || raw == null || !raw.matches("[0-9]{1,3}")) {
            throw new BadField("limit");
        }
        int value = Integer.parseInt(raw);
        if (value < BridgeFormat.LIMIT_MIN || value > BridgeFormat.LIMIT_MAX) {
            throw new BadField("limit");
        }
        return value;
    }

    private Reply battery(BridgeHttp.Head head) throws PhoneActions.Failure {
        if (head.query != null) {
            return Reply.error("bad_request", UiText.t("err_unexpected_params", "Paramètres inattendus."));
        }
        return Reply.ok(actions.battery());
    }

    private Reply volume(Map<String, Object> body) throws BadField, PhoneActions.Failure {
        exactKeys(body, "stream", "level");
        int stream = BridgeFormat.streamType(string(body, "stream"));
        if (stream < 0) {
            throw new BadField("stream");
        }
        long level = integer(body, "level");
        if (level < 0 || level > VOLUME_LEVEL_MAX) {
            throw new BadField("level");
        }
        return Reply.ok(actions.setVolume(stream, (int) level));
    }

    private Reply torch(Map<String, Object> body) throws BadField, PhoneActions.Failure {
        exactKeys(body, "on");
        return Reply.ok(actions.torch(bool(body, "on")));
    }

    private Reply clipboard(Map<String, Object> body) throws BadField, PhoneActions.Failure {
        exactKeys(body, "text");
        String text = string(body, "text");
        if (text.codePointCount(0, text.length()) > CLIPBOARD_MAX_CHARS) {
            throw new BadField("text");
        }
        actions.setClipboard(text);
        return Reply.ok(new LinkedHashMap<String, Object>());
    }

    private Reply wallpaper(Map<String, Object> body) throws BadField, PhoneActions.Failure {
        exactKeys(body, "image_base64", "lockscreen");
        String encoded = string(body, "image_base64");
        boolean lockscreen = bool(body, "lockscreen");
        byte[] image;
        try {
            image = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new BadField("image_base64");
        }
        if (image.length == 0 || image.length > WALLPAPER_IMAGE_MAX_BYTES) {
            throw new BadField("image_base64");
        }
        actions.setWallpaper(image, lockscreen);
        return Reply.ok(new LinkedHashMap<String, Object>());
    }

    /**
     * Envoi de SMS : schéma exact, numéro nettoyé puis au motif du contrat (ni « * » ni « # »), texte de 1 à 1 600
     * caractères, puis registre : un identifiant de requête déjà accepté ne repart jamais (401 signature, comme un
     * nonce rejoué). L'identifiant est pris AVANT l'envoi : même une erreur ou un délai le consomme. Un seul appel au
     * téléphone, aucun nouvel essai.
     */
    private Reply sendSms(Map<String, Object> body, String nonce) throws BadField, PhoneActions.Failure {
        exactKeys(body, "number", "text");
        String number = SmsRules.cleanNumber(string(body, "number"));
        if (number == null) {
            throw new BadField("number");
        }
        String text = string(body, "text");
        if (!SmsRules.textAllowed(text)) {
            throw new BadField("text");
        }
        List<String> parts = SmsRules.split(text);
        if (parts.isEmpty()) {
            throw new BadField("text");
        }
        if (!smsLedger.claim(nonce)) {
            return Reply.error("signature", UiText.t("err_send_replay", "Requête d'envoi déjà reçue : rien n'est renvoyé."));
        }
        int sent = actions.sendSms(number, parts);
        return Reply.ok(Collections.singletonMap("parts", (Object) (long) sent));
    }

    // ------------------------------------------------------------------ schéma

    static boolean isJson(String contentType) {
        if (contentType == null) {
            return false;
        }
        String value = contentType.toLowerCase(Locale.ROOT).replace(" ", "");
        return value.equals("application/json") || value.equals("application/json;charset=utf-8");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonObject(byte[] raw) throws BadField {
        Object parsed;
        try {
            parsed = BridgeJson.parse(raw);
        } catch (BridgeJson.ParseError e) {
            throw new BadField("corps");
        }
        if (!(parsed instanceof Map)) {
            throw new BadField("corps");
        }
        return (Map<String, Object>) parsed;
    }

    static void exactKeys(Map<String, Object> body, String... keys) throws BadField {
        for (String key : keys) {
            if (!body.containsKey(key)) {
                throw new BadField(key);
            }
        }
        if (body.size() != keys.length) {
            throw new BadField("clé inconnue");
        }
    }

    static String string(Map<String, Object> body, String key) throws BadField {
        Object value = body.get(key);
        if (!(value instanceof String)) {
            throw new BadField(key);
        }
        return (String) value;
    }

    static long integer(Map<String, Object> body, String key) throws BadField {
        Object value = body.get(key);
        if (!(value instanceof Long)) {
            throw new BadField(key);
        }
        return (Long) value;
    }

    static boolean bool(Map<String, Object> body, String key) throws BadField {
        Object value = body.get(key);
        if (!(value instanceof Boolean)) {
            throw new BadField(key);
        }
        return (Boolean) value;
    }
}
