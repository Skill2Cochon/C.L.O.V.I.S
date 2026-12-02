package app.jarvis.pocket;

import java.util.Map;

/**
 * Action de fin d'écoute acceptée par l'utilisateur, revalidée côté app avant tout intent (pur, immuable). Type fermé :
 * minuteur, alarme, brouillon de mail. Jamais de destinataire, jamais d'envoi, d'appel ni de paiement. Les valeurs
 * hors bornes sont REFUSÉES (pas tronquées).
 *
 * <p>Minuteur (1.46) : le serveur rend {@code seconds}, le RESTE à courir depuis la phrase entendue. {@code seconds}
 * présent (entier de 1 à 86 400) = durée du minuteur ; absent = {@code minutes} x 60, comme en 1.45. Ce reste vaut à
 * l'accord : un minuteur lancé plus tard (second appui, dans la page) perd le temps passé depuis ({@link #due}).
 *
 * <p>Mail : l'objet tient sur une ligne (retour à la ligne refusé) ; le corps reste libre. RÈGLE POUR LE LOT 3 :
 * l'intent est un {@code mailto:} NU (sans paramètre) avec {@code EXTRA_SUBJECT} et {@code EXTRA_TEXT} ; jamais de
 * texte concaténé dans l'adresse ou dans l'URI (un corps « ok&amp;cc=x@y.z » ajouterait un destinataire). Les clés de
 * destinataire sont refusées quelle que soit leur casse (To, CC, Bcc…).
 */
final class ListenAction {
    enum Kind { TIMER, ALARM, MAIL, CALENDAR }

    /** Résultat : l'action, ou la cause du refus (jamais les deux). */
    static final class Parsed {
        final ListenAction action;
        final String error;

        Parsed(ListenAction action, String error) {
            this.action = action;
            this.error = error;
        }
    }

    /**
     * Ce que rend une décision envoyée au serveur ({@code decide}) : une action à lancer, un avis sans action
     * ({@code notice}, 1.46 : « Délai déjà passé. »), rien, ou un échec. Pur (ni réseau ni Android) : lecture de la
     * réponse, étape DECISION de la trace, accord de l'action acceptée. Rien n'est lancé ici.
     */
    static final class Decided {
        static final String MSG_STALE = UiText.t("listen_stale", "Proposition déjà décidée ou périmée.");
        static final String MSG_RETRY = UiText.t("listen_retry", "Impossible pour l'instant : réessaie.");
        static final String MSG_BAD_ACTION = UiText.t("listen_bad_action", "Action refusée : valeurs hors bornes.");

        final boolean ok;
        final ListenAction action;
        final String error;
        final Map<String, Object> raw;
        /** Phrase du serveur à montrer à la place de « fait » ; alors {@link #action} est nulle et rien n'est lancé. */
        final String notice;

        private Decided(boolean ok, ListenAction action, String error, Map<String, Object> raw, String notice) {
            this.ok = ok;
            this.action = action;
            this.error = error == null ? "" : error;
            this.raw = raw == null ? java.util.Collections.<String, Object>emptyMap() : raw;
            this.notice = notice == null ? "" : notice;
        }

        private static Decided plain(boolean ok, String error) {
            return new Decided(ok, null, error, null, "");
        }

        /**
         * Lecture d'une réponse 200. Refus : rien n'est lu. Acceptation : une {@code notice} gagne sur tout le reste
         * (aucune action, même si le serveur en rendait une) ; sinon l'action revalidée, ou rien (note, liste).
         */
        static Decided of(boolean accepted, Map<String, Object> body) {
            if (!accepted) {
                return plain(true, null);
            }
            String notice = ListenWire.noticeOf(body);
            if (!notice.isEmpty()) {
                return new Decided(true, null, null, null, notice);
            }
            Map<String, Object> raw = ListenWire.actionOf(body);
            if (raw.isEmpty()) {
                return plain(true, null);
            }
            Parsed parsed = parse(raw);
            return parsed.action == null ? plain(false, MSG_BAD_ACTION) : new Decided(true, parsed.action, null, raw, "");
        }

        /**
         * Suite d'une réponse de {@code decide} : lecture, étape DECISION, et accord de l'action acceptée
         * ({@link ListenGrants}). Rang = index + 1, comme le « décision n° N » du journal du serveur. {@code nowMs} :
         * l'horloge monotone du téléphone à la réponse ; l'action accordée la garde ({@link ListenAction#grantedAtMs}).
         */
        static Decided settle(ListenPorts.Reply reply, String session, int index, boolean accepted, ListenGrants grants,
                ListenTrace trace, long nowMs) {
            ListenTrace.Choice choice = accepted ? ListenTrace.Choice.ACCEPTE : ListenTrace.Choice.REFUSE;
            if (reply.status != 200) {
                trace.decision(index + 1, choice, ListenTrace.Action.ECHEC, 0);
                return plain(false, reply.status == 409 ? MSG_STALE : MSG_RETRY);
            }
            Decided decided = of(accepted, reply.body).grantedAt(nowMs);
            trace.decision(index + 1, choice, decided.traceType(), decided.traceSeconds());
            if (decided.action != null) {
                grants.grant(session, index, decided.action);
            }
            return decided;
        }

        /** La même décision, son action marquée de l'heure de l'accord (sans action : la décision telle quelle). */
        private Decided grantedAt(long nowMs) {
            return action == null ? this : new Decided(ok, action.grantedAt(nowMs), error, raw, notice);
        }

        /** Code fermé de ce que la décision rend. */
        ListenTrace.Action traceType() {
            if (!ok) {
                return ListenTrace.Action.ECHEC;
            }
            if (!notice.isEmpty()) {
                return ListenTrace.Action.AVIS;
            }
            return action == null ? ListenTrace.Action.AUCUNE : action.traceType();
        }

        /** Secondes du minuteur rendu (0 pour tout le reste). */
        int traceSeconds() {
            return action != null && action.kind == Kind.TIMER ? action.seconds : 0;
        }
    }

    static final int MAX_LABEL = 80;
    static final int MAX_SUBJECT = 80;
    static final int MAX_BODY = 600;
    static final int MAX_MINUTES = 1440;
    static final int MAX_SECONDS = 86400;
    private static final String[] RECIPIENT_KEYS = {"to", "recipient", "recipients", "cc", "bcc", "address", "email"};

    final Kind kind;
    final int minutes;
    /** Durée du minuteur en secondes (0 pour une alarme ou un mail) : c'est elle que l'intent porte. */
    final int seconds;
    final int hour;
    final int minute;
    final String label;
    final String subject;
    final String body;
    /**
     * Heure de l'accord, à l'horloge monotone du téléphone ({@code elapsedRealtime} : elle compte aussi la veille), ou -1
     * si elle est inconnue. Elle ne sert qu'à {@link #due}.
     */
    final long grantedAtMs;
    /** 1.48 (L5) : rendez-vous à proposer à l'agenda (millisecondes epoch), 0 hors {@link Kind#CALENDAR}. */
    final long beginMs;
    final long endMs;

    private ListenAction(Kind kind, int minutes, int seconds, int hour, int minute, String label, String subject,
            String body) {
        this(kind, minutes, seconds, hour, minute, label, subject, body, -1L);
    }

    private ListenAction(Kind kind, int minutes, int seconds, int hour, int minute, String label, String subject,
            String body, long grantedAtMs) {
        this(kind, minutes, seconds, hour, minute, label, subject, body, grantedAtMs, 0L, 0L);
    }

    private ListenAction(Kind kind, int minutes, int seconds, int hour, int minute, String label, String subject,
            String body, long grantedAtMs, long beginMs, long endMs) {
        this.beginMs = beginMs;
        this.endMs = endMs;
        this.grantedAtMs = grantedAtMs;
        this.kind = kind;
        this.minutes = minutes;
        this.seconds = seconds;
        this.hour = hour;
        this.minute = minute;
        this.label = label;
        this.subject = subject;
        this.body = body;
    }

    private static Parsed fail(String error) {
        return new Parsed(null, error);
    }

    /** La même action, accordée à cette heure ({@code elapsedRealtime}). L'originale ne change pas. */
    ListenAction grantedAt(long nowMs) {
        return new ListenAction(kind, minutes, seconds, hour, minute, label, subject, body, Math.max(0L, nowMs), beginMs,
                endMs);
    }

    /**
     * L'action telle qu'elle doit partir à {@code nowMs}. Un minuteur perd les secondes ENTIÈRES passées depuis l'accord :
     * le reste rendu par le serveur vaut à l'accord, et dans la page le lancement est un second appui, sans délai borné.
     * Reste nul : {@code null}, rien n'est lancé. Alarme, courriel, heure d'accord inconnue ou horloge reculée : l'action
     * telle quelle (jamais plus que le reste accordé).
     */
    ListenAction due(long nowMs) {
        if (kind != Kind.TIMER || grantedAtMs < 0 || nowMs <= grantedAtMs) {
            return this;
        }
        long spent = (nowMs - grantedAtMs) / 1000L;
        if (spent == 0) {
            return this;
        }
        long left = seconds - spent;
        if (left <= 0) {
            return null;
        }
        return new ListenAction(kind, (int) Math.max(1L, (left + 30) / 60), (int) left, 0, 0, label, "", "", nowMs);
    }

    /** Type de l'action pour la trace (code fermé : jamais l'étiquette, l'objet ni le corps). */
    ListenTrace.Action traceType() {
        switch (kind) {
            case TIMER:
                return ListenTrace.Action.MINUTEUR;
            case ALARM:
                return ListenTrace.Action.ALARME;
            case CALENDAR:
                return ListenTrace.Action.AGENDA;
            default:
                return ListenTrace.Action.COURRIEL;
        }
    }

    static Parsed parse(Map<String, ?> raw) {
        if (raw == null) {
            return fail("action absente");
        }
        Object type = raw.get("type");
        if (!(type instanceof String)) {
            return fail("type absent");
        }
        switch ((String) type) {
            case "timer":
                return timer(raw);
            case "alarm":
                return alarm(raw);
            case "mail":
                return mail(raw);
            case "calendar":
                return calendar(raw);
            default:
                return fail("type inconnu");
        }
    }

    private static Parsed timer(Map<String, ?> raw) {
        Object rawSeconds = raw.get("seconds");
        Object rawMinutes = raw.get("minutes");
        Integer minutes = integer(rawMinutes);
        boolean minutesOk = minutes != null && minutes >= 1 && minutes <= MAX_MINUTES;
        int seconds;
        if (rawSeconds == null) {                       // serveur d'avant la 1.46 : la durée annoncée, en minutes
            if (!minutesOk) {
                return fail(UiText.t("listen_duration_minutes", "durée hors bornes (1 à 1440 minutes)"));
            }
            seconds = minutes * 60;
        } else {
            Integer given = integer(rawSeconds);
            if (given == null || given < 1 || given > MAX_SECONDS) {
                return fail(UiText.t("listen_duration_seconds", "durée hors bornes (1 à 86400 secondes)"));
            }
            if (rawMinutes != null && !minutesOk) {     // présent, il garde ses bornes : le format reste fermé
                return fail(UiText.t("listen_duration_minutes", "durée hors bornes (1 à 1440 minutes)"));
            }
            seconds = given;
            minutes = rawMinutes != null ? minutes : Integer.valueOf(Math.max(1, (given + 30) / 60));
        }
        String label = text(raw.get("label"), MAX_LABEL, false);
        if (label == null) {
            return fail(UiText.t("listen_label_invalid", "étiquette invalide"));
        }
        return new Parsed(new ListenAction(Kind.TIMER, minutes, seconds, 0, 0, label, "", ""), null);
    }

    private static Parsed alarm(Map<String, ?> raw) {
        Integer hour = integer(raw.get("hour"));
        Integer minute = integer(raw.get("minute"));
        if (hour == null || hour < 0 || hour > 23 || minute == null || minute < 0 || minute > 59) {
            return fail("heure hors bornes");
        }
        String label = text(raw.get("label"), MAX_LABEL, false);
        if (label == null) {
            return fail(UiText.t("listen_label_invalid", "étiquette invalide"));
        }
        return new Parsed(new ListenAction(Kind.ALARM, 0, 0, hour, minute, label, "", ""), null);
    }

    /** Rendez-vous sans Google : carte d'agenda ({@code Intent.ACTION_INSERT}), jamais d'office. Bornes : fin après début, 8 h au plus. */
    private static Parsed calendar(Map<String, ?> raw) {
        Object b = raw.get("begin_ms");
        Object e = raw.get("end_ms");
        if (!(b instanceof Number) || !(e instanceof Number)) {
            return fail("heures de rendez-vous absentes");
        }
        long begin = ((Number) b).longValue();
        long end = ((Number) e).longValue();
        if (begin <= 0 || end <= begin || end - begin > 8L * 3600_000L) {
            return fail("heures de rendez-vous hors bornes");
        }
        String title = text(raw.get("title"), MAX_LABEL, false);
        if (title == null) {
            return fail("titre invalide");
        }
        return new Parsed(new ListenAction(Kind.CALENDAR, 0, 0, 0, 0, title, "", "", -1L, begin, end), null);
    }

    private static Parsed mail(Map<String, ?> raw) {
        for (Object key : raw.keySet()) {
            if (key instanceof String && isRecipientKey((String) key)) {
                return fail("destinataire interdit");
            }
        }
        if (hasLineBreak(raw.get("subject"))) {
            return fail("objet sur plusieurs lignes");
        }
        String subject = text(raw.get("subject"), MAX_SUBJECT, false);
        String body = text(raw.get("body"), MAX_BODY, true);
        if (subject == null || body == null) {
            return fail("texte invalide ou trop long");
        }
        if (subject.isEmpty() && body.isEmpty()) {
            return fail("mail vide");
        }
        return new Parsed(new ListenAction(Kind.MAIL, 0, 0, 0, 0, "", subject, body), null);
    }

    private static boolean isRecipientKey(String key) {
        String k = key.trim().toLowerCase(java.util.Locale.ROOT);
        for (String forbidden : RECIPIENT_KEYS) {
            if (forbidden.equals(k)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasLineBreak(Object v) {
        if (!(v instanceof String)) {
            return false;
        }
        String s = (String) v;
        return s.indexOf(10) >= 0 || s.indexOf(13) >= 0;
    }

    /** Entier exact : Integer, Long, Short, Byte, ou Double/Float sans partie décimale ; tout le reste est refusé. */
    private static Integer integer(Object v) {
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
            long l = ((Number) v).longValue();
            return l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE ? (int) l : null;
        }
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            boolean whole = !Double.isNaN(d) && !Double.isInfinite(d) && d == Math.rint(d)
                    && Math.abs(d) <= Integer.MAX_VALUE;
            return whole ? (int) d : null;
        }
        return null;
    }

    /** Texte nettoyé (contrôles retirés, retours à la ligne gardés si permis), ou null s'il est invalide ou trop long. */
    private static String text(Object v, int max, boolean multiline) {
        if (v == null) {
            return "";
        }
        if (!(v instanceof String)) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        String s = (String) v;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' && multiline) {
                out.append(c);
            } else if (c == '\n' || c == '\r' || c == '\t') {
                out.append(' ');
            } else if (!Character.isISOControl(c)) {
                out.append(c);
            }
        }
        String clean = out.toString().trim();
        return clean.length() > max ? null : clean;
    }
}
