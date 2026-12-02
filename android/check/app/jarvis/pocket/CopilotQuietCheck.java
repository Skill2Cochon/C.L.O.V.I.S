package app.jarvis.pocket;

/**
 * Banc d'essai PC (hors APK) de {@link CopilotQuiet} et {@link EnrollTarget} : causes de silence, ordre, contrôle de dernière
 * seconde. Cas texte, fonctions pures. usage : CopilotQuietCheck
 */
public final class CopilotQuietCheck {
    private static int failures;

    public static void main(String[] args) {
        causes();
        order();
        phone();
        enroll();
        quietVibrateSetting();
        listening();
        pcMessageHeld();
        System.out.println(failures == 0 ? "CopilotQuietCheck OK" : "CopilotQuietCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean is(String actual, String expected) {
        return expected == null ? actual == null : expected.equals(actual);
    }

    /** Tout libre, sauf les champs demandés (ordre : les 11 booléens du constructeur). */
    private static CopilotQuiet.Inputs inputs(boolean enabled, boolean ready, boolean speaking, boolean capturing,
            boolean confirm, boolean armed, boolean followUp, boolean executing, boolean busy, boolean awaiting,
            boolean activity, int mode, int ringer, int filter) {
        return new CopilotQuiet.Inputs(enabled, ready, speaking, capturing, confirm, armed, followUp, executing, busy,
                awaiting, activity, mode, ringer, filter);
    }

    private static CopilotQuiet.Inputs free() {
        return inputs(true, true, false, false, false, false, false, false, false, false, false, 0, 2, 1);
    }

    private static void causes() {
        expect("tout libre -> null", CopilotQuiet.silenceReason(free()) == null);
        expect("désactivé", is(CopilotQuiet.silenceReason(
                inputs(false, true, false, false, false, false, false, false, false, false, false, 0, 2, 1)), "desactive"));
        expect("modèles pas prêts", is(CopilotQuiet.silenceReason(
                inputs(true, false, false, false, false, false, false, false, false, false, false, 0, 2, 1)), "modeles"));
        expect("Jarvis parle", is(CopilotQuiet.silenceReason(
                inputs(true, true, true, false, false, false, false, false, false, false, false, 0, 2, 1)), "parole"));
        expect("capture en cours", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, true, false, false, false, false, false, false, false, 0, 2, 1)), "ecoute"));
        expect("activité (apprentissage)", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, false, true, 0, 2, 1)), "ecoute"));
        expect("carte en attente (app)", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, true, false, false, false, false, false, false, 0, 2, 1)), "carte"));
        expect("carte en attente (serveur)", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, true, false, 0, 2, 1)), "carte"));
        expect("fenêtre oui/non armée", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, true, false, false, false, false, false, 0, 2, 1)), "occupe"));
        expect("écoute de suite en attente", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, true, false, false, false, false, 0, 2, 1)), "occupe"));
        expect("exécution sans interface", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, true, false, false, false, 0, 2, 1)), "execution"));
        expect("serveur occupé", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, true, false, false, 0, 2, 1)), "execution"));
        expect("appel", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, false, false, 2, 2, 1)), "appel"));
        expect("sonnerie (vibreur)", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, false, false, 0, 1, 1)), "sonnerie"));
        expect("ne pas déranger", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, false, false, 0, 2, 3)),
                "ne-pas-deranger"));
    }

    private static void order() {
        CopilotQuiet.Inputs all = inputs(true, true, true, true, true, true, true, true, true, true, true, 2, 0, 3);
        expect("tout actif : appel d'abord", is(CopilotQuiet.silenceReason(all), "appel"));
        expect("désactivé passe avant tout", is(CopilotQuiet.silenceReason(
                inputs(false, false, true, true, true, true, true, true, true, true, true, 2, 0, 3)), "desactive"));
        expect("modèles avant appel", is(CopilotQuiet.silenceReason(
                inputs(true, false, true, true, true, true, true, true, true, true, true, 2, 0, 3)), "modeles"));
        expect("sonnerie avant ne-pas-déranger", is(CopilotQuiet.silenceReason(
                inputs(true, true, true, true, true, true, true, true, true, true, true, 0, 0, 3)), "sonnerie"));
        expect("ne-pas-déranger avant parole", is(CopilotQuiet.silenceReason(
                inputs(true, true, true, true, true, true, true, true, true, true, true, 0, 2, 2)), "ne-pas-deranger"));
        expect("parole avant écoute", is(CopilotQuiet.silenceReason(
                inputs(true, true, true, true, true, true, true, true, true, true, true, 0, 2, 1)), "parole"));
        expect("écoute avant carte", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, true, true, true, true, true, true, true, true, 0, 2, 1)), "ecoute"));
        expect("carte avant occupé", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, true, true, true, true, true, true, false, 0, 2, 1)), "carte"));
        expect("occupé avant exécution", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, true, true, true, true, false, false, 0, 2, 1)), "occupe"));
    }

    private static void phone() {
        for (int mode = 1; mode <= 6; mode++) {
            expect("mode audio " + mode + " -> appel", is(CopilotQuiet.phoneReason(mode, 2, 1), "appel"));
        }
        expect("mode normal, sonnerie normale -> null", CopilotQuiet.phoneReason(0, 2, 1) == null);
        expect("vibreur (1) -> sonnerie", is(CopilotQuiet.phoneReason(0, 1, 1), "sonnerie"));
        expect("silencieux (0) -> sonnerie", is(CopilotQuiet.phoneReason(0, 0, 1), "sonnerie"));
        expect("filtre 0 (inconnu) ignoré", CopilotQuiet.phoneReason(0, 2, 0) == null);
        expect("filtre 2, 3, 4 -> ne-pas-deranger", is(CopilotQuiet.phoneReason(0, 2, 2), "ne-pas-deranger")
                && is(CopilotQuiet.phoneReason(0, 2, 3), "ne-pas-deranger")
                && is(CopilotQuiet.phoneReason(0, 2, 4), "ne-pas-deranger"));
        // décision « parler » (tout libre), puis passage en vibreur / mode 1 avant la parole : refus
        boolean decided = CopilotQuiet.silenceReason(free()) == null;
        expect("décision : peut parler", decided);
        expect("puis vibreur avant la parole -> refus", is(CopilotQuiet.phoneReason(0, 1, 1), "sonnerie"));
        expect("puis mode 1 avant la parole -> refus", is(CopilotQuiet.phoneReason(1, 2, 1), "appel"));
    }

    private static void quietVibrateSetting() {
        expect("quiet_vibrate vrai : vibreur -> sonnerie", is(CopilotQuiet.phoneReason(0, 1, 1, true), "sonnerie"));
        expect("quiet_vibrate faux : vibreur -> parle", CopilotQuiet.phoneReason(0, 1, 1, false) == null);
        expect("quiet_vibrate faux : silencieux -> parle", CopilotQuiet.phoneReason(0, 0, 1, false) == null);
        expect("quiet_vibrate faux : appel -> toujours silence", is(CopilotQuiet.phoneReason(2, 1, 1, false), "appel"));
        expect("quiet_vibrate faux : ne-pas-déranger -> toujours silence",
                is(CopilotQuiet.phoneReason(0, 1, 3, false), "ne-pas-deranger"));
        CopilotQuiet.Inputs vibrate = new CopilotQuiet.Inputs(true, true, false, false, false, false, false, false, false,
                false, false, 0, 1, 1, false);
        expect("silenceReason avec quiet_vibrate faux en vibreur : libre", CopilotQuiet.silenceReason(vibrate) == null);
        CopilotQuiet.Inputs vibrateQuiet = new CopilotQuiet.Inputs(true, true, false, false, false, false, false, false,
                false, false, false, 0, 1, 1, true);
        expect("silenceReason avec quiet_vibrate vrai en vibreur : sonnerie",
                is(CopilotQuiet.silenceReason(vibrateQuiet), "sonnerie"));
        expect("constructeur 14 arguments : quiet_vibrate vrai par défaut", free().quietVibrate);
    }

    /** 16 arguments : le dernier, {@code listening}, vrai pendant l'écoute muette. */
    private static CopilotQuiet.Inputs listeningInputs(boolean enabled, boolean ready, boolean speaking, int mode,
            int ringer, int filter, boolean listening) {
        return new CopilotQuiet.Inputs(enabled, ready, speaking, false, false, false, false, false, false, false, false,
                mode, ringer, filter, true, listening);
    }

    private static void listening() {
        expect("écoute muette : cause \"ecoute-muette\"", is(CopilotQuiet.silenceReason(
                listeningInputs(true, true, false, 0, 2, 1, true)), "ecoute-muette"));
        expect("écoute muette fausse : tout libre", CopilotQuiet.silenceReason(
                listeningInputs(true, true, false, 0, 2, 1, false)) == null);
        expect("constructeurs existants : listening faux", !free().listening && !new CopilotQuiet.Inputs(true, true,
                false, false, false, false, false, false, false, false, false, 0, 2, 1, true).listening);
        expect("écoute muette après la raison du téléphone (appel)", is(CopilotQuiet.silenceReason(
                listeningInputs(true, true, false, 2, 2, 1, true)), "appel"));
        expect("écoute muette après la sonnerie", is(CopilotQuiet.silenceReason(
                listeningInputs(true, true, false, 0, 1, 1, true)), "sonnerie"));
        expect("écoute muette après ne-pas-déranger", is(CopilotQuiet.silenceReason(
                listeningInputs(true, true, false, 0, 2, 3, true)), "ne-pas-deranger"));
        expect("écoute muette avant la parole", is(CopilotQuiet.silenceReason(
                listeningInputs(true, true, true, 0, 2, 1, true)), "ecoute-muette"));
        expect("désactivé passe avant l'écoute muette", is(CopilotQuiet.silenceReason(
                listeningInputs(false, true, false, 0, 2, 1, true)), "desactive"));
        expect("modèles avant l'écoute muette", is(CopilotQuiet.silenceReason(
                listeningInputs(true, false, false, 0, 2, 1, true)), "modeles"));
        expect("phoneReason inchangé (pas de listening)", is(CopilotQuiet.phoneReason(2, 2, 1), "appel"));
    }

    /**
     * 1.41 : un message du PC attend derrière les mêmes silences que tout le copilote ; chaque cause, seule, le retient
     * (dictée, écoute muette, carte, fenêtre oui/non), et il repart quand elle cesse.
     */
    private static void pcMessageHeld() {
        expect("PC : dictée en cours -> écoute", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, true, false, false, false, false, false, false, false, 0, 2, 1)), "ecoute"));
        expect("PC : apprentissage/activité -> écoute", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, false, true, 0, 2, 1)), "ecoute"));
        expect("PC : écoute muette -> ecoute-muette", is(CopilotQuiet.silenceReason(new CopilotQuiet.Inputs(true, true,
                false, false, false, false, false, false, false, false, false, 0, 2, 1, true, true)), "ecoute-muette"));
        expect("PC : carte en attente (app) -> carte", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, true, false, false, false, false, false, false, 0, 2, 1)), "carte"));
        expect("PC : carte en attente (serveur) -> carte", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, true, false, 0, 2, 1)), "carte"));
        expect("PC : fenêtre oui/non armée -> occupé", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, true, false, false, false, false, false, 0, 2, 1)), "occupe"));
        expect("PC : écoute de suite en attente -> occupé", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, true, false, false, false, false, 0, 2, 1)), "occupe"));
        expect("PC : ne-pas-déranger et vibreur -> silence", is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, false, false, 0, 2, 2)),
                "ne-pas-deranger") && is(CopilotQuiet.silenceReason(
                inputs(true, true, false, false, false, false, false, false, false, false, false, 0, 1, 1)), "sonnerie"));
        // Branché sur la porte de la question : un silence retient aussi le rang du PC, puis il passe.
        PresenceGate gate = new PresenceGate();
        gate.onSnapshot("aa", true, java.util.Arrays.asList(new CopilotWatcher.Item("b900000001", "message", 1)), 0, 0);
        CopilotQuiet.Inputs dictating = inputs(true, true, false, true, false, false, false, false, false, false, false,
                0, 2, 1);
        boolean held = gate.nextToAsk(CopilotQuiet.silenceReason(dictating) == null, 0) == null;
        expect("PC : pendant la dictée, le message est retenu", held && gate.phase() == PresenceGate.Phase.IDLE);
        expect("PC : la dictée finie, la question part", gate.nextToAsk(CopilotQuiet.silenceReason(free()) == null, 1000)
                != null);
    }

    private static void enroll() {
        expect("EnrollTarget.from(presence) -> PRESENCE", EnrollTarget.from("presence") == EnrollTarget.PRESENCE);
        expect("EnrollTarget.from(autre/null) -> WAKE", EnrollTarget.from("wake") == EnrollTarget.WAKE
                && EnrollTarget.from(null) == EnrollTarget.WAKE && EnrollTarget.from("") == EnrollTarget.WAKE);
        expect("fichiers et mots", "voiceprint.json".equals(EnrollTarget.WAKE.file)
                && "Jarvis".equals(EnrollTarget.WAKE.word) && "voiceprint-parle.json".equals(EnrollTarget.PRESENCE.file)
                && "parle".equals(EnrollTarget.PRESENCE.word));
    }
}
