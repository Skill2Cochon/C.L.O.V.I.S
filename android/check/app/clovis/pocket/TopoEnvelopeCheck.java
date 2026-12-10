package app.clovis.pocket;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Banc d'essai PC (hors APK) de {@link TopoEnvelope} : enveloppe RMS 16 bits, silence, niveau vocal,
 * alternance multi-fenêtres, lecture WAV RIFF, refus des octets non WAV et plafond {@link TopoEnvelope#MAX_BUCKETS}.
 */
public final class TopoEnvelopeCheck {
    private static int failures;

    public static void main(String[] args) throws IOException {
        silenceAndLoud();
        speechAndAlternatingWindows();
        wavFileAndNonWavRejection();
        capAtMaxBuckets();
        System.out.println(failures == 0 ? "TopoEnvelopeCheck OK" : "TopoEnvelopeCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-70s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static byte[] constantPcm16(int rate, int ms, short amplitude) {
        int samples = (rate * ms) / 1000;
        byte[] out = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short v = (i % 2 == 0) ? amplitude : (short) -amplitude;
            out[2 * i] = (byte) (v & 0xFF);
            out[2 * i + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    private static void silenceAndLoud() {
        TopoEnvelope.Builder b = new TopoEnvelope.Builder();
        byte[] silence = new byte[24000 * 2 / 5]; // 200 ms silence
        b.appendPcm16(silence, 0, silence.length, 24000, 1);
        b.flush();
        expect("silence -> bucketCount > 0 et ready", b.bucketCount() >= 2 && b.readyAtMs(0));
        expect("silence -> level 0.0", b.levelAtMs(0) == 0.0 && b.levelAtMs(70) == 0.0);

        TopoEnvelope.Builder loud = new TopoEnvelope.Builder();
        byte[] forte = constantPcm16(24000, 210, (short) 16000);
        loud.appendPcm16(forte, 0, forte.length, 24000, 1);
        loud.flush();
        expect("signal fort -> level > 0.7", loud.levelAtMs(0) > 0.7 && loud.levelAtMs(70) > 0.7);
    }

    private static void speechAndAlternatingWindows() {
        TopoEnvelope.Builder b = new TopoEnvelope.Builder();
        byte[] speech = constantPcm16(24000, 140, (short) 2200); // ~ -23 dBFS
        byte[] silence = constantPcm16(24000, 140, (short) 0);
        b.appendPcm16(speech, 0, speech.length, 24000, 1);
        b.appendPcm16(silence, 0, silence.length, 24000, 1);
        b.appendPcm16(speech, 0, speech.length, 24000, 1);
        b.flush();
        double s0 = b.levelAtMs(10);
        double midSilence = b.levelAtMs(150);
        double s2 = b.levelAtMs(300);
        expect("voix modérée entre 0.2 et 0.8 (" + s0 + ")", s0 > 0.2 && s0 < 0.8);
        expect("alternance voix/silence aux bons instants", s0 > 0.2 && midSilence == 0.0 && s2 > 0.2);
    }

    private static void wavFileAndNonWavRejection() throws IOException {
        File wav = File.createTempFile("clovis-env-", ".wav");
        File mp3 = File.createTempFile("clovis-env-", ".mp3");
        wav.deleteOnExit();
        mp3.deleteOnExit();
        byte[] pcm = constantPcm16(24000, 210, (short) 10000);
        try (FileOutputStream out = new FileOutputStream(wav)) {
            int byteRate = 24000 * 2;
            int dataLen = pcm.length;
            out.write("RIFF".getBytes(StandardCharsets.US_ASCII));
            writeIntLe(out, 36 + dataLen);
            out.write("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
            writeIntLe(out, 16);
            writeShortLe(out, 1);
            writeShortLe(out, 1);
            writeIntLe(out, 24000);
            writeIntLe(out, byteRate);
            writeShortLe(out, 2);
            writeShortLe(out, 16);
            out.write("data".getBytes(StandardCharsets.US_ASCII));
            writeIntLe(out, dataLen);
            out.write(pcm);
        }
        try (FileOutputStream out = new FileOutputStream(mp3)) {
            out.write(new byte[] { 'I', 'D', '3', 3, 0, 0, 0, 0, 0, 0 });
        }

        TopoEnvelope.Builder fromWav = new TopoEnvelope.Builder();
        boolean wavOk = TopoEnvelope.fillFromWav(wav, fromWav, new AtomicBoolean(false));
        expect("fillFromWav sur WAV valide -> true + niveau > 0.6", wavOk && fromWav.readyAtMs(0) && fromWav.levelAtMs(0) > 0.6);

        TopoEnvelope.Builder fromMp3 = new TopoEnvelope.Builder();
        boolean mp3Ok = TopoEnvelope.fillFromWav(mp3, fromMp3, new AtomicBoolean(false));
        expect("fillFromWav sur non-WAV -> false", !mp3Ok && fromMp3.bucketCount() == 0);
    }

    private static void capAtMaxBuckets() {
        TopoEnvelope.Builder b = new TopoEnvelope.Builder();
        // 1 s à 8000 Hz par bloc ; répéter jusqu'à dépasser MAX_BUCKETS (~9000 * 70 ms = 630 s)
        byte[] oneSec = constantPcm16(8000, 1000, (short) 5000);
        for (int i = 0; i < 700; i++) {
            b.appendPcm16(oneSec, 0, oneSec.length, 8000, 1);
        }
        b.flush();
        expect("bucketCount borné à MAX_BUCKETS (" + b.bucketCount() + ")", b.bucketCount() == TopoEnvelope.MAX_BUCKETS);
    }

    private static void writeIntLe(FileOutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void writeShortLe(FileOutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }
}
