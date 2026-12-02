package app.clovis.pocket;

import java.util.Map;

/** Banc PC de {@link ListenWire} : corps des requêtes (noms de champs de clovis/listen.py) et lecture des réponses. */
public final class ListenWireCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        bodies();
        replies();
        System.out.println(failures == 0 ? "ListenWireCheck OK (" + cases + " cas)"
                : "ListenWireCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void bodies() {
        expect("start : corps vide", ListenWire.startBody().equals("{}"));
        expect("abort : corps vide", ListenWire.abortBody().equals("{}"));
        expect("ping / stop : session seule", ListenWire.sessionBody("ab12").equals("{\"session\":\"ab12\"}"));
        String call = ListenWire.textBody("s1", 3, 1500L, "appel_mixte", "both", "bonjour \"toi\"");
        Map<String, Object> m = ListenWire.parseObject(call);
        expect("text : champs exacts", m.keySet().toString().equals("[session, seq, t_ms, source, hearing, text]"));
        expect("text : valeurs", "s1".equals(m.get("session")) && Long.valueOf(3).equals(m.get("seq"))
                && Long.valueOf(1500).equals(m.get("t_ms")) && "appel_mixte".equals(m.get("source"))
                && "both".equals(m.get("hearing")));
        expect("text : guillemets échappés et relus", "bonjour \"toi\"".equals(m.get("text")));
        Map<String, Object> room = ListenWire.parseObject(ListenWire.textBody("s1", 0, 0L, "piece", null, "salut"));
        expect("text pièce : pas de hearing", !room.containsKey("hearing") && "piece".equals(room.get("source")));
        Map<String, Object> accents = ListenWire.parseObject(
                ListenWire.textBody("s1", 1, 5L, "piece", null, "été à Genève 你好"));
        expect("text : accents et caractères non latins", "été à Genève 你好".equals(accents.get("text")));
        Map<String, Object> d = ListenWire.parseObject(ListenWire.decideBody("s1", 2, true));
        expect("decide : session, index, accepted", d.keySet().toString().equals("[session, index, accepted]")
                && Long.valueOf(2).equals(d.get("index")) && Boolean.TRUE.equals(d.get("accepted")));
        expect("result : requête", ListenWire.resultQuery("s1", 0).equals("session=s1&wait=0"));
        expect("result : wait négatif ramené à 0", ListenWire.resultQuery("s1", -4).endsWith("wait=0"));
        expect("result : session encodée", ListenWire.resultQuery("a b&c", 5).equals("session=a+b%26c&wait=5"));
    }

    private static void replies() {
        expect("corps illisible : Map vide", ListenWire.parseObject("pas du json").isEmpty());
        expect("tableau JSON : Map vide", ListenWire.parseObject("[1]").isEmpty());
        expect("corps null : Map vide", ListenWire.parseObject(null).isEmpty());
        expect("session lue", ListenWire.sessionOf(ListenWire.parseObject("{\"session\":\"x9\"}")).equals("x9"));
        expect("session absente : chaîne vide", ListenWire.sessionOf(ListenWire.parseObject("{}")).isEmpty());
        expect("erreur lue", ListenWire.errorOf(ListenWire.parseObject("{\"error\":\"fermee\"}")).equals("fermee"));
        String done = "{\"session\":\"s1\",\"state\":\"done\",\"summary\":\"Résumé\",\"message\":\"\","
                + "\"proposals\":[{\"index\":0,\"kind\":\"rappel\",\"title\":\"Appeler\"},3,"
                + "{\"index\":1,\"kind\":\"note\",\"title\":\"N\"}],\"call_note\":\"Je n'ai entendu que ta voix"
                + " pendant l'appel.\",\"not_kept\":2,\"dropped_sentences\":4,\"masked_values\":1,"
                + "\"dated_reminders\":1,\"masked_in_proposals\":true}";
        ListenWire.ResultView r = ListenWire.resultOf(ListenWire.parseObject(done));
        expect("résultat : lu", r != null && r.summary.equals("Résumé") && r.session.equals("s1"));
        expect("résultat : propositions (les non-objets sont ignorés)", r != null && r.proposals.size() == 2
                && "note".equals(r.proposals.get(1).get("kind")));
        expect("résultat : compteurs", r != null && r.notKept == 2 && r.droppedSentences == 4 && r.maskedValues == 1
                && r.datedReminders == 1 && r.maskedInProposals);
        expect("résultat : call_note", r != null && r.callNote.startsWith("Je n'ai entendu"));
        expect("202 closing : pas un résultat", ListenWire.resultOf(ListenWire.parseObject("{\"state\":\"closing\"}")) == null);
        expect("202 open : pas un résultat", ListenWire.resultOf(ListenWire.parseObject("{\"state\":\"open\"}")) == null);
        ListenWire.ResultView minimal = ListenWire.resultOf(ListenWire.parseObject("{\"state\":\"done\"}"));
        expect("résultat minimal : valeurs par défaut", minimal != null && minimal.summary.isEmpty()
                && minimal.proposals.isEmpty() && minimal.notKept == 0 && !minimal.maskedInProposals);
        Map<String, Object> timer = ListenWire.actionOf(ListenWire.parseObject(
                "{\"action\":{\"type\":\"timer\",\"minutes\":5,\"label\":\"x\"}}"));
        expect("action : lue, prête pour ListenAction.parse", "timer".equals(timer.get("type"))
                && ListenAction.parse(timer).action != null);
        expect("action absente : Map vide", ListenWire.actionOf(ListenWire.parseObject("{\"done\":true}")).isEmpty());
        // 1.46 : champs neufs du serveur (code du résultat vide, seconds du minuteur, notice du délai passé)
        expect("résultat : code fermé lu", "trop_court".equals(ListenWire.resultOf(ListenWire.parseObject(
                "{\"state\":\"done\",\"code\":\"trop_court\",\"message\":\"Appel trop court : rien à proposer.\"}")).code));
        expect("résultat : code absent (serveur 1.45) ou non texte = vide", minimal != null && minimal.code.isEmpty()
                && r != null && r.code.isEmpty()
                && ListenWire.resultOf(ListenWire.parseObject("{\"state\":\"done\",\"code\":7}")).code.isEmpty());
        Map<String, Object> late = ListenWire.actionOf(ListenWire.parseObject(
                "{\"action\":{\"type\":\"timer\",\"minutes\":3,\"seconds\":187,\"label\":\"x\"}}"));
        ListenAction parsed = ListenAction.parse(late).action;
        expect("action : seconds lu jusqu'à ListenAction", parsed != null && parsed.seconds == 187 && parsed.minutes == 3);
        Map<String, Object> passed = ListenWire.parseObject("{\"done\":true,\"notice\":\"Délai déjà passé.\"}");
        expect("notice : lue, sans action", "Délai déjà passé.".equals(ListenWire.noticeOf(passed))
                && ListenWire.actionOf(passed).isEmpty());
        expect("notice absente ou non texte : vide", ListenWire.noticeOf(ListenWire.parseObject("{\"done\":true}")).isEmpty()
                && ListenWire.noticeOf(ListenWire.parseObject("{\"notice\":5}")).isEmpty()
                && ListenWire.noticeOf(ListenWire.parseObject("{\"notice\":null}")).isEmpty()
                && ListenWire.noticeOf(ListenWire.parseObject("{\"notice\":{\"a\":1}}")).isEmpty());
        expect("notice : une ligne, caractères de contrôle retirés", "a b c".equals(ListenWire.noticeOf(
                ListenWire.parseObject("{\"notice\":\"  a\\nb\\u0007 c \"}"))));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            big.append('x');
        }
        expect("notice : bornée à 120 caractères", ListenWire.noticeOf(ListenWire.parseObject(
                "{\"notice\":\"" + big + "\"}")).length() == ListenWire.MAX_NOTICE && ListenWire.MAX_NOTICE == 120);
        expect("Reply réseau : statut 0, corps vide", ListenPorts.Reply.NETWORK.status == 0
                && ListenPorts.Reply.NETWORK.body.isEmpty() && ListenPorts.Reply.NETWORK.error().isEmpty());
    }
}
