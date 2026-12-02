package app.jarvis.pocket;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Banc PC (java pur) de {@link ServerLauncherCore} : un seul démarrage, garde 3 sorties en 10 min, mode, marqueur de sortie. */
public final class ServerLauncherCheck {
    private static int failures;
    private static final long MIN = 60_000L;

    public static void main(String[] args) throws Exception {
        singleFlight();
        guard();
        modes();
        decisions();
        handoff();
        System.out.println(failures == 0 ? "ServerLauncherCheck OK" : "ServerLauncherCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void singleFlight() throws Exception {
        ServerLauncherCore core = new ServerLauncherCore();
        AtomicInteger starts = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        Thread[] t = new Thread[5];
        for (int i = 0; i < t.length; i++) {
            t[i] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                if (core.requestStart()) {
                    starts.incrementAndGet();
                }
            });
            t[i].start();
        }
        go.countDown();
        for (Thread x : t) {
            x.join();
        }
        expect("5 appels simultanés = 1 démarrage", starts.get() == 1);
        expect("état : démarrage en cours", core.state() == ServerLauncherCore.State.STARTING);
        core.markUp();
        expect("déjà lancé : pas de 2e démarrage", !core.requestStart() && core.state() == ServerLauncherCore.State.UP);
        core.markDown();
        expect("après arrêt : nouveau démarrage permis", core.requestStart());
    }

    private static void guard() {
        ServerLauncherCore g = new ServerLauncherCore();
        expect("sortie 1 : comptée", g.onExit(0, false) == ServerLauncherCore.Verdict.COUNTED);
        expect("sortie 2 : comptée", g.onExit(MIN, false) == ServerLauncherCore.Verdict.COUNTED);
        expect("sortie 3 en 10 min : coupe-circuit", g.onExit(2 * MIN, false) == ServerLauncherCore.Verdict.TRIPPED);

        ServerLauncherCore slow = new ServerLauncherCore();
        slow.onExit(0, false);
        slow.onExit(5 * MIN, false);
        expect("3e sortie après la fenêtre de la 1re : comptée seulement",
                slow.onExit(10 * MIN + 1, false) == ServerLauncherCore.Verdict.COUNTED);

        ServerLauncherCore busy = new ServerLauncherCore();
        for (int i = 0; i < 5; i++) {
            expect("port tenu par un autre (" + i + ") : ignoré", busy.onExit(i, true) == ServerLauncherCore.Verdict.IGNORED);
        }
        expect("port tenu : rien n'est compté", busy.onExit(10, false) == ServerLauncherCore.Verdict.COUNTED);

        ServerLauncherCore asked = new ServerLauncherCore();
        asked.expectStop();
        expect("arrêt demandé : ignoré", asked.onExit(0, false) == ServerLauncherCore.Verdict.IGNORED);
        expect("l'arrêt demandé ne sert qu'une fois", asked.onExit(1, false) == ServerLauncherCore.Verdict.COUNTED);
        asked.expectStop();
        asked.clearStop();
        expect("arrêt effacé : compté", asked.onExit(2, false) == ServerLauncherCore.Verdict.COUNTED);

        ServerLauncherCore back = new ServerLauncherCore();
        back.onExit(0, false);
        back.onExit(1, false);
        back.onExit(2, false);
        back.reset();
        expect("après remise à zéro : repart de 0", back.onExit(3, false) == ServerLauncherCore.Verdict.COUNTED);
    }

    private static void modes() {
        expect("installation neuve : intégré", ServerLauncherCore.defaultMode(false).equals("app"));
        expect("Termux déjà appairé : termux", ServerLauncherCore.defaultMode(true).equals("termux"));
        expect("mode absent : termux", ServerLauncherCore.parseMode(null).equals("termux"));
        expect("mode vide : termux", ServerLauncherCore.parseMode("").equals("termux"));
        expect("mode inconnu : termux", ServerLauncherCore.parseMode("App").equals("termux"));
        expect("mode app exact", ServerLauncherCore.parseMode("app").equals("app"));
        expect("mode termux", ServerLauncherCore.parseMode("termux").equals("termux"));
        expect("marqueur « occupe » : port tenu", ServerLauncherCore.exitBusy("occupe\n"));
        expect("marqueur « fin » : pas tenu", !ServerLauncherCore.exitBusy("fin"));
        expect("marqueur absent : pas tenu", !ServerLauncherCore.exitBusy(null));
        expect("fenêtre de démarrage : 25 s en termux", ServerLauncherCore.bootWindowMs("termux", 25_000L, 90_000L) == 25_000L);
        expect("fenêtre de démarrage : 90 s en app", ServerLauncherCore.bootWindowMs("app", 25_000L, 90_000L) == 90_000L);
        expect("libellé termux", ServerLauncherCore.label("termux").equals("Termux"));
        expect("libellé app", ServerLauncherCore.label("app").equals("intégré"));
    }

    private static void decisions() {
        ServerLauncherCore.Verdict none = ServerLauncherCore.Verdict.IGNORED;
        expect("sortie, port tenu : liaison abandonnée",
                ServerLauncherCore.actionAfterExit(true, none) == ServerLauncherCore.Action.ABANDON);
        expect("sortie, port tenu même à la 3e : abandonnée",
                ServerLauncherCore.actionAfterExit(true, ServerLauncherCore.Verdict.TRIPPED) == ServerLauncherCore.Action.ABANDON);
        expect("sortie comptée : liaison gardée",
                ServerLauncherCore.actionAfterExit(false, ServerLauncherCore.Verdict.COUNTED) == ServerLauncherCore.Action.KEEP);
        expect("sortie après arrêt voulu : liaison gardée (déjà rendue)",
                ServerLauncherCore.actionAfterExit(false, none) == ServerLauncherCore.Action.KEEP);
        expect("3e sortie en 10 min : retour Termux forcé",
                ServerLauncherCore.actionAfterExit(false, ServerLauncherCore.Verdict.TRIPPED) == ServerLauncherCore.Action.FORCE_TERMUX);
        // R1 : un port tenu abandonne la liaison, jamais de retour Termux automatique, quel que soit le verdict.
        boolean never = true;
        for (ServerLauncherCore.Verdict v : ServerLauncherCore.Verdict.values()) {
            never &= ServerLauncherCore.actionAfterExit(true, v) == ServerLauncherCore.Action.ABANDON;
        }
        expect("R1 : port tenu, tout verdict : abandon, jamais FORCE_TERMUX", never);
        ServerLauncherCore held = new ServerLauncherCore();
        ServerLauncherCore.Action last = ServerLauncherCore.Action.KEEP;
        for (int i = 0; i < 5; i++) {
            last = ServerLauncherCore.actionAfterExit(true, held.onExit(i, true));
        }
        expect("R1 : 5 sorties « occupe » de suite : toujours abandon, mode inchangé", last == ServerLauncherCore.Action.ABANDON
                && held.onExit(10, false) == ServerLauncherCore.Verdict.COUNTED);
        expect("R1 : le marqueur « occupe » ne force rien", ServerLauncherCore.exitBusy("occupe")
                && ServerLauncherCore.actionAfterExit(ServerLauncherCore.exitBusy("occupe"),
                        ServerLauncherCore.Verdict.COUNTED) == ServerLauncherCore.Action.ABANDON);
        String boot = "android.intent.action.BOOT_COMPLETED";
        String replaced = "android.intent.action.MY_PACKAGE_REPLACED";
        expect("démarrage du téléphone, termux : agit", ServerLauncherCore.bootActionApplies(boot, "termux"));
        expect("démarrage du téléphone, app : agit", ServerLauncherCore.bootActionApplies(boot, "app"));
        expect("mise à jour de l'APK, termux : ne fait rien", !ServerLauncherCore.bootActionApplies(replaced, "termux"));
        expect("mise à jour de l'APK, app : agit", ServerLauncherCore.bootActionApplies(replaced, "app"));
        expect("autre action : ne fait rien", !ServerLauncherCore.bootActionApplies("autre", "app")
                && !ServerLauncherCore.bootActionApplies(null, "app"));
        expect("libellé app, port tenu : le dit", ServerLauncherCore.label("app", true).contains("port tenu"));
        expect("libellé app, port libre : intégré", ServerLauncherCore.label("app", false).equals("intégré"));
        expect("libellé termux : port tenu sans effet", ServerLauncherCore.label("termux", true).equals("Termux"));
    }

    /** Test 29 bis (cahier passation § 9) : copie en cours, reprise, phrase datée de tout retour à Termux. */
    private static void handoff() {
        ServerLauncherCore.Route app = ServerLauncherCore.Route.LAUNCH_APP;
        ServerLauncherCore.Route termux = ServerLauncherCore.Route.LAUNCH_TERMUX;
        ServerLauncherCore.Route hold = ServerLauncherCore.Route.HOLD;
        ServerLauncherCore.Route resume = ServerLauncherCore.Route.RESUME;
        expect("termux, rien en cours : Termux lancé", ServerLauncherCore.route("termux", false, false) == termux);
        expect("ensure/restart, termux, copie levée : Termux PAS lancé", ServerLauncherCore.route("termux", true, false) == hold);
        expect("mode inconnu = termux : copie levée, rien lancé", ServerLauncherCore.route("autre", true, false) == hold);
        expect("mode app : serveur intégré, copie levée ou non",
                ServerLauncherCore.route("app", false, false) == app && ServerLauncherCore.route("app", true, false) == app);
        expect("copie complète en attente, mode termux : reprise d'abord", ServerLauncherCore.route("termux", false, true) == resume);
        expect("copie complète en attente, mode app : reprise d'abord", ServerLauncherCore.route("app", false, true) == resume);
        expect("reprise même copie levée (mon propre marqueur) : file d'attente de EXEC",
                ServerLauncherCore.route("termux", true, true) == resume);
        boolean never = true;
        for (String mode : new String[] {"termux", "app", null, ""}) {
            for (boolean pending : new boolean[] {false, true}) {
                never &= ServerLauncherCore.route(mode, true, pending) != termux;
            }
        }
        expect("copie levée : jamais LAUNCH_TERMUX, quel que soit le mode", never);
        expect("nettoyage errant / retour forcé / switchTo termux : refusés pendant la copie",
                !ServerLauncherCore.mayLaunchTermux(true) && ServerLauncherCore.mayLaunchTermux(false));
        expect("switchTo demandé pendant la copie : refusé", !ServerLauncherCore.switchAllowed(true)
                && ServerLauncherCore.switchAllowed(false));
        expect("message de refus court, sans point d'exclamation", HandoffPlan.REFUSED_BUSY.length() < 60
                && !HandoffPlan.REFUSED_BUSY.contains("!"));

        java.time.ZoneId utc = java.time.ZoneOffset.UTC;
        long day = java.time.Instant.parse("2026-12-01T10:30:00Z").toEpochMilli();
        String phrase = "Jarvis est revenu sur Termux, avec tes données du 01/12/2026.";
        expect("retour après passation (choisi ou forcé) : phrase datée", phrase.equals(HandoffPlan.returnNotice(day, utc)));
        expect("retour sans passation : aucune phrase (textes 1.73)", HandoffPlan.returnNotice(0, utc) == null);
        String base = "Relie Jarvis au téléphone, sur ce téléphone seulement. Serveur : Termux.";
        expect("notification du retour forcé : phrase ajoutée", ServerLauncherCore.withNotice(base,
                HandoffPlan.returnNotice(day, utc)).equals(base + " " + phrase));
        expect("notification sans passation : texte 1.73 octet pour octet", ServerLauncherCore.withNotice(base, null).equals(base)
                && ServerLauncherCore.withNotice(base, "").equals(base));
        expect("jour J en fuseau : date locale, pas UTC", HandoffPlan.returnNotice(
                java.time.Instant.parse("2026-12-01T23:30:00Z").toEpochMilli(), java.time.ZoneId.of("Europe/Paris"))
                .contains("02/12/2026"));
        // constat 5 : le serveur intégré abandonne (port tenu) juste après la passation et Termux tient la place
        long now = day + 5 * 60_000L;
        expect("abandon dans les 10 min, l'occupant dit « termux » : retour forcé", HandoffPlan.forceAfterAbandon(day, now, "termux"));
        expect("abandon après 10 min : rien", !HandoffPlan.forceAfterAbandon(day, day + 10 * 60_000L + 1, "termux")
                && HandoffPlan.forceAfterAbandon(day, day + 10 * 60_000L, "termux"));
        expect("l'occupant est un autre serveur (ou ne répond pas) : rien", !HandoffPlan.forceAfterAbandon(day, now, "app")
                && !HandoffPlan.forceAfterAbandon(day, now, null) && !HandoffPlan.forceAfterAbandon(day, now, ""));
        expect("aucune passation : rien (aucune préparation anticipée)", !HandoffPlan.forceAfterAbandon(0, now, "termux")
                && !HandoffPlan.forceAfterAbandon(day, day - 1, "termux"));
        // attente du port : le banc ne dort pas
        long[] clock = {0};
        int[] busyUntil = {3};
        boolean freed = HandoffPlan.waitFree(() -> busyUntil[0]-- > 0, 15_000, 250, () -> clock[0], ms -> clock[0] += ms);
        expect("attente du port : libéré au 4e contrôle, 750 ms", freed && clock[0] == 750);
        clock[0] = 0;
        boolean stuck = HandoffPlan.waitFree(() -> true, 15_000, 250, () -> clock[0], ms -> clock[0] += ms);
        expect("attente du port : tenu 15 s = échec à l'échéance", !stuck && clock[0] == 15_000);
        expect("attente du port : 15 s avant `.complet` ; la relance de Termux est surveillée par HandoffFlow (630 s, 3 lancements)",
                HandoffPlan.PORT_FREE_SUCCESS_MS == 15_000L && HandoffFlow.WATCH_TOTAL_MS == 630_000L && HandoffFlow.MAX_LAUNCHES == 3
                        && HandoffFlow.VERIFY_MS == 35_000L);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
