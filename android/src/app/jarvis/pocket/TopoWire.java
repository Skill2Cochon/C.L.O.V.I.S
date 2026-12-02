package app.jarvis.pocket;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Corps JSON des routes {@code /api/topo/*} et partie « topo » de l'attente (1.51), sans org.json (via
 * {@link BridgeJson}). Tout ce qui vient du serveur est validé avant d'être utilisé : date, empreinte, action, tailles.
 * Aucun contenu privé : dates, empreintes, nombres, raisons courtes. Banc : {@code TopoWireCheck}.
 */
final class TopoWire {
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx");
    private static final int MAX_TEXT = 40;

    private TopoWire() {
    }

    /** Faits locaux envoyés avec une demande de décision. */
    static final class Facts {
        final String ringer;
        final boolean dnd, call, music, volumeZero;
        /** "" ou la raison rendue par {@link CopilotQuiet}. */
        final String copilotQuiet;

        Facts(String ringer, boolean dnd, boolean call, boolean music, boolean volumeZero, String copilotQuiet) {
            this.ringer = ringer;
            this.dnd = dnd;
            this.call = call;
            this.music = music;
            this.volumeZero = volumeZero;
            this.copilotQuiet = copilotQuiet == null ? "" : copilotQuiet;
        }
    }

    /** Réponse de {@code /api/topo/decide} ou d'{@code accept}. */
    static final class Decision {
        final String action, reason, date, sha256;
        final int positionS;

        Decision(String action, String reason, String date, String sha256, int positionS) {
            this.action = action;
            this.reason = reason;
            this.date = date;
            this.sha256 = sha256;
            this.positionS = positionS;
        }
    }

    static final class Ready {
        final String date, sha256;
        final long octets;
        final int dureeS;

        Ready(String date, String sha256, long octets, int dureeS) {
            this.date = date;
            this.sha256 = sha256;
            this.octets = octets;
            this.dureeS = dureeS;
        }
    }

    static final class Command {
        final long seq;
        final String action, cause, date;
        final int positionS;
        /** 1.71 : numéro de la réponse de Jarvis dite juste avant la commande (entier > 0), 0 si aucune. */
        final int afterEvent;

        Command(long seq, String action, String cause, String date, int positionS) {
            this(seq, action, cause, date, positionS, 0);
        }

        Command(long seq, String action, String cause, String date, int positionS, int afterEvent) {
            this.seq = seq;
            this.action = action;
            this.cause = cause;
            this.date = date;
            this.positionS = positionS;
            this.afterEvent = Math.max(0, afterEvent);
        }
    }

    static final class WaitPart {
        final int rev;
        final Ready ready;
        final Command command;

        WaitPart(int rev, Ready ready, Command command) {
            this.rev = rev;
            this.ready = ready;
            this.command = command;
        }
    }

    // ---- corps envoyés

    static String ringerName(int ringerMode) {
        if (ringerMode == CopilotQuiet.RINGER_MODE_NORMAL) {
            return "normal";
        }
        return ringerMode == 1 ? "vibreur" : "silencieux";
    }

    /** Heure locale ISO 8601 avec décalage ("+00:00", jamais "Z"). */
    static String isoLocal(long epochMs, int offsetMin) {
        return Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.ofTotalSeconds(offsetMin * 60)).format(ISO);
    }

    static String fetchBody(String cause, String nowLocal) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cause", cause);
        m.put("now_local", nowLocal);
        return BridgeJson.write(m);
    }

    static String decideBody(String trigger, String nowLocal, Facts f) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("ringer", f.ringer);
        facts.put("dnd", f.dnd);
        facts.put("call", f.call);
        facts.put("music", f.music);
        facts.put("volume_zero", f.volumeZero);
        facts.put("copilot_quiet", f.copilotQuiet);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trigger", trigger);
        m.put("now_local", nowLocal);
        m.put("facts", facts);
        return BridgeJson.write(m);
    }

    static String takenBody(String date, String sha) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", date);
        m.put("sha256", sha);
        return BridgeJson.write(m);
    }

    static String acceptBody(String date, String sha, String via) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", date);
        m.put("sha256", sha);
        m.put("via", via);
        return BridgeJson.write(m);
    }

    static String playedBody(String date, String sha, String event, int positionS, String cause) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", date);
        m.put("sha256", sha);
        m.put("event", event);
        m.put("position_s", (long) positionS);
        m.put("cause", cause);
        return BridgeJson.write(m);
    }

    // ---- corps reçus

    /** Décision du serveur ; null si illisible ou incohérente (action inconnue, play sans date ni empreinte valides). */
    static Decision parseDecision(String body) {
        return parseDecision(body, "", "");
    }

    /** Idem ; {@code accept} ne répète ni la date ni l'empreinte : celles de la demande sont reprises si elles manquent. */
    static Decision parseDecision(String body, String fallbackDate, String fallbackSha) {
        Map<?, ?> m = asMap(body);
        if (m == null) {
            return null;
        }
        String action = text(m.get("decision"));
        if (!("play".equals(action) || "propose".equals(action) || "notify".equals(action) || "none".equals(action))) {
            return null;
        }
        String date = text(m.get("date"));
        String sha = text(m.get("sha256"));
        date = date.isEmpty() ? fallbackDate : date;
        sha = sha.isEmpty() ? fallbackSha : sha;
        boolean needsFile = "play".equals(action);
        if (needsFile && !(TopoGate.validDate(date) && TopoGate.validSha(sha))) {
            return null;
        }
        if (!date.isEmpty() && !TopoGate.validDate(date)) {
            return null;
        }
        if (!sha.isEmpty() && !TopoGate.validSha(sha)) {
            return null;
        }
        return new Decision(action, bounded(text(m.get("reason"))), date, sha, intOf(m.get("position_s")));
    }

    /** Partie « topo » de l'attente ; null si illisible. Un prêt ou une commande invalide est écarté seul. */
    static WaitPart parseWait(String json) {
        Map<?, ?> m = asMap(json);
        if (m == null) {
            return null;
        }
        return new WaitPart(Math.max(0, intOf(m.get("rev"))), ready(m.get("ready")), command(m.get("command")));
    }

    private static Ready ready(Object o) {
        if (!(o instanceof Map)) {
            return null;
        }
        Map<?, ?> r = (Map<?, ?>) o;
        String date = text(r.get("date"));
        String sha = text(r.get("sha256"));
        long octets = longOf(r.get("octets"));
        int duree = intOf(r.get("durée_s"));
        if (!TopoGate.validDate(date) || !TopoGate.validSha(sha) || octets < TopoGate.MIN_BYTES
                || octets > TopoGate.MAX_BYTES) {
            return null;
        }
        return new Ready(date, sha, octets, duree);
    }

    private static Command command(Object o) {
        if (!(o instanceof Map)) {
            return null;
        }
        Map<?, ?> c = (Map<?, ?>) o;
        String action = text(c.get("action"));
        String date = text(c.get("date"));
        if (!("play".equals(action) || "pause".equals(action) || "stop".equals(action) || "notify".equals(action))
                || !TopoGate.validDate(date)) {
            return null;
        }
        return new Command(longOf(c.get("seq")), action, bounded(text(c.get("cause"))), date, intOf(c.get("position_s")),
                afterEventOf(c.get("after_event")));
    }

    /** 1.71 : {@code after_event} = nombre > 0 ; absent, chaîne, booléen, nul ou négatif = 0 (comportement 1.70). */
    private static int afterEventOf(Object o) {
        return o instanceof Number ? Math.max(0, intOf(o)) : 0;
    }

    private static Map<?, ?> asMap(String json) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            Object v = BridgeJson.parse(json);
            return v instanceof Map ? (Map<?, ?>) v : null;
        } catch (BridgeJson.ParseError e) {
            return null;
        }
    }

    private static String text(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static String bounded(String s) {
        return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT);
    }

    private static long longOf(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0L;
    }

    private static int intOf(Object o) {
        long v = longOf(o);
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, v));
    }
}
