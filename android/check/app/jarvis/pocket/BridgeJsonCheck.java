package app.jarvis.pocket;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Banc PC (java pur) de {@link BridgeJson} : lecture stricte, bornes, écriture, aller-retour. */
public final class BridgeJsonCheck {
    private static int failures;

    public static void main(String[] args) throws Exception {
        Object parsed = BridgeJson.parse("{\"a\":1,\"b\":[true,false,null],\"c\":{\"d\":\"é\\u00e9\\n\"},\"e\":-2.5e1}");
        Map<?, ?> map = (Map<?, ?>) parsed;
        expect("objet lu, ordre gardé", Arrays.asList("a", "b", "c", "e").equals(new java.util.ArrayList<>(map.keySet())));
        expect("entier -> Long", Long.valueOf(1).equals(map.get("a")));
        expect("décimal -> Double", Double.valueOf(-25.0).equals(map.get("e")));
        List<?> list = (List<?>) map.get("b");
        expect("booléens et null", list.get(0) == Boolean.TRUE && list.get(1) == Boolean.FALSE
                && list.get(2) == BridgeJson.NULL);
        expect("échappements et \\u", "éé\n".equals(((Map<?, ?>) map.get("c")).get("d")));
        expect("objet non modifiable", unmodifiable(map));
        expect("paire de substitution \\ud83d\\ude00", "\uD83D\uDE00".equals(BridgeJson.parse("\"\\ud83d\\ude00\"")));
        expect("grand entier -> Double", BridgeJson.parse("12345678901234567890") instanceof Double);
        expect("espaces autour acceptés", Long.valueOf(7).equals(BridgeJson.parse(" \n 7 \t")));
        expect("UTF-8 en octets", "é".equals(BridgeJson.parse("\"é\"".getBytes(StandardCharsets.UTF_8))));

        String[] bad = {"", " ", "{", "}", "[1,]", "{\"a\":1,}", "{\"a\" 1}", "{a:1}", "'a'", "01", "1.", ".5",
            "-", "1e", "+1", "tru", "nul", "\"a", "\"\\x\"", "\"\\u12\"", "\"a\nb\"", "{\"a\":1,\"a\":2}", "1 2",
            "[1]x", "NaN", "Infinity", "1e999", "\uFEFF{}"};
        for (String text : bad) {
            expect("refusé : " + printable(text), refused(text));
        }
        expect("UTF-8 invalide refusé", refusedBytes(new byte[] {'"', (byte) 0xC3, '"'}));
        expect("UTF-8 surlong refusé", refusedBytes(new byte[] {'"', (byte) 0xC0, (byte) 0xAF, '"'}));
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            deep.append('[');
        }
        for (int i = 0; i < 40; i++) {
            deep.append(']');
        }
        expect("profondeur 40 refusée", refused(deep.toString()));
        StringBuilder ok = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            ok.append('[');
        }
        for (int i = 0; i < 30; i++) {
            ok.append(']');
        }
        expect("profondeur 30 acceptée", !refused(ok.toString()));
        expect("message d'erreur sans le texte lu", messageOf("{\"secret-zorba\" 1}").indexOf("zorba") < 0);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("s", "a\"b\\c\n\u0001\u2028é\uD83D\uDE00");
        out.put("n", 50L);
        out.put("i", 3);
        out.put("d", 30.5);
        out.put("t", true);
        out.put("z", null);
        out.put("l", Arrays.asList(1L, "x"));
        String written = BridgeJson.write(out);
        expect("écriture compacte et échappée", written.equals(
                "{\"s\":\"a\\\"b\\\\c\\n\\u0001\\u2028é\uD83D\uDE00\",\"n\":50,\"i\":3,\"d\":30.5,\"t\":true,"
                        + "\"z\":null,\"l\":[1,\"x\"]}"));
        Map<?, ?> back = (Map<?, ?>) BridgeJson.parse(written);
        expect("aller-retour", back.get("s").equals(out.get("s")) && Long.valueOf(3).equals(back.get("i"))
                && Double.valueOf(30.5).equals(back.get("d")) && back.get("z") == BridgeJson.NULL);
        expect("substitution isolée échappée", "\"\\ud800x\"".equals(BridgeJson.write("\uD800x")));
        expect("NaN refusé à l'écriture", writeRefused(Double.NaN));
        expect("type non JSON refusé", writeRefused(new Object()));
        Map<Object, Object> numericKey = new LinkedHashMap<>();
        numericKey.put(1, "x");
        expect("clé non textuelle refusée", writeRefused(numericKey));

        // 1.29 : la lecture des corps reçus reste bornée à 32 niveaux, l'écriture va plus loin.
        expect("corps reçu de profondeur 33 : refusé « trop profond »", "trop profond".equals(messageOf(nested(33))));
        expect("corps reçu de profondeur 32 : accepté", "".equals(messageOf(nested(32))));
        expect("lecture bornée à 32 (READ_MAX_DEPTH)", BridgeJson.READ_MAX_DEPTH == 32);

        System.out.println(failures == 0 ? "BridgeJsonCheck OK" : "BridgeJsonCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean unmodifiable(Map<?, ?> map) {
        try {
            ((Map<Object, Object>) map).put("x", 1);
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        }
    }

    private static boolean refused(String text) {
        try {
            BridgeJson.parse(text);
            return false;
        } catch (BridgeJson.ParseError e) {
            return true;
        }
    }

    private static boolean refusedBytes(byte[] raw) {
        try {
            BridgeJson.parse(raw);
            return false;
        } catch (BridgeJson.ParseError e) {
            return true;
        }
    }

    private static String messageOf(String text) {
        try {
            BridgeJson.parse(text);
            return "";
        } catch (BridgeJson.ParseError e) {
            return String.valueOf(e.getMessage());
        }
    }

    /** Tableaux imbriqués : `levels` niveaux JSON au total ([[...]] : profondeur de la valeur la plus intérieure). */
    private static String nested(int levels) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < levels; i++) {
            out.append('[');
        }
        out.append('1');
        for (int i = 0; i < levels; i++) {
            out.append(']');
        }
        return out.toString();
    }

    private static boolean writeRefused(Object value) {
        try {
            BridgeJson.write(value);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static String printable(String text) {
        StringBuilder out = new StringBuilder();
        for (char c : text.toCharArray()) {
            out.append(c < 0x20 || c > 0x7e ? String.format("\\u%04x", (int) c) : String.valueOf(c));
        }
        return out.toString();
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
