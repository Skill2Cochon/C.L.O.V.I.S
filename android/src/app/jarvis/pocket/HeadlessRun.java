package app.jarvis.pocket;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Exécute une commande sans interface : chat puis suivi des événements jusqu'à « idle ».
 * run() bloque : à appeler hors du fil principal. Rien de privé n'est journalisé.
 */
final class HeadlessRun {
    /** Sorties vers l'utilisateur (appelées depuis le fil d'exécution). */
    interface Sink {
        /**
         * Dit un texte. eventId = identifiant d'événement serveur (null pour un message interne, toujours lu).
         * Renvoie false quand une autre voix a déjà pris cette réponse.
         */
        boolean say(String eventId, String text);

        void askConfirm(String idText, boolean numericId, String summary);

        /**
         * Carte d'accord en attente (identifiant et nonce de l'événement confirm) ; identifiant vide quand elle est
         * résolue ou que l'exécution se termine.
         */
        void confirmPending(String id, String nonce);

        /** La réponse qui vient d'être dite se termine par une question : une écoute de suite est demandée. */
        void expectAnswer();

        /** Résultat HTTP d'une livraison du copilote (0 = serveur injoignable) ; {@code state} : "preparing", "none" ou "". */
        void deliveryStatus(int status, String state);
    }

    /** Requête qui ouvre le tour : vrai si le serveur l'a acceptée et qu'il faut suivre les événements. */
    private interface Request {
        boolean send(String key) throws IOException, JSONException;
    }

    private static final String TAG = "JarvisWake";
    /** Champ {@code source} de /api/chat (§4.1) : la commande vient du micro. */
    private static final String SOURCE_VOICE = "voix";
    private static final long SERVER_POLL_MS = 1000;
    private static final long ERROR_BACKOFF_MS = 1500;
    private static final String MSG_NO_SERVER = AppLocale.t(R.string.headless_no_server);
    private static final String MSG_PORT_HELD = AppLocale.t(R.string.headless_port_held);
    private static final String MSG_NEEDS_PAIRING = AppLocale.t(R.string.headless_not_paired);
    private static final String MSG_NEEDS_APPROVAL = AppLocale.t(R.string.headless_needs_approval);
    private static final String MSG_COPILOT_CHANGED = AppLocale.t(R.string.headless_message_changed);
    private static final String MSG_COPILOT_GONE = AppLocale.t(R.string.copilot_nothing_left);
    private static final String MSG_COPILOT_BUSY = AppLocale.t(R.string.headless_busy);
    private static final String MSG_COPILOT_OFF = AppLocale.t(R.string.headless_copilot_off);
    private static final String MSG_COPILOT_PREPARING = AppLocale.t(R.string.headless_preparing);
    private static final String MSG_COPILOT_NONE = AppLocale.t(R.string.headless_copilot_none);

    private final Context context;
    private final Sink sink;
    private final AtomicInteger currentRun;
    private final int myRun;
    private boolean confirmShown;
    /** 1.39 : tentative de la trace des demandes ("" = non tracée, cas de la livraison du copilote). */
    private String traceId = "";
    private boolean replyTraced;
    /** 1.61 (G2) : suivi d'une routine par signal : voix seule, ni carte ni écoute de suite, erreurs muettes. */
    private boolean voiceOnly;
    /** Relecture 02 (2) : mode intégré, le serveur a déjà répondu « host = app » à cette commande (plus de requête de contrôle). */
    private boolean hostConfirmed;
    /** Mode intégré : le port est tenu par un autre serveur (message dédié, aucune relance de CPython). */
    private boolean portBlocked;

    HeadlessRun(Context context, Sink sink, AtomicInteger currentRun, int myRun) {
        this.context = context.getApplicationContext();
        this.sink = sink;
        this.currentRun = currentRun;
        this.myRun = myRun;
    }

    private boolean cancelled() {
        return currentRun.get() != myRun || Thread.currentThread().isInterrupted();
    }

    void run(String command) {
        run(command, "", VoiceCheck.OFF);
    }

    /** Comme {@link #run(String)}, avec l'identifiant de trace de la demande : dès l'envoi, cette exécution écrit son FIN. */
    void run(String command, String traceId, String voiceCheck) {
        this.traceId = traceId == null ? "" : traceId;
        final String check = VoiceCheck.clean(voiceCheck);   // 1.51 : attestation de CETTE commande, jamais un état gardé
        runRequest(key -> sendChat(key, command, check), false);
    }

    /**
     * Livraison d'un dossier du copilote : POST /api/copilot/deliver puis suivi des événements (user, reply, idle), comme
     * {@link #run}. Refus : une phrase sans contenu, choisie selon {@code via} ("presence" : jamais de silence).
     */
    void deliver(String briefingId, boolean locked, String via, String voiceCheck) {
        final String check = VoiceCheck.clean(voiceCheck);
        runRequest(key -> sendDeliver(key, briefingId, locked, via, check), true);
    }

    /**
     * 1.61 (G2) : suit les événements d'une routine lancée par un signal ({@code pris: true}), à partir de
     * {@code sinceId} lu AVANT le signal. Voix seule : une carte ({@code ASK}) et l'écoute de suite sont ignorées, et une
     * erreur réseau ne dit rien (jamais {@code MSG_NO_SERVER}). Fin : {@code idle} vu, ou le délai de {@link RunDeadline}.
     * Bloque : hors du fil principal.
     */
    void follow(int sinceId) {
        voiceOnly = true;
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            return;
        }
        try {
            followEvents(key, sinceId);
        } catch (IOException | JSONException | RuntimeException e) {
            Log.i(TAG, "suivi de routine interrompu : " + e.getClass().getSimpleName());
        } finally {
            RunDeadline.Activity.forget(myRun);
        }
    }

    private void runRequest(Request request, boolean delivery) {
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            RequestLog.end(traceId, RequestTrace.Code.NON_APPAIRE);
            sink.say(null, MSG_NEEDS_PAIRING);
            return;
        }
        if (!ensureServer()) {
            RequestLog.end(traceId, RequestTrace.Code.SERVEUR_INJOIGNABLE);
            reportUnreachable(delivery);
            return;
        }
        try {
            int lastId = readLastId(key);
            RequestLog.step(traceId, RequestTrace.Step.ETAT, RequestTrace.Code.OK);
            if (!request.send(key)) {
                return;
            }
            RequestLog.end(traceId, followEvents(key, lastId));
        } catch (IOException | JSONException e) {
            RequestLog.error(traceId, e);
            RequestLog.end(traceId, RequestTrace.Code.RESEAU);
            Log.w(TAG, (delivery ? "copilote : livraison interrompue : " : "commande sans interface interrompue : ")
                    + e.getClass().getSimpleName());
            if (!cancelled()) {
                reportUnreachable(delivery);
            }
        } catch (RuntimeException e) {
            // 1.39 : une tentative envoyée n'est jamais fermée par begin ; on écrit le FIN avant de relancer.
            RequestLog.error(traceId, e);
            RequestLog.end(traceId, RequestTrace.Code.RESEAU);
            throw e;
        } finally {
            clearConfirm();
            RunDeadline.Activity.forget(myRun);
        }
    }

    private void reportUnreachable(boolean delivery) {
        if (delivery) {
            sink.deliveryStatus(0, "");
        }
        sink.say(null, portBlocked ? MSG_PORT_HELD : MSG_NO_SERVER);
    }

    private boolean sendDeliver(String key, String briefingId, boolean locked, String via, String voiceCheck)
            throws IOException, JSONException {
        JSONObject body = new JSONObject().put("id", briefingId).put("locked", locked).put("via", via)
                .put("voice_check", voiceCheck);
        JarvisHttp.Response response = JarvisHttp.postJson("/api/copilot/deliver", key, body, Config.HTTP_TIMEOUT_MS);
        JSONObject json = response.json();
        String state = json.optString("state", "");
        sink.deliveryStatus(response.status, state);
        if (response.status == 401) {
            sink.say(null, MSG_NEEDS_PAIRING);
            return false;
        }
        if (response.status / 100 == 2) {
            return true;
        }
        sink.say(null, deliveryRefusal(via, response.status, state, json.optString("error", "")));
        return false;
    }

    /** Phrase dite quand la livraison est refusée : aucun contenu du dossier. */
    static String deliveryRefusal(String via, int status, String state, String serverError) {
        boolean presence = "presence".equals(via);
        if (status == 404) {
            if ("preparing".equals(state)) {
                return presence ? MSG_COPILOT_CHANGED : MSG_COPILOT_PREPARING;
            }
            return presence ? MSG_COPILOT_GONE : MSG_COPILOT_NONE;
        }
        if (status == 409) {
            return presence || serverError.isEmpty() ? MSG_COPILOT_BUSY : serverError;
        }
        if (status == 403) {
            return MSG_COPILOT_OFF;
        }
        if (status == 503 || presence) {
            return MSG_NO_SERVER;
        }
        return serverError.isEmpty() ? AppLocale.t(R.string.headless_refused) : serverError;
    }

    /** Efface l'état « carte en attente » si cette exécution l'a posé et qu'aucune autre ne l'a remplacée. */
    private void clearConfirm() {
        if (confirmShown && currentRun.get() == myRun) {
            sink.confirmPending("", "");
        }
        confirmShown = false;
    }

    /**
     * R2 : mode intégré, port tenu ou processus :serveur absent = pas encore prêt ; mode Termux : inchangé. Relecture 02 (2) :
     * en mode intégré, une requête de contrôle (celle de {@link ServerGate#queryHost}) jusqu'à la première réponse bonne de
     * cette commande (200 et host « app ») : un serveur Termux qui répond ne reçoit jamais la clé de l'app.
     */
    private boolean serverReady() {
        String mode = ServerLauncher.mode(context);
        boolean alive = ServerLauncher.processAlive(context);
        boolean held = ServerLauncher.portHeld();
        if (!HostCheck.headlessReady(mode, alive, held)) {
            return false;
        }
        if (HostCheck.headlessNeedsQuery(mode, hostConfirmed)) {
            JarvisHttp.Response answer = ServerGate.queryHost(context);
            if (answer == null || !HostCheck.headlessAnswerGood(mode, alive, held, answer.status,
                    answer.json().optString("host", ""))) {
                return false;
            }
            hostConfirmed = true;
        }
        return JarvisHttp.isServerUp();
    }

    private boolean ensureServer() {
        if (HostCheck.headlessBlocked(ServerLauncher.mode(context), ServerLauncher.portHeld())) {
            portBlocked = true;   // port tenu : échec net, ni relance de CPython ni attente de 90 s
            return false;
        }
        if (serverReady()) {
            return true;
        }
        String error = ServerLauncher.ensure(context);
        if (error != null) {
            return false;
        }
        // 1.70 (V11) : en mode intégré, le premier lancement extrait et compile : même fenêtre que l'écran principal.
        long wait = ServerLauncher.isApp(context) ? ServerLauncher.bootWindowMs(context) : Config.SERVER_WAIT_MS;
        long deadline = System.currentTimeMillis() + wait;
        while (System.currentTimeMillis() < deadline && !cancelled()) {
            if (serverReady()) {
                return true;
            }
            String mode = ServerLauncher.mode(context);
            if (HostCheck.headlessBlocked(mode, ServerLauncher.portHeld())) {
                portBlocked = true;   // l'ancien processus vient de sortir « occupé » : ne plus rien relancer
                return false;
            }
            if (HostCheck.headlessShouldEnsure(mode, ServerLauncher.processAlive(context), ServerLauncher.portHeld())) {
                ServerLauncher.ensure(context);   // processus absent en mode intégré : on redemande (un seul démarrage à la fois)
            }
            if (!sleep(SERVER_POLL_MS)) {
                return false;
            }
        }
        return false;
    }

    private int readLastId(String key) throws IOException, JSONException {
        int lastId = fetchServerLastId(key);
        if (SpokenLedger.reportServerLastId(lastId)) {
            // Valeur plus petite que la plus grande vue : redémarrage du serveur ou rapport croisé, une relecture tranche.
            lastId = fetchServerLastId(key);
            SpokenLedger.noteServerLastId(lastId);
        }
        return lastId;
    }

    /** Lecture fraîche de {@code last_id} (sans attente). Bloquante : jamais sur le fil principal. */
    static int fetchServerLastId(String key) throws IOException, JSONException {
        JarvisHttp.Response response = JarvisHttp.get("/api/events?since=0&wait=0", key, Config.HTTP_TIMEOUT_MS);
        if (response.status != 200) {
            throw new IOException("statut " + response.status);
        }
        return new JSONObject(response.body).getInt("last_id");
    }

    private boolean sendChat(String key, String command, String voiceCheck) throws IOException, JSONException {
        JSONObject body = new JSONObject().put("text", command).put("source", SOURCE_VOICE).put("voice_check", voiceCheck);
        RequestLog.step(traceId, RequestTrace.Step.ENVOI, RequestTrace.Code.OK,
                RequestTrace.Num.of(RequestTrace.Key.N, command.length()));
        JarvisHttp.Response response = JarvisHttp.postJson("/api/chat", key, body, Config.HTTP_TIMEOUT_MS);
        RequestLog.step(traceId, RequestTrace.Step.HTTP,
                response.status / 100 == 2 ? RequestTrace.Code.OK : RequestTrace.Code.REFUS,
                RequestTrace.Num.of(RequestTrace.Key.HTTP, response.status));
        if (response.status == 401) {
            RequestLog.end(traceId, RequestTrace.Code.NON_APPAIRE);
            sink.say(null, MSG_NEEDS_PAIRING);
            return false;
        }
        if (response.status / 100 == 2) {
            return true;
        }
        if (response.status == 503) {
            // Serveur indisponible (copie des données en cours, ou démarrage) : jamais « refusé » ni « clé refusée ».
            RequestLog.end(traceId, RequestTrace.Code.SERVEUR_INJOIGNABLE);
            sink.say(null, MSG_NO_SERVER);
            return false;
        }
        RequestLog.end(traceId, RequestTrace.Code.REFUS);
        String error = response.json().optString("error", "");
        sink.say(null, error.isEmpty() ? AppLocale.t(R.string.headless_refused) : error);
        return false;
    }

    /** Suit les événements du serveur ; rend la raison de la fin (fini, délai ou annulé) pour la trace des demandes. */
    private RequestTrace.Code followEvents(String key, int startId) throws IOException, JSONException {
        // Délai glissant (décision 1) : HEADLESS_RUN_MS après le dernier événement utile, garde absolu HEADLESS_RUN_MAX_MS.
        final long startedAt = SystemClock.elapsedRealtime();
        RunDeadline.Activity.touch(myRun, startedAt);
        int since = startId;
        while (!RunDeadline.expired(startedAt, RunDeadline.Activity.last(myRun), SystemClock.elapsedRealtime())
                && !cancelled()) {
            JarvisHttp.Response response;
            try {
                response = JarvisHttp.get("/api/events?since=" + since + "&wait=" + Config.EVENTS_WAIT_S, key,
                        Config.EVENTS_TIMEOUT_MS);
            } catch (IOException e) {
                if (!sleep(ERROR_BACKOFF_MS)) {
                    return RequestTrace.Code.ANNULE;
                }
                continue;
            }
            if (response.status != 200) {
                throw new IOException("statut " + response.status);
            }
            JSONObject payload = new JSONObject(response.body);
            JSONArray events = payload.optJSONArray("events");
            if (events == null) {
                continue;
            }
            // 1.30 : la décision du lot est pure (EventFollow, banc EventFollowCheck) ; ici, seulement les effets.
            List<EventFollow.Event> batch = new ArrayList<>(events.length());
            JSONException bad = null;
            for (int i = 0; i < events.length(); i++) {
                try {
                    batch.add(toEvent(events.getJSONObject(i)));
                } catch (JSONException e) {
                    bad = e;        // levée après les effets des éléments précédents, comme avant
                    break;
                }
            }
            EventFollow.Decision d = EventFollow.decide(since, batch, confirmShown,
                    payload.optBoolean("awaiting", true), payload.optBoolean("awaiting", false),
                    payload.optBoolean("busy", false), payload.optInt("queue", 0));
            for (EventFollow.Step step : d.steps) {
                if (cancelled()) {
                    return RequestTrace.Code.ANNULE;
                }
                if (step.touch) {
                    RunDeadline.Activity.touch(myRun, SystemClock.elapsedRealtime());
                }
                apply(step);
            }
            since = d.since;
            if (bad != null) {
                throw bad;
            }
            // Le serveur dit qu'aucune carte n'attend plus (résolue par la voix, la notification ou l'écran).
            if (d.clearConfirm) {
                clearConfirm();
            }
            // Carte de cette exécution encore en attente (wait_timeout_s jusqu'à 300 s) : le suivi ne la retire pas.
            if (d.holdsRun) {
                RunDeadline.Activity.touch(myRun, SystemClock.elapsedRealtime());
            }
            if (d.finished) {
                return RequestTrace.Code.FINI;
            }
        }
        return cancelled() ? RequestTrace.Code.ANNULE : RequestTrace.Code.DELAI;
    }

    /** Lecture d'un événement du serveur pour {@link EventFollow} (mêmes valeurs par défaut que l'ancien handle()). */
    private static EventFollow.Event toEvent(JSONObject event) {
        JSONObject data = event.optJSONObject("data");
        if (data == null) {
            data = new JSONObject();
        }
        Object id = data.opt("id");
        return new EventFollow.Event(event.optString("type"), event.optInt("id", Integer.MIN_VALUE), eventId(event),
                data.optString("text", ""), data.optBoolean("expects_answer", false), id != null,
                id != null ? String.valueOf(id) : "", id instanceof Number, data.optString("summary", ""),
                data.optBoolean("pc_call", false), data.optBoolean("quiet", false), data.optString("voice_nonce", ""));
    }

    /** Effet d'une étape : voix ou carte d'accord. */
    private void apply(EventFollow.Step step) {
        EventFollow.Event event = step.event;
        switch (step.kind) {
            case EventFollow.SAY_REPLY:
                if (!EventFollow.followSays(voiceOnly, event.expectsAnswer)) {
                    break;      // 1.61 : une question d'une conversation n'est jamais prise par le suivi d'une routine
                }
                // Une seule demande d'écoute de suite par réponse : seule la voix qui a pris la réponse la fait.
                if (!replyTraced) {
                    replyTraced = true;
                    RequestLog.step(traceId, RequestTrace.Step.REPONSE, RequestTrace.Code.OK);
                }
                boolean mine = sink.say(event.eventId, event.text);
                if (mine && !voiceOnly && EventFollow.followUpAllowed(event.expectsAnswer, event.pcCall)) {
                    sink.expectAnswer();
                }
                break;
            case EventFollow.SAY_ERROR:
                sink.say(event.eventId, event.text);
                break;
            case EventFollow.ASK:
                if (voiceOnly) {
                    break;      // un suivi de routine ne pose jamais de carte
                }
                sink.askConfirm(event.cardId, event.cardNumeric, event.summary);
                confirmShown = true;
                sink.confirmPending(event.cardId, event.voiceNonce);
                sink.say(null, MSG_NEEDS_APPROVAL);
                break;
            default:
                break;
        }
    }

    private static String eventId(JSONObject event) {
        return event.has("id") ? String.valueOf(event.optInt("id")) : null;
    }

    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
