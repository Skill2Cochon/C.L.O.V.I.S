package app.clovis.pocket;

import java.util.Map;

/**
 * Mode d'écoute du micro de veille (1.42), lu du réglage serveur {@code listen_mode}. Classe pure, sans Android.
 * Porte aussi les textes (notification, état) : le texte de {@link #CONTINUOUS} est la SEULE source du titre de
 * {@code WakeNotifier} (littéral 1.41). Aucun texte entendu ni valeur reçue dans un journal : clés fixes seulement.
 */
enum MicMode {
    CONTINUOUS("continuous", UiText.t("mic_continuous_title", "Clovis écoute — dis \"Hey Jarvis\" (le mot d'éveil)"), ""),
    CONDITIONAL("conditional", UiText.t("mic_conditional_title", "Clovis écoute le mot d'éveil quand le téléphone est déverrouillé."),
            UiText.t("mic_conditional_short", "Mot d'éveil seulement téléphone déverrouillé.")),
    ON_DEMAND("on_demand", UiText.t("mic_on_demand_title", "Clovis n'écoute pas le mot d'éveil. Touche « Parler » pour lui parler."),
            UiText.t("mic_on_demand_short", "Mot d'éveil coupé : touche « Parler »."));

    static final String ORIGIN_PAGE = "page";
    static final String ORIGIN_POLL = "sondage";
    static final String ORIGIN_CACHE = "cache";
    static final String ORIGIN_UNKNOWN = "inconnue";

    private final String key;
    private final String notificationText;
    private final String stateText;

    MicMode(String key, String notificationText, String stateText) {
        this.key = key;
        this.notificationText = notificationText;
        this.stateText = stateText;
    }

    /** Valeur du réglage serveur (aussi la valeur gardée en cache). */
    String key() {
        return key;
    }

    /** Titre de la notification de premier plan. */
    String notificationText() {
        return notificationText;
    }

    /** Phrase d'état pour la page ; vide en {@link #CONTINUOUS} (comportement 1.41 : rien de plus). */
    String stateText() {
        return stateText;
    }

    /** Lit {@code body.settings.listen_mode} (corps imbriqué). Absent, non chaîne ou inconnu : null. */
    static MicMode fromSettings(Map<?, ?> body) {
        if (body == null) {
            return null;
        }
        Object settings = body.get("settings");
        if (!(settings instanceof Map)) {
            return null;
        }
        Object value = ((Map<?, ?>) settings).get("listen_mode");
        return value instanceof String ? fromCache((String) value) : null;
    }

    /** Valeur exacte (sans espace ni casse tolérés) d'un mode connu, sinon null. */
    static MicMode fromCache(String value) {
        if (value == null) {
            return null;
        }
        for (MicMode mode : values()) {
            if (mode.key.equals(value)) {
                return mode;
            }
        }
        return null;
    }

    /** Mode au démarrage : le cache s'il est valide, sinon {@link #CONTINUOUS} (comme la 1.41). */
    static MicMode atStart(String cached) {
        MicMode mode = fromCache(cached);
        return mode == null ? CONTINUOUS : mode;
    }

    /** Une origine hors des trois connues devient « inconnue » : le journal n'écrit que des classes fixes. */
    static String originClass(String origin) {
        if (ORIGIN_PAGE.equals(origin) || ORIGIN_POLL.equals(origin) || ORIGIN_CACHE.equals(origin)) {
            return origin;
        }
        return ORIGIN_UNKNOWN;
    }

    /** « micro : mode a → b (origine x) » ; null devant un mode inconnu compte comme continuous. */
    static String changeLine(MicMode from, MicMode to, String origin) {
        return "micro : mode " + orDefault(from).key + " → " + orDefault(to).key + " (origine " + originClass(origin) + ")";
    }

    /** Ligne de démarrage : seulement hors continuous (en continuous, aucune ligne : comme la 1.41). */
    static String startLine(MicMode mode, String origin) {
        if (mode == null || mode == CONTINUOUS) {
            return null;
        }
        return "micro : mode " + mode.key + " (origine " + originClass(origin) + ")";
    }

    /** Retour silencieux du serveur à continuous, vu par le sondage : à journaliser ET à notifier. */
    static boolean silentReturnToContinuous(MicMode from, MicMode to, String origin) {
        return to == CONTINUOUS && from != null && from != CONTINUOUS && ORIGIN_POLL.equals(origin);
    }

    static final String LINE_UNKNOWN_VALUE = "micro : valeur inconnue";
    static final String RETURN_NOTICE = UiText.t("mic_return_notice", "Le micro de veille est de nouveau ouvert");

    private static MicMode orDefault(MicMode mode) {
        return mode == null ? CONTINUOUS : mode;
    }
}
