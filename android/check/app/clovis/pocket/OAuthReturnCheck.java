package app.clovis.pocket;

/**
 * Banc Java pur de {@link OAuthReturn} (1.50) : analyse de l'URI de retour OAuth, bornes de 2 048 caractères, corps JSON.
 * usage : OAuthReturnCheck
 */
public final class OAuthReturnCheck {
    private static final String BASE = OAuthReturn.SCHEME + ":" + OAuthReturn.PATH;
    private static int failures;
    private static int total;

    private OAuthReturnCheck() {
    }

    public static void main(String[] args) {
        OAuthReturn ok = OAuthReturn.parse(BASE + "?state=abc&code=4%2F0Ab-c&scope=x");
        expect("code et state lus, décodés", ok != null && "4/0Ab-c".equals(ok.code) && "abc".equals(ok.state) && ok.error == null);
        expect("le scope n'est pas gardé", ok != null && !ok.toJson().contains("scope"));
        expect("JSON {code,state}", ok != null && "{\"code\":\"4/0Ab-c\",\"state\":\"abc\"}".equals(ok.toJson()));
        OAuthReturn denied = OAuthReturn.parse(BASE + "?error=access_denied&state=s1");
        expect("refus : error + state, sans code", denied != null && denied.code == null && "access_denied".equals(denied.error));
        expect("JSON refus", denied != null && "{\"state\":\"s1\",\"error\":\"access_denied\"}".equals(denied.toJson()));
        expect("fragment ignoré", OAuthReturn.parse(BASE + "?code=c&state=s#frag") != null);
        expect("autre schéma refusé", OAuthReturn.parse("https://evil.example/oauth2redirect?code=c&state=s") == null);
        expect("autre chemin refusé", OAuthReturn.parse(OAuthReturn.SCHEME + ":/autre?code=c&state=s") == null);
        expect("préfixe collé refusé", OAuthReturn.parse(BASE + "x?code=c&state=s") == null);
        expect("sans requête refusé", OAuthReturn.parse(BASE) == null);
        expect("sans state refusé", OAuthReturn.parse(BASE + "?code=c") == null);
        expect("state vide refusé", OAuthReturn.parse(BASE + "?code=c&state=") == null);
        expect("sans code ni error refusé", OAuthReturn.parse(BASE + "?state=s") == null);
        expect("null refusé", OAuthReturn.parse(null) == null);
        expect("pourcentage invalide refusé", OAuthReturn.parse(BASE + "?code=%zz&state=s") == null);
        expect("2 048 caractères acceptés", OAuthReturn.parse(BASE + "?code=" + rep(2048) + "&state=s") != null);
        expect("2 049 caractères refusés (code)", OAuthReturn.parse(BASE + "?code=" + rep(2049) + "&state=s") == null);
        expect("2 049 caractères refusés (state)", OAuthReturn.parse(BASE + "?code=c&state=" + rep(2049)) == null);
        expect("2 049 caractères refusés (error)", OAuthReturn.parse(BASE + "?error=" + rep(2049) + "&state=s") == null);
        expect("URI démesurée refusée", OAuthReturn.parse(BASE + "?code=c&state=s&x=" + rep(OAuthReturn.MAX_URI)) == null);
        OAuthReturn quote = OAuthReturn.parse(BASE + "?code=a%22b%5C%0Ac&state=s");
        expect("guillemet, barre et saut de ligne échappés", quote != null
                && "{\"code\":\"a\\\"b\\\\\\nc\",\"state\":\"s\"}".equals(quote.toJson()));
        System.out.println(failures == 0 ? "OAuthReturnCheck OK (" + total + " cas)"
                : "OAuthReturnCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static String rep(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append('a');
        }
        return b.toString();
    }

    private static void expect(String label, boolean ok) {
        total++;
        failures += ok ? 0 : 1;
        System.out.printf("%-60s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
