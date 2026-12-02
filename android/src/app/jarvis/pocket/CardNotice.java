package app.jarvis.pocket;

/**
 * Notification d'une carte d'accord (sécurité 1.73, § 3) : pure. Un texte qui ne tient pas dans la notification dépliée ne
 * porte jamais de bouton « Oui » : l'accord se donne sur la carte entière, dans l'app. Seuil estimé prudemment (le
 * {@code BigTextStyle} déplié varie d'une marque à l'autre) : 300 caractères, 8 lignes.
 */
final class CardNotice {
    static final int MAX_CHARS = 300;
    static final int MAX_LINES = 8;
    private static final String CUT = "…";

    private CardNotice() {
    }

    /** Nombre de lignes du texte (séparées par « \n ») ; une ligne finale vide compte ; null = une ligne. */
    static int lines(String summary) {
        int n = 1;
        if (summary != null) {
            for (int i = 0; i < summary.length(); i++) {
                if (summary.charAt(i) == '\n') {
                    n++;
                }
            }
        }
        return n;
    }

    /** Vrai si le résumé s'affiche entier dans la notification : bouton « Oui » permis. */
    static boolean fits(String summary) {
        return (summary == null || summary.length() <= MAX_CHARS) && lines(summary) <= MAX_LINES;
    }

    /** Les {@link #MAX_CHARS} premiers caractères puis « … » (sans couper une paire de substitution) ; texte court : tel quel. */
    static String preview(String summary) {
        if (summary == null || summary.length() <= MAX_CHARS) {
            return summary == null ? "" : summary;
        }
        int end = MAX_CHARS;
        if (Character.isHighSurrogate(summary.charAt(end - 1))) {
            end--;
        }
        return summary.substring(0, end) + CUT;
    }

    /** Ligne ajoutée sous l'aperçu d'un texte long. */
    static String longLine(String summary) {
        int n = summary == null ? 0 : summary.length();
        return UiText.t("card_long_text", "Texte long (%1$d caractères) : ouvre Jarvis pour le lire en entier.", n);
    }
}
