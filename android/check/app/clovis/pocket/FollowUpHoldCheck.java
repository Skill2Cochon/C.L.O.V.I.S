package app.clovis.pocket;

/**
 * Banc PC (java pur) de {@link FollowUpHold} (1.27, micro tenu ouvert pendant la parole) avec {@link FollowUpGate}.
 * Horloge factice. usage : FollowUpHoldCheck
 */
public final class FollowUpHoldCheck {
    private static final long SLICE_MS = FollowUpHold.SLICE_SAMPLES / 16;
    private static int failures;

    public static void main(String[] args) {
        decision();
        pageArm();
        cancellations();
        gateRefuses();
        switchAtSpeechEnd();
        speechResumes();
        speechEndsBeforeFirstRead();
        reviewFixes();
        refundOnCut();
        System.out.println(failures == 0 ? "FollowUpHoldCheck OK" : "FollowUpHoldCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-74s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean hold(boolean speaking, boolean pageMic, boolean expected, boolean gateOpen, boolean busy,
                                boolean silenced) {
        return FollowUpHold.shouldHold(speaking, pageMic, expected, gateOpen, busy, silenced);
    }

    private static void decision() {
        expect("parole + suite attendue + porte ouverte : micro tenu", hold(true, false, true, true, false, false));
        expect("pas de parole : rien à tenir (veille normale)", !hold(false, false, true, true, false, false));
        expect("aucune suite attendue : micro rendu pendant la parole", !hold(true, false, false, true, false, false));
        expect("la page tient le micro (dictée, apprentissage) : rendu", !hold(true, true, true, true, false, false));
        expect("tranche jetée : 10 ms", FollowUpHold.SLICE_SAMPLES == 160 && SLICE_MS == 10);
        expect("en pause, le fil jette ; hors pause, il traite", FollowUpHold.discards(true) && !FollowUpHold.discards(false));
    }

    private static void pageArm() {
        FollowUpHold h = new FollowUpHold();
        expect("au départ : aucune attente", !h.armed(0) && !h.takeAtSpeechEnd(0));
        h.arm(1000);
        expect("attente posée : valable", h.armed(1000) && h.armed(1000 + FollowUpHold.ARM_MAX_MS));
        expect("fin naturelle : demande une seule fois", h.takeAtSpeechEnd(5000) && !h.takeAtSpeechEnd(5001));
        h.arm(0);
        expect("attente périmée après 120 s : aucune demande", !h.takeAtSpeechEnd(FollowUpHold.ARM_MAX_MS + 1));
        h.arm(0);
        expect("disarm rend vrai s'il y avait une attente, puis faux", h.disarm() && !h.disarm());
    }

    private static void cancellations() {
        FollowUpHold h = new FollowUpHold();
        h.arm(0);
        h.disarm(); // STOP de la page (stopSpeaking) ou nouveau message envoyé
        expect("STOP pendant la parole : pas d'écoute de suite à la fin", !h.takeAtSpeechEnd(3000));
        expect("STOP : micro rendu (plus rien d'attendu)", !hold(true, false, h.armed(3000), true, false, false));
        expect("appui long (bloc de 3 s) : micro rendu", !hold(true, false, true, true, false, true));
        expect("carte d'accord qui arrive pendant la parole : micro rendu", !hold(true, false, true, true, true, false));
        expect("fenêtre « parle » du copilote : micro rendu", !hold(true, false, true, true, true, false));
        expect("fil en pleine capture au début d'une parole : jamais gardé", !FollowUpHold.canKeep(true));
        expect("fil au repos (lecture bloquante) : gardé, il jettera", FollowUpHold.canKeep(false));
    }

    private static void gateRefuses() {
        FollowUpGate gate = new FollowUpGate();
        for (int i = 0; i < FollowUpGate.MAX_FOLLOW_UPS; i++) {
            gate.request(i);
            gate.take(i);
        }
        expect("plafond de 6 atteint : canRequest faux", !gate.canRequest());
        expect("plafond : micro jamais tenu", !hold(true, false, true, gate.canRequest() || gate.hasPending(10), false, false));
        expect("plafond : la demande reste refusée (règle inchangée)", !gate.request(10));
        FollowUpGate empty = new FollowUpGate();
        empty.request(0);
        empty.take(0);
        empty.onEmpty(1);
        expect("écoute vide : chaîne arrêtée, micro jamais tenu", !empty.canRequest()
                && !hold(true, false, true, empty.canRequest() || empty.hasPending(2), false, false));
        empty.onUserStart();
        expect("relance de l'utilisateur : porte rouverte", empty.canRequest());
    }

    /**
     * Fin de la parole à T0 ; le fil principal pose la demande puis efface la pause à T0 + hop. Le fil jette des tranches
     * de 10 ms tant qu'il voit la pause, puis prend la demande : premier échantillon gardé au plus 10 ms + hop après T0.
     */
    private static void switchAtSpeechEnd() {
        for (long hop : new long[] {0, 3, 25, 60}) {
            for (long phase = 0; phase < SLICE_MS; phase += 3) {
                long t0 = 10000;
                long clearedAt = t0 + hop;
                FollowUpHold page = new FollowUpHold();
                FollowUpGate gate = new FollowUpGate();
                page.arm(t0 - 2000);
                long readEnd = t0 - 1500 + phase;
                long micOpened = t0 - 1800;
                boolean requested = false;
                long kept = -1;
                for (int guard = 0; guard < 1000 && kept < 0; guard++) {
                    if (!requested && readEnd >= t0) {
                        // fil principal à T0 + hop : demande d'abord (parole encore marquée), puis fin de pause
                        requested = page.takeAtSpeechEnd(clearedAt) && gate.request(clearedAt);
                    }
                    boolean paused = readEnd < clearedAt;
                    if (FollowUpHold.discards(paused)) {
                        readEnd += SLICE_MS;
                        continue;
                    }
                    if (gate.take(readEnd)) {
                        long from = FollowUpTiming.keptFrom(micOpened, readEnd);
                        kept = from + FollowUpTiming.skipMs(from, t0);
                    } else {
                        break;
                    }
                }
                long delay = kept - t0;
                expect("hop " + hop + " ms, phase " + phase + " : bascule, 1er gardé à " + delay + " ms (120 à 150)",
                        kept >= 0 && delay >= FollowUpTiming.TAIL_SKIP_MS && delay <= 150);
            }
        }
    }

    /** Clovis reprend la parole : le fil qui capture est « vivant », il est arrêté (capture jetée), jamais gardé. */
    private static void speechResumes() {
        boolean live = true; // en capture de suite
        boolean wanted = true;
        boolean keepThread = hold(true, false, wanted, true, false, false) && FollowUpHold.canKeep(live);
        expect("parole qui reprend pendant la capture : fil arrêté, voix jamais capturée", !keepThread);
        FollowUpHold h = new FollowUpHold();
        h.arm(0);
        expect("phrases enchaînées : la demande ne part qu'à la fin naturelle de la dernière", h.armed(500) && h.armed(900)
                && h.takeAtSpeechEnd(1200) && !h.armed(1201));
    }

    /**
     * Relecture 1.27 (A1 / G1) : parole finie avant la première lecture du fil (préparation lente, phrase courte). Le micro
     * a accumulé la voix de Clovis depuis son ouverture : rien d'avant « fin + 120 ms » n'est gardé.
     */
    private static void speechEndsBeforeFirstRead() {
        long micOpened = 1000;
        long speechEnd = 1200;
        long from = FollowUpTiming.keptFrom(micOpened, 0);
        long kept = from + FollowUpTiming.skipMs(from, speechEnd);
        expect("rien lu, micro ouvert 200 ms avant la fin : 320 ms jetées, 1er gardé à fin + 120",
                kept == speechEnd + FollowUpTiming.TAIL_SKIP_MS);
        expect("journal : délai jamais négatif dans ce cas", FollowUpTiming.line(speechEnd, "page", kept, micOpened)
                .contains("micro prêt 120 ms"));
        long late = FollowUpTiming.keptFrom(1400, 0);
        expect("micro ouvert après la fin (fil neuf) : rien à jeter", FollowUpTiming.skipMs(late, speechEnd) == 0);
        expect("fin de parole inconnue : rien à jeter (ancien chemin)", FollowUpTiming.skipMs(500, -1) == 0);
        expect("fin de parole trop ancienne : rien à jeter", FollowUpTiming.skipMs(FollowUpTiming.STALE_MS + 10, 0) == 0);
    }

    /** Relecture 1.27 : A2/M1/M3 (reprise immédiate), A5/F1 (état), A7 (remise à zéro), A9 (borne), F3, F4. */
    private static void reviewFixes() {
        expect("A7/M1 : suite en attente, aucune fenêtre : reprise immédiate", FollowUpHold.resumeAtOnce(true, true, false, false));
        expect("M1 : carte ou fenêtre oui/non en cours : reprise d'avant (400 ms)", !FollowUpHold.resumeAtOnce(true, true, false, true));
        expect("pas de suite en attente : reprise d'avant", !FollowUpHold.resumeAtOnce(true, false, false, false));
        expect("modèles pas prêts : reprise d'avant", !FollowUpHold.resumeAtOnce(false, true, false, false));
        expect("1.32 : fenêtre « parle » due, aucune carte : reprise immédiate", FollowUpHold.resumeAtOnce(true, false, true, false));
        expect("1.32 : fenêtre « parle » due mais carte ou oui/non : reprise d'avant", !FollowUpHold.resumeAtOnce(true, false, true, true));
        expect("1.32 : ni suite ni fenêtre due : reprise d'avant", !FollowUpHold.resumeAtOnce(true, false, false, false));
        expect("1.32 : fenêtre due, modèles pas prêts : reprise d'avant", !FollowUpHold.resumeAtOnce(false, false, true, false));
        expect("1.32 : micro tenu pour la question (expected = fenêtre due, pas de page)",
                hold(true, false, true, true, false, false));
        expect("1.32 : ... la page tient le micro : pas tenu", !hold(true, true, true, true, false, false));
        expect("1.32 : ... appui long récent : pas tenu", !hold(true, false, true, true, false, true));
        expect("1.32 : ... carte en attente : pas tenu", !hold(true, false, true, true, true, false));
        expect("A5 : fil tenu qui repasse en veille : état « en pause » effacé", FollowUpHold.clearsPausedLabel(true, false));
        expect("A5 : fil jamais tenu : rien à republier", !FollowUpHold.clearsPausedLabel(false, false));
        expect("A7 : sortie du mode « jeter » : tampon et moteur remis à zéro", FollowUpHold.resetOnLive(true, true, true));
        expect("A7 : veille continue : aucune remise à zéro", !FollowUpHold.resetOnLive(false, true, true)
                && !FollowUpHold.resetOnLive(true, false, true));
        expect("1.32 : fil neuf tenu, rien entré depuis sa remise à zéro : pas de nouvelle remise",
                !FollowUpHold.resetOnLive(true, true, false));
        expect("1.32 : fil vivant devenu tenu (audio entré) : remise conservée", FollowUpHold.resetOnLive(true, true, true));
        expect("1.32 : pas de sortie du mode « jeter » : jamais", !FollowUpHold.resetOnLive(false, true, false));
        FollowUpHold h = new FollowUpHold();
        h.arm(0);
        boolean stale = h.armed(FollowUpHold.ARM_MAX_MS + 1);
        expect("A9 : fin de parole jamais signalée : après 120 s, micro rendu", !stale
                && !hold(true, false, stale, true, false, false));
        expect("F4 : STOP 50 ms après l'ouverture de l'écoute : capture coupée", FollowUpHold.stopCutsCapture(1000, 1050));
        expect("F4 : STOP 2 s après : l'écoute continue (comportement d'avant)", !FollowUpHold.stopCutsCapture(1000, 3000));
        expect("F4 : aucune écoute en cours : rien à couper", !FollowUpHold.stopCutsCapture(0, 100));
        expect("F3 : erreur sur un morceau du milieu : pas une fin de parole", !FollowUpHold.errorEndsSpeech(1, 3));
        expect("F3 : erreur sur le dernier morceau : fin de parole", FollowUpHold.errorEndsSpeech(3, 3));
    }

    /** Relecture 1.27 (A6) : une écoute coupée parce que Clovis reparle est rendue ; le plafond de 6 reste le même. */
    private static void refundOnCut() {
        FollowUpGate gate = new FollowUpGate();
        for (int q = 0; q < FollowUpGate.MAX_FOLLOW_UPS; q++) {
            gate.request(q * 10);
            gate.take(q * 10);        // écoute ouverte à la fin de la question
            gate.refund();            // coupée : Clovis enchaîne une phrase
            gate.request(q * 10 + 1); // redemandée pour la fin de la dernière phrase
            gate.take(q * 10 + 1);
        }
        expect("6 questions coupées une fois chacune : 6 places consommées, pas 12", gate.used() == 6);
        expect("plafond atteint ensuite : refus (règle inchangée)", !gate.request(100));
        FollowUpGate zero = new FollowUpGate();
        zero.refund();
        expect("refund sans écoute prise : jamais négatif", zero.used() == 0);
    }
}
