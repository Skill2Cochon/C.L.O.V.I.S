package app.jarvis.pocket;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Cible du raccourci « Revenir à Termux » de l'icône (cahier termux2 § D7 c, R14). Activité translucide, hors des récents,
 * NON exportée : elle ne fait qu'ouvrir la boîte {@link ServerHostChooser} puis se termine à sa fermeture.
 */
public final class ServerHostActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!ServerLauncher.isApp(this)) {
            // Raccourci épinglé resté après le retour à Termux : rien à proposer, surtout pas le passage au serveur intégré.
            Toast.makeText(this, AppLocale.t(R.string.already_termux), Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        ServerHostChooser.show(this, this::finish);
    }
}
