package app.jarvis.pocket;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Faux serveur de passation EN MÉMOIRE (banc, java pur) : applique les formules du contrat (signature et preuve des
 * requêtes, nonce jamais vu, horloge ± 10 s, signature « handoff-resp » des réponses). `fault` = « route:mode » appliqué
 * à l'appel n° `faultAt` de cette route ; modes : unsigned, badsig, otherpath, truncate, oversize, wrongdata, status, io,
 * garbage, count. Données factices seulement.
 */
final class HandoffFakeServer implements HandoffSession.Transport {
    static final String BRIDGE = "x".repeat(43);
    static final String PAIR = "cle-factice-appairage";
    static final String ZEROS = "0".repeat(64);
    static final int MIB = 1024 * 1024;

    /** Un appel reçu par le faux serveur. */
    static final class Call {
        String route;
        long time;
        String nonce;
        int timeoutMs;
        String name = "";
        boolean zeros;
    }

    final String key = HandoffWire.deriveKey(BRIDGE);
    final Map<String, byte[]> files = new LinkedHashMap<>();
    final List<Call> calls = new ArrayList<>();
    final Set<String> seen = new HashSet<>();
    final long[] clock;
    String google = "copie";
    String fault = "";
    int faultAt = 1;
    int authFailures;
    int stops;
    boolean ended;
    Runnable afterLastChunk = null;
    boolean abortFails;
    private final Map<String, Integer> perRoute = new LinkedHashMap<>();

    HandoffFakeServer(long[] clock) {
        this.clock = clock;
        files.put("config.json", "{\"phone_backend\": \"app\"}".getBytes(StandardCharsets.UTF_8));
        files.put("memory.json", "{\"a\": [1, 2, 3]}".getBytes(StandardCharsets.UTF_8));
        files.put("copilot.json", new byte[0]);
        byte[] mp3 = new byte[3 * MIB];
        for (int i = 0; i < mp3.length; i++) {
            mp3[i] = (byte) (i * 31 + i / 65536);
        }
        files.put("topo/topo-2026-12-01.mp3", mp3);
    }

    List<HandoffWire.Entry> entries() {
        return HandoffKit.manifest(files);
    }

    long total() {
        long sum = 0;
        for (byte[] d : files.values()) {
            sum += d.length;
        }
        return sum;
    }

    int count(String route) {
        int n = 0;
        for (Call c : calls) {
            n += c.route.equals(route) && !c.zeros ? 1 : 0;
        }
        return n;
    }

    int aborts() {
        int n = 0;
        for (Call c : calls) {
            n += c.zeros ? 1 : 0;
        }
        return n;
    }

    private String mode(String route) {
        int n = perRoute.merge(route, 1, Integer::sum);
        return fault.startsWith(route + ":") && n == faultAt ? fault.substring(route.length() + 1) : "";
    }

    private String sign(String path, String nonce, int status, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            StringBuilder hex = new StringBuilder();
            for (byte b : mac.doFinal(("handoff-resp\n" + path + "\n" + nonce + "\n" + status + "\n" + BridgeAuth.sha256Hex(body))
                    .getBytes(StandardCharsets.UTF_8))) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private HandoffSession.Reply reply(String mode, String path, String nonce, int status, byte[] body) {
        if ("unsigned".equals(mode)) {
            return new HandoffSession.Reply(status, null, body);
        }
        if ("badsig".equals(mode)) {
            return new HandoffSession.Reply(status, "0".repeat(64), body);
        }
        if ("otherpath".equals(mode)) {
            return new HandoffSession.Reply(status, sign(HandoffWire.PREFIX + (path.endsWith("open") ? "chunk" : "open"), nonce, status, body), body);
        }
        return new HandoffSession.Reply(status, sign(path, nonce, status, body), body);
    }

    @Override
    public HandoffSession.Reply post(String path, Map<String, String> h, byte[] body, int timeoutMs) throws IOException {
        String route = path.substring(HandoffWire.PREFIX.length());
        Call call = new Call();
        call.route = route;
        call.nonce = h.get(HandoffWire.H_NONCE);
        call.time = Long.parseLong(h.get(HandoffWire.H_TIME));
        call.timeoutMs = timeoutMs;
        boolean fresh = seen.add(call.nonce);
        boolean authentic = fresh && Math.abs(call.time - clock[0]) <= 10_000
                && h.get(HandoffWire.H_SIG).equals(HandoffWire.requestSig(key, "POST", path, call.time, call.nonce, body))
                && h.get(HandoffWire.H_PROOF).equals(HandoffWire.proof(PAIR, call.nonce));
        Map<?, ?> req = null;
        try {
            req = (Map<?, ?>) BridgeJson.parse(body);
        } catch (Exception e) {
            authentic = false;
        }
        if (!authentic) {
            authFailures++;
            calls.add(call);
            return new HandoffSession.Reply(401, null, "{}".getBytes(StandardCharsets.UTF_8));
        }
        if ("finish".equals(route) && ZEROS.equals(req.get("manifest_sha256"))) {
            call.zeros = true;
        }
        calls.add(call);
        if (call.zeros && abortFails) {
            throw new IOException("abandon coupé");
        }
        String mode = mode(route);
        if ("io".equals(mode)) {
            throw new IOException("coupure");
        }
        Object[] out = ended && !"open".equals(route) ? new Object[] {409, "{\"error\": \"session\"}".getBytes(StandardCharsets.UTF_8)}
                : route(route, req, call, mode);
        return reply(mode, path, call.nonce, (Integer) out[0], (byte[]) out[1]);
    }

    private Object[] route(String route, Map<?, ?> req, Call call, String mode) {
        if ("status".equals(mode)) {
            return new Object[] {409, "{\"error\": \"change\"}".getBytes(StandardCharsets.UTF_8)};
        }
        switch (route) {
            case "open":
                return new Object[] {200, "garbage".equals(mode) ? "pas du json".getBytes(StandardCharsets.UTF_8) : openBody()};
            case "chunk":
                return chunk(req, call, mode);
            default:
                ended = true;
                stops++;
                boolean ok = HandoffWire.manifestSha(entries()).equals(req.get("manifest_sha256"))
                        && Long.valueOf(files.size()).equals(req.get("count"));
                if (ok && "count".equals(mode)) {
                    return new Object[] {200, "{\"ok\": true, \"count\": 99}".getBytes(StandardCharsets.UTF_8)};
                }
                return ok ? new Object[] {200, ("{\"ok\": true, \"count\": " + files.size() + "}").getBytes(StandardCharsets.UTF_8)}
                        : new Object[] {409, "{\"error\": \"empreinte\"}".getBytes(StandardCharsets.UTF_8)};
        }
    }

    private byte[] openBody() {
        StringBuilder s = new StringBuilder("{\"session\": \"0123456789abcdef0123456789abcdef\", \"expires\": 600, \"files\": [");
        String sep = "";
        for (HandoffWire.Entry e : entries()) {
            s.append(sep).append("{\"name\": ").append(HandoffWire.jsonString(e.name)).append(", \"size\": ").append(e.size)
                    .append(", \"sha256\": \"").append(e.sha256).append("\"}");
            sep = ", ";
        }
        s.append("], \"ignored\": 2, \"total\": ").append(total()).append(", \"google\": \"").append(google).append("\"}");
        return s.toString().getBytes(StandardCharsets.UTF_8);
    }

    private Object[] chunk(Map<?, ?> req, Call call, String mode) {
        byte[] data = files.get(req.get("name"));
        long offset = (Long) req.get("offset");
        long length = (Long) req.get("length");
        call.name = (String) req.get("name");
        if (data == null || length <= 0 || length > MIB || offset < 0 || offset >= data.length) {
            return new Object[] {400, "{\"error\": \"requete\"}".getBytes(StandardCharsets.UTF_8)};
        }
        int n = (int) Math.min(length, data.length - offset);
        byte[] part = Arrays.copyOfRange(data, (int) offset, (int) offset + n);
        if ("truncate".equals(mode)) {
            part = Arrays.copyOf(part, n - 1);
        } else if ("oversize".equals(mode)) {
            part = Arrays.copyOf(part, n + 1);
        } else if ("wrongdata".equals(mode)) {
            part[0] ^= 1;
        }
        if (afterLastChunk != null && call.name.equals("topo/topo-2026-12-01.mp3") && offset + n == data.length) {
            afterLastChunk.run();
        }
        return new Object[] {200, part};
    }
}
