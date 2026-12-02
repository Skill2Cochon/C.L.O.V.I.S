package app.clovis.pocket;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Banc PC de {@link NotifSeen} (1.69) : fusion, éviction, relecture, tableau JSON. Paquets inventés, aucun contenu. */
public final class NotifSeenCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        merging();
        eviction();
        roundTrip();
        json();
        System.out.println(failures == 0 ? "NotifSeenCheck OK (" + cases + " cas)"
                : "NotifSeenCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }

    private static List<String> keys(Map<String, Integer> m) {
        return Arrays.asList(m.keySet().toArray(new String[0]));
    }

    private static void merging() {
        Map<String, Integer> empty = new LinkedHashMap<>();
        Map<String, Integer> one = NotifSeen.merge(empty, "com.exemple.a", 100, 200);
        expect("ajout", one.size() == 1 && one.get("com.exemple.a") == 100);
        expect("l'entrée n'est pas modifiée", empty.isEmpty());
        Map<String, Integer> two = NotifSeen.merge(one, "com.exemple.b", 101, 200);
        Map<String, Integer> again = NotifSeen.merge(two, "com.exemple.a", 102, 200);
        expect("mise à jour du jour, sans doublon", again.size() == 2 && again.get("com.exemple.a") == 102);
        expect("le paquet mis à jour passe en dernier", keys(again).equals(Arrays.asList("com.exemple.b", "com.exemple.a")));
        expect("paquet invalide : copie inchangée", NotifSeen.merge(two, "pas un paquet", 103, 200).equals(two)
                && NotifSeen.merge(two, null, 103, 200).equals(two));
        expect("table nulle acceptée", NotifSeen.merge(null, "com.exemple.a", 5, 200).size() == 1);
    }

    private static void eviction() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("com.exemple.vieux", 10);
        m.put("com.exemple.milieu", 20);
        m.put("com.exemple.recent", 30);
        Map<String, Integer> next = NotifSeen.merge(m, "com.exemple.neuf", 40, 3);
        expect("au plus max entrées", next.size() == 3);
        expect("le plus ancien est évincé", !next.containsKey("com.exemple.vieux") && next.containsKey("com.exemple.neuf"));
        Map<String, Integer> ties = new LinkedHashMap<>();
        ties.put("com.exemple.un", 7);
        ties.put("com.exemple.deux", 7);
        Map<String, Integer> tied = NotifSeen.merge(ties, "com.exemple.trois", 7, 2);
        expect("à jour égal, le premier rangé part", !tied.containsKey("com.exemple.un") && tied.size() == 2);
        Map<String, Integer> big = new LinkedHashMap<>();
        for (int i = 0; i < 250; i++) {
            big = NotifSeen.merge(big, "com.exemple.app" + i, i, NotifSeen.MAX);
        }
        expect("200 paquets au plus", big.size() == NotifSeen.MAX && !big.containsKey("com.exemple.app0")
                && big.containsKey("com.exemple.app249"));
        expect("max absurde : au moins un", NotifSeen.merge(m, "com.exemple.neuf", 40, 0).size() == 1);
    }

    private static void roundTrip() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("com.exemple.a", 11);
        m.put("com.exemple.b", 12);
        expect("encode puis decode", NotifSeen.decode(NotifSeen.encode(m)).equals(m));
        Map<String, Integer> tolerant = NotifSeen.decode("com.exemple.a=5\nn'importe quoi\n=3\ncom.exemple.b=abc\nmauvais paquet=4\ncom.exemple.c=6\n");
        expect("lignes invalides ignorées", keys(tolerant).equals(Arrays.asList("com.exemple.a", "com.exemple.c")));
        expect("décodage de rien", NotifSeen.decode(null).isEmpty() && NotifSeen.decode("").isEmpty());
        expect("le texte écrit ne contient que des paquets et des jours", NotifSeen.encode(m).equals("com.exemple.a=11\ncom.exemple.b=12\n"));
    }

    private static void json() {
        expect("tableau vide", NotifSeen.jsonArray(Arrays.<String>asList()).equals("[]"));
        expect("tableau", NotifSeen.jsonArray(Arrays.asList("com.exemple.a", "com.exemple.b"))
                .equals("[\"com.exemple.a\",\"com.exemple.b\"]"));
        expect("invalides écartés", NotifSeen.jsonArray(Arrays.asList("x\"y", "com.exemple.a", "", "pas un paquet"))
                .equals("[\"com.exemple.a\"]"));
    }
}
