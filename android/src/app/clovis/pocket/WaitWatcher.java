package app.clovis.pocket;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Canal d'attente unique app -> serveur (1.48, L3) : UNE requête {@code GET /api/wait?copilot=&outbox=&levels=&wait=300}
 * remplace les sondages longs de {@code /api/copilot/pending} et de {@code /api/outbox}. Elle revient dès qu'un des trois
 * {@code rev} change, sinon à l'échéance (une requête toutes les 5 minutes au repos, aucun réveil périodique). Chaque
 * partie de la réponse est confiée à son propriétaire : {@link CopilotWatcher#feed}, {@link OutboxWatcher#feed},
 * {@link MessageRules#setLevels}. Serveur sans {@code /api/wait} (404) : les anciens sondages repartent. La logique de
 * requête est dans {@link WaitPlan} (pure, testée). Journal : statuts et classes d'erreur, jamais de contenu.
 */
final class WaitWatcher {
    private static final String TAG = "ClovisCopilot";
    private static final String PATH = "/api/wait";

    private final Context context;
    private final CopilotWatcher copilot;
    private final OutboxWatcher outbox;
    private volatile boolean stopped;
    private volatile TopoCoordinator topo;
    /** 1.51 : révision de la partie « topo » de l'attente (envoyée dans {@code topo=}). */
    private int topoRev;
    /** 2.15 : révision de l'état de travail du serveur (envoyée dans {@code work=}). */
    private int workRev;
    private Thread thread;

    WaitWatcher(Context context, CopilotWatcher copilot, OutboxWatcher outbox) {
        this.context = context.getApplicationContext();
        this.copilot = copilot;
        this.outbox = outbox;
        copilot.useWait(true);
        outbox.useWait(true);
    }

    /** 1.51 : le topo du matin reçoit la partie « topo » de chaque réponse. */
    void setTopo(TopoCoordinator coordinator) {
        topo = coordinator;
    }

    void start() {
        if (thread != null || stopped) {
            return;
        }
        thread = new Thread(this::loop, "clovis-wait");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        stopped = true;
        Thread running = thread;
        if (running != null) {
            running.interrupt();
        }
    }

    private void loop() {
        WaitPlan plan = WaitPlan.start();
        long backoff = WaitPlan.BACKOFF_MIN_MS;
        long downSince = 0;
        boolean afterError = false;
        while (!stopped) {
            String key = new PairingStore(context).key();
            if (key.isEmpty()) {
                pause(Config.COPILOT_UNPAIRED_RETRY_MS);
                continue;
            }
            ClovisHttp.Response response;
            try {
                response = ClovisHttp.get(PATH + "?" + plan.query() + topoQuery() + workQuery(), key, plan.readTimeoutMs());
            } catch (IOException | RuntimeException e) {
                long now = SystemClock.elapsedRealtime();
                downSince = downSince == 0 ? now : downSince;
                copilot.serverDown(now - downSince);
                ControlSession.onServerWork(context, false, false, "");
                afterError = true;
                plan = WaitPlan.start();   // serveur peut-être redémarré (révisions à 0) : repartir par un premier appel sans attente
                pause(WaitPlan.pauseMs(WaitPlan.Verdict.RETRY, backoff));
                backoff = WaitPlan.nextBackoff(backoff);
                continue;
            }
            downSince = 0;
            WaitPlan.Verdict verdict = WaitPlan.verdict(response.status);
            if (verdict == WaitPlan.Verdict.LEGACY) {
                fallBack();
                return;
            }
            if (verdict != WaitPlan.Verdict.OK) {
                Log.i(TAG, "attente : statut " + response.status);
                ControlSession.onServerWork(context, false, false, "");
                afterError = true;
                plan = WaitPlan.start();
                pause(WaitPlan.pauseMs(verdict, backoff));
                backoff = WaitPlan.nextBackoff(backoff);   // statut inattendu : l'attente double, elle ne reste pas à 3 s
                continue;
            }
            JSONObject json;
            try {
                json = new JSONObject(response.body);
            } catch (JSONException | RuntimeException e) {
                Log.w(TAG, "attente : réponse illisible (" + e.getClass().getSimpleName() + ")");
                ControlSession.onServerWork(context, false, false, "");
                afterError = true;
                plan = WaitPlan.start();
                pause(WaitPlan.pauseMs(WaitPlan.Verdict.RETRY, backoff));
                backoff = WaitPlan.nextBackoff(backoff);
                continue;
            }
            backoff = WaitPlan.BACKOFF_MIN_MS;   // réponse 200 lisible seulement
            String boot = json.optString("boot", "");
            boolean newServer = plan.newServer(boot);
            if (newServer) {
                topoRev = 0;   // serveur nouveau ou redémarré : ses révisions repartent de zéro
                workRev = 0;
                ControlSession.onServerWork(context, false, false, "");
            }
            plan = dispatch(plan, json, boot);
            if (newServer || afterError) {
                // Serveur vu pour la première fois, redémarré ou revenu : il ne connaît ni l'économiseur ni la file locale.
                PowerWatch.post(context);
                MessageListener.flushQueue(context);
            }
            afterError = false;
        }
    }

    /** Confie chaque morceau de la réponse à son propriétaire ; rend le plan suivant (revs lus dans la réponse). */
    private WaitPlan dispatch(WaitPlan plan, JSONObject json, String boot) {
        int copilotRev = plan.copilot;
        int outboxRev = plan.outbox;
        int levelsRev = plan.levels;
        JSONObject copilotBody = json.optJSONObject("copilot");
        if (copilotBody != null) {
            copilotRev = copilotBody.optInt("rev", copilotRev);
            copilot.feed(copilotBody.toString());
        }
        JSONObject outboxBody = json.optJSONObject("outbox");
        if (outboxBody != null) {
            outboxRev = outboxBody.optInt("rev", outboxRev);
            outbox.feed(outboxBody);
        }
        JSONObject topoBody = json.optJSONObject("topo");
        TopoCoordinator topoOwner = topo;
        if (topoBody != null) {
            topoRev = Math.max(0, topoBody.optInt("rev", topoRev));
            if (topoOwner != null) {
                topoOwner.feed(topoBody.toString());
            }
        }
        JSONObject levelsBody = json.optJSONObject("levels");
        if (levelsBody != null) {
            levelsRev = levelsBody.optInt("rev", levelsRev);
            applyLevels(levelsBody.optJSONObject("apps"));
        }
        JSONObject workBody = json.optJSONObject("work");
        if (workBody != null) {
            workRev = Math.max(0, workBody.optInt("rev", workRev));
            ControlSession.onServerWork(context,
                    workBody.optBoolean("busy", false),
                    workBody.optBoolean("awaiting", false),
                    workBody.optString("tool", ""));
        }
        return plan.after(boot, copilotRev, outboxRev, levelsRev);
    }

    /** Paramètre facultatif : sans lui (app 1.50) le serveur ne compte pas le topo dans sa comparaison. */
    private String topoQuery() {
        return topo == null ? "" : "&topo=" + topoRev;
    }

    /** 2.15 : paramètre facultatif du suivi temps réel de l'état de travail du serveur. */
    private String workQuery() {
        return "&work=" + workRev;
    }

    private static void applyLevels(JSONObject apps) {
        Map<String, String> raw = new LinkedHashMap<>();
        if (apps != null) {
            java.util.Iterator<String> keys = apps.keys();
            while (keys.hasNext()) {
                String pkg = keys.next();
                raw.put(pkg, apps.optString(pkg, ""));
            }
        }
        NotifLevels levels = NotifLevels.parse(raw);
        if (!levels.equals(MessageRules.levels())) {
            Log.i(TAG, "niveaux : " + levels.size() + " applis non ignorées");
        }
        MessageRules.setLevels(levels);
    }

    /** Serveur plus ancien que 1.48 : les deux sondages d'avant reprennent, comme en 1.47. */
    private void fallBack() {
        Log.i(TAG, "attente : serveur sans canal unique, anciens sondages");
        copilot.useWait(false);
        outbox.useWait(false);
        copilot.start();
        outbox.start();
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
