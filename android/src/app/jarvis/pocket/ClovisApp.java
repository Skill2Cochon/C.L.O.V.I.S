package app.jarvis.pocket;

import android.app.Application;
import android.content.Context;

/** Point d'entrée de chaque processus (principal et serveur) : pose le gardien des plantages avant tout le reste. */
public final class ClovisApp extends Application {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        AppLocale.init(base);
        CrashKeeper.install(base);
    }
}
