package app.clovis.pocket;

import java.util.ArrayDeque;

/**
 * Règles pures de l'étage 1 (aucune dépendance Android) : seuil effectif avec plancher, réarmement par hystérésis après un
 * rejet de l'étage 2, et garde-fou de débit des rejets. Le même code sert sur le téléphone et sur le banc PC.
 */
final class WakeGate {
    /** Part de la marge (posBas - negMax) qui fixe le plancher du seuil : negMax + poids × marge. */
    static final float FLOOR_WEIGHT = 0.1f;
    /** Après un rejet, le score doit repasser sous (seuil - cette marge)... */
    static final float REARM_MARGIN = 0.01f;
    /** ... pendant ce nombre de blocs consécutifs avant que l'étage 1 puisse redéclencher. */
    static final int REARM_BLOCKS = 3;
    /** Intervalle minimal entre deux vérifications de l'étage 2. */
    static final long MIN_VERIFY_INTERVAL_MS = 1000;
    static final int MAX_REJECTS_PER_MINUTE = 20;
    static final long RATE_WINDOW_MS = 60000;
    /** Relèvement du seuil de l'étage 1 à chaque dépassement du plafond de rejets. */
    static final float RAISE_STEP = 0.01f;
    static final int MAX_RAISE_STEPS = 10;

    private WakeGate() {
    }

    /** Plancher du seuil, d'après l'empreinte apprise. */
    static float floor(float negMax, float posLow) {
        return negMax + FLOOR_WEIGHT * (posLow - negMax);
    }

    /** Le plancher ne remonte jamais le seuil au-dessus de la base (empreinte, sensibilité, relâchement) : le curseur garde son effet. */
    static float cappedFloor(float floor, float base) {
        return Math.min(floor, base);
    }

    /**
     * Seuil effectif : le plus grand de {@code base} et du plancher, puis relevé de {@code raise} sans dépasser {@code cap}
     * (le relèvement ne baisse jamais le seuil).
     */
    static float effective(float base, float floor, float raise, float cap) {
        float threshold = Math.max(base, floor);
        if (raise > 0f) {
            threshold = Math.min(threshold + raise, Math.max(threshold, cap));
        }
        return threshold;
    }

    /** Hystérésis : l'étage 1 ne redéclenche qu'une fois réarmé, et au plus une vérification par seconde. */
    static final class Rearm {
        private boolean armed = true;
        private int below;
        private long lastVerifyMs = Long.MIN_VALUE / 2;

        /** À appeler pour chaque bloc, avec le seuil courant. */
        void onScore(float score, float threshold) {
            if (score < threshold - REARM_MARGIN) {
                if (++below >= REARM_BLOCKS) {
                    armed = true;
                }
            } else {
                below = 0;
            }
        }

        boolean canTrigger(float score, float threshold, long nowMs) {
            return armed && score >= threshold && nowMs - lastVerifyMs >= MIN_VERIFY_INTERVAL_MS;
        }

        /** Pourquoi l'étage 1 ne déclenche pas alors que le score atteint le seuil (1.43, mesure seule). */
        enum Block { NONE, DISARMED, INTERVAL }

        /**
         * Pur, ne change aucun état. NONE si le score n'atteint pas le seuil ou si rien ne bloque ; sinon DISARMED
         * (rejet pas encore redescendu) avant INTERVAL (moins de {@link #MIN_VERIFY_INTERVAL_MS} depuis la dernière
         * vérification). Cohérent avec {@link #canTrigger} : {@code canTrigger == (score >= seuil && NONE)}.
         */
        Block blockReason(float score, float threshold, long nowMs) {
            if (!(score >= threshold)) {
                return Block.NONE;
            }
            if (!armed) {
                return Block.DISARMED;
            }
            return nowMs - lastVerifyMs < MIN_VERIFY_INTERVAL_MS ? Block.INTERVAL : Block.NONE;
        }

        /** Une vérification vient d'avoir lieu et a rejeté : désarme jusqu'à la redescente du score. */
        void onRejected(long nowMs) {
            armed = false;
            below = 0;
            lastVerifyMs = nowMs;
        }

        /** Après une acceptation (le moteur est remis à zéro) : repart armé. */
        void onAccepted(long nowMs) {
            armed = true;
            below = 0;
            lastVerifyMs = nowMs;
        }
    }

    /** Garde-fou de débit : trop de rejets par minute relève le seuil ; il retombe quand le débit se calme. */
    static final class RejectGuard {
        private final ArrayDeque<Long> rejects = new ArrayDeque<>();
        private int steps;
        private long calmSinceMs = -1;

        /** Enregistre un rejet ; vrai si le seuil vient d'être relevé d'un cran. */
        boolean onReject(long nowMs) {
            rejects.addLast(nowMs);
            prune(nowMs);
            calmSinceMs = -1;
            if (rejects.size() > MAX_REJECTS_PER_MINUTE && steps < MAX_RAISE_STEPS) {
                steps++;
                rejects.clear();
                return true;
            }
            return false;
        }

        /** À appeler régulièrement ; vrai si le seuil vient de baisser d'un cran (débit sous la moitié du plafond). */
        boolean tick(long nowMs) {
            prune(nowMs);
            if (steps == 0 || rejects.size() > MAX_REJECTS_PER_MINUTE / 2) {
                calmSinceMs = -1;
                return false;
            }
            if (calmSinceMs < 0) {
                calmSinceMs = nowMs;
            }
            if (nowMs - calmSinceMs >= RATE_WINDOW_MS) {
                steps--;
                calmSinceMs = nowMs;
                return true;
            }
            return false;
        }

        int steps() {
            return steps;
        }

        float raise() {
            return steps * RAISE_STEP;
        }

        int recentRejects() {
            return rejects.size();
        }

        private void prune(long nowMs) {
            while (!rejects.isEmpty() && nowMs - rejects.peekFirst() >= RATE_WINDOW_MS) {
                rejects.removeFirst();
            }
        }
    }
}
