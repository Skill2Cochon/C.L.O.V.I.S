package app.jarvis.pocket;

/** Banc PC de {@link SpeakerSession} : 8 phrases, refus des prises courtes ou bruyantes, empreinte et seuil. */
public final class SpeakerSessionCheck {
    private static int failures;
    private static int cases;

    /** Embedder de synthèse : un vecteur proche d'un axe fixe, légèrement bougé à chaque appel. */
    static final class Fake implements SpeakerEmbedder {
        int calls;
        boolean fail;

        @Override
        public float[] embed(short[] pcm) {
            calls++;
            if (fail) {
                return null;
            }
            float[] v = new float[16];
            v[0] = 1;
            v[1 + calls % 5] = 0.15f;
            return v;
        }
    }

    /** Parole simulée : sinus 220 Hz pendant speechMs, bruit blanc jusqu'à totalMs. */
    static short[] take(int totalMs, int speechMs, int amp, int noise, long seed) {
        java.util.Random r = new java.util.Random(seed);
        short[] pcm = new short[totalMs * 16];
        for (int i = 0; i < pcm.length; i++) {
            double v = (r.nextDouble() * 2 - 1) * noise;
            if (i < speechMs * 16) {
                v += amp * Math.sin(2 * Math.PI * 220 * i / 16000.0) * (0.6 + 0.4 * Math.sin(2 * Math.PI * 4 * i / 16000.0));
            }
            pcm[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        return pcm;
    }

    public static void main(String[] args) {
        Fake fake = new Fake();
        SpeakerSession s = new SpeakerSession(fake);
        SpeakerSession.Step court = s.add(take(5000, 1200, 6000, 40, 1));
        expect("prise courte : court, rien compté, aucun calcul", "court".equals(court.state) && s.count() == 0 && fake.calls == 0);
        SpeakerSession.Step bruit = s.add(take(5000, 4200, 6000, 3000, 2));
        expect("prise bruyante : bruit, aucun calcul", "bruit".equals(bruit.state) && s.count() == 0 && fake.calls == 0);
        expect("fin avant 8 : court", "court".equals(s.finish(1).reason) && s.finish(1).print == null);
        for (int i = 1; i <= 8; i++) {
            SpeakerSession.Step st = s.add(take(5000, 4200, 6000, 40, 10 + i));
            expect("prise " + i + " ok", "ok".equals(st.state) && st.count == i);
        }
        SpeakerSession.Step ninth = s.add(take(5000, 4200, 6000, 40, 99));
        expect("9e prise refusée", "long".equals(ninth.state) && s.count() == 8);
        SpeakerSession.Outcome out = s.finish(1234L);
        expect("empreinte après 8", out.print != null && out.print.n == 8 && out.print.dim == 16 && out.print.createdMs == 1234L);
        expect("seuil dans les bornes", out.print != null && out.print.threshold >= 0.45 && out.print.threshold <= 0.55);
        expect("seuil = intra - 0,10 (borné)", out.print != null
                && Math.abs(out.print.threshold - SpeakerDecision.thresholdFor(out.print.intraMin)) < 1e-9);

        Fake dead = new Fake();
        dead.fail = true;
        SpeakerSession t = new SpeakerSession(dead);
        SpeakerSession.Step none = t.add(take(5000, 4200, 6000, 40, 5));
        expect("embedding impossible : pas compté", "bruit".equals(none.state) && t.count() == 0);
        System.out.println(failures == 0 ? "SpeakerSessionCheck OK (" + cases + " cas)"
                : "SpeakerSessionCheck : " + failures + " échec(s)");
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
