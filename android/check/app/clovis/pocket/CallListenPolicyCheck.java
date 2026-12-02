package app.clovis.pocket;

import app.clovis.pocket.CallListenPolicy.Service;

/** Banc PC de {@link CallListenPolicy} (1.48, L4) : aucun minuteur au repos, service court pour la durée d'un appel. */
public final class CallListenPolicyCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        expect("repos : aucun appel", !CallListenPolicy.callActive(0, false, false));
        expect("mode appel : actif", CallListenPolicy.callActive(2, false, false));
        expect("sonnerie (mode 1) : actif", CallListenPolicy.callActive(1, false, false));
        expect("avis d'appel : actif", CallListenPolicy.callActive(0, true, false));
        expect("pastille en cours : actif", CallListenPolicy.callActive(0, false, true));
        expect("AUCUN minuteur au repos (plus de 500 ms / 2 s)", CallListenPolicy.nextCheckMs(false) == -1L);
        expect("pendant un appel : un seul coup d'oeil de relance, jamais sous 1 s",
                CallListenPolicy.nextCheckMs(true) == CallListenPolicy.SETTLE_MS && CallListenPolicy.SETTLE_MS >= 1000L);
        expect("appel + écoute allumée + service arrêté : démarrer", CallListenPolicy.service(true, true, false) == Service.START);
        expect("appel + service déjà lancé : rien", CallListenPolicy.service(true, true, true) == Service.NONE);
        expect("fin d'appel : arrêter", CallListenPolicy.service(true, false, true) == Service.STOP);
        expect("repos et service arrêté : rien", CallListenPolicy.service(true, false, false) == Service.NONE);
        expect("écoute éteinte : jamais de service", CallListenPolicy.service(false, true, false) == Service.NONE);
        expect("écoute éteinte pendant un appel : arrêter", CallListenPolicy.service(false, true, true) == Service.STOP);
        // Défaut relevé (relecture 1.48) : démarrage asynchrone, l'appel finit avant onStartCommand.
        expect("démarrage demandé, pas encore lancé, appel fini : arrêter (sinon service au premier plan sans appel)",
                CallListenPolicy.service(true, false, CallListenPolicy.up(false, true)) == Service.STOP);
        expect("sans le drapeau « demandé » l'arrêt était perdu (ancien comportement)",
                CallListenPolicy.service(true, false, CallListenPolicy.up(false, false)) == Service.NONE);
        expect("démarrage demandé, pas encore lancé, appel toujours là : pas de second démarrage",
                CallListenPolicy.service(true, true, CallListenPolicy.up(false, true)) == Service.NONE);
        expect("lancé sans drapeau : toujours « en haut »", CallListenPolicy.up(true, false) && !CallListenPolicy.up(false, false));
        // 1.48 (lot A) : transcripteur pris à la sonnerie, attente bornée au décroché.
        expect("sonnerie d'un appel écouté, écoute allumée : bail CALL", CallListenPolicy.sttAtRing(true, true));
        expect("écoute éteinte : jamais de bail", !CallListenPolicy.sttAtRing(false, true));
        expect("appel non écouté (appli non choisie) : pas de bail", !CallListenPolicy.sttAtRing(true, false));
        expect("décroché, transcripteur prêt : démarrer",
                CallListenPolicy.startWait(true, false, 0) == CallListenPolicy.StartWait.START);
        expect("décroché, chargement en cours : attendre",
                CallListenPolicy.startWait(false, true, 0) == CallListenPolicy.StartWait.WAIT);
        expect("chargement en cours depuis 3,9 s : attendre encore",
                CallListenPolicy.startWait(false, true, 3900) == CallListenPolicy.StartWait.WAIT);
        expect("chargement en cours depuis 4 s : refus (raison modele)",
                CallListenPolicy.startWait(false, true, 4000) == CallListenPolicy.StartWait.REFUSE);
        expect("l'attente finit avant l'abandon muet de la pastille (refus toujours tracé)",
                CallListenPolicy.START_WAIT_MAX_MS < ListenTuning.START_RETRY_MAX_MS);
        expect("rien ne charge (haute précision coupée, modèle absent) : refus tout de suite",
                CallListenPolicy.startWait(false, false, 0) == CallListenPolicy.StartWait.REFUSE);
        expect("prêt l'emporte même après l'attente", CallListenPolicy.startWait(true, true, 99999) == CallListenPolicy.StartWait.START);
        // Reprise 2 : une attente abandonnée (appel fini, pastille partie) ne fait pas refuser l'appel suivant.
        expect("aucune attente : 0", CallListenPolicy.waitedMs(0, 0, 100_000) == 0);
        expect("essais à 500 ms : l'attente compte", CallListenPolicy.waitedMs(10_000, 12_500, 13_000) == 3_000);
        long stale = CallListenPolicy.waitedMs(10_000, 11_000, 70_000);
        expect("appel suivant une minute plus tard : attente neuve (0)", stale == 0);
        expect("donc WAIT pendant que Parakeet charge, pas REFUSE",
                CallListenPolicy.startWait(false, true, stale) == CallListenPolicy.StartWait.WAIT);
        expect("ancien calcul (now - since) refusait tout de suite : le défaut existait",
                CallListenPolicy.startWait(false, true, 70_000 - 10_000) == CallListenPolicy.StartWait.REFUSE);
        expect("écart égal à la borne : même attente", CallListenPolicy.waitedMs(10_000, 11_000, 11_000
                + CallListenPolicy.WAIT_GAP_MAX_MS) == CallListenPolicy.WAIT_GAP_MAX_MS + 1_000);
        expect("horloge qui recule : 0", CallListenPolicy.waitedMs(10_000, 10_000, 9_000) == 0);
        expect("borne d'écart > pas de nouvel essai de la pastille", CallListenPolicy.WAIT_GAP_MAX_MS > ListenTuning.START_RETRY_MS);
        System.out.println(failures == 0 ? "CallListenPolicyCheck OK (" + cases + " cas)"
                : "CallListenPolicyCheck : " + failures + " échec(s)");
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
