package app.clovis.pocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Serveur du pont (java pur, partagé par BridgeService et les bancs). Liaison sur l'adresse de bouclage seulement ;
 * fil `clovis-bridge-accept` puis pool fixe de 4 fils `clovis-bridge-N` (file de 8, au-delà la connexion est
 * fermée) ; une requête par connexion ; lecture bornée à 5 s (15 s pour un gros corps de fond d'écran, un seul à
 * la fois). Ordre de traitement : en-têtes, Host exact et absence d'Origin (403), taille du corps (413), signature
 * et anti-rejeu (401 / 429), puis routeur. Toute réponse est signée.
 * Journal : méthode, route connue, statut, durée, classe d'erreur ; jamais de corps, d'en-tête ni de secret.
 */
final class BridgeServer {
    static final int WORKERS = 4;
    static final int QUEUE = 8;
    static final int BACKLOG = 16;
    static final int READ_TIMEOUT_MS = 5000;
    static final int BIG_BODY_TIMEOUT_MS = 15000;
    static final int BIG_BODY_BYTES = 1024 * 1024;
    static final int MAX_DELAYED = 16;
    /**
     * Corps refusé (413) : lu et jeté jusqu'à cette taille avant de répondre, sinon Linux coupe la connexion (RST)
     * et le client ne voit jamais le 413 signé. Au-delà, pas de vidage : la connexion est fermée après la réponse.
     */
    static final int DRAIN_MAX_BYTES = 256 * 1024;

    /** Journal sans contenu (Log.i sur Android, rien ou stderr dans les bancs). */
    interface Journal {
        void line(String text);
    }

    /** Résultat d'une requête, avant signature : statut, corps, nonce à signer, délai éventuel. */
    static final class Outcome {
        final int status;
        final byte[] body;
        final String nonce;
        final long delayMs;
        final String label;
        final String failure;

        Outcome(int status, byte[] body, String nonce, long delayMs, String label, String failure) {
            this.status = status;
            this.body = body;
            this.nonce = nonce;
            this.delayMs = delayMs;
            this.label = label;
            this.failure = failure;
        }
    }

    private final String host;
    private final int requestedPort;
    private final BridgeAuth auth;
    private final BridgeRouter router;
    private final LongSupplier clock;
    private final Journal journal;
    private final Semaphore bigBody = new Semaphore(1);
    private final AtomicInteger delayed = new AtomicInteger();

    private ServerSocket socket;
    private ThreadPoolExecutor pool;
    private ScheduledThreadPoolExecutor delayer;
    private volatile String expectedHost;

    BridgeServer(String host, int port, BridgeAuth auth, BridgeRouter router, LongSupplier clock, Journal journal) {
        this.host = host;
        this.requestedPort = port;
        this.auth = auth;
        this.router = router;
        this.clock = clock;
        this.journal = journal;
        this.expectedHost = host + ":" + port;
    }

    // ------------------------------------------------------------------ cycle de vie

    /** Lie 127.0.0.1:port (jamais 0.0.0.0) et lance l'acceptation. Port 0 : port libre (bancs). */
    synchronized void start() throws IOException {
        if (socket != null) {
            return;
        }
        InetAddress address = InetAddress.getByName(host);
        if (!address.isLoopbackAddress()) {
            throw new IOException("adresse hors bouclage refusée");
        }
        ServerSocket bound = new ServerSocket(requestedPort, BACKLOG, address);
        if (!bound.getInetAddress().isLoopbackAddress()) {
            bound.close();
            throw new IOException("liaison hors bouclage");
        }
        socket = bound;
        expectedHost = host + ":" + bound.getLocalPort();
        AtomicInteger counter = new AtomicInteger();
        pool = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE),
                r -> daemon(r, "clovis-bridge-" + counter.incrementAndGet()), new ThreadPoolExecutor.AbortPolicy());
        delayer = new ScheduledThreadPoolExecutor(1, r -> daemon(r, "clovis-bridge-delay"));
        Thread accept = daemon(() -> acceptLoop(bound), "clovis-bridge-accept");
        accept.start();
    }

    synchronized void stop() {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException e) {
            journal.line("pont : fermeture (" + e.getClass().getSimpleName() + ")");
        }
        socket = null;
        pool.shutdownNow();
        delayer.shutdownNow();
    }

    synchronized boolean running() {
        return socket != null && !socket.isClosed();
    }

    synchronized int localPort() {
        return socket == null ? -1 : socket.getLocalPort();
    }

    String expectedHost() {
        return expectedHost;
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private void acceptLoop(ServerSocket server) {
        while (!server.isClosed()) {
            Socket client;
            try {
                client = server.accept();
            } catch (IOException e) {
                if (server.isClosed()) {
                    return;
                }
                journal.line("pont : accept en échec (" + e.getClass().getSimpleName() + ")");
                pause();
                continue;
            }
            if (!client.getInetAddress().isLoopbackAddress()) {
                closeQuietly(client);
                continue;
            }
            try {
                pool.execute(() -> serve(client));
            } catch (RejectedExecutionException e) {
                journal.line("pont : connexion refusée (pool plein)");
                closeQuietly(client);
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ une connexion

    private void serve(Socket client) {
        long started = clock.getAsLong();
        Outcome outcome;
        try {
            client.setTcpNoDelay(true);
            DeadlineInput in = new DeadlineInput(client, started + READ_TIMEOUT_MS, clock);
            outcome = process(in);
        } catch (IOException e) {
            closeQuietly(client);   // coupée ou trop lente : aucune réponse
            return;
        } catch (RuntimeException | Error e) {
            // Dernier filet (process rattrape déjà ce qui suit la lecture des en-têtes) : une Error non rattrapée
            // tuerait tout le processus de l'app sur Android (veille, boîte d'envoi, écouteur compris).
            outcome = new Outcome(500, BridgeFormat.error("internal", null), "", 0, "?", e.getClass().getSimpleName());
        }
        Outcome done = outcome;
        if (done.delayMs > 0) {
            if (delayed.incrementAndGet() > MAX_DELAYED) {
                delayed.decrementAndGet();
                closeQuietly(client);
                return;
            }
            try {
                delayer.schedule(() -> {
                    delayed.decrementAndGet();
                    reply(client, done, started);
                }, done.delayMs, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException e) {
                delayed.decrementAndGet();
                closeQuietly(client);
            }
            return;
        }
        reply(client, done, started);
    }

    private void reply(Socket client, Outcome outcome, long started) {
        try {
            OutputStream out = client.getOutputStream();
            out.write(render(outcome));
            out.flush();
            client.shutdownOutput();
        } catch (IOException e) {
            // client parti : rien à faire
        } finally {
            closeQuietly(client);
        }
        journal.line("pont : " + outcome.label + " statut " + outcome.status + " en "
                + (clock.getAsLong() - started) + " ms" + (outcome.failure == null ? "" : " (" + outcome.failure + ")"));
    }

    /** Réponse HTTP complète, signée avec le nonce de la requête (vide s'il manquait). */
    byte[] render(Outcome outcome) {
        return BridgeHttp.response(outcome.status, outcome.body,
                auth.responseSignature(outcome.nonce, outcome.status, outcome.body));
    }

    /** Traite une requête lue sur `in` (socket ou banc). IOException : connexion coupée ou délai dépassé. */
    Outcome process(InputStream in) throws IOException {
        BridgeHttp.Head head;
        try {
            head = BridgeHttp.readHead(in);
        } catch (BridgeHttp.HttpError e) {
            return error(e.code, "", "?");
        }
        String nonce = head.header("x-bridge-nonce");
        nonce = nonce == null ? "" : nonce;
        String label = BridgeRouter.known(head.method, head.path) ? head.method + " " + head.path : "route inconnue";
        if (!expectedHost.equals(head.header("host")) || head.has("origin")) {
            return error("forbidden", nonce, label);
        }
        long length;
        try {
            length = head.contentLength();
        } catch (BridgeHttp.HttpError e) {
            return error(e.code, nonce, label);
        }
        if (length > BridgeRouter.bodyLimit(head.method, head.path)) {
            drain(in, length);
            return error("too_large", nonce, label);
        }
        boolean big = length > BIG_BODY_BYTES;
        if (big && !bigBody.tryAcquire()) {
            return error("rate", nonce, label);
        }
        try {
            if (big && in instanceof DeadlineInput) {
                ((DeadlineInput) in).extend(BIG_BODY_TIMEOUT_MS);
            }
            byte[] body = BridgeHttp.readBody(in, length);
            BridgeAuth.Verdict verdict = auth.check(head.method, head.target, head.header("x-bridge-time"),
                    head.header("x-bridge-nonce"), head.header("x-bridge-sig"), body, clock.getAsLong());
            if (verdict != BridgeAuth.Verdict.OK) {
                long delay = verdict == BridgeAuth.Verdict.THROTTLED ? BridgeAuth.BAD_DELAY_MS : 0;
                return new Outcome(verdict.status, BridgeFormat.error(verdict.code, null), nonce, delay, label, null);
            }
            BridgeRouter.Reply reply = router.route(new BridgeHttp.Request(head, body), nonce);
            return new Outcome(reply.status, reply.body, nonce, 0, label, reply.failure);
        } catch (RuntimeException | Error e) {
            // OutOfMemoryError sur un gros corps ou au décodage d'une image : 500 signé avec le nonce de la requête.
            return new Outcome(500, BridgeFormat.error("internal", null), nonce, 0, label, e.getClass().getSimpleName());
        } finally {
            if (big) {
                bigBody.release();
            }
        }
    }

    /** Lit et jette le corps refusé s'il est assez petit ; délai déjà armé par DeadlineInput. Échec = sans effet. */
    private static void drain(InputStream in, long length) {
        if (length > DRAIN_MAX_BYTES) {
            return;
        }
        byte[] sink = new byte[8192];
        long left = length;
        try {
            while (left > 0) {
                int n = in.read(sink, 0, (int) Math.min(sink.length, left));
                if (n < 0) {
                    return;
                }
                left -= n;
            }
        } catch (IOException e) {
            // client lent ou parti : on répond quand même, la fermeture suit
        }
    }

    private static Outcome error(String code, String nonce, String label) {
        return new Outcome(BridgeFormat.statusOf(code), BridgeFormat.error(code, null), nonce, 0, label, null);
    }

    private static void closeQuietly(Socket client) {
        try {
            client.close();
        } catch (IOException e) {
            // déjà fermée
        }
    }

    /** Flux de lecture à échéance totale (pas seulement par lecture) : un client lent ne garde pas un fil. */
    static final class DeadlineInput extends InputStream {
        private final Socket socket;
        private final InputStream in;
        private final LongSupplier clock;
        private final long opened;
        private long deadline;

        DeadlineInput(Socket socket, long deadline, LongSupplier clock) throws IOException {
            this.socket = socket;
            this.in = new java.io.BufferedInputStream(socket.getInputStream(), 8192);
            this.clock = clock;
            this.deadline = deadline;
            this.opened = deadline - READ_TIMEOUT_MS;
        }

        void extend(int totalMs) {
            deadline = Math.max(deadline, opened + totalMs);
        }

        private void arm() throws IOException {
            long left = deadline - clock.getAsLong();
            if (left <= 0) {
                throw new SocketTimeoutException("délai de lecture");
            }
            socket.setSoTimeout((int) Math.min(left, Integer.MAX_VALUE));
        }

        @Override
        public int read() throws IOException {
            arm();
            return in.read();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            arm();
            return in.read(buffer, offset, length);
        }
    }
}
