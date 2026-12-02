package app.jarvis.pocket;

import app.jarvis.pocket.CopilotWatcher.Item;
import app.jarvis.pocket.CopilotWatcher.Snapshot;
import app.jarvis.pocket.PresenceGate.Command;
import app.jarvis.pocket.PresenceGate.Phase;
import app.jarvis.pocket.PresenceWindow.Result;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc d'essai PC (hors APK) de {@link PresenceGate} : horloge factice, aucune dépendance Android (les types de
 * {@link CopilotWatcher} sont purs). usage : PresenceGateCheck
 */
public final class PresenceGateCheck {
    private static final long MIN = 60000;
    private static int failures;

    public static void main(String[] args) {
        oncePerTriplet();
        spacing();
        muting();
        freshCheck();
        abortAndCancel();
        windowResults();
        pathA();
        askWindow();
        nextRevision();
        perHourSetting();
        triggerItem();
        parleExpected();
        pcCounters();
        System.out.println(failures == 0 ? "PresenceGateCheck OK" : "PresenceGateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static Item item(String id, int rev) {
        return new Item(id, "message", rev);
    }

    private static List<Item> items(Item... list) {
        return new ArrayList<>(Arrays.asList(list));
    }

    private static Snapshot fresh(String boot, boolean busy, boolean awaiting, Item... ready) {
        return new Snapshot(boot, 1, 0, true, busy, awaiting, items(ready));
    }

    /** Une question complète (CHECKING -> ASKING) ; vrai si elle a été posée. */
    private static boolean ask(PresenceGate gate, String boot, List<Item> ready, long now) {
        gate.onSnapshot(boot, true, ready, 0, now);
        Item candidate = gate.nextToAsk(true, now);
        if (candidate == null) {
            return false;
        }
        return gate.onFreshCheck(new Snapshot(boot, 1, 0, true, false, false, ready), now);
    }

    private static void finishNoAnswer(PresenceGate gate, long now) {
        gate.onAskSpoken(false, now);
    }

    private static void oncePerTriplet() {
        PresenceGate gate = new PresenceGate();
        List<Item> ready = items(item("b1", 3));
        expect("première question posée", ask(gate, "aa", ready, 0));
        expect("phase ASKING", gate.phase() == Phase.ASKING);
        finishNoAnswer(gate, 1000);
        expect("phase IDLE après la parole (chemin A seul)", gate.phase() == Phase.IDLE);
        gate.onSnapshot("aa", true, ready, 0, 10 * MIN);
        expect("même (boot, id, rev) : jamais redemandé", gate.nextToAsk(true, 10 * MIN) == null);
        gate.onUserGesture();
        gate.onSnapshot("aa", true, items(item("b2", 4)), 0, 10 * MIN);
        expect("autre dossier avant MIN_GAP_MS : rien", gate.nextToAsk(true, PresenceGate.MIN_GAP_MS - 1) == null);
        Item next = gate.nextToAsk(true, PresenceGate.MIN_GAP_MS);
        expect("autre dossier après MIN_GAP_MS : question", next != null && "b2".equals(next.id));
        PresenceGate multi = new PresenceGate();
        List<Item> two = items(item("b1", 1), item("b2", 2), item("b3", 3));
        expect("question sur plusieurs prêts", ask(multi, "aa", two, 0));
        finishNoAnswer(multi, 100);
        multi.onSnapshot("aa", true, two, 0, 10 * MIN);
        expect("une question couvre tout ce qui attend", multi.nextToAsk(true, 10 * MIN) == null);
        PresenceGate reboot = new PresenceGate();
        ask(reboot, "aa", ready, 0);
        finishNoAnswer(reboot, 100);
        reboot.onUserGesture();
        reboot.onSnapshot("bb", true, ready, 0, PresenceGate.MIN_GAP_MS + 1);
        expect("boot changé : oubli, redemandé", reboot.nextToAsk(true, PresenceGate.MIN_GAP_MS + 1) != null);
        PresenceGate quiet = new PresenceGate();
        quiet.onSnapshot("aa", true, ready, 0, 0);
        expect("quiet faux : rien", quiet.nextToAsk(false, 0) == null && quiet.phase() == Phase.IDLE);
        PresenceGate off = new PresenceGate();
        off.onSnapshot("aa", false, ready, 0, 0);
        expect("copilote désactivé : rien", off.nextToAsk(true, 0) == null);
        PresenceGate nothing = new PresenceGate();
        nothing.onSnapshot("aa", true, items(), 1, 0);
        expect("aucun prêt : rien", nothing.nextToAsk(true, 0) == null);
    }

    private static void spacing() {
        PresenceGate gate = new PresenceGate();
        int asked = 0;
        for (int k = 0; k < 10; k++) {
            long now = k * 6 * MIN;
            if (ask(gate, "aa", items(item("b1", k + 1)), now)) {
                asked++;
                finishNoAnswer(gate, now + 1000);
                gate.onUserGesture();
            }
        }
        expect("même id, 10 revs en 1 h : au plus 2 questions (" + asked + ")", asked == 2);
        PresenceGate hourly = new PresenceGate();
        int count = 0;
        long now = 0;
        for (int k = 0; k < 12; k++) {
            if (ask(hourly, "aa", items(item("b" + (k + 1), 1)), now)) {
                count++;
                finishNoAnswer(hourly, now + 1000);
                hourly.onUserGesture();
            }
            now += PresenceGate.MIN_GAP_MS;
        }
        expect("plafond par défaut (" + PresenceGate.MAX_PER_HOUR + ") par heure sur plusieurs dossiers (" + count + ")",
                count == PresenceGate.MAX_PER_HOUR);
        expect("espacement minimal 60 s (1.15)", PresenceGate.MIN_GAP_MS == 60000);
    }

    private static void muting() {
        PresenceGate gate = new PresenceGate();
        expect("question 1", ask(gate, "aa", items(item("b1", 1)), 0));
        finishNoAnswer(gate, 1000);
        expect("pas encore muet après 1", !gate.muted());
        expect("question 2", ask(gate, "aa", items(item("b2", 1)), PresenceGate.MIN_GAP_MS));
        finishNoAnswer(gate, PresenceGate.MIN_GAP_MS + 1000);
        expect("muet après 2 questions sans réponse", gate.muted());
        gate.onSnapshot("aa", true, items(item("b3", 1)), 0, 4 * PresenceGate.MIN_GAP_MS);
        expect("muet : plus de question", gate.nextToAsk(true, 4 * PresenceGate.MIN_GAP_MS) == null);
        gate.onUserGesture();
        expect("onUserGesture lève le mutisme", !gate.muted()
                && gate.nextToAsk(true, 4 * PresenceGate.MIN_GAP_MS) != null);
        PresenceGate answered = new PresenceGate();
        List<Item> ready = items(item("b1", 1));
        ask(answered, "aa", ready, 0);
        answered.onAskSpoken(true, 500);
        answered.onWindowResult(Result.ACCEPTED, 3000);
        answered.onDelivered(4000);
        ask(answered, "aa", items(item("b2", 1)), PresenceGate.MIN_GAP_MS);
        answered.onAskSpoken(true, PresenceGate.MIN_GAP_MS + 500);
        answered.onWindowResult(Result.NOTHING, PresenceGate.MIN_GAP_MS + 9000);
        expect("ACCEPTED remet le compteur à 0 (1 sans réponse : pas muet)", !answered.muted());
    }

    private static void freshCheck() {
        PresenceGate gate = new PresenceGate();
        List<Item> ready = items(item("b1", 1));
        gate.onSnapshot("aa", true, ready, 0, 0);
        Item candidate = gate.nextToAsk(true, 0);
        expect("candidat -> CHECKING", candidate != null && gate.phase() == Phase.CHECKING);
        expect("nextToAsk pendant CHECKING : null", gate.nextToAsk(true, 10) == null);
        expect("serveur occupé : faux", !gate.onFreshCheck(fresh("aa", true, false, item("b1", 1)), 100));
        expect("faux -> IDLE", gate.phase() == Phase.IDLE);
        expect("rien marqué : redemandable tout de suite", gate.nextToAsk(true, 200) != null);
        expect("carte en attente : faux", !gate.onFreshCheck(fresh("aa", false, true, item("b1", 1)), 300));
        gate.nextToAsk(true, 400);
        expect("dossier plus prêt : faux", !gate.onFreshCheck(fresh("aa", false, false), 500));
        gate.nextToAsk(true, 600);
        expect("libre et toujours prêt : vrai", gate.onFreshCheck(fresh("aa", false, false, item("b1", 1)), 700));
        expect("onFreshCheck hors CHECKING : faux", !gate.onFreshCheck(fresh("aa", false, false, item("b1", 1)), 800));
    }

    private static void abortAndCancel() {
        PresenceGate gate = new PresenceGate();
        List<Item> ready = items(item("b1", 1));
        ask(gate, "aa", ready, 0);
        gate.onAskAborted(10);
        expect("onAskAborted : IDLE", gate.phase() == Phase.IDLE);
        expect("question non posée : redemandable sans attendre MIN_GAP", gate.nextToAsk(true, 20) != null);
        gate.onFreshCheck(fresh("aa", false, false, item("b1", 1)), 30);
        expect("pas muet après annulation + question", !gate.muted());
        PresenceGate timeout = new PresenceGate();
        ask(timeout, "aa", ready, 0);
        timeout.onAskTimeout(PresenceGate.ASK_TIMEOUT_MS);
        expect("onAskTimeout : IDLE", timeout.phase() == Phase.IDLE);
        timeout.onAskSpoken(true, PresenceGate.ASK_TIMEOUT_MS + 10);
        expect("onAskTimeout : jamais WINDOW", timeout.phase() == Phase.IDLE && !timeout.windowPending(0));
        PresenceGate cancel = new PresenceGate();
        ask(cancel, "aa", ready, 0);
        cancel.cancel(100);
        expect("cancel en ASKING : IDLE", cancel.phase() == Phase.IDLE);
        cancel.onSnapshot("aa", true, ready, 0, PresenceGate.MIN_GAP_MS * 2);
        expect("... la question reste posée (pas redemandée)", cancel.nextToAsk(true, PresenceGate.MIN_GAP_MS * 2) == null);
        // Appel pendant la fenêtre (vérification déjà lancée) : retrait, résultat tardif ignoré, dossier toujours en attente.
        PresenceGate call = new PresenceGate();
        ask(call, "aa", ready, 0);
        call.onAskSpoken(true, 500);
        call.cancel(1000);
        expect("cancel en WINDOW (appel) : IDLE", call.phase() == Phase.IDLE && !call.windowPending(1000));
        expect("... ACCEPTED tardif : rien à livrer", call.onWindowResult(Result.ACCEPTED, 2000) == null
                && call.phase() == Phase.IDLE);
        expect("... dossier toujours livrable (chemin A)", call.itemForCommand() != null
                && "b1".equals(call.itemForCommand().id));
        call.onSnapshot("aa", true, ready, 0, PresenceGate.MIN_GAP_MS * 2);
        expect("... même triplet pas redemandé", call.nextToAsk(true, PresenceGate.MIN_GAP_MS * 2) == null);
        long later = PresenceGate.SAME_ID_GAP_MS + 1000;
        call.onSnapshot("aa", true, items(item("b1", 2)), 0, later);
        expect("... nouveau rev après SAME_ID_GAP : redemandable", call.nextToAsk(true, later) != null);
    }

    private static void windowResults() {
        for (Result r : Result.values()) {
            PresenceGate gate = new PresenceGate();
            ask(gate, "aa", items(item("b1", 1)), 0);
            gate.onAskSpoken(true, 500);
            expect("après la question avec empreinte : WINDOW (" + r + ")", gate.phase() == Phase.WINDOW
                    && gate.windowPending(1000));
            Item got = gate.onWindowResult(r, 5000);
            if (r == Result.ACCEPTED) {
                expect("ACCEPTED : DELIVERING + élément", got != null && "b1".equals(got.id)
                        && gate.phase() == Phase.DELIVERING);
                gate.onDelivered(6000);
                expect("onDelivered : IDLE", gate.phase() == Phase.IDLE);
            } else {
                expect(r + " : IDLE, rien livré", got == null && gate.phase() == Phase.IDLE);
            }
        }
        PresenceGate stale = new PresenceGate();
        ask(stale, "aa", items(item("b1", 1)), 0);
        stale.onAskSpoken(true, 0);
        expect("fenêtre sans résultat depuis 30 s : plus en attente", !stale.windowPending(PresenceGate.STALE_MS + 1));
    }

    /** Dossier prêt il y a {@code ageS} secondes, vu à l'instant {@code receivedAt}. */
    private static Item aged(String id, int rev, int ageS, long receivedAt) {
        return new Item(id, "message", rev, ageS, receivedAt);
    }

    private static void askWindow() {
        long window = 120000;
        Item fresh = aged("b1", 1, 10, 0);
        expect("âge 10 s : dans la fenêtre de 120 s", PresenceGate.withinAskWindow(fresh, 0, window));
        expect("âge 10 s + 110 s écoulés = 120 s : encore dans la fenêtre", PresenceGate.withinAskWindow(fresh, 110000, window));
        expect("âge 10 s + 111 s écoulés : hors fenêtre", !PresenceGate.withinAskWindow(fresh, 111000, window));
        expect("âge inconnu (ancien serveur) : jamais hors fenêtre", PresenceGate.withinAskWindow(item("b2", 1), 9999999, window));
        expect("âge déjà au-delà à la réception : hors fenêtre", !PresenceGate.withinAskWindow(aged("b3", 1, 500, 0), 0, window));
        PresenceGate gate = new PresenceGate();
        gate.onSnapshot("aa", true, items(aged("b1", 1, 100, 0)), 0, 120000, 0);
        expect("dossier prêt depuis 100 s : question permise", gate.nextToAsk(true, 0) != null);
        gate.cancel(1);
        PresenceGate late = new PresenceGate();
        late.onSnapshot("aa", true, items(aged("b1", 1, 100, 0)), 0, 120000, 25000);
        expect("dossier prêt depuis 125 s : plus de question spontanée", late.nextToAsk(true, 25000) == null);
        expect("... mais toujours livrable sur demande (chemin A)", late.onWakeCommand("parle", 25000).kind == Command.Kind.DELIVER);
        PresenceGate wide = new PresenceGate();
        wide.onSnapshot("aa", true, items(aged("b1", 1, 100, 0)), 0, 900000, 25000);
        expect("fenêtre réglée à 900 s : question permise", wide.nextToAsk(true, 25000) != null);
        PresenceGate renewed = new PresenceGate();
        renewed.onSnapshot("aa", true, items(aged("b1", 2, 0, 600000)), 0, 120000, 600000);
        expect("nouveau message (âge remis à zéro) : question permise", renewed.nextToAsk(true, 600000) != null);
    }

    /**
     * Cahier 1.15 §5.4 : une seule question par version de dossier. La suite d'une conversation (même dossier, nouvelle
     * rev prête depuis 0 s) se redemande après l'écart minimal ; la règle 1.14 « 30 min par dossier » ne vaut plus que
     * pour un dossier sans âge connu (ancien serveur), où la fenêtre ne protège pas.
     */
    private static void nextRevision() {
        long window = 120000;
        PresenceGate gate = new PresenceGate();
        gate.onSnapshot("aa", true, items(aged("b1", 1, 0, 0)), 0, window, 0);
        Item first = gate.nextToAsk(true, 0);
        expect("rev 1 prête : question", first != null && gate.onFreshCheck(fresh("aa", false, false, first), 0));
        finishNoAnswer(gate, 1000);
        long soon = PresenceGate.MIN_GAP_MS / 2;
        gate.onSnapshot("aa", true, items(aged("b1", 2, 0, soon)), 0, window, soon);
        expect("même dossier, rev 2 avant MIN_GAP : rien", gate.nextToAsk(true, soon) == null);
        long fiveMin = 5 * MIN;
        gate.onSnapshot("aa", true, items(aged("b1", 2, 0, fiveMin)), 0, window, fiveMin);
        Item second = gate.nextToAsk(true, fiveMin);
        expect("même dossier, rev 2 prête depuis 0 s, 5 min après : question", second != null
                && "b1".equals(second.id) && second.rev == 2);
        expect("... posée", second != null && gate.onFreshCheck(fresh("aa", false, false, second), fiveMin));
        finishNoAnswer(gate, fiveMin + 1000);
        gate.onUserGesture();
        long later = fiveMin + 2 * MIN;
        gate.onSnapshot("aa", true, items(aged("b1", 2, 60, later)), 0, window, later);
        expect("... même rev 2 : jamais redemandée", gate.nextToAsk(true, later) == null);
        PresenceGate old = new PresenceGate();
        expect("sans âge (ancien serveur) : rev 1 posée", ask(old, "aa", items(item("b1", 1)), 0));
        finishNoAnswer(old, 1000);
        old.onSnapshot("aa", true, items(item("b1", 2)), 0, fiveMin);
        expect("sans âge : rev 2 à 5 min refusée (30 min par dossier, 1.14)", old.nextToAsk(true, fiveMin) == null);
    }

    private static void perHourSetting() {
        PresenceGate gate = new PresenceGate();
        int count = 0;
        long now = 0;
        for (int k = 0; k < 20; k++) {
            gate.onSnapshot("aa", true, items(item("b" + (k + 1), 1)), 0, now);
            Item candidate = gate.nextToAsk(true, now, 2);
            if (candidate != null && gate.onFreshCheck(fresh("aa", false, false, candidate), now)) {
                count++;
                finishNoAnswer(gate, now + 100);
                gate.onUserGesture();
            }
            now += PresenceGate.MIN_GAP_MS;
        }
        expect("copilot_per_hour = 2 : deux questions en une heure (" + count + ")", count == 2);
        PresenceGate high = new PresenceGate();
        int many = 0;
        now = 0;
        for (int k = 0; k < 20; k++) {
            high.onSnapshot("aa", true, items(item("b" + (k + 1), 1)), 0, now);
            Item candidate = high.nextToAsk(true, now, 20);
            if (candidate != null && high.onFreshCheck(fresh("aa", false, false, candidate), now)) {
                many++;
                finishNoAnswer(high, now + 100);
                high.onUserGesture();
            }
            now += PresenceGate.MIN_GAP_MS;
        }
        expect("copilot_per_hour = 20 : une question par minute (" + many + ")", many == 20);
        PresenceGate relu = new PresenceGate();
        relu.onSnapshot("aa", true, items(item("b1", 1)), 0, 0);
        expect("valeur 0 ou négative : au moins 1", relu.nextToAsk(true, 0, 0) != null);
    }

    private static void triggerItem() {
        PresenceGate gate = new PresenceGate();
        List<Item> two = items(item("b1", 1), item("b2", 2));
        gate.onSnapshot("aa", true, two, 0, 0);
        Item candidate = gate.nextToAsk(true, 0);
        // Le plus ancien (b1) est le candidat ; on simule un candidat plus récent en posant d'abord b1 comme déjà demandé.
        gate.onFreshCheck(fresh("aa", false, false, item("b1", 1), item("b2", 2)), 100);
        expect("sans déclencheur distinct : le plus ancien", candidate != null && "b1".equals(gate.itemForCommand(200).id));
        PresenceGate recent = new PresenceGate();
        recent.onSnapshot("aa", true, items(item("b2", 2)), 0, 0);
        recent.nextToAsk(true, 0);
        recent.onFreshCheck(fresh("aa", false, false, item("b2", 2)), 100);
        recent.onAskSpoken(false, 150);
        recent.onSnapshot("aa", true, items(item("b1", 1), item("b2", 2)), 0, 200);
        expect("hors des 30 s : le plus ancien", "b1".equals(recent.itemForCommand(100 + PresenceGate.TRIGGER_WINDOW_MS + 1).id));
        PresenceGate trig = new PresenceGate();
        trig.onSnapshot("aa", true, items(item("b2", 2)), 0, 0);
        trig.nextToAsk(true, 0);
        trig.onFreshCheck(fresh("aa", false, false, item("b2", 2)), 100);
        trig.onAskSpoken(false, 200);
        trig.onSnapshot("aa", true, items(item("b1", 1), item("b2", 2)), 0, 300);
        expect("dans les 30 s : le dossier qui a déclenché la question (b2), pas le plus ancien (b1)",
                "b2".equals(trig.itemForCommand(5000).id));
        expect("... aussi par « parle » (chemin A)", "b2".equals(trig.onWakeCommand("parle", 6000).item.id));
        PresenceGate gone = new PresenceGate();
        gone.onSnapshot("aa", true, items(item("b2", 2)), 0, 0);
        gone.nextToAsk(true, 0);
        gone.onFreshCheck(fresh("aa", false, false, item("b2", 2)), 100);
        gone.onSnapshot("aa", true, items(item("b1", 1)), 0, 200);
        expect("déclencheur plus prêt : le plus ancien disponible", "b1".equals(gone.itemForCommand(5000).id));
        PresenceGate aborted = new PresenceGate();
        aborted.onSnapshot("aa", true, items(item("b2", 2)), 0, 0);
        aborted.nextToAsk(true, 0);
        aborted.onFreshCheck(fresh("aa", false, false, item("b2", 2)), 100);
        aborted.onAskAborted(150);
        aborted.onSnapshot("aa", true, items(item("b1", 1), item("b2", 2)), 0, 200);
        expect("question retirée : plus de déclencheur, le plus ancien", "b1".equals(aborted.itemForCommand(300).id));
    }

    private static void pathA() {
        PresenceGate gate = new PresenceGate();
        gate.onSnapshot("aa", true, items(item("b1", 1), item("b2", 2)), 0, 0);
        Command c = gate.onWakeCommand("parle", 0);
        expect("chemin A sans question ni empreinte : DELIVER, plus ancien", c.kind == Command.Kind.DELIVER
                && "b1".equals(c.item.id) && gate.phase() == Phase.DELIVERING);
        expect("pas de double livraison pendant DELIVERING", gate.onWakeCommand("parle", 100).kind == Command.Kind.NONE);
        gate.onDelivered(200);
        PresenceGate prep = new PresenceGate();
        prep.onSnapshot("aa", true, items(), 2, 0);
        Command p = prep.onWakeCommand("parle", 0);
        expect("rien de prêt, dossier en préparation : PREPARING", p.kind == Command.Kind.PREPARING
                && PresenceGate.PREPARING_SAY.equals(p.say));
        PresenceGate empty = new PresenceGate();
        empty.onSnapshot("aa", true, items(), 0, 0);
        expect("aucun dossier : refusé", empty.onWakeCommand("parle", 0).kind == Command.Kind.NONE);
        PresenceGate phrases = new PresenceGate();
        phrases.onSnapshot("aa", true, items(item("b1", 1)), 0, 0);
        expect("« Jarvis, parle » après WakePhrase.match", PresenceGate.isParleCommand(WakePhrase.match("Jarvis, parle")));
        expect("« parle-moi de la météo » refusé", !PresenceGate.isParleCommand("parle-moi de la météo"));
        expect("« Parle. » accepté", PresenceGate.isParleCommand("Parle."));
        expect("« je t'écoute » accepté", PresenceGate.isParleCommand("Je t'écoute"));
        expect("« vas-y parle » accepté", PresenceGate.isParleCommand("vas-y parle"));
        expect("« oui parle » accepté", PresenceGate.isParleCommand("oui, parle"));
        expect("1.32 bis : « parle-moi » et « parlez » acceptés", PresenceGate.isParleCommand("Parle-moi.")
                && PresenceGate.isParleCommand("parlez"));
        expect("« je suis là » accepté", PresenceGate.isParleCommand("Je suis là"));
        expect("« il parle » refusé", !PresenceGate.isParleCommand("il parle"));
        expect("commande vide / null refusée", !PresenceGate.isParleCommand("") && !PresenceGate.isParleCommand(null));
        expect("« parle-moi de la météo » -> NONE", phrases.onWakeCommand("parle-moi de la météo", 0).kind == Command.Kind.NONE);
        PresenceGate during = new PresenceGate();
        ask(during, "aa", items(item("b1", 1)), 0);
        Command d = during.onWakeCommand("parle", 500);
        expect("chemin A pendant la question : annule et livre", d.kind == Command.Kind.DELIVER
                && during.phase() == Phase.DELIVERING);
        expect("le texte de la question ne contient jamais « Jarvis, parle »",
                !PresenceGate.QUESTION.toLowerCase().contains("jarvis, parle")
                        && !PresenceGate.QUESTION.toLowerCase().contains("parle"));
        expect("texte exact de la question", "Monsieur ? Êtes-vous présent ?".equals(PresenceGate.QUESTION));
    }

    /** 1.41 : le rang du PC (b9 + 8 chiffres) a ses propres compteurs ; l'écart de 60 s reste commun. */
    private static void pcCounters() {
        long gap = PresenceGate.MIN_GAP_MS;
        expect("1.41 id du PC : b9 + 8 chiffres", CopilotKinds.isPcId("b900000001") && !CopilotKinds.isPcId("b9")
                && !CopilotKinds.isPcId("b90000000") && !CopilotKinds.isPcId("b8000000001")
                && !CopilotKinds.isPcId("b9000000010") && !CopilotKinds.isPcId(null));
        // 1.51 : le topo (b7 + AAAAMMJJ) prend la voie séparée du PC : ses questions sans réponse n'éteignent pas les dossiers.
        PresenceGate topo = new PresenceGate();
        long tn = 0;
        for (int k = 1; k <= 2; k++) {
            expect("topo : question " + k, ask(topo, "aa", items(item("b72026112" + (7 + k), 1)), tn));
            finishNoAnswer(topo, tn + 1000);
            tn += gap;
        }
        expect("topo : muet comme le PC après 2 sans réponse", topo.pcMuted());
        expect("topo : le compteur des dossiers est intact", !topo.muted());
        PresenceGate order7 = new PresenceGate();
        order7.onSnapshot("aa", true, items(item("b720261128", 1), item("b8", 1)), 0, 0);
        expect("topo : un rappel ou un dossier passe avant", "b8".equals(order7.nextToAsk(true, 0).id));
        // Mutisme : deux questions du PC sans réponse n'éteignent pas les dossiers.
        PresenceGate gate = new PresenceGate();
        long now = 0;
        for (int k = 1; k <= 2; k++) {
            expect("PC : question " + k, ask(gate, "aa", items(item("b90000000" + k, 1)), now));
            finishNoAnswer(gate, now + 1000);
            now += gap;
        }
        expect("PC : muet après 2 sans réponse", gate.pcMuted());
        expect("PC muet : le compteur des dossiers est intact", !gate.muted());
        gate.onSnapshot("aa", true, items(item("b90000000" + 3, 1)), 0, now);
        expect("PC muet : plus de question du PC", gate.nextToAsk(true, now) == null);
        expect("PC muet : un dossier est quand même demandé", ask(gate, "aa", items(item("b5", 1)), now));
        finishNoAnswer(gate, now + 1000);
        now += gap;
        // Inverse : dossiers muets, le PC peut encore parler (compteur à part).
        PresenceGate inverse = new PresenceGate();
        now = 0;
        for (int k = 1; k <= 2; k++) {
            ask(inverse, "aa", items(item("b" + k, 1)), now);
            finishNoAnswer(inverse, now + 1000);
            now += gap;
        }
        expect("dossiers muets, PC pas muet", inverse.muted() && !inverse.pcMuted());
        expect("dossiers muets : la question du PC passe", ask(inverse, "aa", items(item("b900000001", 1)), now));
        // Quotas : la question du PC ne prend rien du quota copilot_per_hour, et inversement.
        PresenceGate quota = new PresenceGate();
        now = 0;
        int pcCount = 0;
        for (int k = 1; k <= 12; k++) {
            quota.onUserGesture();
            quota.onSnapshot("aa", true, items(item(String.format("b9%08d", k), 1)), 0, now);
            Item candidate = quota.nextToAsk(true, now, 1);
            if (candidate != null && quota.onFreshCheck(fresh("aa", false, false, candidate), now)) {
                pcCount++;
                finishNoAnswer(quota, now + 100);
            }
            now += gap;
        }
        expect("PC : plafond de " + PresenceGate.PC_MAX_PER_HOUR + " par heure, même si copilot_per_hour = 1 ("
                + pcCount + ")", pcCount == PresenceGate.PC_MAX_PER_HOUR);
        quota.onUserGesture();
        quota.onSnapshot("aa", true, items(item("b7", 1)), 0, now);
        expect("PC au plafond : un dossier garde son quota", quota.nextToAsk(true, now, 1) != null);
        PresenceGate hourPass = new PresenceGate();
        now = 0;
        for (int k = 1; k <= PresenceGate.PC_MAX_PER_HOUR; k++) {
            hourPass.onUserGesture();
            ask(hourPass, "aa", items(item(String.format("b9%08d", k), 1)), now);
            finishNoAnswer(hourPass, now + 100);
            now += gap;
        }
        hourPass.onUserGesture();
        hourPass.onSnapshot("aa", true, items(item("b900000099", 1)), 0, now);
        expect("PC : plafond atteint, plus de question", hourPass.nextToAsk(true, now) == null);
        long afterHour = 61 * MIN;
        hourPass.onSnapshot("aa", true, items(item("b900000099", 1)), 0, afterHour);
        expect("PC : l'heure écoulée, la question repart", hourPass.nextToAsk(true, afterHour) != null);
        // Dossier ou rappel prêt : toujours avant le PC ; bloqué, il retient le PC derrière lui.
        PresenceGate order = new PresenceGate();
        order.onSnapshot("aa", true, items(item("b8", 1), item("b900000001", 1)), 0, 0);
        Item first = order.nextToAsk(true, 0);
        expect("rappel/dossier prêt avant le PC", first != null && "b8".equals(first.id));
        PresenceGate blocked = new PresenceGate();
        now = 0;
        for (int k = 1; k <= 2; k++) {
            ask(blocked, "aa", items(item("b" + k, 1)), now);
            finishNoAnswer(blocked, now + 1000);
            now += gap;
        }
        blocked.onSnapshot("aa", true, items(item("b3", 1), item("b900000001", 1)), 0, now);
        expect("dossier prêt mais muet : le PC attend derrière lui", blocked.nextToAsk(true, now) == null);
        // Écart de 60 s commun.
        PresenceGate shared = new PresenceGate();
        ask(shared, "aa", items(item("b1", 1)), 0);
        finishNoAnswer(shared, 1000);
        shared.onSnapshot("aa", true, items(item("b900000001", 1)), 0, gap - 1);
        expect("écart de 60 s commun : PC refusé juste après un dossier", shared.nextToAsk(true, gap - 1) == null);
        expect("... puis permis à 60 s", shared.nextToAsk(true, gap) != null);
        PresenceGate sharedBack = new PresenceGate();
        ask(sharedBack, "aa", items(item("b900000001", 1)), 0);
        finishNoAnswer(sharedBack, 1000);
        sharedBack.onSnapshot("aa", true, items(item("b2", 1)), 0, gap - 1);
        expect("écart de 60 s commun : dossier refusé juste après le PC", sharedBack.nextToAsk(true, gap - 1) == null);
        // Réponses : « parle » remet à zéro le compteur du bon côté.
        PresenceGate reset = new PresenceGate();
        now = 0;
        for (int k = 1; k <= 2; k++) {
            ask(reset, "aa", items(item("b90000000" + k, 1)), now);
            finishNoAnswer(reset, now + 1000);
            now += gap;
        }
        reset.onSnapshot("aa", true, items(item("b900000003", 1)), 0, now);
        Command deliver = reset.onWakeCommand("parle", now);
        expect("« parle » livre le PC et le remet à zéro", deliver.kind == Command.Kind.DELIVER && !reset.pcMuted());
        // Annulation d'une question du PC : seul son compteur est défait.
        PresenceGate undo = new PresenceGate();
        ask(undo, "aa", items(item("b900000001", 1)), 0);
        undo.onAskAborted(10);
        expect("question du PC retirée : compteurs du PC défaits, ceux des dossiers intacts", !undo.pcMuted()
                && !undo.muted() && undo.nextToAsk(true, 20) != null);
    }

    /** 1.33 : jusqu'à quand une commande après le mot d'éveil peut être vérifiée comme « parle ». */
    private static void parleExpected() {
        long window = PresenceGate.DEFAULT_ASK_WINDOW_MS;
        long askedAt = 5000;
        PresenceGate fresh = new PresenceGate();
        fresh.onSnapshot("aa", true, items(item("b1", 1)), 0, 0);
        expect("1.33 aucune question posée : 0", fresh.parleExpectedUntil(askedAt) == 0);
        PresenceGate gate = new PresenceGate();
        List<Item> ready = items(item("b1", 1));
        expect("1.33 question posée", ask(gate, "aa", ready, askedAt));
        expect("1.33 question à l'instant : fin = question + fenêtre", gate.parleExpectedUntil(askedAt) == askedAt + window);
        expect("1.33 question à 31 s : attendu", gate.parleExpectedUntil(askedAt + 31000) == askedAt + window);
        expect("1.33 question à 120 s pile : attendu", gate.parleExpectedUntil(askedAt + window) == askedAt + window);
        expect("1.33 question à 121 s : 0", gate.parleExpectedUntil(askedAt + 121000) == 0);
        finishNoAnswer(gate, askedAt + 1000);
        expect("1.33 question dite, chemin A seul, à 31 s : attendu", gate.parleExpectedUntil(askedAt + 31000) != 0);

        PresenceGate custom = new PresenceGate();
        custom.onSnapshot("aa", true, ready, 0, 30000, 0);
        ask(custom, "aa", ready, askedAt);
        custom.onSnapshot("aa", true, ready, 0, 30000, askedAt);
        expect("1.33 fenêtre du serveur (30 s) respectée", custom.parleExpectedUntil(askedAt + 29000) == askedAt + 30000
                && custom.parleExpectedUntil(askedAt + 31000) == 0);

        PresenceGate aborted = new PresenceGate();
        ask(aborted, "aa", ready, askedAt);
        aborted.onAskAborted(askedAt + 100);
        expect("1.33 question annulée (onAskAborted) : 0", aborted.parleExpectedUntil(askedAt + 200) == 0);

        PresenceGate noReady = new PresenceGate();
        ask(noReady, "aa", ready, askedAt);
        noReady.onSnapshot("aa", true, items(), 0, askedAt + 500);
        expect("1.33 plus de dossier prêt : 0", noReady.parleExpectedUntil(askedAt + 1000) == 0);

        PresenceGate off = new PresenceGate();
        ask(off, "aa", ready, askedAt);
        off.onSnapshot("aa", false, ready, 0, askedAt + 500);
        expect("1.33 copilote désactivé : 0", off.parleExpectedUntil(askedAt + 1000) == 0);

        PresenceGate reboot = new PresenceGate();
        ask(reboot, "aa", ready, askedAt);
        reboot.onSnapshot("bb", true, ready, 0, askedAt + 500);
        expect("1.33 boot changé : 0", reboot.parleExpectedUntil(askedAt + 1000) == 0);

        PresenceGate delivering = new PresenceGate();
        ask(delivering, "aa", ready, askedAt);
        delivering.onWakeCommand("parle", askedAt + 500);
        expect("1.33 livraison en cours : 0", delivering.phase() == Phase.DELIVERING
                && delivering.parleExpectedUntil(askedAt + 600) == 0);
        delivering.onDelivered(askedAt + 700);
        expect("1.33 livraison finie, dossier encore prêt, dans la fenêtre : attendu",
                delivering.parleExpectedUntil(askedAt + 800) == askedAt + window);
    }
}
