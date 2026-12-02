package app.clovis.pocket;

/** Banc d'essai PC (hors APK) de {@link FollowUpGate} : plafond, remise à zéro, péremption, arrêt sur silence. */
public final class FollowUpGateCheck {
    private static int failures;

    public static void main(String[] args) {
        FollowUpGate g = new FollowUpGate();
        expect("demande acceptée au départ", g.request(0));
        expect("prise valable", g.take(1000) && g.used() == 1);
        expect("rien en attente après la prise", !g.take(1001));
        expect("plafond relevé à 6", FollowUpGate.MAX_FOLLOW_UPS == 6);
        boolean chain = true;
        for (int i = 2; i <= FollowUpGate.MAX_FOLLOW_UPS; i++) {
            chain &= g.request(2000 + i) && g.take(2500 + i) && g.used() == i;
        }
        expect("écoutes de suite 2 à " + FollowUpGate.MAX_FOLLOW_UPS + " acceptées", chain);
        expect("7e demande refusée (plafond " + FollowUpGate.MAX_FOLLOW_UPS + ")", !g.request(3000) && !g.hasPending(3000));
        g.onUserStart();
        expect("relance de l'utilisateur : compteur à zéro", g.used() == 0 && g.request(4000));
        expect("demande périmée après 10 s", !g.take(4000 + FollowUpGate.VALID_MS + 1) && g.used() == 0);
        g.request(5000);
        expect("demande valable à 10 s pile", g.hasPending(5000 + FollowUpGate.VALID_MS));
        expect("péremption détectée", !g.dropExpired(6000) && g.dropExpired(5000 + FollowUpGate.VALID_MS + 1));
        g.onUserStart();
        g.request(7000);
        g.take(7100);
        g.onEmpty(7200);
        expect("écoute vide : chaîne arrêtée", !g.request(8000));
        expect("écoute vide puis 70 s : toujours arrêtée", !g.request(7200 + 70000));
        g.onUserStart();
        for (int i = 1; i <= FollowUpGate.MAX_FOLLOW_UPS; i++) {
            g.request(20000 + i);
            g.take(20100 + i);
        }
        expect("6e capture longue, 7e demande 70 s plus tard : refusée", !g.request(20106 + 70000) && g.used() == 6);
        g.onUserStart();
        expect("relance après arrêt : repart", g.request(9000));
        g.take(9100);
        g.onEmpty(9200);
        expect("écoute vide : plus de demande", !g.request(9300));
        g.onUserStart();
        expect("message tapé (onUserStart) après écoute vide : repart", g.request(9400) && g.take(9500) && g.used() == 1);
        System.out.println(failures == 0 ? "FollowUpGateCheck OK" : "FollowUpGateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
