package app.jarvis.pocket;

import android.content.Context;

import java.io.IOException;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Branchée au lot 3b (par {@link ListenDriver}) ; jamais appelée tant que le réglage {@code mute_listen} est éteint.
 * Client des routes {@code /api/listen/*} (implémente {@link ListenPorts.Server}) avec {@link JarvisHttp}
 * ({@code HttpURLConnection}, 127.0.0.1:8765 seulement via {@link Config#SERVER_URL}). Clé lue comme les autres clients
 * (PairingStore, en-tête {@link Config#HEADER_KEY}). Bloquante : à appeler depuis le fil du pilote, jamais le fil
 * principal. Aucun journal, aucune exception ne porte le texte envoyé : un échec réseau devient
 * {@link ListenPorts.Reply#NETWORK} (statut 0).
 */
final class ListenHttp implements ListenPorts.Server {
    private static final String PREFIX = "/api/listen/";
    private static final int TIMEOUT_MS = Config.HTTP_TIMEOUT_MS;

    private final Context context;

    ListenHttp(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public ListenPorts.Reply start() {
        return post("start", ListenWire.startBody());
    }

    @Override
    public ListenPorts.Reply text(String session, int seq, long tMs, String source, String hearing, String text) {
        return post("text", ListenWire.textBody(session, seq, tMs, source, hearing, text));
    }

    @Override
    public ListenPorts.Reply ping(String session) {
        return post("ping", ListenWire.sessionBody(session));
    }

    @Override
    public ListenPorts.Reply stop(String session) {
        return post("stop", ListenWire.sessionBody(session));
    }

    @Override
    public ListenPorts.Reply abort() {
        return post("abort", ListenWire.abortBody());
    }

    @Override
    public ListenPorts.Reply result(String session) {
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            return ListenPorts.Reply.NETWORK;
        }
        try {
            JarvisHttp.Response r = JarvisHttp.get(PREFIX + "result?" + ListenWire.resultQuery(session, 0), key,
                    TIMEOUT_MS);
            return reply(r);
        } catch (IOException | RuntimeException e) {
            return ListenPorts.Reply.NETWORK;
        }
    }

    /** Décision sur une proposition ({@code decide}) : pour le lot 3b, hors de l'interface de la boucle. */
    ListenPorts.Reply decide(String session, int index, boolean accepted) {
        return decide(session, index, accepted, false);
    }

    /** 1.48 (L5) : {@code auto} vrai = action d'office (le serveur refuse 409 {@code pas_d_office} sinon). */
    ListenPorts.Reply decide(String session, int index, boolean accepted, boolean auto) {
        return post("decide", ListenWire.decideBody(session, index, accepted, auto));
    }

    /** {@code GET /api/listen/state} : réglages du mode (applis, démarrage, bip, durées). Appelé seulement réglage allumé. */
    ListenPorts.Reply state() {
        return get("state");
    }

    /** {@code GET /api/settings} : sert seulement à lire {@code mute_listen}, sans toucher aux routes d'écoute. */
    ListenPorts.Reply settingsView() {
        return getPath("/api/settings");
    }

    private ListenPorts.Reply get(String route) {
        return getPath(PREFIX + route);
    }

    private ListenPorts.Reply getPath(String path) {
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            return ListenPorts.Reply.NETWORK;
        }
        try {
            return reply(JarvisHttp.get(path, key, TIMEOUT_MS));
        } catch (IOException | RuntimeException e) {
            return ListenPorts.Reply.NETWORK;
        }
    }

    private ListenPorts.Reply post(String route, String jsonBody) {
        String key = new PairingStore(context).key();
        if (key.isEmpty()) {
            return ListenPorts.Reply.NETWORK;
        }
        try {
            JarvisHttp.Response r = JarvisHttp.postJson(PREFIX + route, key, new JSONObject(jsonBody), TIMEOUT_MS);
            return reply(r);
        } catch (IOException | JSONException | RuntimeException e) {
            return ListenPorts.Reply.NETWORK;
        }
    }

    private static ListenPorts.Reply reply(JarvisHttp.Response r) {
        return new ListenPorts.Reply(r.status, ListenWire.parseObject(r.body));
    }
}
