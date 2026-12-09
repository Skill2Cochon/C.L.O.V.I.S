package app.clovis.pocket;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Topo audio du matin (1.51), côté téléphone. Le SERVEUR décide ({@code play | propose | notify | none}) ; l'app donne ses
 * faits locaux (mode de sonnerie, Ne pas déranger, appel, musique, volume, heure locale), copie le fichier, le lit et
 * notifie. Elle ne joue JAMAIS seule : seulement sur un {@code play} reçu (décision, accord ou commande). Signal :
 * premier déverrouillage de la plage 07:00 à 12:00 ({@link DeviceLockReporter}) et canal d'attente ({@link WaitWatcher}).
 * Réseau sur le fil {@code clovis-topo-app}, tout le reste sur le fil principal. Journal {@code ClovisTopo} : dates,
 * nombres, raisons courtes, jamais de contenu.
 */
final class TopoCoordinator implements TopoPlayer.Listener {
    private static final String TAG = "ClovisTopo";
    private static final long TICK_MS = 500;
    private static final long POSITION_POST_MS = 30_000;
    /** 2.10 : page au premier plan (lecteur du topo ouvert) : la position part plus souvent, le décompte reste juste. */
    private static final long FOREGROUND_POSITION_POST_MS = 5_000;
    private static final int HTTP_MS = 8_000;
    private static final String PLAYED_PATH = "/api/topo/played";

    private final ClovisCore core;
    private final Context context;
    private final Handler main;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "clovis-topo-app"));
    private final TopoStore store;
    private final TopoNotifier notifier;
    private final TopoPlayer player;
    private final AtomicBoolean deciding = new AtomicBoolean();
    /** Un déverrouillage arrivé pendant une décision déjà en cours : il l'emporte sur « releve » (première prise en main). */
    private volatile boolean unlockQueued;
    private final Runnable tickTask = this::tick;
    private volatile boolean stopped;
    private volatile TopoWire.Ready pending;

    // Fil principal seulement
    private TopoPlayState state = TopoPlayState.rest(0);
    private String curDate = "";
    private String curSha = "";
    private String curCause = "auto";
    private long lastSavedMs;
    private long lastPostMs;
    private long quietSinceMs;
    private boolean focusBack;
    private boolean focusPermanent;
    private boolean ticking;
    /** 1.61 (D3) : jeton de génération d'un départ en attente de la fin de la voix ; toute commande ou arrêt l'annule. */
    private int startGen;
    /** 1.61 (D5) : compteur de lectures ; un nouvel essai d'envoi de fin est abandonné si une lecture a redémarré. */
    private int playGen;
    /** 1.61 (M2) : sonnerie et Ne pas déranger au départ (ou à la reprise) de la lecture. */
    private String startRinger = "";
    private boolean startDnd;

    TopoCoordinator(ClovisCore core, Context context, Handler main) {
        this.core = core;
        this.context = context.getApplicationContext();
        this.main = main;
        this.store = new TopoStore(this.context);
        this.notifier = new TopoNotifier(this.context);
        this.player = new TopoPlayer(this.context, main, this);
    }

    void start() {
        int removed = store.purge();
        if (removed > 0) {
            Log.i(TAG, "topo : purge locale " + removed);
        }
    }

    void stop() {
        stopped = true;
        main.removeCallbacks(tickTask);
        boolean wasActive = state.active();
        int pos = state.playing() ? player.positionS() : state.positionS;
        player.release();
        core.voice().setTopoPlaying(false);
        notifier.clearAll();
        if (wasActive) {
            // Le serveur ne doit pas croire le topo en lecture jusqu'à minuit : « stop » dit plus tard irait au topo.
            postPlayed("stop", pos, "arret");
            io.shutdown();
        } else {
            io.shutdownNow();
        }
    }

    // ---- signaux

    /** Premier déverrouillage de l'écran (fil principal) : relève ou décision, dans la plage 07:00 à 12:00 seulement. */
    void onUnlock() {
        if (stopped) {
            return;
        }
        final long now = System.currentTimeMillis();
        final int off = TopoGate.localOffsetMin(now);
        if (!TopoGate.inRange(TopoGate.minuteOfDay(now, off))) {
            return;
        }
        submit(() -> unlockFlow(now, off));
    }

    /** 1.57 (M5) : le topo joue ou est en pause (le déverrouillage ne doit pas lancer une routine qui parle par-dessus). */
    boolean unlockBusy() {
        TopoPlayState now = state;
        return deciding.get() || now.playing() || now.paused();
    }

    /** Partie « topo » de l'attente (tout fil) : copie, puis commande. */
    void feed(String json) {
        TopoWire.WaitPart part = TopoWire.parseWait(json);
        if (part == null || stopped) {
            return;
        }
        submit(() -> process(part));
    }

    /** Une phrase de Clovis commence : le topo se tait tout de suite (fil principal). */
    void onClovisSpeechStart() {
        if (state.playing()) {
            Log.i(TAG, "topo : voix de Clovis pendant la lecture (position " + player.positionS() + " s)");  // 1.71
            pause(TopoPlayState.CAUSE_CLOVIS);
        }
    }

    /** Appui long, bouton Silence, STOP de la page (tout fil). */
    void onSilence() {
        main.post(() -> {
            if (state.playing()) {
                pause(TopoPlayState.CAUSE_PRESS);
            } else if (state.paused() && TopoGate.pauseBecomesFinal(state.cause)) {
                // 1.61 (relecture) : aussi une pause « focus » ou « appel » : le silence demandé n'est pas repris seul.
                state = state.hold(TopoPlayState.CAUSE_PRESS, SystemClock.elapsedRealtime());
            }
        });
    }

    /** Bouton de notification (fil principal). */
    void onAction(String action, String date, String sha) {
        if (stopped) {
            return;
        }
        if (DeviceLockReporter.lockedNow(context) && (TopoActionReceiver.ACTION_LISTEN.equals(action)
                || TopoActionReceiver.ACTION_RESUME.equals(action))) {
            Log.i(TAG, "topo : bouton ignoré (téléphone verrouillé)");
            return;
        }
        if (TopoActionReceiver.ACTION_LISTEN.equals(action)) {
            if (store.has(date, sha)) {
                submit(() -> accept(date, sha, "notification"));
            }
            return;
        }
        if (!date.equals(curDate) || !sha.equals(curSha)) {
            return;
        }
        if (TopoActionReceiver.ACTION_PAUSE.equals(action)) {
            pause(TopoPlayState.CAUSE_NOTIFICATION);
        } else if (TopoActionReceiver.ACTION_RESUME.equals(action)) {
            resume();
        } else if (TopoActionReceiver.ACTION_STOP.equals(action)) {
            stopPlayback("bouton");
        }
    }

    // ---- déverrouillage, relève, copie (fil réseau)

    private void unlockFlow(long now, int off) {
        if (key().isEmpty()) {
            return;
        }
        String date = TopoGate.dateOf(now, off);
        TopoWire.Ready waiting = pending;
        if (!store.shaOf(date).isEmpty()) {
            if (!store.noneIsFinal(date)) {
                requestDecision("deverrouillage");
            }
        } else if (waiting != null && waiting.date.equals(date)) {
            if (copy(waiting)) {
                requestDecision("deverrouillage");   // un vrai déverrouillage : la prise en main compte (R2)
            }
        } else {
            postFetch("ecran", now, off);
        }
    }

    private void postFetch(String cause, long now, int off) {
        try {
            ClovisHttp.Response r = ClovisHttp.postJson("/api/topo/fetch", key(),
                    new JSONObject(TopoWire.fetchBody(cause, TopoWire.isoLocal(now, off))), HTTP_MS);
            Log.i(TAG, "topo : relève demandée (" + cause + ") statut " + r.status);
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "topo : relève ko (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void process(TopoWire.WaitPart part) {
        TopoWire.Ready ready = part.ready;
        if (ready != null) {
            pending = ready;
            if (store.has(ready.date, ready.sha256)) {
                postTaken(ready);
            } else if (copy(ready)) {
                long now = System.currentTimeMillis();
                if (ready.date.equals(TopoGate.dateOf(now, TopoGate.localOffsetMin(now)))
                        && TopoGate.inRange(TopoGate.minuteOfDay(now, TopoGate.localOffsetMin(now)))) {
                    requestDecision("releve");
                }
            }
        }
        TopoWire.Command cmd = part.command;
        if (cmd != null && cmd.seq > store.lastSeq()) {
            store.saveSeq(cmd.seq);
            main.post(() -> execute(cmd));
        }
    }

    private boolean copy(TopoWire.Ready ready) {
        String error = store.download(key(), ready.date, ready.octets, ready.sha256);
        if (error != null) {
            Log.i(TAG, "topo : copie locale ko (" + error + ")");
            return false;
        }
        Log.i(TAG, "topo : copie locale ok");
        pending = null;
        postTaken(ready);
        int removed = store.purge();
        if (removed > 0) {
            Log.i(TAG, "topo : purge locale " + removed);
        }
        return true;
    }

    private void postTaken(TopoWire.Ready ready) {
        post("/api/topo/taken", TopoWire.takenBody(ready.date, ready.sha256));
    }

    // ---- décision

    private void requestDecision(String trigger) {
        if (stopped) {
            return;
        }
        if (!deciding.compareAndSet(false, true)) {
            if ("deverrouillage".equals(trigger)) {
                unlockQueued = true;   // gardé, rejoué à la fin de la décision en cours
            }
            return;
        }
        main.post(() -> deferThenDecide(trigger, SystemClock.elapsedRealtime()));
    }

    private void deferThenDecide(String trigger, long startMs) {
        if (stopped) {
            deciding.set(false);
            return;
        }
        long waited = SystemClock.elapsedRealtime() - startMs;
        if (TopoGate.defer(core.voice().isTtsSpeaking(), micBusy(), waited)) {
            main.postDelayed(() -> deferThenDecide(trigger, startMs), TICK_MS);
            return;
        }
        long now = System.currentTimeMillis();
        String sent = trigger;
        if (unlockQueued) {
            unlockQueued = false;
            sent = "deverrouillage";
        }
        final String finalTrigger = sent;
        String body = TopoWire.decideBody(finalTrigger, TopoWire.isoLocal(now, TopoGate.localOffsetMin(now)), facts());
        submit(() -> sendDecide(finalTrigger, body));
    }

    private void sendDecide(String trigger, String body) {
        TopoWire.Decision d = null;
        try {
            ClovisHttp.Response r = ClovisHttp.postJson("/api/topo/decide", key(), new JSONObject(body), HTTP_MS);
            if (r.status == 200) {
                d = TopoWire.parseDecision(r.body);
            }
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "topo : décision ko (" + e.getClass().getSimpleName() + ")");
        } finally {
            deciding.set(false);
        }
        final TopoWire.Decision decision = d;
        if (decision != null) {
            main.post(() -> apply(decision, trigger));
        }
        if (unlockQueued) {
            unlockQueued = false;
            requestDecision("deverrouillage");
        }
    }

    private void apply(TopoWire.Decision d, String trigger) {
        Log.i(TAG, "topo : décision " + d.action + " (" + d.reason + ")");
        long now = System.currentTimeMillis();
        String today = TopoGate.dateOf(now, TopoGate.localOffsetMin(now));
        if ("none".equals(d.action)) {
            if (TopoGate.finalNone(d.reason)) {
                store.setNoneFinal(today, true);
            }
        } else if ("play".equals(d.action)) {
            TopoWire.Facts f = facts();
            if (f.call || f.volumeZero || f.music || WakeBus.listening || micBusy()
                    || DeviceLockReporter.lockedNow(context)) {
                // Le contexte a changé depuis la décision (appel, musique, volume, écoute muette, micro pris par
                // l'utilisateur, téléphone reverrouillé) : proposition discrète, jamais de lecture à voix haute.
                Log.i(TAG, "topo : lecture automatique remplacée par la notification (déclencheur " + trigger + ")");
                notifier.ready(d.date, d.sha256);
                return;
            }
            startPlayback(d.date, d.sha256, d.positionS, "auto", 0);
        } else if ("notify".equals(d.action)) {
            String date = d.date.isEmpty() ? today : d.date;
            String sha = d.sha256.isEmpty() ? store.shaOf(date) : d.sha256;
            if (TopoGate.validDate(date) && TopoGate.validSha(sha)) {
                notifier.ready(date, sha);
            }
        }
    }

    private void accept(String date, String sha, String via) {
        try {
            ClovisHttp.Response r = ClovisHttp.postJson("/api/topo/accept", key(),
                    new JSONObject(TopoWire.acceptBody(date, sha, via)), HTTP_MS);
            if (r.status == 200) {
                TopoWire.Decision d = TopoWire.parseDecision(r.body, date, sha);
                if (d != null && "play".equals(d.action)) {
                    main.post(() -> startPlayback(d.date, d.sha256, d.positionS, "proposition", 0));
                }
            } else {
                Log.i(TAG, "topo : accord refusé statut " + r.status);
            }
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "topo : accord ko (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void execute(TopoWire.Command c) {
        execute(c, false);
    }

    private void execute(TopoWire.Command c, boolean copied) {
        if (stopped) {
            return;
        }
        startGen++;     // 1.61 (D3) : une nouvelle commande annule un départ en attente de la fin de la voix
        Log.i(TAG, "topo : commande " + c.action + " (cause " + c.cause + ")");
        if ("play".equals(c.action)) {
            String sha = store.shaOf(c.date);
            if (sha.isEmpty()) {
                TopoWire.Ready waiting = pending;
                if (!copied && waiting != null && waiting.date.equals(c.date)) {
                    // « Mon topo » avant la fin de la copie : on copie, puis on rejoue la commande (une seule fois).
                    submit(() -> {
                        if (copy(waiting)) {
                            main.post(() -> execute(c, true));
                        }
                    });
                    return;
                }
                Log.i(TAG, "topo : commande play sans copie locale");
                return;
            }
            if (TopoGate.pageResumeEnds(c.cause, state.mode == TopoPlayState.Mode.END,
                    c.date.equals(curDate) && sha.equals(curSha))) {
                // 1.61 (D5) : « Reprendre » de la page sur un topo fini ici : la fin s'est perdue, on la renvoie.
                Log.i(TAG, "topo : reprise de la page sur un topo fini, fin renvoyée");
                notifier.clearPlaying();
                postPlayed("end", 0, curCause);
                return;
            }
            startPlayback(c.date, sha, c.positionS, "proposition".equals(c.cause) ? "proposition" : "demande",
                    c.afterEvent);
        } else if ("pause".equals(c.action)) {
            if (state.paused() && TopoGate.pauseBecomesFinal(state.cause)) {
                // 1.61 (D3) : pause déjà posée par Clovis, un focus ou un appel : elle devient définitive (le serveur est
                // déjà en « paused », rien n'est posté).
                Log.i(TAG, "topo : pause rendue définitive (cause " + state.cause + ")");
                state = state.hold(TopoPlayState.CAUSE_VOICE, SystemClock.elapsedRealtime());
            } else {
                pause(TopoPlayState.CAUSE_VOICE);
            }
        } else if ("stop".equals(c.action)) {
            stopPlayback("voix");
        } else if ("notify".equals(c.action)) {
            String sha = store.shaOf(c.date);
            if (!sha.isEmpty()) {
                notifier.ready(c.date, sha);
            }
        }
    }

    // ---- lecture (fil principal)

    private void startPlayback(String date, String sha, int serverPos, String cause, int afterEvent) {
        final int gen = ++startGen;
        tryStart(gen, new PendingStart(date, sha, serverPos, cause, afterEvent), SystemClock.elapsedRealtime());
    }

    /** Un départ demandé (1.61, D3) : gardé le temps d'attendre la fin de la voix de Clovis. */
    private static final class PendingStart {
        final String date;
        final String sha;
        final int serverPos;
        final String cause;
        final TopoGate.ReplyWait reply;     // 1.71 : attente de la réponse dite juste avant la commande (null = aucune)

        PendingStart(String date, String sha, int serverPos, String cause, int afterEvent) {
            this.date = date;
            this.sha = sha;
            this.serverPos = serverPos;
            this.cause = cause;
            this.reply = afterEvent > 0 ? new TopoGate.ReplyWait(afterEvent) : null;
        }
    }

    /**
     * 1.61 (D3) : si Clovis parle, un départ ne joue pas par-dessus. Pause de cause « clovis » : rien n'est démarré,
     * {@link #autoResume} reprendra à la fin de la voix. Sinon nouvel essai toutes les 500 ms, 30 s au plus
     * ({@link TopoGate#startNow}), puis départ comme avant. Un jeton de génération annule l'essai en attente.
     */
    private void tryStart(int gen, PendingStart p, long firstMs) {
        if (stopped || gen != startGen || state.playing()) {
            return;
        }
        boolean speaking = core.voice().isTtsSpeaking();
        if (p.reply != null && waitsForReply(gen, p, firstMs, speaking)) {
            return;
        }
        if (speaking) {
            if (state.paused() && TopoPlayState.CAUSE_CLOVIS.equals(state.cause)) {
                Log.i(TAG, "topo : départ laissé à la fin de la voix");
                return;
            }
            if (!TopoGate.startNow(true, SystemClock.elapsedRealtime() - firstMs)) {
                main.postDelayed(() -> tryStart(gen, p, firstMs), TICK_MS);
                return;
            }
        }
        beginPlayback(p.date, p.sha, p.serverPos, p.cause);
    }

    /** 1.71 : vrai = nouvel essai planifié ({@link TopoGate.ReplyWait}) ; journal : numéros et durées. */
    private boolean waitsForReply(int gen, PendingStart p, long firstMs, boolean speaking) {
        TopoGate.ReplyWait w = p.reply;
        boolean seen = SpokenLedger.seen(String.valueOf(w.afterEvent));
        long delay = w.step(seen, speaking, SystemClock.elapsedRealtime() - firstMs, TICK_MS);
        if (w.note != null) {
            Log.i(TAG, w.note);
        }
        if (delay != TopoGate.ReplyWait.GO) {
            main.postDelayed(() -> tryStart(gen, p, firstMs), delay);
        }
        return delay != TopoGate.ReplyWait.GO;
    }

    private void beginPlayback(String date, String sha, int serverPos, String cause) {
        if (stopped || state.playing()) {
            return;
        }
        File file = store.fileFor(date, sha);
        if (file == null) {
            Log.i(TAG, "topo : lecture impossible (copie absente)");
            return;
        }
        if (WakeBus.listening) {
            // Écoute muette en cours : le micro entendrait le topo et le donnerait au modèle. Jamais.
            Log.i(TAG, "topo : lecture refusée (écoute)");
            notifier.ready(date, sha);
            return;
        }
        int saved = store.position(date, sha);
        int from = saved >= 0 ? saved : Math.max(0, serverPos);
        if (!player.start(file, from)) {
            Log.i(TAG, "topo : lecture refusée");
            notifier.ready(date, sha);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        playGen++;
        noteStartContext();
        curDate = date;
        curSha = sha;
        curCause = cause;
        state = TopoPlayState.rest(0).start(from, now);
        lastSavedMs = now;
        lastPostMs = now;
        quietSinceMs = 0;
        focusBack = false;
        focusPermanent = false;
        core.voice().setTopoPlaying(true);
        notifier.clearReady();
        notifier.playing(date, sha, false);
        postPlayed("start", from, cause);
        Log.i(TAG, "topo : lecture début (cause " + cause + ", sortie " + player.outputKind() + ", depuis " + from + " s)");
        scheduleTick();
    }

    private void pause(String cause) {
        if (!state.playing()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        int pos = player.positionS();
        player.pause();
        state = state.pause(cause, pos, now);
        store.savePosition(curDate, curSha, pos);
        core.voice().setTopoPlaying(false);
        notifier.playing(curDate, curSha, true);
        postPlayed("pause", pos, cause);
        Log.i(TAG, "topo : pause (cause " + state.cause + ")");
        quietSinceMs = 0;
    }

    private void resume() {
        if (!state.paused()) {
            return;
        }
        if (WakeBus.listening) {
            Log.i(TAG, "topo : reprise refusée (écoute)");
            return;
        }
        long now = SystemClock.elapsedRealtime();
        int from = TopoGate.resumePosition(state.positionS, state.cause, state.pausedMs(now));
        if (!player.resume(from)) {
            return;
        }
        state = state.resume(now).tick(from, now);
        noteStartContext();
        focusBack = false;
        core.voice().setTopoPlaying(true);
        notifier.playing(curDate, curSha, false);
        postPlayed("start", from, "reprise");
        Log.i(TAG, "topo : reprise (depuis " + from + " s)");
        scheduleTick();
    }

    private void stopPlayback(String cause) {
        startGen++;     // 1.61 (D3) : un arrêt annule aussi un départ en attente
        if (!state.active()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        int pos = state.playing() ? player.positionS() : state.positionS;
        player.release();
        state = state.stop(pos, now);
        store.savePosition(curDate, curSha, pos);
        core.voice().setTopoPlaying(false);
        notifier.clearPlaying();
        postPlayed("stop", pos, cause);
        Log.i(TAG, "topo : arrêt (écouté " + state.listenedS() + " s sur " + curDate + ")");
    }

    @Override
    public void onEnded() {
        if (!state.playing()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        player.release();
        state = state.end(now);
        store.savePosition(curDate, curSha, 0);
        core.voice().setTopoPlaying(false);
        notifier.clearPlaying();
        postPlayed("end", 0, curCause);
        Log.i(TAG, "topo : fin (écouté " + state.listenedS() + " s sur " + curDate + ")");
    }

    @Override
    public void onError() {
        if (state.active()) {
            Log.i(TAG, "topo : erreur du lecteur");
            stopPlayback("erreur");
        }
    }

    @Override
    public void onFocusLost(boolean permanent) {
        if (!state.playing()) {
            return;
        }
        focusPermanent = permanent;
        pause(callActive() ? TopoPlayState.CAUSE_CALL : TopoPlayState.CAUSE_FOCUS);
    }

    @Override
    public void onFocusGained() {
        focusBack = !focusPermanent;
    }

    @Override
    public void onNoisy() {
        pause(TopoPlayState.CAUSE_NOISY);
    }

    // ---- minuteur de suivi (fil principal)

    private void scheduleTick() {
        if (!ticking) {
            ticking = true;
            main.postDelayed(tickTask, TICK_MS);
        }
    }

    private void tick() {
        ticking = false;
        if (stopped || !state.active()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (state.playing()) {
            int pos = player.positionS();
            state = state.tick(pos, now);
            if (TopoGate.shouldSave(lastSavedMs, now)) {
                store.savePosition(curDate, curSha, pos);
                lastSavedMs = now;
            }
            long postGap = AudioLevels.pageListening() ? FOREGROUND_POSITION_POST_MS : POSITION_POST_MS;
            if (now - lastPostMs >= postGap) {
                postPlayed("position", pos, curCause);
                lastPostMs = now;
            }
            if (callActive()) {
                pause(TopoPlayState.CAUSE_CALL);
            } else if (core.voice().isTtsSpeaking()) {
                pause(TopoPlayState.CAUSE_CLOVIS);
            }
        } else {
            autoResume(now);
        }
        scheduleTick();
    }

    private void autoResume(long now) {
        String cause = state.cause;
        long pausedMs = state.pausedMs(now);
        if (TopoPlayState.CAUSE_CLOVIS.equals(cause)) {
            if (core.voice().isTtsSpeaking() || micBusy()) {
                quietSinceMs = 0;   // Clovis parle encore, ou le micro sert l'utilisateur (question, carte, fenêtre « parle »)
            } else if (quietSinceMs == 0) {
                quietSinceMs = now;
            } else if (now - quietSinceMs >= TopoGate.CLOVIS_RESUME_DELAY_MS) {
                resumeIfClean(now);
            }
        } else if (TopoPlayState.CAUSE_CALL.equals(cause)) {
            if (!callActive() && TopoGate.autoResumes(cause, pausedMs)) {
                resumeIfClean(now);
            }
        } else if (TopoPlayState.CAUSE_FOCUS.equals(cause)) {
            if (focusBack && TopoGate.autoResumes(cause, pausedMs)) {
                resumeIfClean(now);
            }
        }
    }

    /**
     * Reprise seule seulement si le contexte est resté propre (sonnerie, Ne pas déranger, volume, verrou, écoute muette,
     * micro). Sinon le topo reste en pause pour de bon (cause « notification » : jamais de reprise seule) et la
     * notification propose « Reprendre ».
     */
    private void resumeIfClean(long now) {
        TopoWire.Facts f = facts();
        // 1.61 (M2) : focus et clovis ne rejugent ni le verrou ni la sonnerie ni Ne pas déranger inchangés depuis le départ.
        if (TopoGate.mayAutoResumeAfter(state.cause, startRinger, startDnd, f.ringer, f.dnd, f.volumeZero,
                DeviceLockReporter.lockedNow(context), WakeBus.listening, micBusy())) {
            resume();
            return;
        }
        Log.i(TAG, "topo : reprise seule refusée (contexte)");
        state = state.resume(now).pause(TopoPlayState.CAUSE_NOTIFICATION, state.positionS, now);
        quietSinceMs = 0;
    }

    /** Le micro sert l'utilisateur : capture de commande ou d'écoute de suite, carte d'accord, fenêtre « parle », page. */
    private boolean micBusy() {
        long now = SystemClock.elapsedRealtime();
        CoreMicClient client = core.client();
        CopilotCoordinator copilot = core.copilot();
        return WakeBus.captureActive || WakeBus.commandCaptureActive || WakeBus.activityMic || WakeBus.isConfirmPending()
                || WakeBus.followUp.hasPending(now) || (client != null && client.followUpPending(now))
                || (copilot != null && copilot.windowPending());
    }

    // ---- faits locaux, réseau

    private TopoWire.Facts facts() {
        AudioManager am = context.getSystemService(AudioManager.class);
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        int mode = am == null ? CopilotQuiet.MODE_NORMAL : am.getMode();
        int ringer = am == null ? CopilotQuiet.RINGER_MODE_NORMAL : am.getRingerMode();
        int filter = nm == null ? 0 : nm.getCurrentInterruptionFilter();
        boolean dnd = filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
                || filter == NotificationManager.INTERRUPTION_FILTER_NONE
                || filter == NotificationManager.INTERRUPTION_FILTER_ALARMS;
        boolean music = am != null && am.isMusicActive() && !core.voice().isTtsSpeaking() && !player.isPlaying();
        boolean volumeZero = am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0;
        String quiet = CopilotQuiet.phoneReason(mode, ringer, filter, AppSettings.quietVibrate(context));
        return new TopoWire.Facts(TopoWire.ringerName(ringer), dnd, mode != CopilotQuiet.MODE_NORMAL, music, volumeZero,
                quiet == null ? "" : quiet);
    }

    private boolean callActive() {
        AudioManager am = context.getSystemService(AudioManager.class);
        return am != null && am.getMode() != CopilotQuiet.MODE_NORMAL;
    }

    private String key() {
        return new PairingStore(context).key();
    }

    private void postPlayed(String event, int positionS, String cause) {
        String body = TopoWire.playedBody(curDate, curSha, event, positionS, cause);
        if ("end".equals(event) || "stop".equals(event)) {
            sendFinal(event, body, playGen, 0);     // 1.61 (D5) : ces deux-là ne se perdent pas
        } else {
            post(PLAYED_PATH, body);
        }
    }

    /**
     * 1.61 (D5) : envoi de {@code end} ou {@code stop} avec nouveaux essais (5 s, 15 s, 45 s) si le réseau a échoué ou si le
     * serveur répond 5xx ({@link TopoGate#retryDelayMs}). Le corps est figé au premier envoi ; jamais de {@code sleep} sur
     * le fil réseau (replanification par le fil principal) ; abandon si une lecture a redémarré ({@code playGen}).
     */
    private void sendFinal(String event, String body, int gen, int attempt) {
        submit(() -> {
            String key = key();
            if (key.isEmpty()) {
                return;
            }
            int status = 0;
            try {
                status = ClovisHttp.postJson(PLAYED_PATH, key, new JSONObject(body), HTTP_MS).status;
            } catch (IOException | JSONException | RuntimeException e) {
                Log.i(TAG, "topo : envoi ko (" + e.getClass().getSimpleName() + ")");
            }
            final int next = attempt + 1;
            long delay = TopoGate.retryDelayMs(next, status);
            if (delay < 0) {
                return;
            }
            main.postDelayed(() -> {
                if (stopped || gen != playGen) {
                    Log.i(TAG, "topo : envoi " + event + " abandonné");
                    return;
                }
                Log.i(TAG, "topo : envoi " + event + " repris (essai " + next + ")");
                sendFinal(event, body, gen, next);
            }, delay);
        });
    }

    /** 1.61 (M2) : retient la sonnerie et Ne pas déranger du moment (départ ou reprise de la lecture). */
    private void noteStartContext() {
        TopoWire.Facts f = facts();
        startRinger = f.ringer;
        startDnd = f.dnd;
    }

    private void post(String path, String body) {
        submit(() -> {
            String key = key();
            if (key.isEmpty()) {
                return;
            }
            try {
                ClovisHttp.postJson(path, key, new JSONObject(body), HTTP_MS);
            } catch (IOException | JSONException | RuntimeException e) {
                Log.i(TAG, "topo : envoi ko (" + e.getClass().getSimpleName() + ")");
            }
        });
    }

    private void submit(Runnable task) {
        try {
            io.execute(task);
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "topo : tâche refusée (arrêt)");
        }
    }
}
