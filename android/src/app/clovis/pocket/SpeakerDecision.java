package app.clovis.pocket;

import java.util.List;
import java.util.Locale;

/**
 * Décision PURE de la vérification du locuteur (1.48, contrat §L8) : cosinus, empreinte moyenne, seuil, choix du segment
 * (commande seule ou mot d'éveil + commande), verdict et ligne de journal. Aucun audio, aucun Android. Le seuil vient de
 * l'apprentissage : {@code clamp(intra_min − 0,10 ; 0,45 ; 0,55)} (1.80 : bornes mesurées avec le
 * modèle normalisé, notes internes ; avant : 0,35 à 0,60, réglées sur un extracteur faussé).
 */
final class SpeakerDecision {
    static final int PHRASES = 8;
    static final double THRESHOLD_MIN = 0.45;
    static final double THRESHOLD_MAX = 0.55;
    static final double THRESHOLD_MARGIN = 0.10;
    /** Commande d'au moins 2 s : contrôle sur la commande seule ; sinon mot d'éveil + commande réunis. */
    static final long COMMAND_MIN_MS = 2000;
    /** Sous 0,4 s de son il n'y a rien à juger : la commande passe (journal « trop court »). */
    static final long JUDGE_MIN_MS = 400;
    static final int SAMPLE_RATE = 16000;
    /**
     * 1.80 : 0,10 (avant 0,15), mesuré sur 65 voix lues, commandes de 0,5 à 2 s : au plus 2,1 % de tiers acceptés.
     * Réunion « mot d'éveil + commande » : la commande SEULE doit aussi approcher le seuil (au plus cette marge en
     * dessous), sinon le mot d'éveil du bon locuteur couvrirait la voix d'un tiers qui enchaîne une commande courte.
     */
    static final double REUNION_COMMAND_MARGIN = 0.10;

    enum Segment {
        COMMANDE("commande"), REUNION("reunion");

        final String label;

        Segment(String label) {
            this.label = label;
        }
    }

    enum Outcome {
        ACCEPTE("accepte", CommandGate.Verdict.VERIFIED), REFUSE("refuse", CommandGate.Verdict.REJECT),
        ECRAN("ecran", CommandGate.Verdict.BYPASS);

        final String label;
        final CommandGate.Verdict verdict;

        Outcome(String label, CommandGate.Verdict verdict) {
            this.label = label;
            this.verdict = verdict;
        }
    }

    private SpeakerDecision() {
    }

    static long ms(int samples) {
        return samples * 1000L / SAMPLE_RATE;
    }

    /** Commande de 2 s et plus : segment commande ; sinon réunion. {@code commandSamples} = longueur de la commande. */
    static Segment segment(int commandSamples) {
        return ms(commandSamples) >= COMMAND_MIN_MS ? Segment.COMMANDE : Segment.REUNION;
    }

    /** Cosinus ; −1 si les tailles diffèrent, si un vecteur est nul ou non fini (donc jamais un accord par erreur). */
    static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return -1;
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        double d = Math.sqrt(na) * Math.sqrt(nb);
        double c = dot / d;
        return d > 0 && !Double.isNaN(c) && !Double.isInfinite(c) ? c : -1;
    }

    /** Moyenne des vecteurs normalisés (norme 1) ; null si la liste est vide, les tailles diffèrent ou un vecteur est nul. */
    static float[] mean(List<float[]> embeddings) {
        if (embeddings == null || embeddings.isEmpty()) {
            return null;
        }
        int dim = embeddings.get(0).length;
        double[] sum = new double[dim];
        for (float[] e : embeddings) {
            if (e == null || e.length != dim || dim == 0) {
                return null;
            }
            double n = 0;
            for (float v : e) {
                n += (double) v * v;
            }
            n = Math.sqrt(n);
            if (!(n > 0) || Double.isInfinite(n)) {
                return null;
            }
            for (int i = 0; i < dim; i++) {
                sum[i] += e[i] / n;
            }
        }
        float[] out = new float[dim];
        for (int i = 0; i < dim; i++) {
            out[i] = (float) (sum[i] / embeddings.size());
        }
        return out;
    }

    /**
     * Plus petit cosinus entre une phrase et la moyenne des AUTRES (une phrase laissée de côté à chaque fois). Rend −1
     * s'il y a moins de 2 phrases ou si un calcul est impossible.
     */
    static double intraMin(List<float[]> embeddings) {
        if (embeddings == null || embeddings.size() < 2) {
            return -1;
        }
        double min = Double.POSITIVE_INFINITY;
        for (int i = 0; i < embeddings.size(); i++) {
            java.util.ArrayList<float[]> others = new java.util.ArrayList<>(embeddings);
            others.remove(i);
            float[] m = mean(others);
            double c = m == null ? -1 : cosine(embeddings.get(i), m);
            min = Math.min(min, c);
        }
        return min;
    }

    /** {@code clamp(intra_min − 0,10 ; 0,45 ; 0,55)}. */
    static double thresholdFor(double intraMin) {
        double t = intraMin - THRESHOLD_MARGIN;
        if (Double.isNaN(t)) {
            return THRESHOLD_MAX;
        }
        return Math.max(THRESHOLD_MIN, Math.min(THRESHOLD_MAX, t));
    }

    /** Accepté si le cosinus atteint le seuil ; sinon refusé, sauf téléphone déverrouillé ET app devant (bouton micro). */
    static Outcome decide(double score, double threshold, boolean unlockedForeground) {
        if (score >= threshold) {
            return Outcome.ACCEPTE;
        }
        return unlockedForeground ? Outcome.ECRAN : Outcome.REFUSE;
    }

    /**
     * Segment réunion : la réunion doit passer le seuil ET, quand la commande seule a pu être mesurée
     * ({@code commandScore} non NaN), atteindre {@code seuil − REUNION_COMMAND_MARGIN}. NaN = non mesurée (trop courte,
     * calcul impossible) : seule la réunion juge.
     */
    static Outcome decideReunion(double joinedScore, double commandScore, double threshold, boolean unlockedForeground) {
        boolean commandOk = Double.isNaN(commandScore) || commandScore >= threshold - REUNION_COMMAND_MARGIN;
        if (joinedScore >= threshold && commandOk) {
            return Outcome.ACCEPTE;
        }
        return unlockedForeground ? Outcome.ECRAN : Outcome.REFUSE;
    }

    // Classes du « oui » vocal d'une carte (champ voice_verdict du corps du verdict) ; seule « accepte » porte une preuve.
    static final String VOICE_ACCEPTED = "accepte";
    static final String VOICE_SHORT = "court";
    static final String VOICE_REFUSED = "refuse";
    static final String VOICE_UNAVAILABLE = "indisponible";

    /**
     * Classe d'un « oui » à une carte (pure). {@code available} : empreinte apprise ET modèle présent (le réglage
     * speaker_check n'y compte pas). {@code ouiMs} : durée du « oui » SEUL (le mot d'éveil ne couvre jamais un « oui »
     * court). Non disponible ou calcul impossible (score NaN) : indisponible ; trop court : court ; au seuil : accepte.
     */
    static String verdictClass(boolean available, long ouiMs, double ouiScore, double threshold) {
        if (!available) {
            return VOICE_UNAVAILABLE;
        }
        if (ouiMs < JUDGE_MIN_MS) {
            return VOICE_SHORT;
        }
        if (Double.isNaN(ouiScore) || Double.isNaN(threshold)) {
            return VOICE_UNAVAILABLE;
        }
        return ouiScore >= threshold ? VOICE_ACCEPTED : VOICE_REFUSED;
    }

    /** Même classe quand le jugement vient de la porte {@link CommandGate} : seul VERIFIED accepte, REJECT refuse, le reste n'a pas été jugé. */
    static String verdictClass(boolean available, long ouiMs, CommandGate.Verdict gate) {
        double score = gate == CommandGate.Verdict.VERIFIED ? 1 : gate == CommandGate.Verdict.REJECT ? -1 : Double.NaN;
        return verdictClass(available, ouiMs, score, 0);
    }

    /** Deux décimales, virgule : « 0,62 ». */
    static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v).replace('.', ',');
    }

    /** Ligne du journal (contrat §Journal) : score, seuil, segment, durée, verdict. Jamais d'audio ni de texte. */
    static String logLine(double score, double threshold, Segment segment, long segmentMs, Outcome outcome) {
        return "locuteur : score " + fmt(score) + " (seuil " + fmt(threshold) + "), segment " + segment.label + " "
                + segmentMs + " ms, verdict " + outcome.label;
    }

    /** Ligne du segment réunion : la ligne ordinaire, plus le score de la commande seule quand il a été mesuré. */
    static String logLineReunion(double score, double commandScore, double threshold, long segmentMs, Outcome outcome) {
        String base = logLine(score, threshold, Segment.REUNION, segmentMs, outcome);
        return Double.isNaN(commandScore) ? base : base + ", commande seule " + fmt(commandScore);
    }

    /** Concatène (mot d'éveil, commande) ; l'un ou l'autre peut être null. */
    static short[] join(short[] wake, short[] command) {
        int a = wake == null ? 0 : wake.length;
        int b = command == null ? 0 : command.length;
        short[] out = new short[a + b];
        if (a > 0) {
            System.arraycopy(wake, 0, out, 0, a);
        }
        if (b > 0) {
            System.arraycopy(command, 0, out, a, b);
        }
        return out;
    }

    static float[] toFloat(short[] pcm) {
        float[] out = new float[pcm.length];
        for (int i = 0; i < pcm.length; i++) {
            out[i] = pcm[i] / 32768f;
        }
        return out;
    }
}
