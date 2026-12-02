package app.jarvis.pocket;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Banc PC (java pur, n° 28 du cahier notes internes § 9) de {@link HandoffFlow}, l'orchestration de la
 * passation : succès ; chaque échec (session, port tenu, relance impossible, marqueur, mise en place coupée, copie qui ne peut
 * même pas être mise à l'écart) ; reprise ; surveillance de Termux ; et l'appli TUÉE à CHAQUE étape (exception non rattrapée
 * à chaque geste, puis nouveau départ avec les mêmes préférences et le même disque). Invariant, sans aucun geste : l'état
 * final est « intégré avec les données copiées, démarré » (A) ou « Termux relancé, mode termux, rien de promu » (B), jamais
 * muet, jamais un mélange ; le drapeau est toujours baissé. Monde simulé : {@link HandoffWorld}. Données factices.
 */
public final class HandoffImportCheck {
    private static int failures;
    private static int cases;
    private static final String COPIED_MEMORY = "{\"a\": [1, 2, 3]}";

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("handoff-import-check");
        try {
            success(base.resolve("ok"));
            sessionFailures(base.resolve("session"));
            heldPort(base.resolve("held"));
            watch(base.resolve("watch"));
            placement(base.resolve("place"));
            recovery(base.resolve("recovery"));
            termuxBack(base.resolve("back"));
            HandoffSweep.kills(base.resolve("kills"));
        } finally {
            HandoffKit.rmrf(base);
        }
        System.out.println(failures == 0 ? "HandoffImportCheck OK (" + cases + " cas)" : "HandoffImportCheck : " + failures + " échec(s) sur " + cases);
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ aides

    static HandoffWorld world(Path dir) throws IOException {
        HandoffKit.rmrf(dir);
        return new HandoffWorld(dir);
    }

    /** Ce que fait HandoffImport.run : le drapeau est levé AVANT, puis la copie sur EXEC. */
    static String copy(HandoffWorld w) {
        w.active = true;
        return new HandoffFlow(w).copy();
    }

    private static boolean order(HandoffWorld w, String... names) {
        int at = -1;
        for (String n : names) {
            int i = w.events.indexOf(n);
            if (i <= at) {
                return false;
            }
            at = i;
        }
        return true;
    }

    private static boolean essaiKept(HandoffWorld w) throws IOException {
        try (DirectoryStream<Path> s = Files.newDirectoryStream(w.home, ".jarvis.essai-*")) {
            for (Path p : s) {
                return HandoffKit.read(p.resolve("memory.json")).equals(HandoffKit.OLD);
            }
        }
        return false;
    }

    private static boolean markerAnywhere(HandoffWorld w) {
        return w.exists(".jarvis.passation/.complet") || w.exists(".jarvis/.complet");
    }

    /** « A » intégré avec les données copiées, démarré ; « B » Termux relancé, rien de promu ; sinon « ?... ». */
    static String state(HandoffWorld w) throws IOException {
        boolean banned = Boolean.TRUE.equals(w.prefs.get("banned"));
        if (w.active) {
            return "?drapeau";
        }
        if (w.prefs.containsKey("running")) {
            return "?preference";
        }
        if (w.exists(".jarvis/.complet")) {
            return "?marqueur-vivant";
        }
        if ("app".equals(w.prefs.get("mode"))) {
            boolean copied = w.exists(".jarvis/memory.json") && w.read(".jarvis/memory.json").equals(COPIED_MEMORY)
                    && w.exists(".jarvis/config.json") && w.read(".jarvis/config.json").contains("phone_backend");
            return copied && w.started && w.prefs.containsKey("day") && !w.exists(".jarvis.passation") && essaiKept(w) ? "A" : "?mixte-app";
        }
        boolean intact = !w.exists(".jarvis") || w.read(".jarvis/memory.json").equals(HandoffKit.OLD);
        boolean markerOk = banned || !markerAnywhere(w);
        boolean up = w.state() == HandoffFlow.Probe.REPOND_200;
        return intact && markerOk && up && !w.prefs.containsKey("day") && !w.started ? "B" : "?mixte-termux" + (up ? "" : "-muet");
    }

    // ------------------------------------------------------------------ succès

    private static void success(Path dir) throws Exception {
        HandoffWorld w = world(dir);
        String message = copy(w);
        expect("succès : aucun message, état A (intégré, données copiées, démarré)", message == null && "A".equals(state(w)));
        expect("succès : ordre du cahier : finish 200, port libre, `.complet`, mise en place, mode intégré, effacement du marqueur",
                order(w, "finish", "libre", "marker", "place", "enter", "unmark", "unrun"));
        expect("succès : Termux jamais relancé, aucune surveillance, drapeau baissé, préférence effacée", w.launches == 0
                && w.activeAtSpawn.isEmpty() && !w.active && !w.prefs.containsKey("running"));
        expect("succès : jour J posé, mode intégré, un seul démarrage", w.prefs.containsKey("day") && w.enters == 1 && w.started);
        HandoffWorld g = world(dir.resolveSibling("ok2"));
        g.sessionFault = "";
        copy(g);
        expect("succès : sans le moindre échec, aucune ligne de journal ne porte un nom de fichier",
                g.logs.stream().noneMatch(l -> l.contains("memory") || l.contains("config.json") || l.contains(".jarvis")));
    }

    // ------------------------------------------------------------------ échecs de la session

    private static void sessionFailures(Path dir) throws Exception {
        HandoffWorld w = world(dir.resolve("open"));
        w.sessionFault = "open:io";
        String message = copy(w);
        expect("échec avant l'open (réseau) : Termux répond encore : « Rien n'a changé »", HandoffPlan.FAILED.equals(message)
                && "B".equals(state(w)) && w.launches == 0);
        expect("échec : drapeau baissé AVANT la surveillance, mode termux, surveillance lancée une fois", w.activeAtSpawn.equals(java.util.List.of(false))
                && "termux".equals(w.mode()) && !w.active);
        HandoffWorld a = world(dir.resolve("abort"));
        a.sessionFault = "chunk:io";
        a.sessionFaultAt = 2;
        String m2 = copy(a);
        expect("échec après l'open : abandon, Termux arrêté : « Jarvis revient dans un instant »", HandoffPlan.FAILED_SOON.equals(m2));
        expect("échec après l'open : Termux relancé par la surveillance (1 lancement), état B, rien de promu", a.launches == 1
                && "B".equals(state(a)) && !a.exists(".jarvis.passation/.complet"));
        HandoffWorld f = world(dir.resolve("finish"));
        f.sessionFault = "finish:status";
        copy(f);
        expect("finish refusé (409) : état B, Termux relancé, aucun marqueur", "B".equals(state(f)) && f.launches == 1 && !markerAnywhere(f));
        HandoffWorld p = world(dir.resolve("pref"));
        p.sessionFault = "open:status";
        copy(p);
        expect("la préférence durable est posée avant l'open et effacée à la fin de la surveillance", p.prefs.get("running") == null
                && p.logs.stream().anyMatch(l -> l.contains("surveillance de Termux : fin up")));
    }

    // ------------------------------------------------------------------ port tenu

    private static void heldPort(Path dir) throws Exception {
        HandoffWorld w = world(dir);
        w.freezeMs = 60_000;   // le serveur Termux gelé tient le port bien après les 15 s
        long t0 = w.t[0];
        String message = copy(w);
        expect("port tenu : échec « port », aucun `.complet` posé (le marqueur n'est posé que port libre)", !w.events.contains("marker")
                && !markerAnywhere(w) && HandoffPlan.FAILED_SOON.equals(message));
        expect("port tenu : la surveillance attend la fin du gel (60 s) puis relance Termux UNE fois, état B", w.launches == 1
                && "B".equals(state(w)) && w.t[0] - t0 >= 60_000);
        expect("port tenu : le dossier d'arrivée est gardé (rien d'effacé), aucune promotion", w.exists(".jarvis.passation/memory.json")
                && !w.prefs.containsKey("day"));
    }

    // ------------------------------------------------------------------ surveillance de Termux

    private static HandoffFlow.WatchEnd watchOf(HandoffWorld w) {
        HandoffFlow.WatchEnd[] end = new HandoffFlow.WatchEnd[1];
        w.prefs.put("running", true);
        new HandoffFlow(w).watch(() -> false);
        w.logs.stream().filter(l -> l.startsWith("surveillance de Termux : fin ")).forEach(l -> end[0] = HandoffFlow.WatchEnd.valueOf(
                l.substring("surveillance de Termux : fin ".length()).toUpperCase(java.util.Locale.ROOT)));
        return end[0];
    }

    private static void down(HandoffWorld w) {
        w.termuxUp = false;
        w.frozenUntil = -1;
    }

    private static void watch(Path dir) throws Exception {
        HandoffWorld w = world(dir.resolve("a"));
        down(w);
        w.ignoreLaunches = 2;
        expect("surveillance : 2 lancements sans effet, le 3e réussit : fini (UP), 3 lancements", watchOf(w) == HandoffFlow.WatchEnd.UP && w.launches == 3
                && !w.prefs.containsKey("running"));
        HandoffWorld b = world(dir.resolve("b"));
        down(b);
        b.ignoreLaunches = 9;
        expect("surveillance : jamais plus de 3 lancements, puis renonce (GAVE_UP), préférence effacée", watchOf(b) == HandoffFlow.WatchEnd.GAVE_UP
                && b.launches == 3 && !b.prefs.containsKey("running"));
        HandoffWorld c = world(dir.resolve("c"));
        down(c);
        c.launchError = "Autorisation Termux refusée : test.";
        expect("relance impossible : le message de TermuxLauncher est montré (une fois), 3 essais au plus", watchOf(c) == HandoffFlow.WatchEnd.GAVE_UP
                && c.messages.equals(java.util.List.of("Autorisation Termux refusée : test.")) && c.launches == 3);
        HandoffWorld d = world(dir.resolve("d"));
        down(d);
        d.heldUntil = Long.MAX_VALUE;   // un occupant qui ne lâche jamais
        long t0 = d.t[0];
        expect("occupant qui ne lâche pas : 630 s puis fin (TIMEOUT), aucun lancement inutile", watchOf(d) == HandoffFlow.WatchEnd.TIMEOUT
                && d.launches == 0 && d.t[0] - t0 >= 630_000 && d.t[0] - t0 < 640_000 && !d.prefs.containsKey("running"));
        HandoffWorld e = world(dir.resolve("e"));
        down(e);
        e.hookAt = e.t[0] + 5_000;
        e.heldUntil = Long.MAX_VALUE;
        e.hook = () -> e.active = true;   // une nouvelle copie démarre pendant la surveillance
        expect("copie démarrée pendant la surveillance : elle s'efface (SUPERSEDED), la préférence reste", watchOf(e) == HandoffFlow.WatchEnd.SUPERSEDED
                && e.prefs.containsKey("running") && e.launches == 0);
        HandoffWorld f = world(dir.resolve("f"));
        down(f);
        f.prefs.put("mode", "app");
        expect("mode intégré entre-temps : la surveillance s'arrête sans lancer Termux (MODE)", watchOf(f) == HandoffFlow.WatchEnd.MODE
                && f.launches == 0);
        HandoffWorld k = world(dir.resolve("slow"));
        down(k);
        k.bootMs = 30_000;   // Termux lent : jusqu'à 25 s avant d'écouter (Config.BOOT_WINDOW_MS)
        expect("Termux lent (30 s pour répondre) : UN seul lancement, jamais de second pendant son démarrage",
                watchOf(k) == HandoffFlow.WatchEnd.UP && k.launches == 1 && HandoffFlow.VERIFY_MS >= 35_000L);
        HandoffWorld g = world(dir.resolve("g"));
        expect("Termux répond déjà : fini tout de suite, aucun lancement", watchOf(g) == HandoffFlow.WatchEnd.UP && g.launches == 0);
        HandoffWorld h = world(dir.resolve("h"));
        h.sessionFault = "chunk:io";
        h.sessionFaultAt = 2;
        h.launchError = "Termux est introuvable.";
        String message = copy(h);
        expect("copie échouée, relance impossible : le message d'erreur de Termux est montré en plus du message d'échec",
                HandoffPlan.FAILED_SOON.equals(message) && h.messages.contains("Termux est introuvable."));
    }

    // ------------------------------------------------------------------ mise en place coupée

    private static void placement(Path dir) throws Exception {
        HandoffWorld t = world(dir.resolve("transient"));
        int[] left = {1};
        t.fsFault = op -> op.equals("rename .jarvis.passation .jarvis") && left[0]-- > 0;
        expect("mise en place : un échec, `resume` retenté tout de suite : réussit (état A)", copy(t) == null && "A".equals(state(t))
                && t.events.stream().filter("place-try"::equals).count() == 2);
        HandoffWorld w = world(dir.resolve("persistent"));
        w.fsFault = op -> op.equals("rename .jarvis.passation .jarvis");
        String message = copy(w);
        expect("mise en place impossible : message honnête, Jarvis reste sur Termux", HandoffPlan.PLACE_FAILED.equals(message)
                && "termux".equals(w.mode()));
        expect("mise en place impossible : deux essais, copie mise à l'écart (.jarvis.passation-abandon-*), plus de marqueur à reprendre",
                w.events.stream().filter("place-try"::equals).count() == 2 && !w.exists(".jarvis.passation")
                && !w.store().resumePending() && abandonKept(w));
        expect("mise en place impossible : Termux relancé par la surveillance, rien de promu (état B), pas d'interdit", "B".equals(state(w))
                && w.launches == 1 && !w.prefs.containsKey("banned"));
        expect("mise en place impossible : `.jarvis` d'essai remis en place par cette tentative (aucun .jarvis.essai-* ne reste)",
                w.exists(".jarvis/memory.json") && w.read(".jarvis/memory.json").equals(HandoffKit.OLD) && !essaiKept(w));
        expect("mise en place impossible : « La copie n'a pas pu être mise en place. Jarvis reste sur Termux. »",
                "La copie n'a pas pu être mise en place. Jarvis reste sur Termux.".equals(HandoffPlan.PLACE_FAILED));
        HandoffWorld x = world(dir.resolve("noabandon"));
        x.fsFault = op -> op.equals("rename .jarvis.passation .jarvis") || op.startsWith("rename .jarvis.passation .jarvis.passation-abandon");
        String m3 = copy(x);
        expect("copie non mise à l'écart non plus : reprise INTERDITE par une préférence durable, Termux relancé (B)",
                HandoffPlan.PLACE_FAILED.equals(m3) && Boolean.TRUE.equals(x.prefs.get("banned")) && "B".equals(state(x)));
        x.restart();
        expect("interdit : rien n'est repris au départ suivant (le marqueur reste, personne ne le met en place)", !x.wanted()
                && !new HandoffFlow(x).recover(true) && x.read(".jarvis/memory.json").equals(HandoffKit.OLD) && x.enters == 0);
        HandoffWorld m = world(dir.resolve("mark"));
        m.fsFault = op -> op.equals("create600 .complet");
        String m4 = copy(m);
        expect("marqueur impossible à poser : échec, Termux relancé, rien de promu", HandoffPlan.FAILED_SOON.equals(m4)
                && "B".equals(state(m)) && m.launches == 1 && !markerAnywhere(m));
        HandoffWorld n = world(dir.resolve("mark2"));
        n.fsFault = op -> op.equals("syncDir .jarvis.passation") && n.exists(".jarvis.passation/.complet");
        copy(n);
        expect("marqueur posé puis erreur : il est mis de côté avec le dossier (effacement impossible évité), état B", "B".equals(state(n))
                && !markerAnywhere(n) && abandonKept(n));
        HandoffWorld s = world(dir.resolve("serveur"));
        s.serverAlive = true;
        expect("serveur intégré vivant à la mise en place : arrêté d'abord (chemin existant), puis mise en place", copy(s) == null
                && s.stops == 1 && "A".equals(state(s)));
        HandoffWorld u = world(dir.resolve("stuck"));
        u.serverAlive = true;
        u.stuckServer = true;
        expect("serveur intégré impossible à arrêter : jamais de mise en place sous un serveur vivant (état B)", HandoffPlan.PLACE_FAILED.equals(copy(u))
                && u.enters == 0 && "B".equals(state(u)));
    }

    private static boolean abandonKept(HandoffWorld w) throws IOException {
        try (DirectoryStream<Path> s = Files.newDirectoryStream(w.home, ".jarvis.passation-abandon-*")) {
            for (Path p : s) {
                return Files.exists(p.resolve("memory.json"));
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ reprise

    private static void recovery(Path dir) throws Exception {
        HandoffWorld w = world(dir.resolve("a"));
        copyStageComplete(w);
        w.termuxUp = false;
        expect("reprise : copie complète en attente (mode termux) : mise en place, mode intégré, démarré (A)", new HandoffFlow(w).recover(true)
                && "A".equals(state(w)) && w.launches == 0);
        HandoffWorld b = world(dir.resolve("b"));
        copyStageComplete(b);
        b.prefs.put("running", true);
        b.store().place(b.wallMs());   // coupure entre le renommage et l'effacement : `.complet` resté dans `.jarvis`
        b.termuxUp = false;
        expect("`.jarvis/.complet` + préférence posée : fini (jour J, mode intégré, marqueur effacé)", new HandoffFlow(b).recover(true)
                && "A".equals(state(b)));
        HandoffWorld c = world(dir.resolve("c"));
        copyStageComplete(c);
        c.store().place(c.wallMs());
        expect("`.jarvis/.complet` sans la préférence : le marqueur seul est effacé, le mode ne change pas", !new HandoffFlow(c).recover(true)
                && !c.exists(".jarvis/.complet") && "termux".equals(c.mode()) && c.enters == 0);
        HandoffWorld d = world(dir.resolve("d"));
        d.prefs.put("running", true);
        d.prefs.put("mode", "app");
        expect("préférence restée en mode intégré : effacée, la suite normale (ensure lance le serveur intégré)", !new HandoffFlow(d).recover(true)
                && !d.prefs.containsKey("running") && d.launches == 0);
        HandoffWorld e = world(dir.resolve("e"));
        e.prefs.put("running", true);
        down(e);
        expect("préférence posée, Termux arrêté, mode termux : surveillance, Termux relancé, préférence effacée", new HandoffFlow(e).recover(true)
                && e.launches == 1 && "B".equals(state(e)));
        HandoffWorld f = world(dir.resolve("f"));
        int before = f.events.size();
        expect("rien à rattraper : faux, aucun geste (coût nul)", !f.wanted() && !new HandoffFlow(f).recover(true) && f.events.size() == before
                && f.launches == 0 && f.enters == 0);
        HandoffWorld g = world(dir.resolve("g"));
        copyStageComplete(g);
        g.termuxUp = false;   // Termux n'a pas revécu : la copie en attente reste valable
        g.serverAlive = true;
        g.stuckServer = true;
        expect("reprise refusée tant que le serveur intégré vit (il est arrêté d'abord) : rien n'est renommé", new HandoffFlow(g).resume(true)
                == HandoffFlow.Resumed.REFUSED && g.exists(".jarvis.passation/.complet") && g.stops == 1 && g.enters == 0);
        g.stuckServer = false;
        expect("reprise : le serveur s'arrête, la mise en place se fait", new HandoffFlow(g).resume(true) == HandoffFlow.Resumed.PLACED
                && "A".equals(state(g)));
        HandoffWorld h = world(dir.resolve("h"));
        copyStageComplete(h);
        h.active = true;
        expect("copie en cours (drapeau levé) : la reprise ne touche à rien", new HandoffFlow(h).resume(true) == HandoffFlow.Resumed.REFUSED
                && h.exists(".jarvis.passation/.complet"));
    }

    /** F2 : Termux revit entre la mort et la reprise : la copie en attente est périmée, mise à l'écart, rien n'est promu. */
    private static void termuxBack(Path dir) throws Exception {
        HandoffWorld w = world(dir.resolve("up"));
        copyStageComplete(w);   // Termux répond (200)
        expect("reprise, Termux répond au moment de la reprise : copie mise à l'écart, mode termux, pas de jour J, rien promu (B)",
                new HandoffFlow(w).recover(true) && "B".equals(state(w)) && abandonKept(w) && !w.store().resumePending()
                        && w.enters == 0 && !w.prefs.containsKey("day") && "termux".equals(w.mode()) && w.launches == 0);
        w.restart();
        expect("reprise, Termux répond : au départ suivant plus rien à reprendre", !w.wanted() && !new HandoffFlow(w).recover(true));
        HandoffWorld h = world(dir.resolve("held"));
        copyStageComplete(h);
        h.termuxUp = false;
        h.frozenUntil = h.t[0] + 20_000;   // un occupant tient le port (gelé), puis le lâche
        expect("reprise, port occupé : copie mise à l'écart, mode termux gardé, rien promu ; Termux relancé quand le port se libère (B)",
                new HandoffFlow(h).recover(true) && "B".equals(state(h)) && abandonKept(h) && h.enters == 0 && h.launches == 1
                        && !h.prefs.containsKey("day"));
        HandoffWorld b = world(dir.resolve("banned"));
        copyStageComplete(b);
        b.fsFault = op -> op.startsWith("rename .jarvis.passation .jarvis.passation-abandon");
        new HandoffFlow(b).recover(true);
        expect("reprise, Termux répond, mise à l'écart impossible : reprise interdite par la préférence durable, rien promu",
                Boolean.TRUE.equals(b.prefs.get("banned")) && b.enters == 0 && !b.prefs.containsKey("day"));
        // F6 : reprise refusée (serveur intégré impossible à arrêter) en mode termux : Termux est relancé quand même
        HandoffWorld g = world(dir.resolve("refused"));
        copyStageComplete(g);
        down(g);
        g.serverAlive = true;
        g.stuckServer = true;
        expect("reprise refusée (:serveur bloqué) en mode termux : surveillance, Termux relancé (pas muet), rien renommé",
                new HandoffFlow(g).recover(true) && g.launches == 1 && g.state() == HandoffFlow.Probe.REPOND_200
                        && g.exists(".jarvis.passation/.complet") && g.enters == 0);
    }

    /** Un dossier d'arrivée complet, marqueur posé, comme après une copie réussie et une mort juste avant la mise en place. */
    private static void copyStageComplete(HandoffWorld w) throws Exception {
        w.sessionFault = "";
        HandoffSession.Result r = w.runSession();
        w.events.clear();
        if (!r.ok || !w.store().markComplete(r.manifest)) {
            throw new IllegalStateException("préparation du banc");
        }
        w.termuxUp = true;
        w.frozenUntil = -1;
    }

    static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        cases++;
        System.out.printf("%-110s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
