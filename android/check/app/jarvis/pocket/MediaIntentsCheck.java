package app.jarvis.pocket;

import java.util.Arrays;

/** Banc PC (java pur) de {@link MediaIntents} : URI de guidage et de repli, encodage, modes, constantes d'intention. */
public final class MediaIntentsCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        expect("action de recherche musicale",
                "android.media.action.MEDIA_PLAY_FROM_SEARCH".equals(MediaIntents.ACTION_PLAY_FROM_SEARCH));
        expect("extras : requête et focus", "query".equals(MediaIntents.EXTRA_QUERY)
                && "android.intent.extra.focus".equals(MediaIntents.EXTRA_MEDIA_FOCUS)
                && "vnd.android.cursor.item/*".equals(MediaIntents.FOCUS_ANY));
        expect("modes d'itinéraire", MediaIntents.MODES.equals(Arrays.asList("d", "w", "b", "l"))
                && "d".equals(MediaIntents.MODE_DEFAULT));
        for (String m : Arrays.asList("d", "w", "b", "l")) {
            expect("mode permis : " + m, MediaIntents.modeOk(m));
            expect("navigation, mode " + m, ("google.navigation:q=Gare%20du%20Nord&mode=" + m)
                    .equals(MediaIntents.navigationUri("Gare du Nord", m)));
        }
        for (String m : Arrays.asList("", "x", "D", "dd", "car")) {
            expect("mode refusé : (" + m + ")", !MediaIntents.modeOk(m));
        }
        expect("mode nul refusé", !MediaIntents.modeOk(null));
        expect("mode invalide : le défaut part dans l'URI",
                "google.navigation:q=a&mode=d".equals(MediaIntents.navigationUri("a", "zz")));
        expect("encodage : espace en %20, jamais +", "a%20b".equals(MediaIntents.encode("a b"))
                && "a%20b%2Bc".equals(MediaIntents.encode("a b+c")));
        expect("encodage : accents en UTF-8", "Caf%C3%A9".equals(MediaIntents.encode("Café")));
        expect("encodage : & = # ? / ne cassent pas l'URI",
                "a%26b%3Dc%23d%3Fe%2Ff".equals(MediaIntents.encode("a&b=c#d?e/f")));
        expect("encodage : nul -> vide", "".equals(MediaIntents.encode(null)));
        expect("guidage : tentative d'injection de mode encodée",
                "google.navigation:q=x%26mode%3Dw&mode=d".equals(MediaIntents.navigationUri("x&mode=w", "d")));
        expect("repli geo", "geo:0,0?q=Rue%20de%20la%20Loi%2016".equals(MediaIntents.geoUri("Rue de la Loi 16")));
        String quoted = MediaIntents.geoUri("\"a\"(b)");
        expect("repli geo : guillemets et parenthèses sans caractère brut dangereux",
                quoted.startsWith("geo:0,0?q=") && !quoted.contains("\"") && !quoted.contains(" "));
        System.out.println(failures == 0 ? "MediaIntentsCheck OK (" + cases + " cas)" : "MediaIntentsCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }
}
