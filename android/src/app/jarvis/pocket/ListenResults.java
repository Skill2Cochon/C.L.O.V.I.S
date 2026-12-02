package app.jarvis.pocket;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Dernier résultat d'analyse, gardé EN MÉMOIRE VIVE seulement (1.36, lot 3b) le temps que l'utilisateur décide : jamais
 * sur disque, jamais dans un journal. Java pur. Une proposition ne se décide qu'une fois ({@link #claim}) ; effacé quand
 * tout est décidé, quand l'utilisateur ignore tout, ou quand un nouvel essai commence.
 *
 * <p>1.46 : {@link Notice} lit le champ neuf {@code code} du résultat et choisit, sans Android, comment le résultat est
 * montré (décision D2 : bandeau seulement s'il y a une proposition). Il vit ici, dans une classe pure, pour que le banc
 * PC le compile sans le reste de l'app.
 */
final class ListenResults {
    /**
     * Canal, titre, texte et boutons de la notification du résultat : pur, une seule décision par résultat. Avec au
     * moins une proposition : bandeau sur le canal neuf {@link #CHANNEL_RESULT}, titre « N propositions », « Accepter »
     * s'il y en a une seule. À vide : pas de bandeau, une ligne sur le canal muet {@link #CHANNEL_MUTE} qui dit pourquoi
     * en clair, par une phrase FIXE (ni le résumé ni la phrase du serveur). La version publique (écran verrouillé) est
     * toujours la même phrase fixe.
     *
     * <p>Relecture de la 1.46 : Android ne montre la version publique que si l'utilisateur cache le contenu sensible ;
     * sinon le texte privé se lit sur l'écran verrouillé. Téléphone verrouillé au moment du bandeau : le texte est donc
     * FIXE lui aussi ({@link #TEXT_LOCKED}), jamais le résumé. Avec une seule proposition, le texte commence par ce qui
     * est proposé, en code fermé (« Minuteur proposé. ») : « Accepter » ne se fait plus à l'aveugle. Jamais le titre.
     */
    static final class Notice {
        /** Canal muet existant (importance basse) : écoute en cours, messages, résultat VIDE. */
        static final String CHANNEL_MUTE = "jarvis_listen";
        /** Canal neuf du bandeau (importance haute, sans son ni vibration) : résultat avec au moins une proposition. */
        static final String CHANNEL_RESULT = "jarvis_listen_result";
        static final String CHANNEL_RESULT_NAME = UiText.t("listen_result_channel", "Résultat d'écoute");
        static final String PUBLIC_DONE = UiText.t("listen_done_public", "Jarvis a fini d'écouter");
        static final String TITLE_EMPTY = UiText.t("listen_done_title", "Écoute terminée");
        static final String TEXT_SHORT_CALL = UiText.t("listen_call_too_short", "Appel trop court");
        static final String TEXT_SHORT_ROOM = UiText.t("listen_room_too_short", "Conversation trop courte");
        static final String TEXT_NOTHING = UiText.t("listen_nothing", "Rien à proposer");
        static final String TEXT_FAILED = UiText.t("listen_analysis_failed", "Analyse en échec");
        static final String TEXT_NO_KEY = UiText.t("listen_no_key", "Aucune clé");
        /** Texte du bandeau quand le téléphone est verrouillé : aucun mot du résumé ne sort sur l'écran verrouillé. */
        static final String TEXT_LOCKED = UiText.t("listen_unlock_to_see", "Déverrouille pour voir.");

        /** Aucun bouton (à vide), « Accepter » et « Ignorer » (1 proposition), « Voir » et « Tout ignorer » (2 et plus). */
        enum Buttons { NONE, ACCEPT, VIEW }

        /** Identifiant du canal Android : {@link #CHANNEL_RESULT} (bandeau) ou {@link #CHANNEL_MUTE}. */
        final String channel;
        final boolean banner;
        final ListenTrace.Channel shown;
        final String title;
        final String text;
        /** Titre de la version publique (écran verrouillé) : phrase fixe, jamais un texte entendu. */
        final String publicTitle;
        final Buttons buttons;
        final int proposals;
        /** Cause fixe d'un résultat vide ({@link ListenTrace.Message#AUCUN} s'il y a une proposition). */
        final ListenTrace.Message cause;

        private Notice(boolean banner, String title, String text, Buttons buttons, int proposals,
                ListenTrace.Message cause) {
            this.channel = banner ? CHANNEL_RESULT : CHANNEL_MUTE;
            this.banner = banner;
            this.shown = banner ? ListenTrace.Channel.RESULTAT : ListenTrace.Channel.MUET;
            this.title = title;
            this.text = text;
            this.publicTitle = PUBLIC_DONE;
            this.buttons = buttons;
            this.proposals = proposals;
            this.cause = cause;
        }

        /** {@code locked} : téléphone verrouillé au moment où le résultat est montré (dans le doute : vrai). */
        static Notice of(ListenWire.ResultView view, boolean locked) {
            int n = view == null ? 0 : view.proposals.size();
            if (n == 0) {
                ListenTrace.Message cause = view == null ? ListenTrace.Message.AUCUN : causeOf(view.code, view.message);
                return new Notice(false, TITLE_EMPTY, emptyText(cause, view == null ? "" : view.message), Buttons.NONE,
                        0, cause);
            }
            String heard = !view.summary.isEmpty() ? view.summary : view.message;
            String kind = n == 1 ? kindPhrase(view.proposals.get(0)) : "";
            String rest = locked ? TEXT_LOCKED : heard;
            String text = kind.isEmpty() || rest.isEmpty() ? kind + rest : kind + " " + rest;
            return new Notice(true, n + (n == 1 ? " proposition" : " propositions"), text,
                    n == 1 ? Buttons.ACCEPT : Buttons.VIEW, n, ListenTrace.Message.AUCUN);
        }

        /** Ce qui est proposé, par une phrase FIXE choisie d'après le type (jamais le titre) ; type inconnu : rien. */
        static String kindPhrase(Map<String, Object> proposal) {
            Object kind = proposal == null ? null : proposal.get("kind");
            if ("note".equals(kind)) {
                return UiText.t("listen_note_proposed", "Note proposée.");
            }
            if ("liste".equals(kind)) {
                return UiText.t("listen_list_proposed", "Liste proposée.");
            }
            if ("mail".equals(kind)) {
                return UiText.t("listen_mail_proposed", "Brouillon de mail proposé.");
            }
            if ("agenda".equals(kind)) {
                return UiText.t("listen_event_proposed", "Rendez-vous proposé.");
            }
            if (!"rappel".equals(kind)) {
                return "";
            }
            Object time = proposal.get("time");
            if (time instanceof Map && ((Map<?, ?>) time).get("in_minutes") != null) {
                return UiText.t("listen_timer_proposed", "Minuteur proposé.");
            }
            return time instanceof Map && ((Map<?, ?>) time).get("at") != null ? UiText.t("listen_alarm_proposed", "Alarme proposée.") : UiText.t("listen_reminder_proposed", "Rappel proposé.");
        }

        /** Code fermé du serveur (1.46) ; sans code (serveur plus ancien), la phrase du serveur lue par ses mots-clés. */
        static ListenTrace.Message causeOf(String code, String message) {
            switch (code == null ? "" : code) {
                case "":
                    return ListenTrace.Message.of(message);
                case "trop_court":
                    return ListenTrace.Message.TROP_COURT;
                case "rien":
                    return ListenTrace.Message.RIEN;
                case "echec":
                    return ListenTrace.Message.ECHEC;
                case "sans_cle":
                    return ListenTrace.Message.SANS_CLE;
                default:
                    return ListenTrace.Message.AUTRE;
            }
        }

        /** La ligne discrète : pourquoi il n'y a rien, en clair. */
        private static String emptyText(ListenTrace.Message cause, String message) {
            switch (cause) {
                case TROP_COURT:
                    return roomPhrase(message) ? TEXT_SHORT_ROOM : TEXT_SHORT_CALL;
                case ECHEC:
                    return TEXT_FAILED;
                case SANS_CLE:
                    return TEXT_NO_KEY;
                default:
                    return TEXT_NOTHING;
            }
        }

        /** Le code « trop_court » vaut pour l'appel et pour la pièce : seule la phrase fixe du serveur les distingue. */
        private static boolean roomPhrase(String message) {
            return message != null && message.trim().toLowerCase(java.util.Locale.ROOT).startsWith("conversation");
        }

        /**
         * Étapes RESULTAT puis AFFICHE de la trace (codes et nombres seulement). {@code posted} faux : Android n'a rien pu
         * montrer. La boucle écrit aussi RESULTAT après coup : une seule ligne par séance, la sienne est alors ignorée.
         */
        void trace(ListenTrace trace, boolean posted) {
            trace.resultat(proposals, cause);
            trace.affiche(posted ? shown : ListenTrace.Channel.AUCUN);
        }
    }

    private ListenWire.ResultView view;
    private String callNote = "";
    private boolean[] decided = new boolean[0];

    synchronized void put(ListenWire.ResultView result, String note) {
        view = result;
        callNote = note == null ? "" : note;
        decided = new boolean[result == null ? 0 : result.proposals.size()];
    }

    synchronized boolean has() {
        return view != null;
    }

    synchronized String session() {
        return view == null ? "" : view.session;
    }

    synchronized int proposals() {
        return decided.length;
    }

    /** Réserve la décision d'une proposition : faux si la séance ne correspond pas, l'index est hors plage ou déjà pris. */
    synchronized boolean claim(String session, int index) {
        if (view == null || !view.session.equals(session) || index < 0 || index >= decided.length || decided[index]) {
            return false;
        }
        decided[index] = true;
        return true;
    }

    /** La décision n'a pas pu partir (réseau) : l'utilisateur peut recommencer. */
    synchronized void release(int index) {
        if (index >= 0 && index < decided.length) {
            decided[index] = false;
        }
    }

    synchronized boolean allDecided() {
        for (boolean d : decided) {
            if (!d) {
                return false;
            }
        }
        return true;
    }

    /** Index à décider encore, dans l'ordre. */
    synchronized int pending() {
        int n = 0;
        for (boolean d : decided) {
            n += d ? 0 : 1;
        }
        return n;
    }

    synchronized void clear() {
        view = null;
        callNote = "";
        decided = new boolean[0];
    }

    /** Pour la page seulement (contient le résumé et les propositions) : jamais journalisé. */
    synchronized String toJson() {
        if (view == null) {
            return "{}";
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("session", view.session);
        m.put("summary", view.summary);
        m.put("message", view.message);
        m.put("proposals", view.proposals);
        m.put("call_note", callNote);
        m.put("not_kept", (long) view.notKept);
        m.put("dropped_sentences", (long) view.droppedSentences);
        m.put("masked_values", (long) view.maskedValues);
        m.put("dated_reminders", (long) view.datedReminders);
        m.put("masked_in_proposals", view.maskedInProposals);
        java.util.List<Object> flags = new java.util.ArrayList<>();
        for (boolean d : decided) {
            flags.add(d);
        }
        m.put("decided", flags);
        return BridgeJson.write(m);
    }
}
