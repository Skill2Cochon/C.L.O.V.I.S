package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Auto-test d'un nom libre après l'apprentissage (lot 4, §1 écran 5), partie pure (aucune dépendance Android ni Vosk) :
 * au moins 7 répétitions sur 8 reconnues par Vosk avec une confiance d'au moins 0,70, et aucun réveil pendant les 20 s
 * de lecture. Le JSON rendu à la page ({@code enrollResult()}) ne contient que des nombres et des classes, jamais
 * d'audio ni de texte entendu.
 */
final class EnrollSelfTest {
    static final int CLIPS_REQUIRED = 8;
    static final int RECOGNIZED_NUMERATOR = 7;
    static final int RECOGNIZED_DENOMINATOR = 8;
    static final double MIN_CONFIDENCE = WakeDecision.MIN_WAKE_CONFIDENCE;
    /** Pas entre deux fenêtres vérifiées dans la lecture : 3 blocs de 80 ms. */
    static final int READING_STEP_SAMPLES = 3 * 1280;

    static final String STATE_NONE = "none";
    static final String STATE_RUNNING = "running";
    static final String STATE_DONE = "done";

    private EnrollSelfTest() {
    }

    /** Résultat immuable de la mesure. */
    static final class Result {
        final String state;
        final String name;
        final boolean tested;
        final boolean passed;
        final List<Double> confidences;
        final int recognized;
        final int readingWindows;
        final int readingWakes;
        final List<String> modes;
        final boolean clipsErased;
        final String reason;

        Result(String state, String name, boolean tested, boolean passed, List<Double> confidences, int recognized,
               int readingWindows, int readingWakes, List<String> modes, boolean clipsErased, String reason) {
            this.state = state;
            this.name = name == null ? "" : name;
            this.tested = tested;
            this.passed = passed;
            this.confidences = Collections.unmodifiableList(new ArrayList<>(confidences));
            this.recognized = recognized;
            this.readingWindows = readingWindows;
            this.readingWakes = readingWakes;
            this.modes = Collections.unmodifiableList(new ArrayList<>(modes));
            this.clipsErased = clipsErased;
            this.reason = reason == null ? "" : reason;
        }

        /** Copie marquée « clips effacés » (l'audio de la séance a été mis à zéro et lâché après la mesure). */
        Result erased() {
            return new Result(state, name, tested, passed, confidences, recognized, readingWindows, readingWakes, modes,
                    true, reason);
        }

        /** JSON de {@code enrollResult()} ; le nom ne contient que des lettres, espaces et traits d'union. */
        String toJson() {
            StringBuilder confs = new StringBuilder("[");
            for (int i = 0; i < confidences.size(); i++) {
                confs.append(i == 0 ? "" : ",").append(String.format(Locale.ROOT, "%.3f", confidences.get(i)));
            }
            StringBuilder modeList = new StringBuilder("[");
            for (int i = 0; i < modes.size(); i++) {
                modeList.append(i == 0 ? "" : ",").append('"').append(modes.get(i)).append('"');
            }
            return String.format(Locale.ROOT, "{\"state\":\"%s\",\"name\":\"%s\",\"tested\":%b,\"passed\":%b,"
                            + "\"clips\":%d,\"recognized\":%d,\"required\":%d,\"min_confidence\":%.2f,"
                            + "\"confidences\":%s],\"reading_windows\":%d,\"reading_wakes\":%d,\"modes\":%s],"
                            + "\"clips_erased\":%b,\"reason\":\"%s\"}",
                    state, name, tested, passed, confidences.size(), recognized, required(confidences.size()),
                    MIN_CONFIDENCE, confs, readingWindows, readingWakes, modeList, clipsErased, escape(reason));
        }
    }

    /** Aucun auto-test fait (ou séance « Jarvis » : jamais exigé, comportement de la 1.24). */
    static Result none(String name, String reason) {
        return new Result(STATE_NONE, name, false, false, Collections.<Double>emptyList(), 0, 0, 0,
                Collections.<String>emptyList(), true, reason);
    }

    static Result running(String name) {
        return new Result(STATE_RUNNING, name, false, false, Collections.<Double>emptyList(), 0, 0, 0,
                Collections.<String>emptyList(), false, "");
    }

    /** Répétitions reconnues exigées pour {@code clips} répétitions : 7 sur 8 (arrondi vers le haut). */
    static int required(int clips) {
        int scaled = clips * RECOGNIZED_NUMERATOR;
        return scaled / RECOGNIZED_DENOMINATOR + (scaled % RECOGNIZED_DENOMINATOR == 0 ? 0 : 1);
    }

    /** Vrai si cette confiance compte comme « reconnue » (NaN refuse). */
    static boolean recognized(double confidence) {
        return confidence >= MIN_CONFIDENCE;
    }

    /**
     * Décision : au moins {@link #CLIPS_REQUIRED} répétitions, au moins 7 sur 8 reconnues, aucune fenêtre de lecture
     * acceptée, au moins une fenêtre vérifiée. {@code clipsErased} : l'audio a bien été effacé après la mesure.
     */
    static Result judge(String name, List<Double> confidences, int readingWindows, int readingWakes, List<String> modes,
                        boolean clipsErased) {
        int ok = 0;
        for (Double c : confidences) {
            ok += c != null && recognized(c) ? 1 : 0;
        }
        String reason;
        if (confidences.size() < CLIPS_REQUIRED) {
            reason = UiText.t("enroll_clips_required", "Il faut %1$d répétitions du nom.", CLIPS_REQUIRED);
        } else if (ok < required(confidences.size())) {
            reason = UiText.t("enroll_not_recognized", "Nom reconnu %1$d fois sur %2$d : essayez un découpage en mots connus, ou un nom de la liste.", ok, confidences.size());
        } else if (readingWindows <= 0) {
            reason = UiText.t("enroll_read_unverified", "La lecture n'a pas pu être vérifiée.");
        } else if (readingWakes > 0) {
            reason = UiText.t("enroll_name_wakes", "Le nom réveillerait pendant une conversation : choisissez un nom de la liste.");
        } else {
            reason = "";
        }
        return new Result(STATE_DONE, name, true, reason.isEmpty(), confidences, ok, readingWindows, readingWakes,
                modes, clipsErased, reason);
    }

    /** Échec avant la mesure (modèle Vosk introuvable, erreur) : jamais un nom libre non testé. */
    static Result failed(String name, String reason, boolean clipsErased) {
        return new Result(STATE_DONE, name, true, false, Collections.<Double>emptyList(), 0, 0, 0,
                Collections.<String>emptyList(), clipsErased, reason);
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
