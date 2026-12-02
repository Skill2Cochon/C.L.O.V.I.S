package app.clovis.pocket;

/**
 * Banc d'essai PC (hors APK) de {@link LevelMeter} : conversions perceptives, plancher de bruit, lissage, cadence de
 * 15 par seconde, maintien en vie, zéro final, détection d'une mesure morte et enveloppe des mots. Horloge factice.
 * usage : LevelMeterCheck
 */
public final class LevelMeterCheck {
    private static int failures;

    public static void main(String[] args) {
        conversions();
        noiseFloor();
        smoothing();
        rate();
        keepAliveAndZero();
        deadMeasurement();
        words();
        measureRetry();
        sharedRate();
        System.out.println(failures == 0 ? "LevelMeterCheck OK" : "LevelMeterCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-70s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) < 1e-3;
    }

    private static void conversions() {
        expect("pic 0 → 0", LevelMeter.fromPeak16(0) == 0);
        expect("pic 32767 → 1", near(LevelMeter.fromPeak16(32767), 1));
        expect("pic 32768 (Short.MIN_VALUE) → 1", near(LevelMeter.fromPeak16(32768), 1));
        expect("pic au-delà de 32768 borné à 1", near(LevelMeter.fromPeak16(100000), 1));
        expect("pic 70 (silence mesuré sur le téléphone d'essai) → 0", LevelMeter.fromPeak16(70) == 0);
        double voice = LevelMeter.fromPeak16(1500);
        expect("pic 1500 (voix au téléphone d'essai) entre 0,3 et 0,8", voice > 0.3 && voice < 0.8);
        expect("croissant : 500 < 2000 < 8000", LevelMeter.fromPeak16(500) < LevelMeter.fromPeak16(2000)
                && LevelMeter.fromPeak16(2000) < LevelMeter.fromPeak16(8000));
        // échelle perceptive : doubler l'amplitude ajoute un pas constant (6 dB), pas un facteur 2
        double step1 = LevelMeter.fromPeak16(2000) - LevelMeter.fromPeak16(1000);
        double step2 = LevelMeter.fromPeak16(8000) - LevelMeter.fromPeak16(4000);
        expect("perceptif : même pas pour chaque doublement", near(step1, step2));
        expect("rmsdB -2 → 0", LevelMeter.fromRmsDb(-2f) == 0);
        expect("rmsdB 10 → 1", near(LevelMeter.fromRmsDb(10f), 1));
        expect("rmsdB 4 → 0,5", near(LevelMeter.fromRmsDb(4f), 0.5));
        expect("rmsdB très négatif → 0", LevelMeter.fromRmsDb(-50f) == 0);
        expect("rmsdB NaN → 0", LevelMeter.fromRmsDb(Float.NaN) == 0);
        expect("millibels -9600 (plancher) → 0", LevelMeter.fromMillibels(-9600) == 0);
        expect("millibels -1000 → 1", near(LevelMeter.fromMillibels(-1000), 1));
        expect("millibels 0 borné à 1", near(LevelMeter.fromMillibels(0), 1));
        expect("millibels -3500 → 0,5", near(LevelMeter.fromMillibels(-3500), 0.5));
        expect("bornes inversées → 0", LevelMeter.fromDb(5, 10, 0) == 0);
        short[] chunk = {0, -12, 300, Short.MIN_VALUE, 5};
        expect("peakOf compte Short.MIN_VALUE comme 32768", LevelMeter.peakOf(chunk, chunk.length) == 32768);
        expect("peakOf respecte la longueur", LevelMeter.peakOf(chunk, 3) == 300);
        expect("peakOf longueur trop grande bornée", LevelMeter.peakOf(new short[] {7}, 10) == 7);
    }

    private static void noiseFloor() {
        expect("sous le plancher de bruit → 0", LevelMeter.fromDb(-59, -60, 0) == 0);
        expect("au-dessus du plancher → valeur", LevelMeter.fromDb(-50, -60, 0) > 0);
        LevelMeter m = new LevelMeter();
        boolean silent = true;
        for (long t = 0; t < 2000; t += 80) {
            silent &= Double.isNaN(m.offer(0.02, t));
        }
        expect("bruit faible continu : rien n'est transmis", silent);
        expect("rien transmis : aucun zéro final", !m.finish());
    }

    private static void smoothing() {
        LevelMeter m = new LevelMeter();
        double first = m.offer(0.9, 0);
        expect("premier son transmis tout de suite", near(first, 0.9));
        double up = new LevelMeter().offer(0, 0);
        expect("silence initial : rien", Double.isNaN(up));
        LevelMeter rise = new LevelMeter();
        rise.offer(0.5, 0);
        rise.offer(1.0, 80);
        expect("montée rapide : ~95 % du saut en 80 ms", rise.value() > 0.95);
        LevelMeter fall = new LevelMeter();
        fall.offer(1.0, 0);
        fall.offer(0, 80);
        expect("descente lente : encore > 0,6 après 80 ms", fall.value() > 0.6);
        for (long t = 160; t <= 1200; t += 80) {
            fall.offer(0, t);
        }
        expect("descente : ~0 après 1,2 s de silence", fall.value() < LevelMeter.NOISE_FLOOR);
        LevelMeter clamp = new LevelMeter();
        expect("cible > 1 bornée", near(clamp.offer(3, 0), 1));
        LevelMeter nan = new LevelMeter();
        expect("cible NaN = 0 (rien)", Double.isNaN(nan.offer(Double.NaN, 0)));
    }

    private static void rate() {
        LevelMeter m = new LevelMeter();
        int sent = 0;
        // 1 s de valeurs qui changent sans arrêt, une toutes les 10 ms
        for (long t = 0; t < 1000; t += 10) {
            double target = (t / 10) % 2 == 0 ? 0.9 : 0.3;
            if (!Double.isNaN(m.offer(target, t))) {
                sent++;
            }
        }
        expect("au plus 15 envois par seconde (" + sent + ")", sent <= 15 && sent >= 10);
        LevelMeter blocks = new LevelMeter();
        int every80 = 0;
        for (long t = 0; t < 1000; t += 80) {
            if (!Double.isNaN(blocks.offer(t % 160 == 0 ? 0.8 : 0.4, t))) {
                every80++;
            }
        }
        expect("blocs de 80 ms : un envoi par bloc (" + every80 + ")", every80 == 13);
        expect("intervalle minimal = 67 ms", LevelMeter.MIN_INTERVAL_MS == 67);
    }

    private static void keepAliveAndZero() {
        LevelMeter m = new LevelMeter();
        m.offer(0.5, 0);
        boolean quiet = true;
        for (long t = 70; t < 200; t += 70) {
            quiet &= Double.isNaN(m.offer(0.5, t));
        }
        expect("valeur stable : pas renvoyée avant 200 ms", quiet);
        expect("valeur stable : renvoyée à 200 ms (maintien)", !Double.isNaN(m.offer(0.5, 210)));
        LevelMeter z = new LevelMeter();
        z.offer(0.8, 0);
        double last = Double.NaN;
        for (long t = 80; t <= 2000; t += 80) {
            double out = z.offer(0, t);
            if (!Double.isNaN(out)) {
                last = out;
            }
        }
        expect("après un son : la descente finit par transmettre 0", last == 0);
        int zeros = 0;
        for (long t = 2080; t <= 3000; t += 80) {
            if (!Double.isNaN(z.offer(0, t))) {
                zeros++;
            }
        }
        expect("silence après un son : 0 maintenu ~5 fois par seconde (" + zeros + ")", zeros >= 3 && zeros <= 6);
        expect("dernier envoi déjà 0 : pas de zéro final", !z.finish());
        LevelMeter f = new LevelMeter();
        f.offer(0.7, 0);
        expect("arrêt en plein son : zéro final demandé", f.finish());
        expect("zéro final demandé une seule fois", !f.finish());
        expect("après finish : repart de zéro (silence = rien)", Double.isNaN(f.offer(0, 500)));
        double again = f.offer(0.6, 510);
        expect("après finish : un son repart tout de suite (lissé)", !Double.isNaN(again) && again > 0);
    }

    private static void deadMeasurement() {
        expect("mesure au plancher 1,5 s : morte", LevelMeter.measurementLooksDead(-9600, 1500));
        expect("mesure au plancher 1,4 s : on attend", !LevelMeter.measurementLooksDead(-9600, 1400));
        expect("une mesure réelle : vivante", !LevelMeter.measurementLooksDead(-4200, 5000));
        expect("aucune mesure reçue (MIN_VALUE) après 1,5 s : morte",
                LevelMeter.measurementLooksDead(Integer.MIN_VALUE, 1500));
    }

    private static void words() {
        expect("début de mot : sommet", near(LevelMeter.wordEnvelope(0), LevelMeter.WORD_PEAK));
        expect("décroît après le mot", LevelMeter.wordEnvelope(100) < LevelMeter.wordEnvelope(0));
        expect("jamais sous le fond pendant la parole", near(LevelMeter.wordEnvelope(5000), LevelMeter.WORD_REST));
        expect("temps négatif : fond", near(LevelMeter.wordEnvelope(-5), LevelMeter.WORD_REST));
        expect("enveloppe dans 0..1", LevelMeter.WORD_PEAK <= 1 && LevelMeter.WORD_REST >= LevelMeter.NOISE_FLOOR);
    }

    private static void measureRetry() {
        expect("repli tout juste pris : on reste sur le repli", !LevelMeter.retryMeasure(0));
        expect("repli : la mesure retente sa chance après " + LevelMeter.MEASURE_RETRY_PHRASES + " phrases",
                LevelMeter.retryMeasure(LevelMeter.MEASURE_RETRY_PHRASES));
        expect("repli : pas avant", !LevelMeter.retryMeasure(LevelMeter.MEASURE_RETRY_PHRASES - 1));
        expect("retentes bornées (au moins une phrase entre deux)", LevelMeter.MEASURE_RETRY_PHRASES >= 1);
    }

    private static void sharedRate() {
        expect("voix ouverte et récente : le micro se tait", LevelMeter.micYieldsToVoice(true, 50));
        expect("voix fermée : le micro parle", !LevelMeter.micYieldsToVoice(false, 50));
        expect("voix muette depuis 400 ms (sonde figée) : le micro reprend",
                !LevelMeter.micYieldsToVoice(true, LevelMeter.VOICE_HOLD_MS));
        // parole : la voix à 15/s, le micro à 12,5/s ; la page ne doit pas recevoir plus de 15 appels par seconde
        LevelMeter voice = new LevelMeter(), mic = new LevelMeter();
        long lastVoice = Long.MIN_VALUE / 2;
        int sent = 0;
        for (long t = 0; t < 1000; t++) {
            if (t % 65 == 0 && !Double.isNaN(voice.offer((t / 65) % 2 == 0 ? 0.9 : 0.3, t))) {
                sent++;
                lastVoice = t;
            }
            if (t % 80 == 40 && !Double.isNaN(mic.offer((t / 80) % 2 == 0 ? 0.8 : 0.2, t))
                    && !LevelMeter.micYieldsToVoice(true, t - lastVoice)) {
                sent++;
            }
        }
        expect("parole + micro : au plus 15 appels par seconde vers la page (" + sent + ")", sent <= 15);
    }
}
