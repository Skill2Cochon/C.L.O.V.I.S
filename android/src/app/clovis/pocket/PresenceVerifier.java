package app.clovis.pocket;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Étage 2 du mot « parle » (copilote) : reconnaissance Vosk à grammaire fermée (« parle », « jarvis », leurres, [unk]) sur
 * l'audio tamponné, calquée sur {@link WakeVerifier}. Partage le {@code Model} de {@link CommandTranscriber}. La décision
 * est dans {@link PresenceDecision}. Non thread-safe : fil de veille seul ; à fermer avant le modèle.
 */
final class PresenceVerifier implements AutoCloseable {
    private static final int BLOCK_SAMPLES = 1280;

    /** Mots reconnus et confiances, dans l'ordre. Jamais journalisé tel quel (voir {@link #describe}). */
    static final class Outcome {
        final List<String> words;
        final List<Double> confidences;
        /** Début de chaque mot en secondes depuis le début de l'audio vérifié (NaN : inconnu) ; vide si non relevé. */
        final List<Double> starts;
        /** Nom d'assistant de la vérification (« Jarvis » par défaut) : sert seulement à la classe du journal. */
        final WakeName name;
        /** 1.56 : gain de la mise à niveau appliquée à l'audio donné à Vosk (1,0 : aucune). */
        final double gain;

        Outcome(List<String> words, List<Double> confidences) {
            this(words, confidences, WakeName.DEFAULT);
        }

        Outcome(List<String> words, List<Double> confidences, WakeName name) {
            this(words, confidences, name, new ArrayList<Double>());
        }

        Outcome(List<String> words, List<Double> confidences, WakeName name, List<Double> starts) {
            this(words, confidences, name, starts, 1.0);
        }

        Outcome(List<String> words, List<Double> confidences, WakeName name, List<Double> starts, double gain) {
            this.gain = gain;
            this.words = Collections.unmodifiableList(new ArrayList<>(words));
            this.confidences = Collections.unmodifiableList(new ArrayList<>(confidences));
            this.starts = Collections.unmodifiableList(new ArrayList<>(starts));
            this.name = name == null ? WakeName.DEFAULT : name;
        }

        /** Début (secondes) du premier mot « parle » ; NaN s'il est absent ou non horodaté. */
        double parleStart() {
            for (int i = 0; i < words.size() && i < starts.size(); i++) {
                if (PresenceDecision.WORD.equals(words.get(i))) {
                    return starts.get(i) == null ? Double.NaN : starts.get(i);
                }
            }
            return Double.NaN;
        }

        /** Confiance du mot « parle » (la plus haute), 0 s'il est absent. */
        double parleConfidence() {
            double best = 0;
            for (int i = 0; i < words.size() && i < confidences.size(); i++) {
                Double c = confidences.get(i);
                if (PresenceDecision.WORD.equals(words.get(i)) && c != null && !c.isNaN()) {
                    best = Math.max(best, c);
                }
            }
            return best;
        }

        /** Classe des autres mots pour le journal : « leurre n° K », « jarvis », « inconnu » ou « rien » ; jamais le mot. */
        String describe() {
            List<String> decoys = PresenceDecision.decoys();
            String out = "";
            for (String word : words) {
                if (PresenceDecision.WORD.equals(word)) {
                    continue;
                }
                String label;
                if (name.isDefault && WakeDecision.WAKE_WORD.equals(word)) {
                    label = "jarvis";
                } else if (!name.isDefault && name.isNameWord(word)) {
                    label = "nom";
                } else if (decoys.contains(word)) {
                    label = "leurre n° " + (decoys.indexOf(word) + 1);
                } else {
                    label = "inconnu";
                }
                out = out.isEmpty() ? label : out + " + " + label;
            }
            return String.format(Locale.ROOT, "%d mot(s), autre : %s", words.size(), out.isEmpty() ? "rien" : out);
        }
    }

    private final Model model;
    private final String grammarJson;
    private final WakeName name;

    PresenceVerifier(Model model) throws IOException {
        this(model, PresenceDecision.grammarJson());
    }

    /** Nom d'assistant (lot 4, A2) : « <nom>, parle » ; « Jarvis » ou null : la 1.24 à l'identique. */
    PresenceVerifier(Model model, WakeName name) throws IOException {
        this(model, name, PresenceDecision.grammarJson(name));
    }

    /** Variante pour le banc PC : grammaire sans les mots que le modèle ne connaît pas. */
    PresenceVerifier(Model model, String grammarJson) throws IOException {
        this(model, WakeName.DEFAULT, grammarJson);
    }

    PresenceVerifier(Model model, WakeName name, String grammarJson) throws IOException {
        this.name = name == null ? WakeName.DEFAULT : name;
        this.model = model;
        this.grammarJson = grammarJson;
        // Sonde : Vosk refuse-t-il la grammaire ? (la fenêtre « parle » reste alors éteinte, chemin A seul.)
        newRecognizer().close();
    }

    /**
     * Reconnaisseur neuf à chaque vérification : Vosk ne remet pas ses horodatages à zéro au {@code reset()}, le début d'un
     * mot cumulerait la durée de tout l'audio déjà passé (comme {@link WakeVerifier#recognize}).
     */
    private Recognizer newRecognizer() throws IOException {
        Recognizer fresh = new Recognizer(model, CommandTranscriber.SAMPLE_RATE, grammarJson);
        fresh.setWords(true);
        return fresh;
    }

    WakeName name() {
        return name;
    }

    Outcome verify(short[] audio) {
        return verify(audio, 0);
    }

    /** 1.57 (D4) : le gain est mesuré à partir de {@code liftFrom} (fin du bip), appliqué à tout le tampon. */
    Outcome verify(short[] audio, int liftFrom) {
        List<String> words = new ArrayList<>();
        List<Double> confidences = new ArrayList<>();
        List<Double> starts = new ArrayList<>();
        LevelLift.Result lift = LevelLift.apply(audio, liftFrom); // 1.56 : copie mise à niveau pour Vosk, l'original reste intact
        try (Recognizer recognizer = newRecognizer()) {
            for (int from = 0; from < lift.audio.length; from += BLOCK_SAMPLES) {
                int count = Math.min(BLOCK_SAMPLES, lift.audio.length - from);
                short[] block = new short[count];
                System.arraycopy(lift.audio, from, block, 0, count);
                if (recognizer.acceptWaveForm(block, count)) {
                    CommandTranscriber.wordConfidences(recognizer.getResult(), words, confidences, starts);
                }
            }
            CommandTranscriber.wordConfidences(recognizer.getFinalResult(), words, confidences, starts);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            java.util.Arrays.fill(lift.audio, (short) 0); // 1.57 (D9) : la copie amplifiée de la parole ne reste pas dans le tas
        }
        return new Outcome(words, confidences, name, starts, lift.gain);
    }

    @Override
    public void close() {
        // Rien à fermer : le modèle est celui de CommandTranscriber, chaque reconnaisseur est fermé après sa vérification.
    }
}
