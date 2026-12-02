package app.jarvis.pocket;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Banc de dialogue Python <-> Java (tests/test_bridge_java.py) : le vrai BridgeServer (HTTP, Host, signature,
 * routeur) avec un faux PhoneActions, lié à 127.0.0.1:<port> (Host attendu 127.0.0.1:<port>).
 * Usage : BridgeServeCheck <port>. Secret lu sur l'entrée standard (une ligne, jamais affiché) ; écrit
 * « PRET <port> » quand il écoute ; s'arrête quand l'entrée standard se ferme. Batterie : percentage = 50.
 */
public final class BridgeServeCheck {

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].matches("[0-9]{1,5}")) {
            System.err.println("usage : BridgeServeCheck <port>");
            System.exit(2);
        }
        int port = Integer.parseInt(args[0]);
        BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
        String secret = stdin.readLine();
        if (!BridgeAuth.isWellFormed(secret == null ? null : secret.trim())) {
            System.err.println("BridgeServeCheck : secret refusé (format)");
            System.exit(2);
        }
        BridgeAuth auth = new BridgeAuth(secret.trim());
        BridgeRouter router = new BridgeRouter(new Fake(), "banc", auth);
        // Journal muet : la sortie d'erreur n'est pas lue par le test (un tube plein figerait le banc).
        BridgeServer server = new BridgeServer("127.0.0.1", port, auth, router, System::currentTimeMillis,
                line -> { });
        server.start();
        System.out.println("PRET " + server.localPort());
        System.out.flush();
        while (stdin.readLine() != null) {
            // attendre la fermeture de l'entrée standard
        }
        server.stop();
        System.exit(0);
    }

    /** Faux téléphone : batterie 50 % en charge, volume accepté (max 15). */
    static final class Fake implements PhoneActions {
        @Override
        public Map<String, Object> battery() {
            return BridgeFormat.battery(50, 100, 2, 1, 2, 305);
        }

        @Override
        public Map<String, Object> setVolume(int streamType, int level) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("level", (long) Math.min(level, 15));
            out.put("max", 15L);
            return out;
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
            // Plus récent d'abord, comme le curseur Android (DATE DESC) : le pont doit rendre l'ordre croissant.
            return java.util.Arrays.asList(
                    new PhoneRows.Call("Nom Inventé", "0470000005", 1, 1_700_000_200_000L, 3_725, "1"),
                    new PhoneRows.Call("", "0470000002", 3, 1_700_000_000_000L, 0, "1"));
        }

        @Override
        public java.util.List<PhoneRows.Sms> smsList(int limit) {
            return java.util.Arrays.asList(
                    new PhoneRows.Sms(8L, "0470000004", "Zoé Inventée", 2, "texte inventé", 1_700_000_100_000L, 7, true),
                    new PhoneRows.Sms(7L, "0470000003", null, 1, "texte inventé", 1_700_000_000_000L, 7, false));
        }

        @Override
        public java.util.List<PhoneRows.Notice> notifications() {
            return java.util.Arrays.asList(
                    new PhoneRows.Notice("0|org.exemple|1|null|10", 1, null, null, "org.exemple", "Titre inventé",
                            "texte inventé", Collections.singletonList("ligne inventée"), 1_700_000_000_000L),
                    new PhoneRows.Notice("0|org.exemple|2|conv|10", 2, "conv", "groupe-inventé", "org.exemple",
                            "Titre inventé", "texte inventé", null, 1_700_000_000_000L));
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
}
