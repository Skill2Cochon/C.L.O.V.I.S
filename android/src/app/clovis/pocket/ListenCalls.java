package app.clovis.pocket;

import android.app.KeyguardManager;
import android.content.Context;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;

import app.clovis.pocket.CallPrompt.Act;
import app.clovis.pocket.CallPrompt.Button;
import app.clovis.pocket.CallPrompt.Decision;
import app.clovis.pocket.CallPrompt.Listen;
import app.clovis.pocket.CallPrompt.Obs;
import app.clovis.pocket.CallPrompt.Start;

/**
 * Appels, côté Android (1.36, lot 4) : lit le téléphone (mode audio, avis d'appel, accessibilité, réglages), donne
 * l'observation à {@link CallPrompt} et exécute sa décision (fenêtres de {@link CallOverlay}, démarrage ou notification
 * par le pilote). Aucune règle ici : tout est dans la machine pure. Tourne sur le fil principal, seulement tant que
 * l'écoute est allumée et qu'au moins une appli est choisie ; sinon aucun sondage, aucune fenêtre. Journal : états,
 * actions et nombres seulement, jamais un paquet, un numéro ni un nom.
 */
final class ListenCalls implements ListenOfferWatch.Poller, CallOverlay.Buttons {
    private static final String TAG = "ClovisListen";

    /** Ce que le pilote offre aux appels (n'importe quel fil sauf mention). */
    interface Driver {
        ListenSettings settings();

        /** État de l'écoute vu par la pastille. */
        Listen callListen();

        /** Session audio du micro de l'écoute, -1 si fermé. */
        int micSession();

        /** Poste le démarrage d'une écoute d'appel ; l'issue revient par {@link #started}. */
        void startCall(ListenState.Origin origin);

        /** Notification de repli « Écouter cet appel ? » (fenêtre impossible). */
        void offerCall();

        void cancelOffer();

        /** Relit les réglages au serveur (fil d'E/S). */
        void refreshSettings();

        /**
         * 1.48 (lot A) : transcripteur de l'appel voulu (sonnerie ou appel en cours d'un appel écouté) ou rendu (fin
         * d'appel). Vide par défaut.
         */
        default void callStt(boolean wanted) {
        }
    }

    private final Handler main;
    private final AudioManager audio;
    private final KeyguardManager keyguard;
    private final Driver driver;
    private final CallOverlay overlay;
    private final ListenOfferWatch watch;
    private CallPrompt prompt = CallPrompt.start();
    private ListenOfferGate gate = ListenOfferGate.start();
    private AudioManager.AudioRecordingCallback recording;
    private boolean windowRefused;
    private long refreshAskedMs;
    private long recChangedMs;
    private CallPrompt.St lastLogged = CallPrompt.St.NONE;
    private CallPrompt.St lastTraced = CallPrompt.St.NONE;
    private int lastTracedMode = AudioManager.MODE_NORMAL;
    private volatile long settingsAppliedMs;
    private volatile Start outcome = Start.NONE;
    private volatile boolean silenced;
    private final Context appContext;
    private Object modeListener;

    ListenCalls(Handler main, Context context, Driver driver) {
        this.main = main;
        this.appContext = context.getApplicationContext();
        this.audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        this.keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
        this.driver = driver;
        this.overlay = new CallOverlay(this);
        this.watch = new ListenOfferWatch(main, this);
        ListenHub.calls = this;
    }

    // ------------------------------------------------------------------ cycle de vie

    /** Réglages changés (tout fil) : démarre ou arrête le sondage ; éteint, tout est retiré. */
    void update(ListenSettings s) {
        boolean wanted = s.enabled && !s.apps.isEmpty();
        main.post(() -> {
            if (wanted && !watch.active()) {
                prompt = CallPrompt.start();
                gate = ListenOfferGate.start();
                watchRecording(true);
                watchMode(true);
                watch.start();
            } else if (!wanted && watch.active()) {
                stopAll();
            }
        });
    }

    /** Les réglages viennent d'être relus (fil d'E/S) : la case « Activer par défaut » est à jour. */
    void settingsApplied() {
        settingsAppliedMs = SystemClock.elapsedRealtime();
        poke();
    }

    /** Issue d'un ordre de démarrage (fil de la boucle). */
    void started(Start result) {
        outcome = result;
        poke();
    }

    void poke() {
        main.post(watch::poke);
    }

    void shutdown() {
        // Reprise 2 : déjà sur le fil principal (ClovisCore.stop), stopAll tourne tout de suite. Posté, il serait effacé
        // par le removeCallbacksAndMessages(null) du cœur juste après : écouteurs restés inscrits, bail CALL jamais rendu.
        if (android.os.Looper.myLooper() == main.getLooper()) {
            stopAll();
        } else {
            main.post(this::stopAll);
        }
        if (ListenHub.calls == this) {
            ListenHub.calls = null;
        }
    }

    private void stopAll() {
        watch.stop();
        watchRecording(false);
        watchMode(false);
        if (CallListenPolicy.up(CallListenService.running(), serviceRequested)) {
            CallListenService.end(appContext);
        }
        serviceRequested = false;
        sttFor(false);
        prompt = CallPrompt.start();
        overlay.detach();
        driver.cancelOffer();
    }

    // ------------------------------------------------------------------ observation et décision

    @Override
    public boolean poll() {
        ListenSettings s = driver.settings();
        CallNotices notices = ListenHub.callNotices();
        int mode = audio == null ? AudioManager.MODE_NORMAL : audio.getMode();
        String pkg = notices.callPackage(System.currentTimeMillis(), ListenTuning.CALL_ATTRIB_MS);   // son avis, ou rien
        Obs o = new Obs();
        o.nowMs = SystemClock.elapsedRealtime();
        o.mode = mode;
        o.noticePresent = !notices.isEmpty();
        o.listed = s.apps.contains(pkg);
        o.ringFresh = notices.freshRinging(pkg, System.currentTimeMillis(), ListenTuning.RING_FRESH_MS);
        o.enabled = s.enabled;
        o.auto = s.autoCall();
        o.a11y = ClovisAccessibilityService.connected();
        o.locked = LockSync.assumedLocked(keyguard != null, keyguard != null && keyguard.isKeyguardLocked());
        o.listen = driver.callListen();
        o.start = outcome;
        o.refreshDone = refreshAskedMs == 0 || settingsAppliedMs >= refreshAskedMs
                || o.nowMs - refreshAskedMs >= ListenTuning.REFRESH_WAIT_MS;
        o.windowRefused = windowRefused;
        o.recChangedMs = recChangedMs;
        o.silenced = silenced;
        Decision x = prompt.observe(o);
        windowRefused = false;
        traceCall(x, o, notices.size());
        act(x, o, s, pkg);
        boolean promptBusy = prompt.state() != CallPrompt.St.NONE;
        boolean callActive = CallListenPolicy.callActive(mode, !notices.isEmpty(), promptBusy);
        if (!callActive) {
            serviceRefused = false;   // l'appel est fini : un nouvel appel aura de nouveau droit à un essai
        }
        // Le service micro et le coup d'œil de 1,5 s ne servent que pour un appel qu'on écoute vraiment (appli choisie
        // ou pastille en cours) : un appel vocal Discord ou WhatsApp non choisi ne déclenche ni l'un ni l'autre.
        boolean relevant = callActive && (o.listed || promptBusy);
        serviceFor(s.enabled, relevant);
        sttFor(CallListenPolicy.sttAtRing(s.enabled, relevant));
        return relevant;
    }

    private boolean sttHeld;   // bail CALL du transcripteur pris (1.48, lot A)

    /** 1.48 (lot A) : bail CALL pris dès la sonnerie d'un appel écouté, rendu à la fin de l'appel. Fil principal. */
    private void sttFor(boolean wanted) {
        if (wanted != sttHeld) {
            sttHeld = wanted;
            driver.callStt(wanted);
        }
    }

    private boolean serviceRequested;   // démarrage demandé à Android, pas forcément encore exécuté (asynchrone)
    private boolean serviceRefused;   // Android a refusé le service pour cet appel : un seul essai, une seule ligne REFUS

    /** 1.48 (L4) : service de premier plan court, la durée d'un appel seulement. */
    private void serviceFor(boolean enabled, boolean callActive) {
        boolean up = CallListenPolicy.up(CallListenService.running(), serviceRequested);
        switch (CallListenPolicy.service(enabled, callActive, up)) {
            case START:
                if (!serviceRefused) {
                    if (CallListenService.begin(appContext)) {
                        serviceRequested = true;
                    } else {
                        serviceRefused = true;
                    }
                }
                break;
            case STOP:
                CallListenService.end(appContext);   // aussi quand l'appel a fini avant le démarrage réel du service
                serviceRequested = false;
                break;
            default:
                break;
        }
    }

    /** 1.48 (L4) : changement du mode audio (sonnerie, appel, fin) = un coup d'œil, sans aucun sondage. */
    private void watchMode(boolean on) {
        if (audio == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
            return;
        }
        try {
            if (on && modeListener == null) {
                AudioManager.OnModeChangedListener listener = mode -> main.post(watch::poke);
                audio.addOnModeChangedListener(main::post, listener);
                modeListener = listener;
            } else if (!on && modeListener != null) {
                audio.removeOnModeChangedListener((AudioManager.OnModeChangedListener) modeListener);
                modeListener = null;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "appel : écouteur de mode audio refusé (" + e.getClass().getSimpleName() + ")");
            modeListener = null;
        }
    }

    /** 1.47 : une ligne durable à chaque changement d'état ou de mode audio (jamais un nom d'appli ni un numéro). */
    private void traceCall(Decision x, Obs o, int notices) {
        CallPrompt.St st = x.next.state();
        if (st == lastTraced && o.mode == lastTracedMode) {
            return;
        }
        lastTraced = st;
        lastTracedMode = o.mode;
        ListenTrace.shared().appel(st, x.act, o.mode, notices, o.listed, o.ringFresh, o.a11y, o.locked, o.auto,
                o.windowRefused, o.start);
    }

    private void act(Decision x, Obs o, ListenSettings s, String pkg) {
        prompt = x.next;
        if (prompt.state() != lastLogged) {
            lastLogged = prompt.state();
            Log.i(TAG, "appel : " + lastLogged + (x.act == Act.NONE ? "" : " (" + x.act + ")"));
        }
        switch (x.act) {
            case REFRESH:
                refreshAskedMs = o.nowMs;
                driver.refreshSettings();
                break;
            case START_PROMPT:
                outcome = Start.NONE;
                driver.startCall(ListenState.Origin.CALL_PROMPT);
                break;
            case START_AUTO:
                outcome = Start.NONE;
                driver.startCall(ListenState.Origin.CALL_AUTO);
                break;
            case OFFER_NOTIFICATION:
                ListenOfferGate.Step step = gate.step(o.mode, pkg, ListenRules.none().withApps(s.apps));
                gate = step.next;
                if (step.act == ListenOfferGate.Act.OFFER) {
                    driver.offerCall();
                }
                break;
            case CANCEL_OFFER:
                gate = ListenOfferGate.start();
                driver.cancelOffer();
                break;
            default:
                break;
        }
        boolean shade = x.show != CallPrompt.Show.NONE && !o.locked && shadeOnTop();
        if (!overlay.render(x.show, shade)) {
            windowRefused = true;       // reliée mais refusée : la machine le lit à la prochaine observation (une fois)
            if (OverlayRetry.pokeAfterRefusal(prompt.state())) {
                main.post(watch::poke);  // jamais ailleurs : sinon ajout refusé, coup d'œil, ajout refusé... sans pause
            }
        }
    }

    private boolean shadeOnTop() {
        ClovisAccessibilityService svc = ClovisAccessibilityService.current();
        return svc != null && svc.systemUiOnTop();
    }

    // ------------------------------------------------------------------ boutons de la pastille (fil principal)

    @Override
    public void transcribe() {
        // Appui direct de l'utilisateur sur « Transcrire » : retente le service micro (autorisé par Android 14/15 sur geste)
        if (!CallListenService.running()) {
            serviceRefused = false;
            if (CallListenService.begin(appContext)) {
                serviceRequested = true;
            }
        }
        press(Button.TRANSCRIBE);
    }

    @Override
    public void no() {
        press(Button.NO);
    }

    private void press(Button b) {
        if (!watch.active()) {
            return;
        }
        int mode = audio == null ? AudioManager.MODE_NORMAL : audio.getMode();
        Decision x = prompt.press(b, mode, SystemClock.elapsedRealtime());
        Obs o = new Obs();
        o.nowMs = SystemClock.elapsedRealtime();
        o.mode = mode;
        // écran verrouillé = aussi systemui : pas de « volet »
        o.locked = LockSync.assumedLocked(keyguard != null, keyguard != null && keyguard.isKeyguardLocked());
        act(x, o, driver.settings(), ListenHub.callPackageName());
    }

    // ------------------------------------------------------------------ enregistrement (anneau)

    /** Changement d'enregistrement : le rond revient à sa place d'attente ; Clovis rendu muet : pas d'anneau. */
    private void watchRecording(boolean on) {
        if (audio == null) {
            return;
        }
        try {
            if (!on) {
                if (recording != null) {
                    audio.unregisterAudioRecordingCallback(recording);
                    recording = null;
                }
                silenced = false;
                return;
            }
            if (recording == null) {
                recording = new AudioManager.AudioRecordingCallback() {
                    @Override
                    public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                        recChangedMs = SystemClock.elapsedRealtime();
                        main.post(watch::poke);
                        int mine = driver.micSession();
                        boolean mute = false;
                        for (AudioRecordingConfiguration c : configs) {
                            mute |= mine > 0 && c.getClientAudioSessionId() == mine && c.isClientSilenced();
                        }
                        silenced = mute;
                    }
                };
                audio.registerAudioRecordingCallback(recording, main);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "appel : suivi de l'enregistrement refusé (" + e.getClass().getSimpleName() + ")");
            recording = null;
        }
    }

    // ------------------------------------------------------------------ forme d'essai (adb)

    /** Montre une forme seule quelques secondes. Refus : écoute éteinte, fenêtre d'appel montrée, sans accessibilité. */
    boolean probe(String mode, RingPlacement.Input in, int seconds) {
        if (!driver.settings().enabled) {
            Log.i(TAG, "forme d'essai : écoute éteinte");
            return false;
        }
        if (!ClovisAccessibilityService.connected()) {
            Log.i(TAG, "forme d'essai : pas d'accessibilité");
            return false;
        }
        boolean ok = overlay.probe(mode, in, seconds);
        Log.i(TAG, ok ? "forme d'essai mode " + mode + " x " + Math.round(in.dxPortraitDp) + " y "
                + Math.round(in.dyDp) + " diamètre " + Math.round(in.dotDiameterDp) + " rotation " + in.rotation
                : "forme d'essai : refusée");
        return ok;
    }
}
