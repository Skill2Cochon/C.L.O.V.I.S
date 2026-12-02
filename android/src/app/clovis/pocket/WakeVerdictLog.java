package app.clovis.pocket;

import java.util.Locale;

/**
 * 1.43 : lignes de journal de {@code WakeService.verifyWake}, sorties de la méthode (même texte, au caractère près,
 * que la 1.42). Classes et nombres seulement : jamais un mot entendu. Java pur ; l'appelant écrit dans logcat.
 */
final class WakeVerdictLog {
    private WakeVerdictLog() {
    }

    /** « mot d'éveil confirmé|rejeté (étage 2 M, confiance C, N ms[, autre]) ». */
    static String verdict(boolean accepted, String modeSetting, double confidence, long elapsedMs, boolean heyMode,
                          String other) {
        return String.format(Locale.ROOT, "mot d'éveil %s (étage 2 %s, confiance %.3f, %d ms%s)",
                accepted ? "confirmé" : "rejeté", modeSetting, confidence, elapsedMs,
                accepted && !heyMode ? "" : ", " + other);
    }

    /** Une ligne diag2 par passage à l'étage 2 ; forme et séparation vides s'écrivent « - ». */
    static String diag2(float stage1Score, float threshold, String form, int span, String separation, String diag,
                        boolean accepted) {
        return String.format(Locale.ROOT, "diag2 s1=%.3f/%.3f forme=%s span=%d sép=%s %s → %s",
                stage1Score, threshold, form.isEmpty() ? "-" : form, span,
                separation.isEmpty() ? "-" : separation, diag, accepted ? "accepté" : "refus");
    }

    /**
     * Les lignes d'un passage à l'étage 2, dans l'ordre de la 1.42 : verdict, diag2, puis (si accepté) l'acceptation.
     * {@code sink} écrit dans logcat (WakeService) ; ce qui sort est exactement {@link #verdict}, {@link #diag2} et
     * {@link #accepted}.
     */
    static void emit(java.util.function.Consumer<String> sink, boolean accepted, String modeSetting, double confidence,
                     long elapsedMs, boolean heyMode, String other, float stage1Score, float threshold, String form,
                     int span, String separation, String diag, String rule) {
        sink.accept(verdict(accepted, modeSetting, confidence, elapsedMs, heyMode, other));
        sink.accept(diag2(stage1Score, threshold, form, span, separation, diag, accepted));
        if (accepted) {
            sink.accept(accepted(rule, stage1Score, confidence));
        }
    }

    /** Ligne d'une acceptation. */
    static String accepted(String rule, float stage1Score, double confidence) {
        return String.format(Locale.ROOT, "mot d'éveil accepté (règle %s, score %.3f, confiance %.3f)", rule,
                stage1Score, confidence);
    }
}
