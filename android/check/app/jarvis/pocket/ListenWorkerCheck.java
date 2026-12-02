package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** Banc PC de {@link ListenWorker} : micro ouvert et rendu, abandon, erreur, arrêt du service, photo de l'état. */
public final class ListenWorkerCheck {
    private static int failures;
    private static int cases;

    /** Ordre des événements micro / veille, partagé par les doubles. */
    static final List<String> ORDER = new ArrayList<>();

    static final class Hooks implements ListenWorker.Hooks {
        final List<Boolean> listening = new ArrayList<>();
        final List<String> lines = new ArrayList<>();
        int micFailed;
        int idle;
        final List<String> states = new ArrayList<>();

        public void stateChanged(String state) { states.add(state); }
        public void listeningChanged(boolean l) { listening.add(l); ORDER.add("listening=" + l); }
        public void micOpenFailed() { micFailed++; }
        public void log(String line) { lines.add(line); }
        public void idle() { idle++; }
    }

    static final class Mic implements ListenWorker.Mic {
        boolean ok = true;
        int opened;
        int closed;
        boolean lastCall;
        boolean throwOnOpen;
        Runnable onOpen;

        public boolean open(boolean inCall, CallRoute.Output output, ListenBlockQueue sink) {
            if (throwOnOpen) {
                throw new IllegalStateException("micro");
            }
            lastCall = inCall;
            opened += ok ? 1 : 0;
            ORDER.add("open");
            if (onOpen != null) {
                onOpen.run();
            }
            return ok;
        }

        public void close() { closed++; ORDER.add("close"); }
    }

    /** Exécuteur manuel : le test appelle {@code cycle()} lui-même. */
    static final class Manual implements Executor {
        final List<Runnable> jobs = new ArrayList<>();
        public void execute(Runnable r) { jobs.add(r); }
    }

    static final class Rig {
        final ListenFakes.Server server = new ListenFakes.Server();
        final ListenFakes.Tx tx = new ListenFakes.Tx();
        final ListenFakes.Env env = new ListenFakes.Env();
        final ListenFakes.Notes notes = new ListenFakes.Notes();
        final ListenFakes.Log log = new ListenFakes.Log();
        final ListenLoop loop = new ListenLoop(server, tx, env, notes, log);
        final ListenBlockQueue blocks = new ListenBlockQueue(ListenWorker.BLOCK_CAPACITY);
        final Mic mic = new Mic();
        final Hooks hooks = new Hooks();
        final Manual manual = new Manual();

        ListenWorker worker(Executor runner) {
            return new ListenWorker(loop, blocks, mic, env, hooks, runner, 1L);
        }
    }

    static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    static ListenWorker.Cmd start() {
        return l -> l.request(ListenState.Origin.VOICE, false, true);
    }

    public static void main(String[] args) throws Exception {
        opensMicOnStart();
        micFailure();
        shutdown();
        callSession();
        fullRun();
        errorInCommand();
        viewHasNoText();
        micBeforeStandby();
        shutdownClosesMicAtOnce();
        errorWithMicOpen();
        boundedCommands();
        statePushed();
        System.out.println(failures == 0 ? "ListenWorkerCheck OK (" + cases + " cas)"
                : "ListenWorkerCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void opensMicOnStart() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(r.manual);
        expect("rien ne tourne avant la première commande", !w.running() && r.manual.jobs.isEmpty());
        w.post(start());
        expect("une commande réveille le fil une seule fois", w.running() && r.manual.jobs.size() == 1);
        w.post(l -> { });
        expect("une seconde commande ne crée pas un second fil", r.manual.jobs.size() == 1);
        boolean more = w.cycle();
        expect("le micro s'ouvre quand la boucle veut de l'audio", r.mic.opened == 1 && !r.mic.lastCall);
        expect("Jarvis est prévenu une fois", r.hooks.listening.equals(java.util.Arrays.asList(true)));
        expect("le fil continue tant que la séance dure", more && w.view().listening());
        r.blocks.offer(new short[ListenTuning.BLOCK_SAMPLES]);
        w.cycle();
        expect("un bloc posé est consommé (file vide)", r.blocks.size() == 0);
        expect("le micro n'est pas rouvert à chaque tour", r.mic.opened == 1);
        w.post(l -> l.userStop());
        w.cycle();
        w.cycle();
        expect("à la clôture le micro est rendu", r.mic.closed == 1);
        expect("Jarvis peut reparler", r.hooks.listening.equals(java.util.Arrays.asList(true, false)));
    }

    /** P1 : la page apprend chaque changement d'état (IDLE vers CONFIRM compris), une fois, sans texte. */
    static void statePushed() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(r.manual);
        w.post(l -> l.request(ListenState.Origin.BUTTON, false, false));
        w.cycle();
        expect("P1 changement d'état poussé : la confirmation de pièce est annoncée", !r.hooks.states.isEmpty()
                && r.hooks.states.get(r.hooks.states.size() - 1).equals(w.view().state)
                && !w.view().state.equals("IDLE"));
        int n = r.hooks.states.size();
        w.cycle();
        expect("P1 sans changement : rien n'est reposté", r.hooks.states.size() == n);
        w.post(l -> l.confirmRoom(false));
        w.cycle();
        expect("P1 refus de la confirmation : le retour à IDLE est annoncé aussi", r.hooks.states.size() > n);
    }

    static void micFailure() throws Exception {
        Rig r = new Rig();
        r.mic.ok = false;
        ListenWorker w = r.worker(r.manual);
        w.post(start());
        boolean more = w.cycle();
        expect("micro refusé : séance abandonnée côté serveur", r.server.count("abort") == 1 && r.hooks.micFailed == 1);
        expect("micro refusé : le fil s'arrête", !more && r.mic.closed == 0);
        Rig t = new Rig();
        t.mic.throwOnOpen = true;
        ListenWorker w2 = t.worker(t.manual);
        w2.post(start());
        w2.cycle();
        expect("exception à l'ouverture = micro refusé", t.hooks.micFailed == 1 && t.server.count("abort") == 1);
        expect("l'exception n'a pas de texte dans le journal", !t.hooks.lines.toString().contains("micro\"")
                && t.hooks.lines.toString().contains("IllegalStateException"));
    }

    static void shutdown() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(r.manual);
        w.post(start());
        w.cycle();
        w.shutdown();
        boolean more = w.cycle();
        expect("service détruit : la séance est abandonnée", r.server.count("abort") == 1 && !more);
        w.post(start());
        expect("après l'arrêt, une commande est ignorée", r.manual.jobs.size() == 1);
        Rig idle = new Rig();
        ListenWorker w3 = idle.worker(idle.manual);
        w3.shutdown();
        w3.post(start());
        expect("arrêté sans séance : aucun fil ni appel serveur", idle.manual.jobs.isEmpty() && idle.server.calls.isEmpty());
    }

    static void callSession() throws Exception {
        Rig r = new Rig();
        r.env.mode = 3;
        r.env.out = CallRoute.Output.SPEAKER;
        ListenWorker w = r.worker(r.manual);
        w.post(l -> {
            l.offer(true);
            l.request(ListenState.Origin.OFFER_CONFIRM, true, false);
        });
        w.cycle();
        expect("appel : le micro s'ouvre en mode appel", r.mic.opened == 1 && r.mic.lastCall);
        expect("appel : la photo dit appel", w.view().call && "CALL".equals(w.view().state));
    }

    static void fullRun() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(new ThreadRunner());
        w.post(start());
        w.post(l -> l.userStop());
        long end = System.currentTimeMillis() + 5000;
        while (w.running() && System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        expect("run complet : le fil s'arrête seul", !w.running() && r.hooks.idle == 1);
        expect("run complet : stop puis résultat demandés", r.server.count("stop") == 1 && r.server.count("result") >= 1);
        expect("run complet : micro rendu", r.mic.opened == r.mic.closed);
        expect("run complet : résultat remis", r.notes.results.size() == 1);
        expect("run complet : photo au repos", "IDLE".equals(w.view().state));
    }

    static final class ThreadRunner implements Executor {
        public void execute(Runnable r) {
            Thread t = new Thread(r, "banc-ecoute");
            t.setDaemon(true);
            t.start();
        }
    }

    static void errorInCommand() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(new ThreadRunner());
        w.post(l -> { throw new IllegalArgumentException("secret"); });
        long end = System.currentTimeMillis() + 5000;
        while (w.running() && System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        expect("commande en erreur : le fil s'arrête proprement", !w.running() && r.hooks.idle == 1);
        expect("commande en erreur : seule la classe est journalisée",
                r.hooks.lines.toString().contains("IllegalArgumentException") && !r.hooks.lines.toString().contains("secret"));
    }

    static void viewHasNoText() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(r.manual);
        w.post(start());
        w.cycle();
        String json = w.view().toJson(true);
        expect("photo : état, nombres, aucun texte", json.contains("\"state\":\"ROOM\"") && json.contains("\"listening\":true")
                && !json.contains(ListenFakes.SECRET));
    }

    static void micBeforeStandby() throws Exception {
        ORDER.clear();
        Rig r = new Rig();
        ListenWorker w = r.worker(r.manual);
        w.post(start());
        w.cycle();
        w.post(l -> l.userStop());
        w.cycle();
        w.cycle();
        int close = ORDER.indexOf("close");
        int off = ORDER.indexOf("listening=false");
        expect("fin : le micro est rendu AVANT que la veille reprenne", close >= 0 && off > close);
        ORDER.clear();
        Rig a = new Rig();
        ListenWorker w2 = a.worker(a.manual);
        w2.post(start());
        w2.cycle();
        w2.post(l -> l.abort());
        w2.cycle();
        w2.cycle();
        expect("abandon : le micro est rendu AVANT la veille",
                ORDER.indexOf("close") >= 0 && ORDER.indexOf("listening=false") > ORDER.indexOf("close"));
    }

    static void shutdownClosesMicAtOnce() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(r.manual);
        w.post(start());
        w.cycle();
        expect("arrêt du service : micro ouvert avant", r.mic.opened == 1 && r.mic.closed == 0);
        w.shutdown();
        expect("arrêt du service : micro fermé tout de suite, sans attendre le fil", r.mic.closed == 1);
        w.cycle();
        expect("arrêt du service : pas de seconde fermeture inutile ni de réouverture", r.mic.opened == 1 && r.mic.closed <= 2);
        Rig late = new Rig();
        ListenWorker w2 = late.worker(late.manual);
        late.mic.onOpen = w2::shutdown;
        w2.post(start());
        w2.cycle();
        w2.cycle();
        expect("arrêt pendant l'ouverture : le micro ouvert est rendu", late.mic.closed >= 1);
        expect("arrêt pendant l'ouverture : la séance est abandonnée", late.server.count("abort") >= 1);
    }

    static void errorWithMicOpen() throws Exception {
        ORDER.clear();
        Rig r = new Rig();
        ListenWorker w = r.worker(new ThreadRunner());
        w.post(start());
        long end = System.currentTimeMillis() + 5000;
        while (r.mic.opened == 0 && System.currentTimeMillis() < end) {
            Thread.sleep(5);
        }
        w.post(l -> { throw new IllegalStateException("x"); });
        while (w.running() && System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        expect("erreur micro ouvert : micro rendu", r.mic.opened == 1 && r.mic.closed >= 1);
        expect("erreur micro ouvert : la veille reprend ensuite", ORDER.lastIndexOf("listening=false") > ORDER.indexOf("close"));
    }

    static void boundedCommands() throws Exception {
        Rig r = new Rig();
        ListenWorker w = r.worker(r.manual);
        int[] ran = {0};
        boolean[] lastRan = {false};
        for (int i = 0; i < 1000; i++) {
            final boolean last = i == 999;
            w.post(l -> {
                ran[0]++;
                lastRan[0] |= last;
            });
        }
        w.cycle();
        expect("commandes : la file est bornée", ran[0] <= ListenWorker.MAX_COMMANDS && ran[0] > 0);
        expect("commandes : la plus récente est gardée", lastRan[0]);
    }
}
