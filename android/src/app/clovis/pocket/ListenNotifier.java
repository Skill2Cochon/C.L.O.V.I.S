package app.clovis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * Notifications de l'écoute muette (1.36, lot 3b), sur le canal {@code clovis_listen} (importance basse, ni son ni
 * vibration : le canal des accords sonnerait pendant une écoute ou un appel). Écoute en cours : épinglée, avec
 * « Arrêter » et « Tout effacer », version publique « Clovis écoute ». Messages, aide et proposition d'appel : des
 * phrases FIXES, jamais un mot entendu. Le résultat d'analyse est dans {@link ListenResultNotice}. Implémente
 * {@link ListenPorts.Notifier}. Appelable depuis n'importe quel fil.
 *
 * <p>1.46 : UNE exception, le résultat qui porte au moins une proposition. Il passe par un canal NEUF,
 * {@code clovis_listen_result} « Résultat d'écoute » (importance haute pour le bandeau, toujours sans son ni vibration ;
 * l'importance d'un canal existant ne se change pas par code). Tout le reste, résultat vide compris, reste sur le canal
 * muet : l'écoute EN COURS ne change pas.
 */
final class ListenNotifier implements ListenPorts.Notifier {
    static final String CHANNEL = ListenResults.Notice.CHANNEL_MUTE;
    /** Canal du bandeau de résultat (1.46) : utilisé seulement s'il y a au moins une proposition. */
    static final String CHANNEL_RESULT = ListenResults.Notice.CHANNEL_RESULT;
    static final String CHANNEL_RESULT_NAME = ListenResults.Notice.CHANNEL_RESULT_NAME;
    static final int ID_LISTENING = 47;
    static final int ID_MESSAGE = 48;
    static final int ID_RESULT = 49;
    static final int ID_OFFER = 50;
    static final String PUBLIC_LISTENING = AppLocale.t(R.string.listen_public);
    static final String OFFER_TITLE = AppLocale.t(R.string.listen_offer_title);
    static final String OFFER_TEXT = AppLocale.t(R.string.listen_offer_text);
    static final String OFFER_YES = AppLocale.t(R.string.listen_offer_yes);
    static final String OFFER_NO = "Non";
    private static final String TITLE_LISTENING = AppLocale.t(R.string.listen_title);
    private static final String TEXT_LISTENING = AppLocale.t(R.string.listen_text);

    private final Context context;
    private final ListenResultNotice result;

    ListenNotifier(Context context, ListenResults results) {
        this.context = context.getApplicationContext();
        this.result = new ListenResultNotice(this.context, results);
    }

    static void ensureChannel(Context context) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m == null || m.getNotificationChannel(CHANNEL) != null) {
            return;
        }
        NotificationChannel c = new NotificationChannel(CHANNEL, AppLocale.t(R.string.listen_channel_name), NotificationManager.IMPORTANCE_LOW);
        c.setSound(null, null);
        c.enableVibration(false);
        c.setShowBadge(false);
        c.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        m.createNotificationChannel(c);
    }

    /** Canal du bandeau de résultat : importance haute (bandeau), mais ni son, ni vibration, ni pastille. */
    static void ensureResultChannel(Context context) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m == null || m.getNotificationChannel(CHANNEL_RESULT) != null) {
            return;
        }
        NotificationChannel c = new NotificationChannel(CHANNEL_RESULT, CHANNEL_RESULT_NAME,
                NotificationManager.IMPORTANCE_HIGH);
        c.setSound(null, null);
        c.enableVibration(false);
        c.setShowBadge(false);
        c.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        m.createNotificationChannel(c);
    }

    static Notification.Builder builder(Context context, String title, String text) {
        return builder(context, title, text, false);
    }

    /** {@code stopButton} : la version publique (écran verrouillé) porte le seul bouton « Arrêter », aucun contenu. */
    static Notification.Builder builder(Context context, String title, String text, boolean stopButton) {
        return builder(context, CHANNEL, title, text, stopButton);
    }

    /** Même notification sur le canal demandé : {@link #CHANNEL} (muet) ou {@link #CHANNEL_RESULT} (bandeau). */
    static Notification.Builder builder(Context context, String wanted, String title, String text, boolean stopButton) {
        final String channel = CHANNEL_RESULT.equals(wanted) ? CHANNEL_RESULT : CHANNEL;
        if (CHANNEL_RESULT.equals(channel)) {
            ensureResultChannel(context);
        } else {
            ensureChannel(context);
        }
        Notification.Builder pubBuilder = new Notification.Builder(context, channel)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle(PUBLIC_LISTENING);
        if (stopButton) {
            pubBuilder.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.stop),
                    broadcast(context, ListenActionReceiver.ACTION_STOP, 1, "", 0)).build());
        }
        Notification pub = pubBuilder.build();
        return new Notification.Builder(context, channel).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(title).setContentText(text).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(pub).setOnlyAlertOnce(true);
    }

    /** Action de bouton : diffusion explicite, immuable, vers un récepteur non exporté. */
    static PendingIntent broadcast(Context context, String action, int code, String session, int index) {
        Intent i = new Intent(action).setComponent(new ComponentName(context, ListenActionReceiver.class))
                .putExtra(ListenActionReceiver.EXTRA_SESSION, session).putExtra(ListenActionReceiver.EXTRA_INDEX, index);
        return PendingIntent.getBroadcast(context, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent openApp(Context context) {
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, 7, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void post(int id, Notification n) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m != null) {
            m.notify(id, n);
        }
    }

    void cancel(int id) {
        NotificationManager m = context.getSystemService(NotificationManager.class);
        if (m != null) {
            m.cancel(id);
        }
    }

    /** Écoute en cours (épinglée, chronomètre) ou fin. */
    void listening(boolean on) {
        if (!on) {
            cancel(ID_LISTENING);
            return;
        }
        ListenHub.noticeHidden = false;
        Notification.Builder b = builder(context, TITLE_LISTENING, TEXT_LISTENING, true).setOngoing(true)
                .setUsesChronometer(true).setWhen(System.currentTimeMillis()).setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(openApp(context));
        b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.stop),
                broadcast(context, ListenActionReceiver.ACTION_STOP, 1, "", 0)).build());
        b.addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.clear_all),
                broadcast(context, ListenActionReceiver.ACTION_ABORT, 2, "", 0)).build());
        post(ID_LISTENING, b.build());
    }

    /** Mesure du micro (essais C1 à C5) : notification visible pendant toute la mesure, aucun son gardé. */
    void probe(boolean on) {
        if (!on) {
            cancel(ID_LISTENING);
            return;
        }
        post(ID_LISTENING, builder(context, "Mesure du micro (essai)", AppLocale.t(R.string.listen_probe_text))
                .setOngoing(true).setCategory(Notification.CATEGORY_SERVICE).build());
    }

    /** « Écouter cet appel ? » : deux boutons, jamais de démarrage sans « J'ai prévenu, écouter ». */
    void offer() {
        Notification.Builder b = builder(context, OFFER_TITLE, OFFER_TEXT).setAutoCancel(true)
                .setCategory(Notification.CATEGORY_CALL);
        b.addAction(new Notification.Action.Builder(null, OFFER_YES,
                broadcast(context, ListenActionReceiver.ACTION_OFFER_YES, 3, "", 0)).build());
        b.addAction(new Notification.Action.Builder(null, OFFER_NO,
                broadcast(context, ListenActionReceiver.ACTION_OFFER_NO, 4, "", 0)).build());
        post(ID_OFFER, b.build());
    }

    @Override
    public void hint(String text) {
        message(text);
    }

    /** Phrase fixe (refus, séance perdue, analyse absente). */
    @Override
    public void message(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        post(ID_MESSAGE, builder(context, AppLocale.t(R.string.listen_channel_name), text).setAutoCancel(true)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(openApp(context)).build());
    }

    @Override
    public void result(ListenWire.ResultView view, String callNote) {
        result.show(view, callNote);
    }
}
