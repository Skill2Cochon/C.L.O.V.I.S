package app.clovis.pocket;

/**
 * 2.0 : outils audio purs pour la séance vocale unifiée (zéro dépendance Android, testé par AmbientNoiseCheckCheck) :
 * <ul>
 *   <li>Mesure du bruit ambiant avant entraînement (détecte un ventilateur PC, une clim ou une télé).</li>
 *   <li>Filtre passe-haut doux (~100 Hz à 16 kHz) pour atténuer les bourdonnements graves de ventilateurs sans toucher
 *       les formants de la voix.</li>
 *   <li>Arrêt anticipé par détection d'activité vocale ({@link WordVad}) : un mot court comme « parle » se clôt en ~1 s
 *       au lieu d'attendre 2,5 à 5 s de vide.</li>
 * </ul>
 */
final class AmbientNoiseCheck {
    static final float CALM_MAX_RMS = 180f;
    static final float NOISY_MAX_RMS = 480f;
    /** Coefficient d'un filtre passe-haut 1er ordre à ~100 Hz pour 16 kHz : alpha = 1 / (1 + 2*pi*100/16000) ≈ 0.9622. */
    private static final float HP_ALPHA = 0.9622f;

    enum State {
        CALM("calm"),
        NOISY("noisy"),
        LOUD("loud");

        final String code;

        State(String code) {
            this.code = code;
        }
    }

    static final class Verdict {
        final State state;
        final int db;
        final int rms;

        Verdict(State state, int db, int rms) {
            this.state = state;
            this.db = db;
            this.rms = rms;
        }

        boolean isCalm() {
            return state == State.CALM;
        }
    }

    private AmbientNoiseCheck() {
    }

    static float rmsOf(short[] pcm, int offset, int length) {
        if (pcm == null || length <= 0 || offset < 0 || offset + length > pcm.length) {
            return 0f;
        }
        double sum = 0.0;
        for (int i = offset; i < offset + length; i++) {
            double v = pcm[i];
            sum += v * v;
        }
        return (float) Math.sqrt(sum / length);
    }

    /** Convertit une RMS 16 bits en dB SPL approximatif (plage lisible 20..90 dB). */
    static int approxDb(float rms) {
        if (rms <= 1f) {
            return 20;
        }
        // Échelle indicative : RMS 40 ≈ 26 dB, RMS 180 ≈ 39 dB, RMS 480 ≈ 48 dB, RMS 3000 ≈ 64 dB.
        double dbfs = 20.0 * Math.log10(rms / 32768.0);
        int spl = (int) Math.round(dbfs + 86.0);
        return Math.max(20, Math.min(90, spl));
    }

    /** Évalue le niveau ambiant sur un extrait PCM (en ignorant les 160 premières ms d'ouverture du micro). */
    static Verdict judge(short[] pcm, int chunkSize) {
        if (pcm == null || pcm.length < chunkSize || chunkSize <= 0) {
            return new Verdict(State.CALM, 20, 0);
        }
        int start = pcm.length >= chunkSize * 4 ? chunkSize * 2 : 0;
        float rms = rmsOf(pcm, start, pcm.length - start);
        State st = rms < CALM_MAX_RMS ? State.CALM : (rms < NOISY_MAX_RMS ? State.NOISY : State.LOUD);
        return new Verdict(st, approxDb(rms), Math.round(rms));
    }

    /** Filtre passe-haut 1er ordre ~100 Hz sur place : atténue les souffles/ronflements graves (ventilateur PC). */
    static void highPass100Hz(short[] pcm, int length) {
        if (pcm == null || length <= 1) {
            return;
        }
        int n = Math.min(length, pcm.length);
        float prevX = pcm[0];
        float prevY = 0f;
        for (int i = 0; i < n; i++) {
            float x = pcm[i];
            float y = HP_ALPHA * (prevY + x - prevX);
            prevX = x;
            prevY = y;
            int clamped = Math.round(y);
            if (clamped > Short.MAX_VALUE) {
                clamped = Short.MAX_VALUE;
            } else if (clamped < Short.MIN_VALUE) {
                clamped = Short.MIN_VALUE;
            }
            pcm[i] = (short) clamped;
        }
    }

    /**
     * Arrêt anticipé (VAD) sur un mot ou une courte formule (blocs de 80 ms) : attend le début de la voix, au moins
     * {@code minSpeechChunks} blocs parlés, puis {@code tailSilenceChunks} blocs calmes consécutifs pour arrêter net.
     */
    static final class WordVad {
        private final int minSpeechChunks;
        private final int tailSilenceChunks;
        private final int minTotalChunks;
        private int totalChunks;
        private int speechChunks;
        private int quietAfterSpeech;
        private float floorSum;
        private int floorCount;
        private float peakRms;
        private boolean started;

        WordVad(boolean phrase) {
            this.minSpeechChunks = phrase ? 4 : 2;
            this.tailSilenceChunks = 4;      // 320 ms de silence net après le mot -> WordShare ne coupe jamais la fin
            this.minTotalChunks = phrase ? 14 : 10;   // au moins 0,8 s (mot) ou 1,12 s (formule)
        }

        /** Ajoute la RMS du bloc courant ; renvoie vrai dès que la prise peut s'arrêter proprement. */
        boolean feed(float rms) {
            totalChunks++;
            if (totalChunks <= 2) {
                floorSum += rms;
                floorCount++;
            }
            float floor = floorCount > 0 ? floorSum / floorCount : 0f;
            float startGate = Math.max(240f, floor * 2.4f);
            float holdGate = Math.max(180f, Math.max(floor * 1.6f, peakRms * 0.22f));
            if (!started) {
                if (rms >= startGate) {
                    started = true;
                    speechChunks = 1;
                    peakRms = rms;
                    quietAfterSpeech = 0;
                }
                return false;
            }
            if (rms > peakRms) {
                peakRms = rms;
            }
            if (rms >= holdGate) {
                speechChunks++;
                quietAfterSpeech = 0;
            } else {
                quietAfterSpeech++;
            }
            return totalChunks >= minTotalChunks
                    && speechChunks >= minSpeechChunks
                    && quietAfterSpeech >= tailSilenceChunks;
        }

        boolean speechSeen() {
            return started;
        }
    }
}
