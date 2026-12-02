package app.jarvis.pocket;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Formats du pont (java pur) : enveloppe identique au Portal, table code -> statut HTTP, textes d'erreur,
 * formats repris de Termux:API (batterie, flux de volume ; L3 : contacts, appels, SMS, notifications) et liste noire (copie de policy.BLOCKED_PACKAGES et
 * BLOCKED_KEYWORDS, vérifiée par BridgeContractCheck). Les constantes Android sont recopiées (valeurs stables
 * de BatteryManager et AudioManager) pour que la classe reste testable sans android.jar.
 */
final class BridgeFormat {
    /** Code d'erreur du contrat -> statut HTTP. */
    static final Map<String, Integer> STATUS_OF_CODE;

    static {
        Map<String, Integer> table = new LinkedHashMap<>();
        table.put("bad_request", 400);
        table.put("no_field", 400);
        table.put("unknown", 400);
        table.put("signature", 401);
        table.put("forbidden", 403);
        table.put("permission", 403);
        table.put("password", 403);
        table.put("secure", 403);
        table.put("blocked", 403);
        table.put("dnd", 403);
        table.put("system_screen", 403);
        table.put("shade", 403);
        table.put("npd", 403);
        table.put("write_settings", 403);
        table.put("not_found", 404);
        table.put("tile_absent", 404);
        table.put("no_app", 404);
        table.put("no_enter", 409);
        table.put("ambiguous", 409);
        table.put("state_unknown", 409);
        table.put("no_media", 409);
        table.put("too_large", 413);
        table.put("media_type", 415);
        table.put("unverified", 422);
        table.put("locked", 423);
        table.put("rate", 429);
        table.put("busy", 429);
        table.put("loop", 429);
        table.put("internal", 500);
        table.put("a11y_off", 503);
        table.put("listener_off", 503);
        table.put("mic_off", 503);
        table.put("post_notifications_off", 503);
        table.put("unreadable", 503);
        table.put("timeout", 504);
        STATUS_OF_CODE = Collections.unmodifiableMap(table);
    }

    static final List<String> BATTERY_STATUSES = list("CHARGING", "DISCHARGING", "FULL", "NOT_CHARGING", "UNKNOWN");
    static final List<String> VOLUME_STREAMS = list("call", "system", "ring", "music", "alarm", "notification");

    static final List<String> BLOCKED_PACKAGES = list(
            "be.bmid.itsme",
            "be.mobapp.myedenred",
            "com.azure.authenticator",
            "com.binance.dev",
            "com.bitget.exchange",
            "com.coinbase.android",
            "com.google.android.apps.authenticator2",
            "com.google.android.apps.walletnfcrel",
            "com.google.android.contactkeys",
            "com.ing.banking",
            "com.nicehash.metallum",
            "com.wallet.crypto.trustapp",
            "de.number26.android",
            "oracle.idm.mobile.authenticator");
    static final List<String> BLOCKED_KEYWORDS = list("bank", "banking", "authenticator", "wallet", "crypto",
            "password", "keepass", "bitwarden", "1password", "lastpass", "paypal", "payconiq", "itsme", "termux");

    private BridgeFormat() {
    }

    // ------------------------------------------------------------------ enveloppe

    static byte[] success(Object result) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", "success");
        envelope.put("result", result);
        return BridgeJson.writeBytes(envelope);
    }

    static byte[] error(String code, String message) {
        return error(code, message, null);
    }

    /** `need` (optionnel, lot 4) : id d'accès manquant, écrit seulement s'il est un id du contrat. */
    static byte[] error(String code, String message, String need) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("status", "error");
        envelope.put("error", message == null || message.isEmpty() ? messageOf(code) : message);
        envelope.put("code", code);
        if (PhoneAccessState.known(need)) {
            envelope.put("need", need);
        }
        return BridgeJson.writeBytes(envelope);
    }

    /** Accès manquant derrière un code fixe (contrat access.code_to_need) ; null pour les autres codes. */
    static String needOf(String code) {
        if (code == null) {
            return null;
        }
        switch (code) {
            case "a11y_off": return PhoneAccessState.ACCESSIBILITY;
            case "listener_off": return PhoneAccessState.NOTIFICATIONS;
            case "mic_off": return PhoneAccessState.MIC;
            case "post_notifications_off": return PhoneAccessState.POST_NOTIFICATIONS;
            default: return null;
        }
    }

    static int statusOf(String code) {
        Integer status = STATUS_OF_CODE.get(code);
        return status == null ? 500 : status;
    }

    /** Phrase française courte par défaut ; jamais de contenu ni de détail interne. */
    static String messageOf(String code) {
        switch (code) {
            case "bad_request": return "Requête invalide.";
            case "signature": return "Signature refusée.";
            case "forbidden": return "Requête refusée.";
            case "permission": return "Permission manquante.";
            case "dnd": return "Ne pas déranger refuse ce changement de volume.";
            case "not_found": return "Introuvable.";
            case "too_large": return "Corps trop gros.";
            case "media_type": return "Le corps doit être du JSON.";
            case "locked": return "Écran verrouillé.";
            case "rate": return "Trop de requêtes, réessayez.";
            case "a11y_off": return "Accessibilité de Jarvis non activée.";
            case "listener_off": return "Accès aux notifications non accordé.";
            case "mic_off": return "Micro non accordé à Jarvis.";
            case "post_notifications_off": return "Notifications de Jarvis coupées.";
            case "unknown": return "Inconnu.";
            case "no_media": return UiText.t("err_nothing_playing", "Rien ne joue.");
            case "no_app": return "Aucune app ne sait le faire.";
            case "system_screen": return ScreenRules.SYSTEM_SCREEN_TEXT;
            case "shade": return ScreenRules.SHADE_GUARD_TEXT;
            case "unreadable": return ScreenRules.SCREEN_UNREADABLE_TEXT;
            case "timeout": return "Pas de réponse du téléphone à temps.";
            default: return UiText.t("err_bridge_internal", "Erreur interne du pont.");
        }
    }

    // ------------------------------------------------------------------ batterie (formats de termux-battery-status)

    static String batteryStatus(int status) {
        switch (status) {
            case 2: return "CHARGING";        // BatteryManager.BATTERY_STATUS_CHARGING
            case 3: return "DISCHARGING";
            case 4: return "NOT_CHARGING";
            case 5: return "FULL";
            default: return "UNKNOWN";
        }
    }

    static String batteryHealth(int health) {
        switch (health) {
            case 2: return "GOOD";            // BatteryManager.BATTERY_HEALTH_GOOD
            case 3: return "OVERHEAT";
            case 4: return "DEAD";
            case 5: return "OVER_VOLTAGE";
            case 6: return "UNSPECIFIED_FAILURE";
            case 7: return "COLD";
            default: return "UNKNOWN";
        }
    }

    static String batteryPlugged(int plugged) {
        switch (plugged) {
            case 0: return "UNPLUGGED";
            case 1: return "PLUGGED_AC";      // BatteryManager.BATTERY_PLUGGED_AC
            case 2: return "PLUGGED_USB";
            case 4: return "PLUGGED_WIRELESS";
            case 8: return "PLUGGED_DOCK";
            default: return "PLUGGED_" + plugged;
        }
    }

    /** Pourcentage arrondi ; échelle absente ou nulle -> -1 (comme une valeur inconnue). */
    static long batteryPercentage(int level, int scale) {
        if (level < 0 || scale <= 0) {
            return -1;
        }
        return Math.round(100.0 * level / scale);
    }

    /** EXTRA_TEMPERATURE est en dixièmes de degré. */
    static double batteryTemperature(int tenths) {
        return tenths / 10.0;
    }

    static Map<String, Object> battery(int level, int scale, int status, int plugged, int health, int tenths) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("percentage", batteryPercentage(level, scale));
        out.put("status", batteryStatus(status));
        out.put("plugged", batteryPlugged(plugged));
        out.put("health", batteryHealth(health));
        out.put("temperature", batteryTemperature(tenths));
        return Collections.unmodifiableMap(out);
    }

    // ------------------------------------------------------------------ volume

    /** Nom Termux -> AudioManager.STREAM_* (VOICE_CALL 0, SYSTEM 1, RING 2, MUSIC 3, ALARM 4, NOTIFICATION 5), ou -1. */
    static int streamType(String name) {
        int index = name == null ? -1 : VOLUME_STREAMS.indexOf(name);
        return index;   // l'ordre de VOLUME_STREAMS suit les constantes AudioManager
    }

    // ------------------------------------------------------------------ lectures (L3 : formats de Termux:API)

    /** Bornes du paramètre `limit` (contrat : limits.limit_param). */
    static final int LIMIT_MIN = 1;
    static final int LIMIT_MAX = 500;
    static final List<String> CALL_TYPES = list("INCOMING", "OUTGOING", "MISSED", "REJECTED", "BLOCKED", "VOICEMAIL",
            "UNKNOWN");
    static final List<String> SMS_TYPES = list("inbox", "sent", "outbox", "draft", "failed", "queued");
    /** Type d'un SMS hors des six types connus (MESSAGE_TYPE_ALL ou valeur future). */
    static final String SMS_TYPE_OTHER = "unknown";
    /** Telephony.Sms.MESSAGE_TYPE_INBOX. */
    static final int SMS_INBOX = 1;
    /** `sender` d'un SMS non reçu dont le numéro est au carnet (SmsInboxAPI.writeElement de Termux:API). */
    static final String SMS_SENDER_SELF = "You";
    /** Nom d'un appelant hors du carnet : chaîne vide, comme termux-call-log (relevé du 15/11 ; jamais « UNKNOWN »). */
    static final String UNKNOWN_CALLER = "";
    /** Contrat : enums.date_format « AAAA-MM-JJ HH:MM:SS (heure locale) ». */
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    /** Date locale au format Termux (`date` des appels, `received` des SMS, `when` des notifications). */
    static String date(long epochMs, ZoneId zone) {
        return DATE.format(Instant.ofEpochMilli(epochMs).atZone(zone));
    }

    /** CallLog.Calls.TYPE -> nom Termux (INCOMING 1, OUTGOING 2, MISSED 3, VOICEMAIL 4, REJECTED 5, BLOCKED 6). */
    static String callType(int type) {
        switch (type) {
            case 1: return "INCOMING";
            case 2: return "OUTGOING";
            case 3: return "MISSED";
            case 4: return "VOICEMAIL";
            case 5: return "REJECTED";
            case 6: return "BLOCKED";
            default: return "UNKNOWN";      // 7 ANSWERED_EXTERNALLY et valeurs futures
        }
    }

    /** Telephony.Sms.TYPE -> nom Termux (INBOX 1, SENT 2, DRAFT 3, OUTBOX 4, FAILED 5, QUEUED 6). */
    static String smsType(int type) {
        switch (type) {
            case 1: return "inbox";
            case 2: return "sent";
            case 3: return "draft";
            case 4: return "outbox";
            case 5: return "failed";
            case 6: return "queued";
            default: return SMS_TYPE_OTHER;
        }
    }

    /**
     * Règle de ContactListAPI.listContacts (Termux:API, master, lignes 36-62) : chaque numéro lu remplace le
     * précédent de la même fiche (le dernier lu gagne), puis une entrée par fiche de Contacts qui a un numéro, dans
     * l'ordre des fiches (celui du fournisseur, ORDER BY display_name). Numéro sans fiche, fiche sans numéro : rien.
     */
    static List<PhoneRows.Contact> termuxContacts(List<PhoneRows.PhoneNumber> numbers, List<PhoneRows.Person> people) {
        Map<Integer, String> numberOf = new HashMap<>();
        for (PhoneRows.PhoneNumber row : numbers) {
            numberOf.put(row.contactId, row.number);
        }
        List<PhoneRows.Contact> out = new ArrayList<>();
        for (PhoneRows.Person person : people) {
            String number = numberOf.get(person.id);
            if (number != null) {
                out.add(new PhoneRows.Contact(person.name, number));
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** [{name, number}] dans l'ordre reçu (aucun tri Java : l'ordre est celui du fournisseur, comme chez Termux). */
    static List<Object> contacts(List<PhoneRows.Contact> rows) {
        List<Object> out = new ArrayList<>();
        for (PhoneRows.Contact row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", row.name);
            item.put("number", row.number);
            out.add(Collections.unmodifiableMap(item));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * Durée au format de android.text.format.DateUtils.formatElapsedTime (celui de termux-call-log) :
     * « MM:SS » sous une heure, « H:MM:SS » au-delà ; négatif ramené à 0.
     */
    static String elapsedTime(long seconds) {
        long total = Math.max(0, seconds);
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long rest = total % 60;
        return hours > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, rest)
                : String.format(Locale.ROOT, "%02d:%02d", minutes, rest);
    }

    /**
     * Les `limit` plus récents (par `date`), rendus du plus ancien au plus récent, comme Termux:API. Tri STABLE : à date
     * égale, l'ordre reçu (celui du curseur « date DESC ») est gardé puis inversé, exactement comme moveToLast /
     * moveToPrevious chez Termux (SmsInboxAPI.getAllSms, lignes 305-324).
     */
    private static <T> List<T> newestAscending(List<T> rows, int limit, Comparator<T> byDate) {
        List<T> sorted = new ArrayList<>(rows);
        sorted.sort(byDate.reversed());
        List<T> kept = new ArrayList<>(sorted.subList(0, Math.max(0, Math.min(limit, sorted.size()))));
        Collections.reverse(kept);
        return kept;
    }

    /**
     * [{name, phone_number, type, date, duration, sim_id}] au format mesuré de termux-call-log : les `limit` plus
     * récents, ordre croissant ; `name` vide si le numéro n'est pas au carnet ; `duration` texte « MM:SS ».
     */
    static List<Object> callLog(List<PhoneRows.Call> rows, int limit, ZoneId zone) {
        List<Object> out = new ArrayList<>();
        for (PhoneRows.Call row : newestAscending(rows, limit, Comparator.comparingLong((PhoneRows.Call c) -> c.dateMs))) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", row.name.trim().isEmpty() ? UNKNOWN_CALLER : row.name);
            item.put("phone_number", row.number);
            item.put("type", callType(row.type));
            item.put("date", date(row.dateMs, zone));
            item.put("duration", elapsedTime(row.durationS));
            item.put("sim_id", row.simId);
            out.add(Collections.unmodifiableMap(item));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * [{_id, address, number, type, body, received, threadid, read, sender?}] au format mesuré de termux-sms-list :
     * les `limit` plus récents, ordre croissant ; `sender` présent seulement si le numéro est au carnet : le nom pour
     * un SMS reçu (inbox), « You » pour tout autre type (SmsInboxAPI.writeElement, lignes 258-264). `rows` = ordre du
     * curseur (date DESC) ; aucun départage par _id.
     */
    static List<Object> smsList(List<PhoneRows.Sms> rows, int limit, ZoneId zone) {
        Comparator<PhoneRows.Sms> byDate = Comparator.comparingLong((PhoneRows.Sms s) -> s.dateMs);
        List<Object> out = new ArrayList<>();
        for (PhoneRows.Sms row : newestAscending(rows, limit, byDate)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("_id", row.id);
            item.put("address", row.address);
            item.put("number", row.address);
            item.put("type", smsType(row.type));
            item.put("body", row.body);
            item.put("received", date(row.dateMs, zone));
            item.put("threadid", row.threadId);
            item.put("read", row.read);
            if (!row.sender.isEmpty()) {
                item.put("sender", row.type == SMS_INBOX ? row.sender : SMS_SENDER_SELF);
            }
            out.add(Collections.unmodifiableMap(item));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * [{key, id, tag, group, packageName, title, content, lines?, when}] au format mesuré de termux-notification-list :
     * instantané complet, dans l'ordre rendu par Android (Termux n'en impose aucun) ; `tag` et `group` toujours des
     * chaînes ; `lines` seulement si la notification en a.
     */
    static List<Object> notifications(List<PhoneRows.Notice> rows, ZoneId zone) {
        List<Object> out = new ArrayList<>();
        for (PhoneRows.Notice row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", row.key);
            item.put("id", (long) row.id);
            item.put("tag", row.tag);
            item.put("group", row.group);
            item.put("packageName", row.packageName);
            item.put("title", row.title);
            item.put("content", row.content);
            if (!row.lines.isEmpty()) {
                item.put("lines", new ArrayList<Object>(row.lines));
            }
            item.put("when", date(row.whenMs, zone));
            out.add(Collections.unmodifiableMap(item));
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------------ liste noire (L5 : /v1/state, /v1/screenshot)

    static boolean isBlocked(String packageName) {
        if (packageName == null) {
            return false;
        }
        String lower = packageName.toLowerCase(Locale.ROOT);
        if (BLOCKED_PACKAGES.contains(lower)) {
            return true;
        }
        for (String word : BLOCKED_KEYWORDS) {
            if (lower.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> list(String... items) {
        return Collections.unmodifiableList(Arrays.asList(items));
    }
}
