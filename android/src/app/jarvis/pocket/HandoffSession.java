package app.jarvis.pocket;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Passation des données, le déroulé côté app (java pur, aucune classe Android ; cahier
 * notes internes § 4.4, § 4.5). Transport, horloge, aléa et place libre sont INJECTÉS : le banc leur
 * donne un faux serveur en mémoire, l'app un client HTTP vers 127.0.0.1:8765 (lot suivant).
 * Déroulé : `open` (délai 180 s : le serveur attend 2 s puis hache tout) ; contrôle de place (2 × total) AVANT le premier
 * morceau ; relecture des fichiers déjà là ; morceaux de 1 Mio (fichier vide : aucun morceau, créé vide) ; verifyAll ;
 * `finish`. La session ne marque RIEN : elle rend le manifeste et c'est l'appelant (HandoffFlow) qui pose `.complet`, APRÈS
 * l'attente du port libre (cahier § 4.5 : port libre, puis `.complet`, puis mise en place). Chaque requête a un nonce NEUF et une heure NEUVE, et n'est JAMAIS renvoyée. Toute réponse non
 * signée, mal signée (formule « handoff-resp », chemin et nonce de NOTRE requête), de taille ou de statut inattendus est
 * un échec à raison codée. Après un `open` réussi suivi d'un échec : `abort` = un `finish` à zéros (le serveur répond 409
 * puis s'arrête : c'est ce qui libère Termux), son résultat est ignoré. Aucune écriture de journal ici : la raison codée,
 * jamais un nom de fichier, est rendue à l'appelant.
 */
final class HandoffSession {
    static final int OPEN_TIMEOUT_MS = 180_000;
    static final int CHUNK_TIMEOUT_MS = 30_000;
    static final int FINISH_TIMEOUT_MS = 60_000;
    /** Taille maximale d'une réponse : le transport refuse au-delà (IOException) ; l'open le plus gros reste très en dessous. */
    static final int MAX_REPLY = 2 * 1024 * 1024;
    static final int MAX_FINISH_REPLY = 4096;
    static final String ZEROS = "0000000000000000000000000000000000000000000000000000000000000000";

    /** Raisons codées (mots courts, jamais un nom de fichier ni une valeur lue). */
    static final String REASON_RANDOM = "aleatoire";
    static final String REASON_NET = "reseau";
    static final String REASON_SIGNATURE = "signature";
    static final String REASON_STATUS = "statut";
    static final String REASON_SIZE = "taille";
    static final String REASON_OPEN = "open";
    static final String REASON_SPACE = HandoffPlan.REASON_SPACE;
    static final String REASON_DISK = "disque";
    static final String REASON_DIGEST = "empreinte";
    static final String REASON_VERIFY = "verif";
    static final String REASON_FINISH = "finish";

    private static final Pattern HEX32 = Pattern.compile("[0-9a-f]{32}");

    /** Réponse reçue : statut, valeur de X-Handoff-Sig (null si absent), corps borné. */
    static final class Reply {
        final int status;
        final String sig;
        final byte[] body;

        Reply(int status, String sig, byte[] body) {
            this.status = status;
            this.sig = sig;
            this.body = body;
        }
    }

    /**
     * Un POST. Le transport ajoute `Content-Length` (corps de longueur fixe, jamais en morceaux ; vide pour aucun corps),
     * jamais `X-Jarvis-Key`, `Origin` ni `Referer`, ne relance RIEN, et refuse (IOException) une réponse de plus de
     * {@link #MAX_REPLY} octets. IOException = coupure ou délai.
     */
    interface Transport {
        Reply post(String path, Map<String, String> headers, byte[] body, int timeoutMs) throws IOException;
    }

    interface Clock {
        long nowMs();
    }

    /** Nonce : 32 hexadécimaux minuscules, neuf à chaque appel. */
    interface Nonces {
        String next();
    }

    interface FreeSpace {
        long bytes() throws IOException;
    }

    /** Résultat immuable : réussite ou raison codée ; nombres seulement, jamais un nom. `google` : copie, colle, absent. */
    static final class Result {
        final boolean ok;
        final String reason;
        final int files;
        final long bytes;
        final int ignored;
        final String google;
        /** Manifeste vérifié (liste non modifiable) : à donner à {@link HandoffStore#markComplete} ; vide en cas d'échec. */
        final List<HandoffWire.Entry> manifest;

        Result(boolean ok, String reason, int files, long bytes, int ignored, String google, List<HandoffWire.Entry> manifest) {
            this.ok = ok;
            this.reason = reason;
            this.files = files;
            this.bytes = bytes;
            this.ignored = ignored;
            this.google = google;
            this.manifest = Collections.unmodifiableList(new ArrayList<>(manifest));
        }
    }

    /** Échec interne, porteur d'une raison codée. */
    private static final class Failure extends Exception {
        final String code;

        Failure(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    private final Transport transport;
    private final Clock clock;
    private final Nonces nonces;
    private final HandoffStore store;
    private final String key;
    private final String pairKey;
    private final FreeSpace space;

    /** `bridgeSecret` = secret du pont (la clé dérivée en sort) ; `pairKey` = clé d'appairage de Termux (preuve). */
    HandoffSession(Transport transport, Clock clock, Nonces nonces, HandoffStore store, String bridgeSecret, String pairKey,
            FreeSpace space) {
        this.transport = transport;
        this.clock = clock;
        this.nonces = nonces;
        this.store = store;
        this.key = HandoffWire.deriveKey(bridgeSecret);
        this.pairKey = pairKey;
        this.space = space;
    }

    /**
     * Une session complète. Réussite = tous les fichiers vérifiés et réponse de `finish` valable ; AUCUN marqueur posé.
     * Quoi qu'il arrive, aucun fichier du dossier d'arrivée n'est laissé ouvert au retour (relecture B, constat 14).
     */
    Result run() {
        HandoffWire.OpenReply opened;
        try {
            opened = open();
        } catch (Failure f) {
            return new Result(false, f.code, 0, 0, 0, "", Collections.<HandoffWire.Entry>emptyList());   // rien à abandonner
        }
        int count = opened.files.size();
        try {
            transfer(opened);
            finish(opened);
            return new Result(true, null, count, opened.total, opened.ignored, opened.google, opened.files);
        } catch (Failure f) {
            abort(opened.session);
            return new Result(false, f.code, count, opened.total, opened.ignored, opened.google,
                    Collections.<HandoffWire.Entry>emptyList());
        } finally {
            store.closeAll();
        }
    }

    // ------------------------------------------------------------------ déroulé

    private HandoffWire.OpenReply open() throws Failure {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        Reply r = exchange("open", body, OPEN_TIMEOUT_MS, 200);
        if (r.body.length > MAX_REPLY) {
            throw new Failure(REASON_SIZE);
        }
        try {
            return HandoffWire.parseOpen(r.body);
        } catch (HandoffWire.Refused e) {
            throw new Failure(REASON_OPEN);
        }
    }

    private void transfer(HandoffWire.OpenReply opened) throws Failure {
        try {
            store.prepare();
            HandoffPlan.Resume plan = store.keepVerified(opened.files);
            if (!HandoffPlan.space(space.bytes(), opened.total).ok) {
                throw new Failure(REASON_SPACE);
            }
            for (HandoffWire.Entry e : plan.download) {
                fetch(opened.session, e);
            }
            if (!store.verifyAll(opened.files)) {
                throw new Failure(REASON_VERIFY);
            }
        } catch (IOException e) {
            throw new Failure(REASON_DISK);
        }
    }

    private void fetch(String session, HandoffWire.Entry e) throws Failure, IOException {
        HandoffStore.PartWriter writer = store.partWriter(e);
        try {
            for (long[] piece : HandoffPlan.chunks(e.size)) {
                String body = "{\"session\":\"" + session + "\",\"name\":" + HandoffWire.jsonString(e.name) + ",\"offset\":" + piece[0]
                        + ",\"length\":" + piece[1] + "}";
                Reply r = exchange("chunk", body.getBytes(StandardCharsets.UTF_8), CHUNK_TIMEOUT_MS, 200);
                if (r.body.length != piece[1]) {
                    throw new Failure(REASON_SIZE);
                }
                writer.write(r.body, 0, r.body.length);
            }
            store.seal(e.name);
        } catch (IOException bad) {
            throw new Failure("taille".equals(bad.getMessage()) || REASON_DIGEST.equals(bad.getMessage()) ? bad.getMessage() : REASON_DISK);
        } finally {
            writer.closeQuietly();   // un échec en cours de morceau ne laisse aucun descripteur ouvert (constat 14)
        }
    }

    private void finish(HandoffWire.OpenReply opened) throws Failure {
        String body = "{\"session\":\"" + opened.session + "\",\"manifest_sha256\":\"" + HandoffWire.manifestSha(opened.files)
                + "\",\"count\":" + opened.files.size() + "}";
        Reply r = exchange("finish", body.getBytes(StandardCharsets.UTF_8), FINISH_TIMEOUT_MS, 200);
        if (r.body.length > MAX_FINISH_REPLY || !finishOk(r.body, opened.files.size())) {
            throw new Failure(REASON_FINISH);
        }
    }

    private static boolean finishOk(byte[] body, int count) {
        try {
            Object root = BridgeJson.parse(body);
            Map<?, ?> m = root instanceof Map ? (Map<?, ?>) root : Collections.emptyMap();
            return Boolean.TRUE.equals(m.get("ok")) && Long.valueOf(count).equals(m.get("count"));
        } catch (BridgeJson.ParseError e) {
            return false;
        }
    }

    /** Abandon : UN `finish` à zéros, une seule tentative, résultat ignoré ; ne lève jamais. */
    private void abort(String session) {
        String body = "{\"session\":\"" + session + "\",\"manifest_sha256\":\"" + ZEROS + "\",\"count\":0}";
        try {
            exchange("finish", body.getBytes(StandardCharsets.UTF_8), FINISH_TIMEOUT_MS, 200);
        } catch (Failure | RuntimeException ignored) {
            // résultat ignoré : le serveur répond 409 puis s'arrête
        }
    }

    // ------------------------------------------------------------------ une requête signée

    /** Une requête : nonce neuf, heure neuve, jamais renvoyée ; réponse contrôlée (signature, puis statut attendu). */
    private Reply exchange(String route, byte[] body, int timeoutMs, int expectedStatus) throws Failure {
        String path = HandoffWire.PREFIX + route;
        String nonce = nonces.next();
        if (nonce == null || !HEX32.matcher(nonce).matches()) {
            throw new Failure(REASON_RANDOM);
        }
        Map<String, String> headers;
        try {
            headers = HandoffWire.requestHeaders(key, pairKey, "POST", path, clock.nowMs(), nonce, body);
        } catch (IllegalArgumentException e) {
            throw new Failure(REASON_RANDOM);
        }
        Reply r;
        try {
            r = transport.post(path, headers, body, timeoutMs);
        } catch (IOException | RuntimeException e) {
            throw new Failure(REASON_NET);
        }
        if (r == null || r.body == null || !HandoffWire.verifyResponse(key, path, nonce, r.status, r.body, r.sig)) {
            throw new Failure(REASON_SIGNATURE);
        }
        if (r.status != expectedStatus) {
            throw new Failure(REASON_STATUS);
        }
        return r;
    }
}
