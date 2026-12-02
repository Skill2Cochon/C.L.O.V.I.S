package app.clovis.pocket;

import java.util.Arrays;
import java.util.List;

/** Banc PC de {@link WakeRecall} (1.81, défaut D) : quand on vérifie, quand on rouvre. */
public final class WakeRecallCheck {
    private static int failures;

    public static void main(String[] args) {
        expect("D1. capture courte avec audio : on vérifie", WakeRecall.check(true, 900, false, false, false));
        expect("D1. limite 1 600 ms comprise", WakeRecall.check(true, 1600, false, false, false));
        expect("D1. 1 601 ms : vraie phrase, pas de vérification", !WakeRecall.check(true, 1601, false, false, false));
        expect("D1. pas d'audio (capture longue) : non", !WakeRecall.check(false, 900, false, false, false));
        expect("D1. parole non mesurée (-1) ou nulle : non", !WakeRecall.check(true, -1, false, false, false)
                && !WakeRecall.check(true, 0, false, false, false));
        expect("D1. capture manuelle : jamais", !WakeRecall.check(true, 900, true, false, false));
        expect("D1. carte en attente de verdict : jamais", !WakeRecall.check(true, 900, false, true, false));
        expect("D1. déjà rouvert une fois de suite : non", !WakeRecall.check(true, 900, false, false, true));

        // D2 : VRAIS jetons de l'étage 2 (grammaire fermée : nom, appels, leurres, « [unk] » pour tout le reste).
        WakeName jarvis = WakeName.DEFAULT;
        expect("D2. hey + jarvis : rappel", WakeRecall.nameOnly(true, words("hey", "jarvis"), jarvis));
        expect("D2. jarvis seul : rappel", WakeRecall.nameOnly(true, words("jarvis"), jarvis));
        expect("D2. hey + jarvis + [unk] (« Hey Jarvis, mets la musique ») : non",
                !WakeRecall.nameOnly(true, words("hey", "jarvis", "[unk]"), jarvis));
        expect("D2. [unk] + jarvis : non", !WakeRecall.nameOnly(true, words("[unk]", "jarvis"), jarvis));
        expect("D2. leurre + jarvis : non", !WakeRecall.nameOnly(true, words("jardin", "jarvis"), jarvis)
                && !WakeRecall.nameOnly(true, words("hey", "avis", "jarvis"), jarvis));
        expect("D2. jarvis + [unk] (« jarvis stop ») : non", !WakeRecall.nameOnly(true, words("jarvis", "[unk]"), jarvis));
        expect("D2. [unk] partout : non", !WakeRecall.nameOnly(true, words("[unk]"), jarvis)
                && !WakeRecall.nameOnly(true, words("[unk]", "[unk]"), jarvis)
                && !WakeRecall.nameOnly(true, words("[unk]", "jarvis", "[unk]"), jarvis));
        expect("D2. tout autre mot bloque", !WakeRecall.nameOnly(true, words("jarvis", "quelle", "heure"), jarvis)
                && !WakeRecall.nameOnly(true, words("oui", "jarvis"), jarvis));
        expect("D2. le nom doit finir : jarvis hey / hey seul : non", !WakeRecall.nameOnly(true, words("jarvis", "hey"), jarvis)
                && !WakeRecall.nameOnly(true, words("hey"), jarvis));
        expect("D2. deux appels : non", !WakeRecall.nameOnly(true, words("hey", "hey", "jarvis"), jarvis));
        expect("D2. refusé par l'étage 2 : non", !WakeRecall.nameOnly(false, words("hey", "jarvis"), jarvis));
        expect("D2. rien entendu : non", !WakeRecall.nameOnly(true, words(), jarvis) && !WakeRecall.nameOnly(true, null, jarvis));
        expect("D2. mots vides ignorés, casse ignorée", WakeRecall.nameOnly(true, words("", "Hey", " ", "JARVIS"), jarvis));
        expect("D2. autres graphies de l'appel : hé, eh, et", WakeRecall.nameOnly(true, words("hé", "jarvis"), jarvis)
                && WakeRecall.nameOnly(true, words("eh", "jarvis"), jarvis) && WakeRecall.nameOnly(true, words("et", "jarvis"), jarvis));
        expect("D2. nom null : Jarvis", WakeRecall.nameOnly(true, words("hey", "jarvis"), null));
        WakeName pegase = WakeName.parse("Pégase");
        expect("D2. nom libre analysé", pegase != null && !pegase.isDefault);
        expect("D2. autre nom : hey + nom, nom seul ; jarvis n'est plus le nom", WakeRecall.nameOnly(true, words("hey", "pégase"), pegase)
                && WakeRecall.nameOnly(true, words("pegase"), pegase) && !WakeRecall.nameOnly(true, words("hey", "jarvis"), pegase)
                && !WakeRecall.nameOnly(true, words("hey", "pégase", "[unk]"), pegase));

        // D5 : le texte libre de la capture doit dire le nom, sinon aucune passe.
        expect("D5. texte libre avec le nom : oui", WakeRecall.mentionsName("hey jarvis", jarvis)
                && WakeRecall.mentionsName("Jarvis", jarvis) && WakeRecall.mentionsName("dis jarvis, mets la musique", null));
        expect("D5. sans le nom : non", !WakeRecall.mentionsName("mets la musique", jarvis) && !WakeRecall.mentionsName("", jarvis)
                && !WakeRecall.mentionsName("   ", jarvis) && !WakeRecall.mentionsName(null, jarvis));
        expect("D5. sans accents ni casse (nom libre)", WakeRecall.mentionsName("HEY PEGASE", pegase)
                && WakeRecall.mentionsName("hey pégase", pegase) && !WakeRecall.mentionsName("hey jarvis", pegase));

        expect("D3. rouvre seulement si accepté ET nom seul", WakeRecall.reopen(true, true) && !WakeRecall.reopen(true, false)
                && !WakeRecall.reopen(false, true) && !WakeRecall.reopen(false, false));
        expect("D3. ligne de journal figée", "dictée : rappel par le mot d'éveil, micro rouvert".equals(WakeRecall.LINE));
        // decide : vérifie, rejoue l'étage 2, journalise
        short[] audio = new short[16000];
        java.util.List<String> lines = new java.util.ArrayList<>();
        int[] calls = {0};
        expect("D4. accepté + nom seul : vrai, une ligne figée, un appel", WakeRecall.decide(audio, 900, false, false, false, true,
                a -> { calls[0]++; return a == audio; }, lines::add) && calls[0] == 1 && lines.equals(java.util.List.of(WakeRecall.LINE)));
        lines.clear();
        expect("D4. étage 2 refuse : faux, rien de journalisé", !WakeRecall.decide(audio, 900, false, false, false, true,
                a -> false, lines::add) && lines.isEmpty());
        calls[0] = 0;
        expect("D4. capture longue / manuelle / carte / déjà rouvert : l'étage 2 n'est même pas rejoué",
                !WakeRecall.decide(audio, 2000, false, false, false, true, a -> { calls[0]++; return true; }, lines::add)
                        && !WakeRecall.decide(audio, 900, true, false, false, true, a -> { calls[0]++; return true; }, lines::add)
                        && !WakeRecall.decide(audio, 900, false, true, false, true, a -> { calls[0]++; return true; }, lines::add)
                        && !WakeRecall.decide(audio, 900, false, false, true, true, a -> { calls[0]++; return true; }, lines::add)
                        && !WakeRecall.decide(null, 900, false, false, false, true, a -> { calls[0]++; return true; }, lines::add)
                        && calls[0] == 0 && lines.isEmpty());
        expect("D4. le texte libre ne dit pas le nom : aucune passe, rien de journalisé",
                !WakeRecall.decide(audio, 900, false, false, false, false, a -> { calls[0]++; return true; }, lines::add)
                        && calls[0] == 0 && lines.isEmpty());
        expect("D4. exception : faux, comportement d'avant, classe seulement dans le journal", !WakeRecall.decide(audio, 900, false,
                false, false, true, a -> { throw new IllegalStateException("mot entendu"); }, lines::add)
                && lines.equals(java.util.List.of("dictée : rappel non vérifié (IllegalStateException)")));
        lines.clear();
        expect("D4. erreur de liaison : même traitement", !WakeRecall.decide(audio, 900, false, false, false, true,
                a -> { throw new NoClassDefFoundError("x"); }, lines::add) && lines.size() == 1);
        System.out.println(failures == 0 ? "WakeRecallCheck OK" : "WakeRecallCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static List<String> words(String... items) {
        return Arrays.asList(items);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
