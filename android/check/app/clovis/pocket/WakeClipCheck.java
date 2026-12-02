package app.clovis.pocket;

import app.clovis.pocket.CommandGate.Verdict;

/** Banc PC de {@link WakeClip} (1.48 / lot C) et de son passage dans {@link SpeakerGate} : pas de double compte, liaison à la tentative. */
public final class WakeClipCheck {
    private static int failures;
    private static int cases;

    static final class Fake implements SpeakerEmbedder {
        int lastLength;
        final java.util.List<Integer> lengths = new java.util.ArrayList<>();

        @Override
        public float[] embed(short[] pcm) {
            lastLength = pcm.length;
            lengths.add(pcm.length);
            float[] v = new float[4];
            v[pcm[0] == 1 ? 0 : 1] = 1;
            return v;
        }
    }

    static short[] pcm(int ms, int voice) {
        short[] p = new short[ms * 16];
        java.util.Arrays.fill(p, (short) voice);
        return p;
    }

    static void eq(boolean ok, String what) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + what);
        }
    }

    static short[] ramp(int n) {
        short[] p = new short[n];
        for (int i = 0; i < n; i++) {
            p[i] = (short) (i + 1);
        }
        return p;
    }

    public static void main(String[] args) {
        // extract : le préambule (5 derniers) est retiré, rien n'est compté deux fois
        short[] ring = ramp(100);
        short[] w = WakeClip.extract(ring, 5, 1000);
        eq(w != null && w.length == 95 && w[0] == 1 && w[94] == 95, "extract : 95 premiers, sans le préambule");
        short[] capped = WakeClip.extract(ring, 5, 40);
        eq(capped != null && capped.length == 40 && capped[0] == 56 && capped[39] == 95, "extract : plafonné aux plus récents avant le préambule");
        eq(WakeClip.extract(ring, 100, 40) == null, "extract : tout est préambule -> null");
        eq(WakeClip.extract(ring, 150, 40) == null, "extract : préambule plus long que le tampon -> null");
        eq(WakeClip.extract(null, 0, 40) == null, "extract : tampon nul -> null");
        eq(WakeClip.extract(ring, -1, 40) == null, "extract : préambule négatif -> null");
        eq(WakeClip.extract(ring, 0, 0) == null, "extract : plafond nul -> null");
        eq(WakeClip.extract(ring, 0, 1000).length == 100, "extract : sans préambule, tout le tampon");
        eq(WakeClip.MAX_SAMPLES == 24000, "plafond 1,5 s à 16 kHz");

        // fromRing : même câblage que WakeService.keepWakeClip, avec un vrai AudioRing alimenté comme handleTrigger
        AudioRing real = new AudioRing(2 * 16000);
        short[] wakeBlock = new short[1280];
        java.util.Arrays.fill(wakeBlock, (short) 1);
        for (int i = 0; i < 40; i++) {
            real.push(wakeBlock);                                 // 3,2 s de veille / mot d'éveil : trop pour le tampon
        }
        java.util.List<short[]> tailBlocks = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {                             // POST_TRIGGER_BLOCKS : pushRing PUIS tail.add
            short[] b = new short[1280];
            java.util.Arrays.fill(b, (short) 2);
            real.push(b);
            tailBlocks.add(b.clone());
        }
        short[] fromRing = WakeClip.fromRing(real.tail(2 * 16000), tailBlocks);
        boolean pure = fromRing != null;
        for (short x : fromRing == null ? new short[0] : fromRing) {
            pure &= x == 1;
        }
        eq(pure && fromRing.length == WakeClip.MAX_SAMPLES, "fromRing : 1,5 s du mot d'éveil, aucun échantillon du préambule");
        // Le défaut que le banc doit attraper : un bloc de plus poussé dans le tampon sans entrer dans la queue.
        real.push(new short[] {3, 3, 3});
        short[] drift = WakeClip.fromRing(real.tail(2 * 16000), tailBlocks);
        boolean leaked = false;
        for (short x : drift) {
            leaked |= x == 2;
        }
        eq(leaked, "fromRing : un bloc poussé hors de la queue se voit (préambule compté deux fois)");
        eq(WakeClip.fromRing(real.tail(10), null).length == 10, "fromRing : queue nulle = tout le tampon demandé");
        eq(WakeClip.fromRing(null, tailBlocks) == null, "fromRing : tampon nul -> null");

        // liaison à la tentative
        WakeClip clip = new WakeClip();
        short[] a = ramp(10);
        clip.put("t1", a);
        eq(clip.take("t2") == null, "autre tentative : rien");
        eq(clip.take("") == null, "identifiant vide : rien");
        eq(clip.take(null) == null, "identifiant nul : rien");
        eq(clip.take("t1") == a, "bonne tentative : le clip");
        eq(clip.take("t1") == null, "un seul usage");
        clip.put("t3", a);
        clip.put("t4", ramp(3));
        eq(clip.take("t3") == null && clip.take("t4").length == 3, "le dernier put remplace");
        clip.put("t5", a);
        clip.clear();
        eq(clip.take("t5") == null, "clear");
        clip.put("", a);
        eq(clip.take("") == null, "put sans identifiant : rien retenu");
        clip.put("t6", new short[0]);
        eq(clip.take("t6") == null, "put d'un clip vide : rien retenu");

        // bout en bout avec SpeakerGate : commande courte = mot d'éveil + commande, longueur exacte
        Fake fake = new Fake();
        SpeakerPrint print = new SpeakerPrint(new float[] {1, 0, 0, 0}, 8, 0.5, 0.6, 1L);
        java.util.List<String> log = new java.util.ArrayList<>();
        SpeakerGate gate = new SpeakerGate(() -> true, () -> print, fake, log::add);
        int postMs = 320;
        int wakeMs = WakeClip.extract(pcm(2000, 1), postMs * 16, WakeClip.MAX_SAMPLES).length / 16;
        eq(wakeMs == 1500, "clip de 1500 ms sur un tampon de 2 s");
        short[] wake = WakeClip.extract(pcm(2000, 1), postMs * 16, WakeClip.MAX_SAMPLES);
        short[] command = pcm(postMs + 900, 1);   // préambule 320 ms + 900 ms de parole
        Verdict v = gate.check(wake, command, false);
        eq(v == Verdict.VERIFIED && fake.lengths.get(0) == (wakeMs + postMs + 900) * 16,
                "réunion = clip + commande, sans recouvrement");
        eq(fake.lengths.size() == 2 && fake.lastLength == command.length, "puis la commande seule, mesurée à part");
        eq(log.size() == 1 && log.get(0).contains("reunion"), "journal : segment réunion");
        // défaut relevé : bon mot d'éveil (1,5 s) + commande courte d'une autre voix : refusée
        eq(gate.check(wake, pcm(postMs + 600, 2), false) == Verdict.REJECT, "mot d'éveil du bon locuteur + autre voix : refus");
        // sans clip : la commande courte (1220 ms) suffit encore à juger (>= JUDGE_MIN_MS) mais seule
        gate.check(null, command, false);
        eq(fake.lastLength == command.length, "sans clip : la commande seule");
        // autre voix sur la commande courte : refus
        short[] other = pcm(1220, 2);
        short[] wakeOther = pcm(1500, 2);
        eq(gate.check(wakeOther, other, false) == Verdict.REJECT, "autre voix : refus");
        eq(gate.check(wakeOther, other, true) == Verdict.BYPASS, "autre voix, écran déverrouillé devant : passage");

        System.out.println(failures == 0 ? "WakeClipCheck : " + cases + " cas OK" : "WakeClipCheck : " + failures + " échec(s) sur " + cases);
        if (failures != 0) {
            System.exit(1);
        }
    }
}
