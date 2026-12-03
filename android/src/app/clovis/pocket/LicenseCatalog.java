package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Classement et mise en forme de la liste des licences embarquées dans `assets/licences/`.
 * Classe pure Java (aucun import Android), vérifiée par {@code LicenseCatalogCheck}.
 */
final class LicenseCatalog {
    static final String CLOVIS_FILE = "LICENSE-Clovis.txt";
    static final String NOTICES_FILE = "THIRD-PARTY-NOTICES.md";
    static final int MAX_DISPLAY_CHARS = 120_000;

    private static final Map<String, String> KNOWN_TITLES = buildKnownTitles();

    private LicenseCatalog() {
    }

    static final class Entry {
        final String file;
        final String title;

        Entry(String file, String title) {
            this.file = file;
            this.title = title;
        }
    }

    private static Map<String, String> buildKnownTitles() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(CLOVIS_FILE, "Clovis (Apache-2.0)");
        m.put("Apache-2.0.txt", "Apache License 2.0");
        m.put("CC-BY-4.0.txt", "Creative Commons CC BY 4.0");
        m.put("CC-BY-NC-SA-4.0.txt", "Creative Commons CC BY-NC-SA 4.0");
        m.put("cpython-3.14-LICENSE.txt", "CPython 3.14 (PSF-2.0)");
        m.put("jna-LICENSE.txt", "JNA (Apache-2.0)");
        m.put("onnxruntime-LICENSE.txt", "ONNX Runtime (MIT)");
        m.put("onnxruntime-ThirdPartyNotices.txt", "ONNX Runtime (Third-Party Notices)");
        m.put("openssl-LICENSE.txt", "OpenSSL (Apache-2.0)");
        m.put("openwakeword-LICENSE.txt", "openWakeWord");
        m.put("sherpa-onnx-LICENSE.txt", "sherpa-onnx (Apache-2.0)");
        m.put("vosk-COPYING.txt", "Vosk (Apache-2.0)");
        m.put("wespeaker-campplus-NOTICE.txt", "WeSpeaker CAM++ (CC BY 4.0)");
        return Collections.unmodifiableMap(m);
    }

    /** Vrai seulement pour un nom de fichier simple `.txt` ou `.md` sans traversée de chemin. */
    static boolean isReadableFile(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..") || name.startsWith(".")) {
            return false;
        }
        String low = name.toLowerCase(Locale.ROOT);
        return low.endsWith(".txt") || low.endsWith(".md");
    }

    /** Titre lisible pour un fichier de licence. */
    static String titleOf(String file, String noticesTitle) {
        if (NOTICES_FILE.equals(file)) {
            return (noticesTitle != null && !noticesTitle.trim().isEmpty()) ? noticesTitle.trim() : "Third-party notices";
        }
        String known = KNOWN_TITLES.get(file);
        if (known != null) {
            return known;
        }
        int dot = file.lastIndexOf('.');
        String stem = dot > 0 ? file.substring(0, dot) : file;
        return stem.replace('-', ' ').replace('_', ' ').trim();
    }

    /**
     * Trie la liste : Clovis d'abord, les avis tiers en second, puis chaque licence par ordre alphabétique de titre.
     * Les doublons et entrées non lisibles sont écartés.
     */
    static List<Entry> order(List<String> files, String noticesTitle) {
        if (files == null || files.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> unique = new ArrayList<>();
        for (String name : files) {
            if (isReadableFile(name) && !unique.contains(name)) {
                unique.add(name);
            }
        }
        List<Entry> out = new ArrayList<>(unique.size());
        if (unique.remove(CLOVIS_FILE)) {
            out.add(new Entry(CLOVIS_FILE, titleOf(CLOVIS_FILE, noticesTitle)));
        }
        if (unique.remove(NOTICES_FILE)) {
            out.add(new Entry(NOTICES_FILE, titleOf(NOTICES_FILE, noticesTitle)));
        }
        List<Entry> rest = new ArrayList<>(unique.size());
        for (String name : unique) {
            rest.add(new Entry(name, titleOf(name, noticesTitle)));
        }
        Collections.sort(rest, Comparator.comparing(e -> e.title.toLowerCase(Locale.ROOT)));
        out.addAll(rest);
        return out;
    }

    /** Borne les textes très longs pour préserver la fluidité d'affichage dans la boîte native. */
    static String clip(String text, int maxChars, String truncatedNote) {
        if (text == null) {
            return "";
        }
        int cap = Math.max(16, maxChars);
        if (text.length() <= cap) {
            return text;
        }
        String suffix = (truncatedNote != null && !truncatedNote.isEmpty()) ? "\n\n" + truncatedNote : "";
        return text.substring(0, cap).trim() + suffix;
    }
}
