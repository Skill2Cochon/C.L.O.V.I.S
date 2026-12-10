package app.clovis.pocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Notifications du mode éveil : présence permanente discrète et demande d'accord prioritaire. */
final class WakeNotifier {
    static final int ID_FOREGROUND = 41;
    static final int ID_CONFIRM = 42;
    /** 1.42 : « Le micro de veille est de nouveau ouvert » (retour silencieux du serveur à continuous). */
    static final int ID_MIC_RETURN = 55;
    /** 1.48 (L9) : « N messages en attente », notification silencieuse après deux questions sans réponse. */
    static final int ID_WAITING = 56;
    /** 1.48 (L4) : notification du service de premier plan court d'une écoute d'appel. */
    static final int ID_CALL_LISTEN = 57;

    static final String EXTRA_ID_TEXT = "confirm_id";
    static final String EXTRA_ID_NUMERIC = "confirm_numeric";
    static final String EXTRA_ACCEPTED = "confirm_accepted";

    private static final String CHANNEL_WAKE = "clovis_wake";
    private static final String CHANNEL_CONFIRM = "clovis_confirm";
    private static final int REQUEST_OPEN = 1;
    private static final int REQUEST_STOP = 2;
    private static final int REQUEST_YES = 3;
    private static final int REQUEST_NO = 4;

    private WakeNotifier() {
    }

    private static void ensureChannels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel wake = new NotificationChannel(CHANNEL_WAKE, AppLocale.t(R.string.wake_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        wake.setSound(null, null);
        wake.enableVibration(false);
        wake.setShowBadge(false);
        NotificationChannel confirm = new NotificationChannel(CHANNEL_CONFIRM, AppLocale.t(R.string.confirm_channel_name),
                NotificationManager.IMPORTANCE_HIGH);
        manager.createNotificationChannel(wake);
        manager.createNotificationChannel(confirm);
    }

    private static PendingIntent openApp(Context context) {
        Intent open = new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, REQUEST_OPEN, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Notification de premier plan du mode continuous : texte et signature de la 1.41. */
    static Notification foreground(Context context) {
        return foreground(context, MicMode.CONTINUOUS);
    }

    /** 1.42 : notification de premier plan pour un mode d'écoute ; le texte vient de {@link MicMode}. */
    static Notification foreground(Context context, MicMode mode) {
        ensureChannels(context);
        Intent stop = new Intent(context, WakeService.class).setAction(WakeService.ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(context, REQUEST_STOP, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context, CHANNEL_WAKE)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle((mode == null ? MicMode.CONTINUOUS : mode).notificationText())
                .setContentIntent(openApp(context))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setGroup("clovis_bg")
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(null, AppLocale.t(R.string.mute), stopIntent).build())
                .build();
    }

    /** 1.42 : change le texte au changement de mode, par notify sur le même identifiant (jamais un nouveau startForeground). */
    static void updateForeground(Context context, MicMode mode) {
        context.getSystemService(NotificationManager.class).notify(ID_FOREGROUND, foreground(context, mode));
    }

    /** 1.42 : notification visible, une seule, quand le serveur ramène seul le mode à continuous (vu par le sondage). */
    static void showMicReturned(Context context) {
        ensureChannels(context);
        Notification note = new Notification.Builder(context, CHANNEL_WAKE)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(MicMode.RETURN_NOTICE)
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build();
        context.getSystemService(NotificationManager.class).notify(ID_MIC_RETURN, note);
    }

    /**
     * 1.48 (L9) : deux questions sans réponse, au lieu de la sourdine muette : une notification SILENCIEUSE (canal
     * d'importance basse : ni son, ni vibration, ni fenêtre) qui dit seulement le nombre de dossiers en attente.
     */
    static void showWaiting(Context context, String text) {
        ensureChannels(context);
        Notification note = new Notification.Builder(context, CHANNEL_WAKE)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(text)
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build();
        context.getSystemService(NotificationManager.class).notify(ID_WAITING, note);
    }

    static Notification callListening(Context context) {
        ensureChannels(context);
        return new Notification.Builder(context, CHANNEL_WAKE)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(AppLocale.t(R.string.wake_call_title))
                .setContentIntent(openApp(context))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setGroup("clovis_bg")
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }

    static void clearWaiting(Context context) {
        context.getSystemService(NotificationManager.class).cancel(ID_WAITING);
    }

    /** Carte d'accord en cours, gardée en mémoire seulement pour l'afficher en entier au déverrouillage (1.32). */
    private static final class Card {
        final String idText;
        final boolean numeric;
        final String summary;

        Card(String idText, boolean numeric, String summary) {
            this.idText = idText;
            this.numeric = numeric;
            this.summary = summary;
        }
    }

    private static Card currentCard;
    /** Vrai tant que la carte affichée est la version neutre (réglage « Masquer la carte… » et téléphone verrouillé). */
    private static boolean neutralShown;

    static synchronized void showConfirm(Context context, String idText, boolean numeric, String summary) {
        currentCard = new Card(idText, numeric, summary);
        post(context, currentCard, false, DeviceLockReporter.lockedNow(context));
    }

    /**
     * L'écran vient de s'éteindre : une carte complète encore affichée est reposée en neutre, sans nouvelle alerte
     * (réglage « Masquer la carte… » allumé seulement). Le système masque déjà le détail par la version publique ; ceci
     * retire aussi les boutons de l'écran verrouillé.
     */
    static synchronized void hideConfirmOnScreenOff(Context context) {
        Card card = currentCard;
        if (card == null || !SettingValues.confirmRepostNeutralOnScreenOff(
                AppSettings.hideConfirmWhenLocked(context), !neutralShown)) {
            return;
        }
        if (!WakeBus.isConfirmPending() || !card.idText.equals(WakeBus.confirmId())) {
            return;
        }
        post(context, card, true, true);
    }

    /**
     * Le téléphone vient d'être déverrouillé (ou l'écran allumé sans verrou) : la version neutre de la carte est remplacée
     * par la carte complète, sans nouvelle alerte. Sans effet si la carte n'est plus d'actualité.
     */
    static synchronized void refreshConfirm(Context context) {
        Card card = currentCard;
        if (card == null || !neutralShown || DeviceLockReporter.lockedNow(context)) {
            return;
        }
        if (!WakeBus.isConfirmPending() || !card.idText.equals(WakeBus.confirmId())) {
            currentCard = null;
            neutralShown = false;
            return;
        }
        post(context, card, true, false);
    }

    private static Notification.Builder base(Context context, boolean quiet) {
        return new Notification.Builder(context, CHANNEL_CONFIRM)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(AppLocale.t(R.string.confirm_title))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setOnlyAlertOnce(quiet);
    }

    private static Notification.Action yesNo(Context context, Card card, boolean accepted, boolean authRequired) {
        Notification.Action.Builder action = new Notification.Action.Builder(null, accepted ? "Oui" : "Non",
                answer(context, card.idText, card.numeric, accepted, accepted ? REQUEST_YES : REQUEST_NO));
        if (authRequired && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            action.setAuthenticationRequired(true);   // verrouillé, Oui / Non exigent le déverrouillage
        }
        return action.build();
    }

    private static void post(Context context, Card card, boolean quiet, boolean locked) {
        ensureChannels(context);
        boolean hide = AppSettings.hideConfirmWhenLocked(context);
        neutralShown = SettingValues.confirmCardNeutral(hide, locked);
        Notification.Builder builder = base(context, quiet);
        if (neutralShown) {
            // Écran verrouillé et réglage allumé : ni le détail ni les boutons, seulement le titre.
            builder.setVisibility(Notification.VISIBILITY_PUBLIC);
        } else {
            if (CardNotice.fits(card.summary)) {
                builder.setContentText(card.summary)
                        .setStyle(new Notification.BigTextStyle().bigText(card.summary))
                        .addAction(yesNo(context, card, true, hide))
                        .addAction(yesNo(context, card, false, hide));
            } else {
                // Texte long (sécurité 1.73) : aperçu, jamais de « Oui » sur un texte coupé ; « Non » gardé, toucher ouvre l'app.
                String shown = CardNotice.preview(card.summary) + "\n" + CardNotice.longLine(card.summary);
                builder.setContentText(CardNotice.preview(card.summary))
                        .setStyle(new Notification.BigTextStyle().bigText(shown))
                        .addAction(yesNo(context, card, false, hide));
            }
            if (hide) {
                // Réglage allumé, carte complète posée déverrouillé : si l'écran se verrouille ensuite, le système
                // montre la version publique (titre seul) à la place du détail.
                builder.setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setPublicVersion(base(context, true).setVisibility(Notification.VISIBILITY_PUBLIC).build());
            }
        }
        context.getSystemService(NotificationManager.class).notify(ID_CONFIRM, builder.build());
    }

    private static PendingIntent answer(Context context, String idText, boolean numeric, boolean accepted,
                                        int request) {
        Intent intent = new Intent(context, ConfirmReceiver.class)
                .setComponent(new ComponentName(context, ConfirmReceiver.class))
                .putExtra(EXTRA_ID_TEXT, idText)
                .putExtra(EXTRA_ID_NUMERIC, numeric)
                .putExtra(EXTRA_ACCEPTED, accepted);
        return PendingIntent.getBroadcast(context, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static synchronized void cancelConfirm(Context context) {
        currentCard = null;
        neutralShown = false;
        context.getSystemService(NotificationManager.class).cancel(ID_CONFIRM);
    }
}
