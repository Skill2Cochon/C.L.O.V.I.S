package app.jarvis.pocket;

/**
 * Quand proposer « Écouter cet appel ? » (1.36, lot 3b) : une seule proposition par appel, seulement pour une appli
 * choisie ({@link ListenRules#shouldOffer}, paquet de l'appel sûr, sans repli), et un signal de fin d'appel quand le
 * mode audio redevient normal (la proposition est alors retirée). Immuable, Java pur. Ne démarre jamais rien : seule la
 * proposition peut être montrée.
 */
final class ListenOfferGate {
    enum Act { NONE, OFFER, CALL_ENDED }

    static final class Step {
        final Act act;
        final ListenOfferGate next;

        Step(Act act, ListenOfferGate next) {
            this.act = act;
            this.next = next;
        }
    }

    private final boolean offered;
    private final boolean wasCall;

    private ListenOfferGate(boolean offered, boolean wasCall) {
        this.offered = offered;
        this.wasCall = wasCall;
    }

    static ListenOfferGate start() {
        return new ListenOfferGate(false, false);
    }

    /** Un coup d'œil : mode audio, paquet de l'appel (vide si inconnu), règles (applis choisies). */
    Step step(int audioMode, String callPackage, ListenRules rules) {
        boolean call = ListenRules.isCallMode(audioMode);
        if (!call) {
            return new Step(wasCall ? Act.CALL_ENDED : Act.NONE, new ListenOfferGate(false, false));
        }
        if (rules.shouldOffer(audioMode, callPackage, offered)) {
            return new Step(Act.OFFER, new ListenOfferGate(true, true));
        }
        return new Step(Act.NONE, new ListenOfferGate(offered, true));
    }
}
