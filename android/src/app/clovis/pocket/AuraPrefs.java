package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Préférences locales du halo de bord d'écran (« aura ») (2.15).
 * Stockées dans un fichier dédié {@code clovis_aura} sans modifier {@link SettingValues}.
 */
final class AuraPrefs {
    private static final String PREFS = "clovis_aura";
    private static final String KEY_ENABLED = "aura_enabled";
    private static final String KEY_COLOR = "aura_color";
    private static final String KEY_INTENSITY = "aura_intensity";

    private AuraPrefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, AuraSpec.DEFAULT_ENABLED);
    }

    static String colorHex(Context context) {
        return AuraSpec.normalizeColor(prefs(context).getString(KEY_COLOR, AuraSpec.DEFAULT_COLOR));
    }

    static int intensity(Context context) {
        return AuraSpec.clampIntensity(prefs(context).getInt(KEY_INTENSITY, AuraSpec.DEFAULT_INTENSITY));
    }

    static void save(Context context, boolean enabled, String colorHex, int intensity) {
        prefs(context).edit()
                .putBoolean(KEY_ENABLED, enabled)
                .putString(KEY_COLOR, AuraSpec.normalizeColor(colorHex))
                .putInt(KEY_INTENSITY, AuraSpec.clampIntensity(intensity))
                .apply();
    }

    static String json(Context context, boolean a11y) {
        return AuraSpec.toJson(isEnabled(context), colorHex(context), intensity(context), a11y);
    }
}
