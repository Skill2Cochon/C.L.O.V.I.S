package app.clovis.pocket;

import app.clovis.pocket.ListenState.Arming;
import app.clovis.pocket.ListenState.CloseReason;
import app.clovis.pocket.ListenState.Origin;
import app.clovis.pocket.ListenState.State;
import app.clovis.pocket.ListenState.Transition;

/** Banc d'essai PC de {@link ListenState} : entrées (bouton, voix, proposition d'appel), armement, fins, immutabilité. */
public final class ListenStateCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        enabling();
        disabledWhileClosing();
        roomEntry();
        callEntry();
        offers();
        arming();
        lot4();
        audioMode();
        closing();
        cancelling();
        immutability();
        System.out.println(failures == 0 ? "ListenStateCheck OK (" + cases + " cas)"
                : "ListenStateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean ok(Transition t, State to) {
        return t.accepted() && t.state.state() == to;
    }

    private static boolean refused(Transition t, String cause, State stays) {
        return !t.accepted() && cause.equals(t.cause) && t.state.state() == stays && t.message != null;
    }

    private static ListenState room() {
        ListenState s = ListenState.idle().requestStart(Origin.VOICE, false, true).state;
        return s.arm(good(false)).state;
    }

    private static ListenState call() {
        ListenState s = ListenState.idle().offer(true).state;
        s = s.requestStart(Origin.OFFER_CONFIRM, true, true).state;
        return s.arm(good(true)).state;
    }

    private static Arming good(boolean call) {
        return new Arming(true, true, false, call ? 2 : 0, true, true, true);
    }

    private static void enabling() {
        expect("départ : OFF", ListenState.off().state() == State.OFF);
        expect("OFF -> IDLE si permis", ok(ListenState.off().setEnabled(true), State.IDLE));
        expect("IDLE -> OFF si coupé", ok(ListenState.idle().setEnabled(false), State.OFF));
        expect("ROOM coupé : CLOSING (analyse de ce qui précède)", ok(room().setEnabled(false), State.CLOSING));
        expect("CALL coupé : CLOSING", ok(call().setEnabled(false), State.CLOSING));
        expect("OFF : démarrage refusé", refused(ListenState.off().requestStart(Origin.BUTTON, false, true),
                "desactive", State.OFF));
        expect("OFF : proposition d'appel refusée", !ListenState.off().offer(true).accepted());
        expect("activer quand déjà IDLE : sans objet", !ListenState.idle().setEnabled(true).accepted());
    }

    private static void disabledWhileClosing() {
        ListenState closing = room().close(CloseReason.USER).state;
        Transition off = closing.setEnabled(false);
        expect("CLOSING + réglage coupé : mémorisé (accepté, reste CLOSING)", off.accepted()
                && off.state.state() == State.CLOSING);
        expect("CLOSING coupé puis closed() -> OFF, pas IDLE", ok(off.state.closed(), State.OFF));
        expect("OFF : plus aucun démarrage", !ListenState.off().requestStart(Origin.BUTTON, false, true).accepted()
                && !off.state.closed().state.requestStart(Origin.VOICE, false, true).accepted());
        expect("CLOSING coupé puis rallumé : closed() -> IDLE", ok(off.state.setEnabled(true).state.closed(),
                State.IDLE));
        expect("CLOSING sans coupure : closed() -> IDLE", ok(closing.closed(), State.IDLE));
        ListenState cancelled = room().cancel().state;
        Transition off2 = cancelled.setEnabled(false);
        expect("CANCELLED + réglage coupé : mémorisé, finish() -> OFF", off2.accepted()
                && ok(off2.state.finish(), State.OFF));
        expect("CANCELLED sans coupure : finish() -> IDLE", ok(cancelled.finish(), State.IDLE));
        expect("coupure en CLOSING puis tout effacer : finish() -> OFF", ok(off.state.cancel().state.finish(),
                State.OFF));
        expect("ROOM coupé (CLOSING) puis closed() -> OFF", ok(room().setEnabled(false).state.closed(), State.OFF));
        expect("CALL coupé (CLOSING) puis closed() -> OFF", ok(call().setEnabled(false).state.closed(), State.OFF));
        expect("ARMING coupé (CANCELLED) puis finish() -> OFF", ok(armingState().setEnabled(false).state.finish(),
                State.OFF));
        expect("CLOSING coupé : activer deux fois sans effet 2e fois", !off.state.setEnabled(true).state
                .setEnabled(true).accepted());
    }

    private static void roomEntry() {
        Transition b = ListenState.idle().requestStart(Origin.BUTTON, false, true);
        expect("pièce : le bouton mène à CONFIRM", ok(b, State.CONFIRM));
        expect("CONFIRM : oui -> ARMING (pièce)", ok(b.state.confirmRoom(true), State.ARMING) && !b.state
                .confirmRoom(true).state.call());
        expect("CONFIRM : annuler -> IDLE", ok(b.state.confirmRoom(false), State.IDLE));
        expect("CONFIRM : 59 999 ms -> toujours là", !b.state.expire(59999).accepted()
                && b.state.expire(59999).state.state() == State.CONFIRM);
        expect("CONFIRM : 60 000 ms -> IDLE", ok(b.state.expire(60000), State.IDLE));
        expect("pièce : la voix mène à ARMING", ok(ListenState.idle().requestStart(Origin.VOICE, false, true),
                State.ARMING));
        expect("pièce : voix coupée par le réglage -> refus", refused(ListenState.idle().requestStart(Origin.VOICE,
                false, false), "voix-coupee", State.IDLE));
        expect("pièce : le bouton marche même voix coupée", ok(ListenState.idle().requestStart(Origin.BUTTON, false,
                false), State.CONFIRM));
        expect("pièce : « J'ai prévenu » d'une proposition d'appel refusé hors appel",
                refused(ListenState.idle().requestStart(Origin.OFFER_CONFIRM, false, true), "sans-proposition",
                        State.IDLE));
        expect("déjà en écoute : refusé", refused(room().requestStart(Origin.BUTTON, false, true), "deja", State.ROOM));
        expect("confirmRoom hors CONFIRM : sans objet", !ListenState.idle().confirmRoom(true).accepted());
    }

    private static void callEntry() {
        ListenState offered = ListenState.idle().offer(true).state;
        expect("appel : bouton refusé, message notification", refused(offered.requestStart(Origin.BUTTON, true, true),
                "appel-notification", State.OFFERED) && offered.requestStart(Origin.BUTTON, true, true).message
                .contains("« Transcrire »"));
        expect("appel : voix refusée", refused(offered.requestStart(Origin.VOICE, true, true), "appel-notification",
                State.OFFERED));
        expect("appel hors liste (IDLE) : bouton refusé, cause paquet, message du cahier", refused(ListenState.idle()
                .requestStart(Origin.BUTTON, true, true), "paquet", State.IDLE) && ListenState.idle().requestStart(
                Origin.BUTTON, true, true).message.equals("L'écoute pendant un appel n'est permise que dans les "
                + "applications choisies (Réglages → Écoute)."));
        Transition t = offered.requestStart(Origin.OFFER_CONFIRM, true, true);
        expect("appel : « J'ai prévenu » -> ARMING (appel)", ok(t, State.ARMING) && t.state.call());
        expect("appel : sans proposition affichée -> refus (paquet)", refused(ListenState.idle().requestStart(
                Origin.OFFER_CONFIRM, true, true), "paquet", State.IDLE));
    }

    private static void offers() {
        expect("IDLE -> OFFERED (appli listée, paquet sûr)", ok(ListenState.idle().offer(true), State.OFFERED));
        expect("paquet non sûr : rien proposé", refused(ListenState.idle().offer(false), "paquet", State.IDLE));
        expect("une seule proposition : déjà OFFERED -> sans objet", !ListenState.idle().offer(true).state.offer(true)
                .accepted());
        expect("« Non » : OFFERED -> IDLE", ok(ListenState.idle().offer(true).state.declineOffer(), State.IDLE));
        expect("fin de l'appel : OFFERED -> IDLE", ok(ListenState.idle().offer(true).state.audioModeChanged(0),
                State.IDLE));
        expect("pendant ROOM : pas de proposition", !room().offer(true).accepted());
    }

    private static void arming() {
        expect("armement pièce réussi -> ROOM", ok(armed(false, good(false)), State.ROOM));
        expect("armement appel réussi -> CALL (aucun sous-titre en jeu)", ok(armed(true, good(true)), State.CALL));
        expect("appel en mode 3 (VoIP) accepté", ok(armed(true, new Arming(true, true, false, 3, true, true, true)),
                State.CALL));
        String[][] bad = {{"parakeet"}, {"serveur"}, {"occupe"}, {"mode-audio"}, {"paquet"}, {"notification"},
                {"session"}};
        Arming[] inputs = {
                new Arming(false, true, false, 0, true, true, true), new Arming(true, false, false, 0, true, true, true),
                new Arming(true, true, true, 0, true, true, true), new Arming(true, true, false, 2, true, true, true),
                new Arming(true, true, false, 2, false, true, true), new Arming(true, true, false, 0, true, false, true),
                new Arming(true, true, false, 0, true, true, false)};
        boolean[] calls = {false, false, false, false, true, false, false};
        for (int i = 0; i < bad.length; i++) {
            Transition t = armed(calls[i], inputs[i]);
            boolean idle = t.state.state() == State.IDLE && !t.accepted();
            // le cas « paquet » reçoit mode 2 + paquet faux : cause paquet ; « mode-audio » : pièce avec mode 2
            expect("armement refusé : cause " + bad[i][0], idle && bad[i][0].equals(t.cause) && t.message != null);
        }
        expect("appel : mode normal -> mode-audio", "mode-audio".equals(armed(true, new Arming(true, true, false, 0,
                true, true, true)).cause));
        expect("notification coupée : message exact", armed(false, new Arming(true, true, false, 0, true, false, true))
                .message.equals("L'écoute muette exige que sa notification reste visible : réactive les "
                        + "notifications de Clovis."));
        expect("Parakeet absent : message de la dictée haute précision", armed(false, new Arming(false, true, false, 0,
                true, true, true)).message.contains("dictée haute précision"));
        expect("arm hors ARMING : sans objet", !ListenState.idle().arm(good(false)).accepted());
        expect("ARMING : 1 999 ms -> toujours là", !armingState().expire(1999).accepted());
        expect("ARMING : 2 000 ms -> IDLE (délai)", ok(armingState().expire(2000), State.IDLE));
    }

    private static ListenState armingState() {
        return ListenState.idle().requestStart(Origin.VOICE, false, true).state;
    }

    private static Transition armed(boolean call, Arming a) {
        ListenState s = call ? ListenState.idle().offer(true).state.requestStart(Origin.OFFER_CONFIRM, true, true).state
                : armingState();
        return s.arm(a);
    }

    /** Lot 4 : pastille (CALL_PROMPT), case cochée (CALL_AUTO), pièce fermée pendant un appel, accessibilité. */
    private static void lot4() {
        ListenState offered = ListenState.idle().offer(true).state;
        for (Origin o : new Origin[] {Origin.OFFER_CONFIRM, Origin.CALL_PROMPT, Origin.CALL_AUTO}) {
            Transition t = offered.requestStart(o, true, true);
            expect("appel : " + o + " depuis OFFERED -> ARMING (appel)", ok(t, State.ARMING) && t.state.call());
            expect("appel : " + o + " depuis IDLE -> refus (paquet)", refused(ListenState.idle().requestStart(o, true,
                    true), "paquet", State.IDLE));
            expect("appel : " + o + " pendant l'écoute -> refus", !call().requestStart(o, true, true).accepted());
        }
        for (Origin o : new Origin[] {Origin.BUTTON, Origin.VOICE}) {
            expect("appel : " + o + " refusé même après proposition", refused(offered.requestStart(o, true, true),
                    "appel-notification", State.OFFERED));
        }
        expect("pièce : CALL_PROMPT sans appel -> refus (sans-proposition)", refused(ListenState.idle().requestStart(
                Origin.CALL_PROMPT, false, true), "sans-proposition", State.IDLE));
        expect("pièce : CALL_AUTO sans appel -> refus (sans-proposition)", refused(ListenState.idle().requestStart(
                Origin.CALL_AUTO, false, true), "sans-proposition", State.IDLE));
        expect("refus d'appel : message tutoyé", offered.requestStart(Origin.VOICE, true, true).message.equals(
                "Pendant un appel, j'écoute seulement si tu as touché « Transcrire » au début de l'appel."));
        expect("OFF : CALL_AUTO refusé", !ListenState.off().requestStart(Origin.CALL_AUTO, true, true).accepted());
        Transition blocked = ListenState.idle().requestStart(Origin.BUTTON, false, true, true);
        expect("pièce : un avis d'appel présent -> bouton refusé", refused(blocked, "appel-en-cours", State.IDLE));
        expect("pièce : un avis d'appel présent -> voix refusée", refused(ListenState.idle().requestStart(Origin.VOICE,
                false, true, true), "appel-en-cours", State.IDLE));
        expect("pièce : sans avis d'appel -> bouton accepté", ok(ListenState.idle().requestStart(Origin.BUTTON, false,
                true, false), State.CONFIRM));
        expect("appel : l'avis d'appel n'empêche pas l'entrée d'appel", ok(offered.requestStart(Origin.CALL_PROMPT, true,
                true, true), State.ARMING));
        ListenState arming = ListenState.idle().requestStart(Origin.VOICE, false, true).state;
        Transition roomBad = arming.arm(new Arming(true, true, false, 0, true, true, true, true, true));
        expect("pièce : avis d'appel à l'armement -> IDLE (appel-en-cours)", !roomBad.accepted()
                && "appel-en-cours".equals(roomBad.cause) && roomBad.state.state() == State.IDLE);
        ListenState callArming = offered.requestStart(Origin.CALL_PROMPT, true, true).state;
        Transition noA11y = callArming.arm(new Arming(true, true, false, 2, false, true, true, false, false));
        expect("appel : accessibilité absente -> cause à part (accessibilite)", !noA11y.accepted()
                && "accessibilite".equals(noA11y.cause) && noA11y.message.contains("accessibilité"));
        Transition noPkg = callArming.arm(new Arming(true, true, false, 2, false, true, true, false, true));
        expect("appel : appli non choisie, accessibilité reliée -> paquet", "paquet".equals(noPkg.cause));
        expect("appel : accessibilité reliée, paquet sûr -> CALL", ok(callArming.arm(new Arming(true, true, false, 2, true,
                true, true, false, true)), State.CALL));
        expect("messages tutoyés", ListenState.MSG_NOTIFICATION_HIDDEN.contains("réactive")
                && !ListenState.MSG_CALL_PACKAGE.contains("vous") && ListenState.idle().requestStart(Origin.VOICE, false,
                false).message.contains("utilise le bouton"));
    }

    private static void audioMode() {
        expect("ROOM : appel entrant (mode 1) -> CLOSING", ok(room().audioModeChanged(1), State.CLOSING));
        expect("ROOM : mode 2 -> CLOSING", ok(room().audioModeChanged(2), State.CLOSING));
        expect("ROOM : mode 0 -> rien", !room().audioModeChanged(0).accepted());
        expect("CALL : retour au mode normal -> CLOSING", ok(call().audioModeChanged(0), State.CLOSING));
        expect("CALL : mode 3 -> reste", !call().audioModeChanged(3).accepted()
                && call().audioModeChanged(3).state.state() == State.CALL);
        expect("CONFIRM : un appel arrive -> IDLE", ok(ListenState.idle().requestStart(Origin.BUTTON, false, true)
                .state.audioModeChanged(2), State.IDLE));
        expect("IDLE : changement de mode sans effet", !ListenState.idle().audioModeChanged(2).accepted());
    }

    private static void closing() {
        CloseReason[] all = CloseReason.values();
        expect("8 causes de fin", all.length == 8);
        for (CloseReason r : all) {
            expect("ROOM + " + r + " -> CLOSING", ok(room().close(r), State.CLOSING));
            expect("CALL + " + r + " -> CLOSING (jamais CANCELLED)", ok(call().close(r), State.CLOSING));
        }
        expect("IDLE : close sans objet", !ListenState.idle().close(CloseReason.USER).accepted());
        expect("CLOSING -> IDLE", ok(room().close(CloseReason.USER).state.closed(), State.IDLE));
        expect("closed hors CLOSING : sans objet", !room().closed().accepted());
    }

    private static void cancelling() {
        expect("ARMING -> CANCELLED", ok(armingState().cancel(), State.CANCELLED));
        expect("ROOM -> CANCELLED", ok(room().cancel(), State.CANCELLED));
        expect("CALL -> CANCELLED", ok(call().cancel(), State.CANCELLED));
        expect("CLOSING -> CANCELLED (tout effacer)", ok(room().close(CloseReason.USER).state.cancel(),
                State.CANCELLED));
        expect("CANCELLED -> IDLE", ok(room().cancel().state.finish(), State.IDLE));
        expect("IDLE : cancel sans objet", !ListenState.idle().cancel().accepted());
        expect("isListening : ROOM et CALL seulement", room().isListening() && call().isListening()
                && !armingState().isListening() && !ListenState.idle().isListening()
                && !room().close(CloseReason.USER).state.isListening());
        expect("isActive : de ARMING à CLOSING", armingState().isActive() && room().isActive()
                && !ListenState.idle().isActive() && !ListenState.off().isActive());
    }

    private static void immutability() {
        ListenState s = ListenState.idle();
        s.requestStart(Origin.VOICE, false, true);
        expect("une transition ne modifie pas l'état source", s.state() == State.IDLE);
        expect("refus : l'état rendu est l'état source", ListenState.idle().offer(false).state.state() == State.IDLE);
    }
}
