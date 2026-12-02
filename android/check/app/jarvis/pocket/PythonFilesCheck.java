package app.jarvis.pocket;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Banc PC (java pur) de {@link PythonFiles} : extraction sûre, vérifiée, une seule fois par version. */
public final class PythonFilesCheck {
    private static int failures;

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("pyfiles").toFile();
        try {
            healthy(new File(root, "a"));
            tampered(new File(root, "b"));
            zipSlip(new File(root, "c"));
            extraAndMissing(new File(root, "d"));
            interrupted(new File(root, "e"));
            upgrade(new File(root, "f"));
            damagedLater(new File(root, "g"));
            badStamp(new File(root, "h"));
            realFormatAndReadOnly(new File(root, "i"));
        } finally {
            PythonFiles.setTreeWritable(root, true);
            deleteAll(root);
        }
        System.out.println(failures == 0 ? "PythonFilesCheck OK" : "PythonFilesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static Map<String, byte[]> sample() {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put("lib/python3.14/os.py", "import sys\n".getBytes(StandardCharsets.UTF_8));
        m.put("lib/python3.14/lib-dynload/_ssl.so", new byte[] {1, 2, 3, 4, 5});
        m.put("app/jarvis/server.py", "print('x')\n".getBytes(StandardCharsets.UTF_8));
        return m;
    }

    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue());
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String manifest(Map<String, byte[]> entries) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            sb.append(hex(MessageDigest.getInstance("SHA-256").digest(e.getValue()))).append("  ")
                    .append(e.getKey()).append('\n');
        }
        return sb.toString();
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }

    private static PythonFiles.ZipSource source(byte[] z) {
        return () -> new ByteArrayInputStream(z);
    }

    private static void healthy(File base) throws Exception {
        Map<String, byte[]> files = sample();
        AtomicInteger opened = new AtomicInteger();
        byte[] z = zip(files);
        PythonFiles.ZipSource src = () -> {
            opened.incrementAndGet();
            return new ByteArrayInputStream(z);
        };
        PythonFiles.Result r = PythonFiles.ensure(base, "1.70-ab12cd34", manifest(files), src);
        expect("saine : extraite", r.extracted && r.fileCount == 3);
        expect("saine : contenu identique", new String(Files.readAllBytes(new File(r.dir, "app/jarvis/server.py").toPath()),
                StandardCharsets.UTF_8).equals("print('x')\n"));
        expect("saine : marqueur posé", new File(r.dir, ".complet").isFile());
        expect("saine : dossier nommé d'après STAMP", r.dir.getName().equals("1.70-ab12cd34"));
        expect("saine : aucun dossier temporaire resté", base.list((d, n) -> n.startsWith(".tmp")).length == 0);
        PythonFiles.Result again = PythonFiles.ensure(base, "1.70-ab12cd34", manifest(files), src);
        expect("2e appel : pas de réextraction", !again.extracted && opened.get() == 1);
    }

    /** V15 : forme réelle du STAMP écrit par decoupe_stdlib (une ligne finie par LF, relue après trim) et fichiers extraits en lecture seule. */
    private static void realFormatAndReadOnly(File base) throws Exception {
        Map<String, byte[]> files = sample();
        String stamp = "1.69-7b3ff5d5\n".trim();
        PythonFiles.Result r = PythonFiles.ensure(base, stamp, manifest(files), source(zip(files)));
        expect("forme réelle : STAMP du build accepté", r.extracted && r.dir.getName().equals("1.69-7b3ff5d5"));
        File file = new File(r.dir, "lib/python3.14/os.py");
        expect("lecture seule : fichier extrait non inscriptible", file.isFile() && !file.canWrite());
        // Dossiers : canWrite() n'est pas fiable sous Windows ; la lecture seule des dossiers est À PROUVER sur le téléphone.
    }

    private static void tampered(File base) throws Exception {
        Map<String, byte[]> files = sample();
        String man = manifest(files);
        files.put("lib/python3.14/os.py", "import evil\n".getBytes(StandardCharsets.UTF_8));
        expect("altéré : refusé", fails(base, "1.0-aaaaaaaa", man, zip(files)));
        expect("altéré : rien de gardé", !new File(base, "1.0-aaaaaaaa").exists()
                && base.list((d, n) -> n.startsWith(".tmp")).length == 0);
    }

    private static void zipSlip(File base) throws Exception {
        for (String evil : new String[] {"../evil.py", "lib/../../evil.py", "/abs/evil.py", "a\\..\\evil.py"}) {
            Map<String, byte[]> files = sample();
            files.put(evil, new byte[] {9});
            String man = manifest(files);
            expect("zip slip refusé : " + evil, fails(base, "1.0-bbbbbbbb", man, zip(files)));
        }
        expect("zip slip : rien écrit à côté", !new File(base, "evil.py").exists()
                && !new File(base.getParentFile(), "evil.py").exists());
    }

    private static void extraAndMissing(File base) throws Exception {
        Map<String, byte[]> files = sample();
        String man = manifest(files);
        Map<String, byte[]> more = sample();
        more.put("extra.py", new byte[] {7});
        expect("fichier en trop refusé", fails(base, "1.0-cccccccc", man, zip(more)));
        Map<String, byte[]> less = sample();
        less.remove("app/jarvis/server.py");
        expect("fichier manquant refusé", fails(base, "1.0-cccccccc", man, zip(less)));
        expect("manifeste mal formé refusé", fails(base, "1.0-cccccccc", "zz  a.py\n", zip(files)));
        expect("manifeste avec chemin ../ refusé", fails(base, "1.0-cccccccc",
                hex(new byte[32]) + "  ../a.py\n", zip(files)));
    }

    private static void interrupted(File base) throws Exception {
        Map<String, byte[]> files = sample();
        byte[] z = zip(files);
        PythonFiles.ensure(base, "1.0-dddddddd", manifest(files), source(z));
        File dir = new File(base, "1.0-dddddddd");
        PythonFiles.setTreeWritable(dir, true);
        expect("coupée : marqueur effacé", new File(dir, ".complet").delete());
        PythonFiles.Result r = PythonFiles.ensure(base, "1.0-dddddddd", manifest(files), source(z));
        expect("coupée (sans marqueur) : refaite", r.extracted && new File(r.dir, ".complet").isFile());
    }

    private static void upgrade(File base) throws Exception {
        Map<String, byte[]> v1 = sample();
        byte[] z1 = zip(v1);
        PythonFiles.ensure(base, "1.0-11111111", manifest(v1), source(z1));
        Map<String, byte[]> v2 = sample();
        v2.put("app/jarvis/neuf.py", new byte[] {4});
        byte[] z2 = zip(v2);
        PythonFiles.Result r = PythonFiles.ensure(base, "1.0-22222222", manifest(v2), source(z2));
        expect("mise à jour : nouvelle version extraite", r.extracted && r.fileCount == 4);
        expect("mise à jour : l'ancienne a disparu", !new File(base, "1.0-11111111").exists());
        expect("mise à jour : aucun avertissement", r.warnings == 0);
    }

    private static void damagedLater(File base) throws Exception {
        Map<String, byte[]> files = sample();
        byte[] z = zip(files);
        PythonFiles.Result r = PythonFiles.ensure(base, "1.0-eeeeeeee", manifest(files), source(z));
        PythonFiles.setTreeWritable(r.dir, true);
        expect("endommagée : un fichier supprimé", new File(r.dir, "lib/python3.14/os.py").delete());
        PythonFiles.Result again = PythonFiles.ensure(base, "1.0-eeeeeeee", manifest(files), source(z));
        expect("endommagée (nombre différent) : refaite", again.extracted);
        PythonFiles.setTreeWritable(again.dir, true);
        Files.write(new File(again.dir, "app/jarvis/server.py").toPath(), "print('y')\n  ".getBytes(StandardCharsets.UTF_8));
        PythonFiles.Result third = PythonFiles.ensure(base, "1.0-eeeeeeee", manifest(files), source(z));
        expect("endommagée (taille différente) : refaite", third.extracted);
    }

    private static void badStamp(File base) throws Exception {
        Map<String, byte[]> files = sample();
        byte[] z = zip(files);
        for (String stamp : new String[] {"../x", "", "a/b", "a b"}) {
            expect("STAMP refusé : '" + stamp + "'", fails(base, stamp, manifest(files), z));
        }
    }

    private static boolean fails(File base, String stamp, String manifest, byte[] zipBytes) {
        try {
            PythonFiles.ensure(base, stamp, manifest, source(zipBytes));
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    private static void deleteAll(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteAll(k);
            }
        }
        f.delete();
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
