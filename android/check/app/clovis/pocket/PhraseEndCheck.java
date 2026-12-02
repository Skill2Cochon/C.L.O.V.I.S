package app.clovis.pocket;

/**
 * Banc PC (java pur) de {@link PhraseEnd} (1.28, 1.29) : patience de fin de phrase. usage : PhraseEndCheck
 */
public final class PhraseEndCheck {
    private static final long CHUNK_MS = 80;
    private static final PhraseEnd.Patience N = PhraseEnd.Patience.NORMALE;
    private static final PhraseEnd.Patience C = PhraseEnd.Patience.COURTE;
    private static final PhraseEnd.Patience L = PhraseEnd.Patience.LONGUE;
    private static int failures;

    public static void main(String[] args) {
        settings();
        simpleChoices();
        suspended();
        startAndNoText();
        slowAndLong();
        invariant();
        lastWords();
        trackers();
        journal();
        replays();
        wordsGrew();
        restarts();
        totalSilence();
        journal129();
        System.out.println(failures == 0 ? "PhraseEndCheck OK" : "PhraseEndCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-74s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean is(PhraseEnd.Choice c, long pauseMs, String rule) {
        return c != null && c.pauseMs == pauseMs && rule.equals(c.rule);
    }

    /** 1 et 2. */
    private static void settings() {
        expect("1. courte / normale / longue reconnues", PhraseEnd.Patience.fromSetting("courte") == C
                && PhraseEnd.Patience.fromSetting("normale") == N && PhraseEnd.Patience.fromSetting("longue") == L);
        boolean refused = true;
        for (String bad : new String[] {"Normale", "", " normale", "rapide", null}) {
            refused &= PhraseEnd.Patience.fromSetting(bad) == null;
        }
        expect("1. « Normale », vide, « normale » avec espace, « rapide », null : refusés", refused);
        expect("2. bases 900 / 1100 / 1600", C.baseMs == 900 && N.baseMs == 1100 && L.baseMs == 1600);
        expect("2. défaut = normale", PhraseEnd.DEFAULT == N);
        expect("2. patience null = normale", is(PhraseEnd.choose(null, 1200, 1200, 300, "pain"), 1100, "base"));
    }

    /** 3, 4, 13, 15. */
    private static void simpleChoices() {
        expect("3. phrase simple : 1100 base", is(PhraseEnd.choose(N, 1200, 1200, 300, "pain"), 1100, "base"));
        expect("4. texte présent mais vide : 1100 base", is(PhraseEnd.choose(N, 1200, 1200, 0, ""), 1100, "base"));
        expect("13. courte + suspens : 2500 (jamais raccourci)",
                is(PhraseEnd.choose(C, 1200, 1200, 0, "à"), 2500, "suspens"));
        expect("13. courte simple : 900", is(PhraseEnd.choose(C, 1200, 1200, 0, "pain"), 900, "base"));
        expect("15. fixed(1000) : 1000 fixe", is(PhraseEnd.fixed(1000), 1000, "fixe"));
    }

    /** 5, 6. */
    private static void suspended() {
        boolean all = true;
        for (String w : new String[] {"à", "et", "de", "pour", "euh", "l'", "qu'", "jusqu'", "hmm"}) {
            all &= is(PhraseEnd.choose(N, 1200, 1200, 0, w), 2500, "suspens");
        }
        expect("5. à, et, de, pour, euh, l', qu', jusqu', hmm : 2500 suspens", all);
        boolean none = true;
        for (String w : new String[] {"il", "tu", "moi", "lui", "a", "où", "qui", "est"}) {
            none &= is(PhraseEnd.choose(N, 1200, 1200, 0, w), 1100, "base");
        }
        expect("6. pronoms, a, où, qui, est : base", none);
        expect("6. suspends(null) et suspends(\"\") : faux", !PhraseEnd.suspends(null) && !PhraseEnd.suspends(""));
    }

    /** 7, 8, 9. */
    private static void startAndNoText() {
        expect("7. parole 160 ms : 2500 debut", is(PhraseEnd.choose(N, 160, 160, 0, "pain"), 2500, "debut"));
        // 1.29 : frontière déplacée de 240 à 480 ms (C4.1).
        boolean start = true;
        for (long v : new long[] {240, 400, 479}) {
            start &= is(PhraseEnd.choose(N, v, v, 0, "pain"), 2500, "debut");
        }
        expect("7. parole 240, 400, 479 ms : 2500 debut", start);
        expect("7. parole 480 ms : 1100 base", is(PhraseEnd.choose(N, 480, 480, 0, "pain"), 1100, "base"));
        expect("7. aucun bloc parlé + « oui » : debut", is(PhraseEnd.choose(N, 0, 0, 0, "oui"), 2500, "debut"));
        expect("8. aucune source de texte : 2500 sans_texte",
                is(PhraseEnd.choose(N, 1200, 1200, 0, null), 2500, "sans_texte"));
        expect("8. parole 100 ms + aucune source : debut d'abord",
                is(PhraseEnd.choose(N, 100, 100, 0, null), 2500, "debut"));
        expect("9. debut avant suspens", is(PhraseEnd.choose(N, 100, 100, 0, "à"), 2500, "debut"));
        expect("9. suspens avant lent", is(PhraseEnd.choose(N, 1200, 1200, 2000, "à"), 2500, "suspens"));
    }

    /** 10, 11, 12. */
    private static void slowAndLong() {
        expect("10. pause interne 600 : 1100 base (égalité)", is(PhraseEnd.choose(N, 1200, 2000, 600, "pain"), 1100, "base"));
        expect("10. pause interne 800 : 1300 lent", is(PhraseEnd.choose(N, 1200, 2000, 800, "pain"), 1300, "lent"));
        expect("10. pause interne 2100 : 2500 lent", is(PhraseEnd.choose(N, 1200, 4000, 2100, "pain"), 2500, "lent"));
        expect("10. pause interne 599 : base", is(PhraseEnd.choose(N, 1200, 2000, 599, "pain"), 1100, "base"));
        expect("11. longue, pause interne 700 : 1600 base", is(PhraseEnd.choose(L, 1200, 2000, 700, "pain"), 1600, "base"));
        expect("11. longue, pause interne 1300 : 1800 lent", is(PhraseEnd.choose(L, 1200, 3000, 1300, "pain"), 1800, "lent"));
        expect("12. étendue 5920 : base", is(PhraseEnd.choose(N, 4000, 5920, 0, "pain"), 1100, "base"));
        expect("12. étendue 6000 : 1500 longue", is(PhraseEnd.choose(N, 4000, 6000, 0, "pain"), 1500, "longue"));
        expect("12. étendue 9000 + pause interne 1400 : 1900 lent",
                is(PhraseEnd.choose(N, 6000, 9000, 1400, "pain"), 1900, "lent"));
        expect("12. étendue 9000 en longue : 1600 base", is(PhraseEnd.choose(L, 6000, 9000, 0, "pain"), 1600, "base"));
    }

    /** 14. */
    private static void invariant() {
        boolean ok = true;
        int cases = 0;
        for (PhraseEnd.Patience p : PhraseEnd.Patience.values()) {
            for (long voiced = 0; voiced <= 4000; voiced += 80) {
                for (long span : new long[] {0, 3000, 6000, 12000}) {
                    for (long pause = 0; pause <= 3000; pause += 80) {
                        for (String w : new String[] {null, "", "pain", "à"}) {
                            PhraseEnd.Choice c = PhraseEnd.choose(p, voiced, span, pause, w);
                            ok &= c.pauseMs >= p.baseMs && c.pauseMs <= PhraseEnd.HOLD_MS;
                            cases++;
                        }
                    }
                }
            }
        }
        expect("14. invariant base ≤ pause ≤ 2500 (" + cases + " cas)", ok);
    }

    /** 16. */
    private static void lastWords() {
        expect("16. « ouvre whatsapp » → whatsapp", "whatsapp".equals(PhraseEnd.lastWord("ouvre whatsapp")));
        expect("16. « dis à » + espace → à", "à".equals(PhraseEnd.lastWord("dis à ")));
        expect("16. espaces seuls → vide", "".equals(PhraseEnd.lastWord("  ")));
        expect("16. null → null", PhraseEnd.lastWord(null) == null);
        expect("16. « Envoie À » → à", "à".equals(PhraseEnd.lastWord("Envoie À")));
        expect("16. « jusqu'à l' » → l'", "l'".equals(PhraseEnd.lastWord("jusqu'à l'")));
        expect("16. « c'est. » → c'est", "c'est".equals(PhraseEnd.lastWord("c'est.")));
        expect("16. « dis-moi » → moi", "moi".equals(PhraseEnd.lastWord("dis-moi")));
        expect("16. apostrophe typographique « l’ » → l'", "l'".equals(PhraseEnd.lastWord("l’")));
    }

    /** 17 à 21. */
    private static void trackers() {
        PhraseEnd.Tracker t = new PhraseEnd.Tracker(N, CHUNK_MS);
        for (long e = 80; e <= 1200; e += CHUNK_MS) {
            t.onVoiced(e);
        }
        expect("17. 15 blocs parlés : 1200 ms de parole", t.voicedMs() == 1200);
        expect("17. pas de décision à 2240 (1040 ms de silence)", !t.needsDecision(2240));
        expect("17. décision à 2320 (1120 ms de silence)", t.needsDecision(2320));
        t.decide("pain");
        expect("17. fin à 2320, pas à 2240", t.ended(2320) && !t.ended(2240) && is(t.choice(), 1100, "base"));
        expect("21. une seule décision par pause", !t.needsDecision(2400));

        PhraseEnd.Tracker gap = new PhraseEnd.Tracker(N, CHUNK_MS);
        for (long e = 80; e <= 800; e += CHUNK_MS) {
            gap.onVoiced(e);
        }
        for (long e = 1600; e <= 2000; e += CHUNK_MS) {
            gap.onVoiced(e);
        }
        // Le cahier écrit « voiced 880 » ; 10 blocs (80..800) + 6 blocs (1600..2000) font 16 × 80 = 1280 ms.
        expect("18. pause interne 720, parole 1280, étendue 2000", gap.longestPauseMs() == 720
                && gap.voicedMs() == 1280 && gap.spanMs() == 2000);

        PhraseEnd.Tracker resume = new PhraseEnd.Tracker(N, CHUNK_MS);
        for (long e = 80; e <= 800; e += CHUNK_MS) {
            resume.onVoiced(e);
        }
        resume.decide("pain");
        resume.onVoiced(2000);
        expect("19. reprise : décision effacée", resume.choice() == null);
        expect("19. reprise : pas de décision tant que le silence < base", !resume.needsDecision(3000)
                && resume.needsDecision(3120));

        PhraseEnd.Tracker words = new PhraseEnd.Tracker(N, CHUNK_MS);
        words.onWords(400);
        expect("20. mots seuls : parole vue, 0 ms parlée", words.speech() && words.voicedMs() == 0
                && words.lastSpeechMs() == 400);
        words.decide("oui");
        expect("20. « oui » pendant le bip : 2500 debut", is(words.choice(), 2500, "debut"));
        words.onVoiced(1600);
        expect("20. bloc parlé après les mots : aucune pause interne", words.longestPauseMs() == 0
                && words.spanMs() == CHUNK_MS);

        PhraseEnd.Tracker silent = new PhraseEnd.Tracker(null, CHUNK_MS);
        expect("21. aucune parole : jamais de décision", !silent.needsDecision(5000) && silent.patience() == N);
        expect("21. aucune décision : jamais de fin", !silent.ended(5000));
    }

    /** 22. */
    private static void journal() {
        String adaptive = PhraseEnd.logPart(new PhraseEnd.Choice(1100, "base"), 1120, N, 400, 1040, 1, 3);
        expect("22. ligne adaptative", adaptive.equals("pause de fin 1120 ms (seuil 1100, règle base, patience normale), "
                + "pause interne max 400 ms, parole 1040 ms, texte lu 1 fois, 3 ms au plus"));
        String other = PhraseEnd.logPart(null, 5000, N, 400, 1040, 0, 0);
        expect("22. ligne adaptative sans silence", other.equals("pause de fin - (règle aucune, patience normale), "
                + "pause interne max 400 ms, parole 1040 ms, texte lu 0 fois, 0 ms au plus"));
        String reply = PhraseEnd.logPart(PhraseEnd.fixed(1000), 1040, null, 0, 320, 0, 0);
        expect("22. ligne fixe (oui/non)", reply.equals("pause de fin 1040 ms (seuil 1000, règle fixe), "
                + "pause interne max 0 ms, parole 320 ms, texte lu 0 fois, 0 ms au plus"));
        expect("22. ligne fixe sans silence", PhraseEnd.logPart(null, 0, null, 0, 0, 0, 0)
                .startsWith("pause de fin - (règle aucune), pause interne max 0 ms"));
        PhraseEnd.Choice secret = PhraseEnd.choose(N, 1200, 1200, 0, "SECRET");
        PhraseEnd.Tracker t = new PhraseEnd.Tracker(N, CHUNK_MS);
        t.onVoiced(800);
        t.decide("SECRET");
        String all = secret.rule + secret + t.choice().rule + t.choice()
                + PhraseEnd.logPart(t.choice(), 1200, N, 0, 80, 1, 1);
        expect("22. aucun mot entendu dans l'étiquette, toString ni le journal", !all.toLowerCase().contains("secret"));
    }

    private static PhraseEnd.Tracker voicedRun(long first, int blocks) {
        PhraseEnd.Tracker t = new PhraseEnd.Tracker(N, CHUNK_MS);
        for (int i = 0; i < blocks; i++) {
            t.onVoiced(first + i * CHUNK_MS);
        }
        return t;
    }

    /** C4.2, C4.3, C4.4 (1.29). */
    private static void replays() {
        PhraseEnd.Tracker night = voicedRun(1120, 3);
        expect("C2. 1 h 12 : 240 ms de parole", night.voicedMs() == 240);
        expect("C2. 1 h 12 : pas de décision à 2320, décision à 2400", !night.needsDecision(2320)
                && night.needsDecision(2400));
        night.decide("");
        expect("C2. 1 h 12 : decide(vide) -> 2500 debut", is(night.choice(), 2500, "debut"));
        expect("C2. 1 h 12 : pas de fin à 3760, fin à 3840", !night.ended(3760) && night.ended(3840));

        PhraseEnd.Tracker evening = voicedRun(480, 3);
        evening.decide("x");
        expect("C3. 23:12:20 : 2500 debut", is(evening.choice(), 2500, "debut"));

        PhraseEnd.Tracker usual = voicedRun(80, 15);
        usual.decide("pain");
        expect("C4. 15 blocs : fin à 2320 en base", is(usual.choice(), 1100, "base") && usual.ended(2320)
                && !usual.ended(2240));
        expect("C4. 6 blocs (480 ms) + « pain » : 1100 base",
                is(PhraseEnd.choose(N, 480, 480, 0, "pain"), 1100, "base"));
        PhraseEnd.Tracker clear = voicedRun(80, 12);
        boolean never = true;
        for (long t = 960; t <= 5000; t += CHUNK_MS) {
            never &= !clear.needsSnapshot(t);
        }
        clear.takeSnapshot("ouvre");          // même forcé, aucune relance n'est possible
        expect("C4. 12 blocs (960 ms) : jamais d'instantané ni de relance", never
                && !clear.restartOnWords(2000, "ouvre whatsapp"));
    }

    /** C4.5. */
    private static void wordsGrew() {
        expect("C5. null d'un côté : faux", !PhraseEnd.wordsGrew(null, "a") && !PhraseEnd.wordsGrew("a", null));
        expect("C5. texte identique : faux", !PhraseEnd.wordsGrew("a", "a") && !PhraseEnd.wordsGrew("a ", "a"));
        expect("C5. deux vides : faux", !PhraseEnd.wordsGrew("", ""));
        expect("C5. texte raccourci : faux", !PhraseEnd.wordsGrew("ouvre whatsapp", "ouvre"));
        expect("C5. texte corrigé : faux", !PhraseEnd.wordsGrew("ouvre", "ouvrons"));
        expect("C5. texte qui grandit : vrai", PhraseEnd.wordsGrew("ouvre", "ouvre whatsapp"));
        expect("C5. vide puis un mot : vrai", PhraseEnd.wordsGrew("", "bonjour"));
    }

    /** C4.6. */
    private static void restarts() {
        PhraseEnd.Tracker t = voicedRun(1120, 6);          // dernier bloc à 1520, 480 ms
        expect("C6. pas d'instantané avant 400 ms de silence", !t.needsSnapshot(1840));
        expect("C6. instantané à 400 ms de silence", t.needsSnapshot(1920));
        t.takeSnapshot("ouvre");
        expect("C6. plus d'instantané après takeSnapshot", !t.needsSnapshot(2000));
        t.onVoiced(2000);
        expect("C6. onVoiced réarme l'instantané", !t.needsSnapshot(2320) && t.needsSnapshot(2400));

        PhraseEnd.Tracker r = voicedRun(1120, 6);
        r.takeSnapshot("ouvre");
        boolean first = r.restartOnWords(2640, "ouvre le");
        expect("C6. relance : choice null, voicedMs inchangé, 1 relance", first && r.choice() == null
                && r.voicedMs() == 480 && r.restarts() == 1);
        r.takeSnapshot("ouvre le");
        boolean same = r.restartOnWords(3000, "ouvre le");
        r.decide("le");
        expect("C6. texte identique : pas de relance, decide s'applique", !same && r.restarts() == 1
                && is(r.choice(), 2500, "suspens"));

        PhraseEnd.Tracker three = voicedRun(1120, 6);
        three.takeSnapshot("a");
        boolean one = three.restartOnWords(1700, "a b");
        three.takeSnapshot("a b");
        boolean two = three.restartOnWords(1800, "a b c");
        three.takeSnapshot("a b c");
        boolean third = three.restartOnWords(1900, "a b c d");
        expect("C6. 3e relance refusée", one && two && !third && three.restarts() == 2
                && !three.needsSnapshot(3000));
    }

    /** Simule une capture : relances acceptées au plus `grow` fois (texte qui grandit), puis texte figé. Rend la fin. */
    private static long simulate(PhraseEnd.Tracker t, long lastVoiced, int grow, boolean[] lateRestart) {
        String text = "ouvre";
        int grown = 0;
        for (long now = lastVoiced + CHUNK_MS; now <= lastVoiced + 10_000; now += CHUNK_MS) {
            if (t.needsSnapshot(now)) {
                t.takeSnapshot(text);
            }
            if (t.needsDecision(now)) {
                String raw = grown < grow ? text + " mot" : text;
                if (t.restartOnWords(now, raw)) {
                    grown++;
                    text = raw;
                    lateRestart[0] |= now - lastVoiced >= PhraseEnd.HOLD_MS;
                } else {
                    t.decide(PhraseEnd.lastWord(raw));
                }
            }
            if (t.ended(now)) {
                return now;
            }
        }
        return Long.MAX_VALUE;
    }

    /** C4.7 et C4.8 : jamais plus de 2 500 ms (+ 80) de silence depuis le dernier bloc de voix. */
    private static void totalSilence() {
        PhraseEnd.Tracker t = voicedRun(1120, 6);
        String[] texts = {"ouvre", "ouvre le", "ouvre le salon"};
        int step = 0;
        boolean late = false;
        long end = -1;
        for (long now = 1600; now <= 6000; now += CHUNK_MS) {
            if (t.needsSnapshot(now)) {
                t.takeSnapshot(texts[Math.min(step, texts.length - 1)]);
            }
            if (t.needsDecision(now)) {
                String raw = texts[Math.min(step + 1, texts.length - 1)];
                if (t.restartOnWords(now, raw)) {
                    step++;
                    late |= now - 1520 >= PhraseEnd.HOLD_MS;
                } else {
                    t.decide(PhraseEnd.lastWord(raw));
                }
            }
            if (t.ended(now)) {
                end = now;
                break;
            }
        }
        expect("C7. deux relances acceptées sur un texte qui grandit", t.restarts() == 2 && !late);
        expect("C7. fin au premier bloc >= 4020 (4080)", end == 4080);
        boolean noneBefore = true;
        for (long now = 1600; now < 1520 + PhraseEnd.HOLD_MS; now += 20) {
            noneBefore &= !t.ended(now);
        }
        expect("C7. ended faux pour tout t < 4020", noneBefore);
        expect("C7. endChoice(4080) = 2500 plafond", is(t.endChoice(4080), 2500, "plafond"));
        PhraseEnd.Tracker r = voicedRun(1120, 6);
        r.takeSnapshot("ouvre");
        expect("C7. relance refusée dès 2500 ms de silence", !r.restartOnWords(4020, "ouvre le")
                && !r.restartOnWords(4080, "ouvre le") && r.restartOnWords(4000, "ouvre le"));

        boolean bounded = true;
        boolean noLate = true;
        boolean invariant = true;
        int cases = 0;
        for (int grow = 0; grow <= 2; grow++) {
            for (int blocks = 1; blocks <= 11; blocks++) {
                PhraseEnd.Tracker g = voicedRun(1120, blocks);
                long last = 1120 + (blocks - 1) * CHUNK_MS;
                boolean[] lateRestart = {false};
                long finish = simulate(g, last, grow, lateRestart);
                bounded &= finish != Long.MAX_VALUE && finish - last <= PhraseEnd.HOLD_MS + CHUNK_MS;
                noLate &= !lateRestart[0];
                PhraseEnd.Choice c = g.endChoice(finish);
                invariant &= c != null && c.pauseMs >= N.baseMs && c.pauseMs <= PhraseEnd.HOLD_MS;
                cases++;
            }
        }
        expect("C7. 0 à 2 relances, 1 à 11 blocs : fin <= 2580 ms après le dernier bloc (" + cases + " cas)",
                bounded && noLate);
        expect("C8. invariant base <= pause <= 2500 à la fin, relances comprises", invariant);
    }

    /** C4.9. */
    private static void journal129() {
        String line = PhraseEnd.logPart(new PhraseEnd.Choice(2500, "plafond"), 2560, N, 0, 480, 3, 2, 1,
                PhraseEnd.tailClass("zzz"), 480);
        expect("C9. mots en pause 1 fois, texte au silence présent, étendue 480 ms",
                line.contains("mots en pause 1 fois") && line.contains("texte au silence présent")
                        && line.contains("étendue 480 ms"));
        expect("C9. même début que la ligne à 7 arguments", line.startsWith(PhraseEnd.logPart(
                new PhraseEnd.Choice(2500, "plafond"), 2560, N, 0, 480, 3, 2)));
        expect("C9. tailClass null / blanc / x : absent / vide / présent", "absent".equals(PhraseEnd.tailClass(null))
                && "vide".equals(PhraseEnd.tailClass(" ")) && "présent".equals(PhraseEnd.tailClass("x")));
        expect("C9. aucun texte reconnu dans la ligne", !line.contains("zzz"));
    }
}
