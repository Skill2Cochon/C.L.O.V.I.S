package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Preuve d'un « oui » vocal vérifié (sécurité 1.73, § 4). Lit la clé du pont dans ses préférences privées (celles que
 * {@code BridgeService} écrit), calcule {@link BridgeAuth#verdictMac} et ne rend que le résultat : la clé n'est ni journalisée
 * ni donnée à la page (ClovisBridge n'appelle jamais cette classe). Sans pont : chaîne vide (le « oui » se donne au doigt).
 */
final class VerdictProof {
    // Mêmes noms que BridgeService (où ils sont privés) : si l'un change là-bas, la preuve devient vide (au doigt), jamais fausse.
    private static final String PREFS = "clovis_bridge";
    private static final String KEY_NAME = "secret";

    private VerdictProof() {
    }

    /** Preuve de la carte {@code cardId} pour le nonce {@code nonce} ; "" sans pont, sans clé valable ou sur une erreur. */
    static String of(Context context, String cardId, String nonce) {
        if (cardId == null || cardId.isEmpty() || nonce == null || nonce.isEmpty()) {
            return "";
        }
        try {
            SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String stored = prefs.getString(KEY_NAME, null);
            return BridgeAuth.isWellFormed(stored) ? new BridgeAuth(stored).verdictMac(cardId, nonce) : "";
        } catch (RuntimeException e) {
            return "";
        }
    }
}
