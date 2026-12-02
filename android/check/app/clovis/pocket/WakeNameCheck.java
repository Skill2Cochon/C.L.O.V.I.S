package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Banc Java pur (lancé par build.sh) du nom libre au réveil (lot 4, A2) : validation du nom, liste proposée, identité
 * stricte avec la 1.24 pour « Jarvis » (grammaires, leurres, décisions), règles pour un autre nom (WakePhrase,
 * WakeDecision, VerdictGrammar, PresenceDecision), auto-test et réglage assistant_name. Aucun modèle, aucun WAV.
 * Code de sortie 1 si un cas échoue.
 */
public final class WakeNameCheck {
    private static final int RATE = WakeDecision.SAMPLE_RATE;
    private static int failures;
    private static int total;

    private WakeNameCheck() {
    }

    public static void main(String[] args) {
        parseCases();
        listCases();
        identityCases();
        phraseCases();
        decisionCases();
        heyCases();
        verdictCases();
        presenceCases();
        selfTestCases();
        settingCases();
        if (failures > 0) {
            System.out.println("WakeNameCheck : " + failures + " échec(s) sur " + total);
            System.exit(1);
        }
        System.out.println("WakeNameCheck : " + total + "/" + total + " OK");
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    private static WakeName name(String text) {
        WakeName parsed = WakeName.parse(text);
        if (parsed == null) {
            throw new IllegalStateException("nom refusé au banc : " + text);
        }
        return parsed;
    }

    private static void parseCases() {
        for (String jarvis : Arrays.asList("Jarvis", "jarvis", " JARVIS ", "Járvis")) {
            expect("« " + jarvis + " » -> défaut", WakeName.parse(jarvis) == WakeName.DEFAULT);
        }
        expect("défaut : un mot « jarvis », aucun leurre propre", WakeName.DEFAULT.words.equals(Collections.singletonList("jarvis"))
                && WakeName.DEFAULT.ownDecoys.isEmpty() && WakeName.DEFAULT.isDefault && !WakeName.DEFAULT.proposed);
        expect("nom libre accepté : Zorglub", "Zorglub".equals(name("zorglub").display) && !name("zorglub").isDefault);
        expect("nom libre en deux mots : « mona lisa »", name("mona lisa").words.equals(Arrays.asList("mona", "lisa"))
                && "Mona Lisa".equals(name("mona lisa").display));
        expect("trait d'union = deux mots", name("Jean-Luc").words.equals(Arrays.asList("jean", "luc")));
        expect("accents gardés dans la grammaire", name("Élodie").words.equals(Collections.singletonList("élodie")));
        expect("nom de la liste sans accents -> proposition", name("pegase").proposed
                && "Pégase".equals(name("pegase").display) && !name("pegase").ownDecoys.isEmpty());
        for (String bad : Arrays.asList(null, "", " ", "a", "Oui", "stop", "Hey", "parle", "et", "Bob\"", "R2D2",
                "Пётр", "un deux trois quatre", "abcdefghijklmnopqrstu", "o'neil", "le chat", "Nova!")) {
            expect("nom refusé : [" + bad + "]", WakeName.parse(bad) == null);
        }
        expect("20 lettres acceptées", WakeName.parse("abcdefghijklmnopqrst") != null);
        // Relecture sécurité 1.25 : un leurre de la grammaire oui / non pris comme nom serait effacé par
        // verdictOf(…, name), et « attends oui » deviendrait un oui. Tous les leurres sont réservés.
        for (String decoy : VerdictGrammar.decoyWords()) {
            if (!"jarvis".equals(decoy)) {
                expect("leurre oui / non réservé : [" + decoy + "]", WakeName.parse(decoy) == null);
                expect("leurre oui / non réservé dans un nom : [" + decoy + " nova]",
                        WakeName.parse(decoy + " nova") == null);
            }
        }
    }

    private static void listCases() {
        List<WakeName> list = WakeNameList.PROPOSED;
        expect("liste : 30 à 50 noms", list.size() >= 30 && list.size() <= 50);
        List<String> seen = new ArrayList<>();
        for (WakeName n : list) {
            String plain = WakeName.plain(n.display);
            expect("liste : jamais « Jarvis » (" + n.display + ")", !"jarvis".equals(plain));
            expect("liste : 2 à 3 syllabes (" + n.display + ")", WakeName.roughSyllables(n.display) >= 2
                    && WakeName.roughSyllables(n.display) <= 3);
            expect("liste : un seul mot, ses leurres (" + n.display + ")", n.words.size() == 1 && n.ownDecoys.size() >= 4
                    && n.proposed);
            expect("liste : relu tel quel (" + n.display + ")", WakeName.parse(n.display) == n);
            expect("liste : aucun doublon (" + n.display + ")", !seen.contains(plain));
            expect("liste : aucun leurre = le nom (" + n.display + ")", !n.ownDecoys.contains(n.words.get(0)));
            seen.add(plain);
        }
        String json = WakeNameList.json();
        expect("JSON de la liste : noms et état du banc", json.startsWith("{\"names\":[{\"name\":\"Hector\"")
                && json.contains("\"bench\":\"non vérifié au banc\"") && !json.toLowerCase().contains("jarvis"));
    }

    /** « Jarvis » : chaque nouvelle méthode rend exactement l'ancienne. */
    private static void identityCases() {
        for (WakeDecision.Mode mode : WakeDecision.Mode.values()) {
            expect("identité : grammaire " + mode.setting, WakeDecision.grammarJson(mode, WakeName.DEFAULT)
                    .equals(WakeDecision.grammarJson(mode)) && WakeDecision.grammarJson(mode, (WakeName) null)
                    .equals(WakeDecision.grammarJson(mode)));
            expect("identité : leurres " + mode.setting, WakeDecision.decoyCount(mode, WakeName.DEFAULT)
                    == WakeDecision.decoyCount(mode));
            expect("identité : formule " + mode.setting, mode.callFor(WakeName.DEFAULT).equals(mode.call));
        }
        expect("identité : grammaire nom = 1.14", WakeDecision.grammarJson(WakeDecision.Mode.NAME, WakeName.DEFAULT)
                .equals(WakeDecision.grammarJson()));
        expect("identité : oui / non", VerdictGrammar.json(WakeName.DEFAULT).equals(VerdictGrammar.json()));
        expect("identité : parle", PresenceDecision.grammarJson(WakeName.DEFAULT).equals(PresenceDecision.grammarJson()));
        List<List<String>> wordSets = Arrays.asList(Arrays.asList("jarvis"), Arrays.asList("[unk]", "jarvis"),
                Arrays.asList("jamais"), Arrays.asList("jarvis", "jarvis"), Arrays.<String>asList());
        List<List<Double>> confSets = Arrays.asList(Arrays.asList(0.69), Arrays.asList(1.0, 0.9), Arrays.asList(1.0),
                Arrays.asList(0.4, 0.8), Arrays.<Double>asList());
        for (int i = 0; i < wordSets.size(); i++) {
            expect("identité : confiance mode nom, cas " + i, WakeDecision.wakeConfidence(wordSets.get(i), confSets.get(i),
                    WakeName.DEFAULT) == WakeDecision.wakeConfidence(wordSets.get(i), confSets.get(i)));
            expect("identité : classe journal, cas " + i, WakeDecision.otherClass(wordSets.get(i), confSets.get(i),
                    WakeName.DEFAULT).equals(WakeDecision.otherClass(wordSets.get(i), confSets.get(i))));
        }
        short[] a = audio(0.80, 1.70);
        List<List<WakeDecision.Word>> heys = Arrays.asList(
                Arrays.asList(w("hey", 0.3, 0.80, 1.05), w("jarvis", 1.0, 1.05, 1.70)),
                Arrays.asList(w("toi", 1.0, 0.4, 0.75), w("et", 0.3, 0.8, 1.0), w("jarvis", 1.0, 1.0, 1.7)),
                Arrays.asList(w("hey", 1.0, 0.8, 1.05), w("jarvis", 0.69, 1.05, 1.7)),
                Arrays.asList(w("hé", 0.3, 0.24, 0.5), w("jarvis", 1.0, 0.5, 1.2)));
        for (int i = 0; i < heys.size(); i++) {
            WakeDecision.HeyVerdict before = WakeDecision.judgeHey(heys.get(i), a);
            WakeDecision.HeyVerdict after = WakeDecision.judgeHey(heys.get(i), a, WakeName.DEFAULT);
            expect("identité : décision hey, cas " + i, before.accepted == after.accepted && before.reason.equals(after.reason));
        }
        for (String t : Arrays.asList("Hey Jarvis, stop", "Jervis allume la lumière", "sur le parvis", "J'arvis ouvre",
                "la télé parle fort Jarvis quelle heure est-il", "", null)) {
            expect("identité : commande [" + t + "]", WakePhrase.commandOf(t, "Jarvis").equals(WakePhrase.commandOf(t))
                    && WakePhrase.commandOf(t, null).equals(WakePhrase.commandOf(t)));
        }
        expect("identité : verdict « jarvis oui »", Boolean.TRUE.equals(VerdictGrammar.verdictOf("jarvis oui", WakeName.DEFAULT)));
    }

    private static void phraseCases() {
        expect("Pégase : commande après le nom", "ouvre WhatsApp".equals(WakePhrase.commandOf("Hey Pégase ouvre WhatsApp", "Pégase")));
        expect("Pégase sans accent", "stop".equals(WakePhrase.commandOf("pegase, stop", "Pégase")));
        expect("Pégase à une lettre près (pégaze)", "stop".equals(WakePhrase.commandOf("pégaze stop", "Pégase")));
        expect("Mona Lisa : deux mots", "quelle heure est-il".equals(WakePhrase.commandOf("Mona Lisa, quelle heure est-il ?",
                "Mona Lisa")));
        expect("nom libre : « Jarvis » n'est plus le nom", WakePhrase.match("Jarvis ouvre la caméra", "Pégase") == null);
        expect("Nova (court) : exact seulement", WakePhrase.match("nova stop", "Nova") != null
                && WakePhrase.match("novo stop", "Nova") == null);
    }

    private static void decisionCases() {
        WakeName pegase = name("Pégase");
        String grammar = WakeDecision.grammarJson(WakeDecision.Mode.NAME, pegase);
        expect("grammaire Pégase : nom, leurres propres et communs, [unk]", grammar.startsWith("[\"pégase\", \"page\"")
                && grammar.contains("\"bonjour\"") && grammar.endsWith("\"[unk]\"]") && !grammar.contains("\"jarvis\""));
        String hey = WakeDecision.grammarJson(WakeDecision.Mode.HEY, pegase);
        expect("grammaire hey Pégase : classe hey + leurres hey", hey.startsWith("[\"hey\", \"hé\", \"eh\", \"et\", \"pégase\"")
                && hey.contains("\"elle\"") && !hey.contains("\"est\"") && !hey.contains("\"mais\""));
        expect("mode nom : pégase 0,70 accepté", WakeDecision.isWakeWord(Arrays.asList("pégase"), Arrays.asList(0.70), pegase));
        expect("mode nom : pégase 0,69 refusé", !WakeDecision.isWakeWord(Arrays.asList("pégase"), Arrays.asList(0.69), pegase));
        expect("mode nom : jarvis ne réveille plus", !WakeDecision.isWakeWord(Arrays.asList("jarvis"), Arrays.asList(1.0), pegase));
        expect("mode nom : leurre seul refusé", !WakeDecision.isWakeWord(Arrays.asList("page"), Arrays.asList(1.0), pegase));
        WakeName mona = name("mona lisa");
        expect("deux mots à la suite : le plus faible compte", WakeDecision.wakeConfidence(Arrays.asList("mona", "lisa"),
                Arrays.asList(0.95, 0.72), mona) == 0.72);
        expect("deux mots séparés : refusé", !WakeDecision.isWakeWord(Arrays.asList("mona", "[unk]", "lisa"),
                Arrays.asList(1.0, 0.5, 1.0), mona));
        expect("un seul des deux mots : refusé", !WakeDecision.isWakeWord(Arrays.asList("lisa"), Arrays.asList(1.0), mona));
        expect("confiance NaN : refusé", !WakeDecision.isWakeWord(Arrays.asList("pégase"), Arrays.asList(Double.NaN), pegase));
        String other = WakeDecision.otherClass(Arrays.asList("page", "pégase"), Arrays.asList(0.8, 0.9), pegase);
        expect("journal : classe du leurre, jamais le mot", other.equals("autre : leurre n° 0 (confiance 0.800)"));
        expect("formules : Hey Pégase / Pégase", "Hey Pégase".equals(WakeDecision.Mode.HEY.callFor(pegase))
                && "Pégase".equals(WakeDecision.Mode.NAME.callFor(pegase)));
    }

    private static void heyCases() {
        WakeName pegase = name("Pégase");
        short[] a = audio(0.80, 1.70);
        expect("hey pégase après un silence : accepté", WakeDecision.acceptsHey(Arrays.asList(w("hey", 0.3, 0.80, 1.05),
                w("pégase", 0.9, 1.05, 1.70)), a, pegase));
        expect("pégase seul : refusé en hey", !WakeDecision.acceptsHey(Arrays.asList(w("pégase", 1.0, 0.8, 1.5)), a, pegase));
        expect("hey jarvis : refusé pour Pégase", !WakeDecision.acceptsHey(Arrays.asList(w("hey", 1.0, 0.80, 1.05),
                w("jarvis", 1.0, 1.05, 1.70)), a, pegase));
        expect("hey pégase 0,69 : refusé", !WakeDecision.acceptsHey(Arrays.asList(w("hey", 1.0, 0.80, 1.05),
                w("pégase", 0.69, 1.05, 1.70)), a, pegase));
        expect("parole juste avant hey : refusé", !WakeDecision.acceptsHey(Arrays.asList(w("hey", 1.0, 0.80, 1.05),
                w("pégase", 1.0, 1.05, 1.70)), audio(0.45, 1.70), pegase));
        expect("hey à 0,24 s : refusé", !WakeDecision.acceptsHey(Arrays.asList(w("hé", 0.3, 0.24, 0.5),
                w("pégase", 1.0, 0.5, 1.2)), audio(0.24, 1.2), pegase));
        WakeName mona = name("mona lisa");
        expect("hey mona lisa : accepté", WakeDecision.acceptsHey(Arrays.asList(w("hey", 0.3, 0.80, 1.0),
                w("mona", 0.9, 1.0, 1.3), w("lisa", 0.8, 1.3, 1.7)), a, mona));
        expect("hey mona (sans lisa) : refusé", !WakeDecision.acceptsHey(Arrays.asList(w("hey", 0.3, 0.80, 1.0),
                w("mona", 0.9, 1.0, 1.3)), a, mona));
        String reason = WakeDecision.judgeHey(Arrays.asList(w("page", 1.0, 0.4, 0.7)), a, pegase).reason;
        expect("journal hey : classe, jamais le mot", reason.contains("leurre n° 0") && !reason.contains("page"));
    }

    private static void verdictCases() {
        WakeName pegase = name("Pégase");
        String json = VerdictGrammar.json(pegase);
        expect("oui / non pour Pégase : le nom remplace jarvis", json.contains("\"pégase\"") && !json.contains("\"jarvis\"")
                && json.contains("\"oui\"") && json.endsWith("\"[unk]\"]"));
        expect("« pégase oui » -> oui", Boolean.TRUE.equals(VerdictGrammar.verdictOf("pégase oui", pegase)));
        expect("« jarvis oui » -> rien pour Pégase", VerdictGrammar.verdictOf("jarvis oui", pegase) == null);
        expect("« pégase non » -> non", Boolean.FALSE.equals(VerdictGrammar.verdictOf("pégase non", pegase)));
        expect("oui peu sûr -> rien", VerdictGrammar.verdictOf("oui", 0.84, pegase) == null);
        expect("croisé : oui des deux côtés", Boolean.TRUE.equals(VerdictGrammar.crossCheck("oui", "pégase oui", 0.9, pegase)));
        expect("croisé : « pas d'accord » libre -> pas de oui", VerdictGrammar.crossCheck("pas d accord", "oui", 0.9,
                pegase) == null);
        for (String decoy : Arrays.asList("attends", "quoi", "puis", "bonjour", "merci", "huit", "nuit", "louis")) {
            expect("« " + decoy + " oui » -> rien pour Pégase", VerdictGrammar.verdictOf(decoy + " oui", pegase) == null);
        }
    }

    private static void presenceCases() {
        WakeName pegase = name("Pégase");
        String json = PresenceDecision.grammarJson(pegase);
        expect("parle pour Pégase : grammaire", json.startsWith("[\"parle\", \"pégase\"") && !json.contains("\"jarvis\""));
        expect("« pégase parle » accepté", PresenceDecision.accepts(Arrays.asList("pégase", "parle"), Arrays.asList(0.9, 0.9),
                false, pegase));
        expect("« jarvis parle » refusé pour Pégase", !PresenceDecision.accepts(Arrays.asList("jarvis", "parle"),
                Arrays.asList(0.9, 0.9), false, pegase));
        expect("« parle » seul, calme : accepté", PresenceDecision.accepts(Arrays.asList("parle"), Arrays.asList(0.9), true, pegase));
        expect("« pégase parle » nom à 0,69 : refusé", !PresenceDecision.accepts(Arrays.asList("pégase", "parle"),
                Arrays.asList(0.69, 0.9), false, pegase));
        expect("identité : « jarvis parle » pour Jarvis", PresenceDecision.accepts(Arrays.asList("jarvis", "parle"),
                Arrays.asList(0.9, 0.9), false, WakeName.DEFAULT));
    }

    private static void selfTestCases() {
        List<String> modes = Arrays.asList("hey", "nom");
        List<Double> eight = Arrays.asList(0.9, 0.8, 0.75, 0.71, 0.70, 0.95, 1.0, 0.2);
        expect("7 sur 8 reconnus, aucun réveil : réussi", EnrollSelfTest.judge("Pégase", eight, 160, 0, modes, true).passed);
        List<Double> six = Arrays.asList(0.9, 0.8, 0.75, 0.71, 0.69, 0.95, 1.0, 0.2);
        EnrollSelfTest.Result failed = EnrollSelfTest.judge("Pégase", six, 160, 0, modes, true);
        expect("6 sur 8 : échoué, découpage proposé", !failed.passed && failed.recognized == 6
                && failed.reason.contains("découpage"));
        expect("un réveil pendant la lecture : échoué", !EnrollSelfTest.judge("Pégase", eight, 160, 1, modes, true).passed);
        expect("aucune fenêtre vérifiée : échoué", !EnrollSelfTest.judge("Pégase", eight, 0, 0, modes, true).passed);
        expect("moins de 8 répétitions : échoué", !EnrollSelfTest.judge("Pégase", eight.subList(0, 7), 160, 0, modes, true).passed);
        expect("NaN ne compte pas", !EnrollSelfTest.recognized(Double.NaN) && EnrollSelfTest.recognized(0.70));
        expect("exigé : 7 pour 8, 9 pour 10", EnrollSelfTest.required(8) == 7 && EnrollSelfTest.required(10) == 9);
        String json = EnrollSelfTest.judge("Pégase", eight, 160, 0, modes, false).erased().toJson();
        expect("JSON de l'auto-test", json.startsWith("{\"state\":\"done\",\"name\":\"Pégase\",\"tested\":true,\"passed\":true,"
                + "\"clips\":8,\"recognized\":7,\"required\":7,\"min_confidence\":0.70,\"confidences\":[0.900,")
                && json.contains("\"reading_windows\":160,\"reading_wakes\":0,\"modes\":[\"hey\",\"nom\"]")
                && json.contains("\"clips_erased\":true"));
        expect("JSON vide : aucun test", EnrollSelfTest.none("Jarvis", "").toJson().contains("\"state\":\"none\""));
        expect("JSON : guillemets échappés", EnrollSelfTest.failed("X", "a\"b", true).toJson().contains("a\\\"b"));
    }

    private static void settingCases() {
        expect("réglage : Jarvis toujours accepté", SettingValues.parseAssistantName("Jarvis", null) == WakeName.DEFAULT);
        expect("réglage : nom non appris refusé", SettingValues.parseAssistantName("Pégase", null) == null
                && SettingValues.parseAssistantName("Pégase", "Jarvis") == null);
        expect("réglage : nom appris accepté (sans accent)", SettingValues.parseAssistantName("pegase", "Pégase") != null);
        expect("réglage : nom invalide refusé", SettingValues.parseAssistantName("Oui", "Oui") == null);
        expect("clé du réglage", "assistant_name".equals(SettingValues.KEY_ASSISTANT_NAME));
    }

    private static WakeDecision.Word w(String text, double conf, double start, double end) {
        return new WakeDecision.Word(text, conf, start, end);
    }

    /** 2 s : bruit faible, parole de {@code from} à {@code to} secondes (même forme que WakeDecisionCheck). */
    private static short[] audio(double from, double to) {
        short[] out = new short[RATE * 2];
        for (int i = 0; i < out.length; i++) {
            double t = (double) i / RATE;
            boolean voiced = t >= from && t < to;
            out[i] = (short) ((i % 2 == 0 ? 20 : -20) + (voiced ? (int) (3000 * Math.sin(i * 0.3)) : 0));
        }
        return out;
    }
}
