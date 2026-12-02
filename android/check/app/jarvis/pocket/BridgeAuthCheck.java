package app.jarvis.pocket;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;

/**
 * Banc PC (java pur) de {@link BridgeAuth} : formules (vecteurs calculés par Python, hmac/hashlib), forme du secret,
 * horloge, anti-rejeu, débit des bonnes requêtes, retard des mauvaises signatures sans gêner les bonnes.
 */
public final class BridgeAuthCheck {
    private static final String SECRET = "AAAAAAAAAAAAAAAAAAAAAb-_ccccccccccccccccccc";   // inventé (tests Python)
    private static int failures;
    private static int counter;

    public static void main(String[] args) {
        BridgeAuth auth = new BridgeAuth(SECRET);
        byte[] torch = "{\"on\":true}".getBytes(StandardCharsets.UTF_8);
        expect("signature de requête = Python", "728e097e394e5040bae5fbb4d8084050e6703d1b44d43b78a153b7d653d6c7ea"
                .equals(auth.requestSignature("POST", "/v1/torch", "1700000000000", hex("ab"), torch)));
        expect("signature de réponse = Python", "7ccdcb2f02a623d4b5d4ab605bca38833463a0aff50f806fe77be74ba1aa4a61"
                .equals(auth.responseSignature(hex("cd"), 403, "{}".getBytes(StandardCharsets.UTF_8))));
        expect("preuve du hello = Python", "59d53ab660ed6d32d71fff0beefae53cd985ed0acf0bf00db517a4cc0230b2b3"
                .equals(auth.helloProof(hex("ef"))));
        expect("sha256 du corps vide", "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
                .equals(BridgeAuth.sha256Hex(new byte[0])));

        expect("secret de 43 caractères accepté", BridgeAuth.isWellFormed(SECRET));
        expect("secret avec '=' final toléré", BridgeAuth.isWellFormed(SECRET + "="));
        expect("secret trop court refusé", !BridgeAuth.isWellFormed("court"));
        expect("secret à caractère interdit refusé", !BridgeAuth.isWellFormed(SECRET.substring(0, 42) + "!"));
        expect("secret de 44 caractères refusé", !BridgeAuth.isWellFormed(SECRET + "A"));
        expect("secret nul refusé", !BridgeAuth.isWellFormed(null));
        expect("construction refusée sans citer le secret", constructionHidesSecret("x" + SECRET));
        Set<String> made = new HashSet<>();
        SecureRandom random = new SecureRandom();
        boolean shaped = true;
        for (int i = 0; i < 200; i++) {
            String fresh = BridgeAuth.newSecret(random);
            shaped &= fresh.length() == 43 && BridgeAuth.isWellFormed(fresh);
            made.add(fresh);
        }
        expect("200 secrets neufs : forme du contrat", shaped);
        expect("200 secrets neufs : tous différents", made.size() == 200);
        expect("toString ne montre pas le secret", !auth.toString().contains(SECRET));

        long now = 1_700_000_000_000L;
        String n1 = nonce();
        expect("requête bien signée acceptée", verdict(auth, "GET", "/v1/battery", now, n1, now) == BridgeAuth.Verdict.OK);
        expect("nonce rejoué refusé (401)", verdict(auth, "GET", "/v1/battery", now, n1, now + 5)
                == BridgeAuth.Verdict.REFUSED);
        expect("horloge +10 s acceptée", verdict(auth, "GET", "/v1/battery", now + 10_000, nonce(), now)
                == BridgeAuth.Verdict.OK);
        expect("horloge -10 s acceptée", verdict(auth, "GET", "/v1/battery", now - 10_000, nonce(), now)
                == BridgeAuth.Verdict.OK);
        expect("horloge +10,001 s refusée", verdict(auth, "GET", "/v1/battery", now + 10_001, nonce(), now)
                == BridgeAuth.Verdict.REFUSED);

        BridgeAuth fresh = new BridgeAuth(SECRET);   // signe seulement ; chaque refus est jugé par un pont neuf
        String nonce = nonce();
        String time = Long.toString(now);
        String sig = fresh.requestSignature("GET", "/v1/battery", time, nonce, new byte[0]);
        expect("signature en majuscules refusée", new BridgeAuth(SECRET).check("GET", "/v1/battery", time, nonce, sig.toUpperCase(),
                new byte[0], now) == BridgeAuth.Verdict.REFUSED);
        expect("signature absente refusée", new BridgeAuth(SECRET).check("GET", "/v1/battery", time, nonce, null, new byte[0], now)
                == BridgeAuth.Verdict.REFUSED);
        expect("nonce mal formé refusé", new BridgeAuth(SECRET).check("GET", "/v1/battery", time, "zz", sig, new byte[0], now)
                == BridgeAuth.Verdict.REFUSED);
        expect("heure non numérique refusée", new BridgeAuth(SECRET).check("GET", "/v1/battery", "12a", nonce, sig, new byte[0], now)
                == BridgeAuth.Verdict.REFUSED);
        expect("autre chemin refusé", new BridgeAuth(SECRET).check("GET", "/v1/volume", time, nonce, sig, new byte[0], now)
                == BridgeAuth.Verdict.REFUSED);
        expect("autre méthode refusée", new BridgeAuth(SECRET).check("POST", "/v1/battery", time, nonce, sig, new byte[0], now)
                == BridgeAuth.Verdict.REFUSED);
        expect("autre corps refusé", new BridgeAuth(SECRET).check("GET", "/v1/battery", time, nonce, sig, new byte[] {1}, now)
                == BridgeAuth.Verdict.REFUSED);
        BridgeAuth other = new BridgeAuth("Z".repeat(40) + "9_-");
        expect("autre secret refusé", other.check("GET", "/v1/battery", time, nonce, sig, new byte[0], now)
                == BridgeAuth.Verdict.REFUSED);

        // 6 mauvaises signatures dans la minute (la 6e retardée) ; une bonne requête passe toujours.
        BridgeAuth throttled = new BridgeAuth(SECRET);
        BridgeAuth.Verdict last = null;
        for (int i = 0; i < 6; i++) {
            last = throttled.check("GET", "/v1/battery", time, nonce(), "0".repeat(64), new byte[0], now + i);
        }
        expect("6e mauvaise signature : 429 retardée", last == BridgeAuth.Verdict.THROTTLED
                && last.status == 429 && "rate".equals(last.code));
        expect("bonne requête pendant le retard : acceptée", verdict(throttled, "GET", "/v1/battery", now, nonce(),
                now + 10) == BridgeAuth.Verdict.OK);
        expect("1 minute après : 401 simple", throttled.check("GET", "/v1/battery", Long.toString(now + 61_000),
                nonce(), "0".repeat(64), new byte[0], now + 61_000) == BridgeAuth.Verdict.REFUSED);
        expect("délai des mauvaises signatures = 1 s", BridgeAuth.BAD_DELAY_MS == 1000);

        // Débit : 20 bonnes requêtes par seconde, la 21e refusée (429), nonce non retenu.
        BridgeAuth rate = new BridgeAuth(SECRET);
        boolean twenty = true;
        for (int i = 0; i < 20; i++) {
            twenty &= verdict(rate, "GET", "/v1/battery", now, nonce(), now + i) == BridgeAuth.Verdict.OK;
        }
        String extra = nonce();
        expect("20 requêtes signées en 1 s acceptées", twenty);
        expect("21e dans la même seconde : 429 rate", verdict(rate, "GET", "/v1/battery", now, extra, now + 30)
                == BridgeAuth.Verdict.RATE);
        expect("nonce refusé par le débit : non retenu", rate.rememberedNonces() == 20);
        expect("seconde suivante : de nouveau accepté", verdict(rate, "GET", "/v1/battery", now, extra, now + 1001)
                == BridgeAuth.Verdict.OK);

        // Mémoire : nonces oubliés après 25 s ; sous le débit de 20/s, elle ne dépasse jamais 500 (< 1 024).
        BridgeAuth memory = new BridgeAuth(SECRET);
        int peak = 0;
        boolean allOk = true;
        for (int i = 0; i < 2000; i++) {
            long at = now + i * 50L;
            allOk &= verdict(memory, "GET", "/v1/battery", at, nonce(), at) == BridgeAuth.Verdict.OK;
            peak = Math.max(peak, memory.rememberedNonces());
        }
        expect("2 000 requêtes à 20/s acceptées", allOk);
        expect("mémoire de nonces bornée (" + peak + " <= " + BridgeAuth.NONCE_MEMORY + ")",
                peak <= BridgeAuth.NONCE_MEMORY && peak <= 501);
        long later = now + 2000 * 50L + BridgeAuth.NONCE_TTL_MS + 1;
        verdict(memory, "GET", "/v1/battery", later, nonce(), later);
        expect("nonces expirés oubliés après 25 s", memory.rememberedNonces() == 1);
        expect("constantes du contrat", BridgeAuth.CLOCK_SKEW_MS == 10_000 && BridgeAuth.NONCE_MEMORY == 1024
                && BridgeAuth.NONCE_TTL_MS == 25_000 && BridgeAuth.SIGNED_PER_S == 20 && BridgeAuth.BAD_PER_MIN == 5);

        System.out.println(failures == 0 ? "BridgeAuthCheck OK" : "BridgeAuthCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static BridgeAuth.Verdict verdict(BridgeAuth auth, String method, String target, long stamp, String nonce,
                                              long now) {
        String time = Long.toString(stamp);
        return auth.check(method, target, time, nonce, auth.requestSignature(method, target, time, nonce, new byte[0]),
                new byte[0], now);
    }

    private static boolean constructionHidesSecret(String bad) {
        try {
            new BridgeAuth(bad);
            return false;
        } catch (IllegalArgumentException e) {
            return !String.valueOf(e.getMessage()).contains(SECRET);
        }
    }

    private static String hex(String pair) {
        return pair.repeat(16);
    }

    private static String nonce() {
        return String.format("%032x", ++counter);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
