package app.jarvis.pocket;

/** Banc PC de {@link ListenProbeStats} : niveau max par seconde, médiane, part au-dessus de 1 000, ligne de journal. */
public final class ListenProbeStatsCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        levels();
        summary();
        line();
        System.out.println(failures == 0 ? "ListenProbeStatsCheck OK (" + cases + " cas)"
                : "ListenProbeStatsCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    /** Bloc de 1 280 échantillons à niveau (RMS) constant. */
    private static short[] block(int level) {
        short[] b = new short[ListenTuning.BLOCK_SAMPLES];
        java.util.Arrays.fill(b, (short) level);
        return b;
    }

    /** {@code count} secondes exactes : 16 blocs de 1 000 échantillons (16 000 par seconde à 16 kHz). */
    private static void seconds(ListenProbeStats s, int level, int count) {
        short[] b = new short[1000];
        java.util.Arrays.fill(b, (short) level);
        for (int i = 0; i < count * 16; i++) {
            s.add(b, b.length);
        }
    }

    private static void levels() {
        ListenProbeStats s = new ListenProbeStats();
        expect("vide : aucune seconde", s.secondsSeen() == 0 && s.median() == 0 && s.shareAbove() == 0);
        s.add(block(500), ListenTuning.BLOCK_SAMPLES);
        expect("un bloc : une seconde commencée", s.secondsSeen() == 1);
        expect("niveau = RMS du bloc", s.maxPerSecond()[0] == 500);
        s.add(block(-800), ListenTuning.BLOCK_SAMPLES);
        expect("signe ignoré (RMS)", s.maxPerSecond()[0] == 800);
        s.add(block(300), ListenTuning.BLOCK_SAMPLES);
        expect("maximum gardé dans la seconde", s.maxPerSecond()[0] == 800);
        ListenProbeStats p = new ListenProbeStats();
        short[] half = new short[640];
        java.util.Arrays.fill(half, (short) 1000);
        p.add(half, 640);
        expect("longueur partielle respectée", p.maxPerSecond()[0] == 1000);
        p.add(half, 0);
        expect("longueur zéro ignorée", p.secondsSeen() == 1 && p.maxPerSecond()[0] == 1000);
        ListenProbeStats q = new ListenProbeStats();
        seconds(q, 200, 1);
        seconds(q, 3000, 1);
        expect("deux secondes distinctes", q.secondsSeen() == 2 && q.maxPerSecond()[0] == 200
                && q.maxPerSecond()[1] == 3000);
    }

    private static void summary() {
        ListenProbeStats s = new ListenProbeStats();
        seconds(s, 100, 2);
        seconds(s, 1500, 2);
        expect("quatre secondes", s.secondsSeen() == 4);
        expect("médiane paire = moyenne des deux du milieu", s.median() == 800);
        expect("part au-dessus de 1 000 : 50 %", s.shareAbove() == 50);
        ListenProbeStats e = new ListenProbeStats();
        seconds(e, 1000, 3);
        expect("égal au seuil : pas au-dessus", e.shareAbove() == 0);
        ListenProbeStats odd = new ListenProbeStats();
        seconds(odd, 100, 1);
        seconds(odd, 400, 1);
        seconds(odd, 9000, 1);
        expect("médiane impaire", odd.median() == 400);
        expect("part : 1 sur 3 arrondie vers le bas", odd.shareAbove() == 33);
        expect("niveau le plus haut", odd.peak() == 9000);
    }

    private static void line() {
        ListenProbeStats s = new ListenProbeStats();
        seconds(s, 100, 1);
        seconds(s, 2000, 1);
        String line = s.line("VOICE_RECOGNITION", "haut", "EARPIECE", 3, 2100);
        expect("ligne : source, micro, sortie, mode, durée", line.contains("source=VOICE_RECOGNITION")
                && line.contains("micro=haut") && line.contains("sortie=EARPIECE") && line.contains("mode=3")
                && line.contains("duree_ms=2100"));
        expect("ligne : nombres de niveaux", line.contains("secondes=2") && line.contains("max=2000")
                && line.contains("mediane=1050") && line.contains("au_dessus_1000=50%")
                && line.contains("niveaux=[100,2000]"));
        expect("ligne : une seule ligne", line.indexOf('\n') < 0);
        String hostile = s.line("un texte\nentendu", "bas ; secret", "x=y", 2, 10);
        expect("étiquettes libres assainies (jamais de texte)", hostile.indexOf('\n') < 0 && !hostile.contains(";")
                && !hostile.contains("secret") && !hostile.contains("entendu"));
        ListenProbeStats big = new ListenProbeStats();
        seconds(big, 500, 300);
        String bigLine = big.line("MIC", "bas", "SPEAKER", 3, 300000);
        expect("niveaux plafonnés à 120 secondes", bigLine.contains("secondes=300") && bigLine.contains("...]")
                && bigLine.length() < 1200);
        expect("ligne vide : zéros", new ListenProbeStats().line("MIC", "bas", "SPEAKER", 0, 0)
                .contains("secondes=0"));
    }
}
