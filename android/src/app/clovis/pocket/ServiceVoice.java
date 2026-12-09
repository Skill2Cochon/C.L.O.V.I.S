package app.clovis.pocket;

import android.content.Context;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.io.File;
import java.util.List;

/** Voix du service d'éveil : même réglages que l'app. Fil principal uniquement (sauf rappels du moteur). */
final class ServiceVoice {
    /** Appelé (fil quelconque) quand la file de parole est entièrement terminée ou interrompue. */
    interface Finished {
        void onFinished();
    }

    private final Context context;
    private final VoiceSettings settings;

    private TextToSpeech tts;
    private boolean ready;
    private boolean failed;
    private String pendingText;
    private int pendingMine;
    private Finished pendingCallback;
    private volatile int generation;
    private volatile boolean speaking;
    /** Niveau de la voix pour la Couronne (seulement si la page est au premier plan). */
    private final VoiceLevelProbe level;
    /** 1.45 : flux de la voix (réglage voice_stream et replis), décidé à chaque morceau ; coupe sur un appel (règle 7 bis). */
    private final VoiceRoute route;
    private final CloudSpeechClient cloud;
    /** 1.45 : la dernière phrase a été coupée par un appel (règle 7 bis) ; remis à faux à la phrase suivante et à stop(). */
    private volatile boolean cutByCall;

    ServiceVoice(Context context) {
        this.context = context.getApplicationContext();
        this.settings = new VoiceSettings(context);
        this.level = new VoiceLevelProbe(this.context);
        this.route = new VoiceRoute(this.context, () -> speaking);
        this.cloud = new CloudSpeechClient(this.context);
    }

    boolean isSpeaking() {
        return speaking;
    }

    /**
     * Vrai si la dernière phrase a été coupée par un appel ou une sonnerie entrante : comme après un STOP, aucune écoute
     * de suite ne s'ouvre derrière elle (pas de bip ni de micro ouvert sur la sonnerie).
     */
    boolean wasCutByCall() {
        return cutByCall;
    }

    void speak(String text, Finished finished) {
        if (text == null || text.trim().isEmpty()) {
            if (finished != null) {
                finished.onFinished();
            }
            return;
        }
        WakeBus.noteClovisSpeaking();   // l'échantillon du topo (version 0) se tait quand Clovis parle
        trace(WakeBus.voiceTrace.onSpeakRequested(VoiceTrace.VOICE_SERVICE, SystemClock.elapsedRealtime(),
                tts != null && ready));
        cloud.stop();
        final int mine = ++generation;
        speaking = true;
        cutByCall = false;
        // 1.45 : la question du copilote est la seule phrase que le service dit de lui-même (« spontané »).
        route.begin(PresenceGate.isQuestion(text), () -> cutByRoute(mine, finished));
        cloud.fetch(text, settings.rate(), AppLocale.lang(context), mine, new CloudSpeechClient.Callback() {
            @Override
            public void onReady(File mp3File) {
                if (mine != generation) {
                    CloudSpeechClient.deleteFile(mp3File);
                    return;
                }
                boolean started = cloud.play(mp3File, route.next(), () -> {
                    trace(WakeBus.voiceTrace.onFirstSound(VoiceTrace.VOICE_SERVICE, SystemClock.elapsedRealtime()));
                    level.onSpeechStart();
                }, () -> {
                    if (mine == generation) {
                        trace(WakeBus.voiceTrace.onSpeechDone(VoiceTrace.VOICE_SERVICE, SystemClock.elapsedRealtime(), 1));
                    }
                    end(mine, finished);
                }, () -> speakLocal(text, mine, finished));
                if (!started) {
                    speakLocal(text, mine, finished);
                }
            }

            @Override
            public void onFallback() {
                if (mine == generation) {
                    speakLocal(text, mine, finished);
                }
            }
        });
    }

    private void speakLocal(String text, int mine, Finished finished) {
        if (mine != generation) {
            return;
        }
        if (failed) {
            end(mine, finished);
            return;
        }
        if (tts == null) {
            pendingText = text;
            pendingMine = mine;
            pendingCallback = finished;
            tts = new TextToSpeech(context, this::onInit, settings.engine());
        } else if (!ready) {
            pendingText = text;
            pendingMine = mine;
            pendingCallback = finished;
        } else {
            speakNow(text, mine, finished);
        }
    }

    private void onInit(int status) {
        if (status != TextToSpeech.SUCCESS) {
            failed = true;
            speaking = false;
            WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_SERVICE);
            Finished callback = pendingCallback;
            pendingText = null;
            pendingCallback = null;
            if (tts != null) {
                tts.shutdown();
                tts = null;
            }
            if (callback != null) {
                callback.onFinished();
            }
            return;
        }
        VoiceCatalog.apply(tts, settings);
        ready = true;
        String text = pendingText;
        int mine = pendingMine;
        Finished callback = pendingCallback;
        pendingText = null;
        pendingCallback = null;
        if (text != null && mine == generation) {
            speakNow(text, mine, callback);
        } else if (callback != null) {
            callback.onFinished();
        }
    }

    private void speakNow(String text, final int mine, Finished finished) {
        VoiceCatalog.apply(tts, settings);
        List<String> chunks = SpeechController.split(text, Math.max(200, TextToSpeech.getMaxSpeechInputLength() - 100));
        final String lastId = mine + ":" + (chunks.size() - 1);
        final String firstId = mine + ":0";
        final int pieces = chunks.size();
        speaking = true;
        cutByCall = false;
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                if (mine == generation) {
                    if (firstId.equals(utteranceId)) {
                        trace(WakeBus.voiceTrace.onFirstSound(VoiceTrace.VOICE_SERVICE, SystemClock.elapsedRealtime()));
                    }
                    level.onSpeechStart();
                }
            }

            @Override
            public void onRangeStart(String utteranceId, int start, int end, int frame) {
                if (mine == generation) {
                    level.onWord();
                }
            }

            @Override
            public void onDone(String utteranceId) {
                if (lastId.equals(utteranceId)) {
                    if (mine == generation) {
                        trace(WakeBus.voiceTrace.onSpeechDone(VoiceTrace.VOICE_SERVICE, SystemClock.elapsedRealtime(),
                                pieces));
                    }
                    end(mine, finished);
                }
            }

            @Override
            public void onError(String utteranceId) {
                if (mine == generation) {
                    WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_SERVICE);
                }
                end(mine, finished);
            }

            @Override
            public void onStop(String utteranceId, boolean interrupted) {
                // la fin est signalée par stop() ou par le dernier segment
            }
        });
        for (int i = 0; i < chunks.size(); i++) {
            int mode = i == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            if (tts.speak(chunks.get(i), mode, level.params(route.next()), mine + ":" + i) == TextToSpeech.ERROR) {
                // Aucun rappel ne viendra : on signale la fin tout de suite et on réinitialise le moteur pour la suite.
                WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_SERVICE);
                resetEngine();
                end(mine, finished);
                return;
            }
        }
    }

    /** Ligne de trace des durées (1.28) : nombres et mots fixes seulement. */
    private static void trace(String line) {
        if (line != null) {
            Log.i(VoiceTrace.TAG, line);
        }
    }

    private void resetEngine() {
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        ready = false;
    }

    private void end(int mine, Finished finished) {
        if (mine != generation) {
            return;
        }
        speaking = false;
        level.onSpeechEnd();
        if (finished != null) {
            finished.onFinished();
        }
    }

    /**
     * 1.45, règle 7 bis (fil principal) : un appel ou une sonnerie arrive pendant une phrase dite sur un autre flux que
     * le multimédia. La voix s'arrête et la phrase est finie pour le service : son rappel est appelé (la veille ne reste
     * pas en pause jusqu'au garde-fou), les rappels tardifs du moteur sont ignorés.
     */
    private void cutByRoute(int mine, Finished finished) {
        if (mine != generation) {
            return;
        }
        WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_SERVICE);
        generation++; // avant l'arrêt : un rappel tardif du moteur (fil du moteur) ne signale pas la fin une 2e fois
        speaking = false;
        cutByCall = true; // lu par le rappel de fin (WakeService.sayNext) : pas d'écoute de suite derrière
        cloud.stop();
        level.onSpeechEnd();
        if (tts != null && ready) {
            tts.stop();
        }
        if (finished != null) {
            finished.onFinished();
        }
    }

    /** Coupe la parole en cours ; le rappel de l'énoncé coupé n'est pas appelé. */
    void stop() {
        // stop() ne passe pas par end() : la coupure est tracée ici.
        WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_SERVICE);
        generation++;
        pendingText = null;
        pendingCallback = null;
        speaking = false;
        cutByCall = false;
        cloud.stop();
        route.end();
        level.onSpeechEnd();
        if (tts != null && ready) {
            tts.stop();
        }
    }

    void release() {
        stop();
        cloud.release();
        level.release();
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        ready = false;
        VoiceRoute.flush(); // arrêt du service : compte du jour des replis (nombres seulement)
    }
}
