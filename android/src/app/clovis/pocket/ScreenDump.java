package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lecture d'écran au format RÉEL du Portal (lot 3, L5 ; fixture, section `screen`), java pur, testée par
 * ScreenDumpCheck avec de faux nœuds. Rend {@code {a11y_tree:[racine], phone_state:{…}, device_context:{…}}} :
 * un seul nœud racine, enfants imbriqués dans `children`, `index` compté à partir de 1 en profondeur d'abord (unique,
 * stable pour un écran identique), `bounds` « l, t, r, b », `className` complet, `resourceId` et `text` jamais null.
 * Champ de mot de passe : `text` vide et `password: true`, le contenu n'est jamais lu. Nœud invisible : écarté avec
 * ses enfants (la racine est toujours gardée). Bornes : profondeur, nombre de nœuds, longueur de texte et (1.30) taille
 * en octets du JSON écrit plafonnées ; une coupure arrête d'ajouter des nœuds, jamais au milieu d'une chaîne.
 * Aucun texte n'est gardé entre deux appels ni journalisé.
 */
final class ScreenDump {
    static final int MAX_NODES = 3000;
    static final int MAX_DEPTH = 80;
    static final int TEXT_MAX_CHARS = 2000;
    /**
     * 1.30 : octets UTF-8 du JSON écrit, au plus (avant le dernier nœud ajouté). Le serveur refuse au-delà de 24 Mio
     * ({@code phone_bridge.MAX_RESPONSE_BYTES}) ; le pire écran ASCII fait environ 12,5 Mo et n'est donc jamais coupé.
     */
    static final long MAX_BYTES = 16L * 1024 * 1024;
    /** Clés, ponctuation, index et virgule d'un nœud, au-delà de ses chaînes (mesuré : environ 75). */
    static final int NODE_OVERHEAD_BYTES = 96;
    /** Clé {@code contentDescription} et sa ponctuation. */
    private static final int DESCRIPTION_OVERHEAD_BYTES = 24;
    /** {@code ,"password":true}. */
    private static final int PASSWORD_BYTES = 16;

    /** Nœud d'accessibilité vu par le banc ou par l'adaptateur Android. Les enfants rendus sont libérés par dump. */
    interface Node {
        String className();

        /** Texte affiché (null permis) ; jamais demandé sur un champ de mot de passe. */
        String text();

        String contentDescription();

        String resourceId();

        boolean password();

        boolean visible();

        /** {gauche, haut, droite, bas} à l'écran. */
        int[] bounds();

        int childCount();

        /** Enfant `i`, ou null s'il a disparu entre-temps. */
        Node child(int i);

        /** Rend le nœud à Android (recyclage) ; sans effet dans les bancs. */
        void release();
    }

    /** Ce que phone_state dit de l'écran, lu au même moment que l'arbre. */
    static final class Phone {
        final String packageName;
        final String activityName;
        final String currentApp;
        /** null : aucun élément n'a le focus de saisie. */
        final String focusedResourceId;
        final boolean editable;
        final boolean keyboardVisible;

        Phone(String packageName, String activityName, String currentApp, String focusedResourceId, boolean editable,
              boolean keyboardVisible) {
            this.packageName = orEmpty(packageName);
            this.activityName = orEmpty(activityName);
            this.currentApp = orEmpty(currentApp);
            this.focusedResourceId = focusedResourceId;
            this.editable = editable;
            this.keyboardVisible = keyboardVisible;
        }
    }

    /** Structure d'un arbre lu (1.29, journal) : nombres seulement. Remplie par state(), puis seulement lue. */
    static final class Stats {
        private int nodes;
        private int maxDepth;
        private boolean cutDepth;
        private boolean cutNodes;
        private boolean cutBytes;

        int nodes() {
            return nodes;
        }

        int maxDepth() {
            return maxDepth;
        }

        boolean cutDepth() {
            return cutDepth;
        }

        boolean cutNodes() {
            return cutNodes;
        }

        /** 1.30 : des nœuds ont été écartés parce que la réponse aurait dépassé {@link #MAX_BYTES}. */
        boolean cutBytes() {
            return cutBytes;
        }
    }

    private ScreenDump() {
    }

    /** État complet de l'écran (forme du Portal + device_context). `root` n'est pas libéré ici. */
    static Map<String, Object> state(Node root, Phone phone, int width, int height) {
        return state(root, phone, width, height, null);
    }

    /** Comme {@link #state(Node, Phone, int, int)}, en remplissant `stats` (null permis) ; forme rendue identique. */
    static Map<String, Object> state(Node root, Phone phone, int width, int height, Stats stats) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> tree = new ArrayList<>();
        int[] counter = {0};
        long[] bytes = {0};
        if (root != null) {
            tree.add(node(root, counter, bytes, 0, stats));
        }
        if (stats != null) {
            stats.nodes = counter[0];
        }
        out.put("a11y_tree", Collections.unmodifiableList(tree));
        out.put("phone_state", phoneState(phone));
        Map<String, Object> size = new LinkedHashMap<>();
        size.put("width", (long) Math.max(0, width));
        size.put("height", (long) Math.max(0, height));
        out.put("device_context", Collections.singletonMap("screen_bounds", Collections.unmodifiableMap(size)));
        return Collections.unmodifiableMap(out);
    }

    static Map<String, Object> phoneState(Phone phone) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("activityName", phone.activityName);
        out.put("currentApp", phone.currentApp);
        if (phone.focusedResourceId != null) {
            out.put("focusedElement", Collections.singletonMap("resourceId", (Object) phone.focusedResourceId));
        }
        out.put("isEditable", phone.editable);
        out.put("keyboardVisible", phone.keyboardVisible);
        out.put("packageName", phone.packageName);
        return Collections.unmodifiableMap(out);
    }

    /** « l, t, r, b » comme le Portal ; bornes absentes -> « 0, 0, 0, 0 ». */
    static String bounds(int[] box) {
        if (box == null || box.length != 4) {
            return "0, 0, 0, 0";
        }
        return box[0] + ", " + box[1] + ", " + box[2] + ", " + box[3];
    }

    /**
     * Octets estimés d'un nœud rendu, sans ses enfants (pure) : jamais moins que sa taille réelle écrite, virgule de
     * séparation comprise ({@link BridgeJson#jsonStringBytes} est exact pour les chaînes).
     */
    static long nodeBytes(Map<?, ?> node) {
        long bytes = NODE_OVERHEAD_BYTES;
        for (String key : new String[] {"bounds", "className", "resourceId", "text"}) {
            Object value = node.get(key);
            bytes += BridgeJson.jsonStringBytes(value instanceof String ? (String) value : "");
        }
        Object description = node.get("contentDescription");
        if (description instanceof String) {
            bytes += DESCRIPTION_OVERHEAD_BYTES + BridgeJson.jsonStringBytes((String) description);
        }
        if (node.containsKey("password")) {
            bytes += PASSWORD_BYTES;
        }
        return bytes;
    }

    /**
     * `counter[0]` = dernier index donné ; `bytes[0]` = octets estimés déjà rendus ; parcours en profondeur d'abord,
     * préordre.
     */
    private static Map<String, Object> node(Node source, int[] counter, long[] bytes, int depth, Stats stats) {
        counter[0]++;
        if (stats != null) {
            stats.maxDepth = Math.max(stats.maxDepth, depth);
            if (depth == MAX_DEPTH && source.childCount() > 0) {
                stats.cutDepth = true;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bounds", bounds(source.bounds()));
        List<Object> children = new ArrayList<>();
        out.put("children", children);
        out.put("className", orEmpty(source.className()));
        out.put("index", (long) counter[0]);
        out.put("resourceId", orEmpty(source.resourceId()));
        boolean password = source.password();
        out.put("text", password ? "" : clip(source.text()));
        String description = password ? "" : clip(source.contentDescription());
        if (!description.isEmpty()) {
            out.put("contentDescription", description);
        }
        if (password) {
            out.put("password", Boolean.TRUE);
        }
        bytes[0] += nodeBytes(out);
        if (depth < MAX_DEPTH) {
            int count = Math.max(0, source.childCount());
            int i = 0;
            for (; i < count && counter[0] < MAX_NODES && bytes[0] < MAX_BYTES; i++) {
                Node child = source.child(i);
                if (child == null) {
                    continue;
                }
                try {
                    if (child.visible()) {
                        children.add(node(child, counter, bytes, depth + 1, stats));
                    }
                } finally {
                    child.release();
                }
            }
            if (stats != null && i < count && counter[0] >= MAX_NODES) {
                stats.cutNodes = true;
            }
            if (stats != null && i < count && bytes[0] >= MAX_BYTES) {
                stats.cutBytes = true;
            }
        }
        out.put("children", Collections.unmodifiableList(children));
        return Collections.unmodifiableMap(out);
    }

    static String clip(String text) {
        String value = orEmpty(text);
        if (value.codePointCount(0, value.length()) <= TEXT_MAX_CHARS) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, TEXT_MAX_CHARS));
    }

    static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
