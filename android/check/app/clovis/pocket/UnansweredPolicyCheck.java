package app.clovis.pocket;

/** Banc PC de {@link UnansweredPolicy} (1.48, L9) : une notification silencieuse par entrée en sourdine. */
public final class UnansweredPolicyCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        expect("seuil : 2 questions", UnansweredPolicy.THRESHOLD == 2);
        expect("entrée en sourdine avec des dossiers : notifier", UnansweredPolicy.shouldNotify(false, true, 3));
        expect("sourdine déjà signalée : une seule fois", !UnansweredPolicy.shouldNotify(true, true, 3));
        expect("pas en sourdine : rien", !UnansweredPolicy.shouldNotify(false, false, 3));
        expect("aucun dossier en attente : rien", !UnansweredPolicy.shouldNotify(false, true, 0));
        expect("texte au pluriel", UnansweredPolicy.text(3).equals("3 messages en attente"));
        expect("texte au singulier", UnansweredPolicy.text(1).equals("1 message en attente"));
        expect("texte borné par le bas", UnansweredPolicy.text(0).equals("1 message en attente"));
        System.out.println(failures == 0 ? "UnansweredPolicyCheck OK (" + cases + " cas)"
                : "UnansweredPolicyCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
