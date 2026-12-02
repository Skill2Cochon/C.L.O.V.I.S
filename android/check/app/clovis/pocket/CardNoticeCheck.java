package app.clovis.pocket;

/** Banc PC de {@link CardNotice} (cahier sécurité § 3) : une carte longue n'a jamais de bouton « Oui » dans la notification. */
public final class CardNoticeCheck {
    private static int failures;
    private static int cases;

    static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }

    public static void main(String[] args) {
        expect("carte courte : tient", CardNotice.fits("SMS à Sam (+32 470 00 00 00) : « j'arrive »"));
        expect("vide ou null : tient", CardNotice.fits("") && CardNotice.fits(null));
        expect("300 caractères : tient", CardNotice.fits(repeat("a", 300)));
        expect("301 caractères : ne tient pas (pas de « Oui »)", !CardNotice.fits(repeat("a", 301)));
        expect("8 lignes : tient", CardNotice.fits(repeat("x\n", 7) + "x"));
        expect("9 lignes : ne tient pas", !CardNotice.fits(repeat("x\n", 8) + "x"));
        expect("une ligne vide finale compte", !CardNotice.fits(repeat("x\n", 8)));
        expect("lignes", CardNotice.lines("a\nb\nc") == 3 && CardNotice.lines("") == 1 && CardNotice.lines(null) == 1);

        String longText = repeat("mot ", 100);
        String preview = CardNotice.preview(longText);
        expect("aperçu : 300 premiers caractères puis …", preview.length() == 301 && preview.endsWith("…")
                && preview.startsWith(longText.substring(0, 300)));
        expect("aperçu d'un texte court : tel quel", CardNotice.preview("court").equals("court"));
        String emoji = repeat("a", 299) + "\uD83D\uDE00" + repeat("b", 10);
        String cut = CardNotice.preview(emoji);
        expect("aperçu : jamais une paire de substitution coupée", cut.endsWith("…") && !Character.isHighSurrogate(cut.charAt(cut.length() - 2)));
        expect("ligne d'ouverture", CardNotice.longLine(longText)
                .equals("Texte long (400 caractères) : ouvre Clovis pour le lire en entier."));

        System.out.println(failures == 0 ? "CardNoticeCheck OK (" + cases + " cas)" : "CardNoticeCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void expect(String name, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + name);
        }
    }
}
