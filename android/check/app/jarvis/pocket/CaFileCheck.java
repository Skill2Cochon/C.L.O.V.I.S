package app.jarvis.pocket;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Banc PC (java pur) de {@link CaFile} : PEM à 64 colonnes, filtre system:/user:, écriture atomique et sans doublon. */
public final class CaFileCheck {
    private static int failures;
    private static final String BEGIN = "-----BEGIN CERTIFICATE-----";
    private static final String END = "-----END CERTIFICATE-----";

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("cafile").toFile();
        try {
            encoding();
            run(root);
        } finally {
            deleteAll(root);
        }
        System.out.println(failures == 0 ? "CaFileCheck OK" : "CaFileCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void encoding() {
        byte[] der = new byte[100];
        for (int i = 0; i < der.length; i++) {
            der[i] = (byte) i;
        }
        String pem = CaFile.pem(der);
        String[] lines = pem.split("\n");
        expect("PEM : en-tête", lines[0].equals(BEGIN));
        expect("PEM : pied", lines[lines.length - 1].equals(END));
        boolean width = true;
        for (int i = 1; i < lines.length - 2; i++) {
            width &= lines[i].length() == 64;
        }
        expect("PEM : lignes pleines de 64 colonnes", width && lines[lines.length - 2].length() <= 64
                && lines[lines.length - 2].length() > 0);
        expect("PEM : se relit", java.util.Base64.getMimeDecoder().decode(
                pem.replace(BEGIN, "").replace(END, "")).length == 100);
        expect("PEM : fin de ligne LF, retour final", !pem.contains("\r") && pem.endsWith("\n"));
    }

    private static void run(File root) throws Exception {
        File target = new File(root, "tls/autorites.pem");
        List<CaFile.Entry> entries = new ArrayList<>();
        entries.add(new CaFile.Entry("system:zz.0", new byte[] {3, 3, 3}));
        entries.add(new CaFile.Entry("user:abc.0", new byte[] {9, 9, 9}));
        entries.add(new CaFile.Entry("system:aa.0", new byte[] {1, 1, 1}));
        entries.add(new CaFile.Entry("autre", new byte[] {8}));
        CaFile.Result r = CaFile.write(target, entries);
        String text = read(target);
        expect("compte : 2 autorités système", r.count == 2 && count(text) == 2);
        expect("écrit la première fois", r.rewritten && target.isFile());
        expect("aucune entrée user: ni autre", !text.contains(CaFile.pem(new byte[] {9, 9, 9}))
                && !text.contains(CaFile.pem(new byte[] {8})));
        expect("ordre stable (alias)", text.indexOf(CaFile.pem(new byte[] {1, 1, 1}))
                < text.indexOf(CaFile.pem(new byte[] {3, 3, 3})));
        expect("aucun reste temporaire", target.getParentFile().list((d, n) -> n.contains(".tmp")).length == 0);
        long stamp = target.lastModified();
        Thread.sleep(30);
        List<CaFile.Entry> reordered = new ArrayList<>(entries);
        Collections.reverse(reordered);
        CaFile.Result same = CaFile.write(target, reordered);
        expect("contenu identique : pas de réécriture", !same.rewritten && same.count == 2
                && target.lastModified() == stamp);
        entries.add(new CaFile.Entry("system:bb.0", new byte[] {5}));
        CaFile.Result changed = CaFile.write(target, entries);
        expect("contenu changé : réécrit", changed.rewritten && changed.count == 3 && count(read(target)) == 3);
        File empty = new File(root, "vide/autorites.pem");
        CaFile.Result none = CaFile.write(empty, new ArrayList<>());
        expect("aucune autorité système : compte 0, rien écrit", none.count == 0 && !none.rewritten && !empty.exists());
        expect("droits : lisible/inscriptible (le 600 réel reste À PROUVER sur le téléphone)", target.canRead() && target.canWrite());
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static int count(String text) {
        int n = 0;
        for (int i = text.indexOf(BEGIN); i >= 0; i = text.indexOf(BEGIN, i + 1)) {
            n++;
        }
        return n;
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
