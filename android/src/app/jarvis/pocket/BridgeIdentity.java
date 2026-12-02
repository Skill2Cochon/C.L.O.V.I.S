package app.jarvis.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.security.SecureRandom;

/**
 * Secret du pont (cahier termux2 § D3) : lu, ou créé une fois par le générateur sûr, dans les mêmes préférences privées
 * {@code jarvis_bridge} que par le passé. {@code synchronized} et statique : deux fils ne créent jamais deux secrets.
 * La valeur n'est jamais journalisée.
 */
final class BridgeIdentity {
    private static final String TAG = "JarvisBridge";
    private static final String PREFS = "jarvis_bridge";
    private static final String PREF_SECRET = "secret";

    private BridgeIdentity() {
    }

    static synchronized String of(Context context) {
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String stored = prefs.getString(PREF_SECRET, null);
        if (BridgeAuth.isWellFormed(stored)) {
            return stored;
        }
        String created = BridgeAuth.newSecret(new SecureRandom());
        if (!prefs.edit().putString(PREF_SECRET, created).commit()) {
            Log.w(TAG, "pont : secret non enregistré (écriture refusée)");
        }
        Log.i(TAG, "pont : secret créé");
        return created;
    }
}
