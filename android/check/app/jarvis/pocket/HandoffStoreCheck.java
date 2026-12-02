package app.jarvis.pocket;

import static app.jarvis.pocket.HandoffKit.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Banc PC (java pur, n° 28 du cahier notes internes § 9) de {@link HandoffStore} : `.part` en 600,
 * empreinte fausse refusée, noms avec `..` refusés, fichier de trop effacé, `.complet` refusé tant qu'il reste, marqueur
 * avant renommage, coupure simulée à CHAQUE appel de `Fs` (puis reprise, elle-même coupée). Données factices seulement.
 * `Fs` java.nio, coupure simulée et jeu de données : voir HandoffKit.java.
 */
public final class HandoffStoreCheck {
    private static int failures;
    private static int cases;
    private static final String OLD = HandoffKit.OLD;

    // ------------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("handoff-store-check");
        try {
            basics(base.resolve("basics"));
            resumePlan(base.resolve("resume"));
            checks(base.resolve("checks"));
            crashes(base.resolve("crash"));
            placement(base.resolve("place"));
        } finally {
            rmrf(base);
        }
        System.out.println(failures == 0 ? "HandoffStoreCheck OK (" + cases + " cas)" : "HandoffStoreCheck : " + failures + " échec(s) sur " + cases);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean fails(Throwing t) {
        try {
            t.run();
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    private interface Throwing {
        void run() throws Exception;
    }

    // ------------------------------------------------------------------ 600, empreintes, noms

    private static void basics(Path base) throws Exception {
        Map<String, byte[]> files = data();
        List<HandoffWire.Entry> m = manifest(files);
        NioFs fs = new NioFs();
        HandoffStore s = new HandoffStore(home(base), fs);
        s.prepare();
        expect("prepare : `.jarvis.passation` existe, rien d'autre créé", Files.isDirectory(s.passation()) && !s.resumePending());
        expect("prepare : dossier en 700 (POSIX) ou mkdir700 appelé", (POSIX ? PosixFilePermissions.toString(Files.getPosixFilePermissions(s.passation())).equals("rwx------") : true)
                && fs.log.contains("mkdir700"));
        HandoffWire.Entry mem = m.get(1);
        HandoffStore.PartWriter w = s.partWriter(mem);
        Path part = s.passation().resolve("memory.json.part");
        expect("`.part` : appel Fs.create600 espionné", fs.log.contains("create600 memory.json.part"));
        expect("`.part` en 600 quand POSIX", !POSIX || PosixFilePermissions.toString(Files.getPosixFilePermissions(part)).equals("rw-------"));
        w.write(files.get("memory.json"), 0, 5);
        expect("taille bornée : dépasser la taille annoncée est refusé", fails(() -> w.write(files.get("memory.json"), 0, (int) mem.size)));
        w.write(files.get("memory.json"), 5, (int) mem.size - 5);
        s.seal("memory.json");
        expect("seal : `.part` renommé, fichier final identique", !Files.exists(part) && Arrays.equals(Files.readAllBytes(s.passation().resolve("memory.json")), files.get("memory.json")));
        expect("seal : dossier synchronisé après le renommage", fs.log.indexOf("rename memory.json.part memory.json") >= 0
                && "syncDir".equals(fs.log.get(fs.log.indexOf("rename memory.json.part memory.json") + 1)));
        // empreinte fausse : mêmes tailles, octets différents
        HandoffWire.Entry notes = m.get(2);
        HandoffStore.PartWriter bad = s.partWriter(notes);
        byte[] wrong = files.get("notes.json").clone();
        wrong[1] ^= 1;
        bad.write(wrong, 0, wrong.length);
        expect("empreinte fausse : seal refuse", fails(() -> s.seal("notes.json")));
        expect("empreinte fausse : ni `.part` ni fichier final", !Files.exists(s.passation().resolve("notes.json")) && !Files.exists(s.passation().resolve("notes.json.part")));
        HandoffStore.PartWriter shortW = s.partWriter(notes);
        shortW.write(files.get("notes.json"), 0, 3);
        expect("taille trop courte : seal refuse", fails(() -> s.seal("notes.json")));
        expect("seal d'un nom sans écriture en cours : refus", fails(() -> s.seal("people.json")));
        for (String bad2 : new String[] {"../memory.json", "journal/../memory.json", "/memory.json", "bridge.json", "journal/x.txt", "topo/tmp/a.part",
            "memory.json/..", "journal\\2026-12-01.jsonl", "", "memory.json.part"}) {
            expect("nom refusé : « " + bad2 + " »", fails(() -> s.partWriter(new HandoffWire.Entry(bad2, 1, mem.sha256))));
        }
        expect("noms refusés : rien n'est sorti du dossier", !Files.exists(base.resolve("home/memory.json")) && !Files.exists(base.resolve("memory.json")));
        for (HandoffWire.Entry e : m) {
            if (!Files.exists(s.passation().resolve(e.name))) {
                HandoffStore.PartWriter pw = s.partWriter(e);
                pw.write(files.get(e.name), 0, files.get(e.name).length);
                s.seal(e.name);
            }
        }
        expect("fichier vide : créé vide, empreinte juste", Files.size(s.passation().resolve("copilot.json")) == 0 && s.verifyAll(m));
        expect("compte : objet de 2 entrées", s.counts("memory.json") == 2);
        expect("compte : liste de 3 entrées", s.counts("notes.json") == 3);
        expect("compte : fichier vide ou illisible = -1", s.counts("copilot.json") == -1 && s.counts("absent.json") == -1);
        put(s.passation().resolve("people.json"), "pas du json {");
        expect("compte : JSON illisible = -1", s.counts("people.json") == -1);
        Files.delete(s.passation().resolve("people.json"));
        byte[] big = new byte[4 * 1024 * 1024 + 1];
        Arrays.fill(big, (byte) ' ');
        big[0] = '[';
        Files.write(s.passation().resolve("style.json"), big);
        expect("compte : JSON trop gros = -1", s.counts("style.json") == -1);
        Files.delete(s.passation().resolve("style.json"));
        expect("empreinte des réglages : 12 hexadécimaux = début du SHA-256", s.settingsDigest12().equals(BridgeAuth.sha256Hex(files.get("config.json")).substring(0, 12)));
    }

    // ------------------------------------------------------------------ reprise (keepVerified), ensemble exact

    private static void resumePlan(Path base) throws Exception {
        Map<String, byte[]> files = data();
        List<HandoffWire.Entry> m = manifest(files);
        HandoffStore s = new HandoffStore(home(base), new NioFs());
        install(s, files, m);
        Path pass = s.passation();
        // le dossier est complet : on ajoute des restes
        put(pass.resolve("inconnu.dat"), "x");
        put(pass.resolve("memory.json.part"), "reste");
        put(pass.resolve("journal/2026-01-01.jsonl"), "vieux jour");
        put(pass.resolve("dossier/sous/x"), "x");
        Path outside = base.resolve("dehors.txt");
        put(outside, "hors du dossier");
        boolean link = true;
        try {
            Files.createSymbolicLink(pass.resolve("lien"), outside);
            Files.createSymbolicLink(pass.resolve("dossier/lien2"), base);
        } catch (Exception | Error e) {
            link = false;
        }
        Files.delete(pass.resolve(".complet"));   // une nouvelle tentative repart sans marqueur
        expect("ensemble exact : un fichier de trop = verifyAll faux", !s.verifyAll(m));
        expect("`.complet` refusé tant qu'il reste du superflu", !s.markComplete(m) && !Files.exists(pass.resolve(".complet")));
        // la nouvelle session ne change que memory.json
        files.put("memory.json", "{\"a\": 2}".getBytes(StandardCharsets.UTF_8));
        List<HandoffWire.Entry> m2 = manifest(files);
        m2.removeIf(e -> e.name.equals("notes.json"));   // notes.json n'existe plus au nouveau manifeste
        HandoffPlan.Resume plan = s.keepVerified(m2);
        expect("reprise : fichiers égaux gardés", plan.keep.contains("config.json") && plan.keep.contains("topo/topo-2026-12-01.mp3")
                && plan.keep.contains("journal/2026-12-01.jsonl") && plan.keep.contains("copilot.json"));
        expect("reprise : fichier changé à retélécharger, absent du manifeste effacé", plan.download.size() == 1
                && "memory.json".equals(plan.download.get(0).name) && !Files.exists(pass.resolve("notes.json")));
        expect("reprise : `.part`, inconnus, jour purgé, dossiers inconnus effacés", !Files.exists(pass.resolve("inconnu.dat"))
                && !Files.exists(pass.resolve("memory.json.part")) && !Files.exists(pass.resolve("journal/2026-01-01.jsonl"))
                && !Files.exists(pass.resolve("dossier"), LinkOption.NOFOLLOW_LINKS));
        expect("reprise : le lien est effacé sans être suivi", !link || (!Files.exists(pass.resolve("lien"), LinkOption.NOFOLLOW_LINKS)
                && read(outside).equals("hors du dossier") && Files.exists(base.resolve("home"))));
        expect("reprise : l'ancienne copie de memory.json est effacée aussi (retéléchargée)", !Files.exists(pass.resolve("memory.json")));
        expect("reprise : un `.complet` ancien est effacé", !Files.exists(pass.resolve(".complet")));
        expect("reprise : `.jarvis` (essai) n'est pas touché", read(s.jarvis().resolve("memory.json")).equals(OLD));
        HandoffStore.PartWriter pw = s.partWriter(m2.stream().filter(e -> e.name.equals("memory.json")).findFirst().get());
        pw.write(files.get("memory.json"), 0, files.get("memory.json").length);
        s.seal("memory.json");
        expect("après reprise : verifyAll vrai sur le nouveau manifeste", s.verifyAll(m2));
        Files.write(pass.resolve("config.json"), "{\"phone_backend\": \"app\", \"onboarding_done\": \"off\"}".getBytes(StandardCharsets.UTF_8));
        expect("verifyAll : contenu changé (même taille) = faux", !s.verifyAll(m2));
        Files.delete(pass.resolve("config.json"));
        expect("verifyAll : fichier absent = faux", !s.verifyAll(m2) && !s.markComplete(m2));
    }

    // ------------------------------------------------------------------ marqueur, promotion, essai, noms

    private static void checks(Path base) throws Exception {
        Map<String, byte[]> files = data();
        List<HandoffWire.Entry> m = manifest(files);
        NioFs fs = new NioFs();
        Path home = home(base);
        HandoffStore s = new HandoffStore(home, fs);
        expect("hasEssaiData : memory.json, journal et onboarding = vrai", s.hasEssaiData());
        Files.delete(home.resolve(".jarvis/memory.json"));
        expect("hasEssaiData : le journal ou onboarding suffit", s.hasEssaiData());
        Files.delete(home.resolve(".jarvis/journal/2026-11-30.jsonl"));
        expect("hasEssaiData : onboarding_done = on suffit", s.hasEssaiData());
        put(home.resolve(".jarvis/config.json"), "{\"onboarding_done\": \"off\", \"x\": 1}");
        expect("hasEssaiData : onboarding off, rien d'autre = faux", !s.hasEssaiData());
        put(home.resolve(".jarvis/config.json"), "pas du json");
        expect("hasEssaiData : config illisible, rien d'autre = faux", !s.hasEssaiData());
        put(home.resolve(".jarvis/bridge.json"), "{}");
        put(home.resolve(".jarvis/key_health.json"), "{}");
        expect("hasEssaiData : bridge.json et cache ne comptent pas", !s.hasEssaiData());
        put(home.resolve(".jarvis/reminders.json"), "[]");
        expect("hasEssaiData : reminders.json (présence seulement) = vrai", s.hasEssaiData());
        put(home.resolve(".jarvis/memory.json"), OLD);
        Files.delete(home.resolve(".jarvis/reminders.json"));
        Files.delete(home.resolve(".jarvis/config.json"));
        Files.write(home.resolve(".jarvis/config.json"), new byte[3 * 1024 * 1024]);
        expect("hasEssaiData : config trop grosse = lecture refusée, la présence de memory.json suffit", s.hasEssaiData());
        put(home.resolve(".jarvis/config.json"), "{\"onboarding_done\": \"on\"}");
        install(s, files, m);
        expect("marqueur : `.complet` présent, resumePending vrai", Files.exists(s.passation().resolve(".complet")) && s.resumePending());
        expect("promote : essai renommé, passation en `.jarvis`, `.complet` effacé", s.promote(NOW) && Files.isDirectory(home.resolve(".jarvis.essai-" + STAMP))
                && !Files.exists(home.resolve(".jarvis/.complet")) && !Files.exists(s.passation()));
        int firstRename = fs.log.indexOf("create600 .complet");
        int rename = fs.log.indexOf("rename .jarvis .jarvis.essai-" + STAMP);
        expect("marqueur AVANT le premier renommage (journal des appels)", firstRename >= 0 && rename > firstRename);
        expect("promote : l'ancienne mémoire est intacte dans l'essai, la nouvelle en place", read(home.resolve(".jarvis.essai-" + STAMP + "/memory.json")).equals(OLD)
                && read(home.resolve(".jarvis/memory.json")).equals("{\"a\": 1, \"b\": [1, 2]}"));
        expect("resumePending faux ensuite, promote et resume sans effet", !s.resumePending() && !s.promote(NOW) && !s.resume(NOW));
        // deuxième passation la même seconde : l'essai existe déjà, jamais d'écrasement
        install(s, files, m);
        s.promote(NOW);
        expect("jamais d'écrasement : second essai de la même seconde sous un autre nom", Files.isDirectory(home.resolve(".jarvis.essai-" + STAMP + "-2"))
                && read(home.resolve(".jarvis.essai-" + STAMP + "/memory.json")).equals(OLD));
        // sans ancien dossier : pas d'essai créé
        Path home2 = Files.createDirectories(base.resolve("home2"));
        HandoffStore s2 = new HandoffStore(home2, new NioFs());
        install(s2, files, m);
        s2.promote(NOW);
        expect("sans ancien `.jarvis` : promu, aucun essai", Files.isDirectory(home2.resolve(".jarvis")) && listing(home2).stream().noneMatch(n -> n.contains("essai")));
        expect("hasEssaiData sans dossier = faux", !new HandoffStore(Files.createDirectories(base.resolve("vide")), new NioFs()).hasEssaiData());
        // un `.complet` laissé dans `.jarvis` (coupure après le renommage) est effacé par resume
        put(home2.resolve(".jarvis/.complet"), "");
        expect("resume : `.jarvis/.complet` restant effacé", s2.resume(NOW) && !Files.exists(home2.resolve(".jarvis/.complet")) && !s2.resume(NOW));
        // sans marqueur, rien n'est renommé
        Path home3 = home(base.resolve("t3"));
        HandoffStore s3 = new HandoffStore(home3, new NioFs());
        s3.prepare();
        put(s3.passation().resolve("memory.json"), "x");
        expect("sans `.complet` : resume ne renomme rien", !s3.resume(NOW) && read(home3.resolve(".jarvis/memory.json")).equals(OLD) && Files.isDirectory(s3.passation()));
    }

    // ------------------------------------------------------------------ coupure à CHAQUE appel de Fs

    private static String state(Path home, Map<String, byte[]> files) throws IOException {
        Path j = home.resolve(".jarvis");
        if (!Files.isDirectory(j)) {
            return "?sans-jarvis";
        }
        Set<String> now = listing(j);
        if (now.contains(".complet") || now.stream().anyMatch(n -> n.endsWith(".part"))) {
            return now.contains(".complet") ? "?complet" : "?part";
        }
        if (read(j.resolve("memory.json")).equals(OLD) && read(j.resolve("journal/2026-11-30.jsonl")).equals("ancien-journal\n")
                && listing(home).stream().noneMatch(n -> n.startsWith(".jarvis.essai-"))) {
            return "A";
        }
        Set<String> expected = new TreeSet<>(files.keySet());
        expected.add("journal");
        expected.add("topo");
        boolean same = now.equals(expected);
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            same = same && Files.isRegularFile(j.resolve(e.getKey())) && Arrays.equals(Files.readAllBytes(j.resolve(e.getKey())), e.getValue());
        }
        Path essai = home.resolve(".jarvis.essai-" + STAMP);
        boolean kept = Files.isDirectory(essai) && read(essai.resolve("memory.json")).equals(OLD)
                && read(essai.resolve("journal/2026-11-30.jsonl")).equals("ancien-journal\n") && !Files.exists(essai.resolve(".complet"));
        boolean oneEssai = listing(home).stream().filter(n -> n.startsWith(".jarvis.essai-") && !n.contains("/")).count() == 1;
        return same && kept && oneEssai && !Files.exists(home.resolve(".jarvis.passation")) ? "B" : "?mixte";
    }

    private static void crashes(Path base) throws Exception {
        Map<String, byte[]> files = data();
        List<HandoffWire.Entry> m = manifest(files);
        int bad = 0;
        int total = 0;
        int promoted = 0;
        int untouched = 0;
        String firstBad = "";
        for (int n = 1; n < 200; n++) {
            boolean crashed = false;
            for (int r = 0; r <= 8; r++) {   // r = 0 : reprise sans coupure ; r > 0 : la reprise est coupée à son r-ième appel
                rmrf(base);
                Path home = home(base);
                FaultFs cut = new FaultFs(n);
                try {
                    HandoffStore s = new HandoffStore(home, cut);
                    install(s, files, m);
                    s.promote(NOW);
                } catch (IOException e) {
                    crashed = true;
                }
                cut.closeAll();   // le processus est mort : ses fichiers ouverts le sont aussi (Windows refuse de renommer sinon)
                if (r > 0) {
                    try {
                        new HandoffStore(home, new FaultFs(r)).resume(NOW);
                    } catch (IOException e) {
                        // coupée à son tour : la reprise suivante part de cet état
                    }
                }
                HandoffStore again = new HandoffStore(home, new NioFs());
                again.resume(NOW);
                again.resume(NOW);
                String st = state(home, files);
                total++;
                promoted += "B".equals(st) ? 1 : 0;
                untouched += "A".equals(st) ? 1 : 0;
                if (!(st.equals("A") || st.equals("B"))) {
                    bad++;
                    firstBad = firstBad.isEmpty() ? "n=" + n + " r=" + r + " " + st : firstBad;
                }
                if (!crashed) {
                    break;
                }
            }
            if (!crashed) {
                break;   // l'appel n°n n'existe pas : toute la suite est passée sans coupure
            }
        }
        expect("coupure à chaque appel de Fs : toujours « ancien intact » ou « promu complet » (" + total + " scénarios)" + (bad == 0 ? "" : " " + firstBad), bad == 0 && total > 40);
        expect("coupures : les deux issues se produisent (" + untouched + " intacts, " + promoted + " promus)", untouched > 0 && promoted > 0);
    }

    // ------------------------------------------------------------------ place / finishMark / abandon (relecture B, constats 3, 4, 15)

    private static void placement(Path base) throws Exception {
        Map<String, byte[]> files = data();
        List<HandoffWire.Entry> m = manifest(files);
        Path home = home(base.resolve("a"));
        HandoffStore s = new HandoffStore(home, new NioFs());
        install(s, files, m);
        expect("place : sans marqueur, rien (faux)", !new HandoffStore(home(base.resolve("sans")), new NioFs()).place(NOW));
        expect("place : renommages faits, le marqueur RESTE dans `.jarvis` (le flux l'efface après le mode)", s.place(NOW)
                && !s.resumePending() && s.leftoverMark() && Files.exists(home.resolve(".jarvis/.complet"))
                && Files.isDirectory(home.resolve(".jarvis.essai-" + STAMP)) && !Files.exists(s.passation()));
        expect("place : seconde fois sans effet, finishMark efface le marqueur seul", !s.place(NOW) && s.finishMark() && !s.leftoverMark()
                && !s.finishMark() && read(home.resolve(".jarvis/memory.json")).equals("{\"a\": 1, \"b\": [1, 2]}"));
        // abandon : le dossier entier est mis de côté, jamais effacé, plus rien à reprendre
        Path h2 = home(base.resolve("b"));
        HandoffStore s2 = new HandoffStore(h2, new NioFs());
        install(s2, files, m);
        expect("abandon : `.jarvis.passation-abandon-<date>`, marqueur hors de portée de la reprise", s2.abandon(NOW) && !s2.resumePending()
                && !Files.exists(s2.passation()) && Files.isRegularFile(h2.resolve(".jarvis.passation-abandon-" + STAMP + "/.complet"))
                && read(h2.resolve(".jarvis/memory.json")).equals(OLD) && !s2.resume(NOW));
        install(s2, files, m);
        expect("abandon : jamais d'écrasement (-2) et rien à abandonner = faux", s2.abandon(NOW)
                && Files.isDirectory(h2.resolve(".jarvis.passation-abandon-" + STAMP + "-2")) && !s2.abandon(NOW));
        install(s2, files, m);
        HandoffKit.FaultFs cut = new HandoffKit.FaultFs(1);
        expect("abandon : renommage impossible = exception (l'appelant pose l'interdit durable)",
                fails(() -> new HandoffStore(h2, cut).abandon(NOW)) && s2.resumePending());
        // coupure à chaque appel de place, puis reprise saine : toujours « ancien intact » ou « promu complet »
        int bad = 0;
        int total = 0;
        String firstBad = "";
        for (int n = 1; n < 40; n++) {
            rmrf(base.resolve("c"));
            Path home3 = home(base.resolve("c"));
            HandoffStore s3 = new HandoffStore(home3, new NioFs());
            install(s3, files, m);
            HandoffKit.FaultFs fault = new HandoffKit.FaultFs(n);
            boolean crashed = false;
            try {
                new HandoffStore(home3, fault).place(NOW);
            } catch (IOException e) {
                crashed = true;
            }
            HandoffStore again = new HandoffStore(home3, new NioFs());
            if (again.resumePending()) {
                again.place(NOW);
            }
            again.finishMark();
            String st = state(home3, files);
            total++;
            if (!(st.equals("B"))) {
                bad++;
                firstBad = firstBad.isEmpty() ? "n=" + n + " " + st : firstBad;
            }
            if (!crashed) {
                break;
            }
        }
        expect("place coupée à chaque appel de Fs, reprise saine : toujours « promu complet » (" + total + " scénarios)"
                + (bad == 0 ? "" : " " + firstBad), bad == 0 && total >= 4);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        cases++;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
