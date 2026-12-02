package app.clovis.pocket;

import app.clovis.pocket.CommandGate.Verdict;

/** Banc de {@link VoiceCheck} et du verdict « reconnu » de {@link CommandGate} (1.51). java pur. */
public final class VoiceCheckCheck {
    private static int fail;

    private static void expect(String name, boolean ok) {
        if (!ok) {
            fail++;
            System.out.println("ECHEC " + name);
        }
    }

    public static void main(String[] args) {
        expect("VERIFIED -> accepte", "accepte".equals(VoiceCheck.of(Verdict.VERIFIED)));
        expect("ACCEPT par défaut -> eteint (jamais accepte)", "eteint".equals(VoiceCheck.of(Verdict.ACCEPT)));
        expect("BYPASS (écran) -> eteint", "eteint".equals(VoiceCheck.of(Verdict.BYPASS)));
        expect("REJECT -> refuse", "refuse".equals(VoiceCheck.of(Verdict.REJECT)));
        expect("null -> eteint", "eteint".equals(VoiceCheck.of(null)));
        expect("clean : valeurs connues gardées", "accepte".equals(VoiceCheck.clean("accepte"))
                && "refuse".equals(VoiceCheck.clean("refuse")) && "eteint".equals(VoiceCheck.clean("eteint")));
        expect("clean : inconnu, vide, null, casse -> eteint", "eteint".equals(VoiceCheck.clean("ACCEPTE"))
                && "eteint".equals(VoiceCheck.clean("")) && "eteint".equals(VoiceCheck.clean(null))
                && "eteint".equals(VoiceCheck.clean("oui")));
        // Sans crochet installé, le contrôle éteint rend ACCEPT, jamais VERIFIED : la commande ne peut pas être attestée.
        short[] pcm = new short[16000];
        expect("sans crochet : ACCEPT, donc eteint", "eteint".equals(VoiceCheck.of(CommandGate.run(pcm, pcm, false))));
        CommandGate.install((w, c, u) -> Verdict.VERIFIED);
        expect("crochet VERIFIED : passe et accepte", CommandGate.passes(CommandGate.run(pcm, pcm, false))
                && "accepte".equals(VoiceCheck.of(CommandGate.run(pcm, pcm, false))));
        CommandGate.install((w, c, u) -> { throw new IllegalStateException("panne"); });
        expect("crochet en panne : ACCEPT par défaut, donc eteint", "eteint".equals(VoiceCheck.of(CommandGate.run(pcm, pcm, false))));
        CommandGate.install((w, c, u) -> Verdict.REJECT);
        expect("crochet REJECT : refuse, ne passe pas", !CommandGate.passes(CommandGate.run(pcm, pcm, false)));
        CommandGate.install(null);
        System.out.println(fail == 0 ? "VoiceCheckCheck : tout est bon" : "VoiceCheckCheck : " + fail + " échec(s)");
        if (fail != 0) {
            System.exit(1);
        }
    }
}
