package app.jarvis.pocket;

/**
 * Niveau sonore pour la Couronne de la page : conversions vers une échelle perceptive 0..1, plancher de bruit, lissage
 * (montée rapide, descente lente), cadence limitée et zéro final. Java pur, sans Android : testé par LevelMeterCheck.
 * Ne garde aucun son : seulement le dernier nombre calculé. Une instance par source, utilisée depuis un seul fil.
 */
final class LevelMeter {
    /** 15 appels par seconde au plus (contrat app → page). */
    static final long MIN_INTERVAL_MS = 67;
    /** En dessous : silence (souffle du micro, bruit de fond très faible). */
    static final double NOISE_FLOOR = 0.04;
    /** Écart minimal pour renvoyer une valeur quasi identique à la précédente. */
    static final double MIN_DELTA = 0.01;
    static final double ATTACK_MS = 25;
    static final double RELEASE_MS = 220;
    /**
     * Une fois un son transmis, une valeur (même inchangée, même 0) part au moins toutes les 200 ms : la page ne retombe
     * pas dans l'animation simulée (400 ms sans rien) pendant une pause de la voix ou du micro.
     */
    static final long KEEPALIVE_MS = 200;

    /** Pic 16 bits : -50 dBFS (pic ~100, pièce calme ; mesuré ~70 sur le téléphone d'essai) → 0, -6 dBFS (voix proche et forte) → 1. */
    static final double PEAK_FLOOR_DB = -50;
    static final double PEAK_CEIL_DB = -6;
    /** onRmsChanged du SpeechRecognizer : environ -2 dB (silence) à 10 dB (parole forte). */
    static final double RMS_FLOOR_DB = -2;
    static final double RMS_CEIL_DB = 10;
    /** Visualizer (millibels, plancher -9600) : -60 dB → 0, -10 dB → 1. */
    static final double MB_FLOOR_DB = -60;
    static final double MB_CEIL_DB = -10;
    /** Visualizer « au plancher » : le moteur de voix ignore la session audio (aucune mesure réelle). */
    static final int MB_DEAD = -9000;
    /** Durée de parole sans aucune mesure au-dessus du plancher avant de conclure que la mesure ne marche pas. */
    static final long DEAD_AFTER_MS = 1500;

    /** Enveloppe d'un mot (mode « mots ») : sommet puis décroissance. */
    static final double WORD_PEAK = 0.75;
    static final double WORD_REST = 0.18;
    static final double WORD_DECAY_MS = 180;

    /** Après un repli (mots ou rien), la mesure du Visualizer retente sa chance toutes les N phrases. */
    static final int MEASURE_RETRY_PHRASES = 3;
    /**
     * Pendant la parole, le micro se tait vers la page tant que la voix a envoyé quelque chose depuis moins que ce délai :
     * la page reçoit au plus 15 appels par seconde en tout. Au-delà (sonde figée), le micro reprend.
     */
    static final long VOICE_HOLD_MS = 400;

    private final long minIntervalMs;
    private double value;
    private long lastUpdateMs = -1;
    private long lastEmitMs = Long.MIN_VALUE / 2;
    private double lastEmitted;
    /** Un niveau non nul a été transmis depuis le dernier {@link #finish()}. */
    private boolean started;

    LevelMeter() {
        this(MIN_INTERVAL_MS);
    }

    LevelMeter(long minIntervalMs) {
        this.minIntervalMs = Math.max(1, minIntervalMs);
    }

    // ---- conversions (sans état)

    /** dB → 0..1 entre deux bornes (le dB est déjà une échelle perceptive), plancher de bruit appliqué. */
    static double fromDb(double db, double floorDb, double ceilDb) {
        if (Double.isNaN(db) || ceilDb <= floorDb) {
            return 0;
        }
        double x = (db - floorDb) / (ceilDb - floorDb);
        return gate(clamp(x));
    }

    /** Pic absolu d'un bloc PCM 16 bits (0..32768). */
    static double fromPeak16(int peak) {
        if (peak <= 0) {
            return 0;
        }
        double db = 20 * Math.log10(Math.min(32768, peak) / 32768.0);
        return fromDb(db, PEAK_FLOOR_DB, PEAK_CEIL_DB);
    }

    /** Valeur rmsdB de RecognitionListener.onRmsChanged. */
    static double fromRmsDb(float rmsDb) {
        return fromDb(rmsDb, RMS_FLOOR_DB, RMS_CEIL_DB);
    }

    /** Mesure du Visualizer en millibels (-9600 = rien). */
    static double fromMillibels(int mb) {
        if (mb <= MB_DEAD) {
            return 0;
        }
        return fromDb(mb / 100.0, MB_FLOOR_DB, MB_CEIL_DB);
    }

    /** Pic absolu d'un bloc PCM 16 bits (Short.MIN_VALUE compté 32768). */
    static int peakOf(short[] chunk, int length) {
        int max = 0;
        int n = Math.min(length, chunk.length);
        for (int i = 0; i < n; i++) {
            int v = Math.abs((int) chunk[i]);
            if (v > max) {
                max = v;
            }
        }
        return max;
    }

    /**
     * Vrai si le Visualizer n'a rien mesuré au-dessus du plancher pendant {@link #DEAD_AFTER_MS} de parole : le moteur
     * ignore la session audio, il faut passer aux frontières de mots.
     */
    static boolean measurementLooksDead(int maxMbSeen, long speakingMs) {
        return speakingMs >= DEAD_AFTER_MS && maxMbSeen <= MB_DEAD;
    }

    /** Niveau cible en mode « mots » : sommet au début d'un mot, décroissance vers un fond léger tant que la voix parle. */
    static double wordEnvelope(long sinceWordMs) {
        if (sinceWordMs < 0) {
            return WORD_REST;
        }
        double decayed = WORD_PEAK * Math.exp(-sinceWordMs / WORD_DECAY_MS);
        return Math.max(WORD_REST, decayed);
    }

    /** Vrai si, {@code phrasesSinceFallback} phrases après un repli, la mesure doit être retentée. */
    static boolean retryMeasure(int phrasesSinceFallback) {
        return phrasesSinceFallback >= MEASURE_RETRY_PHRASES;
    }

    /** Vrai si un niveau « mic » doit être retenu : la voix parle et a envoyé il y a moins de {@link #VOICE_HOLD_MS}. */
    static boolean micYieldsToVoice(boolean voiceOpen, long sinceVoiceMs) {
        return voiceOpen && sinceVoiceMs >= 0 && sinceVoiceMs < VOICE_HOLD_MS;
    }

    // ---- lissage et cadence

    /**
     * Nouveau niveau cible (0..1) à l'instant {@code nowMs} ; rend la valeur à transmettre, ou NaN s'il ne faut rien
     * transmettre maintenant (cadence, variation négligeable).
     */
    double offer(double target, long nowMs) {
        double t = clamp(Double.isNaN(target) ? 0 : target);
        if (lastUpdateMs < 0) {
            value = t;
        } else {
            long dt = Math.max(0, nowMs - lastUpdateMs);
            double tau = t > value ? ATTACK_MS : RELEASE_MS;
            double alpha = 1 - Math.exp(-dt / tau);
            value += alpha * (t - value);
        }
        lastUpdateMs = nowMs;
        double out = value < NOISE_FLOOR ? 0 : round3(value);
        if (nowMs - lastEmitMs < minIntervalMs) {
            return Double.NaN;
        }
        if (!started && out == 0) {
            return Double.NaN; // rien à dire tant que tout est silencieux
        }
        boolean changed = Math.abs(out - lastEmitted) >= MIN_DELTA || (out == 0 && lastEmitted != 0);
        boolean keepAlive = nowMs - lastEmitMs >= KEEPALIVE_MS;
        if (!changed && !keepAlive) {
            return Double.NaN;
        }
        lastEmitMs = nowMs;
        lastEmitted = out;
        started = true;
        return out;
    }

    /**
     * La source s'arrête : vrai s'il faut envoyer un dernier 0 (une valeur non nulle a été transmise depuis le dernier
     * zéro). Remet le compteur à zéro dans tous les cas.
     */
    boolean finish() {
        boolean needZero = lastEmitted > 0;
        value = 0;
        lastUpdateMs = -1;
        lastEmitted = 0;
        lastEmitMs = Long.MIN_VALUE / 2;
        started = false;
        return needZero;
    }

    double value() {
        return value;
    }

    private static double gate(double x) {
        return x < NOISE_FLOOR ? 0 : x;
    }

    private static double clamp(double x) {
        return x < 0 ? 0 : (x > 1 ? 1 : x);
    }

    private static double round3(double x) {
        return Math.round(x * 1000) / 1000.0;
    }
}
