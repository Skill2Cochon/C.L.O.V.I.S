package app.jarvis.pocket;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Avis d'appel vus par l'écouteur de notifications (1.36, lot 4) : table immuable clé -> (paquet, heure de publication,
 * « sonnerie »). Remplace {@code CallPackage}. Métadonnées seulement : ni titre, ni texte, ni extra. Le paquet de l'appel
 * est celui de l'avis frais, s'il est seul de son espèce. Java pur : chaque changement rend une nouvelle table.
 */
final class CallNotices {
    private static final CallNotices EMPTY = new CallNotices(Collections.<String, Entry>emptyMap());

    private static final class Entry {
        final String pkg;
        final long postedMs;
        final boolean ringing;

        Entry(String pkg, long postedMs, boolean ringing) {
            this.pkg = pkg;
            this.postedMs = postedMs;
            this.ringing = ringing;
        }
    }

    private final Map<String, Entry> entries;

    private CallNotices(Map<String, Entry> entries) {
        this.entries = entries;
    }

    static CallNotices none() {
        return EMPTY;
    }

    /**
     * Un avis est apparu ou a changé. Paquet ou clé vide : rien ne change. Une mise à jour garde l'heure d'origine (un
     * chronomètre qui se rafraîchit ne rajeunit pas l'avis) et prend le dernier drapeau « sonnerie ».
     */
    CallNotices posted(String key, String pkg, long postedMs, boolean ringing) {
        if (key == null || key.isEmpty() || pkg == null || pkg.isEmpty()) {
            return this;
        }
        Map<String, Entry> copy = new LinkedHashMap<>(entries);
        Entry old = copy.get(key);
        copy.put(key, new Entry(pkg, old == null ? postedMs : Math.min(old.postedMs, postedMs), ringing));
        return new CallNotices(Collections.unmodifiableMap(copy));
    }

    /** Retrait par clé ; une clé inconnue ne change rien. */
    CallNotices removed(String key) {
        if (key == null || !entries.containsKey(key)) {
            return this;
        }
        Map<String, Entry> copy = new LinkedHashMap<>(entries);
        copy.remove(key);
        return copy.isEmpty() ? EMPTY : new CallNotices(Collections.unmodifiableMap(copy));
    }

    /** Écouteur déconnecté : on ne voit plus rien. */
    CallNotices cleared() {
        return EMPTY;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    int size() {
        return entries.size();
    }

    /**
     * L'avis compte-t-il comme un appel ? Catégorie appel ET (« en cours » OU écran plein). Une mise à jour qui ne remplit
     * plus ces critères (un appel devenu « manqué » sous la même clé) doit retirer l'avis, sinon il reste des heures.
     */
    static boolean counts(boolean callCategory, boolean ongoing, boolean fullScreen) {
        return callCategory && (ongoing || fullScreen);
    }

    /**
     * Paquet de l'appel : rattaché à SON avis, c'est-à-dire un avis frais (publié il y a moins de {@code freshMs}) ; si
     * les avis frais viennent de plusieurs paquets, c'est ambigu et rien n'est attribué (jamais de démarrage automatique
     * sur le mauvais paquet). Un vieil avis (salon vocal ouvert depuis longtemps) ne désigne jamais l'appel. Vide si aucun.
     */
    String callPackage(long nowMs, long freshMs) {
        String found = "";
        for (Entry e : entries.values()) {
            if (nowMs - e.postedMs >= freshMs) {
                continue;
            }
            if (found.isEmpty()) {
                found = e.pkg;
            } else if (!found.equals(e.pkg)) {
                return "";
            }
        }
        return found;
    }

    /** Un avis de ce paquet porte l'écran plein ET a été publié il y a moins de {@code freshMs} : la sonnerie d'une messagerie. */
    boolean freshRinging(String pkg, long nowMs, long freshMs) {
        for (Entry e : entries.values()) {
            if (e.ringing && e.pkg.equals(pkg) && nowMs - e.postedMs < freshMs) {
                return true;
            }
        }
        return false;
    }
}
