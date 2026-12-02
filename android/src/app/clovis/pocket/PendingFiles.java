package app.clovis.pocket;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dépôt des fichiers « en attente » lus par le serveur intégré (cahier termux2 § D2, R13) : jamais d'import android.*.
 * Écriture atomique : temporaire voisin créé en 600 dès sa création, fsync, renommage atomique, temporaire effacé en
 * cas d'échec. Aucune valeur (secret, clé) dans un message d'exception ni dans un journal : seuls les formats sont dits.
 */
final class PendingFiles {
    static final String BRIDGE_PENDING = "bridge.pending.json";
    static final String PAIR_PENDING = "pair.pending.json";
    static final String BRIDGE_JSON = "bridge.json";

    /** WRITTEN : dépôt fait. ALREADY : bridge.json porte déjà ce secret, rien déposé (un dépôt resté là est effacé). */
    enum Result { WRITTEN, ALREADY }

    private static final Pattern SECRET_FORM = Pattern.compile("[A-Za-z0-9_-]{43}=?");
    private static final Pattern KEY_FORM = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern SECRET_FIELD = Pattern.compile("\"secret\"\\s*:\\s*\"([^\"]*)\"");
    private static final int MAX_REGISTER_BYTES = 64 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PendingFiles() {
    }

    /** Même forme que setup/clovis-bridge-register : 43 caractères base64 url, « = » final toléré. */
    static boolean validSecret(String value) {
        return value != null && SECRET_FORM.matcher(value).matches();
    }

    /** Clé d'appairage : 43 caractères base64 url exactement. */
    static boolean validKey(String value) {
        return value != null && KEY_FORM.matcher(value).matches();
    }

    /** {@code {"secret": "<valeur>"}} + saut de ligne (format du script d'enregistrement Termux). */
    static String bridgeText(String secret) {
        if (!validSecret(secret)) {
            throw new IllegalArgumentException("secret : format refusé");
        }
        return "{\"secret\": \"" + secret + "\"}\n";
    }

    /** {@code {"pair_key": "<valeur>"}} + saut de ligne. */
    static String pairText(String key) {
        if (!validKey(key)) {
            throw new IllegalArgumentException("clé : format refusé");
        }
        return "{\"pair_key\": \"" + key + "\"}\n";
    }

    /** Valeur du champ « secret » d'un bridge.json, ou null (texte absent, mal formé ou sans ce champ). */
    static String registeredValue(String json) {
        if (json == null) {
            return null;
        }
        Matcher m = SECRET_FIELD.matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /** Crée le dossier (parents compris) puis le rend 700 ; un fichier à sa place ou des droits non posés : IOException. */
    static void ensureDir(File dir) throws IOException {
        if (dir.exists() && !dir.isDirectory()) {
            throw new IOException("dossier : un fichier est à sa place");
        }
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("dossier impossible");
        }
        if (isPosix(dir)) {
            Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"));
        } else {
            ownerOnly(dir);
        }
    }

    /** Dépose le secret du pont, sauf si bridge.json porte déjà cette valeur (comparaison par valeur du champ). */
    static Result depositSecret(File dir, String secret) throws IOException {
        String text = bridgeText(secret);
        ensureDir(dir);
        File register = new File(dir, BRIDGE_JSON);
        if (secret.equals(registeredValue(readSmall(register)))) {
            Files.deleteIfExists(new File(dir, BRIDGE_PENDING).toPath());
            return Result.ALREADY;
        }
        writeAtomic(dir, BRIDGE_PENDING, text);
        return Result.WRITTEN;
    }

    /** Dépose la clé d'appairage (toujours : le serveur la compare lui-même à celle de config.json). */
    static void depositPair(File dir, String key) throws IOException {
        String text = pairText(key);
        ensureDir(dir);
        writeAtomic(dir, PAIR_PENDING, text);
    }

    private static String readSmall(File file) {
        try {
            if (!file.isFile() || file.length() > MAX_REGISTER_BYTES) {
                return null;
            }
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void writeAtomic(File dir, String name, String text) throws IOException {
        Path target = new File(dir, name).toPath();
        Path tmp = new File(dir, "." + name + "." + Long.toHexString(RANDOM.nextLong()) + ".tmp").toPath();
        boolean posix = isPosix(dir);
        FileAttribute<?>[] attrs = posix
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                : new FileAttribute<?>[0];
        try {
            try (FileChannel ch = FileChannel.open(tmp, new java.util.HashSet<>(java.util.Arrays.asList(
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)), attrs)) {
                if (!posix) {
                    ownerOnly(tmp.toFile());
                }
                ByteBuffer data = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
                while (data.hasRemaining()) {
                    ch.write(data);
                }
                ch.force(true);
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Rien de plus à faire : l'erreur d'origine est celle qui compte.
            }
            throw e;
        }
        syncDir(dir);
    }

    /** fsync du dossier, au mieux (impossible sous Windows) : le renommage survit alors à une coupure. */
    private static void syncDir(File dir) {
        try (FileChannel ch = FileChannel.open(dir.toPath(), StandardOpenOption.READ)) {
            ch.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Au mieux seulement.
        }
    }

    private static boolean isPosix(File file) {
        return file.toPath().getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static void ownerOnly(File file) {
        file.setReadable(false, false);
        file.setWritable(false, false);
        file.setExecutable(false, false);
        file.setReadable(true, true);
        file.setWritable(true, true);
        if (file.isDirectory()) {
            file.setExecutable(true, true);
        }
    }
}
