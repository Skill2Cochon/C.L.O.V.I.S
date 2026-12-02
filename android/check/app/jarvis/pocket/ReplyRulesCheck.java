package app.jarvis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Banc PC (java pur) de {@link ReplyRules} : choix de l'action de réponse, première clé vivante, validation du contrat. */
public final class ReplyRulesCheck {
    private static int failures;

    public static void main(String[] args) {
        ReplyRules.Candidate open = new ReplyRules.Candidate(0, false, false, false, true);
        ReplyRules.Candidate plainReply = new ReplyRules.Candidate(1, false, true, false, false);
        ReplyRules.Candidate semantic = new ReplyRules.Candidate(2, true, true, false, false);
        ReplyRules.Pick p = ReplyRules.pick(Arrays.asList(open, plainReply, semantic), null);
        expect("réponse sémantique choisie d'abord", p != null && p.index == 2 && !p.wearable);

        p = ReplyRules.pick(Arrays.asList(open, plainReply), null);
        expect("sinon la première action à saisie libre", p != null && p.index == 1);

        ReplyRules.Candidate choicesOnly = new ReplyRules.Candidate(0, true, false, false, false);
        expect("réponse sans saisie libre écartée", ReplyRules.pick(List.of(choicesOnly), null) == null);

        ReplyRules.Candidate auth = new ReplyRules.Candidate(0, true, true, true, false);
        expect("action à authentification écartée", ReplyRules.pick(List.of(auth), null) == null);

        ReplyRules.Candidate activity = new ReplyRules.Candidate(0, true, true, false, true);
        expect("action vers une activité écartée", ReplyRules.pick(List.of(activity), null) == null);

        ReplyRules.Candidate wear = new ReplyRules.Candidate(3, false, true, false, false);
        p = ReplyRules.pick(List.of(auth, activity), List.of(wear));
        expect("repli sur les actions WearableExtender", p != null && p.index == 3 && p.wearable);
        p = ReplyRules.pick(List.of(plainReply), List.of(new ReplyRules.Candidate(0, true, true, false, false)));
        expect("une action du téléphone passe avant la montre", p != null && !p.wearable && p.index == 1);
        expect("rien du tout : null", ReplyRules.pick(Collections.emptyList(), Collections.emptyList()) == null);

        List<String> watched = List.of("com.exemple.chat", "org.exemple.messager");
        expect("paquet surveillé admis", ReplyRules.packageAllowed("com.exemple.chat", "app.jarvis.pocket", watched));
        expect("paquet hors liste refusé", !ReplyRules.packageAllowed("com.exemple.banque", "app.jarvis.pocket", watched));
        expect("paquet de Jarvis refusé", !ReplyRules.packageAllowed("app.jarvis.pocket", "app.jarvis.pocket",
                List.of("app.jarvis.pocket")));
        expect("paquet nul refusé", !ReplyRules.packageAllowed(null, "app.jarvis.pocket", watched));

        Map<String, ReplyRules.KeyState> states = new HashMap<>();
        states.put("k-vieille", ReplyRules.KeyState.NO_ACTION);
        states.put("k-vive", ReplyRules.KeyState.USABLE);
        states.put("k-vive-2", ReplyRules.KeyState.USABLE);
        ReplyRules.Choice c = ReplyRules.choose(List.of("k-absente", "k-vieille", "k-vive", "k-vive-2"),
                k -> states.getOrDefault(k, ReplyRules.KeyState.UNKNOWN));
        expect("première clé vivante (ordre de préférence)", c.usable() && c.key.equals("k-vive"));
        c = ReplyRules.choose(List.of("k-absente", "k-vieille"), k -> states.getOrDefault(k, ReplyRules.KeyState.UNKNOWN));
        expect("clé connue sans action : no_action", !c.usable() && c.status.equals("no_action"));
        c = ReplyRules.choose(List.of("k-absente"), k -> states.getOrDefault(k, ReplyRules.KeyState.UNKNOWN));
        expect("aucune clé connue : gone", !c.usable() && c.status.equals("gone"));
        c = ReplyRules.choose(Collections.emptyList(), k -> ReplyRules.KeyState.USABLE);
        expect("liste vide : gone", c.status.equals("gone"));

        expect("id o12 valide", ReplyRules.validJobId("o12"));
        expect("id b12 refusé", !ReplyRules.validJobId("b12") && !ReplyRules.validJobId("o") && !ReplyRules.validJobId(null));
        expect("réponse valide", ReplyRules.validReply("com.exemple.chat", List.of("0|com.exemple.chat|1|x|10"),
                "Je passe vers 18 h."));
        expect("texte vide refusé", !ReplyRules.validReply("com.exemple.chat", List.of("k"), "  "));
        expect("texte de 1001 caractères refusé", !ReplyRules.validReply("com.exemple.chat", List.of("k"),
                "a".repeat(1001)));
        expect("texte de 1000 caractères admis", ReplyRules.validReply("com.exemple.chat", List.of("k"), "a".repeat(1000)));
        expect("9 clés refusées", !ReplyRules.validReply("com.exemple.chat",
                Arrays.asList("1", "2", "3", "4", "5", "6", "7", "8", "9"), "Salut"));
        expect("aucune clé refusée", !ReplyRules.validReply("com.exemple.chat", Collections.emptyList(), "Salut"));
        expect("paquet mal formé refusé", !ReplyRules.validReply("com/exemple", List.of("k"), "Salut"));

        System.out.println(failures == 0 ? "ReplyRulesCheck OK" : "ReplyRulesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
