package app.jarvis.pocket;

import java.util.Locale;

/**
 * 1.43 : fenêtre de diagnostic de l'étage 1, sortie de {@code WakeService.trackWindow} (même calcul, même ligne de
 * journal au caractère près). Un bloc à la fois ; tous les {@code chunks} blocs, rend le résultat de la fenêtre.
 * Aucun contenu : un meilleur score et un pic de niveau. Java pur.
 */
final class WakeWindow {
    /** Résultat d'une fenêtre terminée. */
    static final class Result {
        final float score;
        final int level;
        final String line;

        Result(float score, int level, String line) {
            this.score = score;
            this.level = level;
            this.line = line;
        }
    }

    private final int chunks;
    private float score;
    private int level;
    private int seen;

    WakeWindow(int chunks) {
        this.chunks = chunks;
    }

    /**
     * Ajoute un bloc. Rend null tant que la fenêtre n'est pas pleine ; sinon le résultat, avec la ligne
     * « fenêtre (étiquette) : score max S (seuil T), niveau max N », puis repart de zéro.
     */
    Result onBlock(float blockScore, int blockLevel, String label, float threshold) {
        score = Math.max(score, blockScore);
        level = Math.max(level, blockLevel);
        if (++seen < chunks) {
            return null;
        }
        Result result = new Result(score, level, String.format(Locale.ROOT,
                "fenêtre (%s) : score max %.3f (seuil %.3f), niveau max %d", label, score, threshold, level));
        score = 0f;
        level = 0;
        seen = 0;
        return result;
    }
}
