package app.clovis.pocket;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Sondage long de {@code /api/copilot/pending} (§1.1) sur le fil {@code clovis-copilot}. Chaque réponse 200 devient un
 * {@link Snapshot} immuable posté sur le fil principal. Erreur réseau : attente 5 s doublée jusqu'à 60 s et
 * {@code onServerDown} ; 401 ou pas de clé : 10 min ; 503 : 60 s. Journal : statuts et classes d'erreur seulement.
 * Les types de données (Listener, Snapshot, Item) n'utilisent pas Android.
 */
final class CopilotWatcher {
    private static final String TAG = "ClovisWake";
    private static final String PATH = "/api/copilot/pending";
    private static final long UNAVAILABLE_RETRY_MS = 60000;
    private static final Pattern PACKAGE = Pattern.compile("^[A-Za-z0-9._]{1,100}$");
    private static final int MAX_APPS = NotifLevels.MAX_APPS;
    private static final int MAX_AGE_S = 7 * 24 * 3600;
    private static final int MIN_ASK_WINDOW_S = 30;
    private static final int MAX_ASK_WINDOW_S = 900;

    private final Context context;
    private final Handler main;
    private final Listener listener;
    private final ExecutorService fetcher;
    private volatile boolean stopped;
    /** 1.48 (L3) : les instantanés viennent du canal d'attente unique ({@link WaitWatcher}), pas de ce fil. */
    private volatile boolean viaWait;
    private Thread thread;

    CopilotWatcher(Context context, Handler main, Listener listener) {
        this.context = context.getApplicationContext();
        this.main = main;
        this.listener = listener;
        this.fetcher = Executors.newSingleThreadExecutor(r -> new Thread(r, "clovis-copilot-fetch"));
    }

    interface Listener {
        void onSnapshot(Snapshot s);

        void onServerDown(long downSinceMs);
    }

    /** Réponse du sondage (§1.1), immuable. Aucun contenu : identifiants et compteurs seulement. */
    static final class Snapshot {
        final String boot;
        final int rev, preparing;
        final boolean enabled, busy, awaiting;
        final List<Item> ready;
        /** Paquets surveillés (champ {@code apps}) ; vide = le serveur ne le dit pas (liste de secours). */
        final List<String> apps;
        /** {@code ask_window_s} du serveur ; 0 = non communiqué. */
        final int askWindowS;
        /** Entrées écartées parce que leur type est inconnu (1.41) : un nombre, jamais le contenu. */
        final int unknownKinds;

        Snapshot(String boot, int rev, int preparing, boolean enabled, boolean busy, boolean awaiting, List<Item> ready) {
            this(boot, rev, preparing, enabled, busy, awaiting, ready, Collections.emptyList(), 0);
        }

        Snapshot(String boot, int rev, int preparing, boolean enabled, boolean busy, boolean awaiting, List<Item> ready,
                 List<String> apps, int askWindowS) {
            this(boot, rev, preparing, enabled, busy, awaiting, ready, apps, askWindowS, 0);
        }

        Snapshot(String boot, int rev, int preparing, boolean enabled, boolean busy, boolean awaiting, List<Item> ready,
                 List<String> apps, int askWindowS, int unknownKinds) {
            this.unknownKinds = Math.max(0, unknownKinds);
            this.apps = Collections.unmodifiableList(new ArrayList<>(apps));
            this.askWindowS = askWindowS;
            this.boot = boot;
            this.rev = rev;
            this.preparing = preparing;
            this.enabled = enabled;
            this.busy = busy;
            this.awaiting = awaiting;
            this.ready = Collections.unmodifiableList(new ArrayList<>(ready));
        }
    }

    /**
     * Un dossier prêt : identifiant, type (message | call) et rev. Âge : {@code age_s} du serveur, converti à la réception
     * en heure locale « prêt depuis » (horloge monotone) ; l'âge à un instant donné ne dépend donc pas de la date de
     * l'instantané.
     */
    static final class Item {
        final String id, kind;
        final int rev;
        final boolean ageKnown;
        final long readyAtMs;
        /** 1.48 : dossier d'un paquet de niveau {@code important} (seul à parler en économiseur de batterie). */
        final boolean important;

        Item(String id, String kind, int rev) {
            this(id, kind, rev, false, 0);
        }

        /** {@code ageS} secondes d'âge au moment {@code receivedAtMs} (même horloge que les {@code now} du portier). */
        Item(String id, String kind, int rev, int ageS, long receivedAtMs) {
            this(id, kind, rev, true, receivedAtMs - ageS * 1000L);
        }

        private Item(String id, String kind, int rev, boolean ageKnown, long readyAtMs) {
            this(id, kind, rev, ageKnown, readyAtMs, false);
        }

        private Item(String id, String kind, int rev, boolean ageKnown, long readyAtMs, boolean important) {
            this.important = important;
            this.id = id;
            this.kind = kind;
            this.rev = rev;
            this.ageKnown = ageKnown;
            this.readyAtMs = readyAtMs;
        }

        /** La même entrée, marquée {@code important} ou non (copie : l'original ne change pas). */
        Item withImportant(boolean flag) {
            return flag == important ? this : new Item(id, kind, rev, ageKnown, readyAtMs, flag);
        }

        /** Âge en ms à l'instant {@code now} (0 si inconnu). */
        long ageMs(long now) {
            return ageKnown ? Math.max(0, now - readyAtMs) : 0;
        }
    }

    /** Mode canal d'attente : {@link #start} ne lance plus de sondage ; les corps arrivent par {@link #feed}. */
    void useWait(boolean on) {
        viaWait = on;
    }

    /** Un corps {@code copilot} du canal d'attente (même forme que {@code /api/copilot/pending}). Tout fil. */
    void feed(String body) {
        if (stopped) {
            return;
        }
        try {
            Snapshot snapshot = parse(body, SystemClock.elapsedRealtime());
            logDiscarded(snapshot);
            main.post(() -> {
                if (!stopped) {
                    listener.onSnapshot(snapshot);
                }
            });
        } catch (JSONException | RuntimeException e) {
            Log.w(TAG, "copilote : corps du canal d'attente illisible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Le serveur ne répond plus : même signal que le sondage long en échec. */
    void serverDown(long downForMs) {
        main.post(() -> {
            if (!stopped) {
                listener.onServerDown(downForMs);
            }
        });
    }

    /** Lance le fil de sondage (fil principal, une seule fois). */
    void start() {
        if (thread != null || stopped || viaWait) {
            return;
        }
        thread = new Thread(this::loop, "clovis-copilot");
        thread.setDaemon(true);
        thread.start();
    }

    /** Arrête le fil sans attendre la requête en cours (son résultat est ignoré). */
    void stop() {
        stopped = true;
        Thread running = thread;
        if (running != null) {
            running.interrupt();
        }
        fetcher.shutdownNow();
    }

    /** GET immédiat (wait=0) hors du fil principal, résultat posté sur le fil principal ; null si erreur. */
    void fetchNow(Consumer<Snapshot> onResult) {
        try {
            fetcher.execute(() -> {
                Snapshot fresh = fetchOnce();
                main.post(() -> {
                    if (!stopped) {
                        onResult.accept(fresh);
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            main.post(() -> {
                if (!stopped) {
                    onResult.accept(null);
                }
            });
        }
    }

    private Snapshot fetchOnce() {
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            return null;
        }
        try {
            ClovisHttp.Response response = ClovisHttp.get(PATH + "?since=0&wait=0", key, Config.HTTP_TIMEOUT_MS);
            if (response.status != 200) {
                Log.i(TAG, "copilote : sondage frais statut " + response.status);
                return null;
            }
            Snapshot fresh = parse(response.body, SystemClock.elapsedRealtime());
            logDiscarded(fresh);
            return fresh;
        } catch (IOException | JSONException | RuntimeException e) {
            Log.w(TAG, "copilote : sondage frais en échec (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    /** Dernier nombre d'entrées écartées dont la ligne a été écrite (1.41 : pas de répétition à chaque sondage). */
    private volatile int lastLoggedUnknown;

    private void loop() {
        int since = 0;
        String boot = null;
        long backoff = Config.COPILOT_BACKOFF_MIN_MS;
        long downSince = 0;
        while (!stopped) {
            String key = new PairingStore(context).key();
            if (key.isEmpty()) {
                Log.i(TAG, "copilote : pas appairé, sondage en pause");
                pause(Config.COPILOT_UNPAIRED_RETRY_MS);
                continue;
            }
            ClovisHttp.Response response;
            try {
                response = ClovisHttp.get(PATH + "?since=" + since + "&wait=" + Config.COPILOT_WAIT_S, key,
                        Config.EVENTS_TIMEOUT_MS);
            } catch (IOException | RuntimeException e) {
                long now = SystemClock.elapsedRealtime();
                downSince = downSince == 0 ? now : downSince;
                final long down = now - downSince;
                main.post(() -> {
                    if (!stopped) {
                        listener.onServerDown(down);
                    }
                });
                pause(backoff);
                backoff = Math.min(backoff * 2, Config.COPILOT_BACKOFF_MAX_MS);
                continue;
            }
            downSince = 0;
            backoff = Config.COPILOT_BACKOFF_MIN_MS;
            if (response.status != 200) {
                Log.w(TAG, "copilote : sondage statut " + response.status);
                pause(response.status == 401 ? Config.COPILOT_UNPAIRED_RETRY_MS
                        : response.status == 503 ? UNAVAILABLE_RETRY_MS : Config.COPILOT_BACKOFF_MIN_MS);
                continue;
            }
            Snapshot snapshot;
            try {
                snapshot = parse(response.body, SystemClock.elapsedRealtime());
            } catch (JSONException | RuntimeException e) {
                Log.w(TAG, "copilote : réponse illisible (" + e.getClass().getSimpleName() + ")");
                pause(Config.COPILOT_BACKOFF_MIN_MS);
                continue;
            }
            logDiscarded(snapshot);
            // Serveur redémarré : ses rev repartent de zéro, le sondage aussi.
            boolean rebooted = boot != null && !boot.equals(snapshot.boot);
            boot = snapshot.boot;
            since = rebooted ? 0 : snapshot.rev;
            main.post(() -> {
                if (!stopped) {
                    listener.onSnapshot(snapshot);
                }
            });
        }
    }

    private void logDiscarded(Snapshot snapshot) {
        if (CopilotKinds.shouldLogDiscarded(lastLoggedUnknown, snapshot.unknownKinds)) {
            Log.i(TAG, CopilotKinds.discardedLine(snapshot.unknownKinds));
        }
        lastLoggedUnknown = snapshot.unknownKinds;
    }

    private void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stopped = true;
        }
    }

    /**
     * Corps §1.1 ; les éléments mal formés (id, kind) sont ignorés ; copilote désactivé : aucun prêt. {@code receivedAtMs} :
     * heure de réception (elapsedRealtime), point de départ de l'âge {@code age_s} de chaque dossier.
     */
    static Snapshot parse(String body, long receivedAtMs) throws JSONException {
        JSONObject json = new JSONObject(body);
        boolean enabled = json.optBoolean("enabled", false);
        List<Item> ready = new ArrayList<>();
        CopilotKinds.Tally tally = new CopilotKinds.Tally();
        JSONArray array = json.optJSONArray("ready");
        for (int i = 0; enabled && array != null && i < array.length(); i++) {
            JSONObject entry = array.optJSONObject(i);
            if (entry == null) {
                continue;
            }
            String id = entry.optString("id", "");
            String kind = entry.optString("kind", "");
            if (tally.accept(id, kind)) {
                int rev = entry.optInt("rev", 0);
                int ageS = entry.optInt("age_s", -1);
                Item item = ageS >= 0 && ageS <= MAX_AGE_S ? new Item(id, kind, rev, ageS, receivedAtMs)
                        : new Item(id, kind, rev);
                ready.add(item.withImportant(entry.optBoolean("important", false)));
            }
        }
        int window = json.optInt("ask_window_s", 0);
        return new Snapshot(json.optString("boot", ""), json.optInt("rev", 0),
                enabled ? Math.max(0, json.optInt("preparing", 0)) : 0, enabled, json.optBoolean("busy", false),
                json.optBoolean("awaiting", false), ready, parseApps(json.optJSONArray("apps")),
                window >= MIN_ASK_WINDOW_S && window <= MAX_ASK_WINDOW_S ? window : 0, tally.unknown());
    }

    /** Paquets valides de {@code apps} (au plus {@link #MAX_APPS}) ; tout le reste est ignoré. */
    private static List<String> parseApps(JSONArray array) {
        List<String> apps = new ArrayList<>();
        for (int i = 0; array != null && i < array.length() && apps.size() < MAX_APPS; i++) {
            String name = array.optString(i, "");
            if (PACKAGE.matcher(name).matches() && !apps.contains(name)) {
                apps.add(name);
            }
        }
        return apps;
    }
}
