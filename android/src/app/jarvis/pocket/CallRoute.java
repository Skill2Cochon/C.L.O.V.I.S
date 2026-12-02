package app.jarvis.pocket;

/**
 * Ce qu'entend l'écoute selon la sortie audio en cours (pur, immuable). Jarvis ne capte jamais le flux de l'appel : la
 * voix de l'autre n'arrive aux micros que par l'air (haut-parleur). Sortie inconnue pendant un appel = {@code self_only}.
 * L'étiquette d'une tranche suit la sortie : un changement en cours d'appel change celle des tranches suivantes. Le
 * rappel « Mets le haut-parleur » n'est montré qu'une fois par appel : {@code inCall} faux, même brièvement (glitch du
 * mode audio), ne le réarme pas ; seul {@link #callEnded()}, appelé par le lot 3 quand ListenState quitte CALL, le
 * réarme.
 */
final class CallRoute {
    static final String LABEL_ROOM = "piece";
    static final String LABEL_MIXED = "appel_mixte";
    static final String LABEL_SELF = "appel_vous";
    static final String HINT_TEXT =
            UiText.t("call_only_self_hint", "Je n'entends que toi. Mets le haut-parleur pour que j'entende aussi ton interlocuteur.");
    static final String ONLY_SELF_NOTE = UiText.t("call_only_self_note", "Je n'ai entendu que ta voix pendant l'appel.");

    enum Output { SPEAKER, EARPIECE, WIRED, BLUETOOTH, UNKNOWN }

    /** Ce qui est entendu, avec la chaîne envoyée au serveur avec chaque tranche. */
    enum Hearing {
        BOTH("both"), SELF_LIKELY("self_likely"), SELF_ONLY("self_only");

        final String wire;

        Hearing(String wire) {
            this.wire = wire;
        }
    }

    /** Décision pour une tranche : ce qui est entendu, étiquette, aide à montrer maintenant, état suivant. */
    static final class Decision {
        final CallRoute next;
        final Hearing hearing;
        final String label;
        final boolean showHint;

        Decision(CallRoute next, Hearing hearing, String label, boolean showHint) {
            this.next = next;
            this.hearing = hearing;
            this.label = label;
            this.showHint = showHint;
        }
    }

    private final boolean hintShown;

    private CallRoute(boolean hintShown) {
        this.hintShown = hintShown;
    }

    static CallRoute initial() {
        return new CallRoute(false);
    }

    Decision decide(Output output, boolean inCall) {
        if (!inCall) {
            return new Decision(this, Hearing.BOTH, LABEL_ROOM, false);
        }
        Hearing hearing = hearingFor(output);
        String label = hearing == Hearing.BOTH ? LABEL_MIXED : LABEL_SELF;
        boolean hint = hearing != Hearing.BOTH && !hintShown;
        return new Decision(new CallRoute(hintShown || hint), hearing, label, hint);
    }

    /** Fin d'appel explicite : l'aide pourra être montrée à l'appel suivant. */
    CallRoute callEnded() {
        return new CallRoute(false);
    }

    private static Hearing hearingFor(Output output) {
        switch (output) {
            case SPEAKER:
                return Hearing.BOTH;
            case EARPIECE:
                return Hearing.SELF_LIKELY;
            default:
                return Hearing.SELF_ONLY;
        }
    }

    /**
     * {@code AudioDeviceInfo.TYPE_*} : 1 écouteur, 2 haut-parleur, 3 et 4 casque filaire, 22 casque USB, 7 (SCO), 8 (A2DP)
     * et 26 (BLE) Bluetooth. Le reste est inconnu. À revalider sur le téléphone d'essai (essai C5).
     */
    static Output outputFromAndroidType(int type) {
        switch (type) {
            case 1:
                return Output.EARPIECE;
            case 2:
                return Output.SPEAKER;
            case 3:
            case 4:
            case 22:
                return Output.WIRED;
            case 7:
            case 8:
            case 26:
                return Output.BLUETOOTH;
            default:
                return Output.UNKNOWN;
        }
    }

    /** Carte de fin : la phrase si des tranches d'appel existent et que toutes sont {@code appel_vous}, sinon null. */
    static String endNote(int mixedSlices, int selfSlices) {
        return selfSlices > 0 && mixedSlices == 0 ? ONLY_SELF_NOTE : null;
    }
}
