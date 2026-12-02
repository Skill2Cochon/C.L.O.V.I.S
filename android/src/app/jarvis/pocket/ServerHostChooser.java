package app.jarvis.pocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;
import android.widget.Button;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Geste caché des essais 1.69 (O4) : boîte NATIVE de confirmation « Serveur : Termux / intégré (essai) », ouverte par un appui
 * long sur le numéro de version de « À propos ». Fonctionne même si la page est inutilisable (aucun appel d'API).
 * Passation des données (cahier notes internes § 4.3, § 5.3) : en mode Termux, tant qu'aucune passation n'a
 * réussi et si les préconditions § 4.1 a, b, c sont vraies (vérifiées hors du fil principal, 3 s au plus), la boîte est celle
 * de la copie ; sinon, en mode Termux sans passation, un message court (« Termux ne répond pas »…) : plus d'essai intégré sans
 * copie depuis le mode Termux ; en mode intégré ou après une passation, la boîte existante, inchangée. Précondition de plus :
 * l'app sait relancer Termux. Une seule boîte à la fois. Seul endroit qui lance {@link HandoffImport#run}.
 */
final class ServerHostChooser {
    private static final String TAG = "JarvisPassation";
    private static final long CHECK_MS = 3_000L;
    /** Une seule vérification ou boîte à la fois (double appui long, appels répétés de la page) : levé ici, baissé à la fermeture. */
    private static final AtomicBoolean BOX = new AtomicBoolean();
    /** Numéro de la boîte courante : une fermeture tardive d'une boîte périmée ne libère pas le verrou de la suivante. */
    private static final AtomicInteger GEN = new AtomicInteger();
    /** Références FAIBLES (fil principal seulement) : activité et dialogue de la boîte en cours, pour libérer {@link #BOX} si elle a disparu. */
    private static WeakReference<Activity> owner = new WeakReference<>(null);
    private static WeakReference<AlertDialog> shown = new WeakReference<>(null);

    private ServerHostChooser() {
    }

    /** À appeler sur le fil principal. */
    static void show(Activity activity) {
        show(activity, null);
    }

    /** Comme {@link #show(Activity)} ; {@code onDone} (peut être null) est lancé à la fermeture de la boîte, quelle qu'en soit la cause. */
    static void show(Activity activity, Runnable onDone) {
        if (!BOX.compareAndSet(false, true)) {
            if (!stale()) {
                Log.i(TAG, "boîte déjà en cours : appel ignoré");
                done(onDone);
                return;
            }
            Log.i(TAG, "boîte précédente disparue : verrou libéré");   // dialogue plus affiché ou activité détruite
        }
        int mine = GEN.incrementAndGet();
        owner = new WeakReference<>(activity);
        shown = new WeakReference<>(null);
        Runnable end = () -> {
            if (GEN.get() == mine) {
                BOX.set(false);
            }
            done(onDone);
        };
        try {
            showOnce(activity, end);
        } catch (RuntimeException e) {
            Log.w(TAG, "boîte impossible (" + e.getClass().getSimpleName() + ")");
            end.run();
        }
    }

    /** La boîte en cours a disparu sans fermeture (activité recréée ou détruite, dialogue qui n'est plus affiché) ? */
    private static boolean stale() {
        Activity a = owner.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) {
            return true;
        }
        AlertDialog d = shown.get();
        return d != null && !d.isShowing();
    }

    private static void track(AlertDialog dialog) {
        shown = new WeakReference<>(dialog);
    }

    private static void showOnce(Activity activity, Runnable onDone) {
        if (HandoffImport.active) {
            Toast.makeText(activity, HandoffPlan.REFUSED_BUSY, Toast.LENGTH_LONG).show();   // pas de choix pendant la copie
            done(onDone);
            return;
        }
        if (HandoffPlan.mayOfferCopy(ServerLauncher.mode(activity), ServerMode.handoffDay(activity))) {
            offerCopyIfPossible(activity, onDone);
            return;
        }
        showClassic(activity, onDone);
    }

    // ------------------------------------------------------------------ boîte de la copie

    /** Résultat des vérifications faites hors du fil principal : préconditions § 4.1 et présence de données d'essai (§ 5.4). */
    private static final class Preflight {
        final HandoffPlan.Decision decision;
        final boolean trialData;

        Preflight(HandoffPlan.Decision decision, boolean trialData) {
            this.decision = decision;
            this.trialData = trialData;
        }
    }

    private static void offerCopyIfPossible(Activity activity, Runnable onDone) {
        Context app = activity.getApplicationContext();
        Thread checker = new Thread(() -> {
            Preflight preflight = preflight(app);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) {
                    done(onDone);
                    return;
                }
                if (HandoffImport.active) {
                    Toast.makeText(activity, HandoffPlan.REFUSED_BUSY, Toast.LENGTH_LONG).show();
                    done(onDone);
                } else if (HandoffPlan.offersCopy(ServerLauncher.mode(activity), ServerMode.handoffDay(activity),
                        preflight.decision)) {
                    showCopy(activity, onDone, preflight.trialData);
                } else {
                    Log.i(TAG, "boîte de la copie non proposée : raison "
                            + (preflight.decision == null ? "delai" : preflight.decision.reason));
                    if (HandoffPlan.mayOfferCopy(ServerLauncher.mode(activity), ServerMode.handoffDay(activity))) {
                        // Mode Termux sans passation : jamais la boîte d'essai à la place de la copie (constat 8).
                        Toast.makeText(activity, HandoffPlan.noCopyMessage(preflight.decision), Toast.LENGTH_LONG).show();
                        done(onDone);
                    } else {
                        showClassic(activity, onDone);
                    }
                }
            });
        }, "jarvis-handoff-check");
        checker.setDaemon(true);
        checker.start();
    }

    /** § 4.1 a, b, c, 3 s au plus : au-delà, la copie n'est pas proposée (décision null). Jamais sur le fil principal. */
    private static Preflight preflight(Context app) {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Preflight> future = pool.submit(() -> {
                boolean alive = ServerLauncher.processAlive(app);
                String host = null;
                if (!alive) {
                    JarvisHttp.Response answer = ServerGate.queryHost(app);
                    host = answer == null ? null : answer.json().optString("host", null);
                }
                boolean canRelaunch = app.checkSelfPermission(Config.TERMUX_PERMISSION) == PackageManager.PERMISSION_GRANTED
                        && TermuxReturn.installed(app);   // (f) : l'app sait relancer Termux, sinon la copie l'arrêterait pour rien
                HandoffPlan.Decision decision = HandoffPlan.preconditions(ServerLauncher.mode(app), alive, host, canRelaunch);
                boolean trial = decision.ok && new HandoffStore(HandoffImport.home(app), new HandoffFs()).hasEssaiData();
                return new Preflight(decision, trial);
            });
            return future.get(CHECK_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return new Preflight(null, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Preflight(null, false);
        } catch (Exception e) {
            Log.w(TAG, "vérifications de la copie en échec (" + e.getClass().getSimpleName() + ")");
            return new Preflight(null, false);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Le mot « google » n'est connu qu'après l'ouverture de la session : la boîte prend le texte « copie » (§ 5.3). */
    private static void showCopy(Activity activity, Runnable onDone, boolean trialData) {
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(HandoffPlan.TITLE)
                .setMessage(HandoffPlan.dialogText("copie", trialData))
                .setPositiveButton(HandoffPlan.BUTTON_YES, (d, w) -> HandoffPlan.answer(true, () -> startCopy(activity)))
                .setNegativeButton(HandoffPlan.BUTTON_NO, (d, w) -> HandoffPlan.answer(false, () -> startCopy(activity)))
                .setOnDismissListener(d -> done(onDone))
                .show();
        track(dialog);
        protect(dialog.getButton(AlertDialog.BUTTON_POSITIVE));   // recouvrement (tapjacking) : l'appui est ignoré
        protect(dialog.getButton(AlertDialog.BUTTON_NEGATIVE));
    }

    private static void protect(Button button) {
        if (button != null) {
            button.setFilterTouchesWhenObscured(true);
        }
    }

    /** « Copier » : la copie part sur EXEC (drapeau levé tout de suite), puis l'activité est recréée : plus de page devant des 503. */
    private static void startCopy(Activity activity) {
        if (HandoffImport.run(activity, ServerGate::recreateLive)) {
            Toast.makeText(activity, HandoffPlan.STARTED, Toast.LENGTH_LONG).show();
            ServerGate.recreateIfUsable(activity);
        }
    }

    private static void done(Runnable onDone) {
        if (onDone != null) {
            onDone.run();
        }
    }

    // ------------------------------------------------------------------ boîte existante

    private static void showClassic(Activity activity, Runnable onDone) {
        String current = ServerLauncher.mode(activity);
        String other = ServerLauncher.isApp(activity) ? ServerLauncher.MODE_TERMUX : ServerLauncher.MODE_APP;
        String message = "Serveur actuel : " + ServerLauncherCore.label(current) + ".\n"
                + (ServerLauncher.MODE_APP.equals(other)
                ? "Passer au serveur intégré (essai) ? Si Termux tient encore le port, le serveur intégré s'arrête de lui-même."
                : (TermuxReturn.installed(activity) ? HandoffPlan.returnQuestion(ServerMode.handoffDay(activity), ZoneId.systemDefault())
                : "Termux n'est pas installé : impossible d'y revenir. Le serveur intégré reste en place."));
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Serveur : Termux / intégré (essai)")
                .setMessage(message)
                .setPositiveButton(ServerLauncher.MODE_APP.equals(other) ? "Intégré (essai)"
                        : (TermuxReturn.installed(activity) ? "Termux" : "Compris"), (d, w) -> {
                    if (ServerLauncher.MODE_TERMUX.equals(other) && !TermuxReturn.installed(activity)) {
                        return;   // Termux absent : le message de la boîte l'a dit, rien n'est changé
                    }
                    ServerLauncher.switchTo(activity, other, () -> ServerGate.recreateIfUsable(activity));
                    // Un seul message par porte : après une passation, le retour à Termux dit la phrase datée (switchTo).
                    String toast = HandoffPlan.doorToast("Serveur : " + ServerLauncherCore.label(other), other, ServerMode.handoffDay(activity));
                    if (toast != null) {
                        Toast.makeText(activity, toast, Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Annuler", null)
                .setOnDismissListener(d -> done(onDone))
                .show();
        track(dialog);
    }
}
