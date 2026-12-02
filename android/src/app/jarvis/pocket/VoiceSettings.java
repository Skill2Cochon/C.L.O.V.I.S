package app.jarvis.pocket;

import android.content.Context;
import android.content.SharedPreferences;

/** Configuration de la voix de synthèse, partagée par l'activité et le service d'éveil. */
final class VoiceSettings {
    static final float RATE_MIN = 0.6f;
    static final float RATE_MAX = 1.6f;
    static final float PITCH_MIN = 0.6f;
    static final float PITCH_MAX = 1.4f;

    private static final String PREFS = "jarvis_voice";
    private static final String PREF_ENGINE = "engine";
    private static final String PREF_VOICE = "voice";
    private static final String PREF_RATE = "rate";
    private static final String PREF_PITCH = "pitch";

    private final SharedPreferences prefs;

    VoiceSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    String engine() {
        String engine = prefs.getString(PREF_ENGINE, Config.GOOGLE_TTS_ENGINE);
        return engine == null || engine.isEmpty() ? Config.GOOGLE_TTS_ENGINE : engine;
    }

    String voice() {
        String voice = prefs.getString(PREF_VOICE, "");
        return voice == null ? "" : voice;
    }

    float rate() {
        return clamp(prefs.getFloat(PREF_RATE, 1.0f), RATE_MIN, RATE_MAX);
    }

    float pitch() {
        return clamp(prefs.getFloat(PREF_PITCH, 1.0f), PITCH_MIN, PITCH_MAX);
    }

    /** Changer de moteur efface la voix : les noms de voix ne sont pas partagés entre moteurs. */
    void setEngine(String engine) {
        prefs.edit().putString(PREF_ENGINE, engine).putString(PREF_VOICE, "").apply();
    }

    void setVoice(String voice) {
        prefs.edit().putString(PREF_VOICE, voice == null ? "" : voice).apply();
    }

    void setSpeech(float rate, float pitch) {
        prefs.edit().putFloat(PREF_RATE, clamp(rate, RATE_MIN, RATE_MAX))
                .putFloat(PREF_PITCH, clamp(pitch, PITCH_MIN, PITCH_MAX)).apply();
    }

    private static float clamp(float value, float min, float max) {
        if (Float.isNaN(value)) {
            return 1.0f;
        }
        return Math.max(min, Math.min(max, value));
    }
}
