package app.clovis.pocket;

import java.util.regex.Pattern;

/**
 * Tri pur (sans Android ni org.json) des éléments prêts de {@code /api/copilot/pending} : identifiant valide, type connu.
 * Un type inconnu est écarté ET compté (1.41, e) : le journal dit « N entrées écartées (type inconnu) », jamais le
 * contenu ni le type lui-même. Reconnaît aussi le rang du PC (« b9 » + 8 chiffres), dont les compteurs de la question
 * « Monsieur ? » sont séparés (voir {@link PresenceGate}). Banc : {@code CopilotWatcherCheck}.
 */
final class CopilotKinds {
    static final String MESSAGE = "message";
    static final String CALL = "call";
    /** 1.48 : avis sans modèle (notification d'une appli qui n'est pas une messagerie) ; traité comme un message. */
    static final String NOTICE = "notice";
    private static final Pattern ID = Pattern.compile("^b[0-9]{1,9}$");
    private static final Pattern PC_ID = Pattern.compile("^b9[0-9]{8}$");
    private static final Pattern TOPO_ID = Pattern.compile("^b7[0-9]{8}$");

    private CopilotKinds() {
    }

    /** Type que l'app sait traiter. */
    static boolean known(String kind) {
        return MESSAGE.equals(kind) || CALL.equals(kind) || NOTICE.equals(kind);
    }

    /** Identifiant d'un dossier ou d'un rappel du serveur (« b » et 1 à 9 chiffres). */
    static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    /** Rang du PC : « b9 » suivi de 8 chiffres (le serveur n'en donne jamais à un dossier). */
    static boolean isPcId(String id) {
        return id != null && PC_ID.matcher(id).matches();
    }

    /** 1.51 : topo du matin, « b7 » suivi de AAAAMMJJ (8 chiffres) ; même voie séparée que le PC. */
    static boolean isTopoId(String id) {
        return id != null && TOPO_ID.matcher(id).matches();
    }

    /** Ligne de journal : un nombre, aucun contenu. */
    static String discardedLine(int count) {
        return "copilote : " + count + " entrées écartées (type inconnu)";
    }

    /** 1.41 (S11) : la ligne des entrées écartées ne s'écrit que si le nombre change et reste positif. */
    static boolean shouldLogDiscarded(int lastLogged, int now) {
        return now > 0 && now != lastLogged;
    }

    /** 1.41 (J7) : ligne « muet » pour les rangs muets (dossiers, PC) ; null si aucun. Un nombre, aucun contenu. */
    static String muteLine(boolean dossiersMuted, boolean pcMuted) {
        String tail = " muet après " + PresenceGate.MAX_UNANSWERED + " questions sans réponse";
        if (dossiersMuted && pcMuted) {
            return "copilote :" + tail + " ; PC" + tail;
        }
        if (dossiersMuted) {
            return "copilote :" + tail;
        }
        return pcMuted ? "copilote : PC" + tail : null;
    }

    /** 1.41 (J7) : ligne de levée du mutisme ; null si rien n'était muet. */
    static String unmuteLine(boolean dossiersMuted, boolean pcMuted) {
        if (dossiersMuted) {
            return "copilote : mutisme levé";
        }
        return pcMuted ? "copilote : mutisme du PC levé" : null;
    }

    /** Compte les entrées d'une réponse ; une instance par réponse, fil unique. */
    static final class Tally {
        private int unknown;

        /** Vrai si l'entrée est gardée ; un type inconnu est compté, un identifiant mal formé est ignoré sans bruit. */
        boolean accept(String id, String kind) {
            if (!known(kind)) {
                unknown++;
                return false;
            }
            return validId(id);
        }

        int unknown() {
            return unknown;
        }
    }
}
