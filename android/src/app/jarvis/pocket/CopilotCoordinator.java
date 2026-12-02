package app.jarvis.pocket;

import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.Executor;

/**
 * Chef d'orchestre du copilote proactif (fil principal) : reçoit les instantanés du {@link CopilotWatcher}, décide avec
 * {@link CopilotQuiet} et {@link PresenceGate} quand dire « Monsieur ? Êtes-vous présent ? », ouvre la fenêtre « parle »
 * (chemin B), répond à « Jarvis, parle » (chemin A) et lance la livraison. Aucun contenu ne passe par ici : identifiants,
 * compteurs et causes seulement. Seuls {@link #windowPending()} et {@link #audioModeNormal()} se lisent depuis un autre fil.
 */
final class CopilotCoordinator implements CopilotWatcher.Listener {
    /** Ce que le coordinateur demande au service (voir {@link CopilotBridge}). */
    interface Host {
        CopilotQuiet.Inputs internalState(CopilotWatcher.Snapshot last);

        /** false si le contrôle de dernière seconde refuse (§3.5). */
        boolean sayQuestion(String text);

        /** Lot B : la veille du mot d'éveil tient le micro avec le mot d'éveil actif. */
        boolean standbyRunning();

        /** Lot B : le micro est pris par autre chose que la veille. */
        boolean micTaken();

        /** Lot B : la question part ; le micro court charge son modèle pendant qu'elle est dite. */
        void preparePresence(ParleWindowPlan.Mode mode);

        /** Ouvre la fenêtre « parle » dans le mode décidé par {@link ParleWindowPlan}. */
        void openPresenceWindow(ParleWindowPlan.Mode mode);

        /** {@code voiceCheck} : attestation de la commande qui déclenche la livraison ({@link VoiceCheck}) ; « eteint » sinon. */
        void deliver(String id, String via, String voiceCheck);

        /** Phrase courte sans contenu. */
        void say(String text);

        /** Coupe la voix du service (appel qui commence pendant la question). */
        void stopQuestionVoice();
    }

    private static final String TAG = "JarvisWake";
    private static final long TICK_MS = 30000;
    private static final long WINDOW_GUARD_MS = PresenceGate.WINDOW_MS + 15000;
    private static final long DELIVERY_GUARD_MS = Config.HEADLESS_RUN_MAX_MS + 30000;
    private static final String NOTHING_LEFT = AppLocale.t(R.string.copilot_nothing_left);

    private final Context context;
    private final Handler main;
    private final Host host;
    private final PresenceGate gate = new PresenceGate();
    private final CopilotWatcher watcher;
    private final AudioManager audio;
    private final NotificationManager notifications;
    private final KeyguardManager keyguard;
    private final Runnable tickTask = this::onTick;
    private final Runnable askTimeoutTask = this::onAskTimeout;
    private final Runnable windowGuardTask = () -> onPresenceResult(PresenceWindow.Result.INTERRUPTED);
    private final Runnable deliveryGuardTask = this::onDeliveryGuard;
    private Object modeListener;

    private volatile boolean windowOpen;
    private volatile boolean audioNormal = true;
    /** 1.33 : fin (elapsedRealtime) de l'attente d'un « parle » dit après le mot d'éveil ; 0 : rien d'attendu. */
    private volatile long parleUntil;
    private volatile boolean parleReady;
    private boolean stopped;
    private CopilotWatcher.Snapshot last;
    private CopilotWatcher.Item candidate;
    private boolean questionStarted;
    /** Empreinte « parle » apprise, lue une fois quand la question part (évite de relire le disque à chaque réveil de la veille). */
    private boolean printLearned;
    /** Plan de la fenêtre « parle » décidé à l'annonce de la question (relu à la fin de la voix). */
    private ParleWindowPlan.Plan plan = new ParleWindowPlan.Plan(ParleWindowPlan.Mode.NONE, CopilotTrace.Why.AUCUNE);
    private String deliveringId = "";
    private String lastSilence;
    private boolean everEnabled;
    private long lastLaunchAt;

    CopilotCoordinator(Context context, Handler main, Host host) {
        this.context = context.getApplicationContext();
        this.main = main;
        this.host = host;
        this.watcher = new CopilotWatcher(this.context, main, this);
        this.audio = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        this.notifications = (NotificationManager) this.context.getSystemService(Context.NOTIFICATION_SERVICE);
        this.keyguard = (KeyguardManager) this.context.getSystemService(Context.KEYGUARD_SERVICE);
    }

    /** Le sondage (ou son relais, le canal d'attente unique) : {@link WaitWatcher} lui confie les instantanés. */
    CopilotWatcher watcher() {
        return watcher;
    }

    /** 1.48 (L7) : l'économiseur de batterie a changé ; la décision de parler est refaite. Fil principal. */
    void powerChanged() {
        if (!stopped) {
            reconsider();
        }
    }

    void start() {
        watcher.start();
        registerModeListener();
        Log.i(TAG, "copilote : surveillance démarrée");
    }

    void stop() {
        stopped = true;
        watcher.stop();
        unregisterModeListener();
        main.removeCallbacks(tickTask);
        main.removeCallbacks(askTimeoutTask);
        main.removeCallbacks(windowGuardTask);
        main.removeCallbacks(deliveryGuardTask);
        windowOpen = false;
        parleUntil = 0;
        parleReady = false;
    }

    // ---- instantanés du serveur

    @Override
    public void onSnapshot(CopilotWatcher.Snapshot s) {
        if (stopped) {
            return;
        }
        boolean changed = last == null || last.rev != s.rev || !last.boot.equals(s.boot) || last.enabled != s.enabled
                || last.preparing != s.preparing;
        last = s;
        everEnabled = everEnabled || s.enabled;
        MessageRules.setWatched(s.apps);
        tracePrets(s);
        gate.onSnapshot(s.boot, s.enabled, askable(s), s.preparing, askWindowMs(s), now());
        if (changed) {
            Log.i(TAG, "copilote : " + s.ready.size() + " prêt(s), " + s.preparing + " en préparation (rev " + s.rev
                    + (s.enabled ? ")" : ", désactivé)"));
        }
        main.removeCallbacks(tickTask);
        if (!s.ready.isEmpty()) {
            main.postDelayed(tickTask, TICK_MS);
        }
        reconsider();
    }

    /** Serveur injoignable : lancement automatique (Q10), une fois après 2 min, puis au plus toutes les 10 min. */
    @Override
    public void onServerDown(long downSinceMs) {
        if (stopped || !everEnabled || (last != null && !last.enabled)
                || downSinceMs < Config.COPILOT_DOWN_BEFORE_LAUNCH_MS) {
            return;
        }
        long now = now();
        if (lastLaunchAt != 0 && now - lastLaunchAt < Config.COPILOT_LAUNCH_GAP_MS) {
            return;
        }
        lastLaunchAt = now;
        String error = ServerLauncher.ensure(context);
        Log.i(TAG, "copilote : serveur absent, lancement demandé (" + (error == null ? "ok" : "refusé") + ")");
    }

    private void onTick() {
        reconsider();
        if (!stopped && last != null && !last.ready.isEmpty()) {
            main.postDelayed(tickTask, TICK_MS);
        }
    }

    // ---- décision

    /** À chaque changement d'état utile : faut-il (et peut-on) poser la question ? Publie ensuite {@link #parleExpected}. */
    void reconsider() {
        decide();
        publishParle();
    }

    /** Raison fixe du silence en mode « à la demande » (1.42). */
    private static final String MODE_SILENCE = "mode à la demande";

    private void decide() {
        if (stopped || last == null) {
            return;
        }
        long now = now();
        CopilotQuiet.Inputs in = host.internalState(last);
        audioNormal = in.audioMode == CopilotQuiet.MODE_NORMAL;
        if (gate.phase() == PresenceGate.Phase.DELIVERING && !in.executing) {
            endDelivery(now);
        }
        if (last.ready.isEmpty()) {
            lastSilence = null;
            return;
        }
        String reason = CopilotQuiet.silenceReason(in);
        if (reason == null) {
            reason = PowerPolicy.copilotReason(PowerWatch.saver(), anyImportant(last));   // 1.48 (L7)
        }
        if (reason != null) {
            if (!reason.equals(lastSilence)) {
                Log.i(TAG, "copilote : silence (" + reason + ")");
                traceSilence(reason);
            }
            lastSilence = reason;
            return;
        }
        if (micModeNow() == MicMode.ON_DEMAND) {
            // 1.42, décision 3 : « à la demande », Jarvis ne pose pas la question ; le dossier attend un geste puis « parle ».
            // Reprise 2 : mode réel, service du mot d'éveil arrêté compris (sinon le micro court s'ouvrait sans geste).
            if (!MODE_SILENCE.equals(lastSilence)) {
                Log.i(TAG, "copilote : silence (" + MODE_SILENCE + ")");
            }
            lastSilence = MODE_SILENCE;
            return;
        }
        lastSilence = null;
        CopilotWatcher.Item item = gate.nextToAsk(true, now, AppSettings.copilotPerHour(context));
        if (item == null) {
            return;
        }
        candidate = item;
        watcher.fetchNow(this::onFreshCheck);
    }

    /** Sondage frais (wait=0) juste avant de parler : serveur libre, sans carte, dossier toujours prêt. */
    private void onFreshCheck(CopilotWatcher.Snapshot fresh) {
        if (stopped || gate.phase() != PresenceGate.Phase.CHECKING) {
            return;
        }
        long now = now();
        if (fresh != null) {
            last = fresh;
            gate.onSnapshot(fresh.boot, fresh.enabled, askable(fresh), fresh.preparing, askWindowMs(fresh), now);
        }
        String reason = fresh == null ? "serveur" : CopilotQuiet.silenceReason(host.internalState(fresh));
        if (reason == null && fresh != null) {
            reason = PowerPolicy.copilotReason(PowerWatch.saver(), anyImportant(fresh));
        }
        boolean ask = reason == null && gate.onFreshCheck(fresh, now);
        if (!ask) {
            if (gate.phase() == PresenceGate.Phase.CHECKING) {
                gate.onFreshCheck(null, now);
            }
            Log.i(TAG, "copilote : question non posée (" + (reason != null ? reason : "plus prêt ou serveur occupé")
                    + ")");
            return;
        }
        Log.i(TAG, "copilote : question posée (" + candidate.id + " rev " + candidate.rev + ")");
        CopilotTrace.shared().question(candidate.id);
        questionStarted = false;
        plan = new ParleWindowPlan.Plan(ParleWindowPlan.Mode.NONE, CopilotTrace.Why.AUCUNE);
        main.removeCallbacks(askTimeoutTask);
        main.postDelayed(askTimeoutTask, PresenceGate.ASK_TIMEOUT_MS);
        if (!host.sayQuestion(PresenceGate.question(AppSettings.addressForm(context)))) {
            main.removeCallbacks(askTimeoutTask);
            gate.onAskAborted(now);
        }
        publishParle();
    }

    /** La voix du service sort la question de sa file et va la dire. */
    void onQuestionStarted() {
        questionStarted = true;
        printLearned = VoiceprintStore.load(context, EnrollTarget.PRESENCE.file) != null;
        plan = windowPlan();
        if (plan.open()) {
            host.preparePresence(plan.mode);
        }
    }

    /**
     * 1.32 : la question est dite (ou en cours) et la fenêtre « parle » suivra par la veille : le service tient le micro
     * pendant la question pour que le bip parte à la fin de la voix. Lot B : seulement pour les modes STANDBY_* (le micro
     * court s'ouvre après la voix, jamais pendant). Fil principal seulement.
     */
    boolean presenceDue() {
        return WakeBus.wakeWordActive && questionStarted && plan.viaStandby() && gate.phase() == PresenceGate.Phase.ASKING;
    }

    /** Contrôle de dernière seconde refusé au moment de dire la question : comptée comme non posée. */
    void onQuestionWithdrawn(String reason) {
        Log.i(TAG, "copilote : question retirée (" + reason + ")");
        main.removeCallbacks(askTimeoutTask);
        gate.onAskAborted(now());
        publishParle();
    }

    /** La file de parole du service vient de se vider. */
    void onSpeechIdle() {
        if (stopped) {
            return;
        }
        if (gate.phase() != PresenceGate.Phase.ASKING) {
            reconsider();
            return;
        }
        main.removeCallbacks(askTimeoutTask);
        long now = now();
        if (!questionStarted) {
            gate.onAskAborted(now);
            reconsider();
            return;
        }
        plan = windowPlan();   // état relu : la veille a pu s'arrêter, un appel arriver, pendant la question
        gate.onAskSpoken(plan.open(), now);
        traceWindow(gate.phase() == PresenceGate.Phase.WINDOW, plan.why);
        if (gate.phase() == PresenceGate.Phase.WINDOW) {
            windowOpen = true;
            main.removeCallbacks(windowGuardTask);
            main.postDelayed(windowGuardTask, WINDOW_GUARD_MS);
            Log.i(TAG, "copilote : fenêtre « parle » demandée");
            host.openPresenceWindow(plan.mode);
        } else {
            Log.i(TAG, "copilote : question dite (chemin A seul)");
            logMuted();
        }
    }

    private void onAskTimeout() {
        if (gate.phase() == PresenceGate.Phase.ASKING) {
            Log.w(TAG, "copilote : question abandonnée (voix bloquée)");
            gate.onAskTimeout(now());
        }
    }

    /** Résultat de la fenêtre « parle » (posté par le fil audio, ou garde-fou). */
    void onPresenceResult(PresenceWindow.Result r) {
        onPresenceResult(r, null);
    }

    /**
     * Lot B : {@code refusalPhrase} est la phrase du contrôle de voix quand il a refusé le « parle » (REJECTED) : le cœur la
     * dit, le dossier reste livrable par « Hey Jarvis, parle ». Null : rien à dire.
     */
    void onPresenceResult(PresenceWindow.Result r, String refusalPhrase) {
        onPresenceResult(r, refusalPhrase, VoiceCheck.OFF);
    }

    /**
     * 1.57 : {@code voiceCheck} est l'attestation de voix de CE « parle » ({@link VoiceCheck}) ; elle part avec la livraison
     * seulement si la fenêtre a abouti (ACCEPTED), sinon « eteint ».
     */
    void onPresenceResult(PresenceWindow.Result r, String refusalPhrase, String voiceCheck) {
        if (stopped) {
            return;
        }
        windowOpen = false;
        main.removeCallbacks(windowGuardTask);
        if (gate.phase() != PresenceGate.Phase.WINDOW) {
            return;
        }
        if (r == PresenceWindow.Result.ACCEPTED && audioMode() != CopilotQuiet.MODE_NORMAL) {
            // Accord arrivé après le début d'un appel (rappel de mode encore en file) : traité comme interrompu.
            Log.i(TAG, "copilote : accord ignoré, appel en cours");
            r = PresenceWindow.Result.INTERRUPTED;
        }
        CopilotWatcher.Item item = gate.onWindowResult(r, now());
        Log.i(TAG, "copilote : fenêtre « parle » : " + r);
        CopilotTrace.shared().resultat(traceId(), resOf(r));
        if (item != null) {
            startDelivery(item, "presence", ParleWindowPlan.deliveryCheck(r, voiceCheck));
        } else if (r == PresenceWindow.Result.ACCEPTED) {
            // Sa voix vient d'être acceptée : jamais de silence.
            host.say(NOTHING_LEFT);
        } else {
            if (r == PresenceWindow.Result.REJECTED && refusalPhrase != null && !refusalPhrase.isEmpty()) {
                host.say(refusalPhrase);
            }
            logMuted();
        }
        reconsider();
    }

    /**
     * Lot B : la fenêtre n'a pas pu s'ouvrir (micro court refusé, modèle Vosk absent) : la trace corrige la ligne FENETRE
     * écrite à la fin de la voix, puis le résultat est INTERRUPTED. Sans effet hors phase WINDOW. Fil principal.
     */
    void onPresenceFailed(CopilotTrace.Why why) {
        if (stopped || gate.phase() != PresenceGate.Phase.WINDOW) {
            return;
        }
        Log.i(TAG, "copilote : fenêtre « parle » non ouverte (" + why.name().toLowerCase(java.util.Locale.ROOT) + ")");
        CopilotTrace.shared().fenetre(traceId(), false, why);
        onPresenceResult(PresenceWindow.Result.INTERRUPTED, null);
    }

    /** 1.33 : republie l'attente d'un « parle » d'après la porte (fil principal). */
    private void publishParle() {
        parleUntil = stopped ? 0 : gate.parleExpectedUntil(now());
        parleReady = !stopped && gate.parleReady();
    }

    /** 1.42 : sans mot d'éveil, un « parle » dit après un geste est vérifié si un dossier est prêt. Lisible depuis le fil de veille. */
    boolean dossierReady() {
        return parleReady;
    }

    /**
     * 1.33 : vrai si une commande captée juste après le mot d'éveil peut être un « parle » à vérifier sur l'audio : une
     * question a été posée il y a moins de {@code copilot_ask_window_s} et un dossier est prêt. Lisible depuis le fil de veille.
     */
    boolean parleExpected() {
        return now() <= parleUntil;
    }

    /** Chemin A (« Jarvis, parle ») ; vrai si la commande est consommée. */
    boolean onWakeCommand(String command, String voiceCheck) {
        if (stopped) {
            return false;
        }
        PresenceGate.Command c = gate.onWakeCommand(command, now());
        publishParle();
        switch (c.kind) {
            case DELIVER:
                windowOpen = false;
                main.removeCallbacks(windowGuardTask);
                main.removeCallbacks(askTimeoutTask);
                startDelivery(c.item, "wake", voiceCheck);
                return true;
            case PREPARING:
                Log.i(TAG, "copilote : chemin A, dossier en préparation (" + gate.preparing() + ")");
                host.say(c.say);
                return true;
            default:
                return false;
        }
    }

    private void startDelivery(CopilotWatcher.Item item, String via, String voiceCheck) {
        deliveringId = item.id;
        Log.i(TAG, "copilote : livraison " + item.id + " (" + via + ", voix " + VoiceCheck.clean(voiceCheck) + ")");
        main.removeCallbacks(deliveryGuardTask);
        main.postDelayed(deliveryGuardTask, DELIVERY_GUARD_MS);
        host.deliver(item.id, via, voiceCheck);
    }

    private void endDelivery(long now) {
        main.removeCallbacks(deliveryGuardTask);
        gate.onDelivered(now);
        deliveringId = "";
    }

    private void onDeliveryGuard() {
        if (gate.phase() == PresenceGate.Phase.DELIVERING) {
            Log.w(TAG, "copilote : livraison sans fin signalée, porte libérée");
            endDelivery(now());
        }
    }

    /** Résultat HTTP de la livraison (aucun contenu). */
    void onDeliveryStatus(String via, int status, String state) {
        Log.i(TAG, "copilote : livraison " + deliveringId + " (" + via + ") statut " + status
                + (state == null || state.isEmpty() ? "" : " " + state));
        CopilotTrace.shared().livraison(deliveringId, status);
    }

    /** « Jarvis, stop », STOP de la page, mot d'éveil, bouton micro, commande à la page, nouvelle exécution. */
    void cancelQuestion() {
        if (stopped) {
            return;
        }
        PresenceGate.Phase phase = gate.phase();
        long now = now();
        if (phase == PresenceGate.Phase.ASKING && !questionStarted) {
            gate.onAskAborted(now);
        } else {
            gate.cancel(now);
        }
        main.removeCallbacks(askTimeoutTask);
        if (phase == PresenceGate.Phase.WINDOW) {
            main.removeCallbacks(windowGuardTask);
        }
        windowOpen = false;
        if (phase != PresenceGate.Phase.IDLE && phase != PresenceGate.Phase.DELIVERING) {
            Log.i(TAG, "copilote : question annulée (" + phase + ")");
        }
    }

    /** Mot d'éveil confirmé, bouton micro, page au premier plan : lève le mutisme. */
    void onUserGesture() {
        String line = CopilotKinds.unmuteLine(gate.muted(), gate.pcMuted());
        if (line != null) {
            Log.i(TAG, line);
        }
        gate.onUserGesture();
    }

    /** Fenêtre « parle » demandée ou ouverte (lecture volatile, tout fil). */
    boolean windowPending() {
        return windowOpen;
    }

    /** Mode audio normal (pas d'appel) ; relu à chaque appel sous API 31 (pas d'écouteur de mode). Tout fil. */
    boolean audioModeNormal() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            audioNormal = audioMode() == CopilotQuiet.MODE_NORMAL;
        }
        return audioNormal;
    }

    boolean deviceLocked() {
        return LockSync.assumedLocked(keyguard != null, keyguard != null && keyguard.isDeviceLocked());
    }

    PresenceGate.Phase phase() {
        return gate.phase();
    }

    // ---- état du téléphone (aucune permission)

    int audioMode() {
        return audio == null ? CopilotQuiet.MODE_NORMAL : audio.getMode();
    }

    int ringerMode() {
        return audio == null ? CopilotQuiet.RINGER_MODE_NORMAL : audio.getRingerMode();
    }

    int interruptionFilter() {
        return notifications == null ? 0 : notifications.getCurrentInterruptionFilter();
    }

    /** Contrôle de dernière seconde : null = peut parler. Le réglage quiet_vibrate est relu à chaque fois. */
    String phoneReasonNow() {
        return CopilotQuiet.phoneReason(audioMode(), ringerMode(), interruptionFilter(), quietVibrate());
    }

    /** Réglage {@code quiet_vibrate} (relu à chaud). */
    boolean quietVibrate() {
        return AppSettings.quietVibrate(context);
    }

    private static long askWindowMs(CopilotWatcher.Snapshot s) {
        return s.askWindowS > 0 ? s.askWindowS * 1000L : PresenceGate.DEFAULT_ASK_WINDOW_MS;
    }

    /**
     * Plan de la fenêtre « parle » (lot B) : {@link ParleWindowPlan#decide}. Économiseur de batterie ou fenêtre coupée à la
     * compilation : fermée. Veille tenue = mot d'éveil actif ET fil de veille vivant ; micro pris = écoute, capture, carte,
     * bouton micro ou séance sans mot d'éveil.
     */
    private ParleWindowPlan.Plan windowPlan() {
        MicMode mode = micModeNow();
        boolean unlocked = mode == MicMode.CONDITIONAL && screenUnlockedNow();
        return ParleWindowPlan.decide(Config.PRESENCE_WINDOW_ENABLED, PowerWatch.saver(),
                ParleWindowPlan.micModeAllows(mode, unlocked), host.standbyRunning(), printLearned, audioModeNormal(),
                host.micTaken());
    }

    /** Mode du micro en vigueur : celui du service du mot d'éveil s'il tourne, sinon le dernier vu du serveur (cache). */
    private MicMode micModeNow() {
        return ParleWindowPlan.effectiveMicMode(WakeBus.serviceRunning, WakeBus.micMode,
                AppSettings.listenModeSeen(context));
    }

    /** Écran allumé et sans verrou (règle de MicPlan.Screen) ; lecture impossible : verrouillé (côté sûr). */
    private boolean screenUnlockedNow() {
        try {
            return DeviceLockReporter.screenNow(context).unlockedOn;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void logMuted() {
        String line = CopilotKinds.muteLine(gate.muted(), gate.pcMuted());
        if (line != null) {
            Log.i(TAG, line);
        }
        noteUnanswered();
    }

    // ---- 1.48 : trace durable du copilote (L9), économiseur (L7), deux questions sans réponse (L9)

    /** Dossiers vus prêts (id et rev) dont la ligne PRET est déjà écrite : bornée, jamais de texte. */
    private final java.util.LinkedHashSet<String> tracedReady = new java.util.LinkedHashSet<>();
    private boolean waitingNoticeShown;

    private void tracePrets(CopilotWatcher.Snapshot s) {
        long now = now();
        for (CopilotWatcher.Item item : s.ready) {
            if (tracedReady.add(item.id + ":" + item.rev)) {
                CopilotTrace.shared().pret(item.id, item.rev, item.ageMs(now) / 1000L);
                if (tracedReady.size() > 64) {
                    tracedReady.remove(tracedReady.iterator().next());
                }
            }
        }
    }

    private String traceId() {
        return candidate == null ? "" : candidate.id;
    }

    private void traceSilence(String reason) {
        if (last == null) {
            return;
        }
        for (CopilotWatcher.Item item : last.ready) {
            CopilotTrace.shared().silence(item.id, CopilotTrace.Silence.of(reason));
        }
    }

    /** FENETRE ouverte=oui|non raison=<raison du plan> : veille_arretee = micro propre, empreinte_absente = grammaire seule. */
    private void traceWindow(boolean opened, CopilotTrace.Why why) {
        CopilotTrace.shared().fenetre(traceId(), opened, why);
    }

    private static CopilotTrace.Res resOf(PresenceWindow.Result r) {
        if (r == null) {
            return CopilotTrace.Res.INTERRUPTED;
        }
        switch (r) {
            case ACCEPTED:
                return CopilotTrace.Res.ACCEPTED;
            case NOTHING:
                return CopilotTrace.Res.NOTHING;
            case REJECTED:
                return CopilotTrace.Res.REJECTED;
            default:
                return CopilotTrace.Res.INTERRUPTED;
        }
    }

    /** Dossiers que la porte peut poser : en économiseur seulement ceux de niveau `important` (pas le plus ancien venu). */
    static java.util.List<CopilotWatcher.Item> askable(CopilotWatcher.Snapshot s) {
        return PowerPolicy.askable(PowerWatch.saver(), s.ready, item -> item.important);
    }

    private static boolean anyImportant(CopilotWatcher.Snapshot s) {
        if (s == null) {
            return false;
        }
        for (CopilotWatcher.Item item : s.ready) {
            if (item.important) {
                return true;
            }
        }
        return false;
    }

    /** 2 questions sans réponse : une notification silencieuse « N messages en attente » (une par entrée en sourdine). */
    private void noteUnanswered() {
        boolean muted = gate.muted();
        int waiting = last == null ? 0 : last.ready.size();
        if (UnansweredPolicy.shouldNotify(waitingNoticeShown, muted, waiting)) {
            waitingNoticeShown = true;
            WakeNotifier.showWaiting(context, UnansweredPolicy.text(waiting));
            CopilotTrace.shared().sourdine(last.ready.get(0).id, waiting);
        } else if (!muted && waitingNoticeShown) {
            waitingNoticeShown = false;
            WakeNotifier.clearWaiting(context);
        }
    }

    private void registerModeListener() {
        if (audio == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return;
        }
        Executor onMain = main::post;
        AudioManager.OnModeChangedListener listener = this::onModeChanged;
        try {
            audio.addOnModeChangedListener(onMain, listener);
            modeListener = listener;
        } catch (RuntimeException e) {
            Log.w(TAG, "copilote : écouteur de mode audio refusé (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void unregisterModeListener() {
        if (modeListener != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                audio.removeOnModeChangedListener((AudioManager.OnModeChangedListener) modeListener);
            } catch (RuntimeException e) {
                Log.w(TAG, "copilote : retrait de l'écouteur de mode : " + e.getClass().getSimpleName());
            }
            modeListener = null;
        }
    }

    /** Appel (sonnerie, appel, VoIP) : la question en cours se tait, la fenêtre se ferme (fil audio, à son prochain bloc). */
    private void onModeChanged(int mode) {
        audioNormal = mode == CopilotQuiet.MODE_NORMAL;
        if (stopped || audioNormal) {
            return;
        }
        PresenceGate.Phase phase = gate.phase();
        if (phase == PresenceGate.Phase.ASKING && questionStarted) {
            Log.i(TAG, "copilote : question coupée (appel)");
            cancelQuestion();
            host.stopQuestionVoice();
        } else if (phase == PresenceGate.Phase.ASKING || phase == PresenceGate.Phase.CHECKING
                || phase == PresenceGate.Phase.WINDOW) {
            // WINDOW : un résultat tardif (vérification déjà lancée) tombera sur phase != WINDOW et sera ignoré.
            cancelQuestion();
        }
    }

    private static long now() {
        return SystemClock.elapsedRealtime();
    }
}
