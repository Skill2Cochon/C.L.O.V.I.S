package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Banc PC de {@link AutoActions} (1.48, L5) : propositions d'office, phrases fixes, fenêtre d'annulation. */
public final class AutoActionsCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        Map<String, Object> note = proposal("note", true);
        Map<String, Object> mail = proposal("mail", true);
        Map<String, Object> plainRappel = proposal("rappel", false);
        expect("note marquée auto : d'office", AutoActions.isAuto(note));
        expect("mail marqué auto : JAMAIS d'office", !AutoActions.isAuto(mail));
        expect("rappel non marqué : pas d'office", !AutoActions.isAuto(plainRappel));
        expect("type inconnu : pas d'office", !AutoActions.isAuto(proposal("payer", true)));
        expect("null : pas d'office", !AutoActions.isAuto(null));
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(note);
        list.add(mail);
        list.add(proposal("agenda", true));
        list.add(proposal("rappel", true));
        expect("rangs d'office : 0, 2, 3", AutoActions.autoIndexes(list).toString().equals("[0, 2, 3]"));
        expect("liste nulle : aucun rang", AutoActions.autoIndexes(null).isEmpty());

        expect("minuteur : minutes arrondies", AutoActions.timerPhrase(600).startsWith("Minuteur de 10 minutes lancé."));
        expect("minuteur d'une minute au singulier", AutoActions.timerPhrase(60).startsWith("Minuteur de 1 minute lancé."));
        expect("alarme : heure et minutes à deux chiffres", AutoActions.alarmPhrase(7, 5).startsWith("Alarme réglée à 7 h 05."));
        expect("phrases : suivies de l'annulation", AutoActions.timerPhrase(60).endsWith("Dites annule pour l'annuler.")
                && AutoActions.notePhrase().equals("Note rangée. Dites annule pour l'annuler.")
                && AutoActions.agendaPhrase().startsWith("Rendez-vous ajouté à l'agenda."));
        expect("note et liste : phrase de note", AutoActions.phraseForKind("liste").startsWith("Note rangée.")
                && AutoActions.phraseForKind("mail") == null && AutoActions.phraseForKind("rappel") == null);

        Map<String, Object> timer = new LinkedHashMap<>();
        timer.put("type", "timer");
        timer.put("seconds", 600L);
        ListenAction a = ListenAction.parse(timer).action;
        expect("phrase d'une action minuteur", a != null && AutoActions.phraseFor(a).startsWith("Minuteur de 10 minutes"));
        Map<String, Object> alarm = new LinkedHashMap<>();
        alarm.put("type", "alarm");
        alarm.put("hour", 8L);
        alarm.put("minute", 30L);
        expect("phrase d'une action alarme", AutoActions.phraseFor(ListenAction.parse(alarm).action)
                .startsWith("Alarme réglée à 8 h 30."));
        expect("action nulle : pas de phrase", AutoActions.phraseFor(null) == null);

        expect("annulation ouverte à 59 s", AutoActions.undoOpen(1000, 60_000));
        expect("annulation fermée à 60 s", !AutoActions.undoOpen(1000, 61_000));
        expect("horloge reculée : fermée", !AutoActions.undoOpen(5000, 1000));
        expect("heure inconnue : fermée", !AutoActions.undoOpen(-1, 1000));
        expect("« annule » phrase entière", AutoActions.isUndoWord("Annule.") && AutoActions.isUndoWord("annule ça")
                && !AutoActions.isUndoWord("annule le rendez-vous de demain") && !AutoActions.isUndoWord(null));
        expect("tâche listen_undo", AutoActions.Dismiss.of("timer") == AutoActions.Dismiss.TIMER
                && AutoActions.Dismiss.of("alarm") == AutoActions.Dismiss.ALARM
                && AutoActions.Dismiss.of("note") == AutoActions.Dismiss.NONE
                && AutoActions.Dismiss.of(null) == AutoActions.Dismiss.NONE);
        summaryCases();
        System.out.println(failures == 0 ? "AutoActionsCheck OK (" + cases + " cas)"
                : "AutoActionsCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** 1.69 : une seule annonce par résultat d'écoute (résumé par types et nombres, jamais un titre). */
    private static void summaryCases() {
        AutoActions.Outcome note = AutoActions.outcomeForKind("note");
        AutoActions.Outcome agenda = AutoActions.outcomeForKind("agenda");
        AutoActions.Outcome timer = new AutoActions.Outcome(AutoActions.Done.TIMER, 600, 0, 0);
        AutoActions.Outcome alarm = new AutoActions.Outcome(AutoActions.Done.ALARM, 0, 7, 30);
        expect("liste vide : rien dit", AutoActions.summary(new ArrayList<AutoActions.Outcome>()) == null);
        expect("liste nulle : rien dit", AutoActions.summary(null) == null);
        expect("toutes nulles : rien dit", AutoActions.summary(Arrays.asList((AutoActions.Outcome) null, null)) == null);
        expect("une note : phrase actuelle", AutoActions.notePhrase().equals(AutoActions.summary(Arrays.asList(note))));
        expect("un agenda : phrase actuelle", AutoActions.agendaPhrase().equals(AutoActions.summary(Arrays.asList(agenda))));
        expect("un minuteur : phrase actuelle", AutoActions.timerPhrase(600).equals(AutoActions.summary(Arrays.asList(timer))));
        expect("une alarme : phrase actuelle", AutoActions.alarmPhrase(7, 30).equals(AutoActions.summary(Arrays.asList(alarm))));
        expect("note et refus : phrase de note", AutoActions.notePhrase().equals(
                AutoActions.summary(Arrays.asList(note, (AutoActions.Outcome) null))));
        expect("agenda, note, note : exemple du cahier",
                "Un rendez-vous ajouté à l'agenda et deux notes rangées. Dites annule pour tout annuler.".equals(
                        AutoActions.summary(Arrays.asList(agenda, note, note))));
        expect("ordre fixe quel que soit l'ordre d'arrivée",
                "Un rendez-vous ajouté à l'agenda et deux notes rangées. Dites annule pour tout annuler.".equals(
                        AutoActions.summary(Arrays.asList(note, note, agenda))));
        expect("minuteur et alarme", "Un minuteur lancé et une alarme réglée. Dites annule pour tout annuler.".equals(
                AutoActions.summary(Arrays.asList(timer, alarm))));
        expect("trois types : virgule puis et",
                "Un rendez-vous ajouté à l'agenda, une note rangée et un minuteur lancé. Dites annule pour tout annuler."
                        .equals(AutoActions.summary(Arrays.asList(timer, note, agenda))));
        expect("deux agendas et trois alarmes", ("Deux rendez-vous ajoutés à l'agenda et trois alarmes réglées."
                + " Dites annule pour tout annuler.").equals(AutoActions.summary(Arrays.asList(
                alarm, agenda, alarm, agenda, alarm))));
        List<AutoActions.Outcome> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            eleven.add(note);
        }
        expect("onze notes en chiffres", "11 notes rangées. Dites annule pour tout annuler.".equals(
                AutoActions.summary(eleven)));
        expect("dix notes en lettres", AutoActions.summary(eleven.subList(0, 10)).startsWith("Dix notes rangées."));
        expect("liste = note", AutoActions.outcomeForKind("liste").done == AutoActions.Done.NOTE);
        expect("mail et rappel : pas d'issue", AutoActions.outcomeForKind("mail") == null
                && AutoActions.outcomeForKind("rappel") == null && AutoActions.outcomeForKind(null) == null);
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("type", "timer");
        t.put("seconds", 600L);
        AutoActions.Outcome ot = AutoActions.outcomeFor(ListenAction.parse(t).action);
        expect("action minuteur : issue minuteur", ot != null && ot.done == AutoActions.Done.TIMER && ot.seconds == 600);
        Map<String, Object> al = new LinkedHashMap<>();
        al.put("type", "alarm");
        al.put("hour", 8L);
        al.put("minute", 30L);
        AutoActions.Outcome oa = AutoActions.outcomeFor(ListenAction.parse(al).action);
        expect("action alarme : issue alarme", oa != null && oa.done == AutoActions.Done.ALARM && oa.hour == 8
                && oa.minute == 30);
        expect("action nulle : pas d'issue", AutoActions.outcomeFor(null) == null);

        AutoActions.Batch three = new AutoActions.Batch(3);
        expect("lot de 3 : rien au 1er", three.add(0, note) == null);
        expect("lot de 3 : rien au 2e", three.add(2, null) == null);
        expect("lot de 3 : rang répété ignoré", three.add(0, agenda) == null);
        List<AutoActions.Outcome> all = three.add(1, agenda);
        expect("lot de 3 : liste au dernier retour, dans l'ordre des rangs",
                all != null && all.size() == 3 && all.get(0) == note && all.get(1) == agenda && all.get(2) == null);
        boolean frozen = false;
        try {
            all.add(note);
        } catch (UnsupportedOperationException e) {
            frozen = true;
        }
        expect("liste rendue immuable", frozen);
        expect("lot complet : un retour tardif ne rend rien", three.add(1, note) == null);
        AutoActions.Batch one = new AutoActions.Batch(1);
        List<AutoActions.Outcome> only = one.add(0, null);
        expect("lot de 1 avec refus : [null]", only != null && only.size() == 1 && only.get(0) == null);
        expect("rang hors lot ignoré", new AutoActions.Batch(2).add(5, note) == null);

        // 1.69 (correction) : phrases du fil pour un minuteur ou une alarme lancés par l'app, sans l'indice d'annulation
        expect("ligne du fil : minuteur sans indice", AutoActions.timerLine(600).equals("Minuteur de 10 minutes lancé.")
                && AutoActions.timerLine(60).equals("Minuteur de 1 minute lancé."));
        expect("ligne du fil : alarme sans indice", AutoActions.alarmLine(7, 5).equals("Alarme réglée à 7 h 05."));
        expect("phrase dite = ligne + indice", AutoActions.timerPhrase(600).equals(AutoActions.timerLine(600) + AutoActions.HINT)
                && AutoActions.alarmPhrase(7, 5).equals(AutoActions.alarmLine(7, 5) + AutoActions.HINT));
        expect("ligne d'après l'issue : minuteur", AutoActions.lineFor(timer).equals("Minuteur de 10 minutes lancé."));
        expect("ligne d'après l'issue : alarme", AutoActions.lineFor(alarm).equals("Alarme réglée à 7 h 30."));
        expect("pas de ligne pour une note, un rendez-vous ou rien", AutoActions.lineFor(note) == null
                && AutoActions.lineFor(agenda) == null && AutoActions.lineFor(null) == null);

        // 1.69 (correction) : un retour qui ne revient jamais ne fait pas perdre l'annonce (flush après le délai)
        AutoActions.Batch late = new AutoActions.Batch(3);
        late.add(0, note);
        late.add(2, null);
        List<AutoActions.Outcome> partial = late.flush();
        expect("flush : les retours reçus, dans l'ordre", partial != null && partial.size() == 2 && partial.get(0) == note
                && partial.get(1) == null);
        expect("flush : résumé des retours reçus", AutoActions.summary(partial).equals(AutoActions.notePhrase()));
        expect("flush : une seule fois", late.flush() == null);
        expect("retour tardif après flush : rien à annoncer", late.add(1, agenda) == null);
        boolean frozenFlush = false;
        try {
            partial.add(note);
        } catch (UnsupportedOperationException e) {
            frozenFlush = true;
        }
        expect("flush : liste immuable", frozenFlush);
        AutoActions.Batch twoLate = new AutoActions.Batch(3);
        twoLate.add(1, note);
        twoLate.add(0, agenda);
        expect("flush : résumé de deux retours", AutoActions.summary(twoLate.flush()).equals(
                "Un rendez-vous ajouté à l'agenda et une note rangée." + AutoActions.HINT_ALL));
        AutoActions.Batch done = new AutoActions.Batch(1);
        expect("lot complet : flush ne rend rien (déjà annoncé)", done.add(0, note) != null && done.flush() == null);
        AutoActions.Batch silent = new AutoActions.Batch(2);
        List<AutoActions.Outcome> none = silent.flush();
        expect("flush sans aucun retour : liste vide, donc rien à dire", none != null && none.isEmpty()
                && AutoActions.summary(none) == null);

        // 1.69 (contre-relecture) : le délai est un délai d'inactivité, relancé à chaque retour reçu
        AutoActions.Batch slow = new AutoActions.Batch(2);
        int armed = slow.epoch();
        slow.add(0, agenda);
        expect("inactivité : un retour est arrivé, le délai armé avant est périmé", slow.flushIfIdle(armed) == null);
        int rearmed = slow.epoch();
        expect("inactivité : le délai périmé n'a pas fermé le lot", slow.add(1, timer) != null);
        expect("inactivité : lot complet, le délai réarmé ne dit rien", slow.flushIfIdle(rearmed) == null);
        AutoActions.Batch quiet = new AutoActions.Batch(2);
        int first = quiet.epoch();
        quiet.add(0, note);
        int second = quiet.epoch();
        List<AutoActions.Outcome> idle = quiet.flushIfIdle(second);
        expect("inactivité : 8 s sans retour depuis le dernier, résumé des reçus", idle != null && idle.size() == 1
                && idle.get(0) == note);
        expect("inactivité : une seule annonce au total", quiet.flushIfIdle(second) == null && quiet.flushIfIdle(first) == null
                && quiet.add(1, agenda) == null);
        AutoActions.Batch never = new AutoActions.Batch(2);
        List<AutoActions.Outcome> nothing = never.flushIfIdle(never.epoch());
        expect("inactivité : aucun retour depuis le lancement, liste vide", nothing != null && nothing.isEmpty());
        AutoActions.Batch ignored = new AutoActions.Batch(2);
        int before = ignored.epoch();
        ignored.add(7, note);
        expect("inactivité : un retour ignoré ne relance pas le délai", ignored.epoch() == before);
    }

    private static Map<String, Object> proposal(String kind, boolean auto) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        if (auto) {
            m.put("auto", Boolean.TRUE);
        }
        return m;
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
