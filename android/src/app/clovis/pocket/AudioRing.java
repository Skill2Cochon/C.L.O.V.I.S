package app.clovis.pocket;

/**
 * Tampon circulaire des derniers échantillons audio (16 kHz mono). Pur Java, non thread-safe : utilisé par le seul fil
 * de veille. Sert à repasser au vérificateur le mot qui vient d'être dit, après le déclenchement de l'étage 1.
 */
final class AudioRing {
    private final short[] data;
    private int write;
    private int filled;

    AudioRing(int capacity) {
        this.data = new short[capacity];
    }

    /** Ajoute un bloc ; les plus anciens échantillons sont écrasés quand le tampon est plein. */
    void push(short[] chunk) {
        for (short sample : chunk) {
            data[write] = sample;
            write = (write + 1) % data.length;
        }
        filled = Math.min(data.length, filled + chunk.length);
    }

    /** Les {@code count} derniers échantillons dans l'ordre chronologique (moins si le tampon n'en contient pas autant). */
    short[] tail(int count) {
        int n = Math.min(count, filled);
        short[] out = new short[n];
        int start = (write - n + data.length) % data.length;
        for (int i = 0; i < n; i++) {
            out[i] = data[(start + i) % data.length];
        }
        return out;
    }

    /** Oublie tout l'audio mémorisé. */
    void clear() {
        write = 0;
        filled = 0;
    }
}
