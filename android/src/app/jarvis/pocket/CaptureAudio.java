package app.jarvis.pocket;

/**
 * 1.33 : audio d'une capture de commande (préambule compris), gardé seulement si la capture tient dans {@code maxSamples}.
 * Sert à la vérification de « parle » par la grammaire fermée ; jamais écrit ni journalisé. Pur Java, un seul fil (le fil
 * audio de la veille). Une capture = {@link #begin()}, puis {@link #push(short[])} pour chaque bloc, puis {@link #audio()}.
 */
final class CaptureAudio {
    private final AudioRing ring;
    private final int maxSamples;
    private long fedSamples;

    CaptureAudio(int maxSamples) {
        this.ring = new AudioRing(maxSamples);
        this.maxSamples = maxSamples;
    }

    /** Début d'une capture : oublie l'audio et le total de la capture d'avant. */
    void begin() {
        ring.clear();
        fedSamples = 0;
    }

    void push(short[] block) {
        ring.push(block);
        fedSamples += block.length;
    }

    /** Total d'échantillons poussés depuis {@link #begin()}. */
    long fedSamples() {
        return fedSamples;
    }

    /** Tout l'audio de la capture dans l'ordre, ou null si elle a dépassé {@code maxSamples}. Jamais null sinon. */
    short[] audio() {
        return fedSamples > maxSamples ? null : ring.tail((int) fedSamples);
    }

    /** 1.48 : tout l'audio si la capture tient dans {@code maxSamples}, sinon les {@code maxSamples} derniers ; vide si rien. */
    short[] gateAudio() {
        return ring.tail((int) Math.min(fedSamples, maxSamples));
    }
}
