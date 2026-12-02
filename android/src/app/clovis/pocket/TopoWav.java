package app.clovis.pocket;

/**
 * Version 0 du topo autonome : relève le format d'un fichier écrit par {@code synthesizeToFile} (en-tête WAV lu, jamais
 * supposé ; cahier § 8.1 et § 14). Logique pure : on lui donne les premiers octets du fichier et sa taille.
 */
final class TopoWav {
    final boolean wav;
    final int channels;
    final int sampleRate;
    final int bitsPerSample;
    /** Durée du son en millisecondes, -1 si le format n'est pas un WAV lisible. */
    final long durationMs;

    private TopoWav(boolean wav, int channels, int sampleRate, int bitsPerSample, long durationMs) {
        this.wav = wav;
        this.channels = channels;
        this.sampleRate = sampleRate;
        this.bitsPerSample = bitsPerSample;
        this.durationMs = durationMs;
    }

    static TopoWav unknown() {
        return new TopoWav(false, 0, 0, 0, -1);
    }

    /** @param head premiers octets (quelques centaines suffisent) ; @param fileSize taille totale du fichier */
    static TopoWav parse(byte[] head, long fileSize) {
        if (head == null || head.length < 12 || !tag(head, 0, "RIFF") || !tag(head, 8, "WAVE")) {
            return unknown();
        }
        int channels = 0;
        int rate = 0;
        int bits = 0;
        int pos = 12;
        while (pos + 8 <= head.length) {
            long size = le32(head, pos + 4);
            if (tag(head, pos, "fmt ") && pos + 8 + 16 <= head.length) {
                channels = le16(head, pos + 10);
                rate = (int) le32(head, pos + 12);
                bits = le16(head, pos + 22);
            } else if (tag(head, pos, "data")) {
                // Un moteur qui écrit en flux laisse parfois une taille nulle ou maximale : on prend alors le reste du fichier.
                long available = Math.max(0, fileSize - (pos + 8));
                long data = size <= 0 || size > available ? available : size;
                if (channels <= 0 || rate <= 0 || bits <= 0) {
                    return unknown();
                }
                long bytesPerSecond = (long) rate * channels * (bits / 8);
                return new TopoWav(true, channels, rate, bits, bytesPerSecond <= 0 ? -1 : data * 1000L / bytesPerSecond);
            }
            long next = pos + 8L + size + (size & 1);
            if (next > Integer.MAX_VALUE || next <= pos) {
                break;
            }
            pos = (int) next;
        }
        return unknown();
    }

    private static boolean tag(byte[] b, int at, String name) {
        if (at + 4 > b.length) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            if (b[at + i] != (byte) name.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static int le16(byte[] b, int at) {
        return (b[at] & 0xFF) | ((b[at + 1] & 0xFF) << 8);
    }

    private static long le32(byte[] b, int at) {
        return (b[at] & 0xFFL) | ((b[at + 1] & 0xFFL) << 8) | ((b[at + 2] & 0xFFL) << 16) | ((b[at + 3] & 0xFFL) << 24);
    }
}
