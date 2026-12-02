package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc PC (java pur) de {@link EventFollow#decide}, la décision d'un lot d'événements du suivi sans interface
 * (HeadlessRun.followEvents, 1.30). Rejoue les cas de tests/test_headless_run_e2e.py (reply puis confirm, fin de lot :
 * idle vu ET busy faux ET file vide, file de plusieurs demandes) et les règles recopiées de l'ancien handle().
 * Textes inventés. Sortie 0 = tout est bon.
 */
public final class EventFollowCheck {
    private static int failures;

    private static EventFollow.Event ev(String type, int id) {
        return new EventFollow.Event(type, id, String.valueOf(id), "", false, false, "", false, "");
    }

    private static EventFollow.Event noId(String type) {
        return new EventFollow.Event(type, Integer.MIN_VALUE, null, "", false, false, "", false, "");
    }

    private static EventFollow.Event reply(int id, String text, boolean expects) {
        return new EventFollow.Event("reply", id, String.valueOf(id), text, expects, false, "", false, "");
    }

    private static EventFollow.Event confirm(int id, boolean hasCard, String card, boolean numeric, String summary) {
        return new EventFollow.Event("confirm", id, String.valueOf(id), "", false, hasCard, card, numeric, summary);
    }

    private static List<EventFollow.Event> batch(EventFollow.Event... events) {
        return Arrays.asList(events);
    }

    private static List<Integer> kinds(EventFollow.Decision d) {
        List<Integer> out = new ArrayList<>();
        for (EventFollow.Step step : d.steps) {
            out.add(step.kind);
        }
        return out;
    }

    public static void main(String[] args) {
        // 1. reply puis confirm (carte numérique), serveur encore occupé.
        EventFollow.Decision d1 = EventFollow.decide(4, batch(ev("step", 4),reply(5, "question inventee", false),
                confirm(6, true, "3", true, "Envoyer « essai »")), false, true, true, true, 0);
        expect("1. étapes : NONE, SAY_REPLY, ASK", kinds(d1).equals(Arrays.asList(EventFollow.NONE,
                EventFollow.SAY_REPLY, EventFollow.ASK)));
        EventFollow.Step ask = d1.steps.get(2);
        expect("1. carte : id 3 numérique, résumé gardé", "3".equals(ask.event.cardId) && ask.event.cardNumeric
                && "Envoyer « essai »".equals(ask.event.summary));
        expect("1. carte en attente : maintien du délai, pas d'effacement, pas fini", d1.holdsRun && !d1.clearConfirm
                && !d1.finished);
        expect("1. since = 6", d1.since == 6);

        // 2. reply puis idle, carte montrée avant, plus rien en attente ni en cours.
        EventFollow.Decision d2 = EventFollow.decide(6, batch(reply(8, "c'est fait", false), ev("idle", 9)), true,
                false, false, false, 0);
        expect("2. carte résolue : effacée, plus de maintien, fini", d2.clearConfirm && !d2.holdsRun && d2.finished
                && d2.idleSeen);
        expect("2. réponse dite avec son identifiant", d2.steps.get(0).kind == EventFollow.SAY_REPLY
                && "8".equals(d2.steps.get(0).event.eventId) && d2.since == 9);

        // 3. idle vu mais encore occupé.
        expect("3. idle + busy : pas fini", !EventFollow.decide(0, batch(ev("idle", 1)), false, true, false, true, 0)
                .finished);
        // 4. idle vu, une demande en file.
        expect("4. idle + file 1 : pas fini", !EventFollow.decide(0, batch(ev("idle", 1)), false, true, false, false, 1)
                .finished);
        // 5. idle puis user (demande suivante de la file).
        EventFollow.Decision d5 = EventFollow.decide(0, batch(ev("idle", 1), ev("user", 2)), false, true, false, false,
                0);
        expect("5. [idle, user] : pas fini", !d5.finished && !d5.idleSeen);
        // 6. idle puis notification étrangère.
        expect("6. [idle, notification] : fini", EventFollow.decide(0, batch(ev("idle", 1), ev("notification", 2)),
                false, true, false, false, 0).finished);
        // 7. idle puis step.
        expect("7. [idle, step] : pas fini", !EventFollow.decide(0, batch(ev("idle", 1), ev("step", 2)), false, true,
                false, false, 0).finished);

        // 8. file de deux demandes : fini au second lot seulement, réponses A puis B.
        List<String> said = new ArrayList<>();
        EventFollow.Decision a = EventFollow.decide(10, batch(ev("user", 11), reply(12, "reponse A", false),
                ev("idle", 13), ev("user", 14)), false, true, false, true, 0);
        for (EventFollow.Step step : a.steps) {
            if (step.kind == EventFollow.SAY_REPLY) {
                said.add(step.event.text);
            }
        }
        EventFollow.Decision b = EventFollow.decide(a.since, batch(reply(15, "reponse B", false), ev("idle", 16)),
                false, true, false, false, 0);
        for (EventFollow.Step step : b.steps) {
            if (step.kind == EventFollow.SAY_REPLY) {
                said.add(step.event.text);
            }
        }
        expect("8. file : premier lot pas fini, second fini", !a.finished && b.finished && b.since == 16);
        expect("8. file : réponses A puis B", said.equals(Arrays.asList("reponse A", "reponse B")));

        // 9. confirm sans id : aucune carte.
        EventFollow.Decision d9 = EventFollow.decide(0, batch(confirm(3, false, "", false, "x")), false, true, true,
                true, 0);
        expect("9. confirm sans id : NONE, ni maintien ni effacement", d9.steps.get(0).kind == EventFollow.NONE
                && !d9.holdsRun && !d9.clearConfirm);
        // 10. id de carte textuel.
        EventFollow.Decision d10 = EventFollow.decide(0, batch(confirm(3, true, "abc", false, "")), false, true, true,
                true, 0);
        expect("10. id « abc » : ASK non numérique", d10.steps.get(0).kind == EventFollow.ASK
                && !d10.steps.get(0).event.cardNumeric && "abc".equals(d10.steps.get(0).event.cardId));
        // 11. expects_answer porté par l'étape.
        EventFollow.Decision d11 = EventFollow.decide(0, batch(reply(1, "tu veux ?", true), reply(2, "ok", false)),
                false, true, false, true, 0);
        expect("11. expects_answer porté par l'étape", d11.steps.get(0).event.expectsAnswer
                && !d11.steps.get(1).event.expectsAnswer);
        // 12. since = maximum ; un événement sans id ne le fait pas baisser.
        EventFollow.Decision d12 = EventFollow.decide(20, batch(ev("step", 25), noId("step"), ev("step", 22)), false,
                true, false, true, 0);
        expect("12. since = maximum, l'événement sans id ne le baisse pas", d12.since == 25);
        expect("12. since de départ gardé si tout est plus petit",
                EventFollow.decide(30, batch(ev("step", 2)), false, true, false, true, 0).since == 30);
        expect("12. événement sans id : eventId null", d12.steps.get(1).event.eventId == null);
        // 13. awaiting absent : valeurs par défaut (vrai pour effacer, faux pour maintenir).
        EventFollow.Decision d13 = EventFollow.decide(0, batch(ev("step", 1)), true, true, false, true, 0);
        expect("13. awaiting absent : pas d'effacement, pas de maintien", !d13.clearConfirm && !d13.holdsRun);
        EventFollow.Decision d13b = EventFollow.decide(0, batch(ev("step", 1)), true, true, true, true, 0);
        expect("13. awaiting vrai, carte montrée : maintien", !d13b.clearConfirm && d13b.holdsRun);
        // 14. touch.
        boolean touches = true;
        for (String type : new String[] {"step", "reply", "confirm", "error", "auto"}) {
            touches &= EventFollow.decide(0, batch(ev(type, 1)), false, true, false, true, 0).steps.get(0).touch;
        }
        boolean quiet = true;
        for (String type : new String[] {"idle", "user", "notification", ""}) {
            quiet &= !EventFollow.decide(0, batch(ev(type, 1)), false, true, false, true, 0).steps.get(0).touch;
        }
        expect("14. touch vrai pour step, reply, confirm, error, auto", touches);
        expect("14. touch faux pour idle, user et le reste", quiet);
        // 15. error.
        EventFollow.Decision d15 = EventFollow.decide(0, batch(new EventFollow.Event("error", 7, "7", "panne inventee",
                false, false, "", false, "")), false, true, false, true, 0);
        expect("15. error : SAY_ERROR avec son eventId", d15.steps.get(0).kind == EventFollow.SAY_ERROR
                && "7".equals(d15.steps.get(0).event.eventId));

        // Divers : lot vide, une étape par événement dans l'ordre, type null.
        EventFollow.Decision empty = EventFollow.decide(5, new ArrayList<>(), false, true, false, false, 0);
        expect("lot vide : rien, pas fini, since inchangé", empty.steps.isEmpty() && !empty.finished
                && empty.since == 5);
        EventFollow.Decision nul = EventFollow.decide(0, batch(noId(null)), false, true, false, false, 0);
        expect("type null : NONE, pas de touch", nul.steps.get(0).kind == EventFollow.NONE && !nul.steps.get(0).touch);
        expect("une étape par événement, dans l'ordre", d1.steps.size() == 3 && d1.steps.get(1).event.eventId
                .equals("5"));
        // Carte montrée dans ce lot puis serveur sans carte (awaiting faux) : effacée tout de suite.
        EventFollow.Decision shownThenGone = EventFollow.decide(0, batch(confirm(2, true, "9", true, "")), false,
                false, false, true, 0);
        expect("carte de ce lot déjà résolue : effacée, sans maintien", shownThenGone.clearConfirm
                && !shownThenGone.holdsRun);

        // 16. 1.41 : une réponse marquée pc_call n'ouvre jamais d'écoute de suite, même si expects_answer est vrai.
        EventFollow.Event pcReply = new EventFollow.Event("reply", 30, "30", "message du pc", true, false, "", false,
                "", true);
        EventFollow.Decision d16 = EventFollow.decide(29, batch(pcReply, reply(31, "tu veux ?", true)), false, true,
                false, true, 0);
        EventFollow.Event first = d16.steps.get(0).event;
        EventFollow.Event second = d16.steps.get(1).event;
        expect("16. pc_call porté par l'événement, réponse dite quand même", first.pcCall && !second.pcCall
                && d16.steps.get(0).kind == EventFollow.SAY_REPLY);
        expect("16. pc_call : pas d'écoute de suite même si expects_answer vrai",
                !EventFollow.followUpAllowed(first.expectsAnswer, first.pcCall));
        expect("16. réponse ordinaire attendue : écoute de suite permise",
                EventFollow.followUpAllowed(second.expectsAnswer, second.pcCall));
        expect("16. réponse ordinaire sans attente : jamais", !EventFollow.followUpAllowed(false, false));
        expect("16. constructeur d'avant : pc_call faux", !reply(1, "x", true).pcCall);
        // 1.61 (relecture) : le suivi d'une routine ne prend jamais une question d'une conversation
        expect("17. suivi de routine : question laissée à la voix de la demande", !EventFollow.followSays(true, true));
        expect("17. suivi de routine : phrase sans question lue", EventFollow.followSays(true, false));
        expect("17. exécution ordinaire : tout est lu", EventFollow.followSays(false, true)
                && EventFollow.followSays(false, false));

        // 1.66 (B6) : une réponse « quietReply » (réveil sans demande comprise) ne produit ni SAY_REPLY ni écoute de suite
        EventFollow.Event quietReply = new EventFollow.Event("reply", 40, "40", "Je n'ai pas compris", false, false, "", false,
                "", false, true);
        EventFollow.Decision d18 = EventFollow.decide(39, batch(quietReply, reply(41, "dite", false)), false, true, false,
                true, 0);
        expect("18. réponse quietReply : aucune parole", d18.steps.get(0).kind == EventFollow.NONE && quietReply.quiet);
        expect("18. réponse ordinaire voisine : dite", d18.steps.get(1).kind == EventFollow.SAY_REPLY);
        expect("18. quietReply : jamais d'écoute de suite", !EventFollow.followUpAllowed(true, false, true)
                && EventFollow.followUpAllowed(true, false, false) && !EventFollow.followUpAllowed(false, false, false));
        expect("18. constructeur d'avant : quietReply faux", !reply(1, "x", true).quiet);
        EventFollow.Decision d18b = EventFollow.decide(39, batch(quietReply, ev("idle", 42)), false, true, false, false, 0);
        expect("18. quietReply puis idle : le suivi se termine", d18b.finished);

        System.out.println(failures == 0 ? "EventFollowCheck OK" : "EventFollowCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
