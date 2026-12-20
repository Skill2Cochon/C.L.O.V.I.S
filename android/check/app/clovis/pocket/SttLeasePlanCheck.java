package app.clovis.pocket;

import app.clovis.pocket.SttLeasePlan.Action;
import app.clovis.pocket.SttLeasePlan.Owner;

/** Banc PC de {@link SttLeasePlan} (1.48, lot A) : charge au premier bail, ferme après la grâce, échec sans rechargement. */
public final class SttLeasePlanCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        SttLeasePlan p = new SttLeasePlan();
        expect("premier bail : chargement", p.acquire(Owner.WAKE) == Action.LOAD);
        p.onLoadStarted();
        expect("second bail pendant le chargement : rien", p.acquire(Owner.CALL) == Action.NONE && p.loading());
        expect("chargé avec des baux : rien", p.onLoaded() == Action.NONE && p.loaded());
        expect("un bail rendu, un autre reste : rien", p.release(Owner.WAKE) == Action.NONE);
        expect("dernier bail rendu : fermeture différée", p.release(Owner.CALL) == Action.CLOSE_LATER);
        expect("nouveau bail pendant la grâce : fermeture annulée", p.acquire(Owner.ROOM) == Action.CANCEL_CLOSE);
        expect("grâce écoulée alors qu'un bail est repris : rien", p.onCloseDue() == Action.NONE && p.loaded());
        expect("rendu : fermeture différée", p.release(Owner.ROOM) == Action.CLOSE_LATER);
        expect("grâce écoulée : fermeture", p.onCloseDue() == Action.CLOSE_NOW && !p.loaded());
        expect("seconde échéance : rien", p.onCloseDue() == Action.NONE);
        expect("fermeture faute de bail : l'état de la dictée revient à « aucune »",
                SttLeasePlan.clearsDictationState(Action.CLOSE_NOW, p.anyLease()));
        expect("bail CALL tenu : l'état de la dictée n'est jamais effacé",
                !SttLeasePlan.clearsDictationState(Action.CLOSE_NOW, true));
        expect("grâce en cours (fermeture différée) : état gardé",
                !SttLeasePlan.clearsDictationState(Action.CLOSE_LATER, false)
                && !SttLeasePlan.clearsDictationState(Action.NONE, false));
        expect("bail inconnu rendu : rien", p.release(Owner.PARLE) == Action.NONE);
        expect("bail nul : rien", p.acquire(null) == Action.NONE && p.release(null) == Action.NONE);
        expect("grâces : parakeet 30 s, vosk 60 s",
                SttLeasePlan.PARAKEET_GRACE_MS == 30_000L && SttLeasePlan.VOSK_GRACE_MS == 60_000L);

        // Tous les baux rendus pendant le chargement : refermé après la grâce une fois chargé.
        SttLeasePlan q = new SttLeasePlan();
        q.acquire(Owner.CALL);
        q.onLoadStarted();
        expect("rendu pendant le chargement : fermeture différée", q.release(Owner.CALL) == Action.CLOSE_LATER);
        expect("échéance pendant le chargement : rien à fermer encore", q.onCloseDue() == Action.NONE);
        expect("chargé sans bail : fermeture différée", q.onLoaded() == Action.CLOSE_LATER);
        expect("échéance : fermeture", q.onCloseDue() == Action.CLOSE_NOW);

        // Interrupteur coupé : ferme tout de suite ; rallumé avec un bail : recharge.
        SttLeasePlan s = new SttLeasePlan();
        s.acquire(Owner.WAKE);
        s.onLoadStarted();
        s.onLoaded();
        expect("interrupteur coupé : fermeture immédiate", s.switchOff() == Action.CLOSE_NOW && !s.loaded());
        expect("coupé deux fois : rien", s.switchOff() == Action.NONE);
        expect("rallumé avec un bail : chargement", s.switchOn() == Action.LOAD);
        s.onLoadSkipped();
        expect("chargement sauté (fichiers absents) : un nouveau bail retente", s.acquire(Owner.CALL) == Action.LOAD);

        // Échec : rétrogradé, pas rechargé tant qu'un bail reste ; tous rendus : un nouveau bail retente.
        SttLeasePlan f = new SttLeasePlan();
        f.acquire(Owner.WAKE);
        f.onLoadStarted();
        f.onLoadFailed();
        expect("chargement en échec : pas de nouvel essai au bail suivant", f.acquire(Owner.CALL) == Action.NONE);
        f.release(Owner.WAKE);
        expect("tous rendus après un échec : rien à fermer", f.release(Owner.CALL) == Action.NONE);
        expect("nouveau bail après tout rendu : nouvel essai", f.acquire(Owner.WAKE) == Action.LOAD);
        f.onLoadStarted();
        f.onLoaded();
        f.onEngineFailed();
        expect("moteur en échec pendant un calcul : pas de rechargement", f.acquire(Owner.CALL) == Action.NONE && !f.loaded());
        expect("rallumé : nouvel essai", f.switchOn() == Action.LOAD);
        expect("bail tenu lu", f.held(Owner.CALL) && f.held(Owner.WAKE) && !f.held(Owner.ROOM) && f.anyLease());

        // 2.18 : WakeService ne tient le bail WAKE (Parakeet ~1 Go) qu'avec mot d'éveil actif ou séance micro ouverte.
        expect("2.18 on_demand au repos : pas de bail", !SttLeasePlan.wakeWantsLease(false, false, false));
        expect("2.18 on_demand séance active : bail", SttLeasePlan.wakeWantsLease(false, true, false));
        expect("2.18 on_demand séance active sous économiseur : bail", SttLeasePlan.wakeWantsLease(false, true, true));
        expect("2.18 continuous normal : bail", SttLeasePlan.wakeWantsLease(true, false, false));
        expect("2.18 continuous sous économiseur au repos : pas de bail", !SttLeasePlan.wakeWantsLease(true, false, true));
        expect("2.18 conditional verrouillé : pas de bail", !SttLeasePlan.wakeWantsLease(false, false, false));

        System.out.println(failures == 0 ? "SttLeasePlanCheck OK (" + cases + " cas)" : "SttLeasePlanCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
