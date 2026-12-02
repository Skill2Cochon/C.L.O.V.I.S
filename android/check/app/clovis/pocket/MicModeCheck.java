package app.clovis.pocket;

import java.util.HashMap;
import java.util.Map;

/** Banc PC (java pur) de {@link MicMode} (1.42). usage : MicModeCheck */
public final class MicModeCheck {
    /** Titre de WakeNotifier.java:57 (1.41), recopié ici : le texte de continuous doit rester identique. */
    private static final String NOTIFIER_141 = "Clovis écoute — dis \"Hey Jarvis\" (le mot d'éveil)";
    private static int failures;

    public static void main(String[] args) {
        fromSettings();
        fromCache();
        startAndCache();
        texts();
        journal();
        System.out.println(failures == 0 ? "MicModeCheck OK" : "MicModeCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-74s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static Map<String, Object> body(Object listenMode, boolean hasKey) {
        Map<String, Object> settings = new HashMap<>();
        if (hasKey) {
            settings.put("listen_mode", listenMode);
        }
        Map<String, Object> root = new HashMap<>();
        root.put("settings", settings);
        return root;
    }

    private static void fromSettings() {
        expect("imbriqué on_demand", MicMode.fromSettings(body("on_demand", true)) == MicMode.ON_DEMAND);
        expect("imbriqué conditional", MicMode.fromSettings(body("conditional", true)) == MicMode.CONDITIONAL);
        expect("imbriqué continuous", MicMode.fromSettings(body("continuous", true)) == MicMode.CONTINUOUS);
        Map<String, Object> flat = new HashMap<>();
        flat.put("listen_mode", "on_demand");
        expect("racine seule : null", MicMode.fromSettings(flat) == null);
        expect("chaîne vide : null", MicMode.fromSettings(body("", true)) == null);
        expect("null : null", MicMode.fromSettings(body(null, true)) == null);
        expect("non chaîne (nombre) : null", MicMode.fromSettings(body(3, true)) == null);
        expect("non chaîne (booléen) : null", MicMode.fromSettings(body(Boolean.TRUE, true)) == null);
        expect("inconnu : null", MicMode.fromSettings(body("always", true)) == null);
        expect("casse différente : null", MicMode.fromSettings(body("ON_DEMAND", true)) == null);
        expect("clé absente : null", MicMode.fromSettings(body(null, false)) == null);
        expect("corps null : null", MicMode.fromSettings(null) == null);
        Map<String, Object> notMap = new HashMap<>();
        notMap.put("settings", "on_demand");
        expect("settings non objet : null", MicMode.fromSettings(notMap) == null);
    }

    private static void fromCache() {
        expect("cache on_demand", MicMode.fromCache("on_demand") == MicMode.ON_DEMAND);
        expect("cache conditional", MicMode.fromCache("conditional") == MicMode.CONDITIONAL);
        expect("cache continuous", MicMode.fromCache("continuous") == MicMode.CONTINUOUS);
        expect("cache null / vide / inconnu : null", MicMode.fromCache(null) == null && MicMode.fromCache("") == null
                && MicMode.fromCache("x") == null && MicMode.fromCache(" on_demand") == null);
    }

    private static void startAndCache() {
        expect("cache on_demand + aucune réponse du serveur : ON_DEMAND au départ",
                MicMode.atStart("on_demand") == MicMode.ON_DEMAND);
        expect("cache conditional : CONDITIONAL au départ", MicMode.atStart("conditional") == MicMode.CONDITIONAL);
        expect("jamais lu (null) : CONTINUOUS (comme 1.41)", MicMode.atStart(null) == MicMode.CONTINUOUS);
        expect("cache illisible : CONTINUOUS", MicMode.atStart("zzz") == MicMode.CONTINUOUS);
        for (MicMode m : MicMode.values()) {
            expect("aller-retour clé " + m.key(), MicMode.fromCache(m.key()) == m);
        }
    }

    private static void texts() {
        expect("texte continuous = littéral 1.41 de WakeNotifier.java:57",
                NOTIFIER_141.equals(MicMode.CONTINUOUS.notificationText()));
        expect("continuous : aucune phrase d'état en plus", MicMode.CONTINUOUS.stateText().isEmpty());
        boolean distinct = !MicMode.ON_DEMAND.notificationText().equals(NOTIFIER_141)
                && !MicMode.CONDITIONAL.notificationText().equals(NOTIFIER_141)
                && !MicMode.ON_DEMAND.notificationText().equals(MicMode.CONDITIONAL.notificationText());
        expect("textes des trois modes distincts", distinct);
        expect("on_demand : texte de la décision (veille, pas micro)",
                MicMode.ON_DEMAND.notificationText().startsWith("Clovis n'écoute pas le mot d'éveil."));
        expect("hors continuous : phrase d'état non vide",
                !MicMode.ON_DEMAND.stateText().isEmpty() && !MicMode.CONDITIONAL.stateText().isEmpty());
        boolean fixed = true;
        for (MicMode m : MicMode.values()) {
            fixed &= m.notificationText() != null && m.stateText() != null && m.key() != null;
        }
        expect("aucun texte variable : constantes non nulles", fixed);
    }

    private static void journal() {
        expect("ligne de changement",
                "micro : mode continuous → on_demand (origine page)".equals(
                        MicMode.changeLine(MicMode.CONTINUOUS, MicMode.ON_DEMAND, "page")));
        String leaked = MicMode.changeLine(MicMode.CONTINUOUS, MicMode.ON_DEMAND, "mot entendu: bonjour");
        expect("origine libre -> classe fixe, jamais recopiée",
                leaked.endsWith("(origine inconnue)") && !leaked.contains("bonjour"));
        expect("démarrage continuous : aucune ligne (comme 1.41)", MicMode.startLine(MicMode.CONTINUOUS, "cache") == null);
        expect("démarrage on_demand : une ligne",
                "micro : mode on_demand (origine cache)".equals(MicMode.startLine(MicMode.ON_DEMAND, "cache")));
        expect("retour silencieux vu par le sondage",
                MicMode.silentReturnToContinuous(MicMode.ON_DEMAND, MicMode.CONTINUOUS, MicMode.ORIGIN_POLL));
        expect("retour par la page : pas silencieux",
                !MicMode.silentReturnToContinuous(MicMode.ON_DEMAND, MicMode.CONTINUOUS, MicMode.ORIGIN_PAGE));
        expect("continuous -> continuous : pas de retour",
                !MicMode.silentReturnToContinuous(MicMode.CONTINUOUS, MicMode.CONTINUOUS, MicMode.ORIGIN_POLL));
        expect("jamais lu -> continuous : pas de retour",
                !MicMode.silentReturnToContinuous(null, MicMode.CONTINUOUS, MicMode.ORIGIN_POLL));
    }
}
