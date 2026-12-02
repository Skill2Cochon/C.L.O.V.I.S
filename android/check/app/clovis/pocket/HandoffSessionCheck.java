package app.clovis.pocket;

import static app.clovis.pocket.HandoffKit.NioFs;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Banc PC (java pur) de {@link HandoffSession} contre un faux serveur EN MÉMOIRE qui applique les formules du contrat
 * (signature des requêtes, preuve, nonce, horloge ± 10 s, signature des réponses « handoff-resp »). Réussite, chaque
 * échec, fichier vide, 3 Mio en 3 morceaux, reprise, morceau tronqué, réponse signée pour un autre chemin, `abort`
 * exactement une fois après un `open` réussi puis un échec et jamais avant. Données factices seulement.
 */
public final class HandoffSessionCheck {
    private static int failures;
    private static int cases;

    // ------------------------------------------------------------------ cadre d'un essai

    static final class Env {
        final long[] clock = {HandoffKit.NOW};
        final long[] counter = {0};
        final Path base;
        final HandoffStore store;
        final NioFs fs = new NioFs();
        final HandoffFakeServer server = new HandoffFakeServer(clock);
        long free = Long.MAX_VALUE / 4;
        String nonce = null;

        Env(Path base) throws IOException {
            this.base = base;
            this.store = new HandoffStore(Files.createDirectories(base.resolve("home")), fs);
        }

        HandoffSession.Result run() {
            HandoffSession.Clock c = () -> clock[0] += 1000;
            HandoffSession.Nonces n = () -> nonce != null ? nonce : String.format("%032x", ++counter[0]);
            return new HandoffSession(server, c, n, store, HandoffFakeServer.BRIDGE, HandoffFakeServer.PAIR, () -> free).run();
        }
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("handoff-session-check");
        try {
            success(new Env(base.resolve("a")));
            openFailures(base);
            chunkFailures(base);
            finishFailures(base);
            resume(base);
            others(base);
        } finally {
            HandoffKit.rmrf(base);
        }
        System.out.println(failures == 0 ? "HandoffSessionCheck OK (" + cases + " cas)" : "HandoffSessionCheck : " + failures + " échec(s) sur " + cases);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean sameFiles(Env e) throws IOException {
        for (Map.Entry<String, byte[]> f : e.server.files.entrySet()) {
            if (!Arrays.equals(Files.readAllBytes(e.store.passation().resolve(f.getKey())), f.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean failedWith(HandoffSession.Result r, String reason) {
        return !r.ok && reason.equals(r.reason);
    }

    private static void success(Env e) throws Exception {
        HandoffSession.Result r = e.run();
        HandoffFakeServer s = e.server;
        expect("réussite : ok, sans raison", r.ok && r.reason == null);
        expect("réussite : 4 fichiers, octets, 2 ignorés, google copie", r.files == 4 && r.bytes == s.total() && r.ignored == 2 && "copie".equals(r.google));
        expect("réussite : les 4 fichiers sont identiques, AUCUN `.complet` (la session ne marque plus rien), rien de promu", sameFiles(e)
                && !e.store.resumePending() && Files.isDirectory(e.store.passation()) && !Files.exists(e.base.resolve("home/.clovis")));
        expect("réussite : le manifeste est rendu, `markComplete` par l'appelant pose le marqueur",
                r.manifest != null && r.manifest.size() == 4 && e.store.markComplete(r.manifest) && e.store.resumePending());
        expect("3 Mio = 3 morceaux ; fichier vide = aucun morceau ; petits = 1 chacun", s.count("chunk") == 5
                && s.calls.stream().filter(c -> c.name.endsWith(".mp3")).count() == 3 && s.calls.stream().noneMatch(c -> c.name.equals("copilot.json")));
        expect("un open, un finish, jamais d'abandon, un seul arrêt demandé", s.count("open") == 1 && s.count("finish") == 1 && s.aborts() == 0 && s.stops == 1);
        expect("aucune requête refusée par le faux serveur (formules du contrat)", s.authFailures == 0);
        Set<String> nonces = new HashSet<>();
        Set<Long> times = new HashSet<>();
        for (HandoffFakeServer.Call c : s.calls) {
            nonces.add(c.nonce);
            times.add(c.time);
        }
        expect("nonce neuf et heure neuve à chaque requête (7 requêtes)", s.calls.size() == 7 && nonces.size() == 7 && times.size() == 7);
        expect("open : délai de 180 s", s.calls.get(0).timeoutMs == 180_000 && s.calls.get(1).timeoutMs > 0 && s.calls.get(1).timeoutMs < 180_000);
        expect("résultat immuable : champs finaux, aucun texte libre", allFinal(HandoffSession.Result.class));
        expect("résultat : jamais un nom de fichier", !(r.reason + r.google).contains("memory") && !r.toString().contains("config.json"));
        HandoffSession.Result colle;
        Env c = new Env(e.base.resolve("c"));
        c.server.google = "colle";
        colle = c.run();
        expect("google : le mot « colle » est rendu", colle.ok && "colle".equals(colle.google));
    }

    private static boolean allFinal(Class<?> k) {
        for (Field f : k.getDeclaredFields()) {
            if (!Modifier.isFinal(f.getModifiers())) {
                return false;
            }
        }
        return true;
    }

    private static void openFailures(Path base) throws Exception {
        String[][] cases = {{"open:unsigned", "signature"}, {"open:badsig", "signature"}, {"open:otherpath", "signature"},
            {"open:status", "statut"}, {"open:io", "reseau"}, {"open:garbage", "open"}};
        for (String[] k : cases) {
            Env e = new Env(base.resolve(k[0].replace(":", "-")));
            e.server.fault = k[0];
            HandoffSession.Result r = e.run();
            expect("open " + k[0].substring(5) + " : échec « " + k[1] + " », une seule requête, aucun abandon", failedWith(r, k[1])
                    && e.server.calls.size() == 1 && e.server.aborts() == 0 && !e.store.resumePending());
        }
        Env w = new Env(base.resolve("nonce"));
        w.nonce = "pas-un-nonce";
        expect("aléa mal formé : échec « aleatoire », rien d'envoyé", failedWith(w.run(), "aleatoire") && w.server.calls.isEmpty());
        Env p = new Env(base.resolve("place"));
        p.free = 2 * p.server.total() - 1;
        HandoffSession.Result r = p.run();
        expect("place < 2 × total : « place », aucun morceau demandé, abandon APRÈS l'open, une fois", failedWith(r, "place")
                && p.server.count("chunk") == 0 && p.server.aborts() == 1 && p.server.calls.get(0).route.equals("open")
                && p.server.calls.get(p.server.calls.size() - 1).zeros);
        Env q = new Env(base.resolve("place2"));
        q.free = 2 * q.server.total();
        expect("place = 2 × total : accepté", q.run().ok);
    }

    private static void chunkFailures(Path base) throws Exception {
        String[][] cases = {{"unsigned", "signature"}, {"badsig", "signature"}, {"otherpath", "signature"}, {"truncate", "taille"},
            {"oversize", "taille"}, {"status", "statut"}, {"io", "reseau"}, {"wrongdata", "empreinte"}};
        for (String[] k : cases) {
            Env e = new Env(base.resolve("chunk-" + k[0]));
            e.server.fault = "chunk:" + k[0];
            e.server.faultAt = 2;   // le 2e morceau : le premier a déjà été reçu
            HandoffSession.Result r = e.run();
            HandoffFakeServer s = e.server;
            boolean last = s.calls.get(s.calls.size() - 1).zeros;
            expect("morceau " + k[0] + " : échec « " + k[1] + " », abandon une fois, en dernier, jamais de `.complet`",
                    failedWith(r, k[1]) && s.aborts() == 1 && last && s.count("finish") == 0 && !e.store.resumePending());
            expect("morceau " + k[0] + " : la requête fautive n'est jamais renvoyée", s.count("chunk") == 2);
            expect("morceau " + k[0] + " : aucun fichier laissé ouvert (14)", e.fs.opened > 0 && e.fs.opened == e.fs.closed);
        }
        Env e = new Env(base.resolve("abort-io"));
        e.server.fault = "chunk:status";
        e.server.faultAt = 1;
        e.server.abortFails = true;
        HandoffSession.Result r = e.run();
        expect("abandon coupé par le réseau : une seule tentative, résultat ignoré (la raison d'origine reste)", failedWith(r, "statut")
                && e.server.aborts() == 1);
    }

    private static void finishFailures(Path base) throws Exception {
        String[][] cases = {{"unsigned", "signature"}, {"badsig", "signature"}, {"otherpath", "signature"}, {"io", "reseau"},
            {"status", "statut"}, {"count", "finish"}};
        for (String[] k : cases) {
            Env e = new Env(base.resolve("finish-" + k[0]));
            e.server.fault = "finish:" + k[0];
            HandoffSession.Result r = e.run();
            expect("finish " + k[0] + " : échec « " + k[1] + " », jamais de `.complet`, un abandon ensuite", failedWith(r, k[1])
                    && !e.store.resumePending() && e.server.count("finish") == 1 && e.server.aborts() == 1);
        }
        Env e = new Env(base.resolve("verif"));
        e.server.afterLastChunk = () -> {
            try {
                Files.write(e.store.passation().resolve("intrus.dat"), new byte[] {1});
            } catch (IOException x) {
                throw new IllegalStateException(x);
            }
        };
        HandoffSession.Result r = e.run();
        expect("fichier de trop avant `finish` : « verif », aucun finish réel, un abandon", failedWith(r, "verif")
                && e.server.count("finish") == 0 && e.server.aborts() == 1 && !e.store.resumePending());
    }

    private static void resume(Path base) throws Exception {
        Env e = new Env(base.resolve("resume"));
        e.server.fault = "chunk:io";
        e.server.faultAt = 4;   // config, memory, puis le 1er morceau du MP3 passent ; le 2e est coupé
        HandoffSession.Result first = e.run();
        expect("reprise : première tentative coupée en plein MP3", failedWith(first, "reseau") && e.server.aborts() == 1);
        e.server.calls.clear();
        e.server.fault = "";
        e.server.ended = false;   // un nouvel essai = un nouveau processus Termux côté faux serveur
        Env e2 = e;
        HandoffSession.Result second = e2.run();
        List<String> asked = new ArrayList<>();
        for (HandoffFakeServer.Call c : e2.server.calls) {
            if (c.route.equals("chunk")) {
                asked.add(c.name);
            }
        }
        expect("reprise : seconde tentative réussie, sans marqueur tant que l'appelant n'a rien posé", second.ok && sameFiles(e2)
                && !e2.store.resumePending() && e2.store.markComplete(second.manifest) && e2.store.resumePending());
        expect("reprise : seuls les 3 morceaux du MP3 sont redemandés (le reste est gardé)", asked.size() == 3 && asked.stream().allMatch(n -> n.endsWith(".mp3")));
    }

    private static void others(Path base) throws Exception {
        Env e = new Env(base.resolve("vide"));
        e.server.files.keySet().removeIf(n -> n.endsWith(".mp3") || n.equals("memory.json"));
        e.server.files.put("notes.json", new byte[0]);
        HandoffSession.Result r = e.run();
        expect("que des fichiers vides ou minuscules : aucun morceau pour le vide, tout vérifié", r.ok && e.server.count("chunk") == 1
                && Files.size(e.store.passation().resolve("notes.json")) == 0 && sameFiles(e));
        Env d = new Env(base.resolve("changed"));
        d.server.fault = "finish:status";
        expect("serveur « changé » (409 signé) à finish : échec, pas de `.complet`", failedWith(d.run(), "statut") && !d.store.resumePending());
        Env g = new Env(base.resolve("noabort"));
        g.server.fault = "open:status";
        g.run();
        expect("jamais d'abandon avant un open réussi", g.server.aborts() == 0 && g.server.count("finish") == 0);
        expect("raisons codées : mots courts sans espace ni nom", Arrays.asList(HandoffSession.REASON_NET, HandoffSession.REASON_SIGNATURE, HandoffSession.REASON_STATUS,
                HandoffSession.REASON_SIZE, HandoffSession.REASON_OPEN, HandoffSession.REASON_DIGEST, HandoffSession.REASON_VERIFY, HandoffSession.REASON_FINISH,
                HandoffSession.REASON_DISK, HandoffSession.REASON_RANDOM).stream().allMatch(s -> s.matches("[a-z]{3,12}")));
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        cases++;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
