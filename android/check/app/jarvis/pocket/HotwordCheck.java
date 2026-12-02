package app.jarvis.pocket;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Banc d'essai PC (hors APK) : score max du détecteur sur des WAV 16 kHz mono 16 bits. */
public final class HotwordCheck {
    private static final int SILENCE_SAMPLES = 16000;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage : HotwordCheck <dossier modèles> <fichier.wav>...");
            System.exit(2);
        }
        Path models = Paths.get(args[0]);
        for (int i = 1; i < args.length; i++) {
            try (HotwordDetector detector = new HotwordDetector(
                    Files.readAllBytes(models.resolve("embedding_model.onnx")),
                    Files.readAllBytes(models.resolve("hey_jarvis_v0.1.onnx")))) {
                System.out.printf("%-40s max=%.3f%n", new File(args[i]).getName(), maxScore(detector, args[i]));
            }
        }
    }

    private static float maxScore(HotwordDetector detector, String wav) throws Exception {
        short[] speech = readWav(Paths.get(wav));
        short[] data = new short[speech.length + 2 * SILENCE_SAMPLES];
        System.arraycopy(speech, 0, data, SILENCE_SAMPLES, speech.length);
        float max = 0f;
        short[] chunk = new short[HotwordDetector.CHUNK];
        for (int i = 0; i + chunk.length <= data.length; i += chunk.length) {
            System.arraycopy(data, i, chunk, 0, chunk.length);
            max = Math.max(max, detector.feed(chunk));
        }
        return max;
    }

    private static short[] readWav(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 12;
        while (pos + 8 <= bytes.length) {
            String id = new String(bytes, pos, 4, "US-ASCII");
            int size = buf.getInt(pos + 4);
            if (id.equals("fmt ")) {
                if (buf.getShort(pos + 10) != 1 || buf.getInt(pos + 12) != 16000 || buf.getShort(pos + 22) != 16) {
                    throw new IOException("WAV attendu : mono, 16 kHz, 16 bits : " + path);
                }
            } else if (id.equals("data")) {
                int n = Math.min(size, bytes.length - pos - 8) / 2;
                short[] out = new short[n];
                buf.position(pos + 8);
                buf.asShortBuffer().get(out);
                return out;
            }
            pos += 8 + size + (size & 1);
        }
        throw new IOException("Pas de bloc data : " + path);
    }
}
