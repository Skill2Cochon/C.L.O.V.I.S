package app.jarvis.pocket;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Person;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.json.JSONException;

/**
 * Écouteur de notifications (cahier 1.15 §5.1) : pousse au serveur, au moment où il arrive, un message des applis de
 * messagerie surveillées ({@code POST /api/copilot/notify}). L'utilisateur accorde lui-même l'accès dans Réglages -> Notifications ->
 * Accès aux notifications. Le tri est dans {@link MessageRules} (pur, testé) ; l'envoi se fait sur un fil unique, échec
 * ignoré : le sondage Termux reste le filet. Journal {@code JarvisWake} : paquet, nombre de lignes, statut HTTP ; jamais le
 * texte. Rien n'est poussé dans {@code onListenerConnected}.
 * Lot 3, L3 : l'instance reliée ({@link #instance}, posée dans {@code onListenerConnected}, effacée à la déconnexion)
 * sert au pont un instantané des notifications actives ({@link #snapshot}) ; absente = refus {@code listener_off},
 * jamais d'attente. Les actions de réponse (ReplyActions, 1.17) ne changent pas.
 */
public final class MessageListener extends NotificationListenerService {
    private static final String TAG = "JarvisWake";
    /** Étiquette du journal de la file locale et de l'énergie (contrat 1.48, §6). */
    private static final String TAG_COPILOT = "JarvisCopilot";
    private static final String PATH = "/api/copilot/notify";
    /** 1.48 (L3) : notifications dont l'envoi a échoué, en mémoire vive seulement (50 au plus, aucun texte sur disque). */
    private static final NotifyQueue<NotifyPayload> RETRY = new NotifyQueue<>();
    private static int resent;
    private static final String KEY_SENDER = "sender";
    private static final String KEY_SENDER_PERSON = "sender_person";
    private static final String KEY_TEXT = "text";
    private static final String KEY_TIME = "time";

    /** Instance reliée au système (null hors liaison). Lue par le pont, sur ses propres fils. */
    private static volatile MessageListener instance;

    private ExecutorService sender;

    /** Vrai si l'écouteur est relié : l'instantané des notifications est lisible. */
    static boolean connected() {
        return instance != null;
    }

    /**
     * Instantané des notifications actives (lot 3, L3). Non relié, ou liste refusée par Android : Failure listener_off.
     * Une notification illisible est écartée et seulement comptée dans le journal (jamais son contenu).
     */
    static List<PhoneRows.Notice> snapshot() throws PhoneActions.Failure {
        MessageListener current = instance;
        if (current == null) {
            throw new PhoneActions.Failure("listener_off", null);
        }
        StatusBarNotification[] active;
        try {
            active = current.getActiveNotifications();
        } catch (RuntimeException e) {
            throw new PhoneActions.Failure("listener_off", null);
        }
        if (active == null) {
            throw new PhoneActions.Failure("listener_off", null);
        }
        List<PhoneRows.Notice> out = new ArrayList<>(active.length);
        int skipped = 0;
        for (StatusBarNotification sbn : active) {
            try {
                out.add(notice(sbn));
            } catch (RuntimeException e) {
                skipped++;
            }
        }
        if (skipped > 0) {
            Log.w(TAG, "écouteur : instantané, " + skipped + " notification(s) illisible(s) écartée(s)");
        }
        return out;
    }

    private static PhoneRows.Notice notice(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null || notification.extras == null ? new Bundle() : notification.extras;
        List<String> lines = new ArrayList<>();
        CharSequence[] raw = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        for (int i = 0; raw != null && i < raw.length; i++) {
            if (raw[i] != null) {
                lines.add(raw[i].toString());
            }
        }
        return new PhoneRows.Notice(sbn.getKey(), sbn.getId(), sbn.getTag(),
                notification == null ? null : notification.getGroup(), sbn.getPackageName(),
                text(extras, Notification.EXTRA_TITLE), text(extras, Notification.EXTRA_TEXT), lines,
                notification == null ? 0 : notification.when);
    }

    /** État de l'accès (lecture seule) : L'utilisateur l'accorde dans Android, l'app ne peut que l'afficher. */
    static boolean accessGranted(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return false;
        }
        try {
            return manager.isNotificationListenerAccessGranted(new ComponentName(context, MessageListener.class));
        } catch (RuntimeException e) {
            Log.w(TAG, "écouteur : état de l'accès illisible (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sender = Executors.newSingleThreadExecutor(r -> new Thread(r, "jarvis-notify"));
    }

    @Override
    public void onDestroy() {
        clearInstance();
        ListenHub.callNoticesCleared();
        ReplyActions.setConnected(false);
        if (sender != null) {
            sender.shutdownNow();
        }
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        noteOngoingCall(sbn);
        noteSeen(sbn);
        try {
            handlePosted(sbn);
        } catch (RuntimeException e) {
            // Un extra inattendu ne doit jamais faire tomber le service d'écoute.
            Log.w(TAG, "écouteur : notification ignorée (" + e.getClass().getSimpleName() + ")");
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        ReplyActions.setConnected(true);
        AccessReporter.changed(this);
        rebuildCallNotices();
    }

    /** Écoute muette : reconstruit la table des avis d'appel depuis les notifications déjà affichées (métadonnées seulement). */
    private void rebuildCallNotices() {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            ListenHub.callNoticesCleared();      // la table est refaite à neuf : un avis disparu pendant la coupure ne reste pas
            if (active != null) {
                for (StatusBarNotification s : active) {
                    noteOngoingCall(s);
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "écouteur : avis d'appel non relus (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void clearInstance() {
        if (instance == this) {
            instance = null;
        }
    }

    @Override
    public void onListenerDisconnected() {
        // Plus de notifications vues : aucune action de réponse ne peut rester (spec 1.17 §1).
        clearInstance();
        ListenHub.callNoticesCleared();   // on ne voit plus rien : aucun avis d'appel ne peut rester (spécification)
        ReplyActions.setConnected(false);
        AccessReporter.changed(this);
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null) {
            ReplyActions.forget(sbn.getKey());
            ListenHub.callNoticeRemoved(sbn.getKey());
            if (WakeBus.listening && sbn.getPackageName().equals(getPackageName())
                    && sbn.getId() == ListenNotifier.ID_LISTENING) {
                // Écoute muette : sa notification a disparu (coupée par l'utilisateur) : la boucle clôt (autoClose).
                ListenHub.noticeHidden = true;
            }
        }
        if (sbn == null || sbn.getPackageName().equals(getPackageName()) || !MessageRules.isWatched(sbn.getPackageName())) {
            return;
        }
        send(NotifyPayload.removed(sbn.getKey(), sbn.getPackageName(), nullToEmpty(sbn.getTag())), 0);
    }

    /**
     * 1.69 : retient le NOM du paquet qui poste une notification (liste « Applications que Jarvis gère » des Réglages).
     * Ni titre, ni texte, ni extra n'est lu ; rien n'est envoyé ni journalisé. Jarvis lui-même et les notifications
     * permanentes sont écartés.
     */
    private void noteSeen(StatusBarNotification sbn) {
        try {
            if (sbn != null && !sbn.isOngoing() && !sbn.getPackageName().equals(getPackageName())) {
                NotifSeen.note(this, sbn.getPackageName());
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "écouteur : paquet vu non noté (" + e.getClass().getSimpleName() + ")");
        }
    }

    /**
     * Écoute muette (1.36, lots 3b et 4) : note l'avis d'un appel d'un autre paquet que Jarvis : notification de catégorie
     * appel « en cours » OU portant un écran plein (sonnerie d'une messagerie : {@code ringing}). Métadonnées seulement
     * (paquet, clé, heure, drapeaux) : ni titre, ni texte, ni extra n'est lu ; rien n'est envoyé ni journalisé.
     */
    private void noteOngoingCall(StatusBarNotification sbn) {
        try {
            Notification n = sbn == null ? null : sbn.getNotification();
            if (n != null && !sbn.getPackageName().equals(getPackageName())
                    && Notification.CATEGORY_CALL.equals(n.category)) {
                boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
                boolean fullScreen = n.fullScreenIntent != null;
                if (CallNotices.counts(true, ongoing, fullScreen)) {
                    ListenHub.callNoticePosted(sbn.getKey(), sbn.getPackageName(), sbn.getPostTime(), fullScreen);
                } else {
                    ListenHub.callNoticeRemoved(sbn.getKey());   // appel devenu « manqué » sous la même clé : plus un avis
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "écouteur : notification d'appel ignorée (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void handlePosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return;
        }
        Notification notification = sbn.getNotification();
        String pkg = sbn.getPackageName();
        // Écarts AVANT toute lecture des extras (décision 3).
        MessageRules.Kind kind = MessageRules.classify(pkg, pkg.equals(getPackageName()),
                (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0,
                (notification.flags & Notification.FLAG_ONGOING_EVENT) != 0);
        if (kind == MessageRules.Kind.CALL) {
            send(NotifyPayload.call(sbn.getKey(), pkg, sbn.getPostTime()), 0);
        } else if (kind == MessageRules.Kind.MESSAGE) {
            // Action de réponse gardée en mémoire seulement (1.17) ; aucun contenu lu pour cela.
            if (ReplyRules.packageAllowed(pkg, getPackageName(), MessageRules.watched())) {
                try {
                    ReplyActions.remember(sbn.getKey(), pkg, notification);
                } catch (RuntimeException e) {
                    ReplyActions.forget(sbn.getKey());
                    Log.w(TAG, "écouteur : action de réponse illisible (" + e.getClass().getSimpleName() + ")");
                }
            }
            Bundle extras = notification.extras == null ? new Bundle() : notification.extras;
            List<NotifyPayload.Line> lines = readLines(extras);
            send(NotifyPayload.posted(sbn.getKey(), pkg, nullToEmpty(sbn.getTag()), sbn.getPostTime(),
                    text(extras, Notification.EXTRA_TITLE), text(extras, Notification.EXTRA_TEXT),
                    text(extras, Notification.EXTRA_CONVERSATION_TITLE),
                    extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false), lines), lines.size());
        }
    }

    /** Lignes historiques puis récentes, de la plus ancienne à la plus récente. */
    private static List<NotifyPayload.Line> readLines(Bundle extras) {
        String selfName = personName(extras.get(Notification.EXTRA_MESSAGING_PERSON));
        List<NotifyPayload.Line> lines = new ArrayList<>();
        addLines(lines, extras.getParcelableArray(Notification.EXTRA_HISTORIC_MESSAGES), selfName);
        addLines(lines, extras.getParcelableArray(Notification.EXTRA_MESSAGES), selfName);
        return lines;
    }

    private static void addLines(List<NotifyPayload.Line> out, Parcelable[] bundles, String selfName) {
        for (int i = 0; bundles != null && i < bundles.length; i++) {
            if (!(bundles[i] instanceof Bundle)) {
                continue;
            }
            Bundle line = (Bundle) bundles[i];
            CharSequence body = line.getCharSequence(KEY_TEXT);
            if (body == null || body.length() == 0) {
                continue;
            }
            Object person = line.get(KEY_SENDER_PERSON);
            CharSequence senderText = line.getCharSequence(KEY_SENDER);
            String personName = personName(person);
            boolean self = MessageRules.isSelfLine(senderText != null, person != null, personName, selfName);
            String name = senderText != null ? senderText.toString() : nullToEmpty(personName);
            out.add(new NotifyPayload.Line(name, body.toString(), line.getLong(KEY_TIME, 0), self));
        }
    }

    private static String personName(Object person) {
        if (person instanceof Person) {
            CharSequence name = ((Person) person).getName();
            return name == null ? null : name.toString();
        }
        return null;
    }

    private static String text(Bundle extras, String key) {
        CharSequence value = extras.getCharSequence(key);
        return value == null ? "" : value.toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private void send(NotifyPayload payload, int lineCount) {
        final Context app = getApplicationContext();
        try {
            sender.execute(() -> post(app, payload, lineCount));
        } catch (RejectedExecutionException e) {
            Log.i(TAG, "écouteur : envoi refusé (service arrêté)");
        }
    }

    private static void post(Context app, NotifyPayload payload, int lineCount) {
        String key = new PairingStore(app).key();
        if (key.isEmpty()) {
            return;
        }
        int status = transmit(key, payload, lineCount);
        if (NotifyQueue.retryable(status)) {
            RETRY.offer(payload);
            Log.i(TAG_COPILOT, "notification : file locale " + RETRY.size() + ", renvoi " + resent);
        } else if (status > 0) {
            flush(key);      // le serveur répond : ce qui attendait repart au même moment
        }
    }

    private static int transmit(String key, NotifyPayload payload, int lineCount) {
        try {
            JarvisHttp.Response response = JarvisHttp.postJson(PATH, key, payload.toJson(), Config.NOTIFY_TIMEOUT_MS);
            Log.i(TAG, "écouteur : " + payload.event + " " + payload.pkg + " lignes=" + lineCount + " statut="
                    + response.status);
            return response.status;
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "écouteur : " + payload.event + " " + payload.pkg + " non transmis ("
                    + e.getClass().getSimpleName() + ")");
            return -1;
        }
    }

    /** Renvoie la file locale (du plus ancien au plus récent) ; ce qui échoue de nouveau y retourne, borné à 50. */
    private static synchronized void flush(String key) {
        resent += NotifyQueue.resend(RETRY, old -> transmit(key, old, 0));
        if (RETRY.size() > 0 || resent > 0) {
            Log.i(TAG_COPILOT, "notification : file locale " + RETRY.size() + ", renvoi " + resent);
        }
    }

    /** Quand {@code /api/wait} répond après une erreur : renvoi de la file locale, sur le fil appelant. */
    static void flushQueue(Context context) {
        if (RETRY.size() == 0) {
            return;
        }
        String key = new PairingStore(context.getApplicationContext()).key();
        if (!key.isEmpty()) {
            flush(key);
        }
    }
}
