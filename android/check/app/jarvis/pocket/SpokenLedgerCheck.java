package app.jarvis.pocket;

import java.util.concurrent.atomic.AtomicInteger;

/** Banc d'essai PC (hors APK) de {@link SpokenLedger} : claim unique, plusieurs fils, borne mémoire, identifiant vide. */
public final class SpokenLedgerCheck {
    private static int failures;

    public static void main(String[] args) throws Exception {
        SpokenLedger.clear();
        expect("premier claim gagne", SpokenLedger.claim("12"));
        expect("second claim du même identifiant perd", !SpokenLedger.claim("12"));
        expect("identifiant différent gagne", SpokenLedger.claim("13"));
        expect("identifiant null : toujours lu", SpokenLedger.claim(null) && SpokenLedger.claim(null));
        expect("identifiant vide : toujours lu", SpokenLedger.claim("") && SpokenLedger.claim(""));
        expect("null/vide non mémorisés", SpokenLedger.size() == 2);

        SpokenLedger.clear();
        final int ids = SpokenLedger.MAX_IDS, threads = 8;
        final AtomicInteger wins = new AtomicInteger();
        Thread[] pool = new Thread[threads];
        for (int t = 0; t < threads; t++) {
            pool[t] = new Thread(() -> {
                for (int i = 0; i < ids; i++) {
                    if (SpokenLedger.claim("m" + i)) {
                        wins.incrementAndGet();
                    }
                }
            });
            pool[t].start();
        }
        for (Thread t : pool) {
            t.join();
        }
        expect("8 fils x 200 identifiants : un seul gagnant chacun (" + wins.get() + ")", wins.get() == ids);
        expect("mémoire bornée à " + SpokenLedger.MAX_IDS, SpokenLedger.size() == SpokenLedger.MAX_IDS);

        SpokenLedger.clear();
        for (int i = 0; i < SpokenLedger.MAX_IDS + 50; i++) {
            SpokenLedger.claim("e" + i);
        }
        expect("taille après dépassement = borne", SpokenLedger.size() == SpokenLedger.MAX_IDS);
        expect("le plus récent est retenu", !SpokenLedger.claim("e" + (SpokenLedger.MAX_IDS + 49)));
        expect("le plus ancien est oublié", SpokenLedger.claim("e0"));

        // 1.71 (L1-c) : seen lit le registre sans le modifier ; même format que claim (numéro décimal de l'événement)
        SpokenLedger.clear();
        expect("seen : faux avant claim", !SpokenLedger.seen("12"));
        expect("seen : lecture seule (ne réclame pas)", !SpokenLedger.seen("12") && SpokenLedger.size() == 0);
        SpokenLedger.claim("12");
        expect("seen : vrai après claim", SpokenLedger.seen("12"));
        expect("seen : autre identifiant faux", !SpokenLedger.seen("13"));
        expect("seen : null ou vide = faux", !SpokenLedger.seen(null) && !SpokenLedger.seen(""));
        expect("seen ne consomme pas le claim", !SpokenLedger.claim("12") && SpokenLedger.seen("12"));
        SpokenLedger.clear();
        for (int i = 0; i < SpokenLedger.MAX_IDS + 5; i++) {
            SpokenLedger.claim(String.valueOf(i));
        }
        expect("seen : faux après éviction (le plus ancien)", !SpokenLedger.seen("0"));
        expect("seen : vrai pour le plus récent", SpokenLedger.seen(String.valueOf(SpokenLedger.MAX_IDS + 4)));

        SpokenLedger.clear();
        SpokenLedger.noteServerLastId(40);
        SpokenLedger.claim("7");
        SpokenLedger.noteServerLastId(40);
        expect("même dernier id : registre conservé", !SpokenLedger.claim("7"));
        SpokenLedger.noteServerLastId(55);
        expect("id plus grand : registre conservé", !SpokenLedger.claim("7"));
        SpokenLedger.noteServerLastId(2);
        expect("serveur redémarré (id plus petit) : registre vidé", SpokenLedger.size() == 0 && SpokenLedger.claim("7"));

        // Répétition à l'appui long : la page, ralentie en arrière-plan, rapporte EN RETARD un last_id plus petit que celui
        // déjà rapporté par le service. Le registre doit rester intact : la consigne déjà dite ne se relit pas.
        SpokenLedger.clear();
        expect("rapport normal : pas de relecture demandée", !SpokenLedger.reportServerLastId(30));
        expect("consigne 31 dite par le service", SpokenLedger.claim("31"));
        expect("rapport du service plus récent : pas de relecture", !SpokenLedger.reportServerLastId(32));
        expect("rapport en retard de la page : relecture demandée", SpokenLedger.reportServerLastId(31));
        expect("rapport en retard : registre intact, consigne non relue", SpokenLedger.size() == 1 && !SpokenLedger.claim("31"));
        SpokenLedger.noteServerLastId(32);
        expect("relecture fraîche au même niveau : registre intact", !SpokenLedger.claim("31"));
        expect("le maximum ne baisse pas sur un rapport en retard", SpokenLedger.reportServerLastId(31)
                && !SpokenLedger.reportServerLastId(32));
        SpokenLedger.noteServerLastId(3);
        expect("relecture fraîche plus petite (vrai redémarrage) : registre vidé", SpokenLedger.size() == 0
                && SpokenLedger.claim("31"));
        expect("après redémarrage : les nouveaux rapports repartent de la valeur fraîche", !SpokenLedger.reportServerLastId(4));

        System.out.println(failures == 0 ? "SpokenLedgerCheck OK" : "SpokenLedgerCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
