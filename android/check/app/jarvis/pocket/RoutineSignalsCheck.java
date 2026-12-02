package app.jarvis.pocket;

import java.util.concurrent.atomic.AtomicInteger;

/** Banc PC 1.57 : {@link RoutineSignalRules} (types, anti-rebond, garde du jour, corps, réponse) et {@link UnlockFanout}. */
public final class RoutineSignalsCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        audioKinds();
        debounce();
        unlockGate();
        body();
        response();
        follows();
        pendingGate();
        defer();
        offsetBody();
        fanout();
        System.out.println(failures == 0 ? "RoutineSignalsCheck OK (" + cases + " cas)"
                : "RoutineSignalsCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void audioKinds() {
        for (int t : new int[] {3, 4, 22}) {
            expect("casque " + t, "casque".equals(RoutineSignalRules.audioKind(t)));
        }
        for (int t : new int[] {8, 26, 27}) {
            expect("bluetooth " + t, "bluetooth".equals(RoutineSignalRules.audioKind(t)));
        }
        for (int t : new int[] {0, 1, 2, 7, 9, 30, 99}) {   // 2 haut-parleur, 7 SCO, 9 HDMI, 30 diffusion BLE
            expect("aucun genre " + t, RoutineSignalRules.audioKind(t) == null);
        }
        expect("sortie privée : casque", RoutineSignalRules.privateOutput(new int[] {2, 3}));
        expect("sortie privée : bluetooth", RoutineSignalRules.privateOutput(new int[] {8}));
        expect("sortie publique", !RoutineSignalRules.privateOutput(new int[] {2, 9, 7}));
        expect("sortie vide ou nulle", !RoutineSignalRules.privateOutput(new int[0]) && !RoutineSignalRules.privateOutput(null));
    }

    private static void debounce() {
        RoutineSignalRules.Debounce d = new RoutineSignalRules.Debounce(3000);
        expect("rien noté : rien dû", d.due(10_000) == null);
        expect("nouvel état noté", d.offer("branche", 0));
        expect("même état : pas de nouveau minuteur", !d.offer("branche", 500));
        expect("pas encore stable", d.due(2999) == null);
        expect("stable à 3 s", "branche".equals(d.due(3000)));
        expect("déjà envoyé : rien", d.due(9000) == null);
        expect("même état renvoyé : pas de minuteur", !d.offer("branche", 10_000));
        expect("même état renvoyé : rien à envoyer", d.due(20_000) == null);
        expect("autre état puis retour : rien", d.offer("debranche", 21_000) && d.offer("branche", 22_000) && d.due(30_000) == null);
        // Rebond : branché, débranché, branché en moins de 3 s après un envoi « branche » -> rien à envoyer
        RoutineSignalRules.Debounce e = new RoutineSignalRules.Debounce(3000);
        e.offer("branche", 0);
        expect("1er envoi", "branche".equals(e.due(3000)));
        e.offer("debranche", 4000);
        e.offer("branche", 5000);
        expect("retour à l'état déjà envoyé : rien", e.due(9000) == null);
        // Alternance rapide : seul l'état final part
        RoutineSignalRules.Debounce f = new RoutineSignalRules.Debounce(3000);
        f.offer("branche", 0);
        f.offer("debranche", 500);
        f.offer("branche", 900);
        f.offer("debranche", 1200);
        expect("état final pas encore stable", f.due(4000) == null);
        expect("état final seul", "debranche".equals(f.due(4200)));
        expect("clé vide ou nulle refusée", !f.offer("", 0) && !f.offer(null, 0));
    }

    private static void unlockGate() {
        RoutineSignalRules.UnlockGate g = new RoutineSignalRules.UnlockGate();
        long guard = 15L * 60_000L;
        expect("premier du jour", g.due("2026-11-29", "", -1, 1000));
        expect("déjà fait aujourd'hui", !g.due("2026-11-29", "2026-11-29", -1, 1000));
        expect("envoi de moins de 15 min", !g.due("2026-11-29", "2026-11-28", 1000, 1000 + guard - 1));
        expect("envoi de 15 min", g.due("2026-11-29", "2026-11-28", 1000, 1000 + guard));
        expect("lendemain", g.due("2026-11-30", "2026-11-29", -1, 5));
        expect("jour vide refusé", !g.due("", "", -1, 5) && !g.due(null, "", -1, 5));
        expect("délai de 2 s", RoutineSignalRules.UnlockGate.UNLOCK_DELAY_MS == 2000);
    }

    private static void body() {
        String chargeur = RoutineSignalRules.body("chargeur", "branche", "", false, null);
        expect("corps chargeur", chargeur.equals(
                "{\"type\":\"chargeur\",\"etat\":\"branche\",\"genre\":\"\",\"sortie_privee\":false,\"calme\":\"\"}"));
        String audio = RoutineSignalRules.body("audio", "connecte", "casque", true, "appel");
        expect("corps audio", audio.equals(
                "{\"type\":\"audio\",\"etat\":\"connecte\",\"genre\":\"casque\",\"sortie_privee\":true,\"calme\":\"appel\"}"));
        expect("calme hors liste vidé", RoutineSignalRules.body("chargeur", "branche", "", false, "Marie a appelé")
                .contains("\"calme\":\"\""));
        expect("calme sonnerie", RoutineSignalRules.body("chargeur", "branche", "", false, "sonnerie").contains("\"calme\":\"sonnerie\""));
        expect("calme DND", RoutineSignalRules.body("chargeur", "branche", "", false, "ne-pas-deranger")
                .contains("\"calme\":\"ne-pas-deranger\""));
        expect("chaîne libre vidée", RoutineSignalRules.body("x\"y", "branche", "", false, null).contains("\"type\":\"\""));
        expect("déverrouillage", RoutineSignalRules.body("deverrouillage_jour", "", "", true, null).contains("\"etat\":\"\""));
        int keys = chargeur.split("\":").length - 1;
        expect("cinq clés exactement", keys == 5);
    }

    /** B4 : un second déverrouillage pendant l'envoi programmé n'en programme pas un deuxième. */
    private static void pendingGate() {
        RoutineSignalRules.UnlockGate g = new RoutineSignalRules.UnlockGate();
        expect("1re programmation", g.begin());
        expect("2e déverrouillage en moins de 2 s : refusé", !g.begin());
        g.end();
        expect("après l'envoi : de nouveau possible", g.begin());
    }

    /** M5 : la routine du matin attend la fin du topo, au plus 10 minutes. */
    private static void defer() {
        expect("topo au repos : tout de suite", RoutineSignalRules.UnlockDefer.next(false, 0) == RoutineSignalRules.UnlockDefer.NOW);
        expect("topo au repos après attente : tout de suite", RoutineSignalRules.UnlockDefer.next(false, 60_000) == RoutineSignalRules.UnlockDefer.NOW);
        expect("topo en lecture : attendre 5 s", RoutineSignalRules.UnlockDefer.next(true, 0) == 5_000L);
        expect("topo en lecture depuis 9 min 55 : attendre encore", RoutineSignalRules.UnlockDefer.next(true, 595_000) == 5_000L);
        expect("topo en lecture depuis 10 min : abandon", RoutineSignalRules.UnlockDefer.next(true, 600_000) == RoutineSignalRules.UnlockDefer.GIVE_UP);
    }

    /** M4 : le décalage horaire du téléphone, borné comme le serveur. */
    private static void offsetBody() {
        String b = RoutineSignalRules.body("deverrouillage_jour", "", "", false, null, 60);
        expect("décalage +60", b.endsWith(",\"decalage_min\":60}") && b.startsWith("{\"type\":\"deverrouillage_jour\""));
        expect("décalage négatif", RoutineSignalRules.body("chargeur", "branche", "", false, null, -300).endsWith("\"decalage_min\":-300}"));
        expect("décalage borné haut", RoutineSignalRules.body("chargeur", "branche", "", false, null, 5000).endsWith("\"decalage_min\":840}"));
        expect("décalage borné bas", RoutineSignalRules.body("chargeur", "branche", "", false, null, -5000).endsWith("\"decalage_min\":-840}"));
        expect("six clés", b.split("\":").length - 1 == 6);
        expect("version à 5 arguments : inchangée, sans décalage", !RoutineSignalRules.body("chargeur", "branche", "", false, null).contains("decalage"));
    }

    /** 1.61 (G2) : le suivi des événements ne part qu'après un 202 portant « pris » vrai. */
    private static void follows() {
        expect("follows : 202 + pris vrai", RoutineSignalRules.follows(202, "{\"ok\": true, \"pris\": true, \"raison\": \"lancee\"}"));
        expect("follows : 202 + pris vrai sans espace", RoutineSignalRules.follows(202, "{\"pris\":true}"));
        expect("follows : 202 + pris faux", !RoutineSignalRules.follows(202, "{\"ok\": true, \"pris\": false}"));
        expect("follows : 202 sans pris", !RoutineSignalRules.follows(202, "{\"ok\": true, \"jour_fait\": true}"));
        expect("follows : 400 même avec pris vrai", !RoutineSignalRules.follows(400, "{\"pris\": true}"));
        expect("follows : 200 même avec pris vrai (seul 202 compte)", !RoutineSignalRules.follows(200, "{\"pris\": true}"));
        expect("follows : corps illisible ou nul", !RoutineSignalRules.follows(202, "{pas du json")
                && !RoutineSignalRules.follows(202, "") && !RoutineSignalRules.follows(202, null));
    }

    private static void response() {
        expect("jour_fait vrai", RoutineSignalRules.jourFait("{\"ok\": true, \"pris\": false, \"jour_fait\": true}"));
        expect("jour_fait faux", !RoutineSignalRules.jourFait("{\"ok\":true,\"jour_fait\":false}"));
        expect("JSON cassé", !RoutineSignalRules.jourFait("{pas du json") && !RoutineSignalRules.jourFait("")
                && !RoutineSignalRules.jourFait(null));
        expect("raison connue", "calme".equals(RoutineSignalRules.reason("{\"raison\": \"calme\"}")));
        expect("raison inconnue", "?".equals(RoutineSignalRules.reason("{\"raison\": \"autre\"}")));
        expect("raison absente", "?".equals(RoutineSignalRules.reason(null)) && "?".equals(RoutineSignalRules.reason("{}")));
    }

    private static void fanout() {
        UnlockFanout fan = new UnlockFanout();
        AtomicInteger topo = new AtomicInteger();
        AtomicInteger routines = new AtomicInteger();
        StringBuilder order = new StringBuilder();
        fan.add(() -> {
            topo.incrementAndGet();
            order.append('T');
        });
        fan.add(() -> {
            routines.incrementAndGet();
            order.append('R');
        });
        expect("deux abonnés", fan.size() == 2);
        expect("aucun échec", fan.fire() == 0);
        expect("topo ET routines reçoivent", topo.get() == 1 && routines.get() == 1);
        expect("ordre d'ajout", order.toString().equals("TR"));
        UnlockFanout bad = new UnlockFanout();
        AtomicInteger after = new AtomicInteger();
        bad.add(() -> {
            throw new IllegalStateException("x");
        });
        bad.add(after::incrementAndGet);
        expect("un abonné qui lève n'empêche pas l'autre", bad.fire() == 1 && after.get() == 1);
        bad.clear();
        expect("clear : plus aucun appel", bad.size() == 0 && bad.fire() == 0 && after.get() == 1);
        UnlockFanout self = new UnlockFanout();
        AtomicInteger added = new AtomicInteger();
        self.add(() -> self.add(added::incrementAndGet));
        self.fire();
        expect("ajout pendant l'appel : pas d'itération sur la liste vivante", added.get() == 0 && self.size() == 2);
        self.add(null);
        expect("abonné nul ignoré", self.size() == 2);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
