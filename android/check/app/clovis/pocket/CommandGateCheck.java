package app.clovis.pocket;

import app.clovis.pocket.CommandGate.Verdict;

/** Banc PC de {@link CommandGate} (1.48, §L8) : sans crochet tout passe ; crochet, refus, panne du crochet. */
public final class CommandGateCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        short[] pcm = new short[16];
        expect("sans crochet : ACCEPT", CommandGate.run(pcm, pcm, false) == Verdict.ACCEPT);
        CommandGate.install((w, c, u) -> u ? Verdict.BYPASS : Verdict.REJECT);
        expect("passage écran : bouton micro, app devant, déverrouillé", CommandGate.screenBypass(true, true, false));
        expect("passage écran : refusé pour mot d'éveil / écoute de suite / oui-non", !CommandGate.screenBypass(false, true, false));
        expect("passage écran : refusé si verrouillé ou app derrière", !CommandGate.screenBypass(true, true, true)
                && !CommandGate.screenBypass(true, false, false));
        expect("crochet : REJECT", CommandGate.run(pcm, pcm, false) == Verdict.REJECT);
        expect("crochet : BYPASS (écran déverrouillé)", CommandGate.run(pcm, pcm, true) == Verdict.BYPASS);
        expect("REJECT ne passe pas, les autres passent", !CommandGate.passes(Verdict.REJECT)
                && CommandGate.passes(Verdict.ACCEPT) && CommandGate.passes(Verdict.BYPASS));
        CommandGate.install((w, c, u) -> {
            throw new IllegalStateException("panne");
        });
        expect("crochet en panne : ACCEPT (jamais d'assistant fermé par une panne)", CommandGate.run(pcm, pcm, false)
                == Verdict.ACCEPT);
        expect("panne comptée (nombre seulement)", CommandGate.failedOpenCount() >= 1);
        CommandGate.install((w, c, u) -> null);
        expect("verdict nul : ACCEPT", CommandGate.run(pcm, pcm, false) == Verdict.ACCEPT);
        CommandGate.install(null);
        expect("crochet retiré : ACCEPT", CommandGate.run(pcm, pcm, false) == Verdict.ACCEPT);
        expect("phrase de refus", CommandGate.REFUSAL_PHRASE.equals("Je ne reconnais pas votre voix."));
        System.out.println(failures == 0 ? "CommandGateCheck OK (" + cases + " cas)"
                : "CommandGateCheck : " + failures + " échec(s)");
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
