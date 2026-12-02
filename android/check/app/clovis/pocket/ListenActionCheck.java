package app.clovis.pocket;

import java.util.HashMap;
import java.util.Map;

/**
 * Banc d'essai PC de {@link ListenAction} : type fermé, bornes des nombres et des textes, jamais de destinataire. 1.46 :
 * durée du minuteur en secondes (champ {@code seconds} du serveur), contenu de l'intent ({@link ListenActions.Plan}) et
 * étape LANCE de la trace.
 */
public final class ListenActionCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        timer();
        timerSeconds();
        alarm();
        mail();
        closedFormat();
        texts();
        intentPlan();
        launchTrace();
        aging();
        System.out.println(failures == 0 ? "ListenActionCheck OK (" + cases + " cas)"
                : "ListenActionCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static boolean bad(Map<String, Object> m) {
        ListenAction.Parsed p = ListenAction.parse(m);
        return p.action == null && p.error != null && !p.error.isEmpty();
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    private static void timer() {
        ListenAction.Parsed p = ListenAction.parse(map("type", "timer", "minutes", 15, "label", "Sortir le pain"));
        expect("minuteur valide", p.action != null && p.action.kind == ListenAction.Kind.TIMER
                && p.action.minutes == 15 && "Sortir le pain".equals(p.action.label) && p.error == null);
        expect("minuteur 1 minute accepté", ListenAction.parse(map("type", "timer", "minutes", 1)).action != null);
        expect("minuteur 1 440 minutes accepté", ListenAction.parse(map("type", "timer", "minutes", 1440)).action != null);
        expect("minuteur 0 refusé", bad(map("type", "timer", "minutes", 0)));
        expect("minuteur 1 441 refusé", bad(map("type", "timer", "minutes", 1441)));
        expect("minuteur négatif refusé", bad(map("type", "timer", "minutes", -5)));
        expect("minuteur sans durée refusé", bad(map("type", "timer", "label", "x")));
        expect("durée en Long acceptée", ListenAction.parse(map("type", "timer", "minutes", 20L)).action != null);
        expect("durée en Double entier acceptée", ListenAction.parse(map("type", "timer", "minutes", 20.0)).action != null);
        expect("durée 2,5 refusée", bad(map("type", "timer", "minutes", 2.5)));
        expect("durée texte refusée", bad(map("type", "timer", "minutes", "15")));
        expect("durée NaN refusée", bad(map("type", "timer", "minutes", Double.NaN)));
        expect("durée booléenne refusée", bad(map("type", "timer", "minutes", Boolean.TRUE)));
    }

    private static void alarm() {
        ListenAction.Parsed p = ListenAction.parse(map("type", "alarm", "hour", 18, "minute", 30, "label", "Appeler"));
        expect("alarme valide", p.action != null && p.action.kind == ListenAction.Kind.ALARM && p.action.hour == 18
                && p.action.minute == 30);
        expect("00:00 accepté", ListenAction.parse(map("type", "alarm", "hour", 0, "minute", 0)).action != null);
        expect("23:59 accepté", ListenAction.parse(map("type", "alarm", "hour", 23, "minute", 59)).action != null);
        expect("heure 24 refusée", bad(map("type", "alarm", "hour", 24, "minute", 0)));
        expect("heure -1 refusée", bad(map("type", "alarm", "hour", -1, "minute", 0)));
        expect("minute 60 refusée", bad(map("type", "alarm", "hour", 10, "minute", 60)));
        expect("minute manquante refusée", bad(map("type", "alarm", "hour", 10)));
    }

    private static void mail() {
        ListenAction.Parsed p = ListenAction.parse(map("type", "mail", "subject", "Compte rendu", "body", "Bonjour,\nvoici."));
        expect("brouillon de mail valide", p.action != null && p.action.kind == ListenAction.Kind.MAIL
                && "Compte rendu".equals(p.action.subject) && p.action.body.contains("\n"));
        expect("mail : jamais de destinataire (to)", bad(map("type", "mail", "subject", "s", "to", "a@b.c")));
        expect("mail : jamais de destinataire (recipient, cc, bcc)", bad(map("type", "mail", "subject", "s",
                "recipient", "x")) && bad(map("type", "mail", "subject", "s", "cc", "x"))
                && bad(map("type", "mail", "subject", "s", "bcc", "x")));
        expect("mail : clés de destinataire refusées quelle que soit la casse", bad(map("type", "mail", "subject", "s",
                "To", "x")) && bad(map("type", "mail", "subject", "s", "CC", "x")) && bad(map("type", "mail",
                "subject", "s", "Bcc", "x")) && bad(map("type", "mail", "subject", "s", "RECIPIENTS", "x"))
                && bad(map("type", "mail", "subject", "s", "Email", "x")) && bad(map("type", "mail", "subject", "s",
                "Address", "x")));
        expect("mail : objet avec retour à la ligne refusé", bad(map("type", "mail", "subject", "a\nCc: x@y.z"))
                && bad(map("type", "mail", "subject", "a\rb")));
        expect("mail : corps multiligne gardé tel quel", "a@b.c\nCc: x@y.z".equals(ListenAction.parse(map("type",
                "mail", "subject", "s", "body", "a@b.c\nCc: x@y.z")).action.body));
        expect("mail : objet d'une ligne accepté", ListenAction.parse(map("type", "mail", "subject", "Bilan 12 &"
                + " suite")).action != null);
        expect("mail sans objet ni corps refusé", bad(map("type", "mail")));
        expect("mail : corps de 600 caractères accepté", ListenAction.parse(map("type", "mail", "subject", "s", "body",
                repeat('a', 600))).action != null);
        expect("mail : corps de 601 caractères refusé", bad(map("type", "mail", "subject", "s", "body", repeat('a', 601))));
        expect("mail : objet de 81 caractères refusé", bad(map("type", "mail", "subject", repeat('a', 81))));
    }

    private static void closedFormat() {
        expect("type inconnu refusé", bad(map("type", "sms", "minutes", 5)));
        expect("type absent refusé", bad(map("minutes", 5)));
        expect("type non texte refusé", bad(map("type", 5)));
        expect("table nulle refusée", ListenAction.parse(null).action == null && ListenAction.parse(null).error != null);
        expect("types envoyer / appeler / payer jamais acceptés", bad(map("type", "send")) && bad(map("type", "call"))
                && bad(map("type", "pay")));
        expect("casse du type : refusée (format fermé)", bad(map("type", "TIMER", "minutes", 5)));
        expect("champs inconnus ignorés", ListenAction.parse(map("type", "timer", "minutes", 5, "session", "x")).action
                != null);
    }

    private static void texts() {
        expect("étiquette de 80 caractères acceptée", ListenAction.parse(map("type", "timer", "minutes", 5, "label",
                repeat('a', 80))).action != null);
        expect("étiquette de 81 caractères refusée", bad(map("type", "timer", "minutes", 5, "label", repeat('a', 81))));
        expect("étiquette non texte refusée", bad(map("type", "timer", "minutes", 5, "label", 12)));
        ListenAction.Parsed p = ListenAction.parse(map("type", "timer", "minutes", 5, "label", "  a\u0000b\u0007c  "));
        expect("caractères de contrôle retirés, bords nettoyés", p.action != null && "abc".equals(p.action.label));
        expect("étiquette absente -> vide", "".equals(ListenAction.parse(map("type", "timer", "minutes", 5)).action.label));
    }

    private static ListenAction ok(Object... kv) {
        return ListenAction.parse(map(kv)).action;
    }

    /** 1.46 : « seconds » présent = durée du minuteur ; absent = minutes x 60 (comportement 1.45 exact). */
    private static void timerSeconds() {
        ListenAction a = ok("type", "timer", "minutes", 9, "seconds", 540, "label", "Pizza");
        expect("seconds : durée du minuteur", a != null && a.seconds == 540 && a.minutes == 9);
        ListenAction late = ok("type", "timer", "minutes", 3, "seconds", 187);
        expect("seconds : 187 s reste 187 s (pas 3 x 60)", late != null && late.seconds == 187 && late.minutes == 3);
        ListenAction old = ok("type", "timer", "minutes", 15);
        expect("sans seconds : minutes x 60 (1.45 exact)", old != null && old.seconds == 900 && old.minutes == 15);
        Map<String, Object> nul = map("type", "timer", "minutes", 15);
        nul.put("seconds", null);
        expect("seconds nul = absent : minutes x 60", ListenAction.parse(nul).action != null
                && ListenAction.parse(nul).action.seconds == 900);
        expect("seconds 1 accepté", ok("type", "timer", "minutes", 1, "seconds", 1) != null
                && ok("type", "timer", "minutes", 1, "seconds", 1).seconds == 1);
        expect("seconds 86 400 accepté", ok("type", "timer", "minutes", 1440, "seconds", 86400) != null
                && ok("type", "timer", "minutes", 1440, "seconds", 86400).seconds == 86400);
        expect("seconds 0 refusé (jamais rattrapé par minutes)", bad(map("type", "timer", "minutes", 5, "seconds", 0)));
        expect("seconds 86 401 refusé", bad(map("type", "timer", "minutes", 5, "seconds", 86401)));
        expect("seconds négatif refusé", bad(map("type", "timer", "minutes", 5, "seconds", -60)));
        expect("seconds 2,5 refusé", bad(map("type", "timer", "minutes", 5, "seconds", 2.5)));
        expect("seconds texte refusé", bad(map("type", "timer", "minutes", 5, "seconds", "540")));
        expect("seconds booléen refusé", bad(map("type", "timer", "minutes", 5, "seconds", Boolean.TRUE)));
        expect("seconds NaN refusé", bad(map("type", "timer", "minutes", 5, "seconds", Double.NaN)));
        expect("seconds en Long et en Double entier acceptés", ok("type", "timer", "minutes", 9, "seconds", 540L).seconds
                == 540 && ok("type", "timer", "minutes", 9, "seconds", 540.0).seconds == 540);
        ListenAction alone = ok("type", "timer", "seconds", 187);
        expect("seconds sans minutes : accepté, minutes = arrondi", alone != null && alone.seconds == 187
                && alone.minutes == 3);
        expect("seconds 20 sans minutes : 1 minute au moins", ok("type", "timer", "seconds", 20).minutes == 1);
        expect("seconds valide mais minutes hors bornes : refusé", bad(map("type", "timer", "minutes", 0, "seconds", 60))
                && bad(map("type", "timer", "minutes", 1441, "seconds", 60))
                && bad(map("type", "timer", "minutes", "9", "seconds", 60)));
        expect("alarme et mail : pas de secondes", ok("type", "alarm", "hour", 18, "minute", 30, "seconds", 99).seconds
                == 0 && ok("type", "mail", "subject", "s", "seconds", 99).seconds == 0);
    }

    /** Ce que l'intent portera (pur) : la durée en SECONDES, l'Horloge toujours montrée (EXTRA_SKIP_UI faux). */
    private static void intentPlan() {
        ListenActions.Plan t = ListenActions.Plan.of(ok("type", "timer", "minutes", 9, "seconds", 540, "label", "Pizza"));
        expect("intent minuteur : action SET_TIMER", "android.intent.action.SET_TIMER".equals(t.intentAction));
        expect("intent minuteur : EXTRA_LENGTH = seconds", t.lengthSeconds == 540 && "Pizza".equals(t.message));
        expect("intent minuteur : 187 s, pas 180", ListenActions.Plan.of(ok("type", "timer", "minutes", 3, "seconds",
                187)).lengthSeconds == 187);
        expect("intent minuteur sans seconds : minutes x 60", ListenActions.Plan.of(ok("type", "timer", "minutes",
                15)).lengthSeconds == 900);
        ListenActions.Plan al = ListenActions.Plan.of(ok("type", "alarm", "hour", 18, "minute", 30, "label", "Appeler"));
        expect("intent alarme : inchangé", "android.intent.action.SET_ALARM".equals(al.intentAction) && al.hour == 18
                && al.minute == 30 && "Appeler".equals(al.message) && al.lengthSeconds == 0);
        ListenActions.Plan m = ListenActions.Plan.of(ok("type", "mail", "subject", "Bilan", "body", "a\nb"));
        expect("intent mail : mailto nu, objet et corps à part", "android.intent.action.SENDTO".equals(m.intentAction)
                && "mailto:".equals(m.data) && "Bilan".equals(m.subject) && "a\nb".equals(m.body));
        expect("EXTRA_SKIP_UI reste faux (l'Horloge s'ouvre)", !t.skipUi && !al.skipUi && !m.skipUi);
        expect("type de trace : minuteur, alarme, courriel", t.type == ListenTrace.Action.MINUTEUR
                && al.type == ListenTrace.Action.ALARME && m.type == ListenTrace.Action.COURRIEL);
    }

    /** Trace en mémoire : horloge fixe, lignes gardées. */
    private static final class Probe implements ListenTrace.Clock, ListenTrace.Sink {
        final java.util.List<String> lines = new java.util.ArrayList<>();

        @Override
        public long wallMs() {
            return 1_795_000_000_000L;
        }

        @Override
        public int offsetMinutes(long wallMs) {
            return 60;
        }

        @Override
        public void line(String line) {
            lines.add(line);
        }

        String last() {
            return lines.isEmpty() ? "" : lines.get(lines.size() - 1);
        }
    }

    /** Étape LANCE : le type et l'issue, jamais l'étiquette. */
    private static void launchTrace() {
        Probe p = new Probe();
        ListenTrace t = new ListenTrace(p, p);
        t.seance();
        ListenActions.Plan.traceLaunch(t, ok("type", "timer", "minutes", 9, "seconds", 540, "label", "Sortir le pain"), null);
        expect("LANCE : minuteur parti", p.last().endsWith(" LANCE parti type=minuteur"));
        ListenActions.Plan.traceLaunch(t, ok("type", "alarm", "hour", 18, "minute", 30), ListenActions.Texts.NO_ALARM_PERMISSION);
        expect("LANCE : alarme refusée par Android", p.last().endsWith(" LANCE refuse type=alarme"));
        ListenActions.Plan.traceLaunch(t, ok("type", "mail", "subject", "Bilan"), ListenActions.Texts.NO_APP);
        expect("LANCE : courriel sans application", p.last().endsWith(" LANCE sans_appli type=courriel"));
        expect("LANCE : issues fermées", ListenActions.Plan.launchOf(null) == ListenTrace.Launch.PARTI
                && ListenActions.Plan.launchOf(ListenActions.Texts.NO_ALARM_PERMISSION) == ListenTrace.Launch.REFUSE
                && ListenActions.Plan.launchOf(ListenActions.Texts.NO_APP) == ListenTrace.Launch.SANS_APPLI
                && ListenActions.Plan.launchOf("autre cause") == ListenTrace.Launch.SANS_APPLI);
        boolean clean = p.lines.size() == 3;
        for (String line : p.lines) {
            clean &= ListenTrace.wellFormed(line) && !line.contains("pain") && !line.contains("Sortir")
                    && !line.contains("Bilan");
        }
        expect("LANCE : 3 lignes au format, sans étiquette ni objet", clean);
        ListenActions.Plan.traceLaunch(t, ok("type", "timer", "minutes", 9, "seconds", 540, "label", "Sortir le pain"),
                ListenActions.Texts.LATE);
        expect("LANCE : minuteur lancé trop tard (délai passé), rien n'est parti", p.last().endsWith(
                " LANCE trop_tard type=minuteur") && ListenTrace.wellFormed(p.last())
                && ListenActions.Plan.launchOf(ListenActions.Texts.LATE) == ListenTrace.Launch.TROP_TARD
                && "Délai déjà passé.".equals(ListenActions.Texts.LATE));
    }

    /**
     * Relecture 1.46 (M2) : le reste rendu par le serveur vaut à l'accord. Par la page, le minuteur part sur un second
     * appui : il perd les secondes entières passées depuis l'accord ; reste nul = rien ne part.
     */
    private static void aging() {
        ListenAction fresh = ok("type", "timer", "minutes", 9, "seconds", 540, "label", "Pizza");
        expect("sans heure d'accord : le minuteur part tel quel, quelle que soit l'heure (1.45)", fresh.grantedAtMs == -1
                && fresh.due(0L) == fresh && fresh.due(99_999_999L) == fresh);
        ListenAction a = fresh.grantedAt(1000L);
        expect("accord : même minuteur, heure notée, l'original n'est pas modifié", a != fresh && a.grantedAtMs == 1000L
                && a.seconds == 540 && a.minutes == 9 && "Pizza".equals(a.label) && a.kind == ListenAction.Kind.TIMER
                && fresh.grantedAtMs == -1);
        expect("lancé à l'instant (bandeau) : 540 s, la même action", a.due(1000L) == a && a.due(1999L) == a);
        expect("lancé 1 s après : 539 s", a.due(2000L).seconds == 539 && a.due(2999L).seconds == 539);
        ListenAction five = a.due(1000L + 300_000L);
        expect("lancé 5 min après l'accord : 240 s, 4 minutes, même étiquette", five.seconds == 240 && five.minutes == 4
                && "Pizza".equals(five.label) && five.kind == ListenAction.Kind.TIMER);
        expect("le reste d'un reste ne se déduit pas deux fois", five.due(1000L + 300_000L) == five
                && five.due(1000L + 310_000L).seconds == 230);
        expect("une seconde avant la fin : 1 s, 1 minute au moins", a.due(1000L + 539_000L).seconds == 1
                && a.due(1000L + 539_999L).seconds == 1 && a.due(1000L + 539_000L).minutes == 1);
        expect("délai passé : rien à lancer (null), jamais une durée nulle ou négative", a.due(1000L + 540_000L) == null
                && a.due(1000L + 86_400_000L) == null && a.due(Long.MAX_VALUE) == null);
        expect("horloge reculée : jamais plus que le reste accordé", a.due(0L) == a && a.due(-5000L) == a);
        ListenAction alarm = ok("type", "alarm", "hour", 18, "minute", 30, "label", "Appeler").grantedAt(1000L);
        ListenAction mail = ok("type", "mail", "subject", "Bilan").grantedAt(1000L);
        expect("alarme et courriel : jamais vieillis", alarm.due(1000L + 86_400_000L) == alarm && alarm.hour == 18
                && mail.due(1000L + 86_400_000L) == mail && "Bilan".equals(mail.subject));
        expect("intent du minuteur vieilli : EXTRA_LENGTH = le reste", ListenActions.Plan.of(five).lengthSeconds == 240
                && !ListenActions.Plan.of(five).skipUi);
    }
}
