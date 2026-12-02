package app.jarvis.pocket;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Banc PC (java pur) de {@link MicPlan} (1.42). La branche continuous est comparée, sur TOUTES les combinaisons, à
 * l'ancienne formule recopiée de WakeService.java (1.41). usage : MicPlanCheck
 */
public final class MicPlanCheck {
    private static int failures;

    public static void main(String[] args) {
        continuousEqualsOld();
        onDemandTable();
        conditionalTable();
        holdRules();
        legitimacy();
        reasons();
        powerSaver();
        bargeIn();
        mutationSanity();
        System.out.println(failures == 0 ? "MicPlanCheck OK" : "MicPlanCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** 1.48 reprise : l'économiseur ferme le mot d'éveil ; le bouton micro (geste explicite) ouvre toujours une séance. */
    private static void powerSaver() {
        MicPlan.Base saver = new MicPlan.Base(false, true, false, false, true);
        MicPlan.Screen on = new MicPlan.Screen(true);
        MicPlan.Demand manual = new MicPlan.Demand(true, "bouton", false, false, false, false, false);
        MicPlan.Demand followOnly = new MicPlan.Demand(false, "bouton", true, true, true, false, false);
        expect("économiseur : mot d'éveil fermé", MicPlan.standby(MicMode.CONTINUOUS, on, saver, MicPlan.Demand.none()) == MicPlan.Standby.CLOSED);
        expect("économiseur : bouton micro = séance", MicPlan.standby(MicMode.CONTINUOUS, on, saver, manual) == MicPlan.Standby.SESSION);
        expect("économiseur : écoute de suite refusée", MicPlan.standby(MicMode.CONTINUOUS, on, saver, followOnly) == MicPlan.Standby.CLOSED);
        MicPlan.Base saverMuted = new MicPlan.Base(false, true, false, true, true);
        expect("économiseur + écoute muette : fermé même au bouton", MicPlan.standby(MicMode.CONTINUOUS, on, saverMuted, manual) == MicPlan.Standby.CLOSED);
    }

    /**
     * 1.66 (B4) : WAKE_ONLY seulement si Jarvis parle, le mot d'éveil est actif et la garde (écho, empreinte, nom) est vraie ;
     * jamais pendant une carte, une écoute muette, l'économiseur, ni quand la page tient le micro. Toutes les combinaisons.
     */
    private static void bargeIn() {
        int wrong = 0;
        int wakeOnly = 0;
        MicMode[] modes = {MicMode.CONTINUOUS, MicMode.ON_DEMAND, MicMode.CONDITIONAL};
        for (MicMode mode : modes) {
            for (int s = 0; s < 2; s++) {
                for (int b = 0; b < 256; b++) {
                    boolean destroyed = bit(b, 0);
                    boolean models = bit(b, 1);
                    boolean muted = bit(b, 2);
                    boolean saver = bit(b, 3);
                    boolean speaking = bit(b, 4);
                    boolean pageMic = bit(b, 5);
                    boolean card = bit(b, 6);
                    boolean guard = bit(b, 7);
                    MicPlan.Screen screen = new MicPlan.Screen(s == 1);
                    MicPlan.Standby got = MicPlan.bargeIn(mode, screen, new MicPlan.Base(destroyed, models, speaking, muted, saver),
                            speaking, pageMic, card, guard);
                    boolean wake = MicPlan.wakeWord(mode, screen);
                    boolean want = !destroyed && models && !muted && !saver && speaking && !pageMic && !card && guard && wake;
                    wakeOnly += got == MicPlan.Standby.WAKE_ONLY ? 1 : 0;
                    wrong += (got == MicPlan.Standby.WAKE_ONLY) == want && (got == MicPlan.Standby.WAKE_ONLY || got == MicPlan.Standby.CLOSED) ? 0 : 1;
                }
            }
        }
        expect("B4 : WAKE_ONLY exactement quand les 8 conditions sont réunies (1536 cas)", wrong == 0 && wakeOnly > 0);
        MicPlan.Screen on = new MicPlan.Screen(true);
        MicPlan.Base talking = new MicPlan.Base(false, true, true, false, false);
        expect("B4 : parole + mot d'éveil + garde = WAKE_ONLY", MicPlan.bargeIn(MicMode.CONTINUOUS, on, talking, true, false, false, true) == MicPlan.Standby.WAKE_ONLY);
        expect("B4 : sans parole = fermé", MicPlan.bargeIn(MicMode.CONTINUOUS, on, talking, false, false, false, true) == MicPlan.Standby.CLOSED);
        expect("B4 : carte d'accord = fermé", MicPlan.bargeIn(MicMode.CONTINUOUS, on, talking, true, false, true, true) == MicPlan.Standby.CLOSED);
        expect("B4 : garde fausse = fermé", MicPlan.bargeIn(MicMode.CONTINUOUS, on, talking, true, false, false, false) == MicPlan.Standby.CLOSED);
        expect("B4 : à la demande (pas de mot d'éveil) = fermé", MicPlan.bargeIn(MicMode.ON_DEMAND, on, talking, true, false, false, true) == MicPlan.Standby.CLOSED);
        expect("B4 : standby() ne rend jamais WAKE_ONLY", neverWakeOnlyFromStandby());
    }

    private static boolean neverWakeOnlyFromStandby() {
        for (int b = 0; b < 32; b++) {
            for (int d = 0; d < 64; d++) {
                if (MicPlan.standby(MicMode.CONTINUOUS, new MicPlan.Screen(true), new MicPlan.Base(bit(b, 0), bit(b, 1), bit(b, 3), bit(b, 4), bit(b, 2)), demand(d)) == MicPlan.Standby.WAKE_ONLY) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-74s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean bit(int n, int i) {
        return ((n >> i) & 1) != 0;
    }

    /** WakeService.java:582 (1.41) : return !destroyed && detector != null && transcriber != null && !isPaused() && !WakeBus.listening; */
    private static boolean oldShouldStandby(boolean destroyed, boolean detectorSet, boolean transcriberSet,
                                            boolean paused, boolean listening) {
        return !destroyed && detectorSet && transcriberSet && !paused && !listening;
    }

    /** WakeService.java:602 (1.41) : followUpAfterSpeech || pageHold.armed(now) || pending || presenceDue */
    private static boolean oldExpected(boolean afterSpeech, boolean pageHold, boolean pending, boolean presenceDue) {
        return afterSpeech || pageHold || pending || presenceDue;
    }

    private static MicPlan.Demand demand(int bits) {
        return new MicPlan.Demand(bit(bits, 0), MicPlan.REASON_BUTTON, bit(bits, 1), bit(bits, 2), bit(bits, 3),
                bit(bits, 4), bit(bits, 5));
    }

    private static MicPlan.Base base(boolean destroyed, boolean models, boolean paused, boolean muted) {
        return new MicPlan.Base(destroyed, models, paused, muted);
    }

    private static void continuousEqualsOld() {
        int standbyCases = 0;
        int mismatches = 0;
        for (int b = 0; b < 32; b++) {
            boolean destroyed = bit(b, 0);
            boolean detector = bit(b, 1);
            boolean transcriber = bit(b, 2);
            boolean paused = bit(b, 3);
            boolean listening = bit(b, 4);
            for (int s = 0; s < 2; s++) {
                for (int d = 0; d < 64; d++) {
                    MicPlan.Standby got = MicPlan.standby(MicMode.CONTINUOUS, new MicPlan.Screen(s == 1),
                            base(destroyed, detector && transcriber, paused, listening), demand(d));
                    MicPlan.Standby want = oldShouldStandby(destroyed, detector, transcriber, paused, listening)
                            ? MicPlan.Standby.WAKE : MicPlan.Standby.CLOSED;
                    standbyCases++;
                    mismatches += got == want ? 0 : 1;
                }
            }
        }
        expect("continuous : standby = ancienne formule, " + standbyCases + " combinaisons", mismatches == 0 && standbyCases == 4096);
        int holdCases = 0;
        int holdBad = 0;
        for (int d = 0; d < 64; d++) {
            for (int p = 0; p < 2; p++) {
                for (int s = 0; s < 2; s++) {
                    MicPlan.Demand dm = demand(d);
                    boolean got = MicPlan.holdAllowed(MicMode.CONTINUOUS, new MicPlan.Screen(s == 1), dm, p == 1);
                    boolean want = oldExpected(dm.followUpAfterSpeech, dm.pageHold, dm.followUpPending, p == 1);
                    holdCases++;
                    holdBad += got == want ? 0 : 1;
                }
            }
        }
        expect("continuous : holdAllowed = entrée d'avant, " + holdCases + " combinaisons", holdBad == 0 && holdCases == 256);
        expect("continuous : wakeWord toujours vrai",
                MicPlan.wakeWord(MicMode.CONTINUOUS, new MicPlan.Screen(false)) && MicPlan.wakeWord(MicMode.CONTINUOUS, new MicPlan.Screen(true)));
        expect("mode null traité comme continuous", MicPlan.wakeWord(null, new MicPlan.Screen(false)));
    }

    private static final MicPlan.Base OK = base(false, true, false, false);

    private static void onDemandTable() {
        MicPlan.Screen on = new MicPlan.Screen(true);
        expect("on_demand sans demande : CLOSED", MicPlan.standby(MicMode.ON_DEMAND, on, OK, MicPlan.Demand.none()) == MicPlan.Standby.CLOSED);
        MicPlan.Demand[] each = {
            new MicPlan.Demand(true, "widget", false, false, false, false, false),
            new MicPlan.Demand(false, "bouton", false, false, false, true, false),
            new MicPlan.Demand(false, "bouton", false, false, true, false, true),
            new MicPlan.Demand(false, "bouton", true, false, true, false, false),
            new MicPlan.Demand(false, "bouton", false, true, true, false, false)};
        boolean all = true;
        for (MicPlan.Demand d : each) {
            all &= MicPlan.standby(MicMode.ON_DEMAND, on, OK, d) == MicPlan.Standby.SESSION;
        }
        expect("on_demand : SESSION pour chaque demande (manuelle, oui/non, page légitime, suite x2)", all);
        MicPlan.Demand pageTyped = new MicPlan.Demand(false, "bouton", false, false, false, false, true);
        expect("on_demand : attente de la page d'une chaîne tapée -> CLOSED (pas de séance)",
                MicPlan.standby(MicMode.ON_DEMAND, on, OK, pageTyped) == MicPlan.Standby.CLOSED);
        expect("conditional hors écran : attente de la page tapée -> CLOSED",
                MicPlan.standby(MicMode.CONDITIONAL, new MicPlan.Screen(false), OK, pageTyped) == MicPlan.Standby.CLOSED);
        MicPlan.Demand typed = new MicPlan.Demand(false, "bouton", true, true, false, false, false);
        expect("on_demand : écoute de suite d'une chaîne tapée -> CLOSED", MicPlan.standby(MicMode.ON_DEMAND, on, OK, typed) == MicPlan.Standby.CLOSED);
        expect("on_demand : écran allumé ne change rien", MicPlan.standby(MicMode.ON_DEMAND, on, OK, MicPlan.Demand.none())
                == MicPlan.standby(MicMode.ON_DEMAND, new MicPlan.Screen(false), OK, MicPlan.Demand.none()));
        expect("on_demand : wakeWord faux", !MicPlan.wakeWord(MicMode.ON_DEMAND, on));
        boolean closedWhenBaseRefuses = true;
        for (int b = 0; b < 16; b++) {
            MicPlan.Base bs = base(bit(b, 0), bit(b, 1), bit(b, 2), bit(b, 3));
            if (!bs.allows()) {
                for (int d = 0; d < 64; d++) {
                    closedWhenBaseRefuses &= MicPlan.standby(MicMode.ON_DEMAND, on, bs, demand(d)) == MicPlan.Standby.CLOSED;
                }
            }
        }
        expect("on_demand : Base refuse -> CLOSED même avec demande", closedWhenBaseRefuses);
        MicPlan.Demand manual = each[0];
        expect("on_demand : écoute muette en cours bloque la séance",
                MicPlan.standby(MicMode.ON_DEMAND, on, base(false, true, false, true), manual) == MicPlan.Standby.CLOSED);
    }

    private static void conditionalTable() {
        MicPlan.Screen unlocked = MicPlan.Screen.of(true, false);
        MicPlan.Screen smartLock = MicPlan.Screen.of(true, true);
        MicPlan.Screen off = MicPlan.Screen.of(false, false);
        MicPlan.Screen offLocked = MicPlan.Screen.of(false, true);
        expect("conditional déverrouillé : WAKE", MicPlan.standby(MicMode.CONDITIONAL, unlocked, OK, MicPlan.Demand.none()) == MicPlan.Standby.WAKE);
        expect("conditional Smart Lock (keyguard affiché) : pas de veille",
                MicPlan.standby(MicMode.CONDITIONAL, smartLock, OK, MicPlan.Demand.none()) == MicPlan.Standby.CLOSED);
        expect("conditional écran éteint : CLOSED", MicPlan.standby(MicMode.CONDITIONAL, off, OK, MicPlan.Demand.none()) == MicPlan.Standby.CLOSED);
        expect("conditional éteint+verrouillé : CLOSED", MicPlan.standby(MicMode.CONDITIONAL, offLocked, OK, MicPlan.Demand.none()) == MicPlan.Standby.CLOSED);
        MicPlan.Demand manual = new MicPlan.Demand(true, "bouton", false, false, false, false, false);
        expect("conditional hors écran + demande : SESSION", MicPlan.standby(MicMode.CONDITIONAL, offLocked, OK, manual) == MicPlan.Standby.SESSION);
        expect("conditional hors écran + chaîne tapée : CLOSED",
                MicPlan.standby(MicMode.CONDITIONAL, offLocked, OK, new MicPlan.Demand(false, "bouton", true, true, false, false, false)) == MicPlan.Standby.CLOSED);
        expect("wakeWord suit Screen", MicPlan.wakeWord(MicMode.CONDITIONAL, unlocked) && !MicPlan.wakeWord(MicMode.CONDITIONAL, smartLock)
                && !MicPlan.wakeWord(MicMode.CONDITIONAL, off) && !MicPlan.wakeWord(MicMode.CONDITIONAL, offLocked));
        expect("Screen.of : allumé + keyguard absent seulement", MicPlan.Screen.of(true, false).unlockedOn
                && !MicPlan.Screen.of(true, true).unlockedOn && !MicPlan.Screen.of(false, false).unlockedOn);
        expect("conditional déverrouillé + Base refuse : CLOSED",
                MicPlan.standby(MicMode.CONDITIONAL, unlocked, base(true, true, false, false), MicPlan.Demand.none()) == MicPlan.Standby.CLOSED);
    }

    private static void holdRules() {
        MicPlan.Screen any = new MicPlan.Screen(false);
        MicPlan.Demand none = MicPlan.Demand.none();
        expect("on_demand : presenceDue seul ne tient jamais le micro", !MicPlan.holdAllowed(MicMode.ON_DEMAND, any, none, true));
        expect("conditional hors écran : presenceDue seul ne tient pas", !MicPlan.holdAllowed(MicMode.CONDITIONAL, any, none, true));
        expect("conditional déverrouillé : presenceDue compte (comme continuous)", MicPlan.holdAllowed(MicMode.CONDITIONAL, new MicPlan.Screen(true), none, true));
        expect("on_demand : pageHold d'une chaîne légitime tient", MicPlan.holdAllowed(MicMode.ON_DEMAND, any, new MicPlan.Demand(false, "bouton", false, false, true, false, true), false));
        expect("on_demand : pageHold d'une chaîne tapée ne tient pas (aucun micro sans geste)",
                !MicPlan.holdAllowed(MicMode.ON_DEMAND, any, new MicPlan.Demand(false, "bouton", false, false, false, false, true), false)
                        && !MicPlan.holdAllowed(MicMode.CONDITIONAL, any, new MicPlan.Demand(false, "bouton", false, false, false, false, true), true));
        expect("on_demand : écoute de suite légitime tient",
                MicPlan.holdAllowed(MicMode.ON_DEMAND, any, new MicPlan.Demand(false, "bouton", true, false, true, false, false), false)
                        && MicPlan.holdAllowed(MicMode.ON_DEMAND, any, new MicPlan.Demand(false, "bouton", false, true, true, false, false), false));
        expect("on_demand : écoute de suite tapée ne tient pas",
                !MicPlan.holdAllowed(MicMode.ON_DEMAND, any, new MicPlan.Demand(false, "bouton", true, true, false, false, false), true));
        expect("on_demand : légitime mais rien en attente ne tient pas",
                !MicPlan.holdAllowed(MicMode.ON_DEMAND, any, new MicPlan.Demand(false, "bouton", false, false, true, false, false), false));
    }

    private static void legitimacy() {
        expect("suite légitime : geste au micro, < 2 min", MicPlan.followUpLegit(true, 119999));
        expect("suite : exactement 2 min = périmée", !MicPlan.followUpLegit(true, 120000));
        expect("suite : sans geste au micro (tapée) = non", !MicPlan.followUpLegit(false, 1000));
        expect("suite : âge négatif = non", !MicPlan.followUpLegit(true, -1));
        expect("suite : âge 0 = oui", MicPlan.followUpLegit(true, 0));
    }

    private static void reasons() {
        Set<String> allowed = new HashSet<>(Arrays.asList("bouton", "widget", "assistant", "suite", "carte", "tenu", "aucune"));
        boolean fixed = true;
        for (int d = 0; d < 64; d++) {
            fixed &= allowed.contains(MicPlan.reasonOf(demand(d)));
        }
        String[] sources = {"bouton", "widget", "assistant", "texte libre entendu", "", null};
        for (String s : sources) {
            fixed &= allowed.contains(MicPlan.reasonOf(new MicPlan.Demand(true, s, false, false, false, false, false)));
        }
        fixed &= allowed.contains(MicPlan.reasonOf(null));
        expect("reasonOf ne rend que des classes fixes (64 demandes + sources hostiles)", fixed);
        expect("widget -> widget", "widget".equals(MicPlan.reasonOf(new MicPlan.Demand(true, "widget", false, false, false, false, false))));
        expect("assistant -> assistant", "assistant".equals(MicPlan.reasonOf(new MicPlan.Demand(true, "assistant", false, false, false, false, false))));
        expect("source inconnue -> bouton", "bouton".equals(MicPlan.reasonOf(new MicPlan.Demand(true, "texte libre entendu", false, false, false, false, false))));
        expect("oui/non -> carte", "carte".equals(MicPlan.reasonOf(new MicPlan.Demand(false, "bouton", false, false, false, true, false))));
        expect("suite légitime -> suite", "suite".equals(MicPlan.reasonOf(new MicPlan.Demand(false, "bouton", true, false, true, false, false))));
        expect("suite tapée seule -> aucune", "aucune".equals(MicPlan.reasonOf(new MicPlan.Demand(false, "bouton", true, false, false, false, false))));
        expect("page seule -> tenu", "tenu".equals(MicPlan.reasonOf(new MicPlan.Demand(false, "bouton", false, false, false, false, true))));
        expect("rien -> aucune", "aucune".equals(MicPlan.reasonOf(MicPlan.Demand.none())));
    }

    /** Preuve que le banc peut échouer : une formule volontairement fausse doit être détectée par la même boucle. */
    private static void mutationSanity() {
        int mismatches = 0;
        for (int b = 0; b < 32; b++) {
            boolean wrong = !bit(b, 0) && bit(b, 1) && bit(b, 2) && !bit(b, 3); // oublie « !listening »
            boolean want = oldShouldStandby(bit(b, 0), bit(b, 1), bit(b, 2), bit(b, 3), bit(b, 4));
            mismatches += wrong == want ? 0 : 1;
        }
        expect("le comparateur détecte une formule mutée (oubli de !listening)", mismatches == 1);
    }
}
