package app.clovis.pocket;

/** Banc PC (java pur) de {@link LockSync} : que faut-il envoyer au serveur comme état du verrou, et quand. */
public final class LockSyncCheck {
    private static int failures;

    public static void main(String[] args) {
        LockSync s = new LockSync();
        expect("rien envoyé encore : sondage envoie l'état réel (verrouillé)", eq(s.atPoll(true), true));
        expect("rien envoyé encore : sondage envoie l'état réel (déverrouillé)", eq(new LockSync().atPoll(false), false));

        s.sent(true, true);
        expect("même état déjà reçu : rien à envoyer", s.atPoll(true) == null);
        expect("état changé : envoyer le nouvel état", eq(s.atPoll(false), false));

        s.sent(false, false);
        expect("envoi en échec : retenté au tour suivant", eq(s.atPoll(false), false));
        expect("envoi en échec : l'ancien état reste le dernier reçu", s.atPoll(true) == null);

        s.sent(false, true);
        expect("renvoi réussi : plus rien à envoyer", s.atPoll(false) == null);

        expect("écran allumé : toujours l'état réel (déverrouillé)", eq(s.atScreenOn(false), false));
        expect("écran allumé : toujours l'état réel (verrouillé)", eq(s.atScreenOn(true), true));

        s.sent(true, false);
        expect("un échec ne remplace pas le dernier état reçu", s.atPoll(false) == null);

        s.forget();
        expect("serveur redémarré : tout est à renvoyer", eq(s.atPoll(false), false));

        LockSync fresh = new LockSync();
        fresh.sent(true, false);
        expect("premier envoi en échec : sondage renvoie", eq(fresh.atPoll(true), true));

        expect("statut 200 : succès", LockSync.ok(200));
        expect("statut 202 : succès", LockSync.ok(202));
        expect("statut 0 (réseau) : échec", !LockSync.ok(0));
        expect("statut 401 : échec", !LockSync.ok(401));
        expect("statut 500 : échec", !LockSync.ok(500));

        // 1.41 : verrou inconnu = verrouillé ; un « déverrouillé » réel du gardien reste déverrouillé.
        expect("gardien d'écran absent : verrouillé", LockSync.assumedLocked(false, false));
        expect("gardien absent, même « faux » ignoré : verrouillé", LockSync.assumedLocked(false, true));
        expect("gardien connu, verrouillé : verrouillé", LockSync.assumedLocked(true, true));
        expect("gardien connu, déverrouillé : reste déverrouillé", !LockSync.assumedLocked(true, false));
        // 1.41 (S4) : l'état annoncé au serveur (écran verrouillé ou éteint) ; un service système absent = inconnu = verrouillé.
        expect("gardien et alimentation connus, écran allumé et ouvert : déverrouillé", !LockSync.lockedNow(true, false, true, true));
        expect("gardien affiché : verrouillé", LockSync.lockedNow(true, true, true, true));
        expect("écran éteint : verrouillé", LockSync.lockedNow(true, false, true, false));
        expect("gardien absent : verrouillé (jamais un faux CONNU)", LockSync.lockedNow(false, false, true, true));
        expect("alimentation absente : verrouillé", LockSync.lockedNow(true, false, false, true));
        LockSync after = new LockSync();
        after.sent(false, true);
        expect("un « faux » reçu reste « déverrouillé » côté envoi", after.atPoll(false) == null
                && eq(after.atPoll(true), true));

        System.out.println(failures == 0 ? "LockSyncCheck OK" : "LockSyncCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean eq(Boolean got, boolean want) {
        return got != null && got == want;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
