package app.clovis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Règles pures du halo de bord d'écran (« aura ») quand Clovis contrôle le téléphone (2.15).
 * Aucune dépendance Android : vérifiable sur PC par {@code AuraSpecCheck}.
 */
final class AuraSpec {
    static final boolean DEFAULT_ENABLED = true;
    static final String DEFAULT_COLOR = "#E87B45";
    static final int DEFAULT_INTENSITY = 65;
    static final int MIN_INTENSITY = 15;
    static final int MAX_INTENSITY = 100;

    static final List<String> PRESETS = Collections.unmodifiableList(Arrays.asList(
            "#E87B45", "#D93860", "#2E86FF", "#22C57E", "#9B5CFF", "#06B6D4"));

    private static final float[] STOP_FACTORS = { 1.0f, 0.58f, 0.26f, 0.08f, 0.0f };
    static final float[] STOP_POSITIONS = { 0.0f, 0.22f, 0.50f, 0.78f, 1.0f };

    private AuraSpec() {
    }

    /** Normalise une couleur hexadécimale au format {@code #RRGGBB} en majuscules, sinon {@link #DEFAULT_COLOR}. */
    static String normalizeColor(String raw) {
        if (raw == null) {
            return DEFAULT_COLOR;
        }
        String trimmed = raw.trim();
        if (trimmed.length() != 7 || trimmed.charAt(0) != '#') {
            return DEFAULT_COLOR;
        }
        for (int i = 1; i < 7; i++) {
            char c = trimmed.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return DEFAULT_COLOR;
            }
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    /** Extrait l'entier RGB 24 bits ({@code 0xRRGGBB}) après normalisation. */
    static int parseRgb(String hex) {
        String clean = normalizeColor(hex);
        return Integer.parseInt(clean.substring(1), 16) & 0x00FFFFFF;
    }

    /** Borne l'intensité dans {@code [15, 100]}. */
    static int clampIntensity(int raw) {
        if (raw < MIN_INTENSITY) {
            return MIN_INTENSITY;
        }
        return Math.min(raw, MAX_INTENSITY);
    }

    /** Largeur du dégradé sur les 4 bords en dp (linéaire de 18 dp à 15 % à 52 dp à 100 %). */
    static float bandDp(int intensity) {
        int clamped = clampIntensity(intensity);
        float t = (clamped - MIN_INTENSITY) / (float) (MAX_INTENSITY - MIN_INTENSITY);
        return 18f + t * (52f - 18f);
    }

    /** Alpha de pointe au bord extrême ({@code [0..255]}), modulé par la respiration {@code breathSine}. */
    static int peakAlpha(int intensity, float breathSine) {
        int clamped = clampIntensity(intensity);
        float t = (clamped - MIN_INTENSITY) / (float) (MAX_INTENSITY - MIN_INTENSITY);
        float base = 72f + t * (216f - 72f);
        float sine = Math.max(-1f, Math.min(1f, breathSine));
        int alpha = Math.round(base * (1f + 0.14f * sine));
        return Math.max(0, Math.min(255, alpha));
    }

    /** Retourne 5 couleurs ARGB pour un dégradé doux de bordure vers le centre (alpha 0 au centre). */
    static int[] gradientStops(int rgb, int peakAlpha) {
        int safeRgb = rgb & 0x00FFFFFF;
        int safeAlpha = Math.max(0, Math.min(255, peakAlpha));
        int[] out = new int[STOP_FACTORS.length];
        for (int i = 0; i < STOP_FACTORS.length; i++) {
            int a = Math.max(0, Math.min(255, Math.round(safeAlpha * STOP_FACTORS[i])));
            out[i] = (a << 24) | safeRgb;
        }
        return out;
    }

    /** Liseré lumineux fin ({@code rgb} éclairci à 35 % vers le blanc, alpha 85 % du pic). */
    static int rimColor(int rgb, int peakAlpha) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        int lr = Math.min(255, Math.round(r + (255 - r) * 0.35f));
        int lg = Math.min(255, Math.round(g + (255 - g) * 0.35f));
        int lb = Math.min(255, Math.round(b + (255 - b) * 0.35f));
        int a = Math.max(0, Math.min(255, Math.round(Math.max(0, Math.min(255, peakAlpha)) * 0.85f)));
        return (a << 24) | (lr << 16) | (lg << 8) | lb;
    }

    /** Représentation JSON sûre pour l'interface Web ({@code ClovisNative.getAuraSettings}). */
    static String toJson(boolean enabled, String colorHex, int intensity, boolean a11y) {
        String cleanColor = normalizeColor(colorHex);
        int cleanIntensity = clampIntensity(intensity);
        return "{\"enabled\":" + enabled
                + ",\"color\":\"" + cleanColor + "\""
                + ",\"intensity\":" + cleanIntensity
                + ",\"a11y\":" + a11y + "}";
    }
}
