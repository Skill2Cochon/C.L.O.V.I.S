package app.clovis.pocket;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;

/**
 * Fil de la boucle d'écoute muette (1.36, lot 3b). Java pur. Possède {@link ListenLoop} : TOUT appel à la boucle (donc
 * tout appel au serveur, qui peut attendre 8 s) passe par ce fil, jamais par le fil du micro, qui ne fait que lire et
 * poser les blocs dans {@link ListenBlockQueue}. Les commandes (début, arrêt, abandon…) sont rangées par n'importe quel
 * fil et exécutées ici. Le fil ne vit que tant qu'il y a quelque chose à faire (séance, proposition, commande) : réglage
 * éteint = aucun fil. Le micro est ouvert quand la boucle veut de l'audio et fermé dès qu'elle n'en veut plus, quelle
 * que soit la fin (arrêt, abandon, erreur, service détruit). Journal : nombres, types et causes seulement.
 */
final class ListenWorker {
    static final long IDLE_WAIT_MS = 100L;
    static final int BLOCK_CAPACITY = 150;
    /** File de commandes bornée : au-delà, la plus ancienne est jetée (la page seule peut en poser en rafale). */
    static final int MAX_COMMANDS = 64;

    /** Une commande exécutée sur le fil de la boucle. */
    interface Cmd {
        void run(ListenLoop loop);
    }

    /** Micro : ouvert sur ordre de la boucle, il pose ses blocs dans {@code sink} (sans jamais attendre). */
    interface Mic {
        boolean open(boolean inCall, CallRoute.Output output, ListenBlockQueue sink);

        void close();
    }

    interface Hooks {
        /** L'écoute effective commence ou finit (Clovis se tait, la veille rend ou reprend le micro). */
        void listeningChanged(boolean listening);

        /** Le micro n'a pas pu s'ouvrir : séance abandonnée, rien n'a été gardé. */
        void micOpenFailed();

        void log(String line);

        /** Le fil s'arrête : plus rien à faire. */
        void idle();

        /** L'état de l'écoute vient de changer (nom d'état seulement) : la page doit le savoir (confirmation, refus). */
        default void stateChanged(String state) {
        }
    }

    private final ListenLoop loop;
    private final ListenBlockQueue blocks;
    private final Mic mic;
    private final ListenPorts.Env env;
    private final Hooks hooks;
    private final Executor runner;
    private final long idleWaitMs;
    private final ConcurrentLinkedQueue<Cmd> commands = new ConcurrentLinkedQueue<>();
    private final Object lock = new Object();
    private boolean running;
    private volatile boolean stopRequested;
    private volatile ListenView view = ListenView.IDLE;
    private volatile boolean micOpen;
    private final Object micLock = new Object();
    private boolean lastWants;
    private String lastState = ListenView.IDLE.state;

    ListenWorker(ListenLoop loop, ListenBlockQueue blocks, Mic mic, ListenPorts.Env env, Hooks hooks, Executor runner,
            long idleWaitMs) {
        this.loop = loop;
        this.blocks = blocks;
        this.mic = mic;
        this.env = env;
        this.hooks = hooks;
        this.runner = runner;
        this.idleWaitMs = idleWaitMs;
    }

    /** Range une commande et réveille le fil s'il dort. Appelable de n'importe quel fil. */
    void post(Cmd cmd) {
        synchronized (lock) {
            if (stopRequested) {
                return;
            }
            while (commands.size() >= MAX_COMMANDS) {
                commands.poll();
            }
            commands.add(cmd);
            if (!running) {
                running = true;
                runner.execute(this::body);
            }
        }
    }

    /**
     * Service détruit : le micro est rendu TOUT DE SUITE par l'appelant (sans attendre le fil de la boucle, qui peut être
     * bloqué jusqu'à 8 s dans une requête) ; la séance est ensuite abandonnée et le fil s'arrête.
     */
    void shutdown() {
        stopRequested = true;
        closeMic();
    }

    ListenView view() {
        return view;
    }

    boolean running() {
        synchronized (lock) {
            return running;
        }
    }

    void body() {
        while (true) {
            boolean more;
            try {
                more = cycle();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stopRequested = true;
                more = false;
            } catch (RuntimeException | LinkageError e) {
                hooks.log("écoute : erreur de boucle (" + e.getClass().getSimpleName() + ")");
                more = recover();
            }
            if (!more) {
                synchronized (lock) {
                    if (stopRequested || commands.isEmpty()) {
                        closeMic();
                        setWants(false);
                        view = ListenView.IDLE;
                        lastState = ListenView.IDLE.state;
                        running = false;
                        hooks.idle();
                        return;
                    }
                }
            }
        }
    }

    /** Un tour : commandes, micro, un bloc (ou un tick), photo de l'état. Vrai s'il reste quelque chose à faire. */
    boolean cycle() throws InterruptedException {
        for (Cmd c = commands.poll(); c != null; c = commands.poll()) {
            c.run(loop);
        }
        if (stopRequested) {
            closeMic();
            loop.abort();
            return false;
        }
        boolean wants = loop.wantsAudio();
        if (!wants) {
            closeMic();   // le micro est rendu AVANT que la veille puisse le reprendre
        }
        setWants(wants);
        if (wants && !micOpen && !openMic()) {
            loop.abort();
            hooks.micOpenFailed();
            setWants(false);
            return false;
        }
        if (stopRequested) {
            closeMic();   // arrêt du service pendant l'ouverture
            loop.abort();
            return false;
        }
        step(wants);
        view = ListenView.of(loop, env.nowMs());
        if (!view.state.equals(lastState)) {
            lastState = view.state;
            hooks.stateChanged(lastState);
        }
        return !commands.isEmpty() || micOpen || loop.busy() || waitingState();
    }

    private void step(boolean wants) throws InterruptedException {
        if (wants && micOpen) {
            short[] block = blocks.poll(Math.max(1L, idleWaitMs));
            if (block != null) {
                loop.step(block);
            } else {
                loop.tick();
            }
            return;
        }
        loop.tick();
        if (loop.busy() || waitingState()) {
            blocks.poll(Math.max(1L, idleWaitMs));
        }
    }

    private boolean waitingState() {
        ListenState.State s = loop.state();
        return s == ListenState.State.OFFERED || s == ListenState.State.CONFIRM;
    }

    private boolean openMic() {
        blocks.clear();
        boolean call = loop.state.call();
        CallRoute.Output output = env.output();     // lue une fois : c'est elle qui choisit le micro, pour toute la séance
        boolean ok;
        try {
            ok = mic.open(call, output, blocks);
        } catch (RuntimeException e) {
            hooks.log("écoute : ouverture du micro en erreur (" + e.getClass().getSimpleName() + ")");
            ok = false;
        }
        loop.trace.ouverture(call, output, ok ? ListenTrace.Mic.of(call, output) : ListenTrace.Mic.ECHEC);
        micOpen = ok;
        hooks.log(ok ? "écoute : micro ouvert" : "écoute : micro non ouvert");
        return ok;
    }

    private void closeMic() {
        synchronized (micLock) {
            if (!micOpen) {
                return;
            }
            micOpen = false;
        }
        try {
            mic.close();
        } catch (RuntimeException e) {
            hooks.log("écoute : fermeture du micro en erreur (" + e.getClass().getSimpleName() + ")");
        }
        blocks.clear();
        hooks.log("écoute : micro rendu");
    }

    private void setWants(boolean wants) {
        if (wants != lastWants) {
            lastWants = wants;
            hooks.listeningChanged(wants);
        }
    }

    /** Erreur imprévue dans un tour : la séance est abandonnée proprement, le micro rendu. */
    private boolean recover() {
        try {
            loop.abort();
        } catch (RuntimeException | LinkageError e) {
            hooks.log("écoute : abandon en erreur (" + e.getClass().getSimpleName() + ")");
        }
        closeMic();
        setWants(false);
        return !commands.isEmpty() && !stopRequested;
    }
}
