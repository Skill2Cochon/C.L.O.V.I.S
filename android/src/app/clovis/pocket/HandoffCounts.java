package app.clovis.pocket;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Lignes de comptage du dossier d'arrivée (cahier passation § 4.4, § 10), dans la forme de handoff_files.describe : nom de
 * la liste blanche de premier niveau, taille, nombre d'entrées ; journal et topo : nombre et octets ; empreinte des
 * réglages. Java pur : la ligne part vers le consommateur donné (le journal Android côté app). Jamais un nom de
 * {@code journal/}, une valeur, un secret ni un chemin.
 */
final class HandoffCounts {
    private HandoffCounts() {
    }

    static void log(HandoffStore store, String google, Consumer<String> out) {
        long journalDays = 0;
        long journalBytes = 0;
        long topoFiles = 0;
        long topoBytes = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(store.passation())) {
            List<Path> children = new ArrayList<>();
            for (Path child : stream) {
                children.add(child);
            }
            children.sort(null);
            for (Path child : children) {
                String name = child.getFileName().toString();
                BasicFileAttributes a = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (a.isRegularFile() && HandoffPlan.TOP_FILES.contains(name)) {
                    out.accept(HandoffPlan.countLine(name, a.size(), store.counts(name)));   // nom de la liste blanche seulement
                } else if (a.isDirectory() && "journal".equals(name)) {
                    long[] sum = sumOf(child);
                    journalDays = sum[0];
                    journalBytes = sum[1];
                } else if (a.isDirectory() && "topo".equals(name)) {
                    long[] sum = sumOf(child);
                    topoFiles = sum[0];
                    topoBytes = sum[1];
                }
            }
        } catch (IOException e) {
            out.accept("passation : comptes illisibles (" + e.getClass().getSimpleName() + ")");
        }
        if (journalDays > 0) {
            out.accept(HandoffPlan.journalLine(journalDays, journalBytes));
        }
        if (topoFiles > 0) {
            out.accept(HandoffPlan.topoLine(topoFiles, topoBytes));
        }
        String digest = store.settingsDigest12();
        if (digest != null) {
            out.accept(HandoffPlan.settingsLine(digest));
        }
        String googleLine = HandoffPlan.googleLine(google);
        if (googleLine != null) {
            out.accept(googleLine);
        }
    }

    /** {nombre de fichiers ordinaires, octets} d'un sous-dossier ; jamais un nom. */
    private static long[] sumOf(Path dir) throws IOException {
        long files = 0;
        long bytes = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                BasicFileAttributes a = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (a.isRegularFile()) {
                    files++;
                    bytes += a.size();
                }
            }
        }
        return new long[] {files, bytes};
    }
}
