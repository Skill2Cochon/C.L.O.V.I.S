package app.jarvis.pocket;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;

/**
 * Banc d'essai PC (hors APK) de CommandTranscriber : transcrit des WAV 16 kHz mono 16 bits par blocs de 1280 échantillons.
 * usage : TranscriberCheck &lt;dossier modèle Vosk&gt; &lt;dossier WAV&gt; (WAV : tools/transcriber-check/gen-wavs.ps1)
 */
public final class TranscriberCheck {
    private static final int CHUNK = 1280;
    private static final int TRAILING_SILENCE_CHUNKS = 25;
    private static final int PASS_MIN = 4;

    private static final String[] FILES = {"cmd-1-heure", "cmd-2-whatsapp", "cmd-3-lumiere", "cmd-4-message", "cmd-5-jarvis"};
    private static final String[][] KEYWORDS = {{"heure"}, {"ouvre"}, {"lumiere", "salon"}, {"message"}, {"heure"}};

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage : TranscriberCheck <dossier modèle Vosk> <dossier WAV>");
            System.exit(2);
        }
        long t0 = System.nanoTime();
        int passed = 0;
        try (CommandTranscriber transcriber = new CommandTranscriber(args[0])) {
            System.out.printf("modèle chargé en %d ms%n", (System.nanoTime() - t0) / 1_000_000);
            for (int i = 0; i < FILES.length; i++) {
                passed += check(transcriber, Paths.get(args[1], FILES[i] + ".wav"), KEYWORDS[i]) ? 1 : 0;
            }
        }
        System.out.printf("résultat : %d/%d reconnues (minimum %d)%n", passed, FILES.length, PASS_MIN);
        System.exit(passed >= PASS_MIN ? 0 : 1);
    }

    private static boolean check(CommandTranscriber transcriber, Path wav, String[] keywords) throws IOException {
        short[] audio = readWav(wav);
        short[] padded = new short[audio.length + CHUNK - audio.length % CHUNK];
        System.arraycopy(audio, 0, padded, 0, audio.length);
        long t0 = System.nanoTime();
        transcriber.start();
        boolean ended = false;
        for (int i = 0; i + CHUNK <= padded.length && !ended; i += CHUNK) {
            ended = transcriber.feed(slice(padded, i));
        }
        short[] silence = new short[CHUNK];
        for (int i = 0; i < TRAILING_SILENCE_CHUNKS && !ended; i++) {
            ended = transcriber.feed(silence);
        }
        String text = transcriber.finish();
        double computeMs = (System.nanoTime() - t0) / 1e6;
        double audioMs = audio.length * 1000.0 / CommandTranscriber.SAMPLE_RATE;
        boolean ok = containsAll(text, keywords) && computeMs < audioMs;
        System.out.printf("%-18s « %s »  calcul %.0f ms pour %.0f ms d'audio (%.2fx)  %s%n", wav.getFileName(), text,
                computeMs, audioMs, computeMs / audioMs, ok ? "OK" : "ECHEC");
        return ok;
    }

    private static short[] slice(short[] data, int from) {
        short[] chunk = new short[CHUNK];
        System.arraycopy(data, from, chunk, 0, CHUNK);
        return chunk;
    }

    private static boolean containsAll(String text, String[] keywords) {
        String plain = Normalizer.normalize(text.toLowerCase(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        for (String keyword : keywords) {
            if (!plain.contains(keyword)) {
                return false;
            }
        }
        return true;
    }

    static short[] readWav(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 12;
        while (pos + 8 <= bytes.length) {
            String id = new String(bytes, pos, 4, "US-ASCII");
            int size = buf.getInt(pos + 4);
            if (id.equals("fmt ") && (buf.getShort(pos + 10) != 1 || buf.getInt(pos + 12) != 16000
                    || buf.getShort(pos + 22) != 16)) {
                throw new IOException("WAV attendu : mono, 16 kHz, 16 bits : " + path);
            }
            if (id.equals("data")) {
                short[] out = new short[Math.min(size, bytes.length - pos - 8) / 2];
                buf.position(pos + 8);
                buf.asShortBuffer().get(out);
                return out;
            }
            pos += 8 + size + (size & 1);
        }
        throw new IOException("Pas de bloc data : " + path);
    }
}
