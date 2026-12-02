package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Réglages de l'écoute muette lus au serveur (1.36, lot 3b) : immuables, Java pur. Éteint par défaut : tant que le
 * serveur n'a pas dit « on », rien ne s'ouvre. Deux lectures : {@link #enabledIn} sur {@code GET /api/settings}
 * (aucune route d'écoute appelée tant que c'est éteint) puis {@link #fromState} sur {@code GET /api/listen/state}.
 */
final class ListenSettings {
    static final String START_BUTTON_VOICE = "bouton_voix";
    static final String START_BUTTON = "bouton";
    static final int DEFAULT_MAX_MIN = 90;
    static final int DEFAULT_SILENCE_MIN = 5;

    final boolean enabled;
    final List<String> apps;
    final String start;
    final boolean beep;
    final int maxMin;
    final int silenceMin;
    /** « Activer par défaut » (serveur : mute_listen_auto). Sans effet si l'écoute est éteinte : voir {@link #autoCall()}. */
    final boolean auto;

    private ListenSettings(boolean enabled, List<String> apps, String start, boolean beep, int maxMin, int silenceMin,
            boolean auto) {
        this.enabled = enabled;
        this.apps = Collections.unmodifiableList(apps);
        this.start = start;
        this.beep = beep;
        this.maxMin = maxMin;
        this.silenceMin = silenceMin;
        this.auto = auto;
    }

    static ListenSettings off() {
        return new ListenSettings(false, new ArrayList<String>(), START_BUTTON_VOICE, true, DEFAULT_MAX_MIN,
                DEFAULT_SILENCE_MIN, false);
    }

    /** Réponse de {@code GET /api/settings} : seulement {@code settings.mute_listen == "on"}. Tout le reste = faux. */
    static boolean enabledIn(Map<String, Object> body) {
        if (body == null || !(body.get("settings") instanceof Map)) {
            return false;
        }
        return "on".equals(((Map<?, ?>) body.get("settings")).get("mute_listen"));
    }

    /** Réponse de {@code GET /api/listen/state}. Champ absent ou de mauvais type : valeur éteinte ou par défaut. */
    static ListenSettings fromState(Map<String, Object> body) {
        if (body == null || !Boolean.TRUE.equals(body.get("enabled"))) {
            return off();
        }
        List<String> apps = new ArrayList<>();
        if (body.get("apps") instanceof List) {
            for (Object a : (List<?>) body.get("apps")) {
                if (a instanceof String && !((String) a).trim().isEmpty()) {
                    apps.add(((String) a).trim());
                }
            }
        }
        String start = START_BUTTON.equals(body.get("start")) ? START_BUTTON : START_BUTTON_VOICE;
        return new ListenSettings(true, apps, start, !Boolean.FALSE.equals(body.get("beep")),
                bounded(body.get("max_min"), 15, 180, DEFAULT_MAX_MIN),
                bounded(body.get("silence_min"), 2, 15, DEFAULT_SILENCE_MIN), Boolean.TRUE.equals(body.get("auto")));
    }

    private static int bounded(Object v, int low, int high, int fallback) {
        if (!(v instanceof Number)) {
            return fallback;
        }
        int n = ((Number) v).intValue();
        return n < low || n > high ? fallback : n;
    }

    /** Effet réel de la case : écoute allumée ET « Activer par défaut » cochée. Un serveur ancien (champ absent) = faux. */
    boolean autoCall() {
        return enabled && auto;
    }

    /** La phrase « écoute la conversation » compte (réglage allumé ET « bouton ou voix »). */
    boolean voiceStartAllowed() {
        return enabled && START_BUTTON_VOICE.equals(start);
    }
}
