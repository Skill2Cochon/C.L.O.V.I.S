package app.clovis.pocket;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import java.io.IOException;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Retour de la connexion Google (1.50) : Chrome ouvre l'URI à schéma personnalisé, cette activité sans affichage en
 * extrait code, state et error (bornés), les envoie au serveur local (POST /api/google/callback, même clé que les autres
 * POST /api/*), ramène l'application au premier plan et se termine. L'URI n'est JAMAIS journalisée.
 */
public final class OAuthRedirectActivity extends Activity {
    private static final String CALLBACK_PATH = "/api/google/callback";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Uri data = getIntent() == null ? null : getIntent().getData();
        OAuthReturn result = data == null ? null : OAuthReturn.parse(data.toString());
        String key = new PairingStore(this).key();
        if (result == null) {
            // URI invalide ou forgée : ni envoi, ni retour au premier plan.
            finish();
            return;
        }
        if (!key.isEmpty()) {
            Thread sender = new Thread(() -> send(key, result), "oauth-return");
            sender.start();
        }
        Intent back = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivity(back);
        finish();
    }

    private static void send(String key, OAuthReturn result) {
        try {
            ClovisHttp.postJson(CALLBACK_PATH, key, new JSONObject(result.toJson()), Config.HTTP_TIMEOUT_MS);
        } catch (IOException | JSONException e) {
            // Rien à journaliser : la page relit le statut et affichera l'échec.
        }
    }
}
