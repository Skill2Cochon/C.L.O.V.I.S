package app.jarvis.pocket;

/** Banc PC (java pur) de {@link ClockPlans} : minuteur, alarme, bornes, skip_ui en paramètre, journal sans étiquette. */
public final class ClockPlansCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        ClockPlans.Plan timer = ClockPlans.plan("timer", 300, 0, 0, "pâtes", true);
        expect("minuteur : action et durée", timer != null && timer.isTimer()
                && "android.intent.action.SET_TIMER".equals(timer.intentAction) && timer.lengthSeconds == 300
                && timer.skipUi && "pâtes".equals(timer.message));
        ClockPlans.Plan visible = ClockPlans.plan("timer", 60, 0, 0, "", false);
        expect("minuteur : skip_ui faux porté tel quel", visible != null && !visible.skipUi && visible.message.isEmpty());
        ClockPlans.Plan alarm = ClockPlans.plan("alarm", 0, 7, 30, "réveil", true);
        expect("alarme : action, heure, minute", alarm != null && !alarm.isTimer()
                && "android.intent.action.SET_ALARM".equals(alarm.intentAction) && alarm.hour == 7 && alarm.minute == 30
                && alarm.lengthSeconds == 0);
        expect("clés d'extras d'AlarmClock", "android.intent.extra.alarm.LENGTH".equals(ClockPlans.EXTRA_LENGTH)
                && "android.intent.extra.alarm.HOUR".equals(ClockPlans.EXTRA_HOUR)
                && "android.intent.extra.alarm.MINUTES".equals(ClockPlans.EXTRA_MINUTES)
                && "android.intent.extra.alarm.MESSAGE".equals(ClockPlans.EXTRA_MESSAGE)
                && "android.intent.extra.alarm.SKIP_UI".equals(ClockPlans.EXTRA_SKIP_UI));
        expect("minuteur : 1 s et 86 400 s permis", ClockPlans.plan("timer", 1, 0, 0, "", true) != null
                && ClockPlans.plan("timer", 86_400, 0, 0, "", true) != null);
        expect("minuteur : 0, négatif et 86 401 refusés", ClockPlans.plan("timer", 0, 0, 0, "", true) == null
                && ClockPlans.plan("timer", -5, 0, 0, "", true) == null
                && ClockPlans.plan("timer", 86_401, 0, 0, "", true) == null
                && ClockPlans.plan("timer", Long.MAX_VALUE, 0, 0, "", true) == null);
        expect("alarme : bornes 0:00 et 23:59 permises", ClockPlans.plan("alarm", 0, 0, 0, "", true) != null
                && ClockPlans.plan("alarm", 0, 23, 59, "", true) != null);
        expect("alarme : 24 h, 60 min, négatifs refusés", ClockPlans.plan("alarm", 0, 24, 0, "", true) == null
                && ClockPlans.plan("alarm", 0, 0, 60, "", true) == null && ClockPlans.plan("alarm", 0, -1, 0, "", true) == null
                && ClockPlans.plan("alarm", 0, 0, -1, "", true) == null);
        expect("type inconnu ou nul refusé", ClockPlans.plan("calendar", 5, 1, 1, "", true) == null
                && ClockPlans.plan("", 5, 1, 1, "", true) == null && ClockPlans.plan(null, 5, 1, 1, "", true) == null);
        expect("étiquette : 40 permis, 41 et contrôle refusés", ClockPlans.plan("timer", 5, 0, 0, "x".repeat(40), true) != null
                && ClockPlans.plan("timer", 5, 0, 0, "x".repeat(41), true) == null
                && ClockPlans.plan("timer", 5, 0, 0, "a\nb", true) == null && ClockPlans.plan("timer", 5, 0, 0, null, true) == null);
        String line = ClockPlans.traceLine(ClockPlans.plan("timer", 5, 0, 0, "secret-étiquette", true), "ok", "inconnu");
        expect("journal : « horloge : timer, skip_ui oui, résultat ok, confirmé inconnu », sans étiquette",
                "horloge : timer, skip_ui oui, résultat ok, confirmé inconnu".equals(line) && !line.contains("secret"));
        expect("journal : alarme, skip_ui non", "horloge : alarm, skip_ui non, résultat a11y_off, confirmé inconnu"
                .equals(ClockPlans.traceLine(ClockPlans.plan("alarm", 0, 1, 1, "x", false), "a11y_off", "inconnu")));
        expect("journal : alarme confirmée, jamais l'heure demandée", "horloge : alarm, skip_ui oui, résultat ok, confirmé oui"
                .equals(ClockPlans.traceLine(ClockPlans.plan("alarm", 0, 7, 42, "x", true), "ok", "oui")));
        System.out.println(failures == 0 ? "ClockPlansCheck OK (" + cases + " cas)" : "ClockPlansCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }
}
