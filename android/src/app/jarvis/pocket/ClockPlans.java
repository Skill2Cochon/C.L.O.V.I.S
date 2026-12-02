package app.jarvis.pocket;

/**
 * Minuteur et alarme demandés par un ORDRE DIRECT de l'utilisateur (1.52, java pur : banc ClockPlansCheck). Classe
 * neuve, limitée à `timer` et `alarm` ; {@code ListenActions} (écoute, proposition d'un tiers entendu) n'est pas
 * touchée et garde sa règle « jamais sans écran ». Ici `skipUi` est un paramètre : l'Horloge s'ouvre pour valider
 * (faux) ou le réglage part sans écran (vrai, À MESURER). Les valeurs des clés recopient celles d'AlarmClock.
 */
final class ClockPlans {
    static final String ACTION_SET_TIMER = "android.intent.action.SET_TIMER";
    static final String ACTION_SET_ALARM = "android.intent.action.SET_ALARM";
    static final String EXTRA_LENGTH = "android.intent.extra.alarm.LENGTH";
    static final String EXTRA_HOUR = "android.intent.extra.alarm.HOUR";
    static final String EXTRA_MINUTES = "android.intent.extra.alarm.MINUTES";
    static final String EXTRA_MESSAGE = "android.intent.extra.alarm.MESSAGE";
    static final String EXTRA_SKIP_UI = "android.intent.extra.alarm.SKIP_UI";

    static final String TIMER = "timer";
    static final String ALARM = "alarm";
    static final int SECONDS_MIN = 1;
    static final int SECONDS_MAX = 86_400;

    private ClockPlans() {
    }

    /** Ce que l'intent portera ; {@code lengthSeconds} vaut 0 pour une alarme, {@code hour} et {@code minute} pour un minuteur. */
    static final class Plan {
        final String kind;
        final String intentAction;
        final int lengthSeconds;
        final int hour;
        final int minute;
        final String message;
        final boolean skipUi;

        private Plan(String kind, String intentAction, int lengthSeconds, int hour, int minute, String message,
                boolean skipUi) {
            this.kind = kind;
            this.intentAction = intentAction;
            this.lengthSeconds = lengthSeconds;
            this.hour = hour;
            this.minute = minute;
            this.message = message;
            this.skipUi = skipUi;
        }

        boolean isTimer() {
            return TIMER.equals(kind);
        }
    }

    /** Plan d'un minuteur ou d'une alarme, ou null si le type ou une borne est hors contrat. */
    static Plan plan(String kind, long seconds, long hour, long minute, String label, boolean skipUi) {
        if (!MediaRules.labelOk(label)) {
            return null;
        }
        if (TIMER.equals(kind)) {
            if (seconds < SECONDS_MIN || seconds > SECONDS_MAX) {
                return null;
            }
            return new Plan(TIMER, ACTION_SET_TIMER, (int) seconds, 0, 0, label, skipUi);
        }
        if (ALARM.equals(kind)) {
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                return null;
            }
            return new Plan(ALARM, ACTION_SET_ALARM, 0, (int) hour, (int) minute, label, skipUi);
        }
        return null;
    }

    /** Étiquette du journal : jamais l'étiquette de l'utilisateur. */
    static String traceLine(Plan plan, String result, String confirmed) {
        return "horloge : " + plan.kind + ", skip_ui " + (plan.skipUi ? "oui" : "non") + ", résultat " + result
                + ", confirmé " + confirmed;
    }
}
