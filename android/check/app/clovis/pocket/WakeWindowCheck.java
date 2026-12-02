package app.clovis.pocket;

import java.util.Locale;

/**
 * Banc Java pur (1.43) de {@link WakeWindow} : la chaîne attendue est écrite EN DUR depuis la 1.42 (jamais recalculée
 * par le même code), le test se joue sous une langue par défaut à virgule décimale : une mutation de {@code Locale}
 * dans la classe casse ce banc. usage : WakeWindowCheck
 */
public final class WakeWindowCheck {
    private static int failures;
    private static int total;

    private WakeWindowCheck() {
    }

    public static void main(String[] args) {
        Locale.setDefault(Locale.FRANCE);
        lineCases();
        windowCases();
        System.out.println(failures == 0 ? "WakeWindowCheck OK (" + total + " cas)"
                : "WakeWindowCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static void lineCases() {
        WakeWindow w = new WakeWindow(60);
        WakeWindow.Result r = null;
        for (int i = 0; i < 60; i++) {
            r = w.onBlock(i == 30 ? 0.836f : 0.80f, i == 10 ? 1234 : 200, "empreinte", 0.861f);
            if (i < 59) {
                expect("bloc " + i + " : pas encore de résultat", r == null);
            }
        }
        expect("60e bloc : résultat", r != null);
        expect("ligne 1.42 exacte, point décimal même en locale française",
                "fenêtre (empreinte) : score max 0.836 (seuil 0.861), niveau max 1234".equals(r.line));
        expect("score et niveau de la fenêtre", r.score == 0.836f && r.level == 1234);
    }

    private static void windowCases() {
        WakeWindow w = new WakeWindow(3);
        expect("fenêtre de 3 : 1er bloc null", w.onBlock(0.5f, 10, "modèle", 0.5f) == null);
        expect("fenêtre de 3 : 2e bloc null", w.onBlock(0.7f, 5, "modèle", 0.5f) == null);
        WakeWindow.Result a = w.onBlock(0.6f, 20, "modèle", 0.5f);
        expect("maximum des scores et des niveaux, étiquette modèle",
                a != null && "fenêtre (modèle) : score max 0.700 (seuil 0.500), niveau max 20".equals(a.line));
        expect("redémarre à zéro après une fenêtre", w.onBlock(0.1f, 1, "modèle", 0.5f) == null
                && w.onBlock(0.1f, 1, "modèle", 0.5f) == null);
        WakeWindow.Result b = w.onBlock(0.1f, 1, "modèle", 0.5f);
        expect("2e fenêtre indépendante de la 1re", b != null
                && "fenêtre (modèle) : score max 0.100 (seuil 0.500), niveau max 1".equals(b.line));
        WakeWindow z = new WakeWindow(1);
        WakeWindow.Result silence = z.onBlock(0f, 0, "empreinte", 0.861f);
        expect("silence : score 0.000, niveau 0 (muet)", silence != null && silence.level == 0
                && "fenêtre (empreinte) : score max 0.000 (seuil 0.861), niveau max 0".equals(silence.line));
        WakeWindow arrondi = new WakeWindow(1);
        expect("arrondi à 3 décimales comme String.format de la 1.42",
                "fenêtre (empreinte) : score max 0.857 (seuil 0.861), niveau max 7"
                        .equals(arrondi.onBlock(0.8566f, 7, "empreinte", 0.8614f).line));
    }
}
