package app.clovis.pocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.Toast;

/**
 * Version 0 du topo autonome : boîte NATIVE « Voix du topo (échantillon) », ouverte depuis {@link HiddenMenu}
 * (geste caché de « À propos »), sans Réglages ni permission. Trois boutons : « Écouter », « Autre paire de voix »,
 * « Arrêter ». Ne joue pas si Clovis parle ou écoute déjà. Fil principal.
 */
final class TopoSampleDialog {
    private static int pair;

    private TopoSampleDialog() {
    }

    /** Clovis parle-t-il ou écoute-t-il déjà (voix de la page ou du service, écoute muette, capture, micro de la page) ? */
    static boolean clovisBusy() {
        return WakeBus.anyVoiceSpeaking() || WakeBus.listening || WakeBus.captureActive
                || WakeBus.commandCaptureActive || WakeBus.activityMic;
    }

    /** {@code onDone} (peut être null) est lancé à la fermeture de la boîte, quelle qu'en soit la cause. */
    static void show(Activity activity, Runnable onDone) {
        final String intro = AppLocale.t(R.string.topo_sample_intro);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(AppLocale.t(R.string.topo_sample_title))
                .setMessage(intro)
                .setPositiveButton(AppLocale.t(R.string.listen), null)
                .setNeutralButton(AppLocale.t(R.string.topo_other_voices), null)
                .setNegativeButton(AppLocale.t(R.string.stop), null)
                .setOnDismissListener(d -> {
                    TopoSynth.stop();   // « retour » ou toucher à côté : l'échantillon ne continue pas sans sa boîte
                    if (onDone != null) {
                        onDone.run();
                    }
                })
                .create();
        dialog.show();
        // Les boutons gardent la boîte ouverte (sauf « Arrêter ») : on peut enchaîner les paires sans refaire le geste caché.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> start(activity, dialog, pair));
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
            pair++;
            start(activity, dialog, pair);
        });
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener(v -> {
            TopoSynth.stop();
            dialog.dismiss();
        });
    }

    private static void start(Activity activity, AlertDialog dialog, int index) {
        if (clovisBusy()) {
            TopoSynth.stop();
            Toast.makeText(activity, AppLocale.t(R.string.topo_sample_busy), Toast.LENGTH_LONG).show();
            return;
        }
        dialog.setMessage(AppLocale.t(R.string.topo_sample_preparing));
        TopoSynth.play(activity, index, text -> {
            if (dialog.isShowing()) {
                dialog.setMessage(text);
            } else {
                Toast.makeText(activity.getApplicationContext(), text, Toast.LENGTH_SHORT).show();
            }
        });
    }
}
