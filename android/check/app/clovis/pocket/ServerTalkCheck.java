package app.clovis.pocket;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Banc de bout en bout (lot 3, 1.57) : du VRAI code Java pur de l'app contre le VRAI serveur Python, lancé par
 * tests/test_java_server_e2e.py sur un port libre de 127.0.0.1 avec un modèle factice.
 *
 * <p>Arguments : le port. La clé d'appairage est lue sur l'entrée standard (une ligne), jamais en argument. Classes de
 * l'app utilisées : {@link EventFollow} (suivi d'une demande jusqu'à la fin de lot, carte d'accord et verdict),
 * {@link TopoWire} (corps de /api/topo/decide, partie topo de /api/wait), {@link ListenWire} (routes /api/listen/*),
 * {@link BridgeJson} (analyse et écriture JSON). Le transport HTTP de ce banc remplace {@code ClovisHttp} (Android).
 *
 * <p>Non couvert (Android, pas compilable ici) : HeadlessRun avec Context, WakeService, ClovisHttp, les effets (voix,
 * notification, sons), CopilotWatcher. Sortie : une ligne « OK ... » par scénario (nombres seulement, jamais de texte
 * reçu), puis « FIN 0 » ; code de sortie 0 = tout est bon.
 */
public final class ServerTalkCheck {
    private static final int HTTP_ACCEPTED = 202;
    private static final int HTTP_CONFLICT = 409;
    private static final long FOLLOW_LIMIT_MS = 60_000L;
    /**
     * 1.76 (sécurité, § 4) : clé du pont FACTICE, la même que celle du serveur de test (tests/test_java_server_e2e.py) :
     * le « oui » vocal n'est pris qu'avec la preuve {@link BridgeAuth#verdictMac}. Jamais une vraie clé.
     */
    static final String FAKE_BRIDGE_KEY = "FauxCleDuPontPourLeBancJavaSeulementZero001";
    private static int failures;
    private static int port;
    private static String key;

    private static final class Response {
        final int status;
        final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            failures++;
            System.out.println("ECHEC " + what);
        }
    }

    // ------------------------------------------------------------------ transport (remplace ClovisHttp)

    private static Response call(String method, String path, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(10_000);
        c.setReadTimeout(60_000);
        c.setRequestProperty("X-Clovis-Key", key);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        }
        int status = c.getResponseCode();
        InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
            }
        }
        c.disconnect();
        return new Response(status, new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(String json) {
        try {
            Object v = BridgeJson.parse(json);
            return v instanceof Map ? (Map<String, Object>) v : new LinkedHashMap<String, Object>();
        } catch (BridgeJson.ParseError e) {
            return new LinkedHashMap<>();
        }
    }

    private static boolean is2xx(int status) {
        return status / 100 == 2;
    }

    // ------------------------------------------------------------------ EventFollow : demande, carte, verdict, fin

    private static final class Run {
        final List<Integer> kinds = new ArrayList<>();
        final List<String> types = new ArrayList<>();
        int cards;
        int replies;
        int verdictStatus;
        boolean finished;
        boolean clearedByServer;
    }

    private static EventFollow.Event toEvent(Map<String, Object> event) {
        Object data = event.get("data");
        Map<?, ?> d = data instanceof Map ? (Map<?, ?>) data : new LinkedHashMap<Object, Object>();
        Object id = d.get("id");
        Object eid = event.get("id");
        int numericId = eid instanceof Number ? ((Number) eid).intValue() : Integer.MIN_VALUE;
        Object text = d.get("text");
        Object summary = d.get("summary");
        Object nonce = d.get("voice_nonce");
        return new EventFollow.Event(String.valueOf(event.get("type")), numericId,
                eid instanceof Number ? String.valueOf(numericId) : null, text instanceof String ? (String) text : "",
                Boolean.TRUE.equals(d.get("expects_answer")), id != null, id != null ? String.valueOf(id) : "",
                id instanceof Number, summary instanceof String ? (String) summary : "",
                Boolean.TRUE.equals(d.get("pc_call")), Boolean.TRUE.equals(d.get("quiet")),
                nonce instanceof String ? (String) nonce : "");
    }

    /** Rejoue HeadlessRun.runRequest : last_id, demande (tout 2xx), suivi par EventFollow.decide, verdict sur la carte. */
    private static Run follow(String command, boolean accept) throws IOException {
        Response first = call("GET", "/api/events?since=0&wait=0", null);
        check(first.status == 200, "last_id : statut " + first.status);
        Object lastId = object(first.body).get("last_id");
        check(lastId instanceof Number, "last_id entier");
        int since = lastId instanceof Number ? ((Number) lastId).intValue() : 0;
        Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("text", command);
        chat.put("source", "voix");
        Response sent = call("POST", "/api/chat", BridgeJson.write(chat));
        check(is2xx(sent.status), "demande acceptée (2xx), reçu " + sent.status);
        Run run = new Run();
        boolean confirmShown = false;
        long deadline = System.currentTimeMillis() + FOLLOW_LIMIT_MS;
        while (System.currentTimeMillis() < deadline) {
            Response r = call("GET", "/api/events?since=" + since + "&wait=2", null);
            check(r.status == 200, "events : statut " + r.status);
            Map<String, Object> payload = object(r.body);
            Object list = payload.get("events");
            if (!(list instanceof List)) {
                continue;
            }
            List<EventFollow.Event> batch = new ArrayList<>();
            for (Object o : (List<?>) list) {
                if (o instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) o;
                    batch.add(toEvent(m));
                    run.types.add(String.valueOf(m.get("type")));
                }
            }
            boolean awaitingTrue = !(payload.get("awaiting") instanceof Boolean) || (Boolean) payload.get("awaiting");
            boolean awaitingFalse = Boolean.TRUE.equals(payload.get("awaiting"));
            boolean busy = Boolean.TRUE.equals(payload.get("busy"));
            int queue = payload.get("queue") instanceof Number ? ((Number) payload.get("queue")).intValue() : 0;
            EventFollow.Decision d = EventFollow.decide(since, batch, confirmShown, awaitingTrue, awaitingFalse, busy,
                    queue);
            for (EventFollow.Step step : d.steps) {
                run.kinds.add(step.kind);
                if (step.kind == EventFollow.SAY_REPLY) {
                    run.replies++;
                } else if (step.kind == EventFollow.ASK) {
                    run.cards++;
                    check(step.event.cardNumeric, "identifiant de carte numérique");
                    confirmShown = true;
                    Map<String, Object> verdict = new LinkedHashMap<>();
                    verdict.put("text", accept ? "oui" : "non");
                    verdict.put("verdict", accept);
                    verdict.put("id", Long.parseLong(step.event.cardId));
                    if (accept) {   // VerdictVoice.plan : voix vérifiée « accepte » et preuve liée à la carte et au nonce
                        verdict.put("voice_verdict", "accepte");
                        verdict.put("voice_proof", new BridgeAuth(FAKE_BRIDGE_KEY).verdictMac(step.event.cardId,
                                step.event.voiceNonce));
                    }
                    run.verdictStatus = call("POST", "/api/chat", BridgeJson.write(verdict)).status;
                }
            }
            since = d.since;
            if (d.clearConfirm) {
                confirmShown = false;
                run.clearedByServer = true;
            }
            if (d.finished) {
                run.finished = true;
                break;
            }
        }
        return run;
    }

    private static void eventFollow() throws IOException {
        Run yes = follow("envoie le message", true);
        check(yes.finished, "suivi « oui » : fin de lot vue");
        check(yes.cards == 1, "suivi « oui » : une carte, vu " + yes.cards);
        check(yes.verdictStatus == HTTP_ACCEPTED, "verdict oui : 202, reçu " + yes.verdictStatus);
        check(yes.replies >= 2, "suivi « oui » : question puis réponse dites, vu " + yes.replies);
        check(yes.types.indexOf("reply") < yes.types.indexOf("confirm"), "reply avant confirm");
        check("idle".equals(yes.types.get(yes.types.size() - 1)), "dernier événement : idle");
        Run no = follow("envoie le message", false);
        check(no.finished && no.cards == 1, "suivi « non » : une carte, fin de lot");
        check(no.verdictStatus == HTTP_ACCEPTED, "verdict non : 202, reçu " + no.verdictStatus);
        Run plain = follow("dis bonjour", true);
        check(plain.finished && plain.cards == 0 && plain.replies >= 1, "demande simple : réponse, aucune carte");
        // Une première réponse gagne : un verdict sur une carte close est refusé (409), jamais pris pour un nouvel ordre.
        Map<String, Object> late = new LinkedHashMap<>();
        late.put("text", "oui");
        late.put("verdict", Boolean.TRUE);
        late.put("id", 999999L);
        check(call("POST", "/api/chat", BridgeJson.write(late)).status == HTTP_CONFLICT, "verdict sans carte : 409");
        System.out.println("OK EventFollow : cartes " + (yes.cards + no.cards) + ", lots finis 3, verdicts 202");
    }

    // ------------------------------------------------------------------ B9 (1.66) : arrêt muet, aucune reply

    /** Les types d'événements émis depuis {@code since}, jusqu'à la fin de lot ou 6 s ; les pas d'EventFollow en SAY_REPLY. */
    private static List<String> eventsAfter(int since, int[] sayReply) throws IOException {
        List<String> types = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 6_000L;
        while (System.currentTimeMillis() < deadline) {
            Response r = call("GET", "/api/events?since=" + since + "&wait=1", null);
            check(r.status == 200, "events (silence) : statut " + r.status);
            Map<String, Object> payload = object(r.body);
            Object list = payload.get("events");
            List<EventFollow.Event> batch = new ArrayList<>();
            if (list instanceof List) {
                for (Object o : (List<?>) list) {
                    if (o instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = (Map<String, Object>) o;
                        batch.add(toEvent(m));
                        types.add(String.valueOf(m.get("type")));
                    }
                }
            }
            EventFollow.Decision d = EventFollow.decide(since, batch, false, true, false,
                    Boolean.TRUE.equals(payload.get("busy")), payload.get("queue") instanceof Number
                            ? ((Number) payload.get("queue")).intValue() : 0);
            for (EventFollow.Step step : d.steps) {
                sayReply[0] += step.kind == EventFollow.SAY_REPLY ? 1 : 0;
            }
            since = d.since;
            if (d.finished) {
                break;
            }
        }
        return types;
    }

    /**
     * Le corps exact de CoreRuns.stopEverything ({"silence": true}) puis la phrase « silence » dite à la voix, contre le
     * vrai serveur : aucune réponse émise, donc rien à lire pour l'app (aucun SAY_REPLY).
     */
    private static void silenceWire() throws IOException {
        Response first = call("GET", "/api/events?since=0&wait=0", null);
        Object lastId = object(first.body).get("last_id");
        int since = lastId instanceof Number ? ((Number) lastId).intValue() : 0;
        Map<String, Object> stop = new LinkedHashMap<>();
        stop.put("silence", Boolean.TRUE);
        check(is2xx(call("POST", "/api/stop", BridgeJson.write(stop)).status), "/api/stop silence : 2xx");
        int[] said = new int[1];
        List<String> after = eventsAfter(since, said);
        check(!after.contains("reply") && said[0] == 0, "arrêt muet : aucune reply, aucun SAY_REPLY (types " + after + ")");
        Response again = call("GET", "/api/events?since=0&wait=0", null);
        Object lastAfter = object(again.body).get("last_id");
        since = lastAfter instanceof Number ? ((Number) lastAfter).intValue() : since;
        Map<String, Object> chat = new LinkedHashMap<>();
        chat.put("text", "silence");
        chat.put("source", "voix");
        Response sent = call("POST", "/api/chat", BridgeJson.write(chat));
        check(is2xx(sent.status) && object(sent.body).get("silenced") == Boolean.TRUE, "« silence » vocal : filet du serveur");
        said[0] = 0;
        after = eventsAfter(since, said);
        check(!after.contains("reply") && said[0] == 0, "« silence » vocal : aucune reply (types " + after + ")");
        System.out.println("OK SilenceWire : arrêt muet, replies 0");
    }

    // ------------------------------------------------------------------ TopoWire : decide, wait

    @SuppressWarnings("unchecked")
    private static void topoWire() throws IOException {
        Response state = call("GET", "/api/topo/state", null);
        Map<String, Object> view = object(state.body);
        check(state.status == 200 && view.containsKey("enabled") && view.get("rev") instanceof Number,
                "/api/topo/state : forme");
        long now = System.currentTimeMillis();
        String local = TopoWire.isoLocal(now, 0);
        TopoWire.Facts facts = new TopoWire.Facts("normal", false, false, false, false, "");
        Response decide = call("POST", "/api/topo/decide", TopoWire.decideBody("deverrouillage", local, facts));
        check(decide.status == 200, "/api/topo/decide : statut " + decide.status);
        TopoWire.Decision decision = TopoWire.parseDecision(decide.body);
        check(decision != null && "none".equals(decision.action), "parseDecision : aucune carte du jour => none");
        check(TopoWire.parseDecision("{\"decision\":\"inconnu\"}") == null, "parseDecision refuse une action inconnue");
        Response wait = call("GET", "/api/wait?copilot=-1&outbox=-1&levels=-1&topo=-1&wait=0", null);
        check(wait.status == 200, "/api/wait : statut " + wait.status);
        Object topo = object(wait.body).get("topo");
        check(topo instanceof Map, "/api/wait : partie topo présente");
        TopoWire.WaitPart part = TopoWire.parseWait(BridgeJson.write(topo));
        check(part != null && part.rev >= 0 && part.ready == null && part.command == null,
                "parseWait : rien de prêt, aucune commande");
        Response without = call("GET", "/api/wait?copilot=-1&outbox=-1&levels=-1&wait=0", null);
        check(without.status == 200 && !object(without.body).containsKey("topo"), "/api/wait sans topo= : pas de partie topo");
        System.out.println("OK TopoWire : decide 200, wait 200, rev " + (part == null ? -1 : part.rev));
    }

    // ------------------------------------------------------------------ ListenWire : start, text, stop, result

    private static void listenWire() throws IOException {
        Response state = call("GET", "/api/listen/state", null);
        check(state.status == 200 && Boolean.TRUE.equals(object(state.body).get("enabled")), "listen/state activé");
        Response start = call("POST", "/api/listen/start", ListenWire.startBody());
        check(start.status == 200, "listen/start : statut " + start.status);
        String session = ListenWire.sessionOf(object(start.body));
        check(!session.isEmpty(), "listen/start : séance rendue");
        Response again = call("POST", "/api/listen/start", ListenWire.startBody());
        check(again.status == HTTP_CONFLICT, "listen/start deux fois : 409");
        Response text = call("POST", "/api/listen/text", ListenWire.textBody(session, 1, 0L, "piece", null,
                "Salut. il faut que j'appelle le plombier demain matin pour la fuite. " + repeat(" mot", 40)));
        check(text.status == 200, "listen/text : statut " + text.status);
        Response bad = call("POST", "/api/listen/text", ListenWire.textBody(session, 2, 0L, "appel_mixte", null, "x"));
        check(bad.status == 400 && !ListenWire.errorOf(object(bad.body)).isEmpty(), "listen/text sans hearing : 400 et message");
        check(call("POST", "/api/listen/ping", ListenWire.sessionBody(session)).status == 200, "listen/ping");
        Response stop = call("POST", "/api/listen/stop", ListenWire.sessionBody(session));
        check(stop.status == HTTP_ACCEPTED, "listen/stop : 202, reçu " + stop.status);
        ListenWire.ResultView view = null;
        long deadline = System.currentTimeMillis() + 30_000L;
        while (view == null && System.currentTimeMillis() < deadline) {
            Response result = call("GET", "/api/listen/result?" + ListenWire.resultQuery(session, 2), null);
            check(result.status == 200, "listen/result : statut " + result.status);
            if (result.status != 200) {
                break;
            }
            view = ListenWire.resultOf(object(result.body));
        }
        check(view != null, "listen/result : état done lu par resultOf");
        if (view != null) {
            check(session.equals(view.session), "résultat de la bonne séance");
            check(view.proposals.size() == 1 && view.code.isEmpty(), "une proposition, aucun code d echec (code=" + view.code + ")");
            Response decide = call("POST", "/api/listen/decide", ListenWire.decideBody(session, 0, true));
            check(decide.status == 200, "listen/decide : statut " + decide.status);
            check(call("POST", "/api/listen/decide", ListenWire.decideBody(session, 0, true)).status == HTTP_CONFLICT,
                    "listen/decide deux fois : 409");
            check(ListenWire.noticeOf(object(decide.body)).length() <= ListenWire.MAX_NOTICE, "notice bornée");
        }
        System.out.println("OK ListenWire : séance, texte, arrêt, résultat" + (view == null ? " ABSENT" : " lu, propositions "
                + view.proposals.size()));
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(s).append(i);
        }
        return b.toString();
    }

    public static void main(String[] args) throws Exception {
        port = Integer.parseInt(args[0]);
        key = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
        eventFollow();
        silenceWire();
        topoWire();
        listenWire();
        System.out.println("FIN " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }
}
