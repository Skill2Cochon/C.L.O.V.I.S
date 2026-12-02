package app.jarvis.pocket;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Boîte d'envoi serveur -> app (spec 1.17 §1 et §3), fil {@code jarvis-outbox}, sondage long de {@code /api/outbox}.
 * Chaque tâche {@code queued} non encore vue ({@link OutboxLedger}) est prise ({@code take}), exécutée (réponse par la
 * notification, capture rangée ou effacée), puis son résultat est rendu avec l'état du verrou. Le serveur n'appelle
 * jamais l'app. Journal : id, type, paquet, statut ; jamais le texte, ni les clés de notification, ni l'image.
 */
final class OutboxWatcher {
    private static final String TAG = "JarvisWake";
    private static final String PATH = "/api/outbox";
    private static final int MAX_JOBS = 20;

    private final Context context;
    private final OutboxLedger ledger = new OutboxLedger();
    private volatile boolean stopped;
    /** 1.48 (L3) : les tâches viennent du canal d'attente unique ({@link WaitWatcher}), pas de ce fil. */
    private volatile boolean viaWait;
    private String waitBoot;
    private final java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors
            .newSingleThreadExecutor(r -> new Thread(r, "jarvis-outbox-work"));
    private Thread thread;

    OutboxWatcher(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Mode canal d'attente : {@link #start} ne lance plus de sondage ; les tâches arrivent par {@link #feed}. */
    void useWait(boolean on) {
        viaWait = on;
    }

    /**
     * Corps {@code outbox} du canal d'attente ({@code boot, rev, jobs}). Les tâches s'exécutent sur un fil à part : la
     * requête d'attente ne reste jamais bloquée derrière une réponse, une capture ou un envoi.
     */
    void feed(JSONObject outbox) {
        if (stopped || outbox == null) {
            return;
        }
        final String newBoot = outbox.optString("boot", "");
        final List<Job> jobs = parseJobs(outbox.optJSONArray("jobs"));
        try {
            worker.execute(() -> processJobs(newBoot, jobs));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            Log.i(TAG, "boîte d'envoi : service arrêté");
        }
    }

    private void processJobs(String newBoot, List<Job> jobs) {
        String key = new PairingStore(context).key();
        if (key.isEmpty() || stopped) {
            return;
        }
        boolean rebooted = waitBoot != null && !waitBoot.equals(newBoot);
        if (waitBoot == null || rebooted) {
            DeviceLockReporter.postNow(context);
        } else {
            DeviceLockReporter.syncNow(context);
        }
        waitBoot = newBoot;
        for (Job job : jobs) {
            if (stopped) {
                break;
            }
            if (ledger.claim(newBoot, job.id)) {
                handle(key, job);
            }
        }
    }

    void start() {
        if (thread != null || stopped || viaWait) {
            return;
        }
        thread = new Thread(this::loop, "jarvis-outbox");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        stopped = true;
        worker.shutdownNow();
        Thread running = thread;
        if (running != null) {
            running.interrupt();
        }
    }

    private static final class Job {
        final String id, kind;

        Job(String id, String kind) {
            this.id = id;
            this.kind = kind;
        }
    }

    private void loop() {
        int since = 0;
        String boot = null;
        long backoff = Config.OUTBOX_BACKOFF_MIN_MS;
        while (!stopped) {
            String key = new PairingStore(context).key();
            if (key.isEmpty()) {
                pause(Config.COPILOT_UNPAIRED_RETRY_MS);
                continue;
            }
            JarvisHttp.Response response;
            try {
                // Premier sondage sans attente : le serveur apprend tout de suite l'état du verrou (voir plus bas).
                int wait = boot == null ? 0 : Config.OUTBOX_WAIT_S;
                response = JarvisHttp.get(PATH + "?since=" + since + "&wait=" + wait, key,
                        Config.EVENTS_TIMEOUT_MS);
            } catch (IOException | RuntimeException e) {
                pause(backoff);
                backoff = Math.min(backoff * 2, Config.OUTBOX_BACKOFF_MAX_MS);
                continue;
            }
            backoff = Config.OUTBOX_BACKOFF_MIN_MS;
            if (response.status != 200) {
                // 404 : serveur plus ancien que 1.17 ; 401 : clé refusée. Sondage espacé, sans bruit.
                Log.i(TAG, "boîte d'envoi : sondage statut " + response.status);
                pause(response.status == 401 ? Config.COPILOT_UNPAIRED_RETRY_MS : Config.OUTBOX_BACKOFF_MAX_MS);
                continue;
            }
            String newBoot;
            List<Job> jobs;
            int rev;
            try {
                JSONObject json = new JSONObject(response.body);
                newBoot = json.optString("boot", "");
                rev = Math.max(0, json.optInt("rev", 0));
                jobs = parseJobs(json.optJSONArray("jobs"));
            } catch (JSONException | RuntimeException e) {
                Log.w(TAG, "boîte d'envoi : réponse illisible (" + e.getClass().getSimpleName() + ")");
                pause(Config.OUTBOX_BACKOFF_MIN_MS);
                continue;
            }
            boolean rebooted = boot != null && !boot.equals(newBoot);
            if (boot == null || rebooted) {
                // Serveur vu pour la première fois ou redémarré : il ne connaît pas l'état du verrou (l'envoi fait au
                // démarrage de l'app a pu partir avant lui). On le lui redonne avant de traiter la moindre tâche.
                DeviceLockReporter.postNow(context);
            } else {
                // À chaque tour : l'état réel si le serveur ne l'a pas reçu (envoi perdu, diffusion manquée).
                DeviceLockReporter.syncNow(context);
            }
            boot = newBoot;
            since = rebooted ? 0 : rev;
            for (Job job : jobs) {
                if (stopped) {
                    break;
                }
                if (ledger.claim(newBoot, job.id)) {
                    handle(key, job);
                }
            }
        }
    }

    private static List<Job> parseJobs(JSONArray array) {
        List<Job> jobs = new ArrayList<>();
        for (int i = 0; array != null && i < array.length() && jobs.size() < MAX_JOBS; i++) {
            JSONObject o = array.optJSONObject(i);
            String id = o == null ? "" : o.optString("id", "");
            String kind = o == null ? "" : o.optString("kind", "");
            if (ReplyRules.validJobId(id) && knownKind(kind)) {
                jobs.add(new Job(id, kind));
            }
        }
        return jobs;
    }

    private static boolean knownKind(String kind) {
        return "reply".equals(kind) || "save_image".equals(kind) || "delete_image".equals(kind)
                || "listen_undo".equals(kind);
    }

    private void handle(String key, Job job) {
        JSONObject taken;
        try {
            JarvisHttp.Response r = JarvisHttp.postJson(PATH + "/take", key, new JSONObject().put("id", job.id),
                    Config.HTTP_TIMEOUT_MS);
            if (r.status != 200) {
                Log.i(TAG, "boîte d'envoi : " + job.id + " " + job.kind + " non prise (statut " + r.status + ")");
                return;
            }
            taken = new JSONObject(r.body);
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "boîte d'envoi : " + job.id + " prise en échec (" + e.getClass().getSimpleName() + ")");
            return;
        }
        String status;
        if (!job.id.equals(taken.optString("id", "")) || !job.kind.equals(taken.optString("kind", ""))) {
            status = "error";
        } else if ("reply".equals(job.kind)) {
            status = reply(job, taken);
        } else if ("save_image".equals(job.kind)) {
            status = saveImage(key, job, taken);
        } else if ("listen_undo".equals(job.kind)) {
            status = listenUndo(taken);
        } else {
            status = deleteImage(taken);
        }
        Log.i(TAG, "boîte d'envoi : " + job.id + " " + job.kind + " " + status);
        sendResult(key, job, status);
    }

    private String reply(Job job, JSONObject taken) {
        String pkg = taken.optString("package", "");
        String text = taken.optString("text", "");
        List<String> keys = new ArrayList<>();
        JSONArray array = taken.optJSONArray("keys");
        for (int i = 0; array != null && i < array.length(); i++) {
            keys.add(array.optString(i, ""));
        }
        if (!ReplyRules.validReply(pkg, keys, text)
                || !ReplyRules.packageAllowed(pkg, context.getPackageName(), MessageRules.watched())) {
            return "error";
        }
        String status = ReplySender.send(context, job.id, pkg, keys, text);
        Log.i(TAG, "boîte d'envoi : " + job.id + " reply " + pkg);
        return status;
    }

    private String saveImage(String key, Job job, JSONObject taken) {
        String name = taken.optString("name", "");
        long size = taken.optLong("size", -1);
        if (!CaptureName.valid(name) || !CaptureName.validSize(size)) {
            return "error";
        }
        try {
            byte[] png = JarvisHttp.getBytes(PATH + "/file?id=" + job.id, key, Config.OUTBOX_FILE_TIMEOUT_MS,
                    CaptureName.MAX_BYTES);
            if (png == null || png.length != size || !CaptureName.isPng(png)) {
                return "error";
            }
            return CaptureStore.save(context, name, png) ? "saved" : "error";
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "boîte d'envoi : image illisible (" + e.getClass().getSimpleName() + ")");
            return "error";
        }
    }

    /** 1.48 (L5) : annule un minuteur ou une alarme lancés d'office ({@code type} : timer | alarm). Aucun texte lu. */
    private String listenUndo(JSONObject taken) {
        AutoActions.Dismiss kind = AutoActions.Dismiss.of(taken.optString("type", ""));
        if (kind == AutoActions.Dismiss.NONE) {
            return "error";
        }
        return ListenActions.dismiss(context, kind == AutoActions.Dismiss.TIMER) ? "deleted" : "error";
    }

    private String deleteImage(JSONObject taken) {
        int count = CaptureStore.delete(context, taken.optString("name", ""));
        return count > 0 ? "deleted" : count == 0 ? "gone" : "error";
    }

    private void sendResult(String key, Job job, String status) {
        for (int attempt = 0; attempt < 2 && !stopped; attempt++) {
            try {
                boolean locked = DeviceLockReporter.lockedNow(context);
                JSONObject body = new JSONObject().put("id", job.id).put("status", status).put("locked", locked);
                JarvisHttp.Response r = JarvisHttp.postJson(PATH + "/result", key, body, Config.HTTP_TIMEOUT_MS);
                DeviceLockReporter.resultSent(locked, r.status);   // le serveur a pris cet état du verrou
                if (r.status != 200) {
                    Log.i(TAG, "boîte d'envoi : " + job.id + " résultat refusé (statut " + r.status + ")");
                }
                return;
            } catch (IOException | JSONException | RuntimeException e) {
                Log.i(TAG, "boîte d'envoi : " + job.id + " résultat non transmis (" + e.getClass().getSimpleName() + ")");
                pause(1000);
            }
        }
    }

    private void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stopped = true;
        }
    }
}
