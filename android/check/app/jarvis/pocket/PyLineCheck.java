package app.jarvis.pocket;

/** Banc PC (java pur) de {@link PyLine} : le logcat ne reçoit que la longueur et, au plus, un nom de classe d'erreur. */
public final class PyLineCheck {
    private static int failures;
    private static final String VALUE = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-aBcDe";

    public static void main(String[] args) {
        expect("ligne ordinaire : longueur seule", PyLine.describe("hello world").equals("py: ligne (11 car.)"));
        expect("ligne vide", PyLine.describe("").equals("py: ligne (0 car.)"));
        expect("null", PyLine.describe(null).equals("py: ligne (0 car.)"));
        expect("fins de ligne non comptées", PyLine.describe("abc\r\n").equals("py: ligne (3 car.)"));
        expect("erreur simple : le nom", PyLine.describe("ValueError: clé 123").equals("py: ligne (19 car.) ValueError"));
        expect("nom seul sur la ligne", PyLine.describe("KeyError").equals("py: ligne (8 car.) KeyError"));
        expect("nom qualifié : dernier segment", PyLine.describe("json.decoder.JSONDecodeError: x").endsWith(" JSONDecodeError"));
        expect("exception : le nom", PyLine.describe("java.io.IOException: boum").endsWith(" IOException"));
        expect("dernier segment en minuscule : rien", PyLine.describe("os.path: x").equals("py: ligne (10 car.)"));
        expect("phrase libre : rien", PyLine.describe("Traceback (most recent call last):").equals("py: ligne (34 car.)"));
        expect("texte avec valeur : jamais recopié", !PyLine.describe("Error: " + VALUE).contains(VALUE));
        expect("valeur seule sur la ligne : jamais recopiée", !PyLine.describe(VALUE).contains(VALUE)
                && PyLine.describe(VALUE).equals("py: ligne (43 car.)"));
        // Relecture 02, constat 6 : un jeton court (clé de modèle) seul sur sa ligne n'est jamais recopié.
        String mistral = "Ab3dEf6hIj9lMn2pQr5tUv8xYz1BcDeF";
        expect("32 car. alphanumériques à majuscule initiale : rien", mistral.length() == 32
                && PyLine.describe(mistral).equals("py: ligne (32 car.)"));
        String aiza = "AIza" + "Sy0123456789abcdefghijklmnopqrstuvw";
        expect("« AIza » + 35 car. : rien", aiza.length() == 39 && PyLine.describe(aiza).equals("py: ligne (39 car.)"));
        expect("jeton court suivi de « : » : rien", PyLine.describe(mistral + ": x").equals("py: ligne (35 car.)")
                && !PyLine.describe(mistral + ": x").contains(mistral));
        expect("jeton court qualifié (a.Jeton) : rien", PyLine.describe("a." + mistral).equals("py: ligne (34 car.)"));
        expect("nom avec chiffre, même suffixe Error : rien", PyLine.describe("Err0rError2: x").equals("py: ligne (14 car.)"));
        expect("suffixes admis : Exception, Warning, Exit, Interrupt", PyLine.describe("SystemExit").endsWith(" SystemExit")
                && PyLine.describe("KeyboardInterrupt").endsWith(" KeyboardInterrupt")
                && PyLine.describe("DeprecationWarning: x").endsWith(" DeprecationWarning")
                && PyLine.describe("a.b.MyException").endsWith(" MyException"));
        expect("mot à majuscule sans suffixe de classe : rien", PyLine.describe("Traceback").equals("py: ligne (9 car.)")
                && PyLine.describe("Done: ok").equals("py: ligne (8 car.)"));
        expect("« Error » seul (suffixe nu) : accepté", PyLine.describe("Error: x").endsWith(" Error"));
        expect("nom trop long : rien", PyLine.describe("A".repeat(41)).equals("py: ligne (41 car.)"));
        expect("espace avant le nom : rien", PyLine.describe(" ValueError: x").equals("py: ligne (14 car.)"));
        expect("chiffre en tête : rien", PyLine.describe("1Error: x").equals("py: ligne (9 car.)"));
        expect("souligné en tête du dernier segment : rien", PyLine.describe("_PrivateError: x").equals("py: ligne (16 car.)"));
        expect("point final : segment vide, rien", PyLine.describe("a.B.: x").equals("py: ligne (7 car.)"));
        System.out.println(failures == 0 ? "PyLineCheck OK" : "PyLineCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
