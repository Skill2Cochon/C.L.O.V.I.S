package app.clovis.pocket;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;

/**
 * Pilote de l'écoute muette (1.36, lot 3b) : possède le micro ({@link ListenMic}), le client serveur
 * ({@link ListenHttp}), la boucle ({@link ListenLoop}) et son fil ({@link ListenWorker}) ; les appels (pastille, rond,
 * contour) sont dans {@link ListenCalls}. Créé par {@link ClovisCore} (1.48, lot A : il tourne mot d'éveil coupé).
 * RIEN ne tourne tant que {@code mute_listen} est éteint : pas de fil, pas de micro, aucune route {@code /api/listen/*}
 * (les réglages se lisent d'abord sur {@code /api/settings}). Les requêtes serveur passent par le fil de la boucle ou
 * par le fil d'E/S, jamais par le fil du micro. Journal : nombres, types et causes seulement.
 */
final class ListenDriver implements ListenEnv.Source, ListenMic.Standby, ListenCalls.Driver {
    private static final String TAG = "ClovisListen";
    private static final long FIRST_READ_RETRY_MS = 15_000L;
    private static final int FIRST_READ_RETRIES = 20;
    private static final int IO_QUEUE = 32;
    /** Un retour de décision qui ne revient jamais : après ce délai, on dit ce qui est déjà revenu (1.69). */
    static final long AUTO_FLUSH_MS = 8_000L;
    static final String MSG_DISABLED = AppLocale.t(R.string.listen_disabled);
    static final String MSG_MIC = AppLocale.t(R.string.listen_mic_busy);

    /** Ce que le service offre à l'écoute (fil principal sauf mention). */
    interface Host {
        Context context();

        Handler main();

        boolean parakeetReady();

        ListenTranscriber.Engine parakeetEngine();

        Executor decoder();

        boolean serverBusy();

        /** Écoute effective commencée ou finie : la voix se tait, la veille rend ou reprend le micro. */
        void listeningChanged(boolean listening);

        /** Arrête la veille ; vrai si son fil est mort (le micro est libre). */
        boolean awaitStandbyStopped();

        void beep();

        /**
         * 1.42 : corps de {@code /api/settings} (statut 200 seulement), lu sur le fil d'E/S. L'hôte doit reposter sur le
         * fil principal avant de toucher à l'état. Vide par défaut : l'ancien comportement reste identique.
         */
        default void serverSettingsSeen(Map<String, Object> body) {
        }

        /** 1.42 : aucun mode d'écoute encore lu (cache vide) : une lecture ratée est retentée vite. Tout fil. */
        default boolean needsFirstRead() {
            return false;
        }

        /** 1.48 (L5) : une phrase fixe dite après une action d'office (fil quelconque ; l'hôte reposte). */
        default void sayAuto(String text) {
        }

        /** 1.48 (lot A) : le micro de l'écoute est rendu (fermeture ou échec d'ouverture). Tout fil. */
        default void micReleased() {
        }

        /** 1.48 (lot A) : bail du transcripteur pris ou rendu (appel, pièce). Tout fil. */
        default void wantStt(SttLeasePlan.Owner owner) {
        }

        default void releaseStt(SttLeasePlan.Owner owner) {
        }

        /** 1.48 (lot A) : le transcripteur est en chargement (lecture approximative depuis le fil de la boucle). */
        default boolean sttLoading() {
            return false;
        }
    }

    private final Host host;
    private final ListenHttp http;
    private final ListenNotifier notifier;
    private final ListenMic mic;
    private final ListenLoop loop;
    private final ListenWorker worker;
    private final ListenDecider decider;
    private final ListenCalls calls;
    private final ListenProbe probe;
    /** Fil d'E/S à file bornée : plein, le nouvel ordre est refusé (RejectedExecutionException, traitée par les appelants). */
    private final ExecutorService io = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(IO_QUEUE), r -> daemon(r, "clovis-listen-io"));
    private final Runnable refreshTask = this::refreshSettings;
    private volatile ListenSettings settings = ListenSettings.off();
    private volatile String lastMessage = "";
    private boolean lastEnabled;
    private boolean staleCleared;
    private volatile boolean shut;
    private volatile boolean retryPending;
    private volatile int retriesLeft = FIRST_READ_RETRIES;

    ListenDriver(Host host) {
        this.host = host;
        Context context = host.context();
        this.http = new ListenHttp(context);
        this.notifier = new ListenNotifier(context, ListenHub.results);
        this.decider = new ListenDecider(http, notifier, io);
        this.mic = new ListenMic(context, this);
        ListenEnv env = new ListenEnv(context, this);
        this.probe = new ListenProbe(context, host, env, notifier);
        ListenPorts.Notifier notes = new Notes();
        ListenTranscriber tx = new ListenTranscriber(host::parakeetEngine, host.decoder());
        this.loop = new ListenLoop(http, tx, env, notes, line -> Log.i(TAG, line));
        ListenTrace.init(context.getFilesDir());     // 1.46 : trace durable à part (files/trace/ecoute.log)
        this.loop.trace = ListenTrace.shared();
        this.loop.state = ListenState.off();
        this.worker = new ListenWorker(loop, new ListenBlockQueue(ListenWorker.BLOCK_CAPACITY), mic, env, new WorkerHooks(),
                r -> daemon(r, "clovis-listen").start(), ListenWorker.IDLE_WAIT_MS);
        this.calls = new ListenCalls(host.main(), context, this);
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    // ------------------------------------------------------------------ cycle de vie et réglages

    void start() {
        refreshSettings();   // lecture au démarrage ; ensuite seulement sur listenSettingsChanged (plus de relecture 5 min)
    }

    void shutdown() {
        shut = true;
        host.main().removeCallbacks(refreshTask);
        calls.shutdown();     // retire toutes les fenêtres d'appel sur le fil principal (et rend le bail CALL)
        roomStt(false);       // rend le bail ROOM s'il était tenu
        probe.shutdown();    // le micro d'abord (séance et mesure), la notification ensuite
        worker.shutdown();
        io.shutdown();
        notifier.listening(false);
        notifier.cancel(ListenNotifier.ID_OFFER);
        WakeBus.listening = false;
        if (ListenHub.driver == this) {
            ListenHub.driver = null;
        }
    }

    /** Relit les réglages (au démarrage et quand la page les change : plus de relecture périodique). Fil d'E/S. */
    @Override
    public void refreshSettings() {
        if (shut) {
            return;
        }
        try {
            io.execute(this::fetchSettings);
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "réglages : fil d'E/S arrêté");
        }
    }

    /** Cache du mode d'écoute vide et lecture ratée : un nouvel essai rapide (pas d'attente de 5 min), un seul à la fois. */
    private void retryFirstRead() {
        if (shut || retryPending || !host.needsFirstRead() || retriesLeft <= 0) {
            return;
        }
        retriesLeft--; // borné : au plus 20 essais (5 min), ensuite le premier essai échoué est définitif jusqu'au prochain changement de réglage
        retryPending = true;
        host.main().postDelayed(() -> {
            retryPending = false;
            refreshSettings();
        }, FIRST_READ_RETRY_MS);
    }

    private void fetchSettings() {
        ListenPorts.Reply view = http.settingsView();
        if (view.status != 200) {
            retryFirstRead();
            return;
        }
        host.serverSettingsSeen(view.body);   // 1.42 : mode d'écoute du micro, avant le test mute_listen
        if (!ListenSettings.enabledIn(view.body)) {
            apply(ListenSettings.off());
            return;
        }
        ListenPorts.Reply state = http.state();
        if (state.status == 200) {
            apply(ListenSettings.fromState(state.body));
        }
    }

    private synchronized void apply(ListenSettings fresh) {
        if (shut) {
            return;
        }
        settings = fresh;
        calls.update(fresh);
        calls.settingsApplied();
        if (!fresh.enabled) {   // réglage éteint : plus aucune notification de l'écoute ne reste affichée
            notifier.cancel(ListenNotifier.ID_OFFER);
            notifier.cancel(ListenNotifier.ID_MESSAGE);
        }
        if (fresh.enabled == lastEnabled) {
            return;
        }
        lastEnabled = fresh.enabled;
        Log.i(TAG, "réglages : écoute " + (fresh.enabled ? "allumée" : "éteinte") + ", " + fresh.apps.size() + " applis");
        if (fresh.enabled && !staleCleared) {
            staleCleared = true;
            try {
                io.execute(() -> http.abort());
            } catch (RejectedExecutionException e) {
                Log.w(TAG, "réglages : fil d'E/S arrêté");
            }
        }
        worker.post(l -> l.setEnabled(fresh.enabled));
    }

    @Override
    public ListenSettings settings() {
        return settings;
    }

    // ------------------------------------------------------------------ commandes (tout fil)

    /** Bouton « écouter » : dans la pièce il mène à la confirmation ; pendant un appel il est refusé. */
    void startFromButton() {
        if (!settings.enabled) {
            lastMessage = MSG_DISABLED;   // réglage éteint : aucune notification, la page lit la phrase dans l'état
            return;
        }
        roomStt(true);   // précharge Parakeet dès l'ouverture de la feuille de confirmation (bail ROOM)
        worker.post(l -> {
            if (!probeHoldsMic()) {
                l.request(ListenState.Origin.BUTTON, ListenRules.isCallMode(audioMode()), false);
            }
        });
    }

    /** Phrase « écoute la conversation » après « Hey Jarvis » : vrai si le pilote la prend. */
    boolean tryStartPhrase(String command) {
        if (!ListenPhrase.isStart(command)) {
            return false;
        }
        if (!settings.voiceStartAllowed()) {
            // 1.71 : la phrase est reconnue mais laissée au serveur ; la cause seule est journalisée, jamais le texte
            String cause = settings.enabled ? "laissee_voix_coupee" : "laissee_reglage_coupe";
            Log.i(TAG, "écoute : phrase de démarrage (voix, " + cause + ")");
            return false;
        }
        Log.i(TAG, "écoute : phrase de démarrage (voix, prise)");
        roomStt(true);
        worker.post(l -> {
            if (!probeHoldsMic()) {
                waitRoomSttReady();
                l.request(ListenState.Origin.VOICE, ListenRules.isCallMode(audioMode()), true);
            }
        });
        return true;
    }

    void confirmRoom(boolean yes) {
        if (yes) {
            roomStt(true);
            worker.post(l -> {
                waitRoomSttReady();
                l.confirmRoom(true);
            });
        } else {
            roomStt(false);
            worker.post(l -> l.confirmRoom(false));
        }
    }

    /** « J'ai prévenu, écouter » : seule entrée d'une écoute d'appel. */
    void confirmOffer() {
        if (!settings.enabled) {   // réglage éteint depuis la proposition : ni écoute ni notification
            lastMessage = MSG_DISABLED;
            return;
        }
        worker.post(l -> {
            if (!probeHoldsMic()) {
                l.request(ListenState.Origin.OFFER_CONFIRM, true, false);
            }
        });
    }

    /** Une mesure de micro (adb) tourne : un seul détenteur du micro. */
    private boolean probeHoldsMic() {
        if (probe.running()) {
            say(MSG_MIC);
            return true;
        }
        return false;
    }

    void declineOffer() {
        worker.post(l -> l.declineOffer());
    }

    void stop() {
        worker.post(l -> l.userStop());
    }

    void abort() {
        ListenHub.results.clear();
        ListenHub.grants.clear();
        roomStt(false);
        worker.post(l -> l.abort());
    }

    boolean probe(String source, String mic, int seconds) {
        return probe.start(source, mic, seconds, worker.running() || WakeBus.listening);
    }

    @Override
    public void offerCall() {
        worker.post(l -> {
            if (l.offer(true).accepted()) {
                notifier.offer();
            }
        });
    }

    @Override
    public void cancelOffer() {
        notifier.cancel(ListenNotifier.ID_OFFER);
    }

    @Override
    public void startCall(ListenState.Origin origin) {
        if (shut || !ListenCallStart.admit(origin, settings.enabled, settings.autoCall())) {
            ListenTrace.shared().refus(ListenTrace.Refus.ADMISSION, -1);   // 1.47 : origine non admise ou case décochée
            calls.started(CallPrompt.Start.REFUSED);
            return;
        }
        worker.post(l -> calls.started(startOrWait(l, origin)));
    }

    /** Début de l'attente du transcripteur au décroché (0 : aucune) ; fil de la boucle (remis à 0 à la fin de l'appel). */
    private volatile long sttWaitSince;
    /** Dernier essai de cette attente (0 : aucun) : un écart trop long ouvre une attente neuve. */
    private volatile long sttWaitLast;

    /**
     * 1.48 (lot A) : transcripteur encore en chargement au décroché (bail pris à la sonnerie) : nouvel essai par la
     * pastille (500 ms), 6 s au plus ; ensuite la boucle refuse pour la raison « modele », tracée comme avant.
     */
    private CallPrompt.Start startOrWait(ListenLoop l, ListenState.Origin origin) {
        long now = android.os.SystemClock.elapsedRealtime();
        boolean ready = host.parakeetReady();
        if (!ready) {
            host.wantStt(SttLeasePlan.Owner.CALL);   // sans effet si le bail est déjà pris
        }
        long waited = CallListenPolicy.waitedMs(sttWaitSince, sttWaitLast, now);
        if (waited == 0) {
            sttWaitSince = 0;   // aucune attente, ou une ancienne attente abandonnée (appel fini, pastille partie)
        }
        sttWaitLast = now;
        if (CallListenPolicy.startWait(ready, host.sttLoading(), waited) == CallListenPolicy.StartWait.WAIT) {
            if (sttWaitSince == 0) {
                sttWaitSince = now;
                Log.i(TAG, "appel : transcripteur en chargement, démarrage différé");
            }
            return CallPrompt.Start.RETRY;
        }
        sttWaitSince = 0;
        sttWaitLast = 0;
        return ListenCallStart.run(l, probe.running(), origin);
    }

    @Override
    public CallPrompt.Listen callListen() {
        return ListenCallStart.kind(worker.view());
    }

    @Override
    public int micSession() {
        return mic.sessionId();
    }

    private int audioMode() {
        AudioManager am = (AudioManager) host.context().getSystemService(Context.AUDIO_SERVICE);
        return am == null ? AudioManager.MODE_NORMAL : am.getMode();
    }

    private void say(String text) {
        lastMessage = text;
        notifier.message(text);
    }

    // ------------------------------------------------------------------ actions d'office (1.48, L5)

    /**
     * Chaque proposition marquée {@code auto} par le serveur (note, liste, rappel, agenda avec Google ; séance au
     * haut-parleur seulement) est décidée aussitôt avec {@code auto:true} et exécutée. Une fois TOUS les retours reçus
     * (refus compris), UNE seule phrase résume ce qui a été fait (types et nombres, 1.69). Aucun titre ni texte entendu
     * n'est dit ni journalisé. Le serveur ouvre 60 s d'annulation (bouton de la carte, ou « annule » : tout est défait).
     */
    private void autoRun(ListenWire.ResultView view) {
        if (view == null || shut) {
            return;
        }
        List<Integer> indexes = AutoActions.autoIndexes(view.proposals);
        if (indexes.isEmpty()) {
            return;
        }
        final AutoActions.Batch batch = new AutoActions.Batch(indexes.size());
        for (int position = 0; position < indexes.size(); position++) {
            final String session = view.session;
            final int rank = indexes.get(position);
            final int slot = position;
            final String kind = String.valueOf(view.proposals.get(rank).get("kind"));
            decider.decide(session, rank, true, true, outcome -> afterAuto(session, rank, kind, outcome, batch, slot));
        }
        armFlush(batch);
    }

    /**
     * Un retour perdu ne doit pas faire perdre l'annonce : 8 s de silence depuis le dernier retour reçu (ou depuis le
     * lancement s'il n'en est venu aucun), le résumé des retours reçus (une seule fois ; le lot est alors fermé, un retour
     * tardif n'est plus annoncé). Chaque retour réarme le délai ; un délai périmé ne fait rien ({@code flushIfIdle}).
     * Même Handler que les autres délais de ce fichier.
     */
    private void armFlush(AutoActions.Batch batch) {
        final int seen = batch.epoch();
        host.main().postDelayed(() -> announce(batch.flushIfIdle(seen), true), AUTO_FLUSH_MS);
    }

    /** Dit UNE phrase pour les retours rassemblés ({@code null} : lot déjà annoncé). Nombres seulement au journal. */
    private void announce(List<AutoActions.Outcome> all, boolean timedOut) {
        if (all == null) {
            return;
        }
        int made = 0;
        for (AutoActions.Outcome o : all) {
            made += o == null ? 0 : 1;
        }
        String phrase = shut ? null : AutoActions.summary(all);
        Log.i(TAG, "écoute : " + all.size() + " actions d'office" + (timedOut ? " reçues (délai)" : "") + ", " + made
                + " annoncées en une phrase" + (phrase == null ? " (rien dit)" : ""));
        if (phrase != null) {
            host.sayAuto(phrase);
        }
    }

    private void afterAuto(String session, int index, String kind, ListenDecider.Outcome outcome,
                           AutoActions.Batch batch, int slot) {
        AutoActions.Outcome done = null;
        if (!outcome.ok) {
            Log.i(TAG, "écoute : action d'office refusée (rang " + (index + 1) + ")");
        } else if (outcome.action != null) {
            ListenHub.grants.take(session, index);
            String cause = ListenActions.run(host.context(), outcome.action);
            done = cause == null ? AutoActions.outcomeFor(outcome.action) : null;
            String line = AutoActions.lineFor(done);   // minuteur ou alarme lancés par l'app : la ligne du fil, sans indice
            if (line != null && !shut) {
                OwnLine.post(host.context(), OwnLine.LISTEN_AUTO, line);
            }
        } else if (outcome.notice.isEmpty()) {   // « Délai déjà passé » : rien n'a été fait, rien n'est compté
            done = AutoActions.outcomeForKind(kind);
        }
        List<AutoActions.Outcome> all = batch.add(slot, done);
        announce(all, false);
        if (all == null) {
            armFlush(batch);   // le délai repart de ce retour
        }
    }

    // ------------------------------------------------------------------ résultat et décisions

    String stateJson() {
        Map<String, Object> m = worker.view().toMap(settings.enabled);
        m.put("start", settings.start);
        m.put("beep", settings.beep);
        m.put("auto", settings.auto);
        m.put("apps", new ArrayList<Object>(settings.apps));
        m.put("message", lastMessage);
        m.put("result", ListenHub.results.has());
        return BridgeJson.write(m);
    }

    void decide(String session, int index, boolean accepted, ListenDecider.Callback cb) {
        decider.decide(session, index, accepted, cb);
    }

    void ignore(String session, int index) {
        decider.ignore(session, index);
    }

    void ignoreAll(String session) {
        decider.ignoreAll(session);
    }

    // ------------------------------------------------------------------ ListenEnv.Source, ListenMic.Standby

    @Override
    public boolean parakeetReady() {
        return host.parakeetReady();
    }

    @Override
    public boolean serverBusy() {
        return host.serverBusy();
    }

    @Override
    public String callPackage() {
        return ListenHub.callPackageName();
    }

    @Override
    public boolean micTaken() {
        return mic.taken();
    }

    @Override
    public boolean acquire() {
        return host.awaitStandbyStopped();
    }

    @Override
    public void release() {
        host.micReleased();   // 1.48 (lot A) : l'arbitre libère le micro ; la veille reprend aussi par listeningChanged(false)
    }

    private volatile boolean roomSttHeld;
    private static final long ROOM_STT_WAIT_MAX_MS = 6_000L;
    private static final long ROOM_STT_START_GRACE_MS = 450L;

    /** Bail ROOM du transcripteur (écoute de pièce quand le mot d'éveil est coupé). */
    private void roomStt(boolean wanted) {
        if (wanted && !roomSttHeld) {
            roomSttHeld = true;
            host.wantStt(SttLeasePlan.Owner.ROOM);
        } else if (!wanted && roomSttHeld) {
            roomSttHeld = false;
            host.releaseStt(SttLeasePlan.Owner.ROOM);
        }
    }

    /** Attend brièvement sur le fil de la boucle que Parakeet finisse de charger (évite un refus à froid). */
    private void waitRoomSttReady() {
        if (host.parakeetReady() || !WakeBus.isHighPrecision(host.context())) {
            return;
        }
        long start = android.os.SystemClock.elapsedRealtime();
        while (!shut && !host.parakeetReady()) {
            long elapsed = android.os.SystemClock.elapsedRealtime() - start;
            if (elapsed >= ROOM_STT_WAIT_MAX_MS) {
                break;
            }
            if (elapsed >= ROOM_STT_START_GRACE_MS && !host.sttLoading()) {
                break;
            }
            try {
                Thread.sleep(150L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    @Override
    public void callStt(boolean wanted) {
        if (wanted) {
            host.wantStt(SttLeasePlan.Owner.CALL);
        } else {
            host.releaseStt(SttLeasePlan.Owner.CALL);
            sttWaitSince = 0;   // fin de l'appel : l'attente au décroché ne survit pas à l'appel suivant
            sttWaitLast = 0;
        }
    }

    // ------------------------------------------------------------------ rappels

    private final class Notes implements ListenPorts.Notifier {
        @Override
        public void hint(String text) {
            say(text);
        }

        @Override
        public void message(String text) {
            if (text != null && text.equals(UiText.t("listen_needs_parakeet", "L'écoute muette demande la dictée haute précision (Réglages → Voix)."))
                    && WakeBus.isHighPrecision(host.context())
                    && WakeBus.DICTATION_ABSENT.equals(WakeBus.dictationState)) {
                say(AppLocale.t(R.string.listen_needs_parakeet_model));
                return;
            }
            say(text);
        }

        @Override
        public void result(ListenWire.ResultView view, String callNote) {
            notifier.result(view, callNote);
            ListenHub.toPage("onListenState", stateJson());
            autoRun(view);
        }
    }

    private final class WorkerHooks implements ListenWorker.Hooks {
        @Override
        public void listeningChanged(boolean listening) {
            if (listening) {
                lastMessage = "";      // une phrase d'une séance passée ne revient pas en erreur dans la suivante
            }
            WakeBus.listening = listening;
            notifier.listening(listening);
            if (settings.beep) {
                host.beep();
            }
            host.listeningChanged(listening);
            ListenHub.toPage("onListenState", stateJson());
        }

        @Override
        public void micOpenFailed() {
            say(MSG_MIC);
        }

        @Override
        public void log(String line) {
            Log.i(TAG, line);
        }
        @Override
        public void idle() {
            roomStt(false);
            ListenHub.toPage("onListenState", stateJson());
        }

        @Override
        public void stateChanged(String state) {
            ListenHub.toPage("onListenState", stateJson());
        }
    }

}
