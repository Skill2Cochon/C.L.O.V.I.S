package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Actions d'office après un appel (1.48, L5), décisions pures côté app. Le serveur marque {@code "auto": true} les
 * propositions sûres (note, liste, rappel, agenda) d'une séance entendue au haut-parleur ; l'app les décide aussitôt
 * ({@code decide} avec {@code auto:true}), exécute, dit UNE phrase fixe (jamais le titre entendu) et laisse 60 secondes
 * pour annuler. Un courriel n'est jamais d'office, quoi que dise la proposition.
 */
final class AutoActions {
    static final long UNDO_MS = 60_000L;
    static final String HINT = UiText.t("auto_undo_hint", " Dites annule pour l'annuler.");
    static final String PHRASE_NOTE = UiText.t("auto_note_done", "Note rangée.");
    static final String PHRASE_AGENDA = UiText.t("auto_agenda_done", "Rendez-vous ajouté à l'agenda.");

    private AutoActions() {
    }

    /** Vrai si la proposition peut partir d'office : drapeau du serveur ET type sûr. */
    static boolean isAuto(Map<String, Object> proposal) {
        if (proposal == null || !Boolean.TRUE.equals(proposal.get("auto"))) {
            return false;
        }
        Object kind = proposal.get("kind");
        return "note".equals(kind) || "liste".equals(kind) || "rappel".equals(kind) || "agenda".equals(kind);
    }

    /** Rangs des propositions d'office, dans l'ordre. */
    static List<Integer> autoIndexes(List<Map<String, Object>> proposals) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; proposals != null && i < proposals.size(); i++) {
            if (isAuto(proposals.get(i))) {
                out.add(i);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Annulation encore ouverte ? {@code decidedAtMs} et {@code nowMs} : même horloge monotone. */
    static boolean undoOpen(long decidedAtMs, long nowMs) {
        return decidedAtMs >= 0 && nowMs >= decidedAtMs && nowMs - decidedAtMs < UNDO_MS;
    }

    /** Ligne du fil (sans l'indice d'annulation) pour un minuteur que l'app vient de lancer. */
    static String timerLine(int seconds) {
        int minutes = Math.max(1, (seconds + 30) / 60);
        return minutes > 1 ? UiText.t("auto_timer_line_many", "Minuteur de %1$d minutes lancé.", minutes) : UiText.t("auto_timer_line_one", "Minuteur de %1$d minute lancé.", minutes);
    }

    /** Ligne du fil (sans l'indice d'annulation) pour une alarme que l'app vient de régler. */
    static String alarmLine(int hour, int minute) {
        return UiText.t("auto_alarm_line", "Alarme réglée à %1$d h %2$02d.", hour, minute);
    }

    /** Phrase dite pour un minuteur lancé d'office. */
    static String timerPhrase(int seconds) {
        return timerLine(seconds) + HINT;
    }

    /** Phrase dite pour une alarme réglée d'office. */
    static String alarmPhrase(int hour, int minute) {
        return alarmLine(hour, minute) + HINT;
    }

    static String notePhrase() {
        return PHRASE_NOTE + HINT;
    }

    static String agendaPhrase() {
        return PHRASE_AGENDA + HINT;
    }

    /** Phrase d'une action lancée d'office, d'après sa nature ; {@code null} si la nature n'est pas d'office. */
    static String phraseFor(ListenAction action) {
        if (action == null) {
            return null;
        }
        switch (action.kind) {
            case TIMER:
                return timerPhrase(action.seconds);
            case ALARM:
                return alarmPhrase(action.hour, action.minute);
            default:
                return null;
        }
    }

    /** Phrase d'une proposition rangée par le serveur seul (note, liste, agenda Google) ; {@code null} sinon. */
    static String phraseForKind(String kind) {
        if ("note".equals(kind) || "liste".equals(kind)) {
            return notePhrase();
        }
        return "agenda".equals(kind) ? agendaPhrase() : null;
    }

    // ------------------------------------------------------------------ une seule annonce par résultat (1.69)

    static final String HINT_ALL = " Dites annule pour tout annuler.";
    private static final String[] NUMBER_WORDS = {"deux", "trois", "quatre", "cinq", "six", "sept", "huit", "neuf", "dix"};

    /** Ce qui a vraiment été fait d'office. Immuable ; aucun titre : seulement le type et, pour une horloge, l'heure. */
    enum Done { NOTE, AGENDA, TIMER, ALARM }

    static final class Outcome {
        final Done done;
        final int seconds;
        final int hour;
        final int minute;

        Outcome(Done done, int seconds, int hour, int minute) {
            this.done = done;
            this.seconds = seconds;
            this.hour = hour;
            this.minute = minute;
        }
    }

    /** Issue d'une action Android lancée d'office (minuteur, alarme) ; {@code null} sinon. */
    static Outcome outcomeFor(ListenAction action) {
        if (action == null) {
            return null;
        }
        switch (action.kind) {
            case TIMER:
                return new Outcome(Done.TIMER, action.seconds, 0, 0);
            case ALARM:
                return new Outcome(Done.ALARM, 0, action.hour, action.minute);
            default:
                return null;
        }
    }

    /** Issue d'une proposition rangée par le serveur seul : note et liste = note, agenda ; {@code null} sinon. */
    static Outcome outcomeForKind(String kind) {
        if ("note".equals(kind) || "liste".equals(kind)) {
            return new Outcome(Done.NOTE, 0, 0, 0);
        }
        return "agenda".equals(kind) ? new Outcome(Done.AGENDA, 0, 0, 0) : null;
    }

    /**
     * Ligne du fil d'un minuteur ou d'une alarme lancés PAR L'APP (le serveur n'écrit rien pour eux : il ne sait pas si
     * le lancement a réussi) ; {@code null} pour tout le reste (note et agenda : le serveur écrit sa propre ligne).
     */
    static String lineFor(Outcome outcome) {
        if (outcome == null) {
            return null;
        }
        switch (outcome.done) {
            case TIMER:
                return timerLine(outcome.seconds);
            case ALARM:
                return alarmLine(outcome.hour, outcome.minute);
            default:
                return null;
        }
    }

    /**
     * UNE phrase pour tout ce qui a été fait après un appel. Les issues nulles (refusées, échouées, non annoncées) sont
     * ignorées ; aucune fait : {@code null} (rien dit) ; une seule : sa phrase actuelle ; plusieurs : un compte par
     * type (agenda, notes, minuteurs, alarmes), jamais un titre, puis {@link #HINT_ALL}.
     */
    static String summary(List<Outcome> outcomes) {
        if (outcomes == null) {
            return null;
        }
        int[] counts = new int[Done.values().length];
        Outcome last = null;
        int total = 0;
        for (Outcome o : outcomes) {
            if (o != null) {
                counts[o.done.ordinal()]++;
                last = o;
                total++;
            }
        }
        if (total == 0) {
            return null;
        }
        if (total == 1) {
            switch (last.done) {
                case NOTE:
                    return notePhrase();
                case AGENDA:
                    return agendaPhrase();
                case TIMER:
                    return timerPhrase(last.seconds);
                default:
                    return alarmPhrase(last.hour, last.minute);
            }
        }
        List<String> parts = new ArrayList<>();
        addPart(parts, counts[Done.AGENDA.ordinal()], UiText.t("auto_agenda_one", "un rendez-vous ajouté à l'agenda"), UiText.t("auto_agenda_many", "rendez-vous ajoutés à l'agenda"));
        addPart(parts, counts[Done.NOTE.ordinal()], UiText.t("auto_note_one", "une note rangée"), UiText.t("auto_note_many", "notes rangées"));
        addPart(parts, counts[Done.TIMER.ordinal()], UiText.t("auto_timer_one", "un minuteur lancé"), UiText.t("auto_timer_many", "minuteurs lancés"));
        addPart(parts, counts[Done.ALARM.ordinal()], UiText.t("auto_alarm_one", "une alarme réglée"), UiText.t("auto_alarm_many", "alarmes réglées"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            sb.append(i == 0 ? "" : i == parts.size() - 1 ? " et " : ", ").append(parts.get(i));
        }
        sb.setCharAt(0, Character.toUpperCase(sb.charAt(0)));
        return sb.append('.').append(HINT_ALL).toString();
    }

    private static void addPart(List<String> parts, int n, String one, String many) {
        if (n == 1) {
            parts.add(one);
        } else if (n > 1) {
            parts.add((n <= 10 ? NUMBER_WORDS[n - 2] : String.valueOf(n)) + " " + many);
        }
    }

    /**
     * Rassemble les retours d'un résultat : rend la liste complète (copie immuable, par rang) au DERNIER retour. Si un
     * retour ne revient jamais, {@link #flush()} rend ce qui est arrivé et ferme le lot : l'annonce n'est pas perdue,
     * et un retour tardif n'est plus annoncé.
     */
    static final class Batch {
        private final Outcome[] slots;
        private final boolean[] got;
        private int received;
        private int epoch;
        private boolean closed;

        Batch(int expected) {
            slots = new Outcome[Math.max(0, expected)];
            got = new boolean[slots.length];
        }

        synchronized List<Outcome> add(int rank, Outcome outcome) {
            if (closed || rank < 0 || rank >= slots.length || got[rank]) {
                return null;
            }
            got[rank] = true;
            slots[rank] = outcome;
            received++;
            epoch++;
            if (received < slots.length) {
                return null;
            }
            closed = true;
            return Collections.unmodifiableList(new ArrayList<>(Arrays.asList(slots)));
        }

        /** Compteur de retours acceptés : à lire à chaque armement du délai (voir {@link #flushIfIdle(int)}). */
        synchronized int epoch() {
            return epoch;
        }

        /**
         * Délai d'inactivité : comme {@link #flush()}, mais seulement si aucun retour n'est arrivé depuis que {@code seen}
         * a été lu ({@link #epoch()}). Sinon {@code null} : un délai plus récent a été armé par ce retour.
         */
        synchronized List<Outcome> flushIfIdle(int seen) {
            return epoch != seen ? null : flush();
        }

        /** Les retours reçus (dans l'ordre des rangs, copie immuable) ; ferme le lot. {@code null} s'il est déjà fermé. */
        synchronized List<Outcome> flush() {
            if (closed) {
                return null;
            }
            closed = true;
            List<Outcome> out = new ArrayList<>();
            for (int i = 0; i < slots.length; i++) {
                if (got[i]) {
                    out.add(slots[i]);
                }
            }
            return Collections.unmodifiableList(out);
        }
    }

    /** « annule » dit tel quel (phrase entière) : le serveur tranche, l'app n'agit pas sur la voix. */
    static boolean isUndoWord(String text) {
        if (text == null) {
            return false;
        }
        String t = text.trim().toLowerCase(Locale.ROOT).replaceAll("[\\p{Punct}\\s]+$", "");
        return t.equals("annule") || t.equals("annule ça") || t.equals("annule ca");
    }

    /** Tâche {@code listen_undo} de la boîte d'envoi : action Android d'annulation ({@code timer} ou {@code alarm}). */
    enum Dismiss { TIMER, ALARM, NONE;

        static Dismiss of(String type) {
            if ("timer".equals(type)) {
                return TIMER;
            }
            return "alarm".equals(type) ? ALARM : NONE;
        }
    }
}
