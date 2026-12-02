package app.jarvis.pocket;

/**
 * Décision pure de recréer l'activité (cahier termux2 § D8, R4) : une page déjà chargée avec une autre clé que la clé
 * courante ne se recharge pas par un simple loadUrl (même document, fragment différent). Aucun import android.*.
 */
final class PageReload {
    private PageReload() {
    }

    /** Valeur à garder comme « clé de la dernière page » : jamais null (null veut dire « aucune page chargée »). */
    static String keyOf(String key) {
        return key == null ? "" : key;
    }

    /** recreate() n'est demandé qu'une fois par instance (onResume, rappel de switchTo, showPage postée) et jamais sur une activité finie ou détruite. */
    static boolean canRecreate(boolean alreadyRequested, boolean finishing, boolean destroyed) {
        return !alreadyRequested && !finishing && !destroyed;
    }

    /** Vrai si une page est déjà chargée ({@code pageKey} non null) avec une clé différente de la clé courante. */
    static boolean mustRecreate(String pageKey, String currentKey) {
        return pageKey != null && !pageKey.equals(keyOf(currentKey));
    }
}
