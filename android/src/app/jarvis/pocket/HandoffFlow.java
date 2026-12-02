package app.jarvis.pocket;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/**
 * Orchestration de la passation des données (java pur, aucune classe Android ; cahier notes internes
 * § 4.5 ; relecture B, constats 1 à 4 et 7). {@link HandoffImport} ne fait que brancher Android sur {@link Env}.
 * <p>
 * Copie : préférence durable « copie en cours » (commit AVANT l'open) → session → port libre (15 s) → {@code .complet} →
 * mise en place (renommages seuls) → jour J, mode intégré, démarrage → effacement du marqueur → préférence effacée.
 * Échec, quel qu'il soit : mode termux, drapeau baissé, relance SURVEILLÉE de Termux sur un fil à elle ({@link #watch}).
 * Mise en place impossible : deux essais, puis la copie est mise à l'écart ({@code .jarvis.passation-abandon-<date>}),
 * ou, si même cela échoue, la reprise est interdite par une préférence durable : Termux va revivre, la copie serait périmée.
 * Reprise après la mort de l'app ({@link #recover}) : copie complète en attente, ou préférence encore posée → reprise ou
 * surveillance ; sinon rien. Copie en attente et port non libre à la reprise (Termux a revécu) : copie périmée, mise à
 * l'écart, jamais promue ; reprise refusée en mode termux : surveillance. Invariant : sans aucun geste, l'état final est « intégré avec les données copiées, démarré »
 * ou « Termux relancé, mode termux, rien de promu » ; jamais muet, jamais un mélange. Le journal ne porte que des mots, des
 * nombres et des noms de classe d'exception.
 */
final class HandoffFlow {
    enum Probe { LIBRE, REPOND_200, OCCUPE }

    enum WatchEnd { UP, GAVE_UP, TIMEOUT, SUPERSEDED, MODE }

    /** Issue d'une reprise : rien à reprendre, mise en place faite, reportée (serveur intégré vivant), ou échec (Termux relancé). */
    enum Resumed { NOTHING, PLACED, REFUSED, FAILED }

    private enum Placed { OK, REFUSED, HELD, FAILED }

    static final long PORT_STEP_MS = 250L;
    /** 600 s de séance maximale du serveur gelé + 30 s. */
    static final long WATCH_TOTAL_MS = 630_000L;
    static final long WATCH_STEP_MS = 1_000L;
    /** Après un lancement de Termux : il doit répondre 200 dans ce délai (fenêtre de démarrage 25 s + 10 s), sinon on recommence. */
    static final long VERIFY_MS = 35_000L;
    static final int MAX_LAUNCHES = 3;

    /** Corps d'une surveillance ; reçoit « une autre surveillance ou copie m'a-t-elle remplacée ? ». */
    interface WatchBody {
        void run(BooleanSupplier superseded);
    }

    /** Tout ce qui touche Android, le disque réel, le réseau et le temps : injecté (le banc donne un monde simulé). */
    interface Env {
        HandoffStore store();

        /** Une session complète (ouverture, morceaux, `finish`, abandon éventuel). Ne marque rien. */
        HandoffSession.Result runSession();

        /** Drapeau en mémoire : bloque les autres lancements de Termux. */
        boolean active();

        void setActive(boolean on);

        /** Préférence durable « copie en cours ». */
        boolean running();

        /** Commit ; faux si l'écriture est refusée. */
        boolean setRunning(boolean on);

        /** Préférence durable qui interdit la reprise d'une copie complète. */
        boolean resumeBanned();

        void setResumeBanned(boolean on);

        /** Le port 8765 : libre (connexion refusée), répond 200 (Termux normal), ou occupé (gelé, 503, autre). */
        Probe probe();

        long elapsedMs();

        /** Heure murale (noms datés, jour J). */
        long wallMs();

        void sleep(long ms);

        /** Demande de lancement de Termux : null = partie, sinon le message d'erreur de TermuxLauncher. */
        String launchTermux();

        String mode();

        /** Mode par commit. */
        void setMode(String mode);

        /** Le processus {@code :serveur} vit-il ? */
        boolean serverAlive();

        /** L'arrête par le chemin existant (attente de 12 s au plus). */
        void stopServer();

        /** Jour J (écrit s'il manque, ou toujours si {@code overwriteDay}), mode intégré par commit, démarrage si {@code start}. */
        void enterApp(long dayMs, boolean overwriteDay, boolean start);

        /** Lignes de comptage du dossier d'arrivée (journal Android). */
        void counts(HandoffSession.Result result);

        /** Message à l'utilisateur hors de la fin de copie (erreur de relance, échec de reprise). */
        void message(String text);

        void log(String line);

        /** Lance {@code body} sur un fil à lui. Sans {@code force}, ne lance rien si une surveillance tourne déjà. */
        void spawnWatch(boolean force, WatchBody body);
    }

    private final Env env;

    HandoffFlow(Env env) {
        this.env = env;
    }

    // ------------------------------------------------------------------ la copie

    /** Toute la copie ; rend le message à montrer (null = rien à dire). Le drapeau est toujours baissé au retour. */
    String copy() {
        try {
            long t0 = env.elapsedMs();
            env.log("passation : début");
            if (!env.setRunning(true)) {   // sans trace durable, pas d'ouverture : une mort en route ne serait pas rattrapée
                env.log("passation : échec, raison drapeau durable");
                return HandoffPlan.FAILED;
            }
            HandoffSession.Result result = env.runSession();
            long copyMs = env.elapsedMs() - t0;
            if (!result.ok) {
                env.log("passation : échec, raison " + result.reason + ", " + result.files + " fichiers, " + copyMs + " ms");
                return failed();
            }
            env.log(HandoffPlan.summaryLine(result.files, result.bytes, result.ignored));
            env.counts(result);
            long w0 = env.elapsedMs();
            boolean free = HandoffPlan.waitFree(() -> env.probe() != Probe.LIBRE, HandoffPlan.PORT_FREE_SUCCESS_MS, PORT_STEP_MS,
                    env::elapsedMs, env::sleep);
            long portMs = env.elapsedMs() - w0;
            if (!free) {
                env.log("passation : échec, raison port, tenu après " + portMs + " ms");
                return failed();
            }
            if (!mark(result)) {
                env.log("passation : échec, raison marqueur");
                return failed();
            }
            long p0 = env.elapsedMs();
            if (placeCopy(false) != Placed.OK) {
                env.log("passation : échec, raison disque, copie mise à l'écart");
                abandonStage();
                toTermux();
                return HandoffPlan.PLACE_FAILED;
            }
            long placeMs = env.elapsedMs() - p0;
            env.enterApp(env.wallMs(), true, true);   // jour J, mode intégré (commit), démarrage
            finishMark();
            env.setRunning(false);
            env.log("passation : réussie, copie " + copyMs + " ms, port libre " + portMs + " ms, mise en place " + placeMs
                    + " ms, total " + (env.elapsedMs() - t0) + " ms");
            return HandoffPlan.afterCopyNote(result.google);
        } finally {
            env.setActive(false);   // tous les chemins
        }
    }

    /** Échec avant ou sans mise en place : Termux revient (surveillé) ; le message dit la vérité sur son état. */
    private String failed() {
        boolean answering = env.probe() == Probe.REPOND_200;   // jugé AVANT la surveillance : « Rien n'a changé » seulement si Termux répond
        toTermux();
        return answering ? HandoffPlan.FAILED : HandoffPlan.FAILED_SOON;
    }

    /** Mode termux, drapeau baissé (la surveillance ne gêne aucun lancement normal), surveillance lancée. */
    private void toTermux() {
        if (!ServerLauncherCore.MODE_TERMUX.equals(env.mode())) {
            env.setMode(ServerLauncherCore.MODE_TERMUX);
        }
        env.setActive(false);
        env.spawnWatch(true, this::watch);
    }

    /** Pose `.complet` APRÈS le port libre. Faux (et marqueur mis à l'écart s'il a pu être posé) si impossible. */
    private boolean mark(HandoffSession.Result result) {
        HandoffStore store = env.store();
        if (env.resumeBanned()) {
            env.setResumeBanned(false);   // une copie neuve, vérifiée : l'ancien interdit ne la vise plus
        }
        try {
            if (store.markComplete(result.manifest)) {
                return true;
            }
        } catch (IOException e) {
            env.log("passation : marqueur impossible (" + e.getClass().getSimpleName() + ")");
        }
        if (store.resumePending()) {
            abandonStage();   // le marqueur a pu être posé avant l'erreur : rien ne doit le reprendre
        }
        return false;
    }

    /**
     * Mise en place : le serveur intégré vivant est arrêté d'abord (chemin existant) ; à la reprise ({@code resuming}), le
     * port doit être libre (sinon Termux a revécu : la copie est périmée, HELD) ; deux essais (chaque étape relit l'état du
     * disque). Un marqueur déjà passé dans `.jarvis` compte comme fait.
     */
    private Placed placeCopy(boolean resuming) {
        HandoffStore store = env.store();
        if (env.serverAlive()) {
            env.stopServer();
            if (env.serverAlive()) {
                env.log("mise en place : serveur intégré encore vivant");
                return Placed.REFUSED;
            }
        }
        if (resuming && env.probe() != Probe.LIBRE) {
            return Placed.HELD;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return store.place(env.wallMs()) || store.leftoverMark() ? Placed.OK : Placed.FAILED;
            } catch (IOException e) {
                env.log("passation : mise en place impossible (" + e.getClass().getSimpleName() + ")");
            }
        }
        return Placed.FAILED;
    }

    /** La copie complète est mise à l'écart ; si même cela échoue, la reprise est interdite (préférence durable). */
    private void abandonStage() {
        try {
            env.store().abandon(env.wallMs());
        } catch (IOException e) {
            env.setResumeBanned(true);
            env.log("passation : copie non mise à l'écart (" + e.getClass().getSimpleName() + "), reprise interdite");
        }
    }

    private void finishMark() {
        try {
            env.store().finishMark();
        } catch (IOException e) {
            env.log("passation : marqueur non effacé (" + e.getClass().getSimpleName() + ")");   // la reprise le finira
        }
    }

    // ------------------------------------------------------------------ reprise après coupure

    /**
     * Reprise : copie complète en attente = mise en place puis mode intégré (démarrage si {@code start}) ; sinon un
     * `.complet` resté dans `.jarvis` : s'il y a encore la préférence « copie en cours », on finit (jour J, mode intégré),
     * sinon on l'efface seul. Jamais tant que le serveur intégré vit (il est arrêté d'abord, par le chemin existant).
     */
    Resumed resume(boolean start) {
        HandoffStore store = env.store();
        if (env.active()) {
            return Resumed.REFUSED;
        }
        if (store.resumePending()) {
            if (env.resumeBanned()) {
                env.log("reprise : interdite");
            } else {
                Placed placed = placeCopy(true);
                if (placed == Placed.REFUSED) {
                    return Resumed.REFUSED;
                }
                if (placed == Placed.HELD) {   // Termux a revécu depuis : copie périmée, jamais promue (jour J intact)
                    env.log("reprise : port tenu, copie périmée mise à l'écart");
                    abandonStage();
                    toTermux();
                    return Resumed.FAILED;
                }
                if (placed == Placed.FAILED) {
                    env.log("reprise : échec, copie mise à l'écart");
                    abandonStage();
                    toTermux();
                    env.message(HandoffPlan.PLACE_FAILED);
                    return Resumed.FAILED;
                }
                return entered(start);
            }
        }
        if (store.leftoverMark()) {
            if (env.running()) {
                return entered(start);
            }
            finishMark();
        }
        return Resumed.NOTHING;
    }

    private Resumed entered(boolean start) {
        env.enterApp(env.wallMs(), false, start);
        finishMark();
        env.setRunning(false);
        env.log("reprise : copie complète mise en place");
        return Resumed.PLACED;
    }

    /**
     * Ce que fait `ensure` quand il y a quelque chose à rattraper. Vrai = tout est pris en charge (reprise, reprise reportée,
     * ou surveillance) : l'appelant ne lance rien d'autre. Faux = rien à rattraper : la suite normale.
     */
    boolean recover(boolean start) {
        Resumed resumed = resume(start);
        if (resumed == Resumed.REFUSED && !env.active() && ServerLauncherCore.MODE_TERMUX.equals(env.mode())) {
            env.spawnWatch(false, this::watch);   // reprise reportée : Termux ne reste pas non lancé
        }
        if (resumed != Resumed.NOTHING) {
            return true;
        }
        if (!env.running()) {
            return false;
        }
        if (!ServerLauncherCore.MODE_TERMUX.equals(env.mode())) {   // copie réussie, seule l'étiquette est restée
            env.setRunning(false);
            return false;
        }
        env.spawnWatch(false, this::watch);
        return true;
    }

    // ------------------------------------------------------------------ relance surveillée de Termux

    /**
     * Jusqu'à 630 s : port libre = lancer Termux ; il répond 200 = fini. Après un lancement : 200 sous 20 s, sinon on
     * recommence (3 lancements au plus). Termux qui tient le port sans répondre (gelé, 503) : on attend qu'il lâche. Arrêtée
     * si une copie démarre, si le mode n'est plus termux ou si une autre surveillance la remplace. La préférence « copie en
     * cours » est effacée à la fin (sauf remplacement et sauf exception : la reprise suivante la rattrape).
     */
    WatchEnd watch(BooleanSupplier superseded) {
        WatchEnd end = null;
        try {
            end = loop(superseded);
            env.log("surveillance de Termux : fin " + word(end));
            return end;
        } finally {
            if (end != null && end != WatchEnd.SUPERSEDED) {
                env.setRunning(false);
            }
        }
    }

    private static String word(WatchEnd end) {
        switch (end) {
            case UP:
                return "up";
            case GAVE_UP:
                return "gave_up";
            case TIMEOUT:
                return "timeout";
            case SUPERSEDED:
                return "superseded";
            default:
                return "mode";
        }
    }

    private WatchEnd loop(BooleanSupplier superseded) {
        long deadline = env.elapsedMs() + WATCH_TOTAL_MS;
        int launches = 0;
        boolean reported = false;
        while (env.elapsedMs() < deadline) {
            if (superseded.getAsBoolean() || env.active()) {
                return WatchEnd.SUPERSEDED;
            }
            if (!ServerLauncherCore.MODE_TERMUX.equals(env.mode())) {
                return WatchEnd.MODE;
            }
            Probe probe = env.probe();
            if (probe == Probe.REPOND_200) {
                return WatchEnd.UP;
            }
            if (probe == Probe.OCCUPE) {
                env.sleep(WATCH_STEP_MS);
                continue;
            }
            if (launches >= MAX_LAUNCHES) {
                return WatchEnd.GAVE_UP;
            }
            launches++;
            String error = env.launchTermux();
            env.log("surveillance de Termux : lancement " + launches + (error == null ? " demandé" : " impossible"));
            if (error != null && !reported) {
                reported = true;
                env.message(error);
            }
            long limit = env.elapsedMs() + VERIFY_MS;
            while (env.elapsedMs() < limit) {
                env.sleep(WATCH_STEP_MS / 2);
                if (env.probe() == Probe.REPOND_200) {
                    return WatchEnd.UP;
                }
            }
        }
        return WatchEnd.TIMEOUT;
    }
}
