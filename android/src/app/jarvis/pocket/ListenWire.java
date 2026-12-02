package app.jarvis.pocket;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Corps et lectures des routes {@code /api/listen/*} (pur, via {@link BridgeJson}). Noms de champs EXACTEMENT ceux de
 * {@code jarvis/listen.py} : {@code session}, {@code seq}, {@code t_ms}, {@code source}, {@code text}, {@code hearing},
 * {@code index}, {@code accepted} ; réponses {@code summary}, {@code message}, {@code proposals}, {@code call_note},
 * {@code not_kept}, {@code dropped_sentences}, {@code masked_values}, {@code dated_reminders},
 * {@code masked_in_proposals}. Les messages d'erreur ne contiennent jamais le texte lu. 1.46 : {@code code} (cause FIXE
 * d'un résultat vide : {@code trop_court}, {@code rien}, {@code echec}, {@code sans_cle} ; vide s'il y a une proposition
 * ou si le serveur est plus ancien) et, dans la réponse de {@code decide}, {@code notice} (phrase à montrer, sans action).
 */
final class ListenWire {
    /** Longueur gardée d'une {@code notice} du serveur : une phrase, pas un texte. */
    static final int MAX_NOTICE = 120;

    private ListenWire() {
    }

    /** Résultat d'analyse (réponse 200 de {@code result}). */
    static final class ResultView {
        final String session;
        final String summary;
        final String message;
        final List<Map<String, Object>> proposals;
        final String callNote;
        final int notKept;
        final int droppedSentences;
        final int maskedValues;
        final int datedReminders;
        final boolean maskedInProposals;
        /** Cause fixe d'un résultat vide ({@code trop_court}, {@code rien}, {@code echec}, {@code sans_cle}), sinon "". */
        final String code;

        ResultView(String session, String summary, String message, List<Map<String, Object>> proposals,
                String callNote, int notKept, int droppedSentences, int maskedValues, int datedReminders,
                boolean maskedInProposals) {
            this(session, summary, message, proposals, callNote, notKept, droppedSentences, maskedValues,
                    datedReminders, maskedInProposals, "");
        }

        ResultView(String session, String summary, String message, List<Map<String, Object>> proposals,
                String callNote, int notKept, int droppedSentences, int maskedValues, int datedReminders,
                boolean maskedInProposals, String code) {
            this.code = code == null ? "" : code;
            this.session = session;
            this.summary = summary;
            this.message = message;
            this.proposals = proposals;
            this.callNote = callNote;
            this.notKept = notKept;
            this.droppedSentences = droppedSentences;
            this.maskedValues = maskedValues;
            this.datedReminders = datedReminders;
            this.maskedInProposals = maskedInProposals;
        }
    }

    // ------------------------------------------------------------------ corps des requêtes

    static String startBody() {
        return "{}";
    }

    static String abortBody() {
        return "{}";
    }

    /** ping et stop. */
    static String sessionBody(String session) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("session", session);
        return BridgeJson.write(m);
    }

    /** {@code hearing} null (pièce) : le champ est omis. */
    static String textBody(String session, int seq, long tMs, String source, String hearing, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("session", session);
        m.put("seq", (long) seq);
        m.put("t_ms", tMs);
        m.put("source", source);
        if (hearing != null) {
            m.put("hearing", hearing);
        }
        m.put("text", text);
        return BridgeJson.write(m);
    }

    static String decideBody(String session, int index, boolean accepted) {
        return decideBody(session, index, accepted, false);
    }

    /** 1.48 (L5) : {@code auto} vrai pour une action d'office ; le champ est omis sinon (corps de la 1.47 à l'identique). */
    static String decideBody(String session, int index, boolean accepted, boolean auto) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("session", session);
        m.put("index", (long) index);
        m.put("accepted", accepted);
        if (auto) {
            m.put("auto", Boolean.TRUE);
        }
        return BridgeJson.write(m);
    }

    /** Chaîne de requête de {@code GET result} (le serveur plafonne wait à 30 s). */
    static String resultQuery(String session, int waitS) {
        try {
            return "session=" + URLEncoder.encode(session, "UTF-8") + "&wait=" + Math.max(0, waitS);
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 absent");
        }
    }

    // ------------------------------------------------------------------ lecture des réponses

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseObject(String body) {
        try {
            Object value = BridgeJson.parse(body);
            return value instanceof Map ? (Map<String, Object>) value : Collections.<String, Object>emptyMap();
        } catch (BridgeJson.ParseError e) {
            return Collections.emptyMap();
        }
    }

    static String sessionOf(Map<String, Object> body) {
        return stringOf(body.get("session"));
    }

    static String errorOf(Map<String, Object> body) {
        return stringOf(body.get("error"));
    }

    /** {@code decide} accepté rend {@code {action: {...}}} pour un rappel ou un courriel ; sinon une Map vide. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> actionOf(Map<String, Object> body) {
        Object action = body.get("action");
        return action instanceof Map ? (Map<String, Object>) action : Collections.<String, Object>emptyMap();
    }

    /**
     * {@code decide} accepté trop tard rend {@code {done: true, notice: "Délai déjà passé."}} : la phrase à montrer à la
     * place de « fait », sans action. Une ligne, sans caractère de contrôle, {@link #MAX_NOTICE} caractères au plus ;
     * absente ou non texte : chaîne vide.
     */
    static String noticeOf(Map<String, Object> body) {
        String raw = stringOf(body.get("notice"));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') {
                out.append(' ');
            } else if (!Character.isISOControl(c)) {
                out.append(c);
            }
        }
        String clean = out.toString().trim();
        return clean.length() > MAX_NOTICE ? clean.substring(0, MAX_NOTICE) : clean;
    }

    /** Résultat final, ou null si la réponse n'est pas {@code state: done}. */
    @SuppressWarnings("unchecked")
    static ResultView resultOf(Map<String, Object> body) {
        if (!"done".equals(body.get("state"))) {
            return null;
        }
        List<Map<String, Object>> proposals = new ArrayList<>();
        Object raw = body.get("proposals");
        if (raw instanceof List) {
            for (Object item : (List<Object>) raw) {
                if (item instanceof Map) {
                    proposals.add((Map<String, Object>) item);
                }
            }
        }
        return new ResultView(sessionOf(body), stringOf(body.get("summary")), stringOf(body.get("message")),
                Collections.unmodifiableList(proposals), stringOf(body.get("call_note")), intOf(body.get("not_kept")),
                intOf(body.get("dropped_sentences")), intOf(body.get("masked_values")),
                intOf(body.get("dated_reminders")), Boolean.TRUE.equals(body.get("masked_in_proposals")),
                stringOf(body.get("code")));
    }

    private static String stringOf(Object value) {
        return value instanceof String ? (String) value : "";
    }

    private static int intOf(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }
}
