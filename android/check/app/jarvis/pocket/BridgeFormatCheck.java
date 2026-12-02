package app.jarvis.pocket;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Banc PC (java pur) des formats de lecture du sous-lot L3 ({@link BridgeFormat}) : dates locales au format Termux,
 * types d'appel et de SMS, durées « MM:SS », ordre croissant, limites, clés exactes et types JSON (format
 * mesuré sur le téléphone le 15/11). Noms, numéros et textes inventés.
 * Sortie 0 = tout est bon.
 */
public final class BridgeFormatCheck {
    private static final long T0 = 1_700_000_000_000L;   // 2023-11-14 22:13:20 UTC
    private static int failures;

    public static void main(String[] args) throws Exception {
        dates();
        types();
        contacts();
        elapsed();
        calls();
        sms();
        notices();
        System.out.println(failures == 0 ? "BridgeFormatCheck OK" : "BridgeFormatCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void dates() {
        expect("date : epoch UTC", "1970-01-01 00:00:00".equals(BridgeFormat.date(0L, ZoneOffset.UTC)));
        expect("date : instant fixe UTC", "2023-11-14 22:13:20".equals(BridgeFormat.date(T0, ZoneOffset.UTC)));
        expect("date : heure locale (Bruxelles, hiver UTC+1)",
                "2023-11-14 23:13:20".equals(BridgeFormat.date(T0, ZoneId.of("Europe/Brussels"))));
        expect("date : heure locale (Bruxelles, été UTC+2)",
                "2024-07-01 02:00:00".equals(BridgeFormat.date(1_719_792_000_000L, ZoneId.of("Europe/Brussels"))));
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"));
            expect("date : chiffres ASCII quelle que soit la langue du téléphone",
                    BridgeFormat.date(T0, ZoneOffset.UTC).matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}"));
        } finally {
            Locale.setDefault(saved);
        }
        expect("date : millisecondes ignorées", "2023-11-14 22:13:20".equals(BridgeFormat.date(T0 + 999, ZoneOffset.UTC)));
    }

    private static void types() {
        String[] calls = {"UNKNOWN", "INCOMING", "OUTGOING", "MISSED", "VOICEMAIL", "REJECTED", "BLOCKED", "UNKNOWN"};
        boolean ok = true;
        for (int type = 0; type < calls.length; type++) {
            ok &= calls[type].equals(BridgeFormat.callType(type));
        }
        expect("type d'appel : 1..6 en majuscules Termux, 0 et 7 -> UNKNOWN", ok);
        expect("type d'appel : valeur inconnue -> UNKNOWN", "UNKNOWN".equals(BridgeFormat.callType(99))
                && "UNKNOWN".equals(BridgeFormat.callType(-1)));
        boolean inEnum = true;
        for (int type = -1; type < 10; type++) {
            inEnum &= BridgeFormat.CALL_TYPES.contains(BridgeFormat.callType(type));
        }
        expect("type d'appel : toujours dans l'énumération du contrat", inEnum);

        String[] sms = {"unknown", "inbox", "sent", "draft", "outbox", "failed", "queued", "unknown"};
        ok = true;
        for (int type = 0; type < sms.length; type++) {
            ok &= sms[type].equals(BridgeFormat.smsType(type));
        }
        expect("type de SMS : 1..6 en minuscules Termux, autre -> unknown", ok);
        boolean knownInEnum = true;
        for (int type = 1; type <= 6; type++) {
            knownInEnum &= BridgeFormat.SMS_TYPES.contains(BridgeFormat.smsType(type));
        }
        expect("type de SMS : les six types connus sont ceux du contrat", knownInEnum
                && BridgeFormat.SMS_TYPES.size() == 6);
    }

    private static void contacts() throws Exception {
        List<PhoneRows.Contact> rows = Arrays.asList(
                new PhoneRows.Contact("bruno Fictif", "0470 00 00 03"),
                new PhoneRows.Contact("Albert Inventé", "0470000002"),
                new PhoneRows.Contact("Bruno Fictif", "0470 00 00 01"),
                new PhoneRows.Contact(null, null));
        List<Object> out = BridgeFormat.contacts(rows);
        expect("contacts : une entrée par ligne reçue (4)", out.size() == 4);
        expect("contacts : ordre reçu gardé, aucun tri Java (ordre du fournisseur, ORDER BY display_name, comme Termux)",
                names(out, "name").equals(Arrays.asList("bruno Fictif", "Albert Inventé", "Bruno Fictif", ""))
                && "0470 00 00 01".equals(field(out, 2, "number")));
        expect("contacts : clés exactes {name, number}", keys(out, "name", "number"));
        expect("contacts : nom ou numéro absent -> chaîne vide", "".equals(field(out, 3, "name"))
                && "".equals(field(out, 3, "number")));
        termuxJoin();
        expect("contacts : liste immuable", unmodifiable(out));
        expect("contacts : JSON relu à l'identique", roundTrip(out));
        expect("contacts : liste vide -> []", BridgeFormat.contacts(Collections.emptyList()).isEmpty());
    }

    /**
     * Association de ContactListAPI.listContacts (Termux:API, master) : table des numéros lue dans l'ordre du curseur,
     * le DERNIER numéro lu d'une fiche remplace les précédents (SparseArray.put), puis une entrée par fiche de Contacts
     * qui a un numéro, dans l'ordre des fiches. Numéro sans fiche et fiche sans numéro : rien.
     */
    private static void termuxJoin() {
        List<PhoneRows.PhoneNumber> numbers = Arrays.asList(
                new PhoneRows.PhoneNumber(1, "0470 00 00 11"),
                new PhoneRows.PhoneNumber(2, "0470000022"),
                new PhoneRows.PhoneNumber(1, "+32 470 00 00 12"),     // 2e numéro de la fiche 1 : il gagne
                new PhoneRows.PhoneNumber(9, "0470000099"),           // fiche absente de Contacts
                new PhoneRows.PhoneNumber(5, "0470000055"),
                new PhoneRows.PhoneNumber(6, "0470000055"));          // même nom et même numéro, autre fiche
        List<PhoneRows.Person> people = Arrays.asList(
                new PhoneRows.Person(2, "Bruno Fictif"),
                new PhoneRows.Person(1, "Albert Inventé"),
                new PhoneRows.Person(4, "Sans Numéro"),
                new PhoneRows.Person(5, "Double Inventé"),
                new PhoneRows.Person(6, "Double Inventé"));
        List<PhoneRows.Contact> joined = BridgeFormat.termuxContacts(numbers, people);
        List<Object> out = BridgeFormat.contacts(joined);
        expect("contacts Termux : une entrée par fiche qui a un numéro (4 sur 6 numéros)", out.size() == 4);
        expect("contacts Termux : ordre des fiches gardé", names(out, "name").equals(
                Arrays.asList("Bruno Fictif", "Albert Inventé", "Double Inventé", "Double Inventé")));
        expect("contacts Termux : plusieurs numéros -> le dernier lu seulement",
                "+32 470 00 00 12".equals(field(out, 1, "number")));
        expect("contacts Termux : numéro sans fiche et fiche sans numéro écartés",
                !names(out, "number").contains("0470000099") && !names(out, "name").contains("Sans Numéro"));
        expect("contacts Termux : deux fiches identiques -> deux entrées (aucun dédoublonnage par valeur)",
                "0470000055".equals(field(out, 2, "number")) && "0470000055".equals(field(out, 3, "number")));
        expect("contacts Termux : listes vides -> []", BridgeFormat.termuxContacts(Collections.emptyList(),
                people).isEmpty() && BridgeFormat.termuxContacts(numbers, Collections.emptyList()).isEmpty());
    }

    /** Format de DateUtils.formatElapsedTime (relevé de termux-call-log le 15/11 : « MM:SS », « H:MM:SS »). */
    private static void elapsed() {
        expect("durée : 0 -> 00:00", "00:00".equals(BridgeFormat.elapsedTime(0)));
        expect("durée : 59 -> 00:59", "00:59".equals(BridgeFormat.elapsedTime(59)));
        expect("durée : 75 -> 01:15", "01:15".equals(BridgeFormat.elapsedTime(75)));
        expect("durée : 3599 -> 59:59", "59:59".equals(BridgeFormat.elapsedTime(3599)));
        expect("durée : 3600 -> 1:00:00 (heure sans zéro devant)", "1:00:00".equals(BridgeFormat.elapsedTime(3600)));
        expect("durée : 3661 -> 1:01:01", "1:01:01".equals(BridgeFormat.elapsedTime(3661)));
        expect("durée : 36000 -> 10:00:00", "10:00:00".equals(BridgeFormat.elapsedTime(36_000)));
        expect("durée : négative -> 00:00", "00:00".equals(BridgeFormat.elapsedTime(-5)));
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"));
            expect("durée : chiffres ASCII quelle que soit la langue", "05:07".equals(BridgeFormat.elapsedTime(307)));
        } finally {
            Locale.setDefault(saved);
        }
    }

    private static void calls() throws Exception {
        List<PhoneRows.Call> rows = new ArrayList<>();
        rows.add(new PhoneRows.Call("Nom Inventé", "+32470000001", 1, T0, 75, "89320000000000000001"));
        rows.add(new PhoneRows.Call("", "0470000002", 3, T0 + 3_600_000L, 0, null));
        rows.add(new PhoneRows.Call("  ", "", 2, T0 - 3_600_000L, -5, "2"));
        rows.add(new PhoneRows.Call(null, "0470000004", 5, T0 + 60_000L, 12, "1"));
        List<Object> out = BridgeFormat.callLog(rows, 3, ZoneOffset.UTC);
        expect("appels : limite 3 appliquée (les 3 plus récents)", out.size() == 3);
        expect("appels : ordre croissant, le plus récent en dernier (comme Termux)",
                "+32470000001".equals(field(out, 0, "phone_number"))
                        && "0470000004".equals(field(out, 1, "phone_number"))
                        && "0470000002".equals(field(out, 2, "phone_number")));
        expect("appels : clés exactes du contrat", keys(out, "name", "phone_number", "type", "date", "duration",
                "sim_id"));
        expect("appels : nom vide ou absent -> \"\" (jamais UNKNOWN)", "Nom Inventé".equals(field(out, 0, "name"))
                && "".equals(field(out, 1, "name")) && "".equals(field(out, 2, "name")));
        expect("appels : type INCOMING / REJECTED / MISSED", "INCOMING".equals(field(out, 0, "type"))
                && "REJECTED".equals(field(out, 1, "type")) && "MISSED".equals(field(out, 2, "type")));
        expect("appels : date locale", "2023-11-14 23:13:20".equals(field(out, 2, "date")));
        expect("appels : durée texte MM:SS", "01:15".equals(field(out, 0, "duration"))
                && "00:12".equals(field(out, 1, "duration")) && "00:00".equals(field(out, 2, "duration")));
        expect("appels : sim_id texte, vide si absent", "89320000000000000001".equals(field(out, 0, "sim_id"))
                && "".equals(field(out, 2, "sim_id")) && "1".equals(field(out, 1, "sim_id")));
        List<Object> all = BridgeFormat.callLog(rows, 500, ZoneOffset.UTC);
        expect("appels : durée négative ramenée à 00:00, nom blanc -> \"\"", all.size() == 4
                && "00:00".equals(field(all, 0, "duration")) && "".equals(field(all, 0, "name")));
        List<Object> one = BridgeFormat.callLog(rows, 1, ZoneOffset.UTC);
        expect("appels : limite 1 = le plus récent seul", one.size() == 1
                && "0470000002".equals(field(one, 0, "phone_number")));
        expect("appels : JSON relu à l'identique, liste immuable", roundTrip(all) && unmodifiable(all));
    }

    private static void sms() throws Exception {
        List<PhoneRows.Sms> rows = Arrays.asList(
                new PhoneRows.Sms(11L, "0470000011", "Zoé Inventée", 1, "texte inventé\nsur deux lignes 😀", T0, 42,
                        false),
                new PhoneRows.Sms(12L, "Banque-Fictive", "", 2, "", T0 + 1_000L, 43, true),
                new PhoneRows.Sms(10L, null, null, 0, null, T0 - 1_000L, 0, true));
        List<Object> out = BridgeFormat.smsList(rows, 50, ZoneOffset.UTC);
        expect("SMS : trois entrées, ordre croissant (le plus récent en dernier)", out.size() == 3
                && "".equals(field(out, 0, "address")) && "0470000011".equals(field(out, 1, "address"))
                && "Banque-Fictive".equals(field(out, 2, "address")));
        expect("SMS : clés du contrat, sender seulement si le numéro est au carnet",
                keysOf(out.get(0), "_id", "address", "number", "type", "body", "received", "threadid", "read")
                        && keysOf(out.get(1), "_id", "address", "number", "type", "body", "received", "threadid",
                        "read", "sender")
                        && keysOf(out.get(2), "_id", "address", "number", "type", "body", "received", "threadid",
                        "read"));
        expect("SMS : _id entier", Long.valueOf(10).equals(field(out, 0, "_id"))
                && Long.valueOf(11).equals(field(out, 1, "_id")) && Long.valueOf(12).equals(field(out, 2, "_id")));
        expect("SMS : sender = nom du carnet", "Zoé Inventée".equals(field(out, 1, "sender")));
        expect("SMS : number = address", field(out, 2, "address").equals(field(out, 2, "number"))
                && field(out, 1, "address").equals(field(out, 1, "number")));
        expect("SMS : types unknown / inbox / sent", "unknown".equals(field(out, 0, "type"))
                && "inbox".equals(field(out, 1, "type")) && "sent".equals(field(out, 2, "type")));
        expect("SMS : received = date locale", "2023-11-14 22:13:20".equals(field(out, 1, "received")));
        expect("SMS : threadid entier, read booléen", Long.valueOf(42).equals(field(out, 1, "threadid"))
                && Boolean.FALSE.equals(field(out, 1, "read")) && Boolean.TRUE.equals(field(out, 2, "read")));
        expect("SMS : texte gardé tel quel (retour à la ligne, emoji)",
                "texte inventé\nsur deux lignes 😀".equals(field(out, 1, "body")));
        List<Object> one = BridgeFormat.smsList(rows, 1, ZoneOffset.UTC);
        expect("SMS : limite 1 = le plus récent seul", one.size() == 1 && Long.valueOf(12).equals(field(one, 0, "_id")));
        List<Object> tie = BridgeFormat.smsList(Arrays.asList(new PhoneRows.Sms(21L, "a", null, 1, "", T0, 1, true),
                new PhoneRows.Sms(20L, "b", null, 1, "", T0, 1, true)), 50, ZoneOffset.UTC);
        expect("SMS : même date, curseur [21, 20] -> rendu inversé [20, 21]", Long.valueOf(20).equals(field(tie, 0, "_id")));
        List<Object> tie2 = BridgeFormat.smsList(Arrays.asList(new PhoneRows.Sms(20L, "a", null, 1, "", T0, 1, true),
                new PhoneRows.Sms(21L, "b", null, 1, "", T0, 1, true)), 50, ZoneOffset.UTC);
        expect("SMS : même date, curseur [20, 21] -> rendu inversé [21, 20] (Termux : moveToLast / moveToPrevious, "
                + "aucun départage par _id)", Long.valueOf(21).equals(field(tie2, 0, "_id"))
                && Long.valueOf(20).equals(field(tie2, 1, "_id")));
        List<Object> cut = BridgeFormat.smsList(Arrays.asList(new PhoneRows.Sms(31L, "a", null, 1, "", T0, 1, true),
                new PhoneRows.Sms(30L, "b", null, 1, "", T0, 1, true),
                new PhoneRows.Sms(29L, "c", null, 1, "", T0, 1, true)), 2, ZoneOffset.UTC);
        expect("SMS : même date, limite 2 -> les 2 premiers du curseur, inversés", cut.size() == 2
                && Long.valueOf(30).equals(field(cut, 0, "_id")) && Long.valueOf(31).equals(field(cut, 1, "_id")));
        List<Object> you = BridgeFormat.smsList(Arrays.asList(
                new PhoneRows.Sms(41L, "0470000041", "Zoé Inventée", 2, "", T0, 1, true),
                new PhoneRows.Sms(42L, "0470000041", "Zoé Inventée", 1, "", T0 + 1, 1, true),
                new PhoneRows.Sms(43L, "0470000043", "", 2, "", T0 + 2, 1, true)), 50, ZoneOffset.UTC);
        expect("SMS : envoyé à un numéro du carnet -> sender \"You\" (SmsInboxAPI.writeElement)",
                "You".equals(field(you, 0, "sender")));
        expect("SMS : reçu d'un numéro du carnet -> sender = nom", "Zoé Inventée".equals(field(you, 1, "sender")));
        expect("SMS : envoyé hors carnet -> pas de sender", !((Map<?, ?>) you.get(2)).containsKey("sender"));
        List<Object> short_ = BridgeFormat.smsList(
                Collections.singletonList(new PhoneRows.Sms("x", 1, "", T0, 1, true)), 5, ZoneOffset.UTC);
        expect("SMS : forme courte des bancs -> _id 0, pas de sender", keysOf(short_.get(0),
                "_id", "address", "number", "type", "body", "received", "threadid", "read")
                && Long.valueOf(0).equals(field(short_, 0, "_id")));
        expect("SMS : JSON relu à l'identique, liste immuable", roundTrip(out) && unmodifiable(out));
    }

    private static void notices() throws Exception {
        List<PhoneRows.Notice> rows = Arrays.asList(
                new PhoneRows.Notice("0|org.exemple.chat|7|conv|10100", 7, "conv", "groupe-inventé", "org.exemple.chat",
                        "Titre inventé", "texte inventé", Arrays.asList("ligne une", null), T0),
                new PhoneRows.Notice("0|org.exemple.meteo|2|null|10100", 2, null, null, "org.exemple.meteo", null, null,
                        null, T0 + 5_000L));
        List<Object> out = BridgeFormat.notifications(rows, ZoneOffset.UTC);
        expect("notifications : instantané complet, ordre d'Android gardé (aucun tri)", out.size() == 2
                && "org.exemple.chat".equals(field(out, 0, "packageName"))
                && "org.exemple.meteo".equals(field(out, 1, "packageName")));
        expect("notifications : clés du contrat, lines seulement si la notification en a",
                keysOf(out.get(0), "key", "id", "tag", "group", "packageName", "title", "content", "lines", "when")
                        && keysOf(out.get(1), "key", "id", "tag", "group", "packageName", "title", "content", "when"));
        expect("notifications : id entier, tag vide si absent", Long.valueOf(2).equals(field(out, 1, "id"))
                && "".equals(field(out, 1, "tag")) && "conv".equals(field(out, 0, "tag")));
        expect("notifications : group texte, vide si absent", "groupe-inventé".equals(field(out, 0, "group"))
                && "".equals(field(out, 1, "group")));
        expect("notifications : lines = liste de textes (ligne nulle -> \"\")",
                Arrays.asList("ligne une", "").equals(field(out, 0, "lines")));
        List<Object> empty = BridgeFormat.notifications(Collections.singletonList(new PhoneRows.Notice("k", 1, null,
                "p", "t", "c", Collections.<String>emptyList(), T0)), ZoneOffset.UTC);
        expect("notifications : liste de lignes vide -> pas de clé lines",
                !((Map<?, ?>) empty.get(0)).containsKey("lines") && "".equals(field(empty, 0, "group")));
        expect("notifications : when = date locale", "2023-11-14 22:13:25".equals(field(out, 1, "when")));
        expect("notifications : titre et contenu absents -> \"\"", "".equals(field(out, 1, "title"))
                && "".equals(field(out, 1, "content")));
        expect("notifications : JSON relu à l'identique, liste immuable", roundTrip(out) && unmodifiable(out));
    }

    // ------------------------------------------------------------------ outils

    private static Object field(List<Object> rows, int index, String key) {
        return ((Map<?, ?>) rows.get(index)).get(key);
    }

    private static List<Object> names(List<Object> rows, String key) {
        List<Object> out = new ArrayList<>();
        for (Object row : rows) {
            out.add(((Map<?, ?>) row).get(key));
        }
        return out;
    }

    /** Clés exactes ET dans l'ordre (sortie JSON stable). */
    private static boolean keys(List<Object> rows, String... expected) {
        for (Object row : rows) {
            if (!new ArrayList<>(((Map<?, ?>) row).keySet()).equals(Arrays.asList(expected))) {
                return false;
            }
        }
        return true;
    }

    /** Clés exactes ET dans l'ordre pour un objet. */
    private static boolean keysOf(Object row, String... expected) {
        return new ArrayList<>(((Map<?, ?>) row).keySet()).equals(Arrays.asList(expected));
    }

    private static boolean unmodifiable(List<Object> rows) {
        try {
            rows.add("x");
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        }
    }

    private static boolean roundTrip(List<Object> rows) throws Exception {
        return BridgeJson.parse(BridgeJson.write(rows)).equals(rows);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-80s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
