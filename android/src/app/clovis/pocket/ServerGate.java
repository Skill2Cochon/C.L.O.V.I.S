package app.clovis.pocket;

import android.app.Activity;
import android.content.Context;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.lang.ref.WeakReference;

/**
 * Logique du « bon serveur » de {@link MainActivity} (cahier termux2 § D5, D7, D8, R2, R3, R4), sortie de l'activité :
 * boucle d'attente du démarrage (fil de travail, JAMAIS le fil principal : la requête HTTP y est faite), retour à Termux,
 * recréation protégée de l'activité. Les décisions viennent de {@link HostCheck} et {@link PageReload} (pures).
 * Aucune valeur de clé au journal.
 */
final class ServerGate {
    private static final String TAG = "ClovisServeur";
    /** Après une relance, un second 401 ne compte qu'une fois l'ancien processus vu mort, ou passé ce délai (> arrêt de 12 s). */
    private static final long RESTART_SETTLE_MS = 15_000L;

    static final String TITLE_OTHER = AppLocale.t(R.string.gate_other_title);
    static final String DETAIL_OTHER = AppLocale.t(R.string.gate_other_server);
    static final String TITLE_STOPPING = AppLocale.t(R.string.gate_stopping_title);
    static final String DETAIL_STOPPING = AppLocale.t(R.string.gate_stopping_detail);
    static final String DETAIL_STRAY = AppLocale.t(R.string.gate_stray_detail);
    static final String TITLE_REFUSED = AppLocale.t(R.string.gate_refused_title);
    static final String DETAIL_REFUSED = AppLocale.t(R.string.gate_refused_detail);

    /** Ce que la boucle demande à l'activité (chaque méthode est appelée depuis le fil de travail). */
    interface Screen {
        /** La génération de ce démarrage est-elle encore la bonne ? */
        boolean current();

        /** Ouvrir la page (l'activité repasse sur le fil principal). */
        void page();

        /** Afficher la vue d'attente (l'activité repasse sur le fil principal). */
        void waiting(String title, String detail);

        /** Demander le lancement du serveur (l'activité repasse sur le fil principal : autorisation Termux possible). */
        void launch();
    }

    private final Context context;
    private final Screen screen;
    private boolean restartDone;
    private long restartAt;
    private boolean downSinceRestart;
    /** Mode termux : l'arrêt du :serveur errant a déjà été demandé dans cette génération ; vrai tant qu'il vivait au dernier tour. */
    private boolean strayAsked;
    private boolean strayAlive;
    /** Activité vivante (posée dans onResume, retirée dans onPause) : cible du rappel de switchTo depuis le service ou la garde. */
    private static volatile WeakReference<MainActivity> live = new WeakReference<>(null);

    private ServerGate(Context context, Screen screen) {
        this.context = context.getApplicationContext();
        this.screen = screen;
    }

    /** Boucle de démarrage : à lancer sur le fil de travail de l'activité, une fois par génération de {@code boot}. */
    static void boot(Context context, Screen screen) {
        new ServerGate(context, screen).loop();
    }

    private void loop() {
        long start = System.currentTimeMillis();
        boolean launched = false;
        boolean otherShown = false;
        boolean copyShown = false;
        while (screen.current()) {
            if (HandoffImport.active) {
                // Copie des données en cours (passation) : la vue d'attente native, aucune requête, aucun lancement, délai figé.
                if (!copyShown) {
                    copyShown = true;
                    screen.waiting(HandoffPlan.TITLE_BUSY, HandoffPlan.DETAIL_BUSY);
                }
                start = System.currentTimeMillis();
                if (!sleepQuietly(Config.BOOT_RETRY_MS)) {
                    return;
                }
                continue;
            }
            String mode = ServerLauncher.mode(context);   // relu à CHAQUE tour (D5)
            boolean alive = ServerLauncher.processAlive(context);
            boolean held = ServerLauncher.portHeld();
            noteLiveness(alive);
            String host = "";
            int status = HostCheck.NO_ANSWER;
            if (HostCheck.shouldQuery(mode, alive, held)) {
                ClovisHttp.Response answer = queryHost(context);
                if (answer != null) {
                    status = answer.status;
                    host = answer.json().optString("host", "");
                }
            }
            HostCheck.Decision decision = HostCheck.decide(mode, alive, held, status, host, restartSettled());
            strayAlive = decision == HostCheck.Decision.STOP_STRAY;
            if (decision == HostCheck.Decision.RESTART && restartDone) {
                decision = HostCheck.Decision.WAIT;   // relance déjà faite, ancien processus peut-être encore là
            }
            switch (decision) {
                case PAGE:
                    screen.page();
                    return;
                case LEGACY:
                    if (ClovisHttp.isServerUp()) {
                        screen.page();
                        return;
                    }
                    break;
                case STOP_STRAY:
                    if (HostCheck.mustStopStray(decision, strayAsked)) {
                        strayAsked = true;
                        Log.i(TAG, "mode termux : serveur intégré encore vivant, arrêt demandé");
                        ServerLauncher.stopStray(context);
                        screen.waiting(TITLE_STOPPING, DETAIL_STOPPING);
                    }
                    break;
                case OTHER_SERVER:
                    if (!otherShown) {
                        otherShown = true;
                        screen.waiting(TITLE_OTHER, DETAIL_OTHER);
                    }
                    break;
                case RESTART:
                    restartOnce();
                    break;
                case KEY_REFUSED:
                    screen.waiting(TITLE_REFUSED, DETAIL_REFUSED);
                    return;
                default:
                    break;
            }
            if (!launched) {
                launched = true;
                screen.launch();
            }
            if (System.currentTimeMillis() > start + ServerLauncher.bootWindowMs(context)) {
                if (!otherShown) {
                    screen.waiting(AppLocale.t(R.string.gate_no_answer), timeoutDetail());
                }
                return;
            }
            if (!sleepQuietly(Config.BOOT_RETRY_MS)) {
                return;
            }
        }
    }

    private String timeoutDetail() {
        if (strayAlive) {
            return DETAIL_STRAY;
        }
        return ServerLauncher.isApp(context) ? AppLocale.t(R.string.gate_builtin_starting)
                : AppLocale.t(R.string.gate_check_termux);
    }

    /**
     * GET /api/settings avec la clé du mode (fil de travail) ; null si rien n'a répondu. UNE seule implémentation : la boucle
     * de démarrage et {@code HeadlessRun} (relecture 02, constat 2) passent par ici. Le statut et {@code host} se lisent sur
     * la réponse, y compris un 401.
     */
    static ClovisHttp.Response queryHost(Context context) {
        try {
            return ClovisHttp.get("/api/settings", new PairingStore(context).key(), Config.PROBE_TIMEOUT_MS);
        } catch (IOException e) {
            return null;
        }
    }

    /** 401 avec notre processus vivant : dépôt refait puis relance, UNE fois par génération de boot (R2). */
    private void restartOnce() {
        restartDone = true;
        restartAt = System.currentTimeMillis();
        downSinceRestart = false;
        Log.i(TAG, "serveur intégré : clé refusée, dépôt refait puis relance");
        AppPairing.deposit(context);
        ServerLauncher.restart(context);
    }

    private void noteLiveness(boolean alive) {
        if (restartDone && !alive) {
            downSinceRestart = true;
        }
    }

    private boolean restartSettled() {
        return restartDone && (downSinceRestart || System.currentTimeMillis() - restartAt > RESTART_SETTLE_MS);
    }

    private static boolean sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ------------------------------------------------------------------ retour à Termux, recréation (fil principal)

    /** Bouton « Revenir à Termux » proposé ? Mode intégré ET Termux installé (lecture locale, aucune requête). */
    static boolean canOfferTermux(Context context) {
        return ServerLauncher.isApp(context) && TermuxReturn.installed(context);
    }

    /** Bouton « Utiliser le serveur intégré » proposé ? Mode Termux (lecture locale, aucune requête). */
    static boolean canOfferBuiltin(Context context) {
        return !ServerLauncher.isApp(context);
    }

    /** Passe au serveur intégré puis recrée l'activité à la fin du changement. Fil principal. */
    static void useBuiltin(Activity activity) {
        ServerLauncher.switchTo(activity, ServerLauncher.MODE_APP, () -> recreateIfUsable(activity));
        Toast.makeText(activity, AppLocale.t(R.string.use_builtin_requested), Toast.LENGTH_SHORT).show();
    }

    /** {"host":"app"|"termux","termux_installed":bool} pour la page (R5). */
    static String hostJson(Context context) {
        try {
            return new JSONObject().put("host", ServerLauncher.mode(context))
                    .put("termux_installed", TermuxReturn.installed(context)).toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    /**
     * Revient au serveur Termux, puis recrée l'activité à la fin du changement (R3). Termux absent : message clair, rien
     * n'est changé. Une erreur de lancement de Termux remonte par Toast (dans {@code ServerLauncher.switchTo}). Fil principal.
     */
    static void backToTermux(Activity activity) {
        if (!TermuxReturn.installed(activity)) {
            Toast.makeText(activity, AppLocale.t(R.string.termux_not_installed_back), Toast.LENGTH_LONG).show();
            return;
        }
        ServerLauncher.switchTo(activity, ServerLauncher.MODE_TERMUX, () -> recreateIfUsable(activity));
        String toast = HandoffPlan.doorToast(AppLocale.t(R.string.back_to_termux_requested), ServerLauncher.MODE_TERMUX, ServerMode.handoffDay(activity));
        if (toast != null) {   // un seul message par porte : après une passation, switchTo dit la phrase datée
            Toast.makeText(activity, toast, Toast.LENGTH_SHORT).show();
        }
    }

    /** Pose ou retire l'activité vivante (fil principal). */
    static void setLive(MainActivity activity) {
        live = new WeakReference<>(activity);
    }

    static void clearLive(MainActivity activity) {
        if (live.get() == activity) {
            live = new WeakReference<>(null);
        }
    }

    /** Rappel de {@code switchTo} et de {@code forceTermux} (fil principal) : recrée l'activité vivante, s'il y en a une. */
    static void recreateLive() {
        MainActivity activity = live.get();
        if (activity != null) {
            activity.recreateOnce();
        }
    }

    /** Recréation de l'activité (une seule demande par instance pour {@link MainActivity}). Fil principal. */
    static void recreateIfUsable(Activity activity) {
        if (activity instanceof MainActivity) {
            ((MainActivity) activity).recreateOnce();
            return;
        }
        recreateNow(activity);
    }

    /** {@code recreate()} seulement si l'activité n'est ni finie ni détruite ; toute exception = une ligne. Fil principal. */
    static void recreateNow(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            activity.recreate();
        } catch (RuntimeException e) {
            Log.w(TAG, "recréation impossible (" + e.getClass().getSimpleName() + ")");
        }
    }
}
