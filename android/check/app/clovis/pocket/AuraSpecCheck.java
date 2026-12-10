package app.clovis.pocket;

import java.util.Objects;

/**
 * Banc PC pur de {@link AuraSpec} et {@link ControlState} (2.15) :
 * normalisation couleur, bornage intensité, dégradé transparent au centre, priorité utilisateur.
 */
public final class AuraSpecCheck {
    private AuraSpecCheck() {
    }

    private static void check(String label, boolean ok) {
        if (!ok) {
            throw new AssertionError(label);
        }
    }

    public static void main(String[] args) {
        // Normalisation couleur
        check("couleur défaut si null", Objects.equals(AuraSpec.normalizeColor(null), AuraSpec.DEFAULT_COLOR));
        check("couleur défaut si vide", Objects.equals(AuraSpec.normalizeColor(""), AuraSpec.DEFAULT_COLOR));
        check("couleur défaut si trop courte", Objects.equals(AuraSpec.normalizeColor("#FFF"), AuraSpec.DEFAULT_COLOR));
        check("couleur défaut si invalide", Objects.equals(AuraSpec.normalizeColor("#GGGGGG"), AuraSpec.DEFAULT_COLOR));
        check("couleur normalisée en majuscules", Objects.equals(AuraSpec.normalizeColor(" #2e86ff "), "#2E86FF"));
        check("parseRgb exact", AuraSpec.parseRgb("#12ab34") == 0x12AB34);

        // Intensité et largeur de bande
        check("intensité min bornée", AuraSpec.clampIntensity(0) == 15);
        check("intensité max bornée", AuraSpec.clampIntensity(150) == 100);
        check("bandDp min == 18", Math.abs(AuraSpec.bandDp(15) - 18f) < 0.01f);
        check("bandDp max == 52", Math.abs(AuraSpec.bandDp(100) - 52f) < 0.01f);

        // Alpha et dégradé (0 au centre)
        int aLow = AuraSpec.peakAlpha(15, -1f);
        int aMid = AuraSpec.peakAlpha(65, 0f);
        int aHigh = AuraSpec.peakAlpha(100, 1f);
        check("alpha croissant avec intensité", aLow < aMid && aMid < aHigh);
        check("alpha borné 0..255", aLow >= 0 && aHigh <= 255);
        int[] stops = AuraSpec.gradientStops(0xE87B45, 200);
        check("5 stops de dégradé", stops.length == 5);
        check("centre strictement transparent", (stops[4] >>> 24) == 0);
        check("bordure opaque au pic", (stops[0] >>> 24) == 200);
        int rim = AuraSpec.rimColor(0x000000, 200);
        check("rim éclairci et alpha réduit", (rim >>> 24) == 170 && ((rim >>> 16) & 0xFF) == 89);

        // JSON
        String json = AuraSpec.toJson(true, " #2e86ff ", 10, false);
        check("json bien formé", "{\"enabled\":true,\"color\":\"#2E86FF\",\"intensity\":15,\"a11y\":false}".equals(json));

        // Outils d'écran reconnus
        check("tap est outil écran", ControlState.isScreenTool("tap"));
        check("/v1/tap est outil écran", ControlState.isScreenTool(ScreenRoutes.TAP));
        check("chat n'est pas outil écran", !ControlState.isScreenTool("weather"));

        // Décisions ControlState
        ControlState.View idle = ControlState.decide(false, false, "", 0, 0, 0, 10_000);
        check("repos : rien affiché", !idle.showAura && !idle.showNotice && !idle.screenControl && !idle.blockScreenActions);

        ControlState.View busyWork = ControlState.decide(true, false, "read_screen", 0, 0, 0, 10_000);
        check("travail écran actif", busyWork.showAura && busyWork.showNotice && busyWork.screenControl);

        ControlState.View awaitingOnly = ControlState.decide(true, true, "tap", 0, 0, 0, 10_000);
        check("carte d'accord sans pont : notice active, aura en pause",
                !awaitingOnly.showAura && awaitingOnly.showNotice && awaitingOnly.screenControl);

        ControlState.View bridgeDuring = ControlState.decide(false, false, "", 12_000, 0, 0, 10_000);
        check("bail pont seul allume aura+notice+screen", bridgeDuring.showAura && bridgeDuring.showNotice && bridgeDuring.screenControl);

        ControlState.View stopped = ControlState.decide(true, false, "tap", 20_000, 0, 12_000, 10_000);
        check("barrière stop utilisateur prioritaire sur busy et pont",
                !stopped.showAura && !stopped.showNotice && !stopped.screenControl && stopped.blockScreenActions);

        ControlState.View previewWhileStopped = ControlState.decide(true, false, "tap", 20_000, 11_000, 12_000, 10_000);
        check("aperçu reste visible même sous barrière stop",
                previewWhileStopped.showAura && !previewWhileStopped.showNotice && previewWhileStopped.blockScreenActions);

        System.out.println("AuraSpecCheck OK");
    }
}
