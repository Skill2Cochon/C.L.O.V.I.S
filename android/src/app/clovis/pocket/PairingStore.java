package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Clé d'appairage en SharedPreferences privées. Elle n'est jamais journalisée. Deux créneaux (cahier termux2 D1) : « key »
 * (Termux, inchangée) et « key_app » (mode intégré, créée par {@link AppPairing}) ; {@link #key()} rend celle du mode courant.
 */
final class PairingStore {
    private static final String PREFS = "clovis_pairing";
    private static final String PREF_KEY = "key";
    private static final String PREF_REJECTED = "rejected";

    private final SharedPreferences prefs;
    private final Context context;

    PairingStore(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Vrai si une clé Termux existe déjà (installation d'avant le serveur intégré) ; lecture seule, sans passer par le mode. */
    static boolean hasTermuxKey(Context context) {
        String key = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_KEY, "");
        return key != null && !key.isEmpty();
    }

    /** Clé du mode courant : « key » en Termux, « key_app » en mode intégré (jamais l'une pour l'autre). */
    String key() {
        // Lecture seule (fil principal possible) : la clé de l'app est créée par ServerLauncher (fil EXEC), jamais ici.
        return PairingSlots.pick(ServerMode.read(context), termuxKey(), AppPairing.peek(context));
    }

    /** Clé du créneau de Termux, quel que soit le mode (la passation s'en sert comme preuve de cohérence, jamais comme clé de signature). */
    synchronized String termuxKey() {
        String key = prefs.getString(PREF_KEY, "");
        return key == null ? "" : key;
    }

    synchronized void markRejected() {
        if (!PairingSlots.rejectAllowed(ServerMode.read(context))) {
            return;   // mode intégré : le drapeau « refusée » ne concerne que la clé Termux
        }
        prefs.edit().putBoolean(PREF_REJECTED, true).apply();
    }

    /**
     * Enregistre la clé proposée seulement si aucune clé n'existe ou si la clé actuelle est refusée.
     * Appel réseau possible : à lancer hors du fil principal. Renvoie true si la clé a été enregistrée.
     * Mode intégré : l'intention PAIR (activité exportée) est ignorée, rien n'est enregistré.
     */
    boolean offer(String candidate) {
        if (candidate == null || candidate.isEmpty() || !PairingSlots.pairAllowed(ServerMode.read(context))) {
            return false;
        }
        if (termuxKey().isEmpty() || isFlaggedRejected() || currentKeyIsRejected()) {
            store(candidate);
            return true;
        }
        return false;
    }

    private synchronized boolean isFlaggedRejected() {
        return prefs.getBoolean(PREF_REJECTED, false);
    }

    private synchronized void store(String candidate) {
        prefs.edit().putString(PREF_KEY, candidate).putBoolean(PREF_REJECTED, false).apply();
    }

    private boolean currentKeyIsRejected() {
        if (ClovisHttp.isKeyRejected(termuxKey())) {
            markRejected();
            return true;
        }
        return false;
    }
}
