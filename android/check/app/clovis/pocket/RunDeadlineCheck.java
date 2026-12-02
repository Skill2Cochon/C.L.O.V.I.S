package app.clovis.pocket;

/**
 * Banc d'essai PC (hors APK) de {@link RunDeadline} : délai glissant d'une exécution sans interface (décision 1 de 1.15).
 * Horloge factice. usage : RunDeadlineCheck
 */
public final class RunDeadlineCheck {
    private static final long MIN = 60000;
    private static final long IDLE = 3 * MIN;
    private static final long MAX = 30 * MIN;
    private static int failures;

    public static void main(String[] args) {
        sliding();
        types();
        constants();
        activity();
        queueAware();
        System.out.println(failures == 0 ? "RunDeadlineCheck OK" : "RunDeadlineCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean expired(long start, long last, long now) {
        return RunDeadline.expired(start, last, now, IDLE, MAX);
    }

    private static void sliding() {
        expect("au départ : pas expiré", !expired(1000, 0, 1000));
        expect("juste avant 3 min sans événement : pas expiré", !expired(1000, 0, 1000 + IDLE - 1));
        expect("3 min sans aucun événement : expiré", expired(1000, 0, 1000 + IDLE));
        expect("un événement à 2 min repousse : à 4 min pas expiré", !expired(0, 2 * MIN, 4 * MIN));
        expect("... expiré 3 min après cet événement", expired(0, 2 * MIN, 5 * MIN));
        // Demande longue : un événement toutes les 2 min pendant 20 min ne s'arrête jamais.
        boolean everExpired = false;
        long last = 0;
        for (long t = 0; t <= 20 * MIN; t += MIN) {
            if (t > 0 && t % (2 * MIN) == 0) {
                last = t;
            }
            everExpired |= expired(0, last, t);
        }
        expect("20 min d'activité régulière : jamais expiré", !everExpired);
        expect("garde absolu : à 30 min, même avec un événement à l'instant", expired(0, MAX, MAX));
        expect("garde absolu : à 29 min avec activité, pas encore", !expired(0, 29 * MIN, 29 * MIN));
        expect("événement antérieur au départ ignoré", expired(10 * MIN, 1 * MIN, 10 * MIN + IDLE));
    }

    private static void types() {
        for (String type : new String[] {"step", "reply", "confirm", "error", "auto"}) {
            expect("« " + type + " » repousse le délai", RunDeadline.extendsRun(type));
        }
        expect("« notification » ne repousse pas", !RunDeadline.extendsRun("notification"));
        expect("« idle », « user », null ne repoussent pas", !RunDeadline.extendsRun("idle") && !RunDeadline.extendsRun("user")
                && !RunDeadline.extendsRun(null));
    }

    private static void constants() {
        expect("délai glissant 3 min, garde 30 min", Config.HEADLESS_RUN_MS == IDLE && Config.HEADLESS_RUN_MAX_MS == MAX);
        expect("surcharge à constantes de Config", RunDeadline.expired(0, 0, IDLE) && !RunDeadline.expired(0, 0, IDLE - 1));
    }

    private static void activity() {
        expect("aucun événement : 0", RunDeadline.Activity.last(7) == 0);
        RunDeadline.Activity.touch(7, 1234);
        expect("touch puis last", RunDeadline.Activity.last(7) == 1234);
        RunDeadline.Activity.touch(8, 99);
        RunDeadline.Activity.forget(7);
        expect("forget n'efface que ce run", RunDeadline.Activity.last(7) == 0 && RunDeadline.Activity.last(8) == 99);
    }

    private static void queueAware() {
        expect("idle, serveur libre, file vide : fin", RunDeadline.finished(true, false, 0));
        expect("idle d'une autre demande, serveur encore occupé : on continue", !RunDeadline.finished(true, true, 0));
        expect("idle, demandes encore en file : on continue", !RunDeadline.finished(true, false, 2));
        expect("pas d'idle : on continue", !RunDeadline.finished(false, false, 0));
        expect("carte de ce run en attente : le suivi est tenu", RunDeadline.holdsRun(true, true));
        expect("carte d'un autre (pas montrée ici) : non tenu", !RunDeadline.holdsRun(true, false));
        expect("plus de carte en attente : non tenu", !RunDeadline.holdsRun(false, true));
    }
}
