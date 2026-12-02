package app.jarvis.pocket;

import android.app.Activity;
import android.app.AlertDialog;

/**
 * Geste caché de « À propos » (appui long sur le numéro de version) : menu NATIF à deux entrées, le choix du serveur
 * ({@link ServerHostChooser}, inchangé) et l'échantillon des voix du topo ({@link TopoSampleDialog}). Fil principal.
 */
final class HiddenMenu {
    private HiddenMenu() {
    }

    static void show(Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle(AppLocale.t(R.string.menu_trials))
                .setItems(new String[] {AppLocale.t(R.string.menu_server), "Voix du topo (échantillon)…"}, (d, which) -> {
                    if (which == 0) {
                        ServerHostChooser.show(activity);
                    } else {
                        TopoSampleDialog.show(activity, null);
                    }
                })
                .show();
    }
}
