package app.jarvis.pocket;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Fichier de trace borné (1.39, java.io seulement, banc TraceFileCheck) : une ligne par ajout ; au-delà de
 * {@link #MAX_BYTES}, quand la plus vieille ligne dépasse {@link #MAX_AGE_MS} ou vient du futur (horloge reculée de
 * plus de 24 h), réécriture atomique (fichier
 * temporaire puis remplacement) des lignes récentes, dans la limite de {@link #KEEP_BYTES}. Une ligne illisible est
 * jetée. Les erreurs d'entrée-sortie remontent à l'appelant (RequestLog les avale).
 */
final class TraceFile {
    static final long MAX_BYTES = 256 * 1024;
    static final long KEEP_BYTES = 192 * 1024;
    static final long MAX_AGE_MS = 7L * 24 * 3600 * 1000;
    private static final long DAY_MS = 24L * 3600 * 1000;
    /** À l'élagage : on garde moins que MAX_AGE_MS, pour qu'il ne se relance pas à presque chaque ajout. */
    static final long KEEP_AGE_MS = MAX_AGE_MS - DAY_MS;

    private static final Pattern LINE = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}[+-]\\d{2}:\\d{2} #\\S+ \\+\\d+ms [A-Z]+ \\S.*$");

    private final File file;
    private final LongSupplier wallMs;
    private boolean loaded;
    private long size;
    private long oldestMs;       // heure de la plus vieille ligne, 0 = inconnue

    TraceFile(File file, LongSupplier wallMs) {
        this.file = file;
        this.wallMs = wallMs;
    }

    /** Heure d'une ligne (ms), ou -1 si elle est illisible. */
    static long timeOf(String line) {
        if (line == null || line.length() < 29 || !LINE.matcher(line).matches()) {
            return -1;
        }
        try {
            return OffsetDateTime.parse(line.substring(0, 29)).toInstant().toEpochMilli();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    synchronized void append(String line) throws IOException {
        long time = timeOf(line);
        if (time < 0) {
            return;
        }
        load();
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        long now = wallMs.getAsLong();
        if (oldestMs > 0 && (now - oldestMs > MAX_AGE_MS || oldestMs > now + DAY_MS)
                || size + bytes.length > MAX_BYTES) {
            prune();
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("dossier de trace impossible");
        }
        Files.write(file.toPath(), bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        size += bytes.length;
        if (oldestMs == 0) {
            oldestMs = time;
        }
    }

    /** Lignes lisibles, de la plus ancienne à la plus récente ; vide si le fichier manque ou ne se lit pas. */
    List<String> read() {
        try {
            return readLines();
        } catch (IOException | RuntimeException e) {
            return new ArrayList<>();
        }
    }

    /**
     * Comme {@link #read}, mais une erreur de lecture remonte (fichier absent : liste vide). Lit au plus
     * {@link #MAX_BYTES} octets, ceux de la fin : le fichier n'est jamais chargé en entier.
     */
    private List<String> readLines() throws IOException {
        List<String> out = new ArrayList<>();
        byte[] raw;
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long length = in.length();
            long from = Math.max(0, length - MAX_BYTES);
            raw = new byte[(int) (length - from)];
            in.seek(from);
            in.readFully(raw);
        } catch (NoSuchFileException | java.io.FileNotFoundException e) {
            if (!file.exists()) {
                return out;
            }
            throw e;
        }
        for (String line : new String(raw, StandardCharsets.UTF_8).split("\n")) {
            if (timeOf(line) >= 0) {
                out.add(line);
            }
        }
        return out;
    }

    /** Jette les lignes trop vieilles ou illisibles, puis les plus anciennes jusqu'à {@link #KEEP_BYTES}. */
    synchronized void prune() throws IOException {
        load();
        long now = wallMs.getAsLong();
        List<String> lines = readLines();
        List<String> kept = new ArrayList<>();
        for (String line : lines) {
            long age = now - timeOf(line);
            if (age <= KEEP_AGE_MS && age >= -DAY_MS) { // jette aussi une ligne « du futur » (horloge reculée)
                kept.add(line);
            }
        }
        long total = 0;
        int first = kept.size();
        while (first > 0 && total + kept.get(first - 1).getBytes(StandardCharsets.UTF_8).length + 1 <= KEEP_BYTES) {
            first--;
            total += kept.get(first).getBytes(StandardCharsets.UTF_8).length + 1;
        }
        StringBuilder text = new StringBuilder();
        for (int i = first; i < kept.size(); i++) {
            text.append(kept.get(i)).append('\n');
        }
        File tmp = new File(file.getPath() + ".tmp");
        Files.write(tmp.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        size = total;
        oldestMs = first < kept.size() ? timeOf(kept.get(first)) : 0;
    }

    private void load() throws IOException {
        if (loaded) {
            return;
        }
        List<String> lines = readLines();
        loaded = true;
        size = file.length();
        oldestMs = lines.isEmpty() ? 0 : timeOf(lines.get(0));
    }
}
