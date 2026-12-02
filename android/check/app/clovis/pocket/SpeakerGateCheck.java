package app.clovis.pocket;

import java.util.ArrayList;
import java.util.List;

import app.clovis.pocket.CommandGate.Verdict;

/** Banc PC de {@link SpeakerGate} (1.48, §L8) : réglage, segment, seuil, écran, indisponibilité, journal sans audio. */
public final class SpeakerGateCheck {
    private static int failures;
    private static int cases;

    /** Embedding = l'axe 0 si le premier échantillon vaut 1 (la voix de l'utilisateur), sinon l'axe 1 (un autre). */
    static final class Fake implements SpeakerEmbedder {
        int calls;
        int lastLength;
        boolean fail;
        final List<Integer> lengths = new ArrayList<>();

        @Override
        public float[] embed(short[] pcm) {
            calls++;
            lastLength = pcm.length;
            lengths.add(pcm.length);
            if (fail) {
                return null;
            }
            float[] v = new float[4];
            v[pcm[0] == 1 ? 0 : 1] = 1;
            return v;
        }
    }

    static short[] pcm(int ms, int voice) {
        short[] p = new short[ms * 16];
        java.util.Arrays.fill(p, (short) voice);
        return p;
    }

    public static void main(String[] args) {
        SpeakerPrint print = new SpeakerPrint(new float[] {1, 0, 0, 0}, 8, 0.5, 0.6, 1L);
        boolean[] on = {false};
        SpeakerPrint[] stored = {print};
        Fake fake = new Fake();
        List<String> log = new ArrayList<>();
        SpeakerGate gate = new SpeakerGate(() -> on[0], () -> stored[0], fake, log::add);

        expect("réglage éteint : ACCEPT sans calcul", gate.check(null, pcm(3000, 2), false) == Verdict.ACCEPT && fake.calls == 0);
        on[0] = true;
        stored[0] = null;
        expect("contrôle allumé, empreinte illisible : REJECT sans calcul", gate.check(null, pcm(3000, 2), false) == Verdict.REJECT && fake.calls == 0);
        expect("empreinte illisible, son court : REJECT aussi", gate.check(null, pcm(300, 2), false) == Verdict.REJECT);
        expect("empreinte illisible, écran déverrouillé devant : BYPASS", gate.check(null, pcm(3000, 2), true) == Verdict.BYPASS);
        expect("journal : empreinte à réapprendre", log.get(log.size() - 1).startsWith("locuteur : empreinte à réapprendre"));
        stored[0] = print;
        expect("sa voix, 3 s : VERIFIED (reconnue, distinct de l'ACCEPT par défaut)", gate.check(null, pcm(3000, 1), false) == Verdict.VERIFIED);
        expect("journal : segment commande 3000 ms accepte", log.get(log.size() - 1)
                .equals("locuteur : score 1,00 (seuil 0,50), segment commande 3000 ms, verdict accepte"));
        expect("autre voix, 3 s : REJECT", gate.check(null, pcm(3000, 2), false) == Verdict.REJECT);
        expect("journal : refuse", log.get(log.size() - 1).endsWith("verdict refuse"));
        expect("autre voix, écran déverrouillé devant : BYPASS", gate.check(null, pcm(3000, 2), true) == Verdict.BYPASS);
        expect("journal : ecran", log.get(log.size() - 1).endsWith("verdict ecran"));

        int n0 = fake.lengths.size();
        gate.check(pcm(1000, 2), pcm(1000, 2), false);
        expect("commande courte : mot d'éveil + commande réunis (32000 échantillons), puis la commande seule (16000)",
                fake.lengths.size() == n0 + 2 && fake.lengths.get(n0) == 32000 && fake.lengths.get(n0 + 1) == 16000);
        expect("journal : segment reunion", log.get(log.size() - 1).contains("segment reunion 2000 ms"));
        gate.check(null, pcm(1000, 2), false);
        expect("commande courte sans mot d'éveil : la commande seule", fake.lastLength == 16000);
        gate.check(pcm(1000, 2), pcm(2000, 2), false);
        expect("commande de 2 s : la commande seule", fake.lastLength == 32000 && log.get(log.size() - 1).contains("segment commande"));

        int before = fake.calls;
        expect("moins de 0,4 s : ACCEPT sans calcul", gate.check(null, pcm(300, 2), false) == Verdict.ACCEPT && fake.calls == before);
        expect("audio nul : ACCEPT sans calcul", gate.check(null, null, false) == Verdict.ACCEPT && fake.calls == before);
        fake.fail = true;
        expect("calcul impossible : ACCEPT, journal", gate.check(null, pcm(3000, 2), false) == Verdict.ACCEPT
                && log.get(log.size() - 1).contains("indisponible"));
        fake.fail = false;
        stored[0] = new SpeakerPrint(new float[] {1, 0}, 8, 0.5, 0.6, 1L);
        expect("dimension différente : ACCEPT (indisponible)", gate.check(null, pcm(3000, 1), false) == Verdict.ACCEPT);
        stored[0] = print;

        // Défaut relevé (relecture 1.48) : le mot d'éveil du bon locuteur ne couvre pas la commande courte d'un tiers.
        Verdict mixed = gate.check(pcm(1500, 1), pcm(900, 2), false);
        expect("mot d'éveil du bon locuteur + commande d'une autre voix (0,9 s) : REJECT", mixed == Verdict.REJECT);
        expect("journal : le score de la commande seule est dit", log.get(log.size() - 1).contains("commande seule 0,00"));
        expect("même cas, écran déverrouillé devant : BYPASS", gate.check(pcm(1500, 1), pcm(900, 2), true) == Verdict.BYPASS);
        expect("mot d'éveil et commande de la même voix : VERIFIED", gate.check(pcm(1500, 1), pcm(900, 1), false) == Verdict.VERIFIED);
        int callsBefore = fake.calls;
        gate.check(null, pcm(900, 1), false);
        expect("sans mot d'éveil : un seul calcul (pas de commande seule en double)", fake.calls == callsBefore + 1);

        // Compteur des commandes acceptées sans contrôle : nombres seulement.
        int unchecked = gate.acceptedUnchecked();
        gate.check(null, pcm(300, 2), false);
        fake.fail = true;
        gate.check(null, pcm(3000, 2), false);
        fake.fail = false;
        expect("compteur : trop court + panne = 2 de plus", gate.acceptedUnchecked() == unchecked + 2);
        expect("compteur dit dans le journal", log.get(log.size() - 1).contains("sans contrôle n° " + (unchecked + 2)));

        boolean clean = true;
        for (String line : log) {
            clean &= line.startsWith("locuteur : ") && !line.contains("[") && !line.contains("{");
        }
        expect("journal : nombres et mots fixes seulement", clean);

        CommandGate.install(gate);
        expect("branché sur le crochet : REJECT", CommandGate.run(null, pcm(3000, 2), false) == Verdict.REJECT
                && !CommandGate.passes(CommandGate.run(null, pcm(3000, 2), false)));
        expect("branché : sa voix passe", CommandGate.passes(CommandGate.run(null, pcm(3000, 1), false)));
        CommandGate.install(null);

        System.out.println(failures == 0 ? "SpeakerGateCheck OK (" + cases + " cas)"
                : "SpeakerGateCheck : " + failures + " échec(s)");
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
