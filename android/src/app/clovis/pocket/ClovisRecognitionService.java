package app.clovis.pocket;

import android.content.Intent;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

/**
 * Service de reconnaissance minimal requis par {@code voice_interaction_service.xml} sur Android API 30–35 pour que
 * {@link ClovisVoiceInteractionService} soit accepté par {@code VoiceInteractionManagerService}. La transcription réelle
 * reste entièrement interne à Clovis.
 */
public final class ClovisRecognitionService extends RecognitionService {
    @Override
    protected void onStartListening(Intent recognizerIntent, Callback listener) {
        try {
            listener.error(SpeechRecognizer.ERROR_CLIENT);
        } catch (RemoteException ignored) {
        }
    }

    @Override
    protected void onCancel(Callback listener) {
    }

    @Override
    protected void onStopListening(Callback listener) {
    }
}
