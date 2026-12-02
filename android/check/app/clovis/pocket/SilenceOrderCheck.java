package app.clovis.pocket;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Banc PC (java pur, B1 du cahier 1.66) de {@link SilenceOrder} : constantes égales au contrat
 * tests/fixtures/silence_contract.json (lu, jamais écrit), les 40 cas du contrat, nom libre, variantes de dictée,
 * « chuuut » par motif, fenêtre oui / non. Usage : SilenceOrderCheck &lt;dossier des fixtures&gt;. Sortie 0 = tout est bon.
 */
public final class SilenceOrderCheck {
    private static int failures;

    public static void main(String[] args) throws Exception {
        Path file = Paths.get(args[0], "silence_contract.json");
        Map<?, ?> contract = (Map<?, ?>) BridgeJson.parse(Files.readAllBytes(file));
        expect("constantes : max_words", num(contract.get("max_words")) == SilenceOrder.MAX_WORDS);
        expect("constantes : max_useful", num(contract.get("max_useful")) == SilenceOrder.MAX_USEFUL);
        expect("constantes : phrases égales au contrat", strings(contract.get("phrases")).equals(SilenceOrder.PHRASES));
        expect("constantes : renforts de tête égaux au contrat", strings(contract.get("heads")).equals(SilenceOrder.HEADS));
        expect("constantes : renforts de queue égaux au contrat", strings(contract.get("tails")).equals(SilenceOrder.TAILS));

        List<?> cases = (List<?>) contract.get("cases");
        expect("contrat : 40 cas", cases.size() == 40);
        for (Object o : cases) {
            Map<?, ?> c = (Map<?, ?>) o;
            String text = (String) c.get("text");
            WakeName name = WakeName.parse((String) c.get("name"));
            boolean want = "silence".equals(c.get("expected"));
            // la phrase entière : le nom est retiré comme mot d'appel (l'app passe ce qui suit le nom, c'est un sous-cas)
            boolean got = name != null && SilenceOrder.matches(text, name);
            expect("cas « " + text + " » (" + c.get("expected") + ")", name != null && got == want);
        }

        WakeName pegase = WakeName.parse("Pégase");
        expect("nom libre : « Pégase, tais-toi »", pegase != null && SilenceOrder.matches("Pégase, tais-toi", pegase));
        expect("nom libre : « Hey Pégase, silence »", SilenceOrder.matches("Hey Pégase, silence", pegase));
        expect("nom libre : « Jarvis, tais-toi » reste un mot d'appel", SilenceOrder.matches("Jarvis, tais-toi", pegase));
        expect("nom libre : « Pégase, stop » n'est pas du silence", !SilenceOrder.matches("Pégase, stop", pegase));
        expect("nom null : comme Jarvis", SilenceOrder.matches("silence", null));
        expect("vide : non", !SilenceOrder.matches("", WakeName.DEFAULT) && !SilenceOrder.matches(null, WakeName.DEFAULT));
        for (String v : new String[] {"tes toi", "t'es toi", "tait toi", "chute", "chhut", "silences", "si lence", "ta gueul",
            "ferme la toi", "shot up", "chut chut", "silence silence", "chuuuut", "chhhuutt", "chuute"}) {
            expect("variante « " + v + " »", SilenceOrder.matches(v, WakeName.DEFAULT));
        }
        expect("chuuut par motif (pas dans la liste)", !SilenceOrder.PHRASES.contains("chuuuuut")
                && SilenceOrder.matches("chuuuuut", WakeName.DEFAULT));
        for (String n : new String[] {"c'est toi", "silencieux", "ferme", "veille", "mets le téléphone en silence",
            "chut chut chut", "tu te tais", "mets une alarme et tais-toi", "une veille", "ta queue", "t étais"}) {
            boolean expected = n.equals("veille");     // « veille » seul est une formule du contrat
            expect("pas un ordre : « " + n + " »", SilenceOrder.matches(n, WakeName.DEFAULT) == expected);
        }
        expect("9 mots : non", !SilenceOrder.matches("silence silence silence silence silence silence silence silence silence",
                WakeName.DEFAULT));

        // fenêtre oui / non (grammaire fermée)
        expect("grammaire : « silence »", SilenceOrder.grammarSilence("silence"));
        expect("grammaire : « chut »", SilenceOrder.grammarSilence("chut"));
        expect("grammaire : « tais toi »", SilenceOrder.grammarSilence("tais toi"));
        expect("grammaire : « jarvis [unk] gueule »", SilenceOrder.grammarSilence("jarvis [unk] gueule"));
        expect("grammaire : « toi » seul non", !SilenceOrder.grammarSilence("toi"));
        expect("grammaire : « oui silence » non", !SilenceOrder.grammarSilence("oui silence"));
        expect("grammaire : « non » non", !SilenceOrder.grammarSilence("non"));
        expect("grammaire : « non tais toi » et « stop chut » oui (revue 1.66)", SilenceOrder.grammarSilence("non tais toi")
                && SilenceOrder.grammarSilence("stop chut") && SilenceOrder.grammarSilence("stop")
                && SilenceOrder.grammarSilence("arrête"));
        expect("grammaire : « annule », « non toi », « oui stop » non", !SilenceOrder.grammarSilence("annule")
                && !SilenceOrder.grammarSilence("non toi") && !SilenceOrder.grammarSilence("oui stop"));
        expect("grammaire : vide / null / [unk] non", !SilenceOrder.grammarSilence("") && !SilenceOrder.grammarSilence(null)
                && !SilenceOrder.grammarSilence("[unk]"));
        expect("grammaire : nom libre ignoré", SilenceOrder.grammarSilence("pégase silence", pegase));

        System.out.println(failures == 0 ? "SilenceOrderCheck OK" : "SilenceOrderCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static int num(Object o) {
        return ((Number) o).intValue();
    }

    private static List<String> strings(Object o) {
        List<String> out = new ArrayList<>();
        for (Object x : (List<?>) o) {
            out.add((String) x);
        }
        return out;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
