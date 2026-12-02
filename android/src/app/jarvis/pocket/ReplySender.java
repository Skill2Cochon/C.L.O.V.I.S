package app.jarvis.pocket;

import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * Exécute une tâche {@code reply} (spec 1.17 §1) : texte posé dans les {@code RemoteInput} à saisie libre de l'action
 * retenue, source FREE_FORM, puis {@code PendingIntent.send} — comme une montre ou Android Auto. Rien ne déverrouille,
 * aucune activité n'est lancée (les actions vers une activité sont écartées dès {@link ReplyActions}). Journal : id,
 * paquet, statut ; jamais le texte ni la clé de notification.
 */
final class ReplySender {
    private static final String TAG = "JarvisWake";

    private ReplySender() {
    }

    /** Statut du contrat : {@code sent}, {@code no_action}, {@code gone} ou {@code error}. */
    static String send(Context context, String jobId, String pkg, java.util.List<String> keys, String text) {
        if (!ReplyActions.connected() && !MessageListener.accessGranted(context)) {
            Log.i(TAG, "boîte d'envoi : " + jobId + " reply " + pkg + " gone (accès aux notifications non accordé)");
            return "gone";
        }
        ReplyRules.Choice choice = ReplyRules.choose(keys, k -> ReplyActions.state(k, pkg));
        if (!choice.usable()) {
            return choice.status;
        }
        // Retirée AVANT l'envoi : la même action ne peut jamais servir deux fois.
        ReplyActions.Entry entry = ReplyActions.take(choice.key, pkg);
        if (entry == null || !entry.usable()) {
            return "gone";
        }
        return fire(context, entry, text);
    }

    private static String fire(Context context, ReplyActions.Entry entry, String text) {
        Intent fill = new Intent();
        Bundle results = new Bundle();
        for (RemoteInput input : entry.inputs) {
            results.putCharSequence(input.getResultKey(), text);
        }
        try {
            RemoteInput.addResultsToIntent(entry.inputs, fill, results);
            RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
            entry.intent.send(context, 0, fill);
            return "sent";
        } catch (PendingIntent.CanceledException e) {
            return "gone";
        } catch (RuntimeException e) {
            Log.w(TAG, "boîte d'envoi : réponse en échec (" + e.getClass().getSimpleName() + ")");
            return "error";
        }
    }
}
