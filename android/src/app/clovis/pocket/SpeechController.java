package app.clovis.pocket;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Synthèse (TextToSpeech) et reconnaissance (SpeechRecognizer) vocales. Fil principal uniquement. */
final class SpeechController {
    private static final String STATE_SPEAKING = "speaking";
    private static final String STATE_LISTENING = "listening";
    private static final String STATE_IDLE = "idle";
    private static final String MSG_LANGUAGE_UNAVAILABLE = AppLocale.t(R.string.speech_language_unavailable);

    private final Context context;
    private final PageCallbacks callbacks;
    private final VoiceSettings settings;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile TextToSpeech tts;
    private volatile boolean ttsReady;
    private String pendingText;
    private int currentBatch;
    private int lastIndexInBatch;

    private SpeechRecognizer recognizer;
    /** Niveaux pour la Couronne : voix de la page et micro de la dictée Google (onRmsChanged), premier plan seulement. */
    private final VoiceLevelProbe voiceLevel;
    private final AudioLevels.Channel micLevel = new AudioLevels.Channel(AudioLevels.SOURCE_MIC);
    /** 1.45 : flux de la voix (réglage voice_stream et replis), décidé à chaque morceau ; coupe sur un appel (règle 7 bis). */
    private final VoiceRoute route;
    private final CloudSpeechClient cloud;

    SpeechController(Context context, PageCallbacks callbacks) {
        this.context = context;
        this.callbacks = callbacks;
        this.settings = new VoiceSettings(context);
        this.voiceLevel = new VoiceLevelProbe(context);
        this.route = new VoiceRoute(context, () -> WakeBus.activitySpeaking);
        this.cloud = new CloudSpeechClient(context);
    }

    // ---- synthèse

    void speak(String text) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        BargeIn.noteSpeech(text, AppSettings.assistantName(context));   // 1.66 : phrase avec le nom = pas d'écoute pendant
        trace(WakeBus.voiceTrace.onSpeakRequested(VoiceTrace.VOICE_PAGE, SystemClock.elapsedRealtime(),
                tts != null && ttsReady));
        // Clovis « parle » dès la demande (moteur encore en préparation compris) : la veille et la fenêtre de réponse attendent.
        WakeBus.setActivitySpeaking(true);
        cloud.stop();
        final int ticket = ++currentBatch;
        route.begin(VoiceStream.pageSpontaneous(text), this::stopSpeaking);
        cloud.fetch(text, settings.rate(), AppLocale.lang(context), ticket, new CloudSpeechClient.Callback() {
            @Override
            public void onReady(File mp3File) {
                if (ticket != currentBatch) {
                    CloudSpeechClient.deleteFile(mp3File);
                    return;
                }
                boolean started = cloud.play(mp3File, route.next(), () -> {
                    trace(WakeBus.voiceTrace.onFirstSound(VoiceTrace.VOICE_PAGE, SystemClock.elapsedRealtime()));
                    voiceLevel.onSpeechStart();
                    callbacks.callWithText("onTtsState", STATE_SPEAKING);
                }, () -> {
                    if (ticket == currentBatch) {
                        long endedAt = SystemClock.elapsedRealtime();
                        trace(WakeBus.voiceTrace.onSpeechDone(VoiceTrace.VOICE_PAGE, endedAt, 1));
                        voiceLevel.onSpeechEnd();
                        WakeBus.onPageSpeechDone(endedAt);
                        callbacks.callWithText("onTtsState", STATE_IDLE);
                    }
                }, () -> {
                    if (ticket == currentBatch) {
                        speakLocal(text);
                    }
                });
                if (!started && ticket == currentBatch) {
                    speakLocal(text);
                }
            }

            @Override
            public void onFallback() {
                if (ticket == currentBatch) {
                    speakLocal(text);
                }
            }
        });
    }

    private void speakLocal(String text) {
        if (tts == null) {
            pendingText = text;
            initTts(true);
        } else if (!ttsReady) {
            pendingText = text;
        } else {
            speakNow(text);
        }
    }

    void stopSpeaking() {
        WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_PAGE);
        currentBatch++;
        pendingText = null;
        cloud.stop();
        route.end();
        voiceLevel.onSpeechEnd();
        if (tts != null && ttsReady) {
            tts.stop();
        }
        // Parole coupée (STOP, appui long, bouton micro) : jamais d'écoute de suite derrière.
        WakeBus.disarmPageFollowUp();
        WakeBus.setActivitySpeaking(false);
        callbacks.callWithText("onTtsState", STATE_IDLE);
    }

    /** Crée le moteur choisi dans les réglages ; en cas d'échec, retombe sur le moteur par défaut. */
    private void initTts(boolean useChosenEngine) {
        TextToSpeech.OnInitListener listener = status -> onTtsInit(status, useChosenEngine);
        tts = useChosenEngine
                ? new TextToSpeech(context, listener, settings.engine())
                : new TextToSpeech(context, listener);
    }

    private void onTtsInit(int status, boolean wasChosenEngine) {
        if (status != TextToSpeech.SUCCESS) {
            if (tts != null) {
                tts.shutdown();
                tts = null;
            }
            if (wasChosenEngine) {
                initTts(false);
            } else {
                pendingText = null;
                WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_PAGE);
                main.post(() -> {
                    WakeBus.disarmPageFollowUp();
                    WakeBus.setActivitySpeaking(false);
                });
                callbacks.callWithText("onSpeechError", AppLocale.t(R.string.speech_tts_unavailable));
            }
            return;
        }
        VoiceCatalog.apply(tts, settings);
        tts.setOnUtteranceProgressListener(new ProgressListener());
        ttsReady = true;
        callbacks.call("onVoicesChanged", "");
        String waiting = pendingText;
        pendingText = null;
        if (waiting != null) {
            speakNow(waiting);
        }
    }

    private void speakNow(String text) {
        List<String> chunks = split(text, Math.max(200, TextToSpeech.getMaxSpeechInputLength() - 100));
        currentBatch++;
        lastIndexInBatch = chunks.size() - 1;
        main.post(() -> WakeBus.setActivitySpeaking(true));
        // 1.45 : route.begin a déjà armé le flux spontané dans speak(text) pour ce message.
        for (int i = 0; i < chunks.size(); i++) {
            int mode = i == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            if (tts.speak(chunks.get(i), mode, voiceLevel.params(route.next()), currentBatch + ":" + i) == TextToSpeech.ERROR) {
                WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_PAGE);
                main.post(() -> {
                    WakeBus.disarmPageFollowUp();
                    WakeBus.setActivitySpeaking(false);
                });
                voiceLevel.onSpeechEnd();
            }
        }
    }

    /** Ligne de trace des durées (1.28) : nombres et mots fixes seulement. */
    private static void trace(String line) {
        if (line != null) {
            Log.i(VoiceTrace.TAG, line);
        }
    }

    static List<String> split(String text, int max) {
        List<String> chunks = new ArrayList<>();
        String rest = text.trim();
        while (rest.length() > max) {
            int cut = Math.max(rest.lastIndexOf(". ", max), rest.lastIndexOf(' ', max));
            cut = cut <= 0 ? max : cut + 1;
            chunks.add(rest.substring(0, cut).trim());
            rest = rest.substring(cut).trim();
        }
        if (!rest.isEmpty()) {
            chunks.add(rest);
        }
        return chunks;
    }

    /** Les rappels arrivent sur un fil du moteur : on repasse par PageCallbacks (thread-safe). */
    private final class ProgressListener extends UtteranceProgressListener {
        @Override
        public void onStart(String utteranceId) {
            if (batchOf(utteranceId) == currentBatch) {
                if (indexOf(utteranceId) == 0) {
                    // onStart arrive à chaque morceau : seul le premier est le premier son.
                    trace(WakeBus.voiceTrace.onFirstSound(VoiceTrace.VOICE_PAGE, SystemClock.elapsedRealtime()));
                }
                voiceLevel.onSpeechStart();
                callbacks.callWithText("onTtsState", STATE_SPEAKING);
            }
        }

        @Override
        public void onRangeStart(String utteranceId, int start, int end, int frame) {
            if (batchOf(utteranceId) == currentBatch) {
                voiceLevel.onWord();
            }
        }

        @Override
        public void onDone(String utteranceId) {
            if (batchOf(utteranceId) == currentBatch && indexOf(utteranceId) == lastIndexInBatch) {
                // Fin de la parole notée ici, sur le fil du moteur : instant de référence du journal de l'écoute de suite.
                long endedAt = SystemClock.elapsedRealtime();
                trace(WakeBus.voiceTrace.onSpeechDone(VoiceTrace.VOICE_PAGE, endedAt, lastIndexInBatch + 1));
                voiceLevel.onSpeechEnd();
                main.post(() -> WakeBus.onPageSpeechDone(endedAt));
                callbacks.callWithText("onTtsState", STATE_IDLE);
            }
        }

        @Override
        public void onStop(String utteranceId, boolean interrupted) {
            if (batchOf(utteranceId) == currentBatch) {
                WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_PAGE);
                voiceLevel.onSpeechEnd();
                main.post(() -> {
                    WakeBus.disarmPageFollowUp();
                    WakeBus.setActivitySpeaking(false);
                });
                callbacks.callWithText("onTtsState", STATE_IDLE);
            }
        }

        @Override
        public void onError(String utteranceId) {
            if (batchOf(utteranceId) == currentBatch) {
                long endedAt = SystemClock.elapsedRealtime();
                WakeBus.voiceTrace.onSpeechCut(VoiceTrace.VOICE_PAGE);
                voiceLevel.onSpeechEnd();
                if (FollowUpHold.errorEndsSpeech(indexOf(utteranceId), lastIndexInBatch)) {
                    // Dernier morceau : une erreur de lecture vaut fin de parole (comme avant).
                    main.post(() -> WakeBus.onPageSpeechDone(endedAt));
                } else {
                    // 1.27 bis : morceau du milieu (les suivants peuvent encore jouer) : pas d'écoute de suite derrière.
                    main.post(() -> {
                        WakeBus.disarmPageFollowUp();
                        WakeBus.setActivitySpeaking(false);
                    });
                }
                callbacks.callWithText("onTtsState", STATE_IDLE);
            }
        }
    }

    private static int batchOf(String id) {
        return parsePart(id, 0);
    }

    private static int indexOf(String id) {
        return parsePart(id, 1);
    }

    private static int parsePart(String id, int part) {
        try {
            return Integer.parseInt(id.split(":")[part]);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    // ---- choix de la voix (fil principal)

    /** Lance le moteur s'il ne l'est pas, pour que la liste des voix soit disponible. */
    void ensureTts() {
        if (tts == null) {
            initTts(true);
        }
    }

    String voicesJson() {
        return ttsReady ? VoiceCatalog.voicesJson(tts) : "[]";
    }

    VoiceSettings settings() {
        return settings;
    }

    void setEngine(String engine) {
        if (engine == null || engine.isEmpty()) {
            return;
        }
        settings.setEngine(engine);
        stopSpeaking();
        voiceLevel.engineChanged();
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        ttsReady = false;
        initTts(true);
    }

    void setVoice(String voice) {
        settings.setVoice(voice);
        reapplyVoice();
    }

    void setSpeech(float rate, float pitch) {
        settings.setSpeech(rate, pitch);
        reapplyVoice();
    }

    private void reapplyVoice() {
        if (tts != null && ttsReady) {
            VoiceCatalog.apply(tts, settings);
        }
    }

    void previewVoice() {
        speak("en".equals(AppLocale.lang(context))
                ? "Good day. I am Clovis, at your service."
                : Config.VOICE_PREVIEW_TEXT);
    }

    // ---- reconnaissance

    void startListening() {
        releaseRecognizer();
        boolean onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(context);
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) {
            callbacks.callWithText("onSpeechError", AppLocale.t(R.string.speech_stt_unavailable));
            return;
        }
        recognizer = onDevice
                ? SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                : SpeechRecognizer.createSpeechRecognizer(context);
        recognizer.setRecognitionListener(new RecognitionEvents());
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE,
                "fr".equals(AppLocale.lang(context)) && !onDevice ? Config.STT_LANGUAGE_TAG : AppLocale.sttTag(context));
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        WakeBus.setActivityMic(true);
        recognizer.startListening(intent);
    }

    void stopListening() {
        if (recognizer != null) {
            recognizer.stopListening();
        }
    }

    private void releaseRecognizer() {
        WakeBus.setActivityMic(false);
        micLevel.finish();
        if (recognizer != null) {
            recognizer.setRecognitionListener(null);
            recognizer.destroy();
            recognizer = null;
        }
    }

    private String firstResult(Bundle bundle) {
        ArrayList<String> list = bundle == null
                ? null : bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() ? "" : list.get(0);
    }

    private static String errorMessage(int code) {
        switch (code) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return AppLocale.t(R.string.speech_nothing_heard);
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                return MSG_LANGUAGE_UNAVAILABLE;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return AppLocale.t(R.string.mic_denied);
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return AppLocale.t(R.string.speech_network);
            case SpeechRecognizer.ERROR_AUDIO:
                return AppLocale.t(R.string.speech_audio_error);
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return AppLocale.t(R.string.speech_busy);
            default:
                return AppLocale.t(R.string.speech_error_code, code);
        }
    }

    private final class RecognitionEvents implements RecognitionListener {
        @Override
        public void onReadyForSpeech(Bundle params) {
            callbacks.callWithText("onSpeechState", STATE_LISTENING);
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            String text = firstResult(partialResults);
            if (!text.isEmpty()) {
                callbacks.callWithText("onSpeechPartial", text);
            }
        }

        @Override
        public void onResults(Bundle results) {
            String text = firstResult(results);
            WakeBus.setActivityMic(false);
            micLevel.finish();
            callbacks.callWithText("onSpeechState", STATE_IDLE);
            if (!text.isEmpty()) {
                if (WakeBus.isConfirmPending() && MainActivity.foreground && !DeviceLockReporter.lockedNow(context)) {
                    Boolean v = VerdictVoice.verdictFromText(text, AppSettings.assistantName(context));
                    if (v != null && VerdictTry.wordCount(text) <= VerdictTry.VERDICT_MAX_FREE_WORDS) {
                        VerdictVoice.sendForegroundVerdict(context, v, WakeBus.confirmId());
                        return;
                    }
                }
                callbacks.callWithText("onSpeechResult", text);
            }
        }

        @Override
        public void onError(int error) {
            WakeBus.setActivityMic(false);
            micLevel.finish();
            callbacks.callWithText("onSpeechState", STATE_IDLE);
            callbacks.callWithText("onSpeechError", errorMessage(error));
        }

        @Override
        public void onBeginningOfSpeech() {
        }

        @Override
        public void onRmsChanged(float rmsdB) {
            // Fil principal (rappels du reconnaisseur). Un nombre seulement, jamais journalisé.
            micLevel.offer(LevelMeter.fromRmsDb(rmsdB), SystemClock.elapsedRealtime());
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }
    }

    void release() {
        releaseRecognizer();
        cloud.release();
        route.end();
        voiceLevel.release();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        ttsReady = false;
        WakeBus.disarmPageFollowUp();
        WakeBus.setActivitySpeaking(false);
    }
}
