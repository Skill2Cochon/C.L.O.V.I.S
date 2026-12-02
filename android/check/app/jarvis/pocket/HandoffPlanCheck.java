package app.jarvis.pocket;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Banc PC (java pur, n° 27 du cahier notes internes § 9) de {@link HandoffPlan} : liste blanche des
 * noms, préconditions § 4.1, place libre, critères § 5.4 (une phrase de plus, JAMAIS un refus), textes exacts de la boîte
 * § 5.3, plan de reprise § 4.5, phrase datée § 5.5, morceaux de 1 Mio. Les noms valides du manifeste viennent du contrat
 * tests/fixtures/handoff_contract.json (lu, jamais écrit). Usage : HandoffPlanCheck &lt;dossier des fixtures&gt;.
 */
public final class HandoffPlanCheck {
    private static int failures;
    private static int cases;
    private static final String A = "a".repeat(64);
    private static final String B = "b".repeat(64);

    private static final String HEAD = "Ta mémoire, ton style, ta connexion Google et tes réglages sont copiés depuis Termux. "
            + "Rien n'y est effacé. ";
    private static final String HEAD_NO_GOOGLE = "Ta mémoire, ton style et tes réglages sont copiés depuis Termux. Rien n'y est effacé. ";
    private static final String SILENT = "Jarvis ne répond pas pendant la copie.";
    private static final String TRIAL = " Les données de l'essai du serveur intégré seront mises de côté, pas effacées.";

    public static void main(String[] args) throws Exception {
        Path file = Paths.get(args[0], "handoff_contract.json");
        Map<?, ?> c = (Map<?, ?>) BridgeJson.parse(Files.readAllBytes(file));
        expect("contrat lu, version 1", Long.valueOf(1).equals(c.get("version")));
        names((List<?>) ((Map<?, ?>) c.get("manifest")).get("files"));
        preconditions();
        criteria();
        texts();
        resume((List<?>) ((Map<?, ?>) c.get("manifest")).get("files"));
        chunks();
        System.out.println(failures == 0 ? "HandoffPlanCheck OK (" + cases + " cas)" : "HandoffPlanCheck : " + failures + " échec(s) sur " + cases);
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ noms

    private static void names(List<?> manifestFiles) {
        for (Object o : manifestFiles) {
            String name = (String) ((Map<?, ?>) o).get("name");
            expect("nom du contrat valide : " + name, HandoffPlan.validName(name));
        }
        expect("19 fichiers de premier niveau, tous valides", HandoffPlan.TOP_FILES.size() == 19 && allValid(HandoffPlan.TOP_FILES));
        for (String ok : new String[] {"journal/2026-11-30.jsonl", "topo/topo-2026-11-30.mp3", "topo/state.json", "routines.json.bad",
            "notif_ledger.salt", "config.json", "pc_link_etat.json"}) {
            expect("nom valide : " + ok, HandoffPlan.validName(ok));
        }
        for (String bad : new String[] {"", "../memory.json", "journal/../memory.json", "memory.json/..", "/memory.json", "memory.json/",
            "journal/2026-11-30.jsonl.bad", "journal/2026-1-30.jsonl", "journal/2026-11-30.jsonl\n", "journal/", "journal", "topo",
            "journal/sub/2026-11-30.jsonl", "journal\\2026-11-30.jsonl", "topo/state.json/x", "topo/tmp/x.part", "topo/topo-2026-11-30.mp4",
            "topo/topo-2026-11-30.mp3.part", "bridge.json", "bridge.pending.json", "pair.pending.json", "server.log", "crash.log",
            "key_health.json", "no-autostart", "uploads/x", "config.json.tmp", "Memory.json", "memory.json ", "memory.json\n",
            "memory.json\u0000", "mémoire.json", "journal/\uFF12\uFF10\uFF12\uFF16-11-30.jsonl", "journal/\u0662\u0660\u0662\u0666-11-30.jsonl",
            "topo/topo-\u0662\u0660\u0662\u0666-11-30.mp3", "topo/topo-\uFF12\uFF10\uFF12\uFF16-11-30.mp3",
            "pc_link_etat.json.illisible-1", "state.json", "topo-2026-11-30.mp3", "2026-11-30.jsonl", "routines.json.tmp"}) {
            expect("nom refusé : « " + bad.replace("\n", "\\n").replace("\u0000", "\\0") + " »", !HandoffPlan.validName(bad));
        }
        expect("nom null refusé", !HandoffPlan.validName(null));
    }

    private static boolean allValid(List<String> names) {
        for (String n : names) {
            if (!HandoffPlan.validName(n)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ préconditions, place

    private static void preconditions() {
        HandoffPlan.Decision ok = HandoffPlan.preconditions("termux", false, "termux", true);
        expect("préconditions : a, b, c vraies = oui, sans raison", ok.ok && ok.reason == null);
        expect("préconditions : mode intégré = refus « mode »", refused(HandoffPlan.preconditions("app", false, "termux", true), "mode"));
        expect("préconditions : mode inconnu ou null = refus « mode »", refused(HandoffPlan.preconditions(null, false, "termux", true), "mode")
                && refused(HandoffPlan.preconditions("", false, "termux", true), "mode"));
        expect("préconditions : processus serveur vivant = refus « processus »", refused(HandoffPlan.preconditions("termux", true, "termux", true), "processus"));
        expect("préconditions : le port répond « app » = refus « hote »", refused(HandoffPlan.preconditions("termux", false, "app", true), "hote"));
        expect("préconditions : pas de réponse (null), vide, autre mot = refus « hote »", refused(HandoffPlan.preconditions("termux", false, null, true), "hote")
                && refused(HandoffPlan.preconditions("termux", false, "", true), "hote")
                && refused(HandoffPlan.preconditions("termux", false, "Termux", true), "hote"));
        expect("préconditions : ordre a puis b puis c", refused(HandoffPlan.preconditions("app", true, "app", true), "mode")
                && refused(HandoffPlan.preconditions("termux", true, "app", true), "processus"));
        expect("place : exactement 2 × le total = oui", HandoffPlan.space(2000, 1000).ok && HandoffPlan.space(0, 0).ok);
        expect("place : 2 × le total - 1 = refus « place »", refused(HandoffPlan.space(1999, 1000), "place"));
        expect("place : total négatif ou au-delà de 512 Mio = refus", refused(HandoffPlan.space(Long.MAX_VALUE, -1), "place")
                && refused(HandoffPlan.space(Long.MAX_VALUE, 512L * 1024 * 1024 + 1), "place"));
        expect("place : 512 Mio demandent 1 Gio", HandoffPlan.space(1024L * 1024 * 1024, 512L * 1024 * 1024).ok
                && !HandoffPlan.space(1024L * 1024 * 1024 - 1, 512L * 1024 * 1024).ok);
        expect("raisons : codes courts sans espace", Arrays.asList("mode", "processus", "hote", "place").equals(
                Arrays.asList(HandoffPlan.REASON_MODE, HandoffPlan.REASON_PROCESS, HandoffPlan.REASON_HOST, HandoffPlan.REASON_SPACE)));
    }

    private static boolean refused(HandoffPlan.Decision d, String reason) {
        return !d.ok && reason.equals(d.reason);
    }

    // ------------------------------------------------------------------ critères § 5.4, textes § 5.3

    private static void criteria() {
        List<String> empty = new ArrayList<>();
        expect("§ 5.4 : dossier vide, config sans onboarding = pas de phrase", !HandoffPlan.trialHasData(empty, null)
                && !HandoffPlan.trialHasData(empty, "off") && !HandoffPlan.trialHasData(empty, ""));
        for (String n : new String[] {"memory.json", "people.json", "style.json", "google.json", "notes.json", "reminders.json",
            "routines.json", "self.json", "listen-notes.json", "journal/2026-11-30.jsonl"}) {
            expect("§ 5.4 : « " + n + " » présent = phrase ajoutée", HandoffPlan.trialHasData(Arrays.asList("bridge.json", n), null));
        }
        expect("§ 5.4 : onboarding_done = on = phrase ajoutée", HandoffPlan.trialHasData(empty, "on"));
        expect("§ 5.4 : seuls bridge.json, config.json, pair.pending.json = pas de phrase",
                !HandoffPlan.trialHasData(Arrays.asList("bridge.json", "config.json", "pair.pending.json"), "off"));
        expect("§ 5.4 : un fichier hors critères (journal/x, topo, routines-events) ne compte pas",
                !HandoffPlan.trialHasData(Arrays.asList("journal/x", "journal/2026-11-30.jsonl.bad", "topo/state.json", "routines-events.json", "intro.json"), null));
        expect("§ 5.4 : « ON » ou « true » n'est pas « on »", !HandoffPlan.trialHasData(empty, "ON") && !HandoffPlan.trialHasData(empty, "true"));
        // jamais un refus : la décision ne dépend pas du dossier d'arrivée (la fonction ne rend qu'un booléen de phrase)
        HandoffPlan.Decision ok = HandoffPlan.preconditions("termux", false, "termux", true);
        expect("§ 5.4 : toutes les données d'essai présentes, la décision reste « oui »", ok.ok
                && HandoffPlan.trialHasData(Arrays.asList("memory.json", "people.json", "journal/2026-11-30.jsonl"), "on"));
    }

    private static void texts() {
        expect("boîte : titre et boutons", "Copier tes données dans Jarvis ?".equals(HandoffPlan.TITLE)
                && "Copier".equals(HandoffPlan.BUTTON_YES) && "Pas maintenant".equals(HandoffPlan.BUTTON_NO));
        expect("boîte : échec", "La copie n'a pas abouti. Rien n'a changé.".equals(HandoffPlan.FAILED));
        expect("boîte, google copie : texte plein", (HEAD + SILENT).equals(HandoffPlan.dialogText("copie", false)));
        expect("boîte, google copie + essai : phrase de plus, à la fin", (HEAD + SILENT + TRIAL).equals(HandoffPlan.dialogText("copie", true)));
        expect("boîte, google collé : « ta connexion Google » retiré, reconnexion dite", (HEAD_NO_GOOGLE
                + "Tu devras reconnecter Google une fois. " + SILENT).equals(HandoffPlan.dialogText("colle", false)));
        expect("boîte, google collé + essai", (HEAD_NO_GOOGLE + "Tu devras reconnecter Google une fois. " + SILENT + TRIAL)
                .equals(HandoffPlan.dialogText("colle", true)));
        expect("boîte, google absent : retiré, rien d'ajouté", (HEAD_NO_GOOGLE + SILENT).equals(HandoffPlan.dialogText("absent", false)));
        expect("boîte, google absent + essai", (HEAD_NO_GOOGLE + SILENT + TRIAL).equals(HandoffPlan.dialogText("absent", true)));
        expect("boîte : google absent ne dit pas « reconnecter »", !HandoffPlan.dialogText("absent", true).contains("reconnecter"));
        expect("boîte : google copie ne dit pas « reconnecter »", !HandoffPlan.dialogText("copie", true).contains("reconnecter"));
        expect("boîte : seul « copie » promet la connexion Google", HandoffPlan.dialogText("copie", false).contains("ta connexion Google")
                && !HandoffPlan.dialogText("colle", false).contains("connexion Google")
                && !HandoffPlan.dialogText("absent", false).contains("connexion Google"));
        expect("boîte : valeur inconnue ou null = comme « colle » (aucune promesse fausse)",
                HandoffPlan.dialogText("autre", false).equals(HandoffPlan.dialogText("colle", false))
                        && HandoffPlan.dialogText(null, true).equals(HandoffPlan.dialogText("colle", true)));
        expect("boîte : « Rien n'y est effacé » et « ne répond pas » toujours dits", allContain(HandoffPlan.dialogText("absent", false),
                "Rien n'y est effacé.", "Jarvis ne répond pas pendant la copie."));
        expect("§ 5.5 : phrase datée", "Jarvis est revenu sur Termux, avec tes données du 01/12/2026.".equals(HandoffPlan.returnPhrase("01/12/2026")));
        expect("§ 5.5 : date mal formée ou absente = phrase sans date", "Jarvis est revenu sur Termux.".equals(HandoffPlan.returnPhrase(null))
                && "Jarvis est revenu sur Termux.".equals(HandoffPlan.returnPhrase("hier"))
                && "Jarvis est revenu sur Termux.".equals(HandoffPlan.returnPhrase("1/12/2026")));
        expect("§ 5.5 : date du jour J (UTC)", "01/12/2026".equals(HandoffPlan.formatDay(1796083200000L, ZoneId.of("UTC"))));
        expect("§ 5.5 : date du jour J (fuseau de Paris, minuit passé)", "02/12/2026".equals(HandoffPlan.formatDay(1796083200000L + 3_600_000L * 23, ZoneId.of("Europe/Paris")))
                && "01/12/2026".equals(HandoffPlan.formatDay(1796083200000L + 3_600_000L * 22, ZoneId.of("Europe/Paris"))));
        expect("§ 5.5 : date formatée = phrase datée", HandoffPlan.returnPhrase(HandoffPlan.formatDay(1796083200000L, ZoneId.of("UTC")))
                .endsWith("du 01/12/2026."));
    }

    private static boolean allContain(String text, String... parts) {
        for (String p : parts) {
            if (!text.contains(p)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ reprise § 4.5

    private static void resume(List<?> manifestFiles) {
        List<HandoffWire.Entry> manifest = new ArrayList<>();
        for (Object o : manifestFiles) {
            Map<?, ?> m = (Map<?, ?>) o;
            manifest.add(new HandoffWire.Entry((String) m.get("name"), ((Number) m.get("size")).longValue(), (String) m.get("sha256")));
        }
        HandoffPlan.Resume none = HandoffPlan.resume(new ArrayList<HandoffWire.Entry>(), manifest);
        expect("reprise : dossier vide = tout à télécharger, rien gardé ni effacé", none.keep.isEmpty() && none.delete.isEmpty()
                && namesOf(none.download).equals(Arrays.asList("config.json", "journal/2026-11-30.jsonl", "people.json")));
        HandoffPlan.Resume all = HandoffPlan.resume(manifest, manifest);
        expect("reprise : tout présent et égal = tout gardé, rien à faire", all.keep.size() == 3 && all.delete.isEmpty() && all.download.isEmpty());

        HandoffWire.Entry cfg = manifest.get(0);
        HandoffWire.Entry day = manifest.get(1);
        HandoffWire.Entry people = manifest.get(2);
        List<HandoffWire.Entry> local = Arrays.asList(
                new HandoffWire.Entry(cfg.name, cfg.size, cfg.sha256),              // égal : gardé
                new HandoffWire.Entry(day.name, day.size, A),                        // même taille, autre empreinte : à retélécharger
                new HandoffWire.Entry(people.name, people.size + 1, people.sha256),  // autre taille : à retélécharger
                new HandoffWire.Entry("journal/2026-11-29.jsonl", 3, A),             // plus au manifeste : effacé
                new HandoffWire.Entry("routines.json.bad", 2, B),                    // plus au manifeste : effacé
                new HandoffWire.Entry("topo/topo-2026-11-01.mp3", 9, A));            // MP3 purgé côté Termux : effacé
        HandoffPlan.Resume r = HandoffPlan.resume(local, manifest);
        expect("reprise : gardés = taille ET empreinte égales", r.keep.equals(Arrays.asList("config.json")));
        expect("reprise : effacés = absents du manifeste (triés)", r.delete.equals(Arrays.asList("journal/2026-11-29.jsonl", "routines.json.bad",
                "topo/topo-2026-11-01.mp3")));
        expect("reprise : reste à télécharger, dans l'ordre du manifeste (présents mais différents compris)",
                namesOf(r.download).equals(Arrays.asList("journal/2026-11-30.jsonl", "people.json")));
        expect("reprise : un nom hors liste blanche déjà présent est effacé, même s'il y a un homonyme au manifeste",
                HandoffPlan.resume(Arrays.asList(new HandoffWire.Entry("bridge.json", 1, A)), manifest).delete.equals(Arrays.asList("bridge.json")));
        expect("reprise : gardés + à télécharger = le manifeste, sans recouvrement", r.keep.size() + r.download.size() == manifest.size()
                && !r.download.contains(cfg));
        HandoffPlan.Resume empty = HandoffPlan.resume(local, new ArrayList<HandoffWire.Entry>());
        expect("reprise : manifeste vide = tout effacé", empty.keep.isEmpty() && empty.download.isEmpty() && empty.delete.size() == 6);
        boolean frozen;
        try {
            r.keep.add("x");
            frozen = false;
        } catch (UnsupportedOperationException e) {
            frozen = true;
        }
        expect("reprise : plan non modifiable", frozen);
    }

    private static List<String> namesOf(List<HandoffWire.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (HandoffWire.Entry e : entries) {
            out.add(e.name);
        }
        return out;
    }

    // ------------------------------------------------------------------ morceaux

    private static void chunks() {
        long mio = 1024 * 1024;
        expect("morceau : 1 Mio", HandoffPlan.CHUNK == mio);
        expect("morceaux : fichier vide = aucun", HandoffPlan.chunks(0).isEmpty());
        expect("morceaux : 1 octet = un morceau de 1", same(HandoffPlan.chunks(1), new long[][] {{0, 1}}));
        expect("morceaux : 1 Mio pile = un morceau", same(HandoffPlan.chunks(mio), new long[][] {{0, mio}}));
        expect("morceaux : 1 Mio + 1 = deux morceaux", same(HandoffPlan.chunks(mio + 1), new long[][] {{0, mio}, {mio, 1}}));
        expect("morceaux : 3 Mio (le MP3 du cahier) = 3 morceaux", same(HandoffPlan.chunks(3 * mio), new long[][] {{0, mio}, {mio, mio}, {2 * mio, mio}}));
        long total = 512 * mio;
        List<long[]> big = HandoffPlan.chunks(total);
        long sum = 0;
        boolean contiguous = true;
        for (long[] piece : big) {
            contiguous &= piece[0] == sum && piece[1] > 0 && piece[1] <= mio;
            sum += piece[1];
        }
        expect("morceaux : 512 Mio = 512 morceaux contigus, somme exacte", big.size() == 512 && contiguous && sum == total);
        expect("morceaux : taille négative = aucun", HandoffPlan.chunks(-5).isEmpty());
    }

    private static boolean same(List<long[]> got, long[][] want) {
        if (got.size() != want.length) {
            return false;
        }
        for (int i = 0; i < want.length; i++) {
            if (!Arrays.equals(got.get(i), want[i])) {
                return false;
            }
        }
        return true;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        cases++;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
