package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Banc PC (java pur) de {@link ScreenDump} avec de faux nœuds : forme réelle du Portal (une racine, enfants imbriqués,
 * clés et types), index de 1 à n en profondeur d'abord, uniques et stables, bounds « l, t, r, b », champ de mot de
 * passe jamais lu (texte vide, password vrai), nœuds invisibles écartés, textes jamais null, description seulement si
 * elle existe, enfants rendus (recyclage), plafonds de nœuds, de profondeur et de texte, phone_state et device_context.
 * Noms et textes inventés. Sortie 0 = tout est bon.
 */
public final class ScreenDumpCheck {
    private static int failures;

    /** Faux nœud : compte les lectures de texte (un mot de passe ne doit jamais être lu) et les libérations. */
    static final class FakeNode implements ScreenDump.Node {
        final String className;
        final String text;
        final String description;
        final String resourceId;
        final boolean password;
        final boolean visible;
        final int[] bounds;
        final List<FakeNode> children = new ArrayList<>();
        int textReads;
        int releases;

        FakeNode(String className, String text, String description, String resourceId, boolean password,
                 boolean visible, int... bounds) {
            this.className = className;
            this.text = text;
            this.description = description;
            this.resourceId = resourceId;
            this.password = password;
            this.visible = visible;
            this.bounds = bounds;
        }

        FakeNode add(FakeNode... more) {
            children.addAll(Arrays.asList(more));
            return this;
        }

        @Override
        public String className() {
            return className;
        }

        @Override
        public String text() {
            textReads++;
            return text;
        }

        @Override
        public String contentDescription() {
            textReads += password ? 1 : 0;
            return description;
        }

        @Override
        public String resourceId() {
            return resourceId;
        }

        @Override
        public boolean password() {
            return password;
        }

        @Override
        public boolean visible() {
            return visible;
        }

        @Override
        public int[] bounds() {
            return bounds;
        }

        @Override
        public int childCount() {
            return children.size();
        }

        @Override
        public ScreenDump.Node child(int i) {
            return children.get(i);
        }

        @Override
        public void release() {
            releases++;
        }
    }

    static FakeNode node(String cls, String text, String id, int... box) {
        return new FakeNode(cls, text, null, id, false, true, box);
    }

    public static void main(String[] args) throws Exception {
        FakeNode secret = new FakeNode("android.widget.EditText", "mot-de-passe-invente", "indice invente",
                "app.essai:id/code", true, true, 40, 900, 1240, 1000);
        FakeNode hidden = new FakeNode("android.widget.TextView", "texte cache invente", null, "app.essai:id/cache",
                false, false, 0, 3000, 10, 3010);
        hidden.add(node("android.widget.TextView", "sous-texte cache", "", 0, 3000, 5, 3005));
        FakeNode button = new FakeNode("android.widget.ImageButton", null, "Envoyer", "app.essai:id/envoyer", false, true,
                1120, 2600, 1240, 2760);
        FakeNode list = node("android.widget.LinearLayout", "", null, 0, 100, 1280, 2000)
                .add(node("android.widget.TextView", "Titre invente", "app.essai:id/titre", 40, 200, 1240, 320), secret);
        FakeNode root = node("android.widget.FrameLayout", "FrameLayout", "", 0, 0, 1280, 2856)
                .add(list, hidden, button, node("android.view.View", null, null, 1, 2, 3, 4));
        ScreenDump.Phone phone = new ScreenDump.Phone("app.essai", "app.essai.Principale", "Essai",
                "app.essai:id/saisie", true, true);

        Map<?, ?> state = ScreenDump.state(root, phone, 1280, 2856);
        expect("état : a11y_tree, phone_state, device_context", state.keySet().equals(
                new HashSet<>(Arrays.asList("a11y_tree", "phone_state", "device_context"))));
        List<?> tree = (List<?>) state.get("a11y_tree");
        expect("a11y_tree : un seul nœud racine", tree.size() == 1);
        Map<?, ?> top = (Map<?, ?>) tree.get(0);

        List<Map<?, ?>> flat = new ArrayList<>();
        walk(top, flat);
        List<Long> indexes = new ArrayList<>();
        for (Map<?, ?> item : flat) {
            indexes.add((Long) item.get("index"));
        }
        expect("index : 1 à n en profondeur d'abord (préordre)", indexes.equals(Arrays.asList(1L, 2L, 3L, 4L, 5L, 6L)));
        expect("index : uniques", new HashSet<>(indexes).size() == indexes.size());
        expect("ordre du parcours : racine, liste, titre, mot de passe, bouton, vue",
                "android.widget.FrameLayout".equals(flat.get(0).get("className"))
                        && "android.widget.LinearLayout".equals(flat.get(1).get("className"))
                        && "Titre invente".equals(flat.get(2).get("text"))
                        && "android.widget.EditText".equals(flat.get(3).get("className"))
                        && "android.widget.ImageButton".equals(flat.get(4).get("className")));
        expect("index stables : deux lectures du même écran identiques",
                ScreenDump.state(root, phone, 1280, 2856).equals(state));

        boolean shape = true;
        Set<String> required = new HashSet<>(Arrays.asList("bounds", "children", "className", "index", "resourceId",
                "text"));
        Set<String> allowed = new HashSet<>(required);
        allowed.addAll(Arrays.asList("contentDescription", "password"));
        for (Map<?, ?> item : flat) {
            shape &= item.keySet().containsAll(required) && allowed.containsAll(item.keySet());
            shape &= item.get("bounds") instanceof String && item.get("children") instanceof List
                    && item.get("className") instanceof String && item.get("index") instanceof Long
                    && item.get("resourceId") instanceof String && item.get("text") instanceof String;
        }
        expect("nœuds : clés du Portal (+ contentDescription, password), types exacts, jamais null", shape);
        expect("bounds : « l, t, r, b » comme le Portal", "0, 0, 1280, 2856".equals(top.get("bounds"))
                && "40, 200, 1240, 320".equals(flat.get(2).get("bounds")));
        expect("bounds absentes -> « 0, 0, 0, 0 »", "0, 0, 0, 0".equals(ScreenDump.bounds(null))
                && "0, 0, 0, 0".equals(ScreenDump.bounds(new int[] {1, 2})));
        expect("bounds lisibles par phone._bounds_center (4 entiers séparés par des virgules)",
                String.valueOf(flat.get(4).get("bounds")).replace(" ", "").split(",").length == 4);

        Map<?, ?> pwd = flat.get(3);
        expect("mot de passe : text vide, password vrai, aucune description",
                "".equals(pwd.get("text")) && Boolean.TRUE.equals(pwd.get("password"))
                        && !pwd.containsKey("contentDescription"));
        expect("mot de passe : texte jamais demandé au nœud", secret.textReads == 0);
        expect("mot de passe : contenu absent de tout l'état",
                !BridgeJson.write(state).contains("mot-de-passe-invente")
                        && !BridgeJson.write(state).contains("indice invente"));
        expect("password absent des autres nœuds", !flat.get(2).containsKey("password"));

        expect("nœud invisible écarté avec ses enfants", !BridgeJson.write(state).contains("cache"));
        expect("nœud invisible et ses enfants libérés quand même (deux lectures)", hidden.releases == 2);
        expect("description seulement si elle existe", "Envoyer".equals(flat.get(4).get("contentDescription"))
                && !flat.get(2).containsKey("contentDescription"));
        expect("texte et resourceId null -> \"\"", "".equals(flat.get(4).get("text"))
                && "".equals(flat.get(5).get("resourceId")) && "".equals(flat.get(5).get("text")));
        expect("chaque enfant lu est libéré une fois, la racine non (l'appelant la garde)",
                list.releases == 2 && secret.releases == 2 && button.releases == 2 && root.releases == 0);

        Map<?, ?> phoneState = (Map<?, ?>) state.get("phone_state");
        expect("phone_state : clés du Portal", phoneState.keySet().equals(new HashSet<>(Arrays.asList(
                "activityName", "currentApp", "focusedElement", "isEditable", "keyboardVisible", "packageName"))));
        expect("phone_state : types (str, str, objet, bool, bool, str)",
                "app.essai.Principale".equals(phoneState.get("activityName"))
                        && "Essai".equals(phoneState.get("currentApp"))
                        && Collections.singletonMap("resourceId", "app.essai:id/saisie")
                        .equals(phoneState.get("focusedElement"))
                        && Boolean.TRUE.equals(phoneState.get("isEditable"))
                        && Boolean.TRUE.equals(phoneState.get("keyboardVisible"))
                        && "app.essai".equals(phoneState.get("packageName")));
        Map<?, ?> unfocused = ScreenDump.phoneState(new ScreenDump.Phone(null, null, null, null, false, false));
        expect("phone_state sans focus : focusedElement absent, chaînes vides", !unfocused.containsKey("focusedElement")
                && "".equals(unfocused.get("packageName")) && "".equals(unfocused.get("activityName"))
                && Boolean.FALSE.equals(unfocused.get("isEditable")));
        Map<?, ?> size = (Map<?, ?>) ((Map<?, ?>) state.get("device_context")).get("screen_bounds");
        expect("device_context : screen_bounds {width, height} entiers", Long.valueOf(1280).equals(size.get("width"))
                && Long.valueOf(2856).equals(size.get("height")));
        expect("aucune racine -> a11y_tree vide", ((List<?>) ScreenDump.state(null, phone, 1, 1).get("a11y_tree"))
                .isEmpty());

        Map<?, ?> again = (Map<?, ?>) BridgeJson.parse(BridgeJson.writeBytes(state));
        expect("aller-retour JSON identique", again.equals(state));

        caps();
        depth129();
        bytes130();

        System.out.println(failures == 0 ? "ScreenDumpCheck OK" : "ScreenDumpCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void caps() {
        FakeNode wide = node("android.widget.ScrollView", "", "", 0, 0, 10, 10);
        for (int i = 0; i < ScreenDump.MAX_NODES + 50; i++) {
            wide.add(node("android.widget.TextView", "ligne inventee", "", 0, 0, 1, 1));
        }
        List<Map<?, ?>> flat = new ArrayList<>();
        walk((Map<?, ?>) ((List<?>) ScreenDump.state(wide, phone(), 10, 10).get("a11y_tree")).get(0), flat);
        expect("plafond : " + ScreenDump.MAX_NODES + " nœuds au plus", flat.size() == ScreenDump.MAX_NODES);
        int untouched = 0;
        for (FakeNode child : wide.children) {
            untouched += child.releases == 0 && child.textReads == 0 ? 1 : 0;
        }
        expect("plafond : les enfants au-delà ne sont ni lus ni demandés",
                untouched == wide.children.size() - (ScreenDump.MAX_NODES - 1));

        FakeNode deep = node("android.widget.FrameLayout", "", "", 0, 0, 1, 1);
        FakeNode cursor = deep;
        for (int i = 0; i < ScreenDump.MAX_DEPTH + 20; i++) {
            FakeNode next = node("android.widget.FrameLayout", "", "", 0, 0, 1, 1);
            cursor.add(next);
            cursor = next;
        }
        List<Map<?, ?>> chain = new ArrayList<>();
        walk((Map<?, ?>) ((List<?>) ScreenDump.state(deep, phone(), 1, 1).get("a11y_tree")).get(0), chain);
        expect("plafond : profondeur " + ScreenDump.MAX_DEPTH + " au plus", chain.size() == ScreenDump.MAX_DEPTH + 1);

        String longText = "é".repeat(ScreenDump.TEXT_MAX_CHARS + 10);
        FakeNode big = node("android.widget.TextView", longText, "", 0, 0, 1, 1);
        Map<?, ?> clipped = (Map<?, ?>) ((List<?>) ScreenDump.state(big, phone(), 1, 1).get("a11y_tree")).get(0);
        expect("plafond : texte de " + ScreenDump.TEXT_MAX_CHARS + " caractères au plus",
                String.valueOf(clipped.get("text")).length() == ScreenDump.TEXT_MAX_CHARS);
        String emoji = "😀".repeat(ScreenDump.TEXT_MAX_CHARS + 1);
        String cut = ScreenDump.clip(emoji);
        expect("plafond : un emoji n'est jamais coupé en deux", cut.codePointCount(0, cut.length())
                == ScreenDump.TEXT_MAX_CHARS && !Character.isHighSurrogate(cut.charAt(cut.length() - 1)));
    }

    /** Chaîne de `extra` nœuds visibles sous une racine : profondeur maximale `extra`. */
    private static FakeNode chainOf(int extra) {
        FakeNode root = node("android.widget.FrameLayout", "", "", 0, 0, 1, 1);
        FakeNode cursor = root;
        for (int i = 0; i < extra; i++) {
            FakeNode next = node("android.widget.FrameLayout", "", "", 0, 0, 1, 1);
            cursor.add(next);
            cursor = next;
        }
        return root;
    }

    /** L'écriture de la réponse passe (la relecture par BridgeJson.parse reste bornée à 32 : corps reçus seulement). */
    private static boolean written(Map<String, Object> state) {
        try {
            byte[] body = BridgeFormat.success(state);
            return body.length > 0 && new String(body, java.nio.charset.StandardCharsets.UTF_8).startsWith("{");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 1.29 (A.5) : écriture d'un arbre profond, compteurs Stats, invariant de profondeur, forme inchangée. */
    private static void depth129() {
        boolean shallow = true;
        for (int d : new int[] {14, 15, 16}) {
            shallow &= written(ScreenDump.state(chainOf(d), phone(), 1, 1));
        }
        expect("1.29 : chaînes de profondeur 14, 15 et 16 écrites sans erreur (15 échouait en 1.28)", shallow);

        ScreenDump.Stats deep = new ScreenDump.Stats();
        Map<String, Object> deepState = ScreenDump.state(chainOf(ScreenDump.MAX_DEPTH + 20), phone(), 1, 1, deep);
        expect("1.29 : chaîne de MAX_DEPTH + 20 écrite sans erreur", written(deepState));
        expect("1.29 : Stats profondeur max 80, coupé profondeur oui, coupé nœuds non", deep.maxDepth() == 80
                && deep.cutDepth() && !deep.cutNodes() && deep.nodes() == ScreenDump.MAX_DEPTH + 1);

        FakeNode wide = node("android.widget.ScrollView", "", "", 0, 0, 10, 10);
        for (int i = 0; i < ScreenDump.MAX_NODES + 50; i++) {
            wide.add(node("android.widget.TextView", "ligne inventee", "", 0, 0, 1, 1));
        }
        ScreenDump.Stats large = new ScreenDump.Stats();
        Map<String, Object> wideState = ScreenDump.state(wide, phone(), 10, 10, large);
        expect("1.29 : arbre large : coupé nœuds oui, 3000 nœuds, coupé profondeur non", large.cutNodes()
                && large.nodes() == 3000 && !large.cutDepth() && large.maxDepth() == 1);
        expect("1.29 : arbre large écrit sans erreur", written(wideState));

        expect("1.29 : invariant WRITE_MAX_DEPTH >= 2 * ScreenDump.MAX_DEPTH + 4",
                BridgeJson.WRITE_MAX_DEPTH >= 2 * ScreenDump.MAX_DEPTH + 4);

        FakeNode same = chainOf(5);
        expect("1.29 : ancienne signature = nouvelle avec Stats (forme inchangée)",
                ScreenDump.state(same, phone(), 7, 9).equals(ScreenDump.state(same, phone(), 7, 9,
                        new ScreenDump.Stats())));
        ScreenDump.Stats small = new ScreenDump.Stats();
        ScreenDump.state(chainOf(3), phone(), 1, 1, small);
        expect("1.29 : petit arbre : 4 nœuds, profondeur 3, rien de coupé", small.nodes() == 4
                && small.maxDepth() == 3 && !small.cutDepth() && !small.cutNodes());
    }

    /** Racine de `count` enfants qui partagent le même texte et la même description (peu de mémoire sur le PC). */
    private static FakeNode wideOf(int count, String text) {
        FakeNode root = node("android.widget.ScrollView", "", "", 0, 0, 10, 10);
        for (int i = 0; i < count; i++) {
            root.add(new FakeNode("android.widget.TextView", text, text, "app.essai:id/ligne", false, true,
                    0, 0, 1080, 2400));
        }
        return root;
    }

    /** Index de 1 à n, sans trou, dans l'ordre du parcours. */
    private static boolean contiguous(List<Map<?, ?>> flat) {
        for (int i = 0; i < flat.size(); i++) {
            if (!Long.valueOf(i + 1).equals(flat.get(i).get("index"))) {
                return false;
            }
        }
        return true;
    }

    /** Taille réelle écrite d'un nœud seul (enfants vidés), virgule de séparation comprise. */
    private static long writtenNodeBytes(Map<?, ?> item) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : item.entrySet()) {
            copy.put((String) entry.getKey(), "children".equals(entry.getKey())
                    ? Collections.emptyList() : entry.getValue());
        }
        return BridgeJson.writeBytes(copy).length + 1;
    }

    /** 1.30 (P2) : plafond en octets de la lecture d'écran, coupure propre, estimation jamais trop basse. */
    private static void bytes130() {
        String[] samples = {"abc", "é", "中文", "😀", "a\uD800b", "\uDC00", "\u0001", "\"guillemets\"", "deux\nlignes",
            "  ", "\\ \t \r", "", "😀\uD800", "ÿ߿ࠀ"};
        boolean exact = true;
        for (String s : samples) {
            exact &= BridgeJson.jsonStringBytes(s) == BridgeJson.writeBytes(s).length;
        }
        expect("1.30 : jsonStringBytes = taille réelle écrite (ASCII, é, CJK, emoji, surrogat isolé, contrôle, …)",
                exact);

        long tooBig = 24L * 1024 * 1024;
        String cjk = "中".repeat(ScreenDump.TEXT_MAX_CHARS);
        ScreenDump.Stats cjkStats = new ScreenDump.Stats();
        Map<String, Object> cjkState = ScreenDump.state(wideOf(3050, cjk), phone(), 10, 10, cjkStats);
        byte[] cjkBody = BridgeFormat.success(cjkState);
        expect("1.30 : arbre CJK énorme : coupé octets oui", cjkStats.cutBytes());
        expect("1.30 : arbre CJK énorme : réponse <= MAX_BYTES + 64 Kio et < 24 Mio",
                cjkBody.length <= ScreenDump.MAX_BYTES + 64 * 1024 && cjkBody.length < tooBig);
        expect("1.30 : arbre CJK énorme : écrit sans erreur et fermé", written(cjkState)
                && cjkBody[cjkBody.length - 1] == '}');
        boolean parsed;
        try {
            parsed = BridgeJson.parse(cjkBody) instanceof Map;
        } catch (BridgeJson.ParseError | RuntimeException e) {
            parsed = false;
        }
        expect("1.30 : arbre CJK énorme : JSON valide (relu par BridgeJson.parse)", parsed);
        List<Map<?, ?>> cjkFlat = new ArrayList<>();
        walk((Map<?, ?>) ((List<?>) cjkState.get("a11y_tree")).get(0), cjkFlat);
        expect("1.30 : arbre CJK énorme : index de 1 à n sans trou", contiguous(cjkFlat)
                && cjkFlat.size() == cjkStats.nodes() && cjkFlat.size() < 3051);
        boolean covers = true;
        for (Map<?, ?> item : cjkFlat) {
            covers &= ScreenDump.nodeBytes(item) >= writtenNodeBytes(item);
        }
        expect("1.30 : estimation de chaque nœud >= sa taille réelle écrite", covers);
        cjkBody = null;
        cjkState = null;
        cjkFlat = null;

        String emoji = "😀".repeat(ScreenDump.TEXT_MAX_CHARS);
        ScreenDump.Stats emojiStats = new ScreenDump.Stats();
        Map<String, Object> emojiState = ScreenDump.state(wideOf(3050, emoji), phone(), 10, 10, emojiStats);
        byte[] emojiBody = BridgeFormat.success(emojiState);
        expect("1.30 : arbre emoji énorme : coupé octets oui, < 24 Mio", emojiStats.cutBytes()
                && emojiBody.length < tooBig && emojiBody.length <= ScreenDump.MAX_BYTES + 64 * 1024);
        emojiBody = null;
        emojiState = null;

        String ascii = "a".repeat(4000);
        ScreenDump.Stats asciiStats = new ScreenDump.Stats();
        FakeNode asciiTree = wideOf(3000, ascii);
        Map<String, Object> asciiState = ScreenDump.state(asciiTree, phone(), 10, 10, asciiStats);
        expect("1.30 : arbre ASCII 3000 × 4000 : pas coupé octets, coupé nœuds comme avant", !asciiStats.cutBytes()
                && asciiStats.cutNodes() && asciiStats.nodes() == ScreenDump.MAX_NODES);
        expect("1.30 : arbre ASCII : forme identique à l'appel sans Stats",
                asciiState.equals(ScreenDump.state(asciiTree, phone(), 10, 10)));
        expect("1.30 : arbre ASCII : écrit sans erreur", written(asciiState));
        asciiState = null;

        FakeNode small = chainOf(4);
        ScreenDump.Stats smallStats = new ScreenDump.Stats();
        Map<String, Object> smallState = ScreenDump.state(small, phone(), 3, 4, smallStats);
        expect("1.30 : petit arbre : coupé octets non, sortie identique à l'appel sans Stats", !smallStats.cutBytes()
                && java.util.Arrays.equals(BridgeJson.writeBytes(smallState),
                        BridgeJson.writeBytes(ScreenDump.state(small, phone(), 3, 4))));
        expect("1.30 : plafond 16 Mio, sous les 24 Mio du serveur", ScreenDump.MAX_BYTES == 16L * 1024 * 1024);
    }

    private static ScreenDump.Phone phone() {
        return new ScreenDump.Phone("app.essai", "", "", null, false, false);
    }

    private static void walk(Map<?, ?> item, List<Map<?, ?>> out) {
        out.add(item);
        for (Object child : (List<?>) item.get("children")) {
            walk((Map<?, ?>) child, out);
        }
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
