package app.jarvis.pocket;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Authentification du pont (java pur ; contrat tests/fixtures/bridge_contract.json, « signature »).
 * Requête : X-Bridge-Sig = HMAC-SHA256(secret, MÉTHODE\nchemin?requête\ntime\nnonce\nsha256hex(corps)).
 * Ordre : forme des en-têtes, signature (temps constant), horloge ±10 s, nonce rejoué, débit des requêtes bien
 * signées (20/s), mémoire de nonces (1 024, 25 s, jamais d'éviction d'un nonce valable). Les échecs de signature
 * sont comptés : au-delà de 5 par minute, les suivants sont retardés (429 après 1 s), jamais les bonnes requêtes.
 * Le secret ne sort jamais de cette classe (ni journal, ni toString).
 */
final class BridgeAuth {
    static final int SECRET_BYTES = 32;
    static final Pattern SECRET_PATTERN = Pattern.compile("[A-Za-z0-9_-]{43}=?");
    static final long CLOCK_SKEW_MS = 10_000;
    static final int NONCE_MEMORY = 1024;
    static final long NONCE_TTL_MS = 25_000;
    static final int SIGNED_PER_S = 20;
    static final int BAD_PER_MIN = 5;
    static final long BAD_DELAY_MS = 1000;

    private static final Pattern HEX32 = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern MILLIS = Pattern.compile("[0-9]{1,15}");
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    /** Verdict d'une requête. */
    enum Verdict {
        /** Bien signée, à l'heure, nonce neuf (désormais retenu). */
        OK(200, null),
        /** Signature absente, fausse, horloge ou nonce rejoué : 401 signature. */
        REFUSED(401, "signature"),
        /** Même refus, au-delà de 5 par minute : 429 rate après {@link #BAD_DELAY_MS}. */
        THROTTLED(429, "rate"),
        /** Bien signée mais débit (20/s) ou mémoire de nonces pleine : 429 rate. */
        RATE(429, "rate");

        final int status;
        final String code;

        Verdict(int status, String code) {
            this.status = status;
            this.code = code;
        }
    }

    private final byte[] key;
    private final Map<String, Long> nonces = new HashMap<>();
    private final ArrayDeque<Long> signed = new ArrayDeque<>();
    private final ArrayDeque<Long> bad = new ArrayDeque<>();

    /** @throws IllegalArgumentException si le secret n'a pas la forme du contrat (le message ne le cite pas). */
    BridgeAuth(String secret) {
        if (!isWellFormed(secret)) {
            throw new IllegalArgumentException("secret du pont mal formé");
        }
        this.key = secret.getBytes(StandardCharsets.US_ASCII);
    }

    static boolean isWellFormed(String secret) {
        return secret != null && SECRET_PATTERN.matcher(secret).matches();
    }

    /** 32 octets du générateur sûr, base64url sans remplissage (43 caractères). */
    static String newSecret(SecureRandom random) {
        byte[] raw = new byte[SECRET_BYTES];
        random.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    // ------------------------------------------------------------------ formules

    static String sha256Hex(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 absent");
        }
    }

    String mac(String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return hex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 absent");
        }
    }

    String requestSignature(String method, String target, String time, String nonce, byte[] body) {
        return mac(method + "\n" + target + "\n" + time + "\n" + nonce + "\n" + sha256Hex(body));
    }

    String responseSignature(String nonce, int status, byte[] body) {
        return mac("resp\n" + nonce + "\n" + status + "\n" + sha256Hex(body));
    }

    String helloProof(String nonce) {
        return mac("hello\n" + nonce);
    }

    /**
     * Preuve d'un « oui » vocal vérifié (sécurité 1.73, § 4) : HMAC de « jarvis-verdict, id de la carte, nonce de la carte,
     * accepte ». Seul le résultat sort ; la clé reste ici. Le serveur la recalcule avec la même clé (jamais la page).
     */
    String verdictMac(String cardId, String nonce) {
        return mac("jarvis-verdict\n" + cardId + "\n" + nonce + "\naccepte");
    }

    /** Comparaison à temps constant de deux chaînes hexadécimales. */
    static boolean sameHex(String expected, String offered) {
        return offered != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                offered.getBytes(StandardCharsets.US_ASCII));
    }

    // ------------------------------------------------------------------ vérification

    /** Juge une requête. `time`, `nonce`, `sig` : en-têtes bruts (null si absents). */
    Verdict check(String method, String target, String time, String nonce, String sig, byte[] body, long nowMs) {
        boolean shaped = time != null && nonce != null && sig != null && MILLIS.matcher(time).matches()
                && HEX32.matcher(nonce).matches() && HEX64.matcher(sig).matches();
        boolean good = shaped && sameHex(requestSignature(method, target, time, nonce, body), sig);
        synchronized (this) {
            if (!good || Math.abs(Long.parseLong(time) - nowMs) > CLOCK_SKEW_MS) {
                return refuse(nowMs);
            }
            purgeNonces(nowMs);
            if (nonces.containsKey(nonce)) {
                return refuse(nowMs);
            }
            while (!signed.isEmpty() && nowMs - signed.peekFirst() >= 1000) {
                signed.pollFirst();
            }
            if (signed.size() >= SIGNED_PER_S || nonces.size() >= NONCE_MEMORY) {
                return Verdict.RATE;
            }
            signed.addLast(nowMs);
            nonces.put(nonce, nowMs + NONCE_TTL_MS);
            return Verdict.OK;
        }
    }

    /** Nombre de nonces retenus (bancs). */
    synchronized int rememberedNonces() {
        return nonces.size();
    }

    private Verdict refuse(long nowMs) {
        while (!bad.isEmpty() && nowMs - bad.peekFirst() >= 60_000) {
            bad.pollFirst();
        }
        if (bad.size() < 64) {
            bad.addLast(nowMs);
        }
        return bad.size() > BAD_PER_MIN ? Verdict.THROTTLED : Verdict.REFUSED;
    }

    private void purgeNonces(long nowMs) {
        Iterator<Map.Entry<String, Long>> it = nonces.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue() <= nowMs) {
                it.remove();
            }
        }
    }

    private static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            out[2 * i] = HEX[(bytes[i] >> 4) & 0xf];
            out[2 * i + 1] = HEX[bytes[i] & 0xf];
        }
        return new String(out);
    }

    @Override
    public String toString() {
        return "BridgeAuth[secret masqué]";
    }
}
