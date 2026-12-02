package app.clovis.pocket;

import java.util.ArrayList;
import java.util.List;

import app.clovis.pocket.SpeakerDecision.Outcome;
import app.clovis.pocket.SpeakerDecision.Segment;

/** Banc PC de {@link SpeakerDecision} (1.48, §L8) : cosinus, moyenne, seuil, segment, verdict, journal. */
public final class SpeakerDecisionCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        float[] a = {1, 0, 0};
        float[] b = {0, 1, 0};
        expect("cosinus identique = 1", Math.abs(SpeakerDecision.cosine(a, a) - 1) < 1e-9);
        expect("cosinus orthogonal = 0", Math.abs(SpeakerDecision.cosine(a, b)) < 1e-9);
        expect("cosinus opposé = -1", Math.abs(SpeakerDecision.cosine(a, new float[] {-1, 0, 0}) + 1) < 1e-9);
        expect("tailles différentes : -1", SpeakerDecision.cosine(a, new float[] {1, 0}) == -1);
        expect("vecteur nul : -1", SpeakerDecision.cosine(a, new float[] {0, 0, 0}) == -1);
        expect("null : -1", SpeakerDecision.cosine(null, a) == -1 && SpeakerDecision.cosine(a, null) == -1);
        expect("NaN : -1", SpeakerDecision.cosine(a, new float[] {Float.NaN, 0, 0}) == -1);
        expect("échelle sans effet", Math.abs(SpeakerDecision.cosine(a, new float[] {5, 0, 0}) - 1) < 1e-9);

        List<float[]> two = new ArrayList<>();
        two.add(new float[] {2, 0});
        two.add(new float[] {0, 5});
        float[] m = SpeakerDecision.mean(two);
        expect("moyenne de vecteurs normalisés", Math.abs(m[0] - 0.5f) < 1e-6 && Math.abs(m[1] - 0.5f) < 1e-6);
        expect("moyenne vide : null", SpeakerDecision.mean(new ArrayList<>()) == null);
        two.add(new float[] {1, 2, 3});
        expect("moyenne de tailles mêlées : null", SpeakerDecision.mean(two) == null);
        List<float[]> withZero = new ArrayList<>();
        withZero.add(new float[] {0, 0});
        expect("moyenne d'un vecteur nul : null", SpeakerDecision.mean(withZero) == null);

        List<float[]> close = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            close.add(new float[] {1, 0.1f * i, 0});
        }
        double intra = SpeakerDecision.intraMin(close);
        expect("intra_min proche de 1 pour des phrases proches", intra > 0.9 && intra <= 1.0);
        expect("intra_min : moins de 2 phrases = -1", SpeakerDecision.intraMin(close.subList(0, 1)) == -1);
        List<float[]> spread = new ArrayList<>(close);
        spread.set(3, new float[] {0, 1, 0});
        expect("une phrase éloignée baisse intra_min", SpeakerDecision.intraMin(spread) < intra - 0.3);

        expect("seuil = intra - 0,10", Math.abs(SpeakerDecision.thresholdFor(0.60) - 0.50) < 1e-9);
        expect("seuil borné en bas à 0,45", SpeakerDecision.thresholdFor(0.2) == 0.45);
        expect("seuil borné en haut à 0,55", SpeakerDecision.thresholdFor(0.95) == 0.55);
        expect("seuil -1 (calcul impossible) = 0,45", SpeakerDecision.thresholdFor(-1) == 0.45);
        expect("seuil NaN = 0,55 (le plus strict)", SpeakerDecision.thresholdFor(Double.NaN) == 0.55);

        expect("1999 ms : réunion", SpeakerDecision.segment(31984) == Segment.REUNION);
        expect("2000 ms : commande", SpeakerDecision.segment(32000) == Segment.COMMANDE);
        expect("0 échantillon : réunion", SpeakerDecision.segment(0) == Segment.REUNION);

        expect("score = seuil : accepté", SpeakerDecision.decide(0.5, 0.5, false) == Outcome.ACCEPTE);
        expect("sous le seuil : refusé", SpeakerDecision.decide(0.49, 0.5, false) == Outcome.REFUSE);
        expect("sous le seuil, écran déverrouillé devant : écran", SpeakerDecision.decide(0.1, 0.5, true) == Outcome.ECRAN);
        expect("au-dessus avec écran : accepté", SpeakerDecision.decide(0.9, 0.5, true) == Outcome.ACCEPTE);
        expect("score -1 refusé", SpeakerDecision.decide(-1, 0.35, false) == Outcome.REFUSE);
        expect("verdicts du crochet", Outcome.ACCEPTE.verdict == CommandGate.Verdict.VERIFIED
                && Outcome.REFUSE.verdict == CommandGate.Verdict.REJECT && Outcome.ECRAN.verdict == CommandGate.Verdict.BYPASS);

        expect("journal du contrat", "locuteur : score 0,62 (seuil 0,50), segment commande 2300 ms, verdict accepte"
                .equals(SpeakerDecision.logLine(0.62, 0.5, Segment.COMMANDE, 2300, Outcome.ACCEPTE)));
        expect("journal réunion/refuse", "locuteur : score 0,31 (seuil 0,50), segment reunion 1500 ms, verdict refuse"
                .equals(SpeakerDecision.logLine(0.31, 0.5, Segment.REUNION, 1500, Outcome.REFUSE)));
        expect("journal : écran", SpeakerDecision.logLine(0.1, 0.5, Segment.COMMANDE, 2000, Outcome.ECRAN).endsWith("verdict ecran"));

        expect("réunion : les deux passent", SpeakerDecision.decideReunion(0.6, 0.5, 0.5, false) == Outcome.ACCEPTE);
        expect("réunion : commande seule trop basse, refus malgré une réunion bonne",
                SpeakerDecision.decideReunion(0.9, 0.2, 0.5, false) == Outcome.REFUSE);
        expect("réunion : commande seule trop basse, écran déverrouillé devant : écran",
                SpeakerDecision.decideReunion(0.9, 0.2, 0.5, true) == Outcome.ECRAN);
        expect("réunion : commande seule juste sous le seuil mais dans la marge : passe",
                SpeakerDecision.decideReunion(0.6, 0.5 - SpeakerDecision.REUNION_COMMAND_MARGIN, 0.5, false) == Outcome.ACCEPTE);
        expect("réunion : commande seule non mesurée (NaN) : la réunion seule juge",
                SpeakerDecision.decideReunion(0.6, Double.NaN, 0.5, false) == Outcome.ACCEPTE
                        && SpeakerDecision.decideReunion(0.3, Double.NaN, 0.5, false) == Outcome.REFUSE);
        expect("réunion : réunion trop basse, refus", SpeakerDecision.decideReunion(0.3, 0.9, 0.5, false) == Outcome.REFUSE);
        expect("journal réunion avec commande seule", SpeakerDecision.logLineReunion(0.9, 0.2, 0.5, 1500, Outcome.REFUSE)
                .equals("locuteur : score 0,90 (seuil 0,50), segment reunion 1500 ms, verdict refuse, commande seule 0,20"));
        expect("journal réunion sans commande seule", SpeakerDecision.logLineReunion(0.9, Double.NaN, 0.5, 1500, Outcome.ACCEPTE)
                .endsWith("verdict accepte"));

        // Classe du « oui » vocal (cahier sécurité § 4) : indisponible, court, accepte, refuse.
        expect("verdictClass : non disponible = indisponible", "indisponible".equals(SpeakerDecision.verdictClass(false, 2000, 0.9, 0.5)));
        expect("verdictClass : non disponible et court = indisponible", "indisponible".equals(SpeakerDecision.verdictClass(false, 100, 0.9, 0.5)));
        expect("verdictClass : oui seul trop court = court", "court".equals(SpeakerDecision.verdictClass(true, SpeakerDecision.JUDGE_MIN_MS - 1, 0.9, 0.5)));
        expect("verdictClass : oui juste assez long, score au seuil = accepte", "accepte".equals(SpeakerDecision.verdictClass(true, SpeakerDecision.JUDGE_MIN_MS, 0.5, 0.5)));
        expect("verdictClass : score sous le seuil = refuse", "refuse".equals(SpeakerDecision.verdictClass(true, 800, 0.49, 0.5)));
        expect("verdictClass : calcul impossible (NaN) = indisponible", "indisponible".equals(SpeakerDecision.verdictClass(true, 800, Double.NaN, 0.5)));
        expect("verdictClass : seul « accepte » donne une preuve", SpeakerDecision.verdictClass(true, 800, 0.9, 0.5).equals(SpeakerDecision.VOICE_ACCEPTED)
                && !SpeakerDecision.VOICE_SHORT.equals(SpeakerDecision.VOICE_ACCEPTED));
        expect("verdictClass du verdict de la porte : VERIFIED = accepte", "accepte".equals(SpeakerDecision.verdictClass(true, 800, CommandGate.Verdict.VERIFIED)));
        expect("verdictClass du verdict de la porte : REJECT = refuse", "refuse".equals(SpeakerDecision.verdictClass(true, 800, CommandGate.Verdict.REJECT)));
        expect("verdictClass du verdict de la porte : ACCEPT (non jugé) = indisponible, jamais accepte",
                "indisponible".equals(SpeakerDecision.verdictClass(true, 800, CommandGate.Verdict.ACCEPT))
                && "indisponible".equals(SpeakerDecision.verdictClass(true, 800, CommandGate.Verdict.BYPASS))
                && "indisponible".equals(SpeakerDecision.verdictClass(true, 800, (CommandGate.Verdict) null)));
        expect("verdictClass du verdict de la porte : court prime sur le verdict", "court".equals(SpeakerDecision.verdictClass(true, 100, CommandGate.Verdict.VERIFIED)));

        short[] w = {1, 2};
        short[] c = {3};
        expect("join", java.util.Arrays.equals(SpeakerDecision.join(w, c), new short[] {1, 2, 3})
                && SpeakerDecision.join(null, c).length == 1 && SpeakerDecision.join(null, null).length == 0);
        expect("toFloat", Math.abs(SpeakerDecision.toFloat(new short[] {16384})[0] - 0.5f) < 1e-6);
        expect("ms", SpeakerDecision.ms(16000) == 1000);

        System.out.println(failures == 0 ? "SpeakerDecisionCheck OK (" + cases + " cas)"
                : "SpeakerDecisionCheck : " + failures + " échec(s)");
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
