package app.jarvis.pocket;

import java.util.Random;

/** Banc PC de {@link SpeakerAudio} (1.48, §L8) : prises courtes, bonnes, longues, bruyantes. Audio de synthèse. */
public final class SpeakerAudioCheck {
    private static int failures;
    private static int cases;

    /** Parole simulée : sinus 220 Hz d'amplitude amp pendant speechMs, puis bruit jusqu'à totalMs. */
    static short[] take(int totalMs, int speechMs, int amp, int noise, long seed) {
        int n = totalMs * 16;
        Random r = new Random(seed);
        short[] pcm = new short[n];
        for (int i = 0; i < n; i++) {
            double v = (r.nextDouble() * 2 - 1) * noise;
            if (i < speechMs * 16) {
                v += amp * Math.sin(2 * Math.PI * 220 * i / 16000.0) * (0.6 + 0.4 * Math.sin(2 * Math.PI * 4 * i / 16000.0));
            }
            pcm[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        return pcm;
    }

    public static void main(String[] args) {
        SpeakerAudio.Quality ok = SpeakerAudio.analyze(take(5000, 4200, 6000, 40, 1));
        expect("4,2 s de parole au calme : ok (" + ok.state + " " + ok.voicedMs + ")", "ok".equals(ok.state));
        expect("parole comptée proche de 4 s", ok.voicedMs > 3000 && ok.voicedMs <= 4400);
        SpeakerAudio.Quality shortTake = SpeakerAudio.analyze(take(5000, 1500, 6000, 40, 2));
        expect("1,5 s de parole : court (" + shortTake.state + ")", "court".equals(shortTake.state));
        expect("silence : court", "court".equals(SpeakerAudio.analyze(take(5000, 0, 0, 20, 3)).state));
        expect("vide : court", "court".equals(SpeakerAudio.analyze(new short[0]).state));
        expect("null : court", "court".equals(SpeakerAudio.analyze(null).state));
        SpeakerAudio.Quality noisy = SpeakerAudio.analyze(take(5000, 4200, 6000, 3000, 4));
        expect("bruit fort : bruit (" + noisy.state + ")", "bruit".equals(noisy.state));
        SpeakerAudio.Quality full = SpeakerAudio.analyze(take(5800, 5400, 6000, 40, 5));
        expect("5 s de parole d'affilée : ok, une prise peut durer 8 s (1.81) (" + full.state + " " + full.voicedMs + ")", "ok".equals(full.state));
        expect("voix faible (RMS 70 à 353) : comptée (1.81, seuil 120 ; refusée « court » à 250)",
                "ok".equals(SpeakerAudio.analyze(take(6000, 4200, 500, 10, 21)).state));
        SpeakerAudio.Quality weak = SpeakerAudio.analyze(take(5000, 4200, 200, 60, 6));
        expect("parole noyée : pas ok (" + weak.state + ")", !"ok".equals(weak.state));
        System.out.println(failures == 0 ? "SpeakerAudioCheck OK (" + cases + " cas)"
                : "SpeakerAudioCheck : " + failures + " échec(s)");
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
