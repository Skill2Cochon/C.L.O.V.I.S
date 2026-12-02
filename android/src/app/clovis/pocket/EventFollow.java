package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Décision d'un lot d'événements du suivi sans interface (1.30), sortie telle quelle de HeadlessRun.followEvents et de
 * son ancien handle() : java pur (ni Android ni org.json), testée par EventFollowCheck. {@link HeadlessRun} remplit les
 * {@link Event} depuis le JSON, applique les {@link Step} dans l'ordre (délai, puis voix ou carte), puis les décisions
 * de fin de lot. Aucun texte n'est journalisé ici.
 */
final class EventFollow {
    static final int NONE = 0;
    static final int SAY_REPLY = 1;
    static final int SAY_ERROR = 2;
    static final int ASK = 3;

    private EventFollow() {
    }

    /** Un événement du serveur, déjà lu. */
    static final class Event {
        /** Type ({@code optString("type")}). */
        final String type;
        /** {@code optInt("id", Integer.MIN_VALUE)} : sans id, ne fait jamais baisser {@code since}. */
        final int idForSince;
        /** Identifiant pour la voix ({@code null} sans id). */
        final String eventId;
        final String text;
        final boolean expectsAnswer;
        /** {@code data.opt("id") != null}. */
        final boolean hasCardId;
        final String cardId;
        final boolean cardNumeric;
        final String summary;
        /** 1.41 : {@code data.pc_call} vrai = réponse d'un message du PC : jamais d'écoute de suite derrière. */
        final boolean pcCall;
        /** 1.66 : {@code data.quiet} vrai = réveil sans demande comprise : la réponse s'écrit, ne se dit pas, aucune écoute de suite. */
        final boolean quiet;
        /** Sécurité 1.73 : {@code data.voice_nonce} d'un événement confirm (preuve du « oui » vocal) ; "" sinon. */
        final String voiceNonce;

        Event(String type, int idForSince, String eventId, String text, boolean expectsAnswer, boolean hasCardId,
                String cardId, boolean cardNumeric, String summary) {
            this(type, idForSince, eventId, text, expectsAnswer, hasCardId, cardId, cardNumeric, summary, false);
        }

        Event(String type, int idForSince, String eventId, String text, boolean expectsAnswer, boolean hasCardId,
                String cardId, boolean cardNumeric, String summary, boolean pcCall) {
            this(type, idForSince, eventId, text, expectsAnswer, hasCardId, cardId, cardNumeric, summary, pcCall, false);
        }

        Event(String type, int idForSince, String eventId, String text, boolean expectsAnswer, boolean hasCardId,
                String cardId, boolean cardNumeric, String summary, boolean pcCall, boolean quiet) {
            this(type, idForSince, eventId, text, expectsAnswer, hasCardId, cardId, cardNumeric, summary, pcCall, quiet, "");
        }

        Event(String type, int idForSince, String eventId, String text, boolean expectsAnswer, boolean hasCardId,
                String cardId, boolean cardNumeric, String summary, boolean pcCall, boolean quiet, String voiceNonce) {
            this.voiceNonce = voiceNonce == null ? "" : voiceNonce;
            this.pcCall = pcCall;
            this.quiet = quiet;
            this.type = type;
            this.idForSince = idForSince;
            this.eventId = eventId;
            this.text = text;
            this.expectsAnswer = expectsAnswer;
            this.hasCardId = hasCardId;
            this.cardId = cardId;
            this.cardNumeric = cardNumeric;
            this.summary = summary;
        }
    }

    /** Ce qu'il faut faire pour un événement : repousser le délai ({@code touch}), puis agir ({@code kind}). */
    static final class Step {
        final boolean touch;
        final int kind;
        final Event event;

        Step(boolean touch, int kind, Event event) {
            this.touch = touch;
            this.kind = kind;
            this.event = event;
        }
    }

    /** Décision d'un lot : une étape par événement dans l'ordre, puis la fin de lot. */
    static final class Decision {
        final int since;
        final List<Step> steps;
        final boolean idleSeen;
        /** Le serveur dit qu'aucune carte n'attend plus : effacer celle de cette exécution. */
        final boolean clearConfirm;
        /** Carte de cette exécution encore en attente : repousser le délai. */
        final boolean holdsRun;
        /** Plus rien en cours ni en file après un « idle » : le suivi s'arrête. */
        final boolean finished;

        Decision(int since, List<Step> steps, boolean idleSeen, boolean clearConfirm, boolean holdsRun,
                boolean finished) {
            this.since = since;
            this.steps = Collections.unmodifiableList(steps);
            this.idleSeen = idleSeen;
            this.clearConfirm = clearConfirm;
            this.holdsRun = holdsRun;
            this.finished = finished;
        }
    }

    /**
     * Décide d'un lot. {@code confirmShown} : une carte de cette exécution est déjà montrée. {@code awaitingOrTrue} et
     * {@code awaitingOrFalse} : {@code awaiting} du serveur, avec les deux valeurs par défaut de l'ancien code (vrai pour
     * effacer, faux pour maintenir).
     */
    static Decision decide(int since, List<Event> events, boolean confirmShown, boolean awaitingOrTrue,
            boolean awaitingOrFalse, boolean busy, int queue) {
        int next = since;
        boolean idleSeen = false;
        boolean asked = false;
        List<Step> steps = new ArrayList<>(events.size());
        for (Event event : events) {
            next = Math.max(next, event.idForSince);
            String type = event.type == null ? "" : event.type;
            boolean extendsRun = RunDeadline.extendsRun(type);
            int kind = kindOf(type, event);
            asked |= kind == ASK;
            steps.add(new Step(extendsRun, kind, event));
            // Un « idle » suivi d'autre chose dans le même lot (demande suivante de la file) ne termine rien.
            idleSeen = "idle".equals(type) || (idleSeen && !"user".equals(type) && !extendsRun);
        }
        boolean after = confirmShown || asked;
        boolean clear = after && !awaitingOrTrue;
        boolean holds = RunDeadline.holdsRun(awaitingOrFalse, clear ? false : after);
        // Le serveur émet « idle » après chaque demande : fin seulement quand plus rien n'est en cours ni en file.
        boolean finished = RunDeadline.finished(idleSeen, busy, queue);
        return new Decision(next, steps, idleSeen, clear, holds, finished);
    }

    /**
     * Une écoute de suite peut-elle s'ouvrir après cette réponse ? Seulement si le serveur l'attend ET que la réponse
     * ne vient pas d'un message du PC ({@code pc_call}) : même si {@code expects_answer} était vrai par erreur.
     */
    static boolean followUpAllowed(boolean expectsAnswer, boolean pcCall) {
        return expectsAnswer && !pcCall;
    }

    /** Comme ci-dessus ; une réponse {@code quiet} (1.66) n'ouvre jamais d'écoute de suite. */
    static boolean followUpAllowed(boolean expectsAnswer, boolean pcCall, boolean quiet) {
        return followUpAllowed(expectsAnswer, pcCall) && !quiet;
    }

    /**
     * 1.61 (relecture) : le suivi d'une routine par signal ({@code voiceOnly}) lit tous les événements du serveur. Une
     * réponse qui attend une réponse appartient à une conversation (la phrase d'une routine, {@code say_fixed}, n'en
     * attend jamais) : le suivi ne la réclame pas, la voix qui a lancé la demande la lit et ouvre l'écoute de suite.
     */
    static boolean followSays(boolean voiceOnly, boolean expectsAnswer) {
        return !voiceOnly || !expectsAnswer;
    }

    private static int kindOf(String type, Event event) {
        switch (type) {
            case "reply":
                return event.quiet ? NONE : SAY_REPLY;      // 1.66 : réponse muette, seulement écrite dans le fil de la page
            case "error":
                return SAY_ERROR;
            case "confirm":
                return event.hasCardId ? ASK : NONE;
            default:
                return NONE;
        }
    }
}
