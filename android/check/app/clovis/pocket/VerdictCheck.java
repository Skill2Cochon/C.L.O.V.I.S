package app.clovis.pocket;

import java.nio.file.Paths;

/**
 * Banc d'essai PC (hors APK) de VerdictGrammar.verdictOf : cas texte, puis (si un modèle Vosk et des WAV sont donnés)
 * phrases de synthèse passées dans le reconnaisseur à grammaire restreinte.
 * usage : VerdictCheck [&lt;dossier modèle Vosk&gt; &lt;dossier WAV&gt;]  (WAV : tools/transcriber-check/gen-wavs.ps1)
 */
public final class VerdictCheck {
    private static final int CHUNK = 1280;
    private static final int TRAILING_SILENCE_CHUNKS = 25;

    private static final String[] TEXT_INPUTS = {"oui", "non", "jarvis oui", "[unk] oui", "oui [unk] [unk]", "oui merci",
        "oui merci bonjour", "non merci", "oui non", "huit", "", "annule", "d'accord", "vas-y", "quoi", "arrête",
        "jarvis", "Arrête", "ouais huit", "stop", "envoie", "confirme pas",
        "pas d'accord", "[unk] envoie pas", "envoie [unk] [unk]", "oui mais", "[unk] [unk] pas d'accord", "oui [unk]",
        "oui d'accord", "pas", "ne l'envoie pas", "oui attends", "jarvis pas d'accord", "pas non", "silence", "chut", "tais toi", "gueule", "[unk] silence", "oui silence", "oui tais toi", "oui toi", "silence oui", "oui chut", "oui gueule", "ouais tais toi", "envoie toi"};
    private static final Boolean[] TEXT_EXPECTED = {true, false, true, null, null, null,
        null, false, false, null, null, false, true, true, null, false,
        null, false, null, false, true, false,
        false, false, null, null, false, null,
        true, null, null, null, false, false, null, null, null, null, null, null, null, null, null, null, null, null, null};

    // Décision croisée : texte libre, grammaire, confiance du mot OUI, verdict attendu.
    private static final String[][] CROSS_TEXTS = {{"envoie à marie", "envoie"}, {"oui", "oui"},
        {"ouvre whatsapp", "oui"}, {"oui", "oui"}, {"non", "non"}, {"oui", "non"}, {"ouvre whatsapp", "non"},
        {"pas d'accord", "d'accord"}, {"d'accord", "d'accord"}, {"", "oui"}, {"oui", "[unk]"}};
    private static final double[] CROSS_CONF = {1.0, 1.0, 1.0, 0.5, 1.0, 1.0, 1.0, 1.0, 0.9, 1.0, 1.0};
    private static final Boolean[] CROSS_EXPECTED = {null, true, null, null, false, null, false, null, true, null, null};

    private static final String[] WAV_FILES = {"ver-1-oui", "ver-2-non", "ver-3-jarvis-oui", "ver-4-accord",
        "ver-5-annule", "ver-6-heure", "ver-7-envoie", "ver-8-stop"};
    private static final Boolean[] WAV_EXPECTED = {true, false, true, true, false, null, true, false};

    public static void main(String[] args) throws Exception {
        int failures = textCases() + crossCases() + silenceCases();
        if (args.length >= 2) {
            failures += wavCases(args[0], args[1]);
        } else {
            System.out.println("(pas de modèle/WAV : cas texte seulement)");
        }
        System.out.println(failures == 0 ? "VerdictCheck OK" : "VerdictCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static int textCases() {
        int failures = 0;
        for (int i = 0; i < TEXT_INPUTS.length; i++) {
            Boolean got = VerdictGrammar.verdictOf(TEXT_INPUTS[i]);
            boolean ok = TEXT_EXPECTED[i] == null ? got == null : TEXT_EXPECTED[i].equals(got);
            failures += ok ? 0 : 1;
            System.out.printf("texte %-20s attendu %-5s obtenu %-5s %s%n", "« " + TEXT_INPUTS[i] + " »", TEXT_EXPECTED[i],
                    got, ok ? "OK" : "ECHEC");
        }
        System.out.println("verdictOf(null) = " + VerdictGrammar.verdictOf(null));
        return failures;
    }

    /** 1.66 (B2) : les mots SILENCE sont dans la grammaire fermée, jamais un oui ni un non ; la liste YES ne bouge pas. */
    private static int silenceCases() {
        int failures = 0;
        String json = VerdictGrammar.json();
        for (String word : VerdictGrammar.silenceWords()) {
            boolean in = json.contains("\"" + word + "\"");
            failures += in && VerdictGrammar.verdictOf(word) == null ? 0 : 1;
            System.out.println("silence « " + word + " » dans la grammaire, ni oui ni non : " + (in ? "OK" : "ECHEC"));
        }
        boolean yes = !VerdictGrammar.isYesWord("silence") && !VerdictGrammar.isYesWord("toi")
                && VerdictGrammar.isYesWord("oui") && VerdictGrammar.isYesWord("envoie");
        boolean orders = SilenceOrder.grammarSilence("silence") && SilenceOrder.grammarSilence("chut")
                && SilenceOrder.grammarSilence("tais toi") && !SilenceOrder.grammarSilence("oui");
        boolean reserved = WakeName.parse("chut") == null && WakeName.parse("gueule") == null
                && WakeName.parse("silence") == null;
        boolean named = VerdictGrammar.json(WakeName.parse("Pégase")).contains("\"chut\"")
                && VerdictGrammar.verdictOf("pégase silence", WakeName.parse("Pégase")) == null;
        System.out.println("YES inchangée " + yes + ", grammarSilence " + orders + ", nom réservé " + reserved
                + ", nom libre " + named);
        return failures + (yes && orders && reserved && named ? 0 : 1);
    }

    private static int crossCases() {
        int failures = 0;
        // Revue 1.66 : jamais un accord avec un mot de silence.
        String[][] mixed = {{"oui toi", "oui toi"}, {"oui chut", "oui chut"}, {"ouais tais toi", "ouais tais toi"},
            {"envoie toi", "envoie toi"}, {"oui tais toi", "oui tais toi"}};
        for (String[] pair : mixed) {
            boolean ok = !Boolean.TRUE.equals(VerdictGrammar.crossCheck(pair[0], pair[1], 0.9))
                    && !Boolean.TRUE.equals(VerdictGrammar.verdictOf(pair[1], 0.9));
            failures += ok ? 0 : 1;
            System.out.println("croisé silence mêlé « " + pair[0] + " » jamais un oui : " + (ok ? "OK" : "ECHEC"));
        }
        for (int i = 0; i < CROSS_TEXTS.length; i++) {
            Boolean got = VerdictGrammar.crossCheck(CROSS_TEXTS[i][0], CROSS_TEXTS[i][1], CROSS_CONF[i]);
            boolean ok = CROSS_EXPECTED[i] == null ? got == null : CROSS_EXPECTED[i].equals(got);
            failures += ok ? 0 : 1;
            System.out.printf("croisé libre « %s » + grammaire « %s » (conf %.2f) attendu %s obtenu %s %s%n",
                    CROSS_TEXTS[i][0], CROSS_TEXTS[i][1], CROSS_CONF[i], CROSS_EXPECTED[i], got, ok ? "OK" : "ECHEC");
        }
        return failures;
    }

    private static int wavCases(String modelDir, String wavDir) throws Exception {
        int failures = 0;
        try (CommandTranscriber transcriber = new CommandTranscriber(modelDir)) {
            System.out.println("grammaire : " + VerdictGrammar.json());
            for (int i = 0; i < WAV_FILES.length; i++) {
                short[] audio = TranscriberCheck.readWav(Paths.get(wavDir, WAV_FILES[i] + ".wav"));
                String heard = transcribe(transcriber, audio);
                double conf = transcriber.verdictYesConfidence();
                Boolean got = VerdictGrammar.verdictOf(heard, conf);
                boolean ok = WAV_EXPECTED[i] == null ? got == null : WAV_EXPECTED[i].equals(got);
                failures += ok ? 0 : 1;
                System.out.printf(java.util.Locale.ROOT,
                        "wav %-18s grammaire « %s »  confiance oui %.3f  attendu %-5s obtenu %-5s %s%n", WAV_FILES[i],
                        heard, conf, WAV_EXPECTED[i], got, ok ? "OK" : "ECHEC");
            }
        }
        return failures;
    }

    private static String transcribe(CommandTranscriber transcriber, short[] audio) throws Exception {
        short[] padded = new short[audio.length + CHUNK - audio.length % CHUNK];
        System.arraycopy(audio, 0, padded, 0, audio.length);
        transcriber.start(CommandTranscriber.Mode.VERDICT_ONLY);
        for (int i = 0; i + CHUNK <= padded.length; i += CHUNK) {
            short[] chunk = new short[CHUNK];
            System.arraycopy(padded, i, chunk, 0, CHUNK);
            transcriber.feed(chunk);
        }
        for (int i = 0; i < TRAILING_SILENCE_CHUNKS; i++) {
            transcriber.feed(new short[CHUNK]);
        }
        transcriber.finish();
        return transcriber.verdictText();
    }
}
