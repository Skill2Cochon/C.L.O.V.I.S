package app.jarvis.pocket;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Transcripteur de l'écoute muette (1.36, lot 3b) : une tranche à la fois, calculée sur l'{@code executor} (jamais sur le
 * fil du micro ni sur celui de la boucle). Le moteur ({@link Engine}) décode une tranche entière SANS toucher à l'anneau
 * de la dictée (deux fils ne partagent donc jamais d'état). Java pur. {@link #cancel()} rend le résultat d'une tranche
 * en cours caduc : il porte la génération de son départ, et {@link #poll()} jette tout résultat d'une autre génération.
 * Aucun texte n'est journalisé ; l'audio d'une tranche n'est gardé que le temps du calcul.
 */
final class ListenTranscriber implements ListenPorts.Transcriber {
    /** Décodage d'une tranche complète (Parakeet) ; aucun état partagé avec la dictée. */
    interface Engine {
        String decode(short[] pcm) throws IOException;
    }

    private static final class Stamped {
        final int generation;
        final ListenPorts.Done done;

        Stamped(int generation, ListenPorts.Done done) {
            this.generation = generation;
            this.done = done;
        }
    }

    private final Supplier<Engine> engine;
    private final Executor executor;
    private final AtomicReference<Stamped> result = new AtomicReference<>();
    private volatile int generation;
    private volatile boolean busy;

    ListenTranscriber(Supplier<Engine> engine, Executor executor) {
        this.engine = engine;
        this.executor = executor;
    }

    @Override
    public void start(ListenPorts.Slice slice) {
        if (busy || slice == null) {
            return;
        }
        busy = true;
        final int mine = ++generation;
        try {
            executor.execute(() -> compute(mine, slice));
        } catch (RuntimeException e) {
            busy = false;
            result.set(new Stamped(mine, new ListenPorts.Done(slice, "", false)));
        }
    }

    @Override
    public ListenPorts.Done poll() {
        Stamped s = result.getAndSet(null);
        if (s == null || s.generation != generation) {
            return null;
        }
        busy = false;
        return s.done;
    }

    @Override
    public void cancel() {
        generation++;
        result.set(null);
        busy = false;
    }

    private void compute(int mine, ListenPorts.Slice slice) {
        String text = "";
        boolean ok = false;
        try {
            Engine e = engine.get();
            if (e != null && mine == generation) {
                String t = e.decode(slice.pcm);
                text = t == null ? "" : t.trim();
                ok = true;
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            text = "";
            ok = false;
        }
        if (mine == generation) {
            result.set(new Stamped(mine, new ListenPorts.Done(slice, text, ok)));
        }
    }
}
