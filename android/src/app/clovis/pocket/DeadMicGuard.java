package app.clovis.pocket;

/**
 * Garde micro muet (1.98), Java pur sans Android. Après un appel téléphonique sur certains appareils Android (ex. Pixel),
 * le flux AudioRecord peut être détaché (AUDIO_DEVICE_NONE) et livrer en boucle des échantillons strictement à zéro
 * (niveau max 0) sans lever d'exception. Un vrai micro matériel a toujours un bruit de fond >= 1.
 *
 * <p>Après {@link #ZERO_BLOCKS_TRIGGER} blocs consécutifs à niveau 0 (~8 s à 80 ms/bloc), demande une réouverture
 * d'AudioRecord avec un délai croissant (15 s -> 30 s -> 60 s -> 120 s) pour ne jamais boucler à vide si l'utilisateur
 * a volontairement coupé le micro dans les raccourcis vie privée Android. Tout échantillon non nul remet tout à zéro.
 */
final class DeadMicGuard {
    /** 100 blocs de 80 ms = 8 secondes continues de zéros numériques stricts. */
    static final int ZERO_BLOCKS_TRIGGER = 100;
    /** Délais minimaux entre deux réouvertures successives (ms). */
    static final long[] COOLDOWNS_MS = {15_000L, 30_000L, 60_000L, 120_000L};

    private int zeroBlocks;
    private int attempts;
    private long lastReopenMs = Long.MIN_VALUE;

    /**
     * Enregistre le niveau crête d'un bloc audio lu à l'instant {@code nowMs}.
     *
     * @return vrai s'il faut fermer et rouvrir AudioRecord maintenant.
     */
    synchronized boolean onBlock(int peakLevel, long nowMs) {
        if (peakLevel > 0) {
            zeroBlocks = 0;
            attempts = 0;
            return false;
        }
        zeroBlocks++;
        if (zeroBlocks < ZERO_BLOCKS_TRIGGER) {
            return false;
        }
        long cooldown = cooldownMs(attempts);
        if (lastReopenMs != Long.MIN_VALUE && nowMs - lastReopenMs < cooldown) {
            return false;
        }
        zeroBlocks = 0;
        lastReopenMs = nowMs;
        if (attempts < COOLDOWNS_MS.length - 1) {
            attempts++;
        }
        return true;
    }

    static long cooldownMs(int attempt) {
        int idx = Math.max(0, Math.min(attempt, COOLDOWNS_MS.length - 1));
        return COOLDOWNS_MS[idx];
    }

    synchronized int zeroBlocks() {
        return zeroBlocks;
    }

    synchronized int attempts() {
        return attempts;
    }
}
