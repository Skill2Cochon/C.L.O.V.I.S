package app.clovis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Banc Java pur de {@link LicenseCatalog} (aucune dépendance Android). */
public final class LicenseCatalogCheck {
    private static int ok = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("ECHEC : " + label);
        }
        ok++;
    }

    public static void main(String[] args) {
        check(LicenseCatalog.order(null, "Avis").isEmpty(), "liste nulle");
        check(LicenseCatalog.order(Collections.emptyList(), "Avis").isEmpty(), "liste vide");

        check(!LicenseCatalog.isReadableFile(null), "null rejeté");
        check(!LicenseCatalog.isReadableFile(""), "vide rejeté");
        check(!LicenseCatalog.isReadableFile("python"), "dossier rejeté");
        check(!LicenseCatalog.isReadableFile("../secret.txt"), "traversée .. rejetée");
        check(!LicenseCatalog.isReadableFile("a/b.txt"), "slash rejeté");
        check(!LicenseCatalog.isReadableFile("a\\b.txt"), "antislash rejeté");
        check(!LicenseCatalog.isReadableFile(".hidden.txt"), "fichier caché rejeté");
        check(LicenseCatalog.isReadableFile("LICENSE-Clovis.txt"), "txt accepté");
        check(LicenseCatalog.isReadableFile("THIRD-PARTY-NOTICES.md"), "md accepté");

        List<LicenseCatalog.Entry> entries = LicenseCatalog.order(Arrays.asList(
                "vosk-COPYING.txt",
                "python",
                "THIRD-PARTY-NOTICES.md",
                "Apache-2.0.txt",
                "LICENSE-Clovis.txt",
                "Apache-2.0.txt",
                "../evil.txt",
                "custom_lib.txt"
        ), "Avis de composants tiers");

        check(entries.size() == 5, "5 entrées uniques et lisibles");
        check(LicenseCatalog.CLOVIS_FILE.equals(entries.get(0).file), "Clovis en 1er");
        check("Clovis (Apache-2.0)".equals(entries.get(0).title), "titre Clovis");
        check(LicenseCatalog.NOTICES_FILE.equals(entries.get(1).file), "Avis tiers en 2e");
        check("Avis de composants tiers".equals(entries.get(1).title), "titre avis traduit");
        check("Apache-2.0.txt".equals(entries.get(2).file), "Apache avant custom");
        check("custom_lib.txt".equals(entries.get(3).file), "custom avant Vosk");
        check("custom lib".equals(entries.get(3).title), "titre générique propre");
        check("vosk-COPYING.txt".equals(entries.get(4).file), "Vosk en dernier");

        check("Third-party notices".equals(LicenseCatalog.titleOf(LicenseCatalog.NOTICES_FILE, "")), "repli avis vide");

        check("".equals(LicenseCatalog.clip(null, 50, "tronqué")), "clip null");
        check("abc".equals(LicenseCatalog.clip("abc", 50, "tronqué")), "clip court inchangé");
        String cut = LicenseCatalog.clip("0123456789abcdefghij", 16, "(tronqué)");
        check(cut.startsWith("0123456789abcdef") && cut.endsWith("\n\n(tronqué)"), "clip long avec note");

        System.out.println("LicenseCatalogCheck : " + ok + " contrôles réussis");
    }
}
