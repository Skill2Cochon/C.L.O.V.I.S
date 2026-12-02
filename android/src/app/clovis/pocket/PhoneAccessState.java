package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * État des autorisations du téléphone (lot 3, L3 ; ligne sms_send en L4 ; lignes call et accessibility en L5 ; lot 4,
 * A1 : les 12 accès de notes internes §2.1), java pur, testé par PhoneAccessStateCheck.
 * Contrat app -> page : {@code ClovisNative.getPhoneAccess()} rend
 * {@code {"items":[{"id","granted","kind","blocked"}]}} ; {@code requestPhoneAccess(id)} ne fait quelque chose que
 * si l'app est au premier plan (décision {@link #action}) ; l'app rappelle {@code onPhoneAccess(même JSON)}.
 * Contrat pont -> serveur : {@code GET /v1/access} rend {@code {items:[{id, granted, blocked, required, page}],
 * access_version}} ({@link #bridgeItems}). L'utilisateur accorde lui-même : l'app constate et ouvre la demande ou
 * l'écran de réglage, rien de plus.
 */
final class PhoneAccessState {
    static final String MIC = "mic";
    static final String POST_NOTIFICATIONS = "post_notifications";
    static final String NOTIFICATIONS = "notifications";
    static final String ACCESSIBILITY = "accessibility";
    static final String RESTRICTED = "restricted";
    static final String CONTACTS = "contacts";
    static final String ASSISTANT_ROLE = "assistant_role";
    static final String CALL_LOG = "call_log";
    static final String SMS_READ = "sms_read";
    static final String SMS_SEND = "sms_send";
    static final String CALL = "call";
    static final String BATTERY = "battery";
    /** Ordre du contrat (access.ids) et de l'écran Autorisations. */
    static final List<String> IDS = Collections.unmodifiableList(Arrays.asList(MIC, POST_NOTIFICATIONS, NOTIFICATIONS,
            ACCESSIBILITY, RESTRICTED, CONTACTS, ASSISTANT_ROLE, CALL_LOG, SMS_READ, SMS_SEND, CALL, BATTERY));
    /** Sans eux, pas d'assistant vocal (access.required). */
    static final List<String> REQUIRED = Collections.unmodifiableList(Arrays.asList(MIC, POST_NOTIFICATIONS));

    static final String KIND_RUNTIME = "runtime";
    static final String KIND_SPECIAL = "special";

    /** Page ouverte pour chaque accès (access.pages du contrat, mot pour mot). */
    static final Map<String, String> PAGES;
    /** Nom lisible, pour la notification « Ouvrir la page : <accès> » (jamais de contenu privé). */
    static final Map<String, String> LABELS;

    static {
        Map<String, String> pages = new LinkedHashMap<>();
        pages.put(MIC, "runtime");
        pages.put(POST_NOTIFICATIONS, "runtime");
        pages.put(NOTIFICATIONS, "ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS");
        pages.put(ACCESSIBILITY, "ACTION_ACCESSIBILITY_SETTINGS");
        pages.put(RESTRICTED, "ACTION_APPLICATION_DETAILS_SETTINGS");
        pages.put(CONTACTS, "runtime");
        pages.put(ASSISTANT_ROLE, "ACTION_MANAGE_DEFAULT_APPS_SETTINGS (repli ACTION_VOICE_INPUT_SETTINGS)");
        pages.put(CALL_LOG, "runtime");
        pages.put(SMS_READ, "runtime");
        pages.put(SMS_SEND, "runtime");
        pages.put(CALL, "runtime");
        pages.put(BATTERY, "ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS");
        PAGES = Collections.unmodifiableMap(pages);
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(MIC, "micro");
        labels.put(POST_NOTIFICATIONS, "notifications de Clovis");
        labels.put(NOTIFICATIONS, UiText.t("access_label_notifications", "accès aux notifications"));
        labels.put(ACCESSIBILITY, UiText.t("access_label_accessibility", "accessibilité"));
        labels.put(RESTRICTED, UiText.t("access_label_restricted", "paramètres restreints"));
        labels.put(CONTACTS, "contacts");
        labels.put(ASSISTANT_ROLE, UiText.t("access_label_assistant", "rôle d'assistant"));
        labels.put(CALL_LOG, "journal d'appels");
        labels.put(SMS_READ, "lecture des SMS");
        labels.put(SMS_SEND, "envoi de SMS");
        labels.put(CALL, "appels");
        labels.put(BATTERY, "batterie");
        LABELS = Collections.unmodifiableMap(labels);
    }

    /** Ce que requestPhoneAccess doit faire. REFUSED : identifiant inconnu ou app pas au premier plan. */
    enum Action {
        NONE, ASK, OPEN_LISTENER_SETTINGS, OPEN_ACCESSIBILITY_SETTINGS, OPEN_APP_DETAILS, OPEN_ROLE_SETTINGS,
        OPEN_BATTERY_SETTINGS, REFUSED
    }

    /** Une ligne du panneau « Autorisations du téléphone ». */
    static final class Item {
        final String id;
        final boolean granted;
        final String kind;
        final boolean blocked;

        Item(String id, boolean granted, boolean blocked) {
            this.id = id;
            this.granted = granted;
            this.kind = kindOf(id);
            this.blocked = !granted && blocked;
        }
    }

    private PhoneAccessState() {
    }

    static boolean known(String id) {
        return id != null && IDS.contains(id);
    }

    static boolean required(String id) {
        return id != null && REQUIRED.contains(id);
    }

    static String kindOf(String id) {
        return permissionOf(id) != null ? KIND_RUNTIME : KIND_SPECIAL;
    }

    /** Permission d'exécution Android de l'identifiant ; null pour un accès spécial ou un inconnu. */
    static String permissionOf(String id) {
        if (MIC.equals(id)) {
            return "android.permission.RECORD_AUDIO";
        }
        if (POST_NOTIFICATIONS.equals(id)) {
            return "android.permission.POST_NOTIFICATIONS";
        }
        if (CONTACTS.equals(id)) {
            return "android.permission.READ_CONTACTS";
        }
        if (CALL_LOG.equals(id)) {
            return "android.permission.READ_CALL_LOG";
        }
        if (SMS_READ.equals(id)) {
            return "android.permission.READ_SMS";
        }
        if (SMS_SEND.equals(id)) {
            return "android.permission.SEND_SMS";
        }
        if (CALL.equals(id)) {
            return "android.permission.CALL_PHONE";
        }
        return null;
    }

    /** Id d'accès d'une permission d'exécution (« android.permission.READ_SMS » -> sms_read) ; null sinon. */
    static String idOfPermission(String permission) {
        for (String id : IDS) {
            String candidate = permissionOf(id);
            if (candidate != null && candidate.equals(permission)) {
                return id;
            }
        }
        return null;
    }

    /**
     * Accessibilité « accordée » seulement quand Android a relié le service : cochée dans Réglages mais pas reliée,
     * les routes d'écran rendent 503, donc la ligne reste à faire et garde son bouton vers les réglages.
     */
    static boolean accessibilityGranted(boolean connected) {
        return connected;
    }

    /**
     * Refus définitif d'une permission d'exécution : déjà demandée, non accordée, et Android ne propose plus de la
     * redemander (shouldShowRequestPermissionRationale faux). Couvre aussi une permission restreinte que l'installateur
     * n'a pas autorisée : Android la refuse sans dialogue, puis ne propose plus rien.
     */
    static boolean runtimeBlocked(boolean granted, boolean askedBefore, boolean rationale) {
        return !granted && askedBefore && !rationale;
    }

    /**
     * Paramètres restreints déduits (aucune API ne les lit, spec §2.1) : la page de l'accès aux notifications ou de
     * l'accessibilité a été ouverte, et l'accès est toujours absent au retour.
     */
    static boolean restrictedSuspected(boolean listenerVisited, boolean listenerGranted, boolean a11yVisited,
                                       boolean a11yGranted) {
        return (listenerVisited && !listenerGranted) || (a11yVisited && !a11yGranted);
    }

    static Action action(String id, boolean granted, boolean blocked, boolean foreground) {
        if (!known(id) || !foreground) {
            return Action.REFUSED;
        }
        if (granted) {
            return Action.NONE;
        }
        if (blocked || RESTRICTED.equals(id)) {
            return Action.OPEN_APP_DETAILS;
        }
        switch (id) {
            case ACCESSIBILITY: return Action.OPEN_ACCESSIBILITY_SETTINGS;
            case NOTIFICATIONS: return Action.OPEN_LISTENER_SETTINGS;
            case ASSISTANT_ROLE: return Action.OPEN_ROLE_SETTINGS;
            case BATTERY: return Action.OPEN_BATTERY_SETTINGS;
            default: return Action.ASK;
        }
    }

    // ------------------------------------------------------------------ ouverture par le pont (/v1/access/open)

    /** Motif d'une ouverture par notification : verrouillé d'abord (jamais contourné), sinon accessibilité absente. */
    static String notificationReason(boolean locked, boolean a11yConnected) {
        if (locked) {
            return "locked";
        }
        return a11yConnected ? "" : "no_a11y";
    }

    /** Code quand même la notification est impossible : 423 locked si verrouillé, sinon notifications coupées. */
    static String nothingDoneCode(boolean locked) {
        return locked ? "locked" : "post_notifications_off";
    }

    /** Réponse 200 de /v1/access/open. */
    static Map<String, Object> opened(String how, String reason) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("opened", how);
        out.put("reason", reason == null ? "" : reason);
        return Collections.unmodifiableMap(out);
    }

    // ------------------------------------------------------------------ contrats

    static String toJson(List<Item> items) {
        List<Object> rows = new ArrayList<>();
        for (Item item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.id);
            row.put("granted", item.granted);
            row.put("kind", item.kind);
            row.put("blocked", item.blocked);
            rows.add(row);
        }
        return BridgeJson.write(Collections.singletonMap("items", rows));
    }

    /** Lignes de GET /v1/access : {id, granted, blocked, required, page}, dans l'ordre reçu. */
    static List<Object> bridgeItems(List<Item> items) {
        List<Object> rows = new ArrayList<>();
        for (Item item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.id);
            row.put("granted", item.granted);
            row.put("blocked", item.blocked);
            row.put("required", required(item.id));
            row.put("page", PAGES.containsKey(item.id) ? PAGES.get(item.id) : "");
            rows.add(Collections.unmodifiableMap(row));
        }
        return Collections.unmodifiableList(rows);
    }

    /** Empreinte de l'état (deux bits par accès : accordé, bloqué) ; change dès qu'un accès change. */
    static long fingerprint(List<Item> items) {
        long bits = 0;
        for (Item item : items) {
            int index = IDS.indexOf(item.id);
            if (index < 0) {
                continue;
            }
            bits |= (item.granted ? 1L : 0L) << (2 * index);
            bits |= (item.blocked ? 1L : 0L) << (2 * index + 1);
        }
        return bits;
    }

    /** access_version suivant : inchangé si l'empreinte est la même, sinon +1 (jamais négatif). */
    static long nextVersion(long storedFingerprint, long storedVersion, long fingerprint) {
        long base = Math.max(0L, storedVersion);
        return storedFingerprint == fingerprint ? base : base + 1;
    }
}
