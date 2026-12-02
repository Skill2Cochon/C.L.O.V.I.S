package app.clovis.pocket;

import java.util.Map;

/** Banc PC de {@link TopoWire} (1.51) : corps envoyés, décision reçue, partie « topo » de l'attente (JSON sans org.json). */
public final class TopoWireCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) throws Exception {
        String sha = "ab".repeat(32);
        String now = "2026-11-28T07:42:10+01:00";
        // Corps envoyés
        expect("fetch", TopoWire.fetchBody("ecran", now).equals("{\"cause\":\"ecran\",\"now_local\":\"" + now + "\"}"));
        TopoWire.Facts facts = new TopoWire.Facts("silencieux", true, false, true, false, "sonnerie");
        Object decide = BridgeJson.parse(TopoWire.decideBody("deverrouillage", now, facts));
        expect("decide : trigger et heure", field(decide, "trigger").equals("deverrouillage") && field(decide, "now_local").equals(now));
        Map<?, ?> f = (Map<?, ?>) ((Map<?, ?>) decide).get("facts");
        expect("decide : faits", field(f, "ringer").equals("silencieux") && Boolean.TRUE.equals(f.get("dnd"))
                && Boolean.FALSE.equals(f.get("call")) && Boolean.TRUE.equals(f.get("music"))
                && Boolean.FALSE.equals(f.get("volume_zero")) && field(f, "copilot_quiet").equals("sonnerie"));
        expect("decide : six faits exacts", f.size() == 6);
        expect("taken", TopoWire.takenBody("2026-11-28", sha).equals("{\"date\":\"2026-11-28\",\"sha256\":\"" + sha + "\"}"));
        Map<?, ?> played = (Map<?, ?>) BridgeJson.parse(TopoWire.playedBody("2026-11-28", sha, "position", 90, "auto"));
        expect("played", field(played, "event").equals("position") && played.get("position_s").equals(90L)
                && field(played, "cause").equals("auto"));
        expect("accept", field(BridgeJson.parse(TopoWire.acceptBody("2026-11-28", sha, "notification")), "via").equals("notification"));
        expect("sonnerie", TopoWire.ringerName(2).equals("normal") && TopoWire.ringerName(1).equals("vibreur")
                && TopoWire.ringerName(0).equals("silencieux") && TopoWire.ringerName(9).equals("silencieux"));
        // Heure locale ISO 8601 avec décalage
        expect("iso +01:00", TopoWire.isoLocal(1_795_863_600_000L, 60).equals("2026-11-28T12:00:00+01:00"));
        expect("iso UTC écrit +00:00 (jamais Z)", TopoWire.isoLocal(1_795_863_600_000L, 0).equals("2026-11-28T11:00:00+00:00"));
        expect("iso négatif", TopoWire.isoLocal(1_795_863_600_000L, -300).equals("2026-11-28T06:00:00-05:00"));
        // Décision reçue
        TopoWire.Decision d = TopoWire.parseDecision("{\"decision\":\"play\",\"reason\":\"deverrouillage\",\"date\":\"2026-11-28\",\"sha256\":\""
                + sha + "\",\"position_s\":12}");
        expect("décision play", d != null && d.action.equals("play") && d.reason.equals("deverrouillage")
                && d.date.equals("2026-11-28") && d.sha256.equals(sha) && d.positionS == 12);
        TopoWire.Decision none = TopoWire.parseDecision("{\"decision\":\"none\",\"reason\":\"absent\",\"date\":null,\"sha256\":null,\"position_s\":0}");
        expect("décision none sans fiche", none != null && none.action.equals("none") && none.date.isEmpty() && none.sha256.isEmpty());
        expect("décision inconnue refusée", TopoWire.parseDecision("{\"decision\":\"explose\",\"reason\":\"\"}") == null);
        expect("play sans empreinte valide refusé", TopoWire.parseDecision("{\"decision\":\"play\",\"reason\":\"x\",\"date\":\"2026-11-28\",\"sha256\":\"zz\"}") == null);
        expect("play avec date piégée refusé", TopoWire.parseDecision("{\"decision\":\"play\",\"reason\":\"x\",\"date\":\"../../x\",\"sha256\":\"" + sha + "\"}") == null);
        expect("corps illisible", TopoWire.parseDecision("pas du json") == null && TopoWire.parseDecision("") == null
                && TopoWire.parseDecision(null) == null);
        expect("raison bornée (jamais de contenu long)",
                TopoWire.parseDecision("{\"decision\":\"none\",\"reason\":\"" + "x".repeat(200) + "\"}").reason.length() <= 40);
        // Partie topo de l'attente
        String part = "{\"rev\":7,\"ready\":{\"date\":\"2026-11-28\",\"sha256\":\"" + sha + "\",\"octets\":2345678,\"durée_s\":420},"
                + "\"command\":{\"seq\":3,\"action\":\"play\",\"cause\":\"voix\",\"date\":\"2026-11-28\",\"position_s\":15}}";
        TopoWire.WaitPart w = TopoWire.parseWait(part);
        expect("rev", w != null && w.rev == 7);
        expect("prêt (clé accentuée durée_s)", w.ready != null && w.ready.date.equals("2026-11-28") && w.ready.sha256.equals(sha)
                && w.ready.octets == 2_345_678L && w.ready.dureeS == 420);
        expect("commande", w.command != null && w.command.seq == 3 && w.command.action.equals("play")
                && w.command.cause.equals("voix") && w.command.date.equals("2026-11-28") && w.command.positionS == 15);
        TopoWire.WaitPart empty = TopoWire.parseWait("{\"rev\":2,\"ready\":null,\"command\":null}");
        expect("ni prêt ni commande", empty != null && empty.rev == 2 && empty.ready == null && empty.command == null);
        expect("prêt trop gros refusé", TopoWire.parseWait("{\"rev\":1,\"ready\":{\"date\":\"2026-11-28\",\"sha256\":\"" + sha
                + "\",\"octets\":999999999,\"durée_s\":420},\"command\":null}").ready == null);
        expect("action inconnue refusée", TopoWire.parseWait("{\"rev\":1,\"ready\":null,\"command\":{\"seq\":1,\"action\":\"format\","
                + "\"cause\":\"voix\",\"date\":\"2026-11-28\",\"position_s\":0}}").command == null);
        // 1.71 (L1-c) : after_event = entier > 0 ; absent, chaîne, booléen, négatif, nul = 0
        expect("after_event absent = 0", w.command.afterEvent == 0);
        expect("after_event 12 = 12", afterEvent("12") == 12);
        expect("after_event chaîne = 0", afterEvent("\"12\"") == 0);
        expect("after_event true = 0", afterEvent("true") == 0);
        expect("after_event -3 = 0", afterEvent("-3") == 0);
        expect("after_event 0 = 0", afterEvent("0") == 0);
        expect("after_event null = 0", afterEvent("null") == 0);
        expect("after_event énorme borné > 0", afterEvent("99999999999") > 0);
        expect("notify accepté", TopoWire.parseWait("{\"rev\":1,\"ready\":null,\"command\":{\"seq\":2,\"action\":\"notify\","
                + "\"cause\":\"proposition\",\"date\":\"2026-11-28\",\"position_s\":0}}").command != null);
        expect("partie illisible", TopoWire.parseWait("[1,2]") == null && TopoWire.parseWait(null) == null);
        expect("rev négative ramenée à 0", TopoWire.parseWait("{\"rev\":-4}").rev == 0);
        System.out.println(failures == 0 ? "TopoWireCheck OK (" + cases + " cas)"
                : "TopoWireCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static String field(Object map, String key) {
        Object v = ((Map<?, ?>) map).get(key);
        return v == null ? "" : v.toString();
    }

    private static int afterEvent(String json) {
        TopoWire.WaitPart p = TopoWire.parseWait("{\"rev\":1,\"ready\":null,\"command\":{\"seq\":4,\"action\":\"play\","
                + "\"cause\":\"bonjour\",\"date\":\"2026-11-28\",\"position_s\":0,\"after_event\":" + json + "}}");
        return p == null || p.command == null ? -1 : p.command.afterEvent;
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
