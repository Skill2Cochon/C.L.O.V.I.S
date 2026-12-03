package app.clovis.pocket;

/** Banc pur Java d'AmbientNoiseCheck (bruit ambiant, passe-haut 100 Hz, arrêt anticipé WordVad). */
public final class AmbientNoiseCheckCheck {
    private static int ok;

    private static void check(String label, boolean cond) {
        if (!cond) {
            throw new AssertionError("ECHEC : " + label);
        }
        ok++;
    }

    public static void main(String[] args) {
        // 1. Classification bruit ambiant
        short[] quiet = new short[1280 * 10];
        for (int i = 0; i < quiet.length; i++) {
            quiet[i] = (short) ((i % 2 == 0) ? 40 : -40);
        }
        AmbientNoiseCheck.Verdict vQuiet = AmbientNoiseCheck.judge(quiet, 1280);
        check("calme", vQuiet.state == AmbientNoiseCheck.State.CALM && vQuiet.isCalm() && vQuiet.db < 35);

        short[] fan = new short[1280 * 10];
        for (int i = 0; i < fan.length; i++) {
            fan[i] = (short) ((i % 2 == 0) ? 280 : -280);
        }
        AmbientNoiseCheck.Verdict vFan = AmbientNoiseCheck.judge(fan, 1280);
        check("ventilateur = noisy", vFan.state == AmbientNoiseCheck.State.NOISY && !vFan.isCalm());

        short[] loud = new short[1280 * 10];
        for (int i = 0; i < loud.length; i++) {
            loud[i] = (short) ((i % 2 == 0) ? 900 : -900);
        }
        AmbientNoiseCheck.Verdict vLoud = AmbientNoiseCheck.judge(loud, 1280);
        check("fort = loud", vLoud.state == AmbientNoiseCheck.State.LOUD);

        // 2. Passe-haut 100 Hz : atténue fortement un ronflement 30 Hz, conserve une voix 1000 Hz
        short[] hum = new short[8000];
        short[] voice = new short[8000];
        for (int i = 0; i < hum.length; i++) {
            hum[i] = (short) (2000.0 * Math.sin(2.0 * Math.PI * 30.0 * i / 16000.0));
            voice[i] = (short) (2000.0 * Math.sin(2.0 * Math.PI * 1000.0 * i / 16000.0));
        }
        float humBefore = AmbientNoiseCheck.rmsOf(hum, 2000, 4000);
        float voiceBefore = AmbientNoiseCheck.rmsOf(voice, 2000, 4000);
        AmbientNoiseCheck.highPass100Hz(hum, hum.length);
        AmbientNoiseCheck.highPass100Hz(voice, voice.length);
        float humAfter = AmbientNoiseCheck.rmsOf(hum, 2000, 4000);
        float voiceAfter = AmbientNoiseCheck.rmsOf(voice, 2000, 4000);
        check("passe-haut coupe le 30 Hz", humAfter < humBefore * 0.40f);
        check("passe-haut préserve la voix 1 kHz", voiceAfter > voiceBefore * 0.90f);

        // 3. WordVad arrêt anticipé sur mot court (« parle » ~ 320 ms)
        AmbientNoiseCheck.WordVad vad = new AmbientNoiseCheck.WordVad(false);
        boolean stopped = false;
        int stopAt = -1;
        // 2 blocs calmes, 4 blocs de parole (320 ms), puis silence
        float[] seq = {50, 55, 900, 1400, 1100, 600, 80, 60, 50, 45, 40, 40, 40, 40};
        for (int i = 0; i < seq.length; i++) {
            if (vad.feed(seq[i])) {
                stopped = true;
                stopAt = i + 1;
                break;
            }
        }
        check("WordVad arrête tôt sur mot court", stopped && stopAt >= 10 && stopAt <= 12 && vad.speechSeen());

        // 4. WordVad ne coupe pas s'il n'y a jamais de parole
        AmbientNoiseCheck.WordVad silentVad = new AmbientNoiseCheck.WordVad(false);
        boolean silentStop = false;
        for (int i = 0; i < 30; i++) {
            if (silentVad.feed(45f)) {
                silentStop = true;
            }
        }
        check("WordVad n'arrête pas sans voix", !silentStop && !silentVad.speechSeen());

        // 5. WordVad sur formule (« Hey Clovis ») demande au moins 4 blocs de parole + 4 blocs calmes
        AmbientNoiseCheck.WordVad phraseVad = new AmbientNoiseCheck.WordVad(true);
        boolean phraseEarly = false;
        for (int i = 0; i < 6; i++) {
            phraseEarly |= phraseVad.feed(i < 2 ? 40f : 1200f);
        }
        check("WordVad formule ne coupe pas trop tôt", !phraseEarly);
        boolean phraseDone = false;
        for (int i = 0; i < 12; i++) {
            if (phraseVad.feed(i < 2 ? 900f : 50f)) {
                phraseDone = true;
                break;
            }
        }
        check("WordVad formule finit après silence", phraseDone);

        System.out.println("AmbientNoiseCheckCheck OK (" + ok + " cas)");
    }
}
