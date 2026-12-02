package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Queue du mot d'éveil rejouée en tête de la dictée (1.81, défaut A), java pur, banc WakeTailCheck. Après le déclenchement
 * de l'étage 1, 4 blocs de 80 ms sont lus ; l'étage 2 voit une fenêtre qui FINIT par eux, et ces mêmes blocs ouvrent la
 * dictée. Le nom finit souvent DANS ces blocs : le moteur de dictée recevait « …vis » et rendait un texte faux. On rend
 * une COPIE où tout ce qui précède la fin du nom (plus une marge) est mis à zéro ; la parole collée au nom reste. Fin du
 * nom inconnue (modes nom et hey sans formule : écart de fin -1) : rien n'est coupé, la copie est identique.
 * Aucun contenu n'est gardé ni journalisé : des échantillons en entrée, des échantillons en sortie.
 */
final class WakeTail {
    /** 16 kHz, la fréquence du micro de veille (valeur locale : cette classe reste sans dépendance). */
    private static final int RATE = 16000;
    /** Marge après la fin du nom mesurée : l'horodatage de Vosk est approximatif et la fin d'un mot traîne (60 ms). */
    static final int MARGIN_SAMPLES = 60 * RATE / 1000;
    /** Fondu d'entrée de la parole gardée (10 ms) : pas de claquement au passage du zéro au signal. */
    static final int FADE_SAMPLES = 10 * RATE / 1000;

    private WakeTail() {
    }

    /**
     * @param tail     blocs lus après le déclenchement (non modifiés)
     * @param endGapCs centièmes de seconde entre la fin du nom et la fin de la queue ; négatif = inconnu : rien n'est coupé
     *                 (comportement d'avant la 1.81 : sans fin mesurée, on ne devine pas où le nom s'arrête)
     * @return copie non modifiable, mêmes nombre et tailles de blocs
     */
    static List<short[]> clean(List<short[]> tail, int endGapCs) {
        if (tail == null) {
            return Collections.emptyList();
        }
        long total = 0;
        for (short[] block : tail) {
            total += block == null ? 0 : block.length;
        }
        boolean known = endGapCs >= 0;
        long cut = known ? total - (long) endGapCs * RATE / 100 + MARGIN_SAMPLES : 0;
        List<short[]> out = new ArrayList<>(tail.size());
        long at = 0;
        for (short[] block : tail) {
            short[] copy = block == null ? new short[0] : block.clone();
            for (int i = 0; i < copy.length; i++) {
                long pos = at + i;
                if (cut > 0 && pos < cut) {
                    copy[i] = 0;
                } else if (cut > 0 && known && pos - cut < FADE_SAMPLES) {
                    copy[i] = (short) (copy[i] * (pos - cut) / FADE_SAMPLES);
                }
            }
            at += copy.length;
            out.add(copy);
        }
        return Collections.unmodifiableList(out);
    }
}
