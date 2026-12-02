package app.clovis.pocket;

import app.clovis.pocket.ListenState.State;

/**
 * Démarrage d'une écoute d'appel sur le fil de la boucle (1.36, lot 4), Java pur. Mêmes gardes que « J'ai prévenu,
 * écouter » : la proposition ({@code offer}) puis la demande d'entrée ({@code request}) avec une des trois origines
 * d'appel. L'issue dit à la machine {@link CallPrompt} quoi faire ensuite.
 */
final class ListenCallStart {
    private ListenCallStart() {
    }

    /**
     * Seules entrées d'une écoute d'appel : « Transcrire » (CALL_PROMPT), et CALL_AUTO si « Activer par défaut » est
     * cochée. Réglage éteint : rien. Toute autre origine (bouton, voix, confirmation de pièce) est refusée ici.
     */
    static boolean admit(ListenState.Origin origin, boolean enabled, boolean autoCall) {
        if (!enabled) {
            return false;
        }
        return origin == ListenState.Origin.CALL_PROMPT || (origin == ListenState.Origin.CALL_AUTO && autoCall);
    }

    /** Sur le fil de la boucle. {@code micHeldByProbe} : une mesure de micro (adb) tourne, un seul détenteur du micro. */
    static CallPrompt.Start run(ListenLoop loop, boolean micHeldByProbe, ListenState.Origin origin) {
        State s = loop.state();
        if (s == State.CLOSING || s == State.CANCELLED || s == State.ROOM || s == State.CONFIRM || s == State.ARMING) {
            return CallPrompt.Start.RETRY;      // écoute de pièce en fermeture par la sonnerie : nouvel essai
        }
        if (micHeldByProbe) {
            loop.trace.refus(ListenTrace.Refus.SONDE, -1);          // 1.47 : une mesure de micro tient le micro
            return CallPrompt.Start.REFUSED;
        }
        if (s != State.OFFERED) {
            ListenState.Transition offered = loop.offer(true);
            if (!offered.accepted()) {
                loop.trace.refus(ListenTrace.Refus.of(offered.cause), -1);
                return CallPrompt.Start.REFUSED;
            }
        }
        loop.request(origin, true, false);
        return loop.state() == State.CALL ? CallPrompt.Start.OK : CallPrompt.Start.REFUSED;
    }

    /** État de l'écoute vu par la pastille. */
    static CallPrompt.Listen kind(ListenView v) {
        if (v.listening() && v.call) {
            return CallPrompt.Listen.CALL;
        }
        if (State.CLOSING.name().equals(v.state) || State.CANCELLED.name().equals(v.state)) {
            return CallPrompt.Listen.CLOSING;
        }
        return v.listening() ? CallPrompt.Listen.OTHER : CallPrompt.Listen.IDLE;
    }
}
