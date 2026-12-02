package app.clovis.pocket;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Niveaux de notification par application (1.48, L1), pur et immuable. Le serveur dit, pour chaque paquet, un des quatre
 * niveaux ; un paquet absent vaut {@code ignore}. L'app n'envoie JAMAIS une notification d'un paquet {@code ignore} :
 * aucun réseau, aucun réveil. Liste vide reçue = liste de secours (les 9 paquets par défaut en {@code inform}).
 */
final class NotifLevels {
    enum Level {
        IGNORE, SILENT, INFORM, IMPORTANT;

        String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        static Level of(String key) {
            if (key == null) {
                return null;
            }
            for (Level l : values()) {
                if (l.key().equals(key)) {
                    return l;
                }
            }
            return null;
        }
    }

    static final int MAX_APPS = 500;
    static final String DIALER = "com.google.android.dialer";
    /** Paquet valide : motif du contrat (au moins un point), 200 caractères au plus. */
    private static final Pattern PACKAGE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$");
    /** Les 9 paquets par défaut (8 messageries, composeur). 1.69 : Outlook n'en fait plus partie (case décochée d'office). */
    static final List<String> DEFAULT_PACKAGES = List.of("com.whatsapp", "com.whatsapp.w4b",
            "com.google.android.apps.messaging", "org.telegram.messenger", "org.thoughtcrime.securesms",
            "com.facebook.orca", "com.instagram.android", "com.google.android.gm", DIALER);

    /** 1.69 : vrai pour un nom de paquet du contrat (motif, 200 caractères au plus). */
    static boolean validPackage(String pkg) {
        return pkg != null && pkg.length() <= 200 && PACKAGE.matcher(pkg).matches();
    }

    private final Map<String, Level> levels;

    private NotifLevels(Map<String, Level> levels) {
        this.levels = Collections.unmodifiableMap(levels);
    }

    static NotifLevels defaults() {
        Map<String, Level> m = new LinkedHashMap<>();
        for (String p : DEFAULT_PACKAGES) {
            m.put(p, Level.INFORM);
        }
        return new NotifLevels(m);
    }

    /** Dictionnaire paquet -> niveau du serveur. Entrée invalide écartée ; aucun paquet utile : liste de secours. */
    static NotifLevels parse(Map<String, String> raw) {
        Map<String, Level> m = new LinkedHashMap<>();
        if (raw != null) {
            for (Map.Entry<String, String> e : raw.entrySet()) {
                String pkg = e.getKey();
                Level level = Level.of(e.getValue());
                if (m.size() >= MAX_APPS) {
                    break;
                }
                if (validPackage(pkg) && level != null
                        && level != Level.IGNORE) {
                    m.put(pkg, level);
                }
            }
        }
        return m.isEmpty() ? defaults() : new NotifLevels(m);
    }

    /** Ancienne forme (liste de paquets surveillés) : tous en {@code inform}. */
    static NotifLevels fromApps(Collection<String> apps) {
        Map<String, String> raw = new LinkedHashMap<>();
        if (apps != null) {
            for (String a : apps) {
                raw.put(a, "inform");
            }
        }
        return parse(raw);
    }

    Level levelOf(String pkg) {
        Level l = pkg == null ? null : levels.get(pkg);
        return l == null ? Level.IGNORE : l;
    }

    /** Vrai si une notification de ce paquet peut partir au serveur. */
    boolean sends(String pkg) {
        return levelOf(pkg) != Level.IGNORE;
    }

    /** Paquets de niveau différent de {@code ignore}. */
    Set<String> apps() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(levels.keySet()));
    }

    /** L'événement d'appel ne part que si le composeur n'est pas ignoré. */
    boolean callsEnabled() {
        return sends(DIALER);
    }

    int size() {
        return levels.size();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof NotifLevels && ((NotifLevels) o).levels.equals(levels);
    }

    @Override
    public int hashCode() {
        return levels.hashCode();
    }
}
