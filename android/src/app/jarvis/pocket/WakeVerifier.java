package app.jarvis.pocket;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Étage 2 du mot d'éveil : reconnaissance Vosk à grammaire fermée sur l'audio tamponné après le déclenchement de l'étage
 * 1, selon le mode du réglage {@code wake_phrase} (voir {@link WakeDecision}). Partage le {@code Model} de
 * {@link CommandTranscriber}. Non thread-safe : fil de veille seul ; à fermer avant le modèle.
 * <p>
 * Mode nom (1.14) : un seul reconnaisseur, remis à zéro à chaque vérification. Mode hey : un reconnaisseur neuf par
 * vérification, car la règle lit le début des mots et Vosk cumule les temps d'une remise à zéro à l'autre (mesuré au
 * banc : 0,42 s, puis 2,42 s, puis 4,42 s pour le même audio) ; création ≈ 0,7 ms sur PC.
 */
final class WakeVerifier implements AutoCloseable {
    private static final int BLOCK_SAMPLES = 1280;
    private static final String KEY_WORD = "\"word\"";
    private static final String KEY_CONF = "\"conf\"";
    private static final String KEY_START = "\"start\"";
    private static final String KEY_END = "\"end\"";

    private final WakeDecision.Mode mode;
    private final WakeName name;
    /** Mode hey avec une empreinte « formule entière » (form = hey_name, 1.26) : règle {@link PhraseRule}. */
    private final boolean phrase;
    private final Model model;
    private final String grammarJson;
    /** Reconnaisseur réutilisé du mode nom ; null en mode hey. */
    private final Recognizer recognizer;

    /** Mode nom (1.14). */
    WakeVerifier(Model model) throws IOException {
        this(model, WakeDecision.Mode.NAME);
    }

    WakeVerifier(Model model, WakeDecision.Mode mode) throws IOException {
        this(model, mode, WakeDecision.grammarJson(mode));
    }

    /** Variante pour le banc PC (mode nom) : grammaire sans les mots que le modèle ne connaît pas. */
    WakeVerifier(Model model, String grammarJson) throws IOException {
        this(model, WakeDecision.Mode.NAME, grammarJson);
    }

    WakeVerifier(Model model, WakeDecision.Mode mode, String grammarJson) throws IOException {
        this(model, mode, WakeName.DEFAULT, grammarJson);
    }

    /** Nom d'assistant au réveil (lot 4, A2) ; {@link WakeName#DEFAULT} ou null : la 1.24 à l'identique. */
    WakeVerifier(Model model, WakeDecision.Mode mode, WakeName name) throws IOException {
        this(model, mode, name, WakeDecision.grammarJson(mode, name));
    }

    /** Variante du banc PC : nom donné, grammaire sans les mots inconnus du modèle. */
    WakeVerifier(Model model, WakeDecision.Mode mode, WakeName name, String grammarJson) throws IOException {
        this(model, mode, name, grammarJson, false);
    }

    /**
     * Règle choisie selon la forme de l'empreinte (1.26) : {@code phraseRule} vrai et mode hey = {@link PhraseRule}
     * (l'empreinte porte le « hey ») ; sinon la règle de la 1.25 à l'identique. En mode nom, {@code phraseRule} est
     * ignoré.
     */
    WakeVerifier(Model model, WakeDecision.Mode mode, WakeName name, boolean phraseRule) throws IOException {
        this(model, mode, name, WakeDecision.grammarJson(mode, name), phraseRule);
    }

    /** Variante du banc PC avec la règle choisie. */
    WakeVerifier(Model model, WakeDecision.Mode mode, WakeName name, String grammarJson, boolean phraseRule)
            throws IOException {
        this.mode = mode;
        this.name = name == null ? WakeName.DEFAULT : name;
        this.phrase = phraseRule && mode == WakeDecision.Mode.HEY;
        this.model = model;
        this.grammarJson = grammarJson;
        Recognizer first = newRecognizer();
        if (mode == WakeDecision.Mode.NAME) {
            first.setWords(true);
            recognizer = first;
        } else {
            // Grammaire éprouvée dès la construction : une erreur se voit au démarrage de la veille, pas au premier mot.
            first.close();
            recognizer = null;
        }
    }

    boolean phraseRule() {
        return phrase;
    }

    WakeDecision.Mode mode() {
        return mode;
    }

    WakeName name() {
        return name;
    }

    /** Règle appliquée, pour le journal : « nom », « hey » (1.25) ou « formule » (1.26). */
    String rule() {
        return mode == WakeDecision.Mode.NAME ? WakeDiag.RULE_NAME : phrase ? WakeDiag.RULE_PHRASE : WakeDiag.RULE_HEY;
    }

    /** Échantillons à vérifier (fin du tampon) : 1,6 s en mode nom, 2 s en mode hey. */
    int windowSamples() {
        return mode.verifySamples;
    }

    /** Confiance (0..1) du nom (« jarvis » par défaut) dans cet audio ; 0 s'il n'y est pas. */
    double verify(short[] audio) {
        return verifyDetailed(audio).wakeConfidence;
    }

    /** Résultat détaillé : décision, confiance de « jarvis » et détail sans contenu pour le journal. */
    static final class Outcome {
        final boolean accepted;
        final double wakeConfidence;
        final String other;
        /** Partie étage 2 de la ligne {@code diag2} : classes et nombres, toutes les conditions (voir {@link WakeDiag}). */
        final String diag;
        /** 1.43 : raison fermée du refus (null si accepté ; {@link WakeReject#other()} hors règle de formule). */
        final WakeReject reject;
        /** 1.43 : classe du 1er mot quand le nom manque (règle de formule) ; jamais le mot. */
        final WakeReject.FirstWord firstWord;
        /** 1.43 : confiance du nom pour la mesure (règle de formule : celle du rapport ; sinon {@link #wakeConfidence}). */
        final double nameConf;
        /** 1.43 : écart fin du nom / fin de la fenêtre vérifiée, centièmes de seconde ; -1 si non mesurable. */
        final int endGapCs;
        /** 1.51 : refus dont la seule cause est le « hey » absent (compteur refusHey). */
        final boolean heyRefused;
        /** 1.57 : voie du « hey » pour la collecte ({@link WakeScoreTally#pathOf}) ; « autre » hors règle de formule. */
        final String heyPath;
        /**
         * 1.81 : accepté ET tous les mots entendus sont l'appel ou le nom, nom en dernier ([unk] et leurres bloquent) : sert à
         * reconnaître « Hey Jarvis » redit dans un micro ouvert ({@link WakeRecall}). Faux hors règle mesurée.
         */
        final boolean nameOnly;

        Outcome(boolean accepted, double wakeConfidence, String other) {
            this(accepted, wakeConfidence, other, "");
        }

        Outcome(boolean accepted, double wakeConfidence, String other, String diag) {
            this(accepted, wakeConfidence, other, diag, accepted ? null : WakeReject.other(), WakeReject.FirstWord.INCONNU,
                    wakeConfidence, -1);
        }

        Outcome(boolean accepted, double wakeConfidence, String other, String diag, WakeReject reject,
                WakeReject.FirstWord firstWord, double nameConf, int endGapCs) {
            this(accepted, wakeConfidence, other, diag, reject, firstWord, nameConf, endGapCs, false);
        }

        Outcome(boolean accepted, double wakeConfidence, String other, String diag, WakeReject reject,
                WakeReject.FirstWord firstWord, double nameConf, int endGapCs, boolean heyRefused) {
            this(accepted, wakeConfidence, other, diag, reject, firstWord, nameConf, endGapCs, heyRefused,
                    WakeScoreTally.PATH_OTHER);
        }

        Outcome(boolean accepted, double wakeConfidence, String other, String diag, WakeReject reject,
                WakeReject.FirstWord firstWord, double nameConf, int endGapCs, boolean heyRefused, String heyPath) {
            this(accepted, wakeConfidence, other, diag, reject, firstWord, nameConf, endGapCs, heyRefused, heyPath, false);
        }

        Outcome(boolean accepted, double wakeConfidence, String other, String diag, WakeReject reject,
                WakeReject.FirstWord firstWord, double nameConf, int endGapCs, boolean heyRefused, String heyPath,
                boolean nameOnly) {
            this.nameOnly = accepted && nameOnly;
            this.heyPath = WakeScoreTally.PATHS.contains(heyPath) ? heyPath : WakeScoreTally.PATH_OTHER;
            this.heyRefused = heyRefused && !accepted;
            this.accepted = accepted;
            this.wakeConfidence = wakeConfidence;
            this.other = other;
            // Refus : classes sans numéro de leurre (voir WakeDiag.forLog).
            this.diag = WakeDiag.forLog(diag, accepted);
            this.reject = reject;
            this.firstWord = firstWord;
            this.nameConf = nameConf;
            this.endGapCs = endGapCs;
        }

        /** Verdict sans mesure de l'écart de fin (modes nom et hey sans formule) : écart -1, comme le constructeur à 4 arguments. */
        static Outcome unmeasured(boolean accepted, double confidence, String other, String diag, boolean nameOnly) {
            return new Outcome(accepted, confidence, other, diag, accepted ? null : WakeReject.other(),
                    WakeReject.FirstWord.INCONNU, confidence, -1, false, WakeScoreTally.PATH_OTHER, nameOnly);
        }
    }

    /** Décision de l'étage 2 sur cet audio. Une erreur de Vosk lève une exception (jamais d'acceptation par défaut). */
    Outcome verifyDetailed(short[] audio) {
        return mode == WakeDecision.Mode.HEY ? verifyHey(audio) : verifyName(audio);
    }

    private Outcome verifyName(short[] audio) {
        recognizer.reset();
        List<String> words = new ArrayList<>();
        List<Double> confidences = new ArrayList<>();
        LevelLift.Result lift = LevelLift.apply(audio); // 1.56 : Vosk reçoit une copie mise à niveau, jamais l'original
        try {
            for (String json : results(recognizer, lift.audio)) {
                CommandTranscriber.wordConfidences(json, words, confidences);
            }
        } finally {
            Arrays.fill(lift.audio, (short) 0); // 1.57 (D9) : la copie amplifiée de la parole ne reste pas dans le tas
        }
        double confidence = WakeDecision.wakeConfidence(words, confidences, name);
        boolean accepted = WakeDecision.accepts(confidence);
        return Outcome.unmeasured(accepted, confidence, WakeDecision.otherClass(words, confidences, name),
                WakeDiag.name(words, confidences, name) + " " + LevelLift.field(lift.gain),
                WakeRecall.nameOnly(accepted, words, name));
    }

    private Outcome verifyHey(short[] audio) {
        return routeHey(this::recognizeRaw, audio, name, phrase);
    }

    /**
     * 1.57 (D11) : l'aiguillage original / copie, pur et testable sans Vosk. {@code recognizer} reçoit la copie MISE À
     * NIVEAU (puis effacée, D9) ; les règles, les mesures et le journal lisent l'{@code audio} d'ORIGINE.
     */
    static Outcome routeHey(Function<short[], List<WakeDecision.Word>> recognizer, short[] audio, WakeName name,
                            boolean phrase) {
        // 1.56 : seul l'audio de Vosk est mis à niveau ; les règles et les mesures lisent l'original
        LevelLift.Result lift = LevelLift.apply(audio);
        List<WakeDecision.Word> words;
        try {
            words = recognizer.apply(lift.audio);
        } finally {
            Arrays.fill(lift.audio, (short) 0); // 1.57 (D9)
        }
        String gain = " " + LevelLift.field(lift.gain);
        double confidence = WakeDecision.wakeConfidenceOf(words, name);
        if (!phrase) {
            WakeDecision.HeyVerdict verdict = WakeDecision.judgeHey(words, audio, name);
            return Outcome.unmeasured(verdict.accepted, confidence, verdict.reason, WakeDiag.hey(words, audio, name) + gain,
                    WakeRecall.nameOnly(verdict.accepted, heardTexts(words), name));
        }
        // 1.43 : UNE seule évaluation ; verdict, diag et raison fermée en sont tous dérivés (même résultat qu'en 1.42).
        PhraseRule.Report report = PhraseRule.evaluate(words, audio, name);
        boolean accepted = report.accepted();
        // La mesure ne casse jamais l'éveil : une erreur ici garde le verdict et met des valeurs neutres.
        WakeReject reject = accepted ? null : WakeReject.other();
        WakeReject.FirstWord first = WakeReject.FirstWord.INCONNU;
        int endGap = -1;
        double nameConf = confidence;
        try {
            reject = accepted ? null : WakeReject.of(report);
            List<WakeDecision.Word> heard = WakeDecision.heardWords(words);
            if (reject == WakeReject.NOM_ABSENT && !heard.isEmpty()) {
                first = WakeReject.firstWord(PhraseRule.classOf(heard.get(0).text, name));
            }
            if (report.nameIndex >= 0 && report.nameIndex + name.words.size() <= heard.size()) {
                nameConf = report.nameConf;
                double nameEnd = heard.get(report.nameIndex + name.words.size() - 1).end;
                double gap = audio.length / (double) CommandTranscriber.SAMPLE_RATE - nameEnd;
                endGap = (int) Math.max(0L, Math.round(gap * 100.0));
            }
        } catch (RuntimeException e) {
            reject = accepted ? null : WakeReject.other();
            first = WakeReject.FirstWord.INCONNU;
            endGap = -1;
            nameConf = confidence;
        }
        return new Outcome(accepted, confidence, report.reason, WakeDiag.phrase(words, audio, name, report) + gain, reject,
                first, nameConf, endGap, report.heyOnlyRefusal(), WakeScoreTally.pathOf(report),
                WakeRecall.nameOnly(accepted, heardTexts(words), name));
    }

    /** Textes des mots entendus (jamais écrits ni journalisés : comptés par {@link WakeRecall#nameOnly}). */
    private static List<String> heardTexts(List<WakeDecision.Word> words) {
        List<String> out = new ArrayList<>();
        for (WakeDecision.Word word : WakeDecision.heardWords(words)) {
            out.add(word.text);
        }
        return out;
    }

    /** Mots reconnus avec leur confiance, leur début et leur fin, comptés depuis le début de {@code audio}. */
    List<WakeDecision.Word> recognize(short[] audio) {
        short[] lifted = LevelLift.apply(audio).audio;
        try {
            return recognizeRaw(lifted);
        } finally {
            Arrays.fill(lifted, (short) 0); // 1.57 (D9)
        }
    }

    /** Comme {@link #recognize} sur un audio déjà mis à niveau (même longueur : mêmes horodatages). */
    private List<WakeDecision.Word> recognizeRaw(short[] audio) {
        List<WakeDecision.Word> words = new ArrayList<>();
        try (Recognizer fresh = newRecognizer()) {
            fresh.setWords(true);
            for (String json : results(fresh, audio)) {
                parseWords(json, words);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return words;
    }

    /** Reconnaisseur neuf ; vosk-android lève IOException si Vosk refuse (la version de bureau ne la déclare pas). */
    private Recognizer newRecognizer() throws IOException {
        return new Recognizer(model, CommandTranscriber.SAMPLE_RATE, grammarJson);
    }

    /** Résultats JSON (énoncés terminés, puis résultat final) de l'audio passé par blocs de 80 ms. */
    private static List<String> results(Recognizer target, short[] audio) {
        List<String> out = new ArrayList<>();
        for (int from = 0; from < audio.length; from += BLOCK_SAMPLES) {
            int count = Math.min(BLOCK_SAMPLES, audio.length - from);
            short[] block = new short[count];
            System.arraycopy(audio, from, block, 0, count);
            if (target.acceptWaveForm(block, count)) {
                out.add(target.getResult());
            }
        }
        out.add(target.getFinalResult());
        return out;
    }

    /**
     * Lit les mots du résultat JSON de Vosk (setWords) : objets {@code {"conf", "end", "start", "word"}}. Un champ absent
     * ou illisible vaut 0 (donc un refus : confiance nulle, début trop tôt).
     */
    static void parseWords(String json, List<WakeDecision.Word> out) {
        int from = json == null ? -1 : json.indexOf("\"result\"");
        while (from >= 0) {
            int open = json.indexOf('{', from);
            int close = open < 0 ? -1 : json.indexOf('}', open);
            if (close < 0) {
                return;
            }
            String item = json.substring(open, close + 1);
            String word = CommandTranscriber.extractField(item, KEY_WORD);
            if (!word.isEmpty()) {
                out.add(new WakeDecision.Word(word, CommandTranscriber.extractNumber(item, KEY_CONF),
                        CommandTranscriber.extractNumber(item, KEY_START), CommandTranscriber.extractNumber(item, KEY_END)));
            }
            from = close;
        }
    }

    @Override
    public void close() {
        if (recognizer != null) {
            recognizer.close();
        }
    }
}
