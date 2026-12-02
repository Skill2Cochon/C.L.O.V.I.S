package app.clovis.pocket;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Aides partagées des bancs de la passation (java pur, hors de l'application) : `Fs` java.nio (fichier en 600 dès
 * l'ouverture quand le système est POSIX, jamais d'écrasement), coupure simulée au n-ième appel, jeu de données factices,
 * dossier d'essai ancien, installation complète par le magasin. Aucune donnée réelle.
 */
final class HandoffKit {
    private HandoffKit() {
    }

    static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    static final long NOW = Instant.parse("2026-12-01T10:30:00Z").toEpochMilli();
    static final String STAMP = "20261201-103000";
    static final String OLD = "ancien";

    /** `Fs` réel (java.nio) : fichier créé en 600 dès l'ouverture quand le système est POSIX, jamais d'écrasement. */
    static class NioFs implements Fs {
        final List<String> log = new ArrayList<>();
        /** Fichiers ouverts en écriture / fermés (aucun descripteur ne doit rester ouvert). */
        int opened;
        int closed;

        @Override
        public Fs.Out create600(Path file) throws IOException {
            log.add("create600 " + file.getFileName());
            FileChannel ch = POSIX
                    ? FileChannel.open(file, new TreeSet<>(Arrays.asList(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)),
                            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                    : FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            final java.io.OutputStream out = Channels.newOutputStream(ch);
            opened++;
            return new Fs.Out() {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    out.write(b, off, len);
                }

                @Override
                public void sync() throws IOException {
                    ch.force(true);
                }

                @Override
                public void close() throws IOException {
                    if (ch.isOpen()) {
                        closed++;
                    }
                    out.close();
                }
            };
        }

        @Override
        public void syncDir(Path dir) throws IOException {
            log.add("syncDir");
            if (POSIX) {
                try (FileChannel ch = FileChannel.open(dir, StandardOpenOption.READ)) {
                    ch.force(true);
                }
            }
        }

        @Override
        public void rename(Path from, Path to) throws IOException {
            log.add("rename " + from.getFileName() + " " + to.getFileName());
            if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
                throw new FileAlreadyExistsException(to.toString());
            }
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        }

        @Override
        public void mkdir700(Path dir) throws IOException {
            log.add("mkdir700");
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(dir);
            }
            if (POSIX) {
                Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
            }
        }

        @Override
        public void delete(Path file) throws IOException {
            log.add("delete " + file.getFileName());
            Files.delete(file);
        }
    }

    /** Coupure simulée : lève une exception au n-ième appel de `Fs` (create600, sync, syncDir, rename, mkdir700, delete). */
    static final class FaultFs extends NioFs {
        int calls;
        int failAt;
        private final List<Fs.Out> opened = new ArrayList<>();

        FaultFs(int failAt) {
            this.failAt = failAt;
        }

        void closeAll() {
            for (Fs.Out out : opened) {
                try {
                    out.close();
                } catch (IOException e) {
                    // déjà fermé
                }
            }
        }

        private void tick() throws IOException {
            if (++calls == failAt) {
                throw new IOException("coupure simulée");
            }
        }

        @Override
        public Fs.Out create600(Path file) throws IOException {
            tick();
            final Fs.Out inner = super.create600(file);
            opened.add(inner);
            return new Fs.Out() {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    inner.write(b, off, len);
                }

                @Override
                public void sync() throws IOException {
                    tick();
                    inner.sync();
                }

                @Override
                public void close() throws IOException {
                    inner.close();
                }
            };
        }

        @Override
        public void syncDir(Path dir) throws IOException {
            tick();
            super.syncDir(dir);
        }

        @Override
        public void rename(Path from, Path to) throws IOException {
            tick();
            super.rename(from, to);
        }

        @Override
        public void mkdir700(Path dir) throws IOException {
            tick();
            super.mkdir700(dir);
        }

        @Override
        public void delete(Path file) throws IOException {
            tick();
            super.delete(file);
        }
    }

    // ------------------------------------------------------------------ données factices

    static Map<String, byte[]> data() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("config.json", "{\"phone_backend\": \"app\", \"onboarding_done\": \"on\"}".getBytes(StandardCharsets.UTF_8));
        files.put("memory.json", "{\"a\": 1, \"b\": [1, 2]}".getBytes(StandardCharsets.UTF_8));
        files.put("notes.json", "[1, 2, 3]".getBytes(StandardCharsets.UTF_8));
        files.put("copilot.json", new byte[0]);
        files.put("journal/2026-12-01.jsonl", "{\"x\": 1}\n".getBytes(StandardCharsets.UTF_8));
        byte[] mp3 = new byte[300_000];
        for (int i = 0; i < mp3.length; i++) {
            mp3[i] = (byte) (i * 7);
        }
        files.put("topo/topo-2026-12-01.mp3", mp3);
        return files;
    }

    static List<HandoffWire.Entry> manifest(Map<String, byte[]> files) {
        List<HandoffWire.Entry> out = new ArrayList<>();
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            out.add(new HandoffWire.Entry(e.getKey(), e.getValue().length, BridgeAuth.sha256Hex(e.getValue())));
        }
        return out;
    }

    static void put(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Un dossier d'essai ancien : `.clovis` avec des données qu'il ne faut jamais perdre. */
    static Path home(Path base) throws IOException {
        Path home = Files.createDirectories(base.resolve("home"));
        put(home.resolve(".clovis/memory.json"), OLD);
        put(home.resolve(".clovis/config.json"), "{\"onboarding_done\": \"on\"}");
        put(home.resolve(".clovis/journal/2026-11-30.jsonl"), "ancien-journal\n");
        return home;
    }

    /** Écrit tout le dossier d'arrivée par le magasin (deux écritures par fichier : ajout séquentiel). */
    static void install(HandoffStore s, Map<String, byte[]> files, List<HandoffWire.Entry> m) throws IOException {
        s.prepare();
        s.keepVerified(m);
        for (HandoffWire.Entry e : m) {
            byte[] d = files.get(e.name);
            HandoffStore.PartWriter w = s.partWriter(e);
            w.write(d, 0, d.length / 2);
            w.write(d, d.length / 2, d.length - d.length / 2);
            s.seal(e.name);
        }
        if (!s.markComplete(m)) {
            throw new IOException("marqueur refusé");
        }
    }

    static Set<String> listing(Path root) throws IOException {
        Set<String> names = new TreeSet<>();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return names;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> !p.equals(root)).forEach(p -> names.add(root.relativize(p).toString().replace('\\', '/')));
        }
        return names;
    }

    static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    static void rmrf(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }
}
