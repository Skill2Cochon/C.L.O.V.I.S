package app.clovis.pocket;

/** Banc PC (java pur) de {@link CaptureName} : seul le nom de capture Clovis est admis, signature PNG, purge à 30 min. */
public final class CaptureNameCheck {
    private static int failures;

    public static void main(String[] args) {
        expect("nom de capture admis", CaptureName.valid("clovis-capture-20261114-213005.png"));
        expect("chemin refusé", !CaptureName.valid("../clovis-capture-20261114-213005.png")
                && !CaptureName.valid("Clovis/clovis-capture-20261114-213005.png"));
        expect("autre extension refusée", !CaptureName.valid("clovis-capture-20261114-213005.jpg"));
        expect("chiffres manquants refusés", !CaptureName.valid("clovis-capture-2026111-213005.png"));
        expect("autre fichier refusé", !CaptureName.valid("photo-vacances.png") && !CaptureName.valid(null)
                && !CaptureName.valid(""));
        expect("suffixe ajouté par MediaStore refusé", !CaptureName.valid("clovis-capture-20261114-213005 (1).png"));
        expect("retour à la ligne refusé", !CaptureName.valid("clovis-capture-20261114-213005.png\n"));

        byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0};
        expect("signature PNG reconnue", CaptureName.isPng(png));
        expect("JPEG refusé", !CaptureName.isPng(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0, 0, 0, 0, 0, 0}));
        expect("trop court refusé", !CaptureName.isPng(new byte[]{(byte) 0x89, 'P'}) && !CaptureName.isPng(null));
        expect("taille 12 Mo admise", CaptureName.validSize(CaptureName.MAX_BYTES));
        expect("taille > 12 Mo ou nulle refusée", !CaptureName.validSize(CaptureName.MAX_BYTES + 1L)
                && !CaptureName.validSize(0) && !CaptureName.validSize(-1));

        long now = 1_800_000_000L;
        String name = "clovis-capture-20261114-213005.png";
        expect("capture de 31 min purgée", CaptureName.shouldPurge(name, now - 31 * 60, now));
        expect("capture de 29 min gardée", !CaptureName.shouldPurge(name, now - 29 * 60, now));
        expect("capture de 30 min pile gardée", !CaptureName.shouldPurge(name, now - 30 * 60, now));
        expect("autre fichier jamais purgé", !CaptureName.shouldPurge("photo.png", now - 99999, now));

        System.out.println(failures == 0 ? "CaptureNameCheck OK" : "CaptureNameCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
