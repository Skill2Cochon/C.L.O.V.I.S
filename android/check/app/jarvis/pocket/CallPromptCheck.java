package app.jarvis.pocket;

import app.jarvis.pocket.CallPrompt.Act;
import app.jarvis.pocket.CallPrompt.Button;
import app.jarvis.pocket.CallPrompt.Decision;
import app.jarvis.pocket.CallPrompt.Listen;
import app.jarvis.pocket.CallPrompt.Obs;
import app.jarvis.pocket.CallPrompt.Show;
import app.jarvis.pocket.CallPrompt.St;
import app.jarvis.pocket.CallPrompt.Start;

/** Banc PC de {@link CallPrompt} et de {@link CallNotices} : sonnerie, décroché, raccroché, manqué, repli, réglages. */
public final class CallPromptCheck {
    private static int failures;
    private static int cases;
    private static final long T0 = 1_000_000L;

    static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-76s %s%n", label, ok ? "OK" : "ECHEC");
    }

    /** Observation de base : réglage allumé, accessibilité reliée, appli choisie, case décochée. */
    static Obs ob(long t, int mode) {
        Obs o = new Obs();
        o.nowMs = T0 + t;
        o.mode = mode;
        o.noticePresent = mode != 0;
        o.listed = true;
        o.enabled = true;
        o.a11y = true;
        return o;
    }

    static Obs auto(Obs o) {
        o.auto = true;
        return o;
    }

    static Decision d(CallPrompt p, Obs o) {
        return p.observe(o);
    }

    static boolean is(Decision x, St st, Show show, Act act) {
        return x.next.state() == st && x.show == show && x.act == act;
    }

    public static void main(String[] args) {
        notices();
        disabled();
        ringAsking();
        autoRing();
        refresh();
        answered();
        endings();
        midCall();
        screening();
        settingsAndAccess();
        fallback();
        starting();
        outgoing();
        misc();
        review();
        System.out.println(failures == 0 ? "CallPromptCheck OK (" + cases + " cas)"
                : "CallPromptCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ CallNotices

    static void notices() {
        CallNotices c = CallNotices.none();
        expect("avis : inconnu au départ", c.callPackage(150, 1000).isEmpty() && c.isEmpty());
        CallNotices a = c.posted("k1", "com.whatsapp", 100, false);
        expect("avis : paquet de l'avis vu", "com.whatsapp".equals(a.callPackage(150, 1000)) && a.size() == 1);
        expect("avis : une autre clé ne l'efface pas", "com.whatsapp".equals(a.removed("k2").callPackage(150, 1000)));
        expect("avis : sa clé l'efface", a.removed("k1").callPackage(150, 1000).isEmpty() && a.removed("k1").isEmpty());
        expect("avis : paquet ou clé vide ignorés", a.posted("", "x", 1, false).size() == 1
                && a.posted("k", "", 1, false).size() == 1 && c.posted(null, null, 1, false).isEmpty());
        CallNotices two = a.posted("k9", "com.discord", 200, false);
        expect("avis : deux paquets frais = ambigu, aucun paquet attribué", two.callPackage(300, 1000).isEmpty()
                && two.size() == 2);
        expect("avis : un des deux parti, l'autre reste", "com.discord".equals(two.removed("k1").callPackage(300, 1000)));
        expect("avis : retrait sans avis connu sans effet", c.removed("k1").isEmpty());
        expect("avis : vidage à la déconnexion", two.cleared().isEmpty());
        CallNotices upd = a.posted("k1", "com.whatsapp", 5000, true);
        expect("avis : une mise à jour garde l'heure d'origine", upd.size() == 1
                && upd.freshRinging("com.whatsapp", 150, 100) && !upd.freshRinging("com.whatsapp", 300, 100));
        CallNotices ring = c.posted("r", "com.messagerie", 1000, true);
        expect("avis : écran plein récent = sonnerie", ring.freshRinging("com.messagerie", 1000 + 59_999, 60_000));
        expect("avis : périmé (60 s) = plus une sonnerie", !ring.freshRinging("com.messagerie", 1000 + 60_000, 60_000));
        expect("avis : « en cours » sans écran plein = pas une sonnerie",
                !a.freshRinging("com.whatsapp", 150, 60_000));
        expect("avis : autre paquet = pas une sonnerie", !ring.freshRinging("com.autre", 1001, 60_000));
        expect("avis : table immuable (l'ancienne n'a pas bougé)", a.size() == 1 && two.size() == 2 && c.isEmpty());
    }

    // ------------------------------------------------------------------ réglage éteint

    static void disabled() {
        CallPrompt p = CallPrompt.start();
        Obs o = auto(ob(0, 1));
        o.enabled = false;
        Decision x = d(p, o);
        expect("éteint : sonnerie sans pastille, rond, ni démarrage", is(x, St.NONE, Show.NONE, Act.NONE));
        o = auto(ob(5000, 3));
        o.enabled = false;
        expect("éteint : appel actif, case cochée : rien", is(d(x.next, o), St.NONE, Show.NONE, Act.NONE));
        Decision on = d(p, ob(0, 1));
        Obs off = ob(100, 1);
        off.enabled = false;
        Decision cut = d(on.next, off);
        expect("éteint en cours : tout retiré, état remis à zéro", is(cut, St.NONE, Show.NONE, Act.NONE));
        Decision back = d(cut.next, ob(200, 3));
        expect("réallumé en plein appel : jamais de pastille ni de démarrage", is(back, St.DONE, Show.NONE, Act.NONE));
    }

    // ------------------------------------------------------------------ pastille

    static void ringAsking() {
        Decision r = d(CallPrompt.start(), ob(0, 1));
        expect("sonnerie : pastille et relecture des réglages", is(r, St.ASKING, Show.PILL, Act.REFRESH));
        Decision r2 = d(r.next, ob(500, 1));
        expect("sonnerie : la pastille reste, rien d'autre", is(r2, St.ASKING, Show.PILL, Act.NONE));
        Decision t = r2.next.press(Button.TRANSCRIBE, 1, T0 + 600);
        expect("« Transcrire » avant le décroché : accord dit, rien n'est écouté", is(t, St.ARMED, Show.PILL_OK, Act.NONE));
        Decision ok = d(t.next, ob(800, 1));
        expect("accord : 1,2 s de texte", is(ok, St.ARMED, Show.PILL_OK, Act.NONE));
        Decision dot = d(ok.next, ob(1900, 1));
        expect("accord puis rond d'attente", is(dot, St.ARMED, Show.DOT, Act.NONE));
        Decision still = d(dot.next, ob(20_000, 1));
        expect("armé : aucun démarrage tant que ça sonne, même longtemps", is(still, St.ARMED, Show.DOT, Act.NONE));
        Decision answer = d(still.next, ob(21_000, 3));
        expect("décroché : démarrage de l'écoute par « Transcrire »", is(answer, St.STARTING, Show.DOT, Act.START_PROMPT));
        Obs held = ob(21_500, 3);
        held.start = Start.OK;
        held.listen = Listen.CALL;
        Decision h = d(answer.next, held);
        expect("l'écoute tient le micro : HELD, le rond attend la grande puce", is(h, St.HELD, Show.DOT, Act.NONE));
        Obs later = ob(21_500 + ListenTuning.MIC_CHIP_MS, 3);
        later.listen = Listen.CALL;
        expect("après la grande puce : contour", is(d(h.next, later), St.HELD, Show.RING, Act.NONE));
        later.recChangedMs = later.nowMs - 100;
        expect("changement d'enregistrement : le rond revient à sa place", is(d(h.next, later), St.HELD, Show.DOT, Act.NONE));
        later.recChangedMs = 0;
        later.silenced = true;
        expect("Jarvis rendu muet : pas de contour", is(d(h.next, later), St.HELD, Show.NONE, Act.NONE));
        Decision no = d(CallPrompt.start(), ob(0, 1)).next.press(Button.NO, 1, T0 + 100);
        expect("« Non » : plus rien", is(no, St.DONE, Show.NONE, Act.NONE));
        expect("« Non » puis décroché : rien n'est écouté", is(d(no.next, ob(5000, 3)), St.DONE, Show.NONE, Act.NONE));
        Decision swipe = d(CallPrompt.start(), ob(0, 1)).next.press(Button.NO, 1, T0 + 100);
        expect("glissement vers le haut = Non", swipe.next.state() == St.DONE);
        expect("appui hors pastille sans effet", CallPrompt.start().press(Button.TRANSCRIBE, 3, T0).act == Act.NONE
                && CallPrompt.start().press(Button.TRANSCRIBE, 3, T0).next.state() == St.NONE);
        Obs ul = ob(0, 1);
        ul.listed = false;
        expect("appli non cochée : rien", is(d(CallPrompt.start(), ul), St.NONE, Show.NONE, Act.NONE));
        Obs seen = ob(0, 0);
        Decision z = d(CallPrompt.start(), seen);
        expect("rien ne sonne : rien", is(z, St.NONE, Show.NONE, Act.NONE));
    }

    // ------------------------------------------------------------------ case « Activer par défaut »

    static void autoRing() {
        Decision r = d(CallPrompt.start(), auto(ob(0, 1)));
        expect("case cochée : rond seul, aucun choix", is(r, St.AUTO_WAIT, Show.DOT, Act.REFRESH));
        Decision r2 = d(r.next, auto(ob(2000, 1)));
        expect("case cochée : aucun démarrage pendant la sonnerie", is(r2, St.AUTO_WAIT, Show.DOT, Act.NONE));
        Decision a = d(r2.next, auto(ob(3000, 3)));
        expect("case cochée : l'écoute démarre seule au décroché", is(a, St.STARTING, Show.DOT, Act.START_AUTO));
        expect("case cochée : aucun appui possible", a.next.press(Button.TRANSCRIBE, 3, T0).act == Act.NONE);
        Decision miss = d(r2.next, auto(ob(5000, 0)));
        Decision miss2 = d(miss.next, auto(ob(7000, 0)));
        expect("case cochée, appel manqué : rien n'est écouté", miss2.next.state() == St.ENDED_WAIT
                && miss2.act == Act.NONE && miss2.show == Show.NONE);
        Obs na = auto(ob(0, 1));
        na.a11y = false;
        expect("case cochée sans accessibilité : rien (silence du micro)", is(d(CallPrompt.start(), na), St.DONE,
                Show.NONE, Act.NONE));
    }

    static void refresh() {
        Obs cached = ob(0, 1);
        cached.refreshDone = false;
        Decision r = d(CallPrompt.start(), cached);
        Obs fresh = auto(ob(300, 1));
        Decision x = d(r.next, fresh);
        expect("relecture : la case cochée change la pastille en rond", is(x, St.AUTO_WAIT, Show.DOT, Act.NONE));
        Obs c2 = auto(ob(0, 1));
        Decision r2 = d(CallPrompt.start(), c2);
        expect("relecture : la case décochée change le rond en pastille", is(d(r2.next, ob(300, 1)), St.ASKING, Show.PILL,
                Act.NONE));
        Obs wait = auto(ob(100, 3));
        wait.refreshDone = false;
        expect("relecture pas finie : aucun démarrage automatique", is(d(r2.next, wait), St.AUTO_WAIT, Show.DOT, Act.NONE));
        Obs gone = ob(300, 3);
        gone.refreshDone = true;
        Decision g = d(r2.next, gone);
        expect("relecture finie, case décochée, décroché : la pastille attend le choix", g.next.state() == St.ASKING
                && g.act == Act.NONE);
        Obs mid = ob(0, 1);
        mid.refreshDone = false;
        Decision m = d(CallPrompt.start(), mid);
        Decision pressed = m.next.press(Button.TRANSCRIBE, 1, T0 + 50);
        expect("« Transcrire » pendant la relecture : armé, la relecture ne change plus rien",
                pressed.next.state() == St.ARMED && d(pressed.next, auto(ob(300, 1))).next.state() == St.ARMED);
    }

    // ------------------------------------------------------------------ décroché sans réponse, fins

    static void answered() {
        Decision r = d(CallPrompt.start(), ob(0, 1));
        Decision a = d(r.next, ob(5000, 3));
        expect("décroché sans réponse : la pastille reste", is(a, St.ASKING, Show.PILL, Act.NONE));
        Decision a29 = d(a.next, ob(5000 + 29_000, 3));
        expect("décroché : encore là à 29 s", is(a29, St.ASKING, Show.PILL, Act.NONE));
        Decision t = a29.next.press(Button.TRANSCRIBE, 3, T0 + 5000 + 29_500);
        expect("« Transcrire » après le décroché : l'écoute démarre tout de suite", is(t, St.STARTING, Show.DOT,
                Act.START_PROMPT));
        Decision a31 = d(a29.next, ob(5000 + 31_000, 3));
        expect("décroché : à 30 s la pastille part, rien n'est écouté", is(a31, St.DONE, Show.NONE, Act.NONE));
        expect("après le délai : « Transcrire » ne démarre plus", a31.next.press(Button.TRANSCRIBE, 3, T0).act == Act.NONE);
        expect("après le délai : jamais reproposé", is(d(a31.next, ob(40_000, 3)), St.DONE, Show.NONE, Act.NONE));
    }

    static void endings() {
        Decision r = d(CallPrompt.start(), ob(0, 1));
        Obs o1 = ob(3000, 0);
        o1.noticePresent = false;
        Decision m1 = d(r.next, o1);
        expect("sonnerie coupée : un coup d'œil ne suffit pas (délai de grâce)", m1.next.state() == St.ASKING);
        Obs o2 = ob(3000 + ListenTuning.CALL_END_GRACE_MS, 0);
        o2.noticePresent = false;
        Decision m2 = d(m1.next, o2);
        expect("appel manqué : pastille retirée, ENDED_WAIT", is(m2, St.ENDED_WAIT, Show.NONE, Act.NONE));
        Obs o3 = ob(9000, 0);
        o3.noticePresent = true;
        expect("avis resté après la fin : aucune nouvelle proposition", d(m2.next, o3).next.state() == St.ENDED_WAIT);
        Obs ring = ob(9500, 1);
        expect("avis resté, nouvelle sonnerie : toujours rien", is(d(m2.next, ring), St.ENDED_WAIT, Show.NONE, Act.NONE));
        Obs gone = ob(10_000, 0);
        gone.noticePresent = false;
        Decision n = d(m2.next, gone);
        expect("avis parti : retour à NONE", is(n, St.NONE, Show.NONE, Act.NONE));
        expect("appel suivant : nouvelle pastille", is(d(n.next, ob(20_000, 1)), St.ASKING, Show.PILL, Act.REFRESH));
        // raccroché en HELD
        Obs hold = ob(0, 3);
        hold.listen = Listen.CALL;
        Decision armed = d(d(CallPrompt.start(), ob(-5000, 0)).next, ob(-1000, 1));
        Decision st = d(armed.next.press(Button.TRANSCRIBE, 1, T0 - 900).next, ob(0, 3));
        Obs ok = ob(500, 3);
        ok.start = Start.OK;
        Decision h = d(st.next, ok);
        expect("raccroché : le contour part, plus de reprise", h.next.state() == St.HELD);
        Obs idle = ob(8000, 0);
        idle.noticePresent = false;
        idle.listen = Listen.IDLE;
        Decision dn = d(h.next, idle);
        expect("écoute finie : DONE, plus de contour", is(dn, St.DONE, Show.NONE, Act.NONE));
        Obs again = ob(9000, 3);
        again.listen = Listen.CALL;
        expect("l'écoute ne reprend jamais seule", d(dn.next, again).next.state() == St.DONE);
        Obs after = ob(12_000, 0);
        after.noticePresent = false;
        Decision wait = d(dn.next, after);
        expect("DONE puis fin d'appel : ENDED_WAIT", wait.next.state() == St.ENDED_WAIT);
        Obs quiet = ob(14_000, 0);
        quiet.noticePresent = false;
        expect("ENDED_WAIT puis plus d'avis : NONE", d(wait.next, quiet).next.state() == St.NONE);
    }

    // ------------------------------------------------------------------ cas de mode

    static void midCall() {
        Decision x = d(CallPrompt.start(), auto(ob(0, 3)));
        expect("relance en plein appel (mode 3) : DONE, rien", is(x, St.DONE, Show.NONE, Act.NONE));
        Decision y = d(CallPrompt.start(), ob(0, 2));
        expect("relance en plein appel (mode 2) : DONE, rien", is(y, St.DONE, Show.NONE, Act.NONE));
        Decision z = d(CallPrompt.start(), ob(0, 1));
        expect("relance pendant la sonnerie : la pastille vient", z.next.state() == St.ASKING);
        // deux appels
        Obs ok = ob(500, 3);
        ok.listen = Listen.CALL;
        Decision held = d(d(z.next.press(Button.TRANSCRIBE, 3, T0 + 100).next, ok).next, ok);
        Obs second = ob(900, 1);
        second.listen = Listen.CALL;
        expect("deuxième appel pendant l'écoute : ignoré", d(held.next, second).next.state() == St.HELD
                && d(held.next, second).act == Act.NONE);
        Decision doneState = d(x.next, ob(2000, 1));
        expect("deuxième appel après un appel DONE : ignoré", doneState.next.state() == St.DONE
                && doneState.act == Act.NONE && doneState.show == Show.NONE);
        Obs mail = ob(0, 0);
        mail.ringFresh = true;
        mail.noticePresent = true;
        Decision v = d(CallPrompt.start(), mail);
        expect("messagerie à écran plein (mode normal) : pastille", is(v, St.ASKING, Show.PILL, Act.REFRESH));
        Obs old = ob(0, 0);
        old.noticePresent = true;
        old.ringFresh = false;
        expect("salon vocal « en cours » ancien : rien", is(d(CallPrompt.start(), old), St.NONE, Show.NONE, Act.NONE));
        Obs lateRing = ob(70_000, 0);
        lateRing.noticePresent = true;
        lateRing.ringFresh = false;
        Decision stale = d(v.next, lateRing);
        Decision stale2 = d(stale.next, ob(70_000 + 2000, 0));
        expect("avis périmé pendant la pastille : la pastille se retire", stale2.show == Show.NONE);
    }

    static void screening() {
        expect("filtrage (mode 4) : rien", is(d(CallPrompt.start(), ob(0, 4)), St.DONE, Show.NONE, Act.NONE));
        expect("redirection (mode 5) : rien", is(d(CallPrompt.start(), ob(0, 5)), St.DONE, Show.NONE, Act.NONE));
        expect("redirection (mode 6) : rien", is(d(CallPrompt.start(), ob(0, 6)), St.DONE, Show.NONE, Act.NONE));
        Decision r = d(CallPrompt.start(), ob(0, 1));
        expect("sonnerie puis filtrage : DONE", is(d(r.next, ob(500, 4)), St.DONE, Show.NONE, Act.NONE));
        Decision armed = r.next.press(Button.TRANSCRIBE, 1, T0 + 100);
        expect("armé puis filtrage : DONE, rien n'est écouté", is(d(armed.next, ob(500, 5)), St.DONE, Show.NONE, Act.NONE));
        Decision a = d(CallPrompt.start(), auto(ob(0, 1)));
        expect("rond puis filtrage : DONE", is(d(a.next, auto(ob(500, 6))), St.DONE, Show.NONE, Act.NONE));
    }

    static void settingsAndAccess() {
        Decision r = d(CallPrompt.start(), ob(0, 1));
        Obs lost = ob(500, 1);
        lost.a11y = false;
        expect("accessibilité perdue pendant la pastille : DONE", is(d(r.next, lost), St.DONE, Show.NONE, Act.NONE));
        Decision armed = r.next.press(Button.TRANSCRIBE, 1, T0 + 100);
        Obs lost2 = ob(3000, 3);
        lost2.a11y = false;
        expect("armé puis accessibilité perdue au décroché : pas de démarrage", is(d(armed.next, lost2), St.DONE,
                Show.NONE, Act.NONE));
        Decision held = heldPrompt();
        Obs noA = ob(9000, 3);
        noA.a11y = false;
        noA.listen = Listen.CALL;
        Decision keep = d(held.next, noA);
        expect("HELD sans accessibilité : la séance continue, fenêtres retirées", is(keep, St.HELD, Show.NONE, Act.NONE));
        Obs back = ob(9500, 3);
        back.listen = Listen.CALL;
        expect("accessibilité revenue : le contour revient", d(keep.next, back).show != Show.NONE);
        Obs autoChg = ob(9000, 3);
        autoChg.auto = true;
        autoChg.listen = Listen.CALL;
        expect("case cochée en cours d'appel : sans effet sur la séance", d(held.next, autoChg).next.state() == St.HELD);
        Obs lockedA = ob(0, 1);
        lockedA.locked = true;
        Decision l1 = d(CallPrompt.start(), lockedA);
        Decision l2 = d(CallPrompt.start(), ob(0, 1));
        expect("verrouillé : même décision (textes fixes)", l1.show == l2.show && l1.act == l2.act
                && l1.next.state() == l2.next.state());
        Obs lk = ob(0, 1);
        lk.locked = true;
        expect("verrouillé : « Transcrire » permis, rien d'autre", l1.next.press(Button.TRANSCRIBE, 1, T0).next.state()
                == St.ARMED && lk.locked);
    }

    static Decision heldPrompt() {
        Decision r = d(CallPrompt.start(), ob(0, 1));
        Decision s = d(r.next.press(Button.TRANSCRIBE, 1, T0 + 50).next, ob(1000, 3));
        Obs ok = ob(1500, 3);
        ok.listen = Listen.CALL;
        ok.start = Start.OK;
        return d(s.next, ok);
    }

    static void fallback() {
        Decision r = d(CallPrompt.start(), ob(0, 1));
        Obs refused = ob(300, 1);
        refused.windowRefused = true;
        Decision f1 = d(r.next, refused);
        expect("fenêtre refusée pendant la sonnerie : DONE, pas encore de notification", is(f1, St.DONE, Show.NONE,
                Act.NONE));
        Decision f2 = d(f1.next, ob(600, 1));
        expect("notification : pas avant le mode d'appel", f2.act == Act.NONE);
        Decision f3 = d(f2.next, ob(5000, 3));
        expect("notification de repli dès le mode d'appel", f3.act == Act.OFFER_NOTIFICATION && f3.show == Show.NONE);
        Decision f4 = d(f3.next, ob(5500, 3));
        expect("notification de repli : une seule fois", f4.act == Act.NONE);
        Obs e1 = ob(9000, 0);
        e1.noticePresent = false;
        Obs e3 = ob(9000 + 2000, 0);
        e3.noticePresent = false;
        Decision e4 = d(d(f4.next, e1).next, e3);
        expect("fin d'appel : la notification de repli est retirée", e4.act == Act.CANCEL_OFFER);
        // refusée pendant un appel déjà en cours (sortant)
        Decision base = d(CallPrompt.start(), ob(0, 0));
        Decision out = d(base.next, ob(500, 2));
        Obs ref = ob(700, 2);
        ref.windowRefused = true;
        Decision o2 = d(out.next, ref);
        expect("sortant, fenêtre refusée : notification tout de suite", o2.act == Act.OFFER_NOTIFICATION);
        Obs autoRefused = auto(ob(300, 1));
        autoRefused.windowRefused = true;
        Decision ar = d(d(CallPrompt.start(), auto(ob(0, 1))).next, autoRefused);
        expect("case cochée, fenêtre refusée : DONE, pas d'écoute sans signal visible", ar.next.state() == St.DONE
                && ar.act == Act.NONE);
        Decision ar2 = d(ar.next, auto(ob(600, 3)));
        expect("case cochée, fenêtre refusée : notification de repli au décroché, aucun démarrage seul",
                ar2.act == Act.OFFER_NOTIFICATION);
        Decision armedRefused = d(d(CallPrompt.start(), ob(0, 1)).next.press(Button.TRANSCRIBE, 1, T0 + 10).next, ob(100, 1));
        Obs refusedDot = ob(300, 1);
        refusedDot.windowRefused = true;
        Decision ard = d(armedRefused.next, refusedDot);
        expect("armé par « Transcrire », rond refusé : le choix de l'auteur tient, démarrage au décroché",
                ard.next.state() == St.ARMED && d(ard.next, ob(600, 3)).act == Act.START_PROMPT);
    }

    static void starting() {
        Decision armed = d(CallPrompt.start(), ob(0, 1));
        Decision st = armed.next.press(Button.TRANSCRIBE, 3, T0 + 100);
        expect("démarrage : départ immédiat si décroché", st.act == Act.START_PROMPT && st.next.state() == St.STARTING);
        Obs retry = ob(200, 3);
        retry.start = Start.RETRY;
        retry.listen = Listen.CLOSING;
        expect("écoute de pièce en fermeture : pas de nouvel essai avant 500 ms", d(st.next, retry).act == Act.NONE);
        retry.nowMs = T0 + 100 + 500;
        Decision r1 = d(st.next, retry);
        expect("écoute de pièce en fermeture : nouvel essai après 500 ms", r1.act == Act.START_PROMPT
                && r1.next.state() == St.STARTING);
        retry.nowMs = T0 + 100 + 5000;
        expect("fermeture trop longue (5 s) : on abandonne", d(r1.next, retry).next.state() == St.DONE);
        Obs refused = ob(300, 3);
        refused.start = Start.REFUSED;
        Decision rf = d(st.next, refused);
        expect("refus de démarrage : DONE, aucun autre essai", is(rf, St.DONE, Show.NONE, Act.NONE));
        Obs silent = ob(100 + ListenTuning.START_GUARD_MS + 5, 3);
        expect("pilote muet trop longtemps : DONE", d(st.next, silent).next.state() == St.DONE);
        Obs hangUp = ob(400, 0);
        hangUp.noticePresent = false;
        expect("raccroché pendant le démarrage : ENDED_WAIT", d(st.next, hangUp).next.state() == St.ENDED_WAIT);
        Obs direct = ob(300, 3);
        direct.listen = Listen.CALL;
        expect("l'écoute d'appel tient déjà : HELD", d(st.next, direct).next.state() == St.HELD);
    }

    static void outgoing() {
        Decision zero = d(CallPrompt.start(), ob(0, 0));
        Decision out = d(zero.next, ob(800, 2));
        expect("sortant : même pastille, relecture", is(out, St.ASKING, Show.PILL, Act.REFRESH));
        Decision late = d(out.next, ob(800 + 29_000, 2));
        expect("sortant : encore là à 29 s", late.next.state() == St.ASKING);
        Decision gone = d(late.next, ob(800 + 31_000, 2));
        expect("sortant : 30 s plus tard elle part, rien n'est écouté", is(gone, St.DONE, Show.NONE, Act.NONE));
        Decision auto = d(d(CallPrompt.start(), ob(0, 0)).next, auto(ob(800, 2)));
        expect("sortant, case cochée : rond puis démarrage seul", auto.next.state() == St.AUTO_WAIT
                && d(auto.next, auto(ob(1300, 2))).act == Act.START_AUTO);
        expect("sortant sans NONE vu avant (relance) : DONE", is(d(CallPrompt.start(), ob(0, 2)), St.DONE, Show.NONE,
                Act.NONE));
        Obs unl = ob(500, 2);
        unl.listed = false;
        Decision w = d(zero.next, unl);
        expect("sortant, paquet pas encore connu : on attend", w.next.state() == St.NONE && w.show == Show.NONE);
        Decision came = d(w.next, ob(1500, 2));
        expect("sortant, paquet connu un peu après : la pastille vient", came.next.state() == St.ASKING);
        Obs unl2 = ob(500 + 31_000, 2);
        unl2.listed = false;
        expect("sortant, paquet jamais connu : DONE", d(w.next, unl2).next.state() == St.DONE);
        Decision t = out.next.press(Button.TRANSCRIBE, 2, T0 + 900);
        expect("sortant : « Transcrire » démarre tout de suite", t.act == Act.START_PROMPT);
    }

    static void misc() {
        CallPrompt p = CallPrompt.start();
        d(p, ob(0, 1));
        expect("immuabilité : observer ne change pas l'état d'origine", p.state() == St.NONE);
        Decision r = d(p, ob(0, 1));
        r.next.press(Button.NO, 1, T0);
        expect("immuabilité : appuyer ne change pas l'état d'origine", r.next.state() == St.ASKING);
        // aucune sortie de démarrage hors mode d'appel, quelle que soit la suite d'observations
        Decision x = d(CallPrompt.start(), auto(ob(0, 1)));
        boolean never = true;
        CallPrompt cur = x.next;
        int[] modes = {1, 1, 0, 1, 0, 1};
        for (int i = 0; i < modes.length; i++) {
            Decision y = d(cur, auto(ob(1000L * (i + 1), modes[i])));
            never &= y.act != Act.START_AUTO && y.act != Act.START_PROMPT;
            cur = y.next;
        }
        expect("aucun démarrage tant que l'appel n'est pas décroché (rond)", never);
        Decision a = d(CallPrompt.start(), ob(0, 1));
        CallPrompt armed = a.next.press(Button.TRANSCRIBE, 1, T0 + 10).next;
        boolean never2 = true;
        for (int i = 0; i < modes.length; i++) {
            Decision y = d(armed, ob(1000L * (i + 1), modes[i]));
            never2 &= y.act != Act.START_AUTO && y.act != Act.START_PROMPT;
            armed = y.next;
        }
        expect("aucun démarrage tant que l'appel n'est pas décroché (armé)", never2);
        Obs sil = ob(0, 1);
        sil.listen = Listen.CALL;
        Decision z = d(CallPrompt.start(), sil);
        expect("une écoute de pièce en cours à la sonnerie ne change pas la pastille", z.next.state() == St.ASKING);
    }

    // ------------------------------------------------------------------ reprise après relecture (1.36 lot 4)

    static void review() {
        // S1 : l'appel est rattaché à SON avis (frais, un seul paquet), jamais au plus ancien
        CallNotices old = CallNotices.none().posted("v", "com.discord", 1000, false);
        CallNotices fresh = old.posted("g", "com.dialer", 500_000, true);
        expect("S1 avis : vieux salon vocal + appel frais d'un autre paquet = paquet de l'appel frais",
                "com.dialer".equals(fresh.callPackage(500_100, 60_000)));
        expect("S1 avis : seul un vieil avis = aucun paquet (ni pastille ni écoute)",
                old.callPackage(500_000, 60_000).isEmpty());
        CallNotices both = CallNotices.none().posted("v", "com.discord", 499_000, false).posted("g", "com.dialer", 500_000,
                true);
        expect("S1 avis : deux paquets frais = ambigu, aucun paquet", both.callPackage(500_100, 60_000).isEmpty());
        java.util.Set<String> apps = new java.util.HashSet<>(java.util.Arrays.asList("com.discord"));
        Obs gsm = auto(ob(0, 1));
        gsm.listed = apps.contains(fresh.callPackage(500_100, 60_000));
        expect("S1 scénario : Discord seul coché, vieil avis Discord, appel d'un composeur non coché : rien",
                is(d(CallPrompt.start(), gsm), St.NONE, Show.NONE, Act.NONE));
        Obs gsm2 = auto(ob(0, 1));
        gsm2.listed = apps.contains(both.callPackage(500_100, 60_000));
        expect("S1 scénario : deux avis frais (ambigu) : aucun démarrage automatique",
                is(d(CallPrompt.start(), gsm2), St.NONE, Show.NONE, Act.NONE));
        expect("S1 avis : publié dans le futur (horloge reculée) compte comme frais", "com.dialer".equals(
                CallNotices.none().posted("g", "com.dialer", 600_000, true).callPackage(500_000, 60_000)));

        // J2 : un avis qui perd ses critères est retiré
        expect("J2 avis : appel en cours compte", CallNotices.counts(true, true, false));
        expect("J2 avis : appel à écran plein compte", CallNotices.counts(true, false, true));
        expect("J2 avis : appel manqué (ni en cours ni écran plein) ne compte plus", !CallNotices.counts(true, false, false));
        expect("J2 avis : autre catégorie ne compte pas", !CallNotices.counts(false, true, true));

        // J1 : pas de boucle serrée sur un refus de fenêtre
        expect("J1 refus : même forme déjà refusée, pas de nouvel ajout", !OverlayRetry.retry(Show.DOT, Show.DOT));
        expect("J1 refus : autre forme, nouvel essai", OverlayRetry.retry(Show.RING, Show.DOT)
                && OverlayRetry.retry(Show.PILL, Show.NONE));
        expect("J1 refus : coup d'œil immédiat seulement quand la machine peut réagir",
                OverlayRetry.pokeAfterRefusal(St.ASKING) && OverlayRetry.pokeAfterRefusal(St.AUTO_WAIT)
                && !OverlayRetry.pokeAfterRefusal(St.HELD) && !OverlayRetry.pokeAfterRefusal(St.STARTING)
                && !OverlayRetry.pokeAfterRefusal(St.ARMED) && !OverlayRetry.pokeAfterRefusal(St.DONE));

        // J3 : le serveur répond après la garde de 12 s, l'écoute d'appel tient quand même : contour
        Decision st = d(d(CallPrompt.start(), auto(ob(0, 1))).next, auto(ob(1500, 3)));
        expect("J3 démarrage : START_AUTO donné", st.act == Act.START_AUTO && st.next.state() == St.STARTING);
        Decision slow = d(st.next, auto(ob(1500 + ListenTuning.START_GUARD_MS + 10, 3)));
        expect("J3 démarrage : sans nouvelle après la garde, DONE", slow.next.state() == St.DONE);
        Obs late = auto(ob(1500 + ListenTuning.START_GUARD_MS + 3000, 3));
        late.listen = Listen.CALL;
        Decision held = d(slow.next, late);
        expect("J3 démarrage lent : l'écoute tient le micro, retour en HELD avec le rond", held.next.state() == St.HELD
                && held.show == Show.DOT);
        Obs lateNo = ob(5000, 3);
        lateNo.listen = Listen.CALL;
        Decision noStart = d(d(CallPrompt.start(), ob(0, 1)).next.press(Button.NO, 1, T0 + 10).next, lateNo);
        expect("J3 sans ordre de démarrage : une écoute d'appel qui apparaît ne ramène pas de contour",
                noStart.next.state() == St.DONE && noStart.show == Show.NONE);

        // M1 : en ENDED_WAIT, un appel actif sans avis ne rouvre jamais la pastille
        Obs e1 = ob(10_000, 0);
        e1.noticePresent = false;
        Decision w1 = d(d(CallPrompt.start(), ob(0, 1)).next, e1);
        Obs e2 = ob(10_000 + ListenTuning.CALL_END_GRACE_MS, 0);
        e2.noticePresent = false;
        Decision w2 = d(w1.next, e2);
        Obs live = ob(14_000, 3);
        live.noticePresent = false;
        Decision w3 = d(w2.next, live);
        expect("M1 ENDED_WAIT : appel actif sans avis, la pastille ne revient pas et l'état tient", w2.next.state()
                == St.ENDED_WAIT && w3.next.state() == St.ENDED_WAIT && w3.show == Show.NONE && w3.act == Act.NONE);

        // M2 : en HELD, tout état d'écoute autre que l'appel retire le contour
        Decision h = heldPrompt();
        Obs closing = ob(9000, 3);
        closing.listen = Listen.CLOSING;
        expect("M2 HELD + clôture : DONE, contour retiré", is(d(h.next, closing), St.DONE, Show.NONE, Act.NONE));
        Obs other = ob(9000, 3);
        other.listen = Listen.OTHER;
        expect("M2 HELD + écoute de pièce : DONE, contour retiré", is(d(h.next, other), St.DONE, Show.NONE, Act.NONE));

        // S3 : la seule garde « CALL_AUTO exige la case cochée » est dans du code pur
        ListenState.Origin autoOrigin = ListenState.Origin.CALL_AUTO;
        expect("S3 admission : CALL_AUTO avec la case cochée", ListenCallStart.admit(autoOrigin, true, true));
        expect("S3 admission : CALL_AUTO sans la case, refusé", !ListenCallStart.admit(autoOrigin, true, false));
        expect("S3 admission : CALL_PROMPT accepté sans la case",
                ListenCallStart.admit(ListenState.Origin.CALL_PROMPT, true, false));
        expect("S3 admission : réglage éteint, rien", !ListenCallStart.admit(ListenState.Origin.CALL_PROMPT, false, true)
                && !ListenCallStart.admit(autoOrigin, false, true));
        expect("S3 admission : bouton, voix, confirmation de pièce ne sont jamais des entrées d'appel",
                !ListenCallStart.admit(ListenState.Origin.BUTTON, true, true)
                && !ListenCallStart.admit(ListenState.Origin.VOICE, true, true)
                && !ListenCallStart.admit(ListenState.Origin.OFFER_CONFIRM, true, true));
    }
}
