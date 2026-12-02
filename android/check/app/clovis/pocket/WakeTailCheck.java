package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Banc PC de {@link WakeTail} (1.81, défaut A) : fin du mot d'éveil effacée de la queue rejouée en tête de la dictée. */
public final class WakeTailCheck {
    private static int failures;

    public static void main(String[] args) {
        List<short[]> tail = blocks(4, 1000);
        List<short[]> backup = deep(tail);

        // Nom fini 200 ms avant la fin : coupe à 5120 - 3200 + 960 = 2880, fondu de 160 échantillons.
        List<short[]> out = WakeTail.clean(tail, 20);
        expect("A1. même nombre de blocs et mêmes tailles", sameShape(tail, out));
        expect("A1. copie : ni la liste ni un bloc ne sont ceux d'origine", out != tail && out.get(0) != tail.get(0));
        expect("A1. l'entrée n'est pas modifiée", equal(tail, backup));
        short[] flat = flat(out);
        expect("A1. zéros jusqu'à nom + 60 ms (échantillon 2879)", allZero(flat, 0, 2880));
        expect("A1. fondu d'entrée de 10 ms : 0, puis rampe croissante", flat[2880] == 0 && flat[2880 + 80] == 500
                && flat[2880 + 159] > 990 && increasing(flat, 2880, 2880 + 160));
        expect("A1. après le fondu : inchangé", unchanged(flat, flat(tail), 3040, 5120));

        // Nom fini à la toute fin : tout est du nom, tout est effacé.
        expect("A2. écart 0 : tout à zéro", allZero(flat(WakeTail.clean(tail, 0)), 0, 5120));
        // Écart 4 cs (40 ms) : nom + 60 ms dépasse la fin : tout à zéro aussi.
        expect("A2. écart 4 cs : tout à zéro (60 ms de marge)", allZero(flat(WakeTail.clean(tail, 4)), 0, 5120));
        // Nom fini avant la queue : rien à effacer, copie conforme (sans fondu).
        List<short[]> early = WakeTail.clean(tail, 40);
        expect("A3. nom fini avant la queue : copie identique", equal(early, tail) && early.get(2) != tail.get(2));
        expect("A3. juste à la limite (écart 38 cs = coupe à 0) : identique", equal(WakeTail.clean(tail, 38), tail));

        // Inconnu (écart négatif) : rien n'est coupé, comportement d'avant la 1.81 ; une copie, jamais les blocs d'origine.
        for (int unknown : new int[] {-1, -7, Integer.MIN_VALUE}) {
            List<short[]> u = WakeTail.clean(tail, unknown);
            expect("A4. écart " + unknown + " : rien n'est coupé, tous les blocs d'origine", equal(u, tail));
            expect("A4. écart " + unknown + " : même forme, copie", sameShape(tail, u) && u.get(3) != tail.get(3)
                    && u != tail);
        }
        expect("A4. queue de 1 bloc, écart inconnu : gardée", equal(WakeTail.clean(blocks(1, 7), -1), blocks(1, 7)));

        // Blocs de tailles inégales : la coupe se fait en échantillons, pas en blocs.
        List<short[]> odd = new ArrayList<>();
        odd.add(filled(1000, 500));
        odd.add(filled(300, 500));
        odd.add(filled(2000, 500));
        List<short[]> oddOut = WakeTail.clean(odd, 10);   // total 3300, coupe 3300 - 1600 + 960 = 2660
        expect("A5. tailles inégales conservées", sameShape(odd, oddOut));
        expect("A5. coupe à l'échantillon 2660", allZero(flat(oddOut), 0, 2660) && flat(oddOut)[2660] == 0
                && flat(oddOut)[3299] > 0);
        // Fondu plus court que le reste : un reste de 100 échantillons seulement.
        List<short[]> shortRest = WakeTail.clean(blocks(1, 1000), 1);   // total 1280, coupe 1280 - 160 + 960 = 2080 > total
        expect("A5. coupe au-delà du total : tout à zéro", allZero(flat(shortRest), 0, 1280));
        List<short[]> tiny = WakeTail.clean(blocks(1, 1000), 6);        // coupe 1280 - 960 + 960 = 1280 : tout à zéro
        expect("A5. coupe pile au total : tout à zéro", allZero(flat(tiny), 0, 1280));
        List<short[]> near = WakeTail.clean(blocks(1, 1000), 7);        // coupe 1280 - 1120 + 960 = 1120 : 160 de fondu
        expect("A5. fondu jusqu'au bout du bloc", flat(near)[1119] == 0 && flat(near)[1279] > 990);
        // Valeurs extrêmes : pas de débordement ni d'inversion de signe.
        List<short[]> loud = blocks(4, Short.MIN_VALUE);
        expect("A6. fondu sur le plus négatif : signe gardé", flat(WakeTail.clean(loud, 20))[2880 + 100] < 0);
        expect("A6. écart énorme : copie identique", equal(WakeTail.clean(tail, Integer.MAX_VALUE), tail));

        // Entrées vides ou nulles.
        expect("A7. null : liste vide", WakeTail.clean(null, 5).isEmpty());
        expect("A7. liste vide : liste vide", WakeTail.clean(new ArrayList<short[]>(), -1).isEmpty());
        expect("A7. bloc nul : bloc vide", WakeTail.clean(Arrays.asList((short[]) null, new short[3]), -1).get(0).length == 0);
        expect("A7. la liste rendue est non modifiable", unmodifiable(out));
        System.out.println(failures == 0 ? "WakeTailCheck OK" : "WakeTailCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean unmodifiable(List<short[]> list) {
        try {
            list.add(new short[1]);
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        }
    }

    private static List<short[]> blocks(int count, int value) {
        List<short[]> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(filled(1280, value));
        }
        return out;
    }

    private static short[] filled(int n, int value) {
        short[] block = new short[n];
        Arrays.fill(block, (short) value);
        return block;
    }

    private static List<short[]> deep(List<short[]> list) {
        List<short[]> out = new ArrayList<>();
        for (short[] block : list) {
            out.add(block.clone());
        }
        return out;
    }

    private static short[] flat(List<short[]> list) {
        int n = 0;
        for (short[] block : list) {
            n += block.length;
        }
        short[] out = new short[n];
        int at = 0;
        for (short[] block : list) {
            System.arraycopy(block, 0, out, at, block.length);
            at += block.length;
        }
        return out;
    }

    private static boolean equal(List<short[]> a, List<short[]> b) {
        return sameShape(a, b) && Arrays.equals(flat(a), flat(b));
    }

    private static boolean sameShape(List<short[]> a, List<short[]> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).length != b.get(i).length) {
                return false;
            }
        }
        return true;
    }

    private static boolean allZero(short[] data, int from, int to) {
        for (int i = from; i < to; i++) {
            if (data[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean unchanged(short[] a, short[] b, int from, int to) {
        return Arrays.equals(Arrays.copyOfRange(a, from, to), Arrays.copyOfRange(b, from, to));
    }

    private static boolean increasing(short[] data, int from, int to) {
        for (int i = from + 1; i < to; i++) {
            if (data[i] < data[i - 1]) {
                return false;
            }
        }
        return true;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
