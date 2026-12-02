package app.clovis.pocket;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extraction du Python embarqué (1.69, cahier § 3.5, C12, C22) : UNE fois par version, jamais d'import android.*.
 * Ordre : dossier temporaire voisin, dézippage (zip slip refusé), SHA-256 de CHAQUE fichier contre le manifeste (ni trop,
 * ni manquant), renommage, marqueur {@code .complet}, PUIS lecture seule. Aux lancements suivants : marqueur, nombre et
 * taille des fichiers. Les anciennes versions sont effacées (après les avoir rendues inscriptibles).
 */
final class PythonFiles {
    static final String MARKER = ".complet";
    private static final String TMP_PREFIX = ".tmp-";
    private static final Pattern STAMP = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern LINE = Pattern.compile("([0-9a-f]{64}) {2}(.+)");
    private static final int MAX_FILES = 20000;
    private static final long MAX_BYTES = 600L * 1024 * 1024;

    /** Ouvre le zip des fichiers (assets/py/runtime.zip) ; appelé seulement s'il faut extraire. */
    interface ZipSource {
        InputStream open() throws IOException;
    }

    /** Résultat : dossier prêt, extraction faite ou non, nombre de fichiers, avertissements de nettoyage. */
    static final class Result {
        final File dir;
        final boolean extracted;
        final int fileCount;
        final int warnings;

        Result(File dir, boolean extracted, int fileCount, int warnings) {
            this.dir = dir;
            this.extracted = extracted;
            this.fileCount = fileCount;
            this.warnings = warnings;
        }
    }

    private PythonFiles() {
    }

    /** Rend le dossier {@code base/<stamp>} complet et vérifié, en l'extrayant au besoin. */
    static Result ensure(File base, String stamp, String manifestText, ZipSource zip) throws IOException {
        if (stamp == null || !STAMP.matcher(stamp).matches()) {
            throw new IOException("STAMP refusé");
        }
        Map<String, String> manifest = parseManifest(manifestText);
        File target = new File(base, stamp);
        if (isComplete(target, manifest)) {
            return new Result(target, false, manifest.size(), cleanOthers(base, stamp));
        }
        if (!base.isDirectory() && !base.mkdirs()) {
            throw new IOException("dossier de base impossible");
        }
        int warnings = cleanOthers(base, null);
        File tmp = new File(base, TMP_PREFIX + stamp + "-" + System.nanoTime());
        if (!tmp.mkdirs()) {
            throw new IOException("dossier temporaire impossible");
        }
        try {
            long total = extract(tmp, manifest, zip);
            if (!tmp.renameTo(target)) {
                throw new IOException("renommage impossible");
            }
            writeMarker(target, manifest.size(), total);
        } catch (IOException | RuntimeException e) {
            setTreeWritable(tmp, true);
            deleteTree(tmp);
            setTreeWritable(target, true);
            deleteTree(target);
            throw e;
        }
        setTreeWritable(target, false);
        return new Result(target, true, manifest.size(), warnings);
    }

    // ------------------------------------------------------------------ manifeste

    private static Map<String, String> parseManifest(String text) throws IOException {
        Map<String, String> out = new HashMap<>();
        for (String line : text.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            java.util.regex.Matcher m = LINE.matcher(line);
            if (!m.matches() || !safeName(m.group(2)) || out.put(m.group(2), m.group(1)) != null) {
                throw new IOException("manifeste mal formé");
            }
        }
        if (out.isEmpty()) {
            throw new IOException("manifeste vide");
        }
        return out;
    }

    /** Chemin relatif sûr : ni absolu, ni « .. », ni « \ », ni segment vide, ni lettre de lecteur. */
    static boolean safeName(String name) {
        if (name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.indexOf('\0') >= 0) {
            return false;
        }
        for (String part : name.split("/", -1)) {
            if (part.isEmpty() || part.equals("..") || part.equals(".")) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ extraction

    private static long extract(File tmp, Map<String, String> manifest, ZipSource zip) throws IOException {
        Set<String> seen = new HashSet<>();
        long total = 0;
        String root = tmp.getCanonicalPath() + File.separator;
        try (ZipInputStream in = new ZipInputStream(zip.open())) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                String name = entry.getName();
                String clean = entry.isDirectory() ? name.substring(0, name.length() - 1) : name;
                if (!safeName(clean)) {
                    throw new IOException("entrée refusée");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String expected = manifest.get(name);
                if (expected == null) {
                    throw new IOException("fichier en trop");
                }
                if (!seen.add(name) || seen.size() > MAX_FILES) {
                    throw new IOException("entrée en double ou trop nombreuse");
                }
                File out = new File(tmp, name);
                if (!out.getCanonicalPath().startsWith(root)) {
                    throw new IOException("entrée hors du dossier");
                }
                total += copyChecked(in, out, expected, MAX_BYTES - total);
            }
        }
        if (seen.size() != manifest.size()) {
            throw new IOException("fichier manquant");
        }
        return total;
    }

    private static long copyChecked(InputStream in, File out, String expectedSha, long budget) throws IOException {
        File parent = out.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("dossier impossible");
        }
        MessageDigest digest = sha256();
        long size = 0;
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream o = new FileOutputStream(out)) {
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                size += n;
                if (size > budget) {
                    throw new IOException("taille totale dépassée");
                }
                digest.update(buffer, 0, n);
                o.write(buffer, 0, n);
            }
        }
        if (!hex(digest.digest()).equals(expectedSha)) {
            throw new IOException("empreinte différente");
        }
        return size;
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 absent", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ marqueur et contrôle léger

    private static void writeMarker(File dir, int count, long bytes) throws IOException {
        File tmp = new File(dir, MARKER + ".tmp");
        String content = "fichiers " + count + "\noctets " + bytes + "\n";
        Files.write(tmp.toPath(), content.getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), new File(dir, MARKER).toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Lancements suivants : marqueur présent, et nombre et taille des fichiers égaux à ceux notés (C22). */
    private static boolean isComplete(File dir, Map<String, String> manifest) {
        File marker = new File(dir, MARKER);
        if (!marker.isFile()) {
            return false;
        }
        try {
            String text = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8);
            long[] tally = new long[2];
            tally(dir, dir, tally);
            return text.equals("fichiers " + tally[0] + "\noctets " + tally[1] + "\n") && tally[0] == manifest.size();
        } catch (IOException e) {
            return false;
        }
    }

    private static void tally(File root, File dir, long[] tally) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (File kid : kids) {
            if (kid.isDirectory()) {
                tally(root, kid, tally);
            } else if (!(dir.equals(root) && kid.getName().equals(MARKER))) {
                tally[0]++;
                tally[1] += kid.length();
            }
        }
    }

    // ------------------------------------------------------------------ droits et nettoyage

    /** Lecture seule (writable=false) ou inscriptible (true) sur tout l'arbre ; feuilles d'abord pour verrouiller. */
    static void setTreeWritable(File node, boolean writable) {
        if (!node.exists()) {
            return;
        }
        if (writable) {
            node.setWritable(true, false);
        }
        File[] kids = node.isDirectory() ? node.listFiles() : null;
        if (kids != null) {
            for (File kid : kids) {
                setTreeWritable(kid, writable);
            }
        }
        if (!writable) {
            node.setWritable(false, false);
        }
    }

    /** Efface les anciennes versions et les temporaires (sauf {@code keep}) ; rend le nombre d'échecs. */
    private static int cleanOthers(File base, String keep) {
        File[] kids = base.listFiles();
        int warnings = 0;
        if (kids == null) {
            return 0;
        }
        for (File kid : kids) {
            if (kid.getName().equals(keep)) {
                continue;
            }
            setTreeWritable(kid, true);
            if (!deleteTree(kid)) {
                warnings++;
            }
        }
        return warnings;
    }

    private static boolean deleteTree(File node) {
        File[] kids = node.isDirectory() ? node.listFiles() : null;
        boolean ok = true;
        if (kids != null) {
            for (File kid : kids) {
                ok &= deleteTree(kid);
            }
        }
        return (node.delete() || !node.exists()) && ok;
    }
}
