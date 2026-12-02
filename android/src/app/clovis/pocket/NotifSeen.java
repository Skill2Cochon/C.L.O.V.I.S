package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 1.69, « applications que Clovis gère » : paquets qui ont déjà posté une notification, pour que la page les liste sans
 * que l'utilisateur cherche. Le NOM DU PAQUET seul est gardé (jamais un titre, un texte ni un extra), avec le jour de la dernière
 * vue ; 200 paquets au plus, le plus ancien part le premier. Sert seulement à l'affichage : aucun autre effet, aucun envoi.
 * Partie pure ({@link #merge}, {@link #encode}, {@link #decode}, {@link #jsonArray}) testée par NotifSeenCheck ; l'écriture
 * ({@link #note}) se fait au plus une fois par paquet et par jour (cache en mémoire).
 */
final class NotifSeen {
    static final int MAX = 200;
    private static final String PREFS = "notif_seen";
    private static final String KEY = "seen";
    private static final long DAY_MS = 24L * 3600L * 1000L;

    /** Paquet -> jour de la dernière vue (jours depuis 1970), du plus ancien au plus récent. Protégé par {@code NotifSeen.class}. */
    private static Map<String, Integer> cache;

    private NotifSeen() {
    }

    /**
     * Nouvelle table : {@code pkg} ajouté ou mis à jour au jour {@code day} (et rangé en dernier) ; au-delà de {@code max}
     * entrées, le plus ancien (jour le plus petit, puis le premier rangé) est évincé. {@code current} n'est jamais modifiée ;
     * un paquet invalide rend une copie inchangée.
     */
    static Map<String, Integer> merge(Map<String, Integer> current, String pkg, int day, int max) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (current != null) {
            out.putAll(current);
        }
        if (!NotifLevels.validPackage(pkg)) {
            return out;
        }
        out.remove(pkg);
        out.put(pkg, day);
        int limit = Math.max(1, max);
        while (out.size() > limit) {
            String oldest = null;
            int oldestDay = Integer.MAX_VALUE;
            for (Map.Entry<String, Integer> e : out.entrySet()) {
                if (e.getValue() < oldestDay) {
                    oldest = e.getKey();
                    oldestDay = e.getValue();
                }
            }
            out.remove(oldest);
        }
        return out;
    }

    /** « paquet=jour » une ligne par entrée ; ce que {@link #decode} relit. */
    static String encode(Map<String, Integer> table) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, Integer> e : table.entrySet()) {
            b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return b.toString();
    }

    /** Relecture tolérante : ligne invalide ignorée, 200 entrées au plus (les dernières lues). */
    static Map<String, Integer> decode(String raw) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        for (String line : raw.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String pkg = line.substring(0, eq);
            try {
                int day = Integer.parseInt(line.substring(eq + 1).trim());
                out = merge(out, pkg, day, MAX);
            } catch (NumberFormatException e) {
                // ligne illisible : ignorée
            }
        }
        return out;
    }

    /** Tableau JSON des paquets (le motif d'un paquet n'a ni guillemet ni barre oblique : aucun échappement). */
    static String jsonArray(Collection<String> packages) {
        StringBuilder b = new StringBuilder("[");
        boolean first = true;
        for (String p : packages) {
            if (!NotifLevels.validPackage(p)) {
                continue;
            }
            b.append(first ? "\"" : ",\"").append(p).append('"');
            first = false;
        }
        return b.append(']').toString();
    }

    static int today() {
        return (int) (System.currentTimeMillis() / DAY_MS);
    }

    private static Map<String, Integer> load(Context context) {
        if (cache == null) {
            SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            cache = decode(prefs.getString(KEY, ""));
        }
        return cache;
    }

    /** Note qu'une notification de ce paquet est arrivée (nom seul). Une écriture par paquet et par jour au plus. */
    static void note(Context context, String pkg) {
        if (context == null || !NotifLevels.validPackage(pkg)) {
            return;
        }
        int day = today();
        synchronized (NotifSeen.class) {
            Integer last = load(context).get(pkg);
            if (last != null && last == day) {
                return;
            }
            cache = merge(cache, pkg, day, MAX);
            context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY, encode(cache)).apply();
        }
    }

    /** Paquets vus, du plus récent au plus ancien, en tableau JSON (pour {@code getNotifSeen}). */
    static String json(Context context) {
        List<String> packages;
        synchronized (NotifSeen.class) {
            packages = new ArrayList<>(load(context).keySet());
        }
        Collections.reverse(packages);
        return jsonArray(packages);
    }
}
