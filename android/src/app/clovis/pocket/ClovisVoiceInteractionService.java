package app.clovis.pocket;

import android.service.voice.VoiceInteractionService;
import android.util.Log;

/**
 * Déclare Clovis comme service d'interaction vocale complet auprès d'Android (nécessaire pour que certains casques
 * Bluetooth et le rôle d'assistant numérique reconnaissent pleinement Clovis).
 */
public final class ClovisVoiceInteractionService extends VoiceInteractionService {
    private static final String TAG = "ClovisWake";

    @Override
    public void onReady() {
        super.onReady();
        Log.i(TAG, "ClovisVoiceInteractionService prêt");
    }
}
