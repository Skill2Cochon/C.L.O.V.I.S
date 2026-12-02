package app.clovis.pocket;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

/**
 * Banc PC (java pur) de {@link BridgeHttp} et {@link BridgeServer} : analyse stricte et bornée, puis le vrai serveur
 * sur la boucle locale (port libre) : Host, Origin, taille, signature, réponse signée, client muet coupé.
 */
public final class BridgeHttpCheck {
    private static final String SECRET = "Q".repeat(30) + "r-_" + "s".repeat(10);
    private static int failures;
    private static int counter;

    public static void main(String[] args) throws Exception {
        BridgeHttp.Head head = BridgeHttp.readHead(stream("GET /v1/hello?nonce=ab HTTP/1.1\r\nHost: 127.0.0.1:8766\r\n"
                + "X-bridge-NONCE:  ab \r\n\r\n"));
        expect("ligne de requête lue", "GET".equals(head.method) && "/v1/hello?nonce=ab".equals(head.target)
                && "/v1/hello".equals(head.path) && "nonce=ab".equals(head.query));
        expect("en-têtes sans casse, espaces retirés", "ab".equals(head.header("X-Bridge-Nonce")));
        expect("sans requête : query nulle", BridgeHttp.readHead(stream("GET /v1/battery HTTP/1.0\r\n\r\n")).query == null);
        expect("Content-Length absent = 0", head.contentLength() == 0);

        String[] bad = {
            "GET /v1/battery HTTP/1.1\nHost: x\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nHost: x\n\r\n",
            "GET  /v1/battery HTTP/1.1\r\n\r\n",
            "get /v1/battery HTTP/1.1\r\n\r\n",
            "GET http://127.0.0.1/v1/battery HTTP/1.1\r\n\r\n",
            "GET /v1/battery HTTP/2.0\r\n\r\n",
            "GET /v1/bat tery HTTP/1.1\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nHost: a\r\nhost: b\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nHost: a\r\n folded\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nSans deux points\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nBad Name: a\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nHost: a\u0001b\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nHost: é\r\n\r\n",
            "GET /" + "a".repeat(2100) + " HTTP/1.1\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\nX-Long: " + "a".repeat(9000) + "\r\n\r\n",
            "GET /v1/battery HTTP/1.1\r\n" + manyHeaders(40) + "\r\n",
        };
        for (int i = 0; i < bad.length; i++) {
            expect("requête mal formée n° " + (i + 1) + " : 400", badRequest(bad[i]));
        }
        expect("en-têtes tronqués : fin de flux", truncated("GET /v1/battery HTTP/1.1\r\nHost: a\r\n"));
        expect("Transfer-Encoding refusé", lengthRefused("POST /v1/torch HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"));
        expect("Content-Length illisible refusé", lengthRefused("POST /v1/torch HTTP/1.1\r\nContent-Length: -1\r\n\r\n"));
        expect("Content-Length lu", BridgeHttp.readHead(stream("POST /v1/torch HTTP/1.1\r\nContent-Length: 11\r\n\r\n"))
                .contentLength() == 11);
        expect("corps tronqué : fin de flux", bodyTruncated());
        Map<String, String> params = BridgeHttp.queryParams("nonce=ab&x=");
        expect("paramètres de requête", "ab".equals(params.get("nonce")) && "".equals(params.get("x")));
        expect("paramètre en double refusé", queryRefused("a=1&a=2"));
        expect("paramètre sans '=' refusé", queryRefused("nonce"));
        byte[] response = BridgeHttp.response(200, "{}".getBytes(StandardCharsets.UTF_8), "f".repeat(64));
        String text = new String(response, StandardCharsets.US_ASCII);
        expect("réponse : statut, longueur, signature, fermeture", text.startsWith("HTTP/1.1 200 OK\r\n")
                && text.contains("Content-Length: 2\r\n") && text.contains("X-Bridge-Sig: " + "f".repeat(64) + "\r\n")
                && text.contains("Connection: close\r\n") && text.contains("Cache-Control: no-store\r\n")
                && text.endsWith("\r\n\r\n{}") && !text.contains("Access-Control"));

        serverChecks();

        System.out.println(failures == 0 ? "BridgeHttpCheck OK" : "BridgeHttpCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ vrai serveur sur la boucle locale

    private static void serverChecks() throws Exception {
        BridgeAuth auth = new BridgeAuth(SECRET);
        BridgeRouter router = new BridgeRouter(new Fake(), "essai", auth);
        BridgeServer server = new BridgeServer("127.0.0.1", 0, auth, router, System::currentTimeMillis, line -> { });
        server.start();
        int port = server.localPort();
        String host = "127.0.0.1:" + port;
        try {
            expect("serveur lié, Host attendu = 127.0.0.1:<port>", server.running() && host.equals(server.expectedHost()));
            expect("liaison refusée hors bouclage", bindRefused());

            String nonce = nonce();
            Answer ok = exchange(port, signed(auth, "GET", "/v1/battery", "", host, nonce, null));
            expect("batterie : 200 signée", ok.status == 200 && ok.signedBy(auth, nonce)
                    && ok.body.contains("\"percentage\":50"));
            Answer replay = exchange(port, signed(auth, "GET", "/v1/battery", "", host, nonce, null));
            expect("rejeu : 401 signature, réponse signée", replay.status == 401 && replay.signedBy(auth, nonce)
                    && replay.body.contains("\"code\":\"signature\""));
            String n2 = nonce();
            Answer wrongHost = exchange(port, signed(auth, "GET", "/v1/battery", "", "localhost:" + port, n2, null));
            expect("Host faux : 403 forbidden", wrongHost.status == 403 && wrongHost.signedBy(auth, n2)
                    && wrongHost.body.contains("\"code\":\"forbidden\""));
            String n3 = nonce();
            Answer origin = exchange(port, signed(auth, "GET", "/v1/battery", "", host, n3,
                    "Origin: http://exemple.invalid\r\n"));
            expect("Origin présent : 403 forbidden", origin.status == 403 && origin.body.contains("forbidden"));
            String n4 = nonce();
            String big = "POST /v1/torch HTTP/1.1\r\nHost: " + host + "\r\nX-Bridge-Nonce: " + n4
                    + "\r\nContent-Type: application/json\r\nContent-Length: 65537\r\n\r\n";
            Answer tooLarge = exchange(port, big.getBytes(StandardCharsets.US_ASCII));
            expect("corps > 64 Kio : 413 too_large", tooLarge.status == 413 && tooLarge.signedBy(auth, n4));
            Answer unsigned = exchange(port, ("GET /v1/battery HTTP/1.1\r\nHost: " + host + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            expect("sans signature : 401, signé avec nonce vide", unsigned.status == 401 && unsigned.signedBy(auth, ""));
            String n5 = nonce();
            Answer post = exchange(port, signed(auth, "POST", "/v1/torch", "{\"on\":true}", host, n5, null));
            expect("lampe : 200 {on:true}", post.status == 200 && post.body.contains("\"on\":true"));

            // Corps trop gros mais envoyé en entier (presse-papiers en emojis > 64 Kio) : le 413 signé doit
            // arriver, pas une coupure (octets non lus à la fermeture = RST).
            String n6 = nonce();
            String filler = "{\"text\":\"" + "x".repeat(70000) + "\"}";
            Answer fullTooLarge = tryExchange(port, signed(auth, "POST", "/v1/clipboard", filler, host, n6, null));
            expect("corps > 64 Kio envoyé en entier : 413 lu, signé", fullTooLarge != null
                    && fullTooLarge.status == 413 && fullTooLarge.signedBy(auth, n6));
            // Sous Windows la boucle locale ne coupe pas comme Linux : on vérifie donc que le corps refusé est LU.
            ByteArrayInputStream pending = new ByteArrayInputStream(
                    signed(auth, "POST", "/v1/clipboard", filler, host, nonce(), null));
            BridgeServer.Outcome drained = server.process(pending);
            expect("413 : corps refusé lu en entier avant la réponse", drained.status == 413 && pending.available() == 0);
            String hugeHead = "POST /v1/torch HTTP/1.1\r\nHost: " + host + "\r\nContent-Length: 99999999\r\n\r\n";
            ByteArrayInputStream huge = new ByteArrayInputStream(
                    (hugeHead + "y".repeat(BridgeServer.DRAIN_MAX_BYTES + 10)).getBytes(StandardCharsets.US_ASCII));
            BridgeServer.Outcome bounded = server.process(huge);
            expect("413 énorme : lecture bornée, pas de vidage", bounded.status == 413
                    && huge.available() == BridgeServer.DRAIN_MAX_BYTES + 10);
            Answer after = exchange(port, signed(auth, "GET", "/v1/battery", "", host, nonce(), null));
            expect("après un 413 : le serveur répond encore", after.status == 200);

            long started = System.currentTimeMillis();
            boolean closed;
            try (Socket idle = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
                idle.setSoTimeout(9000);
                idle.getOutputStream().write("GET /v1/battery HTTP/1.1\r\n".getBytes(StandardCharsets.US_ASCII));
                closed = idle.getInputStream().read() < 0;
            } catch (java.io.IOException e) {
                closed = true;
            }
            long waited = System.currentTimeMillis() - started;
            expect("client muet coupé vers 5 s (" + waited + " ms)", closed && waited >= 4500 && waited < 8000);
        } finally {
            server.stop();
        }
        expect("serveur arrêté", !server.running());
        errorChecks();
    }

    /** Une Error (OutOfMemoryError au décodage d'une image…) ne doit ni tuer le fil ni laisser le client sans réponse. */
    private static void errorChecks() throws Exception {
        BridgeAuth auth = new BridgeAuth(SECRET);
        BridgeServer server = new BridgeServer("127.0.0.1", 0, auth, new BridgeRouter(new Failing(), "essai", auth),
                System::currentTimeMillis, line -> { });
        server.start();
        int port = server.localPort();
        String host = "127.0.0.1:" + port;
        try {
            for (int i = 1; i <= BridgeServer.WORKERS + 1; i++) {
                String n = nonce();
                Answer failed = tryExchange(port, signed(auth, "GET", "/v1/battery", "", host, n, null));
                expect("Error dans l'action n° " + i + " : 500 internal signé", failed != null && failed.status == 500
                        && failed.signedBy(auth, n) && failed.body.contains("\"code\":\"internal\""));
            }
        } finally {
            server.stop();
        }
    }

    /** Faux téléphone dont la batterie lève une Error (pas une RuntimeException). */
    static final class Failing implements PhoneActions {
        private final Fake base = new Fake();

        @Override
        public Map<String, Object> battery() {
            throw new AssertionError("banc");
        }

        @Override
        public Map<String, Object> setVolume(int streamType, int level) {
            return base.setVolume(streamType, level);
        }

        @Override
        public Map<String, Object> torch(boolean on) {
            return base.torch(on);
        }

        @Override
        public void setClipboard(String text) {
        }

        @Override
        public void setWallpaper(byte[] image, boolean lockscreen) {
        }

        @Override
        public java.util.List<PhoneRows.Contact> contacts() {
            return Collections.singletonList(new PhoneRows.Contact("Zoé Inventée", "0470 00 00 01"));
        }

        @Override
        public java.util.List<PhoneRows.Call> callLog(int limit) {
            return Collections.singletonList(new PhoneRows.Call("", "0470000002", 3, 1_700_000_000_000L, 0, "1"));
        }

        @Override
        public java.util.List<PhoneRows.Sms> smsList(int limit) {
            return Collections.singletonList(new PhoneRows.Sms("0470000003", 1, "texte inventé", 1_700_000_000_000L,
                    7, false));
        }

        @Override
        public java.util.List<PhoneRows.Notice> notifications() {
            return Collections.singletonList(new PhoneRows.Notice("0|org.exemple|1|null|10", 1, null, "org.exemple",
                    "Titre inventé", "texte inventé", Collections.singletonList("ligne inventée"), 1_700_000_000_000L));
        }

        @Override
        public int sendSms(String number, java.util.List<String> parts) {
            return parts.size();
        }

        @Override
        public Map<String, Boolean> permissions() {
            return base.permissions();
        }

        @Override
        public boolean accessibilityConnected() {
            return false;
        }

        @Override
        public boolean listenerConnected() {
            return false;
        }
    }

    /** Comme exchange, mais null si la connexion est coupée ou muette (le banc continue et compte l'échec). */
    private static Answer tryExchange(int port, byte[] request) {
        try {
            return exchange(port, request);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean bindRefused() {
        BridgeAuth auth = new BridgeAuth(SECRET);
        BridgeServer outside = new BridgeServer("0.0.0.0", 0, auth, new BridgeRouter(new Fake(), "", auth),
                System::currentTimeMillis, line -> { });
        try {
            outside.start();
            outside.stop();
            return false;
        } catch (java.io.IOException e) {
            return true;
        }
    }

    static byte[] signed(BridgeAuth auth, String method, String target, String body, String host, String nonce,
                         String extra) {
        byte[] raw = body.getBytes(StandardCharsets.UTF_8);
        String time = Long.toString(System.currentTimeMillis());
        StringBuilder head = new StringBuilder();
        head.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
        head.append("Host: ").append(host).append("\r\n");
        head.append("X-Bridge-Time: ").append(time).append("\r\n");
        head.append("X-Bridge-Nonce: ").append(nonce).append("\r\n");
        head.append("X-Bridge-Sig: ").append(auth.requestSignature(method, target, time, nonce, raw)).append("\r\n");
        if ("POST".equals(method)) {
            head.append("Content-Type: application/json\r\nContent-Length: ").append(raw.length).append("\r\n");
        }
        if (extra != null) {
            head.append(extra);
        }
        head.append("\r\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(raw);
        return out.toByteArray();
    }

    static final class Answer {
        final int status;
        final String sig;
        final String body;
        final byte[] raw;

        Answer(int status, String sig, byte[] raw) {
            this.status = status;
            this.sig = sig;
            this.raw = raw;
            this.body = new String(raw, StandardCharsets.UTF_8);
        }

        boolean signedBy(BridgeAuth auth, String nonce) {
            return auth.responseSignature(nonce, status, raw).equals(sig);
        }
    }

    static Answer parse(byte[] all) {
        String text = new String(all, StandardCharsets.ISO_8859_1);
        int split = text.indexOf("\r\n\r\n");
        String[] lines = text.substring(0, split).split("\r\n");
        int status = Integer.parseInt(lines[0].split(" ")[1]);
        String sig = null;
        for (String line : lines) {
            if (line.toLowerCase().startsWith("x-bridge-sig:")) {
                sig = line.substring(13).trim();
            }
        }
        byte[] body = java.util.Arrays.copyOfRange(all, split + 4, all.length);
        return new Answer(status, sig, body);
    }

    private static Answer exchange(int port, byte[] request) throws Exception {
        try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
            socket.setSoTimeout(8000);
            OutputStream out = socket.getOutputStream();
            try {
                out.write(request);
                out.flush();
            } catch (java.io.IOException e) {
                // le serveur peut répondre (413) avant d'avoir tout lu
            }
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) > 0) {
                all.write(buffer, 0, n);
            }
            return parse(all.toByteArray());
        }
    }

    /** Faux téléphone : batterie à 50 %, lampe acceptée. */
    static final class Fake implements PhoneActions {
        @Override
        public Map<String, Object> battery() {
            return BridgeFormat.battery(50, 100, 2, 1, 2, 305);
        }

        @Override
        public Map<String, Object> setVolume(int streamType, int level) {
            return Collections.singletonMap("level", (Object) (long) level);
        }

        @Override
        public Map<String, Object> torch(boolean on) {
            return Collections.singletonMap("on", (Object) on);
        }

        @Override
        public void setClipboard(String text) {
        }

        @Override
        public void setWallpaper(byte[] image, boolean lockscreen) {
        }

        @Override
        public java.util.List<PhoneRows.Contact> contacts() {
            return Collections.singletonList(new PhoneRows.Contact("Zoé Inventée", "0470 00 00 01"));
        }

        @Override
        public java.util.List<PhoneRows.Call> callLog(int limit) {
            return Collections.singletonList(new PhoneRows.Call("", "0470000002", 3, 1_700_000_000_000L, 0, "1"));
        }

        @Override
        public java.util.List<PhoneRows.Sms> smsList(int limit) {
            return Collections.singletonList(new PhoneRows.Sms("0470000003", 1, "texte inventé", 1_700_000_000_000L,
                    7, false));
        }

        @Override
        public java.util.List<PhoneRows.Notice> notifications() {
            return Collections.singletonList(new PhoneRows.Notice("0|org.exemple|1|null|10", 1, null, "org.exemple",
                    "Titre inventé", "texte inventé", Collections.singletonList("ligne inventée"), 1_700_000_000_000L));
        }

        @Override
        public int sendSms(String number, java.util.List<String> parts) {
            return parts.size();
        }

        @Override
        public Map<String, Boolean> permissions() {
            return Collections.singletonMap("SET_WALLPAPER", true);
        }

        @Override
        public boolean accessibilityConnected() {
            return false;
        }

        @Override
        public boolean listenerConnected() {
            return false;
        }
    }

    // ------------------------------------------------------------------ outils

    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static boolean badRequest(String text) {
        try {
            BridgeHttp.readHead(stream(text));
            return false;
        } catch (BridgeHttp.HttpError e) {
            return e.status == 400 && "bad_request".equals(e.code);
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static boolean truncated(String text) {
        try {
            BridgeHttp.readHead(stream(text));
            return false;
        } catch (EOFException e) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean lengthRefused(String text) {
        try {
            BridgeHttp.readHead(stream(text)).contentLength();
            return false;
        } catch (BridgeHttp.HttpError e) {
            return e.status == 400;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static boolean bodyTruncated() {
        try {
            BridgeHttp.readBody(stream("abc"), 5);
            return false;
        } catch (EOFException e) {
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static boolean queryRefused(String query) {
        try {
            BridgeHttp.queryParams(query);
            return false;
        } catch (BridgeHttp.HttpError e) {
            return true;
        }
    }

    private static String manyHeaders(int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            out.append("X-H").append(i).append(": v\r\n");
        }
        return out.toString();
    }

    private static String nonce() {
        return String.format("%032x", ++counter);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
