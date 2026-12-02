package app.clovis.pocket;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * Notification de fin d'écoute (1.36, lot 3b ; refaite en 1.46, décision D2). Avec au moins une proposition : BANDEAU sur
 * le canal neuf {@link ListenNotifier#CHANNEL_RESULT} (sans son, ni vibration, ni voix), titre « N propositions » ; 1 =
 * « Accepter » (ouvre {@link ListenActionActivity}, donc le déverrouillage est exigé sur l'écran verrouillé) et
 * « Ignorer » ; 2 ou 3 = « Voir » (ouvre la page) et « Tout ignorer ». À vide : PAS de bandeau, une ligne discrète sur le
 * canal muet {@link ListenNotifier#CHANNEL} qui dit pourquoi en clair (« Appel trop court », « Rien à proposer »,
 * « Analyse en échec », « Aucune clé »), sans bouton et sans le résumé. Version privée sur l'écran verrouillé (publique :
 * « Clovis a fini d'écouter », aucun texte entendu), effaçable. Le choix du canal, du titre et du texte est dans
 * {@link ListenResults.Notice} (pur, testé sur PC). Le résultat est gardé en mémoire vive ({@link ListenResults}) le
 * temps de décider ; rien n'est journalisé : la trace ({@link ListenTrace}, étapes RESULTAT et AFFICHE) ne reçoit que
 * des codes fermés. Relecture de la 1.46 : téléphone verrouillé au moment du bandeau, le texte privé est fixe lui aussi
 * (Android montre le texte privé sur l'écran verrouillé quand l'utilisateur n'a pas caché le contenu sensible).
 */
final class ListenResultNotice {
    static final String PUBLIC_DONE = ListenResults.Notice.PUBLIC_DONE;

    private final Context context;
    private final ListenResults results;

    ListenResultNotice(Context context, ListenResults results) {
        this.context = context;
        this.results = results;
    }

    void show(ListenWire.ResultView view, String callNote) {
        results.put(view, callNote);
        KeyguardManager guard = context.getSystemService(KeyguardManager.class);
        boolean locked = guard == null || guard.isKeyguardLocked();    // dans le doute : verrouillé, texte fixe
        ListenResults.Notice plan = ListenResults.Notice.of(view, locked);
        Notification pub = new Notification.Builder(context, plan.channel)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle(plan.publicTitle).build();
        Notification.Builder b = ListenNotifier.builder(context, plan.channel, plan.title, plan.text, false)
                .setPublicVersion(pub).setAutoCancel(true).setOnlyAlertOnce(!plan.banner)
                .setStyle(new Notification.BigTextStyle().bigText(plan.text))
                .setContentIntent(ListenNotifier.openApp(context));
        if (plan.buttons == ListenResults.Notice.Buttons.ACCEPT) {
            b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.accept), accept(view.session)).build());
            b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.ignore), ListenNotifier.broadcast(context,
                    ListenActionReceiver.ACTION_IGNORE, 5, view.session, 0)).build());
        } else if (plan.buttons == ListenResults.Notice.Buttons.VIEW) {
            b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.view), ListenNotifier.openApp(context)).build());
            b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.ignore_all), ListenNotifier.broadcast(context,
                    ListenActionReceiver.ACTION_IGNORE_ALL, 6, view.session, 0)).build());
        }
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m != null) {
            m.notify(ListenNotifier.ID_RESULT, b.build());
        }
        plan.trace(ListenTrace.shared(), m != null);
    }

    private PendingIntent accept(String session) {
        Intent i = new Intent(context, ListenActionActivity.class).setComponent(
                new ComponentName(context, ListenActionActivity.class))
                .putExtra(ListenActionReceiver.EXTRA_SESSION, session).putExtra(ListenActionReceiver.EXTRA_INDEX, 0)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return PendingIntent.getActivity(context, 8, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
