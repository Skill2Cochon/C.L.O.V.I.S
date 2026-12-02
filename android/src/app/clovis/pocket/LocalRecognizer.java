package app.clovis.pocket;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.RecognitionSupportCallback;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reconnaissance vocale UNIQUEMENT sur l'appareil. Ne retombe jamais sur le reconnaisseur par défaut.
 * Fil principal uniquement. Aucun transcript n'est journalisé.
 */
final class LocalRecognizer {
    /** Rappels, tous sur le fil principal. */
    interface Events {
        /** Langue prête : on peut appeler listen(). */
        void onReady();

        /** Message d'état lisible (ex. téléchargement du modèle). */
        void onStatus(String message);

        /** Reconnaissance locale impossible : le service doit s'arrêter. */
        void onUnavailable(String message);

        /** Résultat final de la session (texte brut, à ne jamais journaliser). */
        void onFinalText(String text);

        /** Fin de session sans texte exploitable ; code d'erreur, ou -1 si simple silence. */
        void onSessionEnd(int errorCode);
    }


    private static final String TAG = "ClovisWake";
    private static final long DOWNLOAD_RECHECK_MS = 15000;
    private static final int DOWNLOAD_MAX_CHECKS = 40;
    private static final long MIN_NORMAL_SESSION_MS = 1500;

    private final Context context;
    private final Events events;
    private final Handler main = new Handler(Looper.getMainLooper());

    private SpeechRecognizer recognizer;
    private String languageTag = AppLocale.sttTag();
    private boolean released;
    private int downloadChecks;
    private long sessionStartMs;
    private int partialCount;
    private boolean speechHeard;

    LocalRecognizer(Context context, Events events) {
        this.context = context.getApplicationContext();
        this.events = events;
    }

    private String unavailableText() {
        return AppLocale.t(context, R.string.stt_offline_unavailable, languageName());
    }

    /** Nom de la langue choisie, écrit dans cette langue (« français », « English »). */
    private String languageName() {
        Locale locale = AppLocale.locale(context);
        return locale.getDisplayLanguage(locale);
    }

    static boolean isAvailable(Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(context);
    }

    // ---- préparation : reconnaisseur + langue

    void prepare() {
        if (!isAvailable(context)) {
            events.onUnavailable(unavailableText());
            return;
        }
        createRecognizer();
        resolveLanguage();
    }

    private void createRecognizer() {
        destroyRecognizer();
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
        recognizer.setRecognitionListener(new Listener());
    }

    /** Recrée le reconnaisseur en gardant la langue déjà choisie. */
    void recreate() {
        if (!released && isAvailable(context)) {
            createRecognizer();
        }
    }

    private Intent baseIntent(String tag) {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        return intent;
    }

    private void resolveLanguage() {
        if (released || recognizer == null) {
            return;
        }
        try {
            recognizer.checkRecognitionSupport(baseIntent(AppLocale.sttTag(context)), context.getMainExecutor(),
                    new SupportCallback());
        } catch (RuntimeException e) {
            Log.w(TAG, "checkRecognitionSupport : " + e.getClass().getSimpleName());
            useLanguage(AppLocale.sttTag(context));
        }
    }

    private void useLanguage(String tag) {
        languageTag = tag;
        Log.i(TAG, "langue retenue : " + tag);
        events.onReady();
    }

    private final class SupportCallback implements RecognitionSupportCallback {
        @Override
        public void onSupportResult(RecognitionSupport support) {
            if (released) {
                return;
            }
            String installed = pickLanguage(support.getInstalledOnDeviceLanguages());
            if (installed != null) {
                useLanguage(installed);
                return;
            }
            String downloadable = pickLanguage(support.getSupportedOnDeviceLanguages());
            if (downloadable == null) {
                events.onUnavailable(unavailableText());
                return;
            }
            downloadModel(downloadable);
        }

        @Override
        public void onError(int error) {
            Log.w(TAG, "checkRecognitionSupport erreur " + error);
            if (!released) {
                useLanguage(AppLocale.sttTag(context));
            }
        }
    }

    /** Français : fr-BE s'il est dans la liste, sinon fr-FR, sinon tout autre fr-xx ; null si aucun. */
    private String pickLanguage(List<String> tags) {
        if (tags == null) {
            return null;
        }
        String want = AppLocale.sttTag(context);
        if (!want.startsWith("fr")) {   // autre langue : l'étiquette voulue, sinon une autre région de la même langue
            if (tags.contains(want)) {
                return want;
            }
            String prefix = want.split("-")[0];
            for (String tag : tags) {
                if (tag != null && tag.startsWith(prefix)) {
                    return tag;
                }
            }
            return null;
        }
        if (tags.contains(Config.STT_BELGIAN_TAG)) {
            return Config.STT_BELGIAN_TAG;
        }
        if (tags.contains(Config.STT_FALLBACK_TAG)) {
            return Config.STT_FALLBACK_TAG;
        }
        for (String tag : tags) {
            if (tag != null && tag.startsWith("fr")) {
                return tag;
            }
        }
        return null;
    }

    private void downloadModel(String tag) {
        if (++downloadChecks > DOWNLOAD_MAX_CHECKS) {
            events.onUnavailable(unavailableText());
            return;
        }
        events.onStatus(AppLocale.t(context, R.string.stt_model_downloading, languageName()));
        try {
            recognizer.triggerModelDownload(baseIntent(tag));
        } catch (RuntimeException e) {
            Log.w(TAG, "triggerModelDownload : " + e.getClass().getSimpleName());
            events.onUnavailable(unavailableText());
            return;
        }
        main.postDelayed(this::resolveLanguage, DOWNLOAD_RECHECK_MS);
    }

    // ---- écoute

    void listen() {
        if (released || recognizer == null) {
            return;
        }
        sessionStartMs = android.os.SystemClock.elapsedRealtime();
        partialCount = 0;
        speechHeard = false;
        try {
            recognizer.startListening(baseIntent(languageTag));
        } catch (RuntimeException e) {
            Log.w(TAG, "startListening : " + e.getClass().getSimpleName());
            events.onSessionEnd(SpeechRecognizer.ERROR_CLIENT);
        }
    }

    /** Interrompt la session en cours sans rappel de résultat. */
    void cancel() {
        if (recognizer != null) {
            try {
                recognizer.cancel();
            } catch (RuntimeException e) {
                Log.w(TAG, "cancel : " + e.getClass().getSimpleName());
            }
        }
    }

    void release() {
        released = true;
        main.removeCallbacksAndMessages(null);
        destroyRecognizer();
    }

    private void destroyRecognizer() {
        if (recognizer != null) {
            recognizer.setRecognitionListener(null);
            try {
                recognizer.destroy();
            } catch (RuntimeException e) {
                Log.w(TAG, "destroy : " + e.getClass().getSimpleName());
            }
            recognizer = null;
        }
    }

    private final class Listener implements RecognitionListener {
        @Override
        public void onResults(Bundle results) {
            ArrayList<String> list = results == null
                    ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            String text = list == null || list.isEmpty() ? "" : list.get(0);
            Log.i(TAG, "résultat final : " + text.length() + " caractères, partiels=" + partialCount);
            if (text.trim().isEmpty()) {
                events.onSessionEnd(-1);
            } else {
                events.onFinalText(text);
            }
        }

        @Override
        public void onError(int error) {
            long lastedMs = android.os.SystemClock.elapsedRealtime() - sessionStartMs;
            Log.i(TAG, "session terminée, code " + error + ", durée " + lastedMs + " ms, parole=" + speechHeard
                    + ", partiels=" + partialCount);
            // Le reconnaisseur local de Google renvoie souvent ERROR_CLIENT au lieu de NO_MATCH après un
            // silence : une session qui a duré normalement sans parole est traitée comme un silence.
            boolean quietClientError = error == SpeechRecognizer.ERROR_CLIENT
                    && lastedMs >= MIN_NORMAL_SESSION_MS && !speechHeard;
            boolean silence = error == SpeechRecognizer.ERROR_NO_MATCH
                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || quietClientError;
            events.onSessionEnd(silence ? -1 : error);
        }

        // Les résultats partiels contiennent du texte : ils sont ignorés et jamais stockés.
        @Override
        public void onPartialResults(Bundle partialResults) {
            partialCount++;
        }

        @Override
        public void onReadyForSpeech(Bundle params) {
            Log.d(TAG, "micro ouvert");
        }

        @Override
        public void onBeginningOfSpeech() {
            speechHeard = true;
            Log.d(TAG, "parole détectée");
        }

        @Override
        public void onRmsChanged(float rmsdB) {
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
}
