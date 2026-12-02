package app.jarvis.pocket;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/** Banc PC (java pur) de {@link PendingFiles} : contenu exact, atomicité, aucun temporaire, comparaison par valeur, droits. */
public final class PendingFilesCheck {
    private static int failures;
    private static final String VAL_A = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-aBcDe";
    private static final String VAL_B = "ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210-_zYxWv";

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("pending").toFile();
        try {
            formats();
            content(root);
            atomic(root);
            byValue(root);
            directory(root);
        } finally {
            deleteAll(root);
        }
        System.out.println(failures == 0 ? "PendingFilesCheck OK" : "PendingFilesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void formats() {
        expect("format du secret : une ligne JSON + LF",
                PendingFiles.bridgeText(VAL_A).equals("{\"secret\": \"" + VAL_A + "\"}\n"));
        expect("format de la clé : une ligne JSON + LF",
                PendingFiles.pairText(VAL_A).equals("{\"pair_key\": \"" + VAL_A + "\"}\n"));
        expect("secret : 43 car. ou 43 + « = » acceptés", PendingFiles.validSecret(VAL_A) && PendingFiles.validSecret(VAL_A + "="));
        expect("secret : trop court, guillemet, nul refusés", !PendingFiles.validSecret("abc") && !PendingFiles.validSecret(null)
                && !PendingFiles.validSecret(VAL_A.substring(1) + "\"") && !PendingFiles.validSecret(VAL_A + "\n"));
        expect("clé : 43 car. exactement, pas de « = »", PendingFiles.validKey(VAL_A) && !PendingFiles.validKey(VAL_A + "="));
        boolean refused = false;
        try {
            PendingFiles.bridgeText("x\", \"y\": \"z");
        } catch (IllegalArgumentException e) {
            refused = !String.valueOf(e.getMessage()).contains("x");
        }
        expect("valeur mal formée refusée sans la citer", refused);
    }

    private static void content(File root) throws Exception {
        File dir = new File(root, "home/.jarvis");
        PendingFiles.Result r = PendingFiles.depositSecret(dir, VAL_A);
        File f = new File(dir, PendingFiles.BRIDGE_PENDING);
        expect("secret : écrit", r == PendingFiles.Result.WRITTEN && f.isFile());
        expect("secret : contenu exact", read(f).equals("{\"secret\": \"" + VAL_A + "\"}\n"));
        expect("secret : nom du fichier", PendingFiles.BRIDGE_PENDING.equals("bridge.pending.json"));
        PendingFiles.depositPair(dir, VAL_B);
        File p = new File(dir, PendingFiles.PAIR_PENDING);
        expect("clé : contenu exact", read(p).equals("{\"pair_key\": \"" + VAL_B + "\"}\n") && p.getName().equals("pair.pending.json"));
        PendingFiles.depositPair(dir, VAL_A);
        expect("clé : remplace l'ancien dépôt", read(p).equals("{\"pair_key\": \"" + VAL_A + "\"}\n"));
        expect("aucun temporaire restant", leftovers(dir) == 0);
        expect("droits 600 si POSIX", !posix(dir) || perms(f).equals("rw-------") && perms(p).equals("rw-------"));
    }

    private static void atomic(File root) throws Exception {
        File dir = new File(root, "atom/.jarvis");
        PendingFiles.depositSecret(dir, VAL_A);
        File f = new File(dir, PendingFiles.BRIDGE_PENDING);
        // Échec : la cible est un dossier non vide, le renommage ne peut pas aboutir.
        File blocked = new File(dir, PendingFiles.PAIR_PENDING);
        expect("préparation : dossier à la place du dépôt", blocked.mkdirs() && new File(blocked, "x").createNewFile());
        boolean failed = false;
        try {
            PendingFiles.depositPair(dir, VAL_A);
        } catch (IOException e) {
            failed = !e.toString().contains(VAL_A);
        }
        expect("échec de renommage : exception sans la valeur", failed);
        expect("échec : temporaire effacé", leftovers(dir) == 0);
        expect("échec : l'autre dépôt intact", read(f).equals(PendingFiles.bridgeText(VAL_A)));
        // Un ancien contenu n'est jamais vu à moitié : après remplacement, le fichier est entier.
        PendingFiles.depositSecret(dir, VAL_B);
        expect("remplacement : contenu entier du nouveau", read(f).equals(PendingFiles.bridgeText(VAL_B)));
        expect("remplacement : aucun temporaire", leftovers(dir) == 0);
    }

    private static void byValue(File root) throws Exception {
        File dir = new File(root, "val/.jarvis");
        dir.mkdirs();
        File reg = new File(dir, PendingFiles.BRIDGE_JSON);
        // Même valeur, mise en forme différente : comparaison par valeur du champ « secret ».
        Files.write(reg.toPath(), ("{ \"secret\":\"" + VAL_A + "\" , \"autre\": 1 }\r\n").getBytes(StandardCharsets.UTF_8));
        Files.write(new File(dir, PendingFiles.BRIDGE_PENDING).toPath(), "vieux".getBytes(StandardCharsets.UTF_8));
        PendingFiles.Result r = PendingFiles.depositSecret(dir, VAL_A);
        expect("déjà adopté (même valeur) : pas de dépôt", r == PendingFiles.Result.ALREADY);
        expect("déjà adopté : dépôt resté là effacé", !new File(dir, PendingFiles.BRIDGE_PENDING).exists());
        expect("déjà adopté : bridge.json non touché", read(reg).contains("\"autre\""));
        PendingFiles.Result d = PendingFiles.depositSecret(dir, VAL_B);
        expect("valeur différente : dépôt fait", d == PendingFiles.Result.WRITTEN
                && read(new File(dir, PendingFiles.BRIDGE_PENDING)).equals(PendingFiles.bridgeText(VAL_B)));
        Files.write(reg.toPath(), "pas du json".getBytes(StandardCharsets.UTF_8));
        expect("bridge.json illisible : dépôt fait", PendingFiles.depositSecret(dir, VAL_A) == PendingFiles.Result.WRITTEN);
        Files.write(reg.toPath(), ("{\"secret\": \"" + VAL_A.substring(0, 42) + "x\"}\n").getBytes(StandardCharsets.UTF_8));
        expect("valeur voisine (1 caractère) : dépôt fait", PendingFiles.depositSecret(dir, VAL_A) == PendingFiles.Result.WRITTEN);
        expect("valeur lue dans bridge.json", PendingFiles.registeredValue("{\"secret\": \"" + VAL_A + "\"}\n").equals(VAL_A)
                && PendingFiles.registeredValue("{}") == null && PendingFiles.registeredValue(null) == null);
    }

    private static void directory(File root) throws Exception {
        File dir = new File(root, "dir/home/.jarvis");
        PendingFiles.ensureDir(dir);
        expect("dossier créé avec ses parents", dir.isDirectory());
        expect("dossier 700 si POSIX", !posix(dir) || perms(dir).equals("rwx------"));
        PendingFiles.ensureDir(dir);
        expect("dossier déjà là : sans effet", dir.isDirectory());
        File file = new File(root, "fichier");
        Files.write(file.toPath(), new byte[] {1});
        boolean failed = false;
        try {
            PendingFiles.ensureDir(file);
        } catch (IOException e) {
            failed = true;
        }
        expect("un fichier à la place du dossier : exception", failed);
    }

    private static boolean posix(File f) {
        return f.toPath().getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static String perms(File f) throws IOException {
        Set<PosixFilePermission> p = Files.getPosixFilePermissions(f.toPath());
        StringBuilder s = new StringBuilder();
        PosixFilePermission[] all = PosixFilePermission.values();
        String letters = "rwxrwxrwx";
        // L'énumération va de OWNER_READ à OTHERS_EXECUTE, dans l'ordre rwx rwx rwx.
        for (int i = 0; i < all.length; i++) {
            s.append(p.contains(all[i]) ? letters.charAt(i) : '-');
        }
        return s.toString();
    }

    private static int leftovers(File dir) {
        String[] names = dir.list((d, n) -> n.startsWith(".") || n.contains(".tmp"));
        return names == null ? 0 : names.length;
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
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
