package app.jarvis.pocket;

/**
 * 1.43 : raison EXCLUSIVE d'un refus de l'étage 2, en code fermé (jamais un mot entendu, jamais l'indice d'un leurre).
 * Même ordre que {@code PhraseRule.reason} : rien, nom absent, placement, confiance, calme, début, puis (1.51) « hey » absent rangé avec calme. Partie pure.
 */
enum WakeReject {
    RIEN("rien"),
    NOM_ABSENT("nom_absent"),
    PLACE("place"),
    CONF("conf"),
    CALME("calme"),
    TOT("tot"),
    /** Règle 1.25, mode nom, exception : tout ce qui n'est pas jugé par {@link PhraseRule}. */
    REGLE_AUTRE("regle_autre");

    /** Classe du 1er mot quand le nom manque : trois valeurs, jamais le numéro du leurre. */
    enum FirstWord {
        HEY("hey"), LEURRE("leurre"), INCONNU("inconnu");

        final String key;

        FirstWord(String key) {
            this.key = key;
        }
    }

    /** Clé de compteur (ligne R, et suffixe de {@code iso_} dans la ligne S). */
    final String key;

    WakeReject(String key) {
        this.key = key;
    }

    /** Refus venu d'autre chose que PhraseRule (règle 1.25, mode nom, exception). */
    static WakeReject other() {
        return REGLE_AUTRE;
    }

    /** Raison d'un rapport PhraseRule ; null si le rapport est accepté (ce n'est pas un refus). Rapport null = autre. */
    static WakeReject of(PhraseRule.Report report) {
        if (report == null) {
            return REGLE_AUTRE;
        }
        if (!report.heard) {
            return RIEN;
        }
        if (report.nameIndex < 0) {
            return NOM_ABSENT;
        }
        if (!report.placed) {
            return PLACE;
        }
        if (!report.confident) {
            return CONF;
        }
        if (!report.quiet) {
            return CALME;
        }
        if (!report.late) {
            return TOT;
        }
        if (!report.heyHeard) {
            // 1.51 : pas de nouvelle valeur ; le « hey » absent se range avec CALME (rien d'entendu juste avant le nom),
            // la cause précise est dans la raison texte et le champ hey= du diag2.
            return CALME;
        }
        return null;
    }

    /**
     * Classe du 1er mot d'après {@link PhraseRule#classOf} (« hey », « leurre n° 23 », autre) : l'indice du leurre est
     * jeté ici même.
     */
    static FirstWord firstWord(String wordClass) {
        if (wordClass == null) {
            return FirstWord.INCONNU;
        }
        if (wordClass.equals("hey")) {
            return FirstWord.HEY;
        }
        if (wordClass.startsWith("leurre")) {
            return FirstWord.LEURRE;
        }
        return FirstWord.INCONNU;
    }
}
