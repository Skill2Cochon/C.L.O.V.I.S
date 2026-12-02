package app.clovis.pocket;

import android.content.Context;
import android.util.Log;

/** Assemble le contrôle du locuteur de l'app : réglage, empreinte privée, modèle sherpa-onnx, journal {@code ClovisWake}. */
final class SpeakerGateFactory {
    private SpeakerGateFactory() {
    }

    static SpeakerGate forContext(Context context) {
        Context app = context.getApplicationContext();
        return new SpeakerGate(() -> SpeakerSettings.enabled(app), () -> SpeakerPrintStore.load(app),
                SpeakerModel.get(app), line -> Log.i("ClovisWake", line));
    }

    /**
     * Voix disponible pour juger un « oui » à une carte : empreinte apprise ET modèle présent, SANS regarder le réglage
     * {@code speaker_check} (il ne filtre que les commandes). Lit des fichiers : à appeler hors du fil principal.
     */
    static boolean verdictAvailable(Context context) {
        Context app = context.getApplicationContext();
        return SpeakerPrintStore.exists(app) && SpeakerModelFile.present(app);
    }

    /** Contrôle d'un « oui » de carte : même chaîne que {@link #forContext}, activée par {@link #verdictAvailable}, pas par le réglage. */
    static SpeakerGate forVerdict(Context context) {
        Context app = context.getApplicationContext();
        return new SpeakerGate(() -> verdictAvailable(app), () -> SpeakerPrintStore.load(app), SpeakerModel.get(app),
                line -> Log.i("ClovisWake", line));
    }
}
