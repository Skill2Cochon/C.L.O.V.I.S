package app.jarvis.pocket;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static app.jarvis.pocket.HandoffFiles.attrs;
import static app.jarvis.pocket.HandoffFiles.children;
import static app.jarvis.pocket.HandoffFiles.isDir;

/**
 * Lectures bornées du dossier d'essai et du dossier d'arrivée (cahier passation § 5.4, § 4.4) : présence de données
 * d'essai (noms et seul champ `onboarding_done`), nombre d'entrées d'un JSON. Java pur, jamais un lien suivi.
 */
final class HandoffInspect {
    /** Au-delà, le nombre d'entrées d'un JSON n'est pas relevé (comme COUNT_MAX du serveur). */
    static final long COUNT_MAX = 4L * 1024 * 1024;
    /** Lecture du seul champ `onboarding_done` : la configuration plus grosse = champ non lu. */
    static final long CONFIG_MAX = 1024L * 1024;

    private HandoffInspect() {
    }

    /** Critères § 5.4 par présence seulement, et lecture du seul champ `onboarding_done` (taille bornée). */
    static boolean hasEssaiData(Path jarvis) {
        if (!isDir(jarvis)) {
            return false;
        }
        List<String> names = new ArrayList<>();
        try {
            for (Path child : children(jarvis)) {
                String name = child.getFileName().toString();
                names.add(name);
                for (Path day : "journal".equals(name) && isDir(child) ? children(child) : new ArrayList<Path>()) {
                    names.add("journal/" + day.getFileName());
                }
            }
        } catch (IOException e) {
            // dossier illisible : on juge sur ce qui a été vu
        }
        Object root = readJson(jarvis.resolve("config.json"), CONFIG_MAX);
        Object value = root instanceof Map ? ((Map<?, ?>) root).get("onboarding_done") : null;
        return HandoffPlan.trialHasData(names, value instanceof String ? (String) value : null);
    }

    /** Entrées de premier niveau d'un JSON objet ou liste ; trop gros, illisible, absent (ou {@code file} null) : -1. */
    static int counts(Path file) {
        Object root = readJson(file, COUNT_MAX);
        return root instanceof Map ? ((Map<?, ?>) root).size() : root instanceof List ? ((List<?>) root).size() : -1;
    }

    /** JSON d'un fichier ordinaire de taille bornée ; null si absent, trop gros, lien ou illisible. */
    private static Object readJson(Path file, long max) {
        BasicFileAttributes a = file == null ? null : attrs(file);
        try {
            return a != null && a.isRegularFile() && a.size() <= max ? BridgeJson.parse(Files.readAllBytes(file)) : null;
        } catch (IOException | BridgeJson.ParseError e) {
            return null;
        }
    }
}
