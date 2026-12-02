package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * Réglage {@code speaker_check} (contrat §L8, app, groupe {@code wake}) : vrai / faux, défaut faux. Même fichier de
 * préférences qu'{@link AppSettings}. Forcé faux si le modèle est absent ; ne peut être mis à vrai sans empreinte.
 */
final class SpeakerSettings {
    static final String KEY = "speaker_check";
    private static final String PREFS = "clovis_app_settings";
    private static final String TAG = "ClovisWake";

    private SpeakerSettings() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static boolean stored(Context context) {
        try {
            return prefs(context).getBoolean(KEY, false);
        } catch (ClassCastException e) {
            return false;
        }
    }

    /**
     * Vrai si le réglage est sur « on », le modèle présent et une empreinte apprise, ou apprise avec un ancien modèle : le
     * contrôle reste alors fermé jusqu'à la nouvelle séance (voir {@link SpeakerGate}). Relu à chaque commande.
     */
    static boolean enabled(Context context) {
        return SpeakerPrintStore.controlOn(stored(context), SpeakerModelFile.present(context),
                SpeakerPrintStore.exists(context), SpeakerPrintStore.stale(context));
    }

    /** « true » / « false » du pont ; faux (rien d'écrit) si la valeur est autre, ou « true » sans empreinte ni modèle. */
    static boolean set(Context context, String value) {
        Boolean parsed = SettingValues.parseBool(value);
        if (parsed == null) {
            Log.w(TAG, "réglage refusé : " + KEY);
            return false;
        }
        if (parsed && (!SpeakerModelFile.present(context) || !SpeakerPrintStore.exists(context))) {
            Log.w(TAG, "réglage refusé : " + KEY + " (empreinte ou modèle absent)");
            return false;
        }
        prefs(context).edit().putBoolean(KEY, parsed).apply();
        Log.i(TAG, "réglage écrit : " + KEY + " = " + parsed);
        return true;
    }

    static void forceOff(Context context) {
        prefs(context).edit().putBoolean(KEY, false).apply();
    }
}
