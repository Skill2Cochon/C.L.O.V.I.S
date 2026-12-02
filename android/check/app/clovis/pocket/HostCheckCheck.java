package app.clovis.pocket;

/** Banc PC (java pur) de {@link HostCheck} : table de décision du bon serveur (cahier R2, R3 ; relecture 02, constats 1, 2, 4), sans aucune requête. */
public final class HostCheckCheck {
    private static int failures;
    private static final HostCheck.Decision WAIT = HostCheck.Decision.WAIT;
    private static final HostCheck.Decision PAGE = HostCheck.Decision.PAGE;
    private static final HostCheck.Decision OTHER = HostCheck.Decision.OTHER_SERVER;
    private static final HostCheck.Decision RESTART = HostCheck.Decision.RESTART;
    private static final HostCheck.Decision REFUSED = HostCheck.Decision.KEY_REFUSED;
    private static final HostCheck.Decision LEGACY = HostCheck.Decision.LEGACY;
    private static final HostCheck.Decision STRAY = HostCheck.Decision.STOP_STRAY;

    public static void main(String[] args) {
        query();
        app();
        termux();
        headless();
        foreignUnauthorized();
        strayProcess();
        headlessControl();
        exhaustive();
        System.out.println(failures == 0 ? "HostCheckCheck OK" : "HostCheckCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void query() {
        expect("requête : app, processus vivant, port libre", HostCheck.shouldQuery("app", true, false));
        expect("requête : app, processus absent : non", !HostCheck.shouldQuery("app", false, false));
        expect("requête : app, port tenu : non", !HostCheck.shouldQuery("app", true, true));
        expect("requête : app, absent et port tenu : non", !HostCheck.shouldQuery("app", false, true));
        expect("requête : termux, jamais (inchangé)", !HostCheck.shouldQuery("termux", true, false)
                && !HostCheck.shouldQuery("termux", false, false));
        expect("requête : mode inconnu = termux", !HostCheck.shouldQuery(null, true, false));
    }

    private static void app() {
        expect("app : 200 + host app : page", HostCheck.decide("app", true, false, 200, "app", false) == PAGE);
        expect("app : 200 + host app, relance déjà faite : page", HostCheck.decide("app", true, false, 200, "app", true) == PAGE);
        expect("app : 200 + host termux : autre serveur", HostCheck.decide("app", true, false, 200, "termux", false) == OTHER);
        expect("app : 200 + host absent : autre serveur", HostCheck.decide("app", true, false, 200, null, false) == OTHER);
        expect("app : 200 + host « App » (casse) : autre serveur", HostCheck.decide("app", true, false, 200, "App", false) == OTHER);
        expect("app : port tenu : autre serveur, sans requête", HostCheck.decide("app", true, true, 0, null, false) == OTHER);
        expect("app : port tenu, processus absent : autre serveur", HostCheck.decide("app", false, true, 0, null, false) == OTHER);
        expect("app : port tenu l'emporte sur un 200 app", HostCheck.decide("app", true, true, 200, "app", false) == OTHER);
        expect("app : 401 host app, 1re fois : relance", HostCheck.decide("app", true, false, 401, "app", false) == RESTART);
        expect("app : 401 host app encore après la relance : clé non reconnue", HostCheck.decide("app", true, false, 401, "app", true) == REFUSED);
        expect("app : rien ne répond : attente", HostCheck.decide("app", true, false, 0, null, false) == WAIT);
        expect("app : processus absent : attente", HostCheck.decide("app", false, false, 0, null, false) == WAIT);
        expect("app : processus absent, un 200 d'ailleurs ignoré", HostCheck.decide("app", false, false, 200, "app", false) == WAIT);
        expect("app : processus absent, un 401 ignoré (pas de relance)", HostCheck.decide("app", false, false, 401, "app", false) == WAIT);
        expect("app : 500 : attente", HostCheck.decide("app", true, false, 500, null, false) == WAIT);
        expect("app : 404 : attente", HostCheck.decide("app", true, false, 404, "app", false) == WAIT);
    }

    private static void termux() {
        expect("termux : processus :serveur vivant : arrêt demandé, sans requête", HostCheck.decide("termux", true, false, 0, null, false) == STRAY);
        expect("termux : processus vivant, même avec un 200 : aucun serveur accepté", HostCheck.decide("termux", true, false, 200, "app", false) == STRAY);
        expect("termux : processus vivant, port tenu : même décision", HostCheck.decide("termux", true, true, 0, null, false) == STRAY);
        expect("termux : processus absent : comportement d'aujourd'hui", HostCheck.decide("termux", false, false, 0, null, false) == LEGACY);
        expect("termux : processus absent, port tenu : inchangé", HostCheck.decide("termux", false, true, 200, "termux", true) == LEGACY);
        expect("mode inconnu : traité comme termux", HostCheck.decide(null, true, false, 200, "app", false) == STRAY
                && HostCheck.decide("", false, false, 0, null, false) == LEGACY);
    }

    private static void headless() {
        expect("sans tête : app, processus vivant, port libre : prêt", HostCheck.headlessReady("app", true, false));
        expect("sans tête : app, port tenu : pas prêt", !HostCheck.headlessReady("app", true, true));
        expect("sans tête : app, processus absent : pas prêt", !HostCheck.headlessReady("app", false, false));
        expect("sans tête : termux : toujours « prêt » (inchangé)", HostCheck.headlessReady("termux", false, true)
                && HostCheck.headlessReady("termux", true, false));
    }

    /** Constat 1 : un 401 n'est « le nôtre » que s'il porte host = app ; celui de Termux (ou d'une ancienne version) ne relance rien. */
    private static void foreignUnauthorized() {
        expect("401 de Termux (host termux) : attente, jamais de relance", HostCheck.decide("app", true, false, 401, "termux", false) == WAIT);
        expect("401 de Termux après une relance : toujours attente, jamais « clé »", HostCheck.decide("app", true, false, 401, "termux", true) == WAIT);
        expect("401 sans host (ancien serveur) : attente", HostCheck.decide("app", true, false, 401, null, false) == WAIT
                && HostCheck.decide("app", true, false, 401, null, true) == WAIT);
        expect("401 host vide : attente", HostCheck.decide("app", true, false, 401, "", false) == WAIT);
        expect("401 host « App » (casse) : attente", HostCheck.decide("app", true, false, 401, "App", true) == WAIT);
        expect("401 host app : relance puis clé non reconnue", HostCheck.decide("app", true, false, 401, "app", false) == RESTART
                && HostCheck.decide("app", true, false, 401, "app", true) == REFUSED);
        expect("401 de Termux, port tenu ensuite : autre serveur", HostCheck.decide("app", true, true, 401, "termux", false) == OTHER);
        // Scénario du constat : Termux répond 401 pendant les 15 s de Python, puis Python sort (port tenu).
        boolean ok = true;
        for (int turn = 0; turn < 5; turn++) {
            ok &= HostCheck.decide("app", true, false, 401, "termux", false) != RESTART;
        }
        ok &= HostCheck.decide("app", false, true, 0, null, false) == OTHER;
        expect("scénario : jamais de relance ni de message « clé » avant « autre serveur »", ok);
    }

    /** Constat 4 : en mode termux, un :serveur vivant fait demander son arrêt ; processus mort = comportement d'avant. */
    private static void strayProcess() {
        expect("termux, :serveur vivant : STOP_STRAY (jamais WAIT sans remède)", HostCheck.decide("termux", true, false, 0, null, false) == STRAY);
        expect("termux, :serveur mort : LEGACY", HostCheck.decide("termux", false, false, 0, null, false) == LEGACY);
        expect("app, :serveur vivant : jamais STOP_STRAY", HostCheck.decide("app", true, false, 0, null, false) != STRAY
                && HostCheck.decide("app", true, false, 200, "app", false) != STRAY);
        expect("l'arrêt n'est demandé qu'une fois par génération", HostCheck.mustStopStray(STRAY, false)
                && !HostCheck.mustStopStray(STRAY, true)
                && !HostCheck.mustStopStray(LEGACY, false) && !HostCheck.mustStopStray(WAIT, false));
    }

    /** Constat 2 : HeadlessRun en mode app (port tenu, requête de contrôle unique jusqu'à la première bonne réponse). */
    private static void headlessControl() {
        expect("sans tête : app + port tenu = échec net (pas de relance)", HostCheck.headlessBlocked("app", true));
        expect("sans tête : app, port libre : pas bloqué", !HostCheck.headlessBlocked("app", false));
        expect("sans tête : termux, port tenu : jamais bloqué (inchangé)", !HostCheck.headlessBlocked("termux", true));
        expect("sans tête : ensure redemandé si processus absent et port libre", HostCheck.headlessShouldEnsure("app", false, false));
        expect("sans tête : pas d'ensure tant que le port est tenu", !HostCheck.headlessShouldEnsure("app", false, true));
        expect("sans tête : pas d'ensure si le processus vit ou en mode termux", !HostCheck.headlessShouldEnsure("app", true, false)
                && !HostCheck.headlessShouldEnsure("termux", false, false));
        expect("contrôle : mode app, pas encore confirmé : requête due", HostCheck.headlessNeedsQuery("app", false));
        expect("contrôle : déjà confirmé pour cette commande : plus de requête", !HostCheck.headlessNeedsQuery("app", true));
        expect("contrôle : mode termux : jamais de requête", !HostCheck.headlessNeedsQuery("termux", false));
        expect("contrôle : 200 + host app : bonne réponse", HostCheck.headlessAnswerGood("app", true, false, 200, "app"));
        expect("contrôle : 200 + host termux (Termux répond) : mauvaise", !HostCheck.headlessAnswerGood("app", true, false, 200, "termux"));
        expect("contrôle : 401 (host app ou termux) : pas prêt", !HostCheck.headlessAnswerGood("app", true, false, 401, "app")
                && !HostCheck.headlessAnswerGood("app", true, false, 401, "termux"));
        expect("contrôle : rien ne répond : pas prêt", !HostCheck.headlessAnswerGood("app", true, false, 0, null));
        expect("contrôle : port tenu : jamais bonne", !HostCheck.headlessAnswerGood("app", true, true, 200, "app"));
        // Scénario B : dans la fenêtre de 15 s, processus vivant et port libre, mais c'est Termux qui répond.
        expect("scénario B : prêt « sans requête » mais Termux répond : pas prêt", HostCheck.headlessReady("app", true, false)
                && HostCheck.headlessNeedsQuery("app", false) && !HostCheck.headlessAnswerGood("app", true, false, 200, "termux"));
    }

    /** Toutes les combinaisons : une sortie toujours énumérée ; RESTART, KEY_REFUSED et PAGE seulement sous les bonnes conditions. */
    private static void exhaustive() {
        String[] modes = {"app", "termux", null};
        int[] statuses = {0, 200, 401, 403, 500};
        String[] hosts = {null, "app", "termux"};
        boolean ok = true;
        int n = 0;
        for (String m : modes) {
            for (boolean alive : new boolean[] {false, true}) {
                for (boolean held : new boolean[] {false, true}) {
                    for (int s : statuses) {
                        for (String h : hosts) {
                            for (boolean done : new boolean[] {false, true}) {
                                HostCheck.Decision d = HostCheck.decide(m, alive, held, s, h, done);
                                n++;
                                ok &= d != null;
                                boolean app = "app".equals(m);
                                if (d == RESTART || d == REFUSED || d == PAGE) {
                                    ok &= app && alive && !held;
                                }
                                if (d == RESTART) {
                                    ok &= s == 401 && !done && "app".equals(h);
                                }
                                if (d == REFUSED) {
                                    ok &= s == 401 && done && "app".equals(h);
                                }
                                if (d == PAGE) {
                                    ok &= s == 200 && "app".equals(h);
                                }
                                if (d == STRAY) {
                                    ok &= !app && alive;
                                }
                                if (!app) {
                                    ok &= d == (alive ? STRAY : LEGACY);
                                }
                            }
                        }
                    }
                }
            }
        }
        expect("table complète (" + n + " cas) : invariants tenus", ok);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
