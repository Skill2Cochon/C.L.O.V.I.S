package app.jarvis.pocket;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * `Fs` java.nio du banc {@link HandoffImportCheck} : chaque geste compte pour la mort simulée de {@link HandoffWorld} ; une
 * panne persistante du disque ({@code world.fsFault}) peut le refuser. Les gestes marquants laissent une trace dans
 * {@code world.events} (marqueur posé, mise en place, marqueur effacé). Données factices seulement.
 */
final class HandoffDeathFs extends HandoffKit.NioFs {
    private final HandoffWorld world;
    private final List<Fs.Out> opened = new ArrayList<>();

    HandoffDeathFs(HandoffWorld world) {
        this.world = world;
    }

    void closeAll() {
        for (Fs.Out out : opened) {
            try {
                out.close();
            } catch (IOException e) {
                // déjà fermé
            }
        }
    }

    private void gate(String op) throws IOException {
        world.tick();
        if (world.fsFault.test(op)) {
            throw new IOException("panne simulée");
        }
    }

    @Override
    public Fs.Out create600(Path file) throws IOException {
        gate("create600 " + file.getFileName());
        if (file.getFileName().toString().equals(".complet")) {
            world.events.add("marker");
        }
        final Fs.Out inner = super.create600(file);
        opened.add(inner);
        return new Fs.Out() {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                inner.write(b, off, len);
            }

            @Override
            public void sync() throws IOException {
                gate("sync");
                inner.sync();
            }

            @Override
            public void close() throws IOException {
                inner.close();
            }
        };
    }

    @Override
    public void syncDir(Path dir) throws IOException {
        gate("syncDir " + dir.getFileName());
        super.syncDir(dir);
    }

    @Override
    public void rename(Path from, Path to) throws IOException {
        if (from.getFileName().toString().equals(HandoffStore.STAGE) && to.getFileName().toString().equals(HandoffStore.LIVE)) {
            world.events.add("place-try");
        }
        gate("rename " + from.getFileName() + " " + to.getFileName());
        if (from.getFileName().toString().equals(HandoffStore.STAGE) && to.getFileName().toString().equals(HandoffStore.LIVE)) {
            world.events.add("place");
        }
        super.rename(from, to);
    }

    @Override
    public void mkdir700(Path dir) throws IOException {
        gate("mkdir700");
        super.mkdir700(dir);
    }

    @Override
    public void delete(Path file) throws IOException {
        gate("delete " + file.getFileName());
        if (file.getFileName().toString().equals(".complet") && file.getParent().getFileName().toString().equals(HandoffStore.LIVE)) {
            world.events.add("unmark");
        }
        super.delete(file);
    }
}
