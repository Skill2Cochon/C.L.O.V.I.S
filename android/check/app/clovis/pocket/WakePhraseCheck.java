package app.clovis.pocket;

/** Vérification autonome de WakePhrase (lancée par build.sh avec java ; code de sortie 1 si échec). */
public final class WakePhraseCheck {
    private static int failures;
    private static int total;

    private WakePhraseCheck() {
    }

    private static void expect(String transcript, String expected) {
        total++;
        String actual = WakePhrase.match(transcript);
        boolean same = expected == null ? actual == null : expected.equals(actual);
        if (!same) {
            failures++;
            System.out.println("ECHEC : [" + transcript + "] attendu=[" + expected + "] obtenu=[" + actual + "]");
        }
    }

    /** Commande finale (1.15) : après le nom s'il est trouvé, sinon tout le texte, sans « hey / hé / eh » en tête. */
    private static void expectCommand(String transcript, String expected) {
        total++;
        String actual = WakePhrase.commandOf(transcript);
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("ECHEC commande : [" + transcript + "] attendu=[" + expected + "] obtenu=[" + actual + "]");
        }
    }

    private static void expectNamed(String transcript, String name, String expected) {
        total++;
        String actual = WakePhrase.commandOf(transcript, name);
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("ECHEC nom [" + name + "] : [" + transcript + "] attendu=[" + expected + "] obtenu=[" + actual + "]");
        }
    }

    private static void expectStop(String command, boolean expected) {
        total++;
        if (WakePhrase.isStopCommand(command) != expected) {
            failures++;
            System.out.println("ECHEC stop : [" + command + "] attendu=" + expected);
        }
    }

    public static void main(String[] args) {
        expect("Jarvis", "");
        expect("Hey Jarvis", "");
        expect("OK Jarvis ouvre WhatsApp", "ouvre WhatsApp");
        expect("Bonjour Jarvis", "");
        expect("okay Jarvis, quelle heure est-il ?", "quelle heure est-il");
        expect("Salut Jarvis lis mes messages", "lis mes messages");
        expect("Dis moi Jarvis ouvre YouTube", "ouvre YouTube");
        expect("Dis Jarvis stop", "stop");
        expect("J'arvis ouvre la caméra", "ouvre la caméra");
        expect("Jervis allume la lumière", "allume la lumière");
        expect("Hé Jarvis", "");
        expect("Djarvis appelle maman", "appelle maman");
        expect("jarvisse, stop", "stop");
        expect("JARVIS !", "");
        expect("charvis, stop", "stop");
        expect("j'arrive", null);
        expect("bonjour tout le monde", null);
        expect("tu as vu Jarvis hier", "hier");
        expect("la télé parle fort Jarvis quelle heure est-il", "quelle heure est-il");
        expect("OK Jarvys ouvre la caméra", "ouvre la caméra");
        expect("sur le parvis de la gare", null);
        expect("jadis il faisait beau", null);
        expect("hey", null);
        expect("ok google", null);
        expect("dis moi quelle heure il est", null);
        expect("jarvisation", null);
        expect("", null);
        expect(null, null);
        expectStop("Arrête", true);
        expectStop("tais-toi", true);
        expectStop("ouvre la caméra", false);
        expectCommand("Hey Jarvis, stop", "stop");
        expectCommand("Hey Jarvis, parle", "parle");
        expectCommand("Hé Jarvis, quelle heure est-il ?", "quelle heure est-il");
        expectCommand("Jarvis, parle", "parle");
        expectCommand("hey stop", "stop");
        expectCommand("Hé, parle", "parle");
        expectCommand("eh ! stop", "stop");
        expectCommand("Jarvis hey hey ouvre la caméra", "ouvre la caméra");
        expectCommand("et stop", "et stop");
        expectCommand("Eh bien quelle heure est-il", "bien quelle heure est-il");
        expectCommand("ouvre WhatsApp", "ouvre WhatsApp");
        expectCommand("Hey", "");
        expectCommand("", "");
        expectCommand(null, "");
        expectStop(WakePhrase.commandOf("Hey Jarvis, stop"), true);
        expectStop(WakePhrase.commandOf("hé stop"), true);
        // Lot 4, A2 : nom libre (ajouts ; les cas ci-dessus sont ceux de la 1.24, inchangés).
        expectNamed("Hey Hector, ouvre la caméra", "Hector", "ouvre la caméra");
        expectNamed("hector stop", "Hector", "stop");
        expectNamed("Jarvis ouvre la caméra", "Hector", "Jarvis ouvre la caméra");
        expectNamed("Jarvis ouvre la caméra", "Jarvis", "ouvre la caméra");
        expectNamed("Hé Pégase, quelle heure est-il ?", "Pégase", "quelle heure est-il");
        expectNamed("mona lisa lis mes messages", "Mona Lisa", "lis mes messages");
        if (failures > 0) {
            System.out.println("WakePhraseCheck : " + failures + " échec(s) sur " + total);
            System.exit(1);
        }
        System.out.println("WakePhraseCheck : " + total + "/" + total + " OK");
    }
}
