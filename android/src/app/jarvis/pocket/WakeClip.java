package app.jarvis.pocket;

/**
 * 1.48 / lot C : audio du mot d'éveil gardé pour le contrôle du locuteur d'une commande COURTE (mot d'éveil + commande
 * réunis, cahier L8). Pur Java. L'audio de la commande (gateAudio) contient déjà les blocs lus APRES le déclenchement
 * (préambule de 320 ms) : le clip du mot d'éveil s'arrête donc juste avant eux, sinon ils compteraient deux fois.
 * Le clip est lié à l'identifiant de la tentative : une commande qui n'est pas née d'un mot d'éveil (bouton micro, écoute
 * de suite, réponse à une carte) ne le reçoit jamais. Jamais écrit ni journalisé.
 */
final class WakeClip {
    /** Durée de mot d'éveil gardée au plus (un « Hey Jarvis » tient en moins de 1,5 s). */
    static final int MAX_MS = 1500;
    static final int MAX_SAMPLES = MAX_MS * 16;

    private String id = "";
    private short[] pcm;

    /**
     * Le mot d'éveil dans le tampon : {@code ringTail} (ancien vers récent) privé de ses {@code postSamples} derniers
     * échantillons (le préambule de la commande), limité aux {@code maxSamples} derniers restants. Null si rien ne reste.
     */
    static short[] extract(short[] ringTail, int postSamples, int maxSamples) {
        if (ringTail == null || postSamples < 0 || maxSamples <= 0) {
            return null;
        }
        int end = ringTail.length - postSamples;
        if (end <= 0) {
            return null;
        }
        int start = Math.max(0, end - maxSamples);
        short[] out = new short[end - start];
        System.arraycopy(ringTail, start, out, 0, out.length);
        return out;
    }

    /**
     * Calcul de {@code WakeService.keepWakeClip} : {@code ringTail} est le tampon (qui se termine par les blocs de
     * {@code tail}, poussés dans le tampon JUSTE avant d'être ajoutés à {@code tail}) ; le clip est le mot d'éveil sans ces
     * blocs, au plus {@link #MAX_SAMPLES}. Si un bloc de plus entrait dans le tampon sans entrer dans {@code tail}, il
     * se retrouverait dans le clip : le banc le montre.
     */
    static short[] fromRing(short[] ringTail, java.util.List<short[]> tail) {
        int post = 0;
        if (tail != null) {
            for (short[] block : tail) {
                post += block.length;
            }
        }
        return extract(ringTail, post, MAX_SAMPLES);
    }

    /** Retient le clip de la tentative {@code attemptId} (remplace le précédent). Identifiant vide ou clip nul : rien retenu. */
    synchronized void put(String attemptId, short[] clip) {
        if (attemptId == null || attemptId.isEmpty() || clip == null || clip.length == 0) {
            id = "";
            pcm = null;
            return;
        }
        id = attemptId;
        pcm = clip;
    }

    /** Rend le clip de cette tentative, une seule fois ; null pour tout autre identifiant (le clip retenu reste alors). */
    synchronized short[] take(String attemptId) {
        if (attemptId == null || attemptId.isEmpty() || pcm == null || !id.equals(attemptId)) {
            return null;
        }
        short[] out = pcm;
        id = "";
        pcm = null;
        return out;
    }

    synchronized void clear() {
        id = "";
        pcm = null;
    }
}
