package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;

/**
 * Clé d'appairage du mode intégré et dépôt des fichiers « en attente » (cahier termux2 § D1, D2, R7, R13). La clé
 * {@code key_app} n'est créée qu'ici (statique, {@code synchronized}, {@code commit}, relue après écriture). Aucune valeur
 * au journal : seule la classe de l'exception.
 */
final class AppPairing {
    private static final String TAG = "ClovisAppairage";
    private static final String PREFS = "clovis_pairing";
    private static final SecureRandom RANDOM = new SecureRandom();

    private AppPairing() {
    }

    /** Clé du mode intégré en LECTURE seule : jamais créée ni écrite ici (fil principal). Vide si absente ou mal formée. */
    static String peek(Context context) {
        String stored = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PairingSlots.SLOT_APP, "");
        return PairingSlots.wellFormed(stored) ? stored : "";
    }

    /** Clé du mode intégré : lue, ou créée une fois puis relue. Vide seulement si l'écriture est refusée. */
    static synchronized String key(Context context) {
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String stored = prefs.getString(PairingSlots.SLOT_APP, "");
        if (!PairingSlots.needsCreation(stored)) {
            return stored;
        }
        String created = PairingSlots.create(RANDOM);
        boolean written = prefs.edit().putString(PairingSlots.SLOT_APP, created).commit();
        String reread = prefs.getString(PairingSlots.SLOT_APP, "");
        if (!written || !created.equals(reread)) {
            Log.w(TAG, "clé du serveur intégré : écriture refusée");
            return PairingSlots.wellFormed(reread) ? reread : "";
        }
        Log.i(TAG, "clé du serveur intégré : créée");
        return reread;
    }

    /** Dépose secret du pont et clé dans {@code files/home/.clovis}. Ne lève jamais : un échec = une ligne, le serveur démarre. */
    static void deposit(Context context) {
        Context app = context.getApplicationContext();
        // Contrôle direct (un exists) : AppPairing reste léger, il ne tire pas HandoffImport ni le lanceur.
        if (new HandoffStore(new File(app.getFilesDir(), "home").toPath(), new HandoffFs()).resumePending()) {
            // Copie complète en attente (passation) : la reprise passe AVANT tout dépôt, qui recréerait `.clovis` (§ 4.5).
            Log.i(TAG, "dépôt : reprise de la copie d'abord");
            return;
        }
        File dir = new File(new File(app.getFilesDir(), "home"), ".clovis");
        try {
            PendingFiles.ensureDir(dir);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "dépôt : dossier impossible (" + e.getClass().getSimpleName() + ")");
            return;
        }
        try {
            PendingFiles.Result result = PendingFiles.depositSecret(dir, BridgeIdentity.of(app));
            Log.i(TAG, "dépôt du pont : " + (result == PendingFiles.Result.ALREADY ? "déjà adopté" : "fait"));
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "dépôt du pont : échec (" + e.getClass().getSimpleName() + ")");
        }
        try {
            String appKey = key(app);
            if (appKey.isEmpty()) {
                Log.w(TAG, "dépôt de la clé : aucune clé disponible");
                return;
            }
            PendingFiles.depositPair(dir, appKey);
            Log.i(TAG, "dépôt de la clé : fait");
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "dépôt de la clé : échec (" + e.getClass().getSimpleName() + ")");
        }
    }
}
