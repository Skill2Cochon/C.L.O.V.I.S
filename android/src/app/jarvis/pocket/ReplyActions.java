package app.jarvis.pocket;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.os.Build;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Actions de réponse des notifications de messagerie retenues (spec 1.17 §1), EN MÉMOIRE SEULEMENT (jamais sur disque).
 * Clé = {@code sbn.getKey()} ; une nouvelle notification de même clé remplace l'entrée ; une notification sans action
 * utilisable laisse une entrée « connue sans action » ({@code no_action}). 64 entrées au plus, 3 h de vie. Retrait :
 * notification partie, écouteur déconnecté. Le choix de l'action est dans {@link ReplyRules} (pur).
 */
final class ReplyActions {
    static final int MAX_ENTRIES = 64;
    static final long LIFETIME_MS = 3 * 3600 * 1000L;

    /** Entrée immuable ; {@code intent} nul = notification connue sans action utilisable. */
    static final class Entry {
        final String pkg;
        final PendingIntent intent;
        final RemoteInput[] inputs;
        final long atMs;

        Entry(String pkg, PendingIntent intent, RemoteInput[] inputs, long atMs) {
            this.pkg = pkg;
            this.intent = intent;
            this.inputs = inputs == null ? new RemoteInput[0] : inputs.clone();
            this.atMs = atMs;
        }

        boolean usable() {
            return intent != null && inputs.length > 0;
        }
    }

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    /** Écouteur de notifications connecté (accès accordé par l'utilisateur et service lié par Android). */
    private static volatile boolean connected;

    private ReplyActions() {
    }

    static void setConnected(boolean value) {
        connected = value;
        if (!value) {
            clear();
        }
    }

    static boolean connected() {
        return connected;
    }

    /** Range l'action de réponse de la notification (ou une entrée sans action si aucune n'est admissible). */
    static void remember(String key, String pkg, Notification notification) {
        if (key == null || key.isEmpty() || pkg == null || notification == null) {
            return;
        }
        Notification.Action action = pickAction(notification);
        RemoteInput[] inputs = action == null ? null : freeFormInputs(action.getRemoteInputs());
        Entry entry = action == null || inputs.length == 0
                ? new Entry(pkg, null, null, SystemClock.elapsedRealtime())
                : new Entry(pkg, action.actionIntent, inputs, SystemClock.elapsedRealtime());
        synchronized (ENTRIES) {
            ENTRIES.remove(key);
            ENTRIES.put(key, entry);
            pruneLocked(SystemClock.elapsedRealtime());
        }
    }

    static void forget(String key) {
        if (key == null) {
            return;
        }
        synchronized (ENTRIES) {
            ENTRIES.remove(key);
        }
    }

    static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
    }

    /** État d'une clé pour le paquet attendu (une entrée d'un autre paquet compte comme inconnue). */
    static ReplyRules.KeyState state(String key, String pkg) {
        synchronized (ENTRIES) {
            pruneLocked(SystemClock.elapsedRealtime());
            Entry e = ENTRIES.get(key);
            if (e == null || !e.pkg.equals(pkg)) {
                return ReplyRules.KeyState.UNKNOWN;
            }
            return e.usable() ? ReplyRules.KeyState.USABLE : ReplyRules.KeyState.NO_ACTION;
        }
    }

    /** Retire l'entrée et la rend (avant tout envoi : une entrée ne sert qu'une fois) ; null si absente ou autre paquet. */
    static Entry take(String key, String pkg) {
        synchronized (ENTRIES) {
            pruneLocked(SystemClock.elapsedRealtime());
            Entry e = ENTRIES.get(key);
            if (e == null || !e.pkg.equals(pkg)) {
                return null;
            }
            ENTRIES.remove(key);
            return e;
        }
    }

    static int size() {
        synchronized (ENTRIES) {
            return ENTRIES.size();
        }
    }

    private static void pruneLocked(long now) {
        Iterator<Entry> it = ENTRIES.values().iterator();
        while (it.hasNext()) {
            if (now - it.next().atMs > LIFETIME_MS) {
                it.remove();
            }
        }
        Iterator<String> oldest = ENTRIES.keySet().iterator();
        while (ENTRIES.size() > MAX_ENTRIES && oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    private static Notification.Action pickAction(Notification notification) {
        Notification.Action[] actions = notification.actions;
        List<Notification.Action> wearable = new Notification.WearableExtender(notification).getActions();
        ReplyRules.Pick pick = ReplyRules.pick(describe(actions == null ? new Notification.Action[0] : actions),
                describe(wearable.toArray(new Notification.Action[0])));
        if (pick == null) {
            return null;
        }
        return pick.wearable ? wearable.get(pick.index) : actions[pick.index];
    }

    private static List<ReplyRules.Candidate> describe(Notification.Action[] actions) {
        List<ReplyRules.Candidate> out = new ArrayList<>();
        for (int i = 0; i < actions.length; i++) {
            Notification.Action a = actions[i];
            if (a == null || a.actionIntent == null) {
                continue;
            }
            out.add(new ReplyRules.Candidate(i,
                    a.getSemanticAction() == Notification.Action.SEMANTIC_ACTION_REPLY,
                    freeFormInputs(a.getRemoteInputs()).length > 0, authenticationRequired(a), activity(a.actionIntent)));
        }
        return out;
    }

    /** Avant Android 12, l'information n'existe pas : prudence, l'action est écartée. */
    private static boolean authenticationRequired(Notification.Action a) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || a.isAuthenticationRequired();
    }

    /** Avant Android 12, impossible de savoir si l'intent ouvre un écran : prudence, écartée. */
    private static boolean activity(PendingIntent intent) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || intent.isActivity();
    }

    private static RemoteInput[] freeFormInputs(RemoteInput[] inputs) {
        List<RemoteInput> out = new ArrayList<>();
        for (int i = 0; inputs != null && i < inputs.length; i++) {
            if (inputs[i] != null && inputs[i].getAllowFreeFormInput()) {
                out.add(inputs[i]);
            }
        }
        return out.toArray(new RemoteInput[0]);
    }
}
