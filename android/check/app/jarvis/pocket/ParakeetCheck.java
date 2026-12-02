package app.jarvis.pocket;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.Locale;

/**
 * Banc d'essai PC (hors APK) de la dictée : transcrit les mêmes WAV avec Vosk et avec Parakeet (sherpa-onnx) et donne
 * côte à côte attendu / Vosk / Parakeet, les mots faux (distance d'édition sur les mots) et le temps de Parakeet.
 * usage : ParakeetCheck &lt;modèle Vosk&gt; &lt;dossier modèle Parakeet&gt; &lt;dossier WAV&gt;
 * WAV : tools/transcriber-check/gen-wavs.ps1 (cmd-*) et tools/parakeet-check/gen-wavs.ps1 (new-*).
 */
public final class ParakeetCheck {
    private static final int CHUNK = 1280;
    private static final int TRAILING_SILENCE_CHUNKS = 25;
    private static final String[][] CASES = {
        {"cmd-1-heure", "quelle heure est-il"},
        {"cmd-2-whatsapp", "ouvre WhatsApp"},
        {"cmd-3-lumiere", "allume la lumière du salon"},
        {"cmd-4-message", "envoie un message à Thomas"},
        {"cmd-5-jarvis", "Jarvis quelle heure est-il"},
        {"new-1-afrim", "envoie un message à Afrim sur WhatsApp pour lui dire que j'arrive dans dix minutes"},
        {"new-2-lis", "ouvre WhatsApp et lis le dernier message"},
        {"new-3-heure", "quelle heure est-il"},
        {"new-4-thomas", "appelle Thomas Leroy"},
        {"new-5-salon", "mets le salon en bleu et éteins la cuisine"},
    };

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage : ParakeetCheck <modèle Vosk> <dossier Parakeet> <dossier WAV>");
            System.exit(2);
        }
        System.out.println("mémoire du processus au départ : " + workingSetMb() + " Mo");
        long t0 = System.nanoTime();
        CommandTranscriber vosk = new CommandTranscriber(args[0]);
        System.out.printf("Vosk chargé en %d ms ; mémoire %d Mo%n", ms(t0), workingSetMb());
        t0 = System.nanoTime();
        ParakeetTranscriber parakeet = new ParakeetTranscriber(new File(args[1]), ParakeetTranscriber.PARAKEET_THREADS,
                line -> System.out.println("  [journal] " + line));
        System.out.printf("Parakeet chargé en %d ms ; mémoire %d Mo%n", ms(t0), workingSetMb());
        FreeTranscriber voskFree = new VoskFreeTranscriber(vosk.model());
        int voskWrong = 0;
        int parakeetWrong = 0;
        int words = 0;
        long peak = 0;
        // Deux passes : la première inclut l'échauffement de Parakeet ; le tableau final vient de la seconde.
        for (int pass = 1; pass <= 2; pass++) {
            System.out.println(pass == 1 ? "--- passe 1 (échauffement inclus) ---" : "--- passe 2 ---");
            voskWrong = 0;
            parakeetWrong = 0;
            words = 0;
            for (String[] c : CASES) {
                short[] audio = TranscriberCheck.readWav(Paths.get(args[2], c[0] + ".wav"));
                String v = run(voskFree, audio);
                long p0 = System.nanoTime();
                String p = run(parakeet, audio);
                long pMs = ms(p0);
                int vw = wordErrors(c[1], v);
                int pw = wordErrors(c[1], p);
                voskWrong += vw;
                parakeetWrong += pw;
                words += wordCount(c[1]);
                peak = Math.max(peak, workingSetMb());
                System.out.printf("%s%n  attendu  : %s%n  vosk     : %s  (%d faux)%n  parakeet : %s  (%d faux, %d ms pour %d ms d'audio)%n",
                        c[0], c[1], v, vw, p, pw, pMs, audio.length * 1000L / CommandTranscriber.SAMPLE_RATE);
            }
        }
        System.out.printf("total mots attendus %d ; faux Vosk %d ; faux Parakeet %d%n", words, voskWrong, parakeetWrong);
        System.out.printf("mémoire du processus, modèles chargés, après décodages : %d Mo (pic observé %d Mo)%n",
                workingSetMb(), peak);
        parakeet.close();
        vosk.close();
    }

    private static String run(FreeTranscriber engine, short[] audio) throws Exception {
        engine.start();
        for (int i = 0; i < audio.length; i += CHUNK) {
            short[] chunk = new short[CHUNK];
            System.arraycopy(audio, i, chunk, 0, Math.min(CHUNK, audio.length - i));
            engine.feed(chunk);
        }
        short[] silence = new short[CHUNK];
        for (int i = 0; i < TRAILING_SILENCE_CHUNKS; i++) {
            engine.feed(silence);
        }
        return engine.finish();
    }

    private static long ms(long since) {
        return (System.nanoTime() - since) / 1_000_000L;
    }

    /** Distance d'édition sur les mots, après minuscules, sans accents ni ponctuation. */
    static int wordErrors(String expected, String actual) {
        String[] a = words(expected);
        String[] b = words(actual);
        int[] prev = new int[b.length + 1];
        for (int j = 0; j <= b.length; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length; i++) {
            int[] cur = new int[b.length + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length; j++) {
                int sub = prev[j - 1] + (a[i - 1].equals(b[j - 1]) ? 0 : 1);
                cur[j] = Math.min(sub, Math.min(prev[j] + 1, cur[j - 1] + 1));
            }
            prev = cur;
        }
        return prev[b.length];
    }

    private static int wordCount(String text) {
        return words(text).length;
    }

    private static String[] words(String text) {
        String plain = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9]+", " ").trim();
        return plain.isEmpty() ? new String[0] : plain.split(" ");
    }

    /** Mémoire résidente du processus (Mo), lue par tasklist (Windows). */
    private static long workingSetMb() {
        try {
            Process p = new ProcessBuilder("tasklist", "/fi", "pid eq " + ProcessHandle.current().pid(), "/fo", "csv",
                    "/nh").redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line = r.readLine();
                if (line == null) {
                    return -1;
                }
                String[] cols = line.split("\",\"");
                String digits = cols[cols.length - 1].replaceAll("[^0-9]", "");
                return Long.parseLong(digits) / 1024;
            }
        } catch (Exception e) {
            return -1;
        }
    }
}
