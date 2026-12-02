package app.clovis.pocket;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/** Lectures du disque de la passation (java pur) : jamais un lien suivi. Partagées par HandoffStore et HandoffInspect. */
final class HandoffFiles {
    private HandoffFiles() {
    }

    static BasicFileAttributes attrs(Path p) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return null;
        }
    }

    static boolean exists(Path p) {
        return attrs(p) != null;
    }

    static boolean isDir(Path p) {
        BasicFileAttributes a = attrs(p);
        return a != null && a.isDirectory();
    }

    static List<Path> children(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path p : stream) {
                out.add(p);
            }
        }
        out.sort(null);
        return out;
    }

    static String sha256(Path file) throws IOException {
        BasicFileAttributes a = attrs(file);
        if (a == null || !a.isRegularFile()) {
            throw new IOException("fichier");
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[64 * 1024];
            for (int n = in.read(block); n >= 0; n = in.read(block)) {
                digest.update(block, 0, n);
            }
            return String.format("%064x", new BigInteger(1, digest.digest()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 absent");
        }
    }
}
