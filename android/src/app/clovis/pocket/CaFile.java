package app.clovis.pocket;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;

/**
 * Autorités TLS du système en PEM pour Python (1.69, cahier § 3.4) : seules les entrées « system: » d'AndroidCAStore
 * (jamais celles de l'utilisateur, comme network_security_config.xml). Écriture atomique, droits 600, réécrite seulement si
 * l'empreinte du contenu change. Aucun import android.* : le magasin est passé en argument.
 */
final class CaFile {
    static final String SYSTEM_PREFIX = "system:";
    private static final String BEGIN = "-----BEGIN CERTIFICATE-----";
    private static final String END = "-----END CERTIFICATE-----";
    private static final int COLUMNS = 64;

    /** Une autorité : alias du magasin et certificat en DER. */
    static final class Entry {
        final String alias;
        final byte[] der;

        Entry(String alias, byte[] der) {
            this.alias = alias;
            this.der = der.clone();
        }
    }

    /** Nombre d'autorités système et indication d'écriture. */
    static final class Result {
        final int count;
        final boolean rewritten;

        Result(int count, boolean rewritten) {
            this.count = count;
            this.rewritten = rewritten;
        }
    }

    private CaFile() {
    }

    /** Lit toutes les entrées de certificats d'un magasin chargé (AndroidCAStore sur le téléphone). */
    static List<Entry> entriesOf(KeyStore store) throws java.security.KeyStoreException, CertificateEncodingException {
        List<Entry> out = new ArrayList<>();
        Enumeration<String> aliases = store.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            Certificate cert = store.getCertificate(alias);
            if (cert != null) {
                out.add(new Entry(alias, cert.getEncoded()));
            }
        }
        return out;
    }

    /** Un certificat DER en PEM, lignes de 64 colonnes, fin de ligne LF. */
    static String pem(byte[] der) {
        String body = Base64.getMimeEncoder(COLUMNS, new byte[] {'\n'}).encodeToString(der);
        return BEGIN + "\n" + body + "\n" + END + "\n";
    }

    /** Écrit les seules entrées « system: » (triées par alias) ; ne réécrit pas un contenu identique. */
    static Result write(File target, List<Entry> entries) throws IOException {
        List<Entry> system = new ArrayList<>();
        for (Entry e : entries) {
            if (e.alias.startsWith(SYSTEM_PREFIX)) {
                system.add(e);
            }
        }
        if (system.isEmpty()) {
            return new Result(0, false);
        }
        Collections.sort(system, Comparator.comparing((Entry e) -> e.alias));
        StringBuilder text = new StringBuilder();
        for (Entry e : system) {
            text.append(pem(e.der));
        }
        byte[] bytes = text.toString().getBytes(StandardCharsets.US_ASCII);
        if (target.isFile() && Arrays.equals(fingerprint(Files.readAllBytes(target.toPath())), fingerprint(bytes))) {
            return new Result(system.size(), false);
        }
        File dir = target.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("dossier des autorités impossible");
        }
        File tmp = new File(dir, target.getName() + ".tmp");
        Files.write(tmp.toPath(), bytes);
        restrictToOwner(tmp);
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return new Result(system.size(), true);
    }

    /** Droits 600 : rien pour les autres, lecture et écriture pour le propriétaire. */
    private static void restrictToOwner(File file) {
        file.setReadable(false, false);
        file.setWritable(false, false);
        file.setExecutable(false, false);
        file.setReadable(true, true);
        file.setWritable(true, true);
    }

    private static byte[] fingerprint(byte[] content) throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 absent", e);
        }
    }
}
