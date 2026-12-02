package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Queue;

/**
 * Voix du service (une phrase à la fois), déplacée à l'identique depuis {@code WakeService} (1.48, lot A) : elle vit dans
 * le cœur et parle mot d'éveil coupé. Ce qui touche au micro (pause de la veille, écoute de suite, fenêtre oui/non) est
 * confié au client attaché, aux mêmes endroits qu'avant ; l'ordre de la queue de {@link #sayNext} est gardé (écoute de
 * suite demandée AVANT que la parole soit marquée finie). Fil principal ; {@link #sayingNow()} se lit de tout fil.
 */
final class CoreVoice {
    private static final String TAG = "ClovisWake";
    private static final long SAY_MS_PER_CHAR = 90;
    private static final long SAY_GUARD_MIN_MS = 8000;
    private static final long SAY_GUARD_MAX_MS = 120000;

    private final ClovisCore core;
    private final Context context;
    private final Handler main;
    private final ServiceVoice voice;
    private final Queue<String> sayQueue = new ArrayDeque<>();
    private final Runnable sayGuardTask = this::onSayGuard;
    // Lu aussi par le fil du micro du client (pause de la veille) : volatile.
    private volatile boolean sayingNow;
    /** 1.51 : le topo du matin joue (pas en pause). Compte comme une parole de Clovis pour le micro, jamais pour la file. */
    private volatile boolean topoPlaying;
    private int sayToken;
    /** Fin de la dernière phrase (rappel du moteur) ; 0 tant qu'elle parle. */
    private long voiceEndedAt;
    private boolean released;

    CoreVoice(ClovisCore core, Context context, Handler main) {
        this.core = core;
        this.context = context;
        this.main = main;
        this.voice = new ServiceVoice(context);
    }

    // ---- lecture

    boolean sayingNow() {
        return sayingNow || topoPlaying;
    }

    /** Une voix de Clovis parle ou va parler (service ou page), ou le topo joue. */
    boolean isDefaultNameSpeaking() {
        return sayingNow || !sayQueue.isEmpty() || WakeBus.activitySpeaking || topoPlaying;
    }

    /** La voix du service parle, prépare ou a une phrase en file, ou le topo joue (crochet {@code isServiceSpeaking}). */
    boolean isServiceSpeaking() {
        return !released && (sayingNow || !sayQueue.isEmpty() || voice.isSpeaking() || topoPlaying);
    }

    /** 1.51 : une VRAIE voix de Clovis (service ou page), le topo exclu. */
    boolean isTtsSpeaking() {
        return !released && (sayingNow || !sayQueue.isEmpty() || voice.isSpeaking()) || WakeBus.activitySpeaking;
    }

    /**
     * 1.51 : le topo démarre ou s'arrête de jouer. Même règle que la parole de Clovis : le micro de veille se ferme au début
     * ({@code onSpeechStart}) et reprend à la fin ({@code onSpeechIdle}), sauf si une phrase de Clovis est en cours (sa
     * propre fin le fera). Fil principal.
     */
    void setTopoPlaying(boolean playing) {
        if (topoPlaying == playing) {
            return;
        }
        topoPlaying = playing;
        BargeIn.noteTopo(playing);
        if (released) {
            return;
        }
        CoreMicClient client = core.client();
        if (playing) {
            if (client != null) {
                client.onSpeechStart();
            }
            return;
        }
        if (!sayingNow && sayQueue.isEmpty()) {
            if (client != null) {
                client.onSpeechIdle();
            }
            CopilotCoordinator copilot = core.copilot();
            if (copilot != null) {
                copilot.onSpeechIdle();
            }
        }
    }

    boolean ready() {
        return !released;
    }

    // ---- gestes élémentaires (les appelants gardent l'ordre de leurs séquences d'avant)

    void clearQueue() {
        sayQueue.clear();
    }

    void markIdle() {
        sayingNow = false;
    }

    void stopEngine() {
        voice.stop();
        topoSilence();
    }

    /** 1.51 : appui long, STOP ou Silence : le topo se met en pause (cause « appui »). */
    private void topoSilence() {
        TopoCoordinator topo = core.topo();
        if (topo != null) {
            topo.onSilence();
        }
    }

    void cancelGuard() {
        main.removeCallbacks(sayGuardTask);
    }

    /** File vidée, parole marquée finie, moteur coupé (séquence de beginRun, de la page et de l'écoute muette). */
    void silence() {
        sayQueue.clear();
        sayingNow = false;
        voice.stop();
        topoSilence();
    }

    /** Question du copilote retirée : file vidée, moteur coupé, puis suite normale (ServiceSide.stopServiceVoice d'avant). */
    void stopQuestionVoice() {
        sayQueue.clear();
        voice.stop();
        sayNext();
    }

    void release() {
        released = true;
        main.removeCallbacks(sayGuardTask);
        sayQueue.clear();
        sayingNow = false;
        voice.release();
        topoPlaying = false;
        BargeIn.noteTopo(false);
    }

    // ---- parole

    void say(String text) {
        if (released || WakeBus.listening) {
            return;
        }
        if (text != null && !text.trim().isEmpty()) {
            BargeIn.noteSpeech(text, AppSettings.assistantName(context));   // 1.66 : posé AVANT la parole
            sayQueue.add(text);
        }
        if (!sayingNow) {
            sayNext();
        }
    }

    private void sayNext() {
        main.removeCallbacks(sayGuardTask);
        if (released) {
            return;
        }
        CoreMicClient client = core.client();
        CopilotBridge bridge = core.bridge();
        String next = sayQueue.poll();
        if (next == null) {
            if (sayingNow) {
                long end = voiceEndedAt > 0 ? voiceEndedAt : SystemClock.elapsedRealtime();
                WakeBus.followUpTiming.onSpeechEnd(end, FollowUpTiming.PATH_SERVICE);
            }
            if (client != null) {
                // Demandée AVANT de marquer la parole finie : le fil qui tient le micro bascule droit en capture.
                client.onSpeechEnding(voice.wasCutByCall());   // 1.45 : coupée par un appel = STOP, pas d'écoute
            }
            sayingNow = false;
            if (client != null) {
                client.onSpeechIdle();
            }
            CopilotCoordinator copilot = core.copilot();
            if (copilot != null) {
                copilot.onSpeechIdle();
            }
            return;
        }
        if (bridge != null && !bridge.mayStartSpeech(next)) {
            sayNext();
            return;
        }
        sayingNow = true;
        TopoCoordinator topo = core.topo();
        if (topo != null) {
            topo.onClovisSpeechStart();
        }
        if (client != null) {
            client.onSpeechStart();
        }
        final int token = ++sayToken;
        long guardMs = Math.max(SAY_GUARD_MIN_MS, Math.min(SAY_GUARD_MAX_MS, next.length() * SAY_MS_PER_CHAR));
        main.postDelayed(sayGuardTask, guardMs);
        voiceEndedAt = 0;
        voice.speak(next, () -> {
            // Fin notée sur le fil du moteur : instant de référence du journal de l'écoute de suite.
            long end = SystemClock.elapsedRealtime();
            main.post(() -> {
                if (!released && sayingNow && token == sayToken) {
                    voiceEndedAt = end;
                    sayNext();
                }
            });
        });
    }

    /** Aucun rappel de fin dans le délai estimé : on coupe la voix et on passe à la suite, la veille ne reste pas en pause. */
    private void onSayGuard() {
        if (released || !sayingNow) {
            return;
        }
        Log.w(TAG, "parole sans fin signalée : reprise forcée");
        voice.stop();
        sayNext();
    }
}
