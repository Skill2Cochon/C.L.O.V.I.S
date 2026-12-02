package app.jarvis.pocket;

import app.jarvis.pocket.RequestTrace.Key;
import app.jarvis.pocket.RequestTrace.Num;

/**
 * Compteurs du mot d'éveil en mémoire (1.39, observation seule, java pur) : déclenchements de l'étage 1, rejets de
 * l'étage 2, acceptations. {@link #drain} rend une ligne agrégée toutes les 30 minutes au plus, seulement si un
 * compteur est non nul, puis remet tout à zéro.
 */
final class WakeTally {
    static final long PERIOD_MS = 30L * 60_000;

    private long lastDrainMs;
    private int stage1;
    private int rejected;
    private int accepted;

    WakeTally(long nowMs) {
        this.lastDrainMs = nowMs;
    }

    synchronized void stage1() {
        stage1++;
    }

    synchronized void stage2Rejected() {
        rejected++;
    }

    synchronized void accepted() {
        accepted++;
    }

    /** Nombres e1, e2, ok à écrire, ou null (rien de compté, ou période pas écoulée). */
    synchronized Num[] drain(long nowMs) {
        if (nowMs - lastDrainMs < PERIOD_MS || stage1 + rejected + accepted == 0) {
            return null;
        }
        Num[] out = {Num.of(Key.E1, stage1), Num.of(Key.E2, rejected), Num.of(Key.OK, accepted)};
        stage1 = 0;
        rejected = 0;
        accepted = 0;
        lastDrainMs = nowMs;
        return out;
    }
}
