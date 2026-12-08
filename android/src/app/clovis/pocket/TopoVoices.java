package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Version 0 du topo autonome : choix des DEUX voix françaises de l'échantillon d'écoute. Logique PURE (aucune classe
 * Android) : la liste des voix du téléphone arrive en {@link Entry}, le résultat est un {@link Pick}.
 *
 * <p>Ordre des voix : français seulement, celles de la région du téléphone d'abord, hors ligne de préférence, meilleure
 * qualité d'abord, nom en dernier pour que le résultat soit stable. A = la voix actuelle de Clovis si elle est française,
 * sinon la première de cet ordre. B = la première autre voix dont le locuteur diffère (le locuteur se lit dans le nom
 * d'une voix Google, « fr-fr-x-<b>frb</b>-local » ; si un nom ne le dit pas, les deux voix comptent comme différentes).
 * Une voix qui ne diffère de A que par le réseau (même locuteur) ne fait pas une seconde voix.
 *
 * <p>Les paires sont numérotées : (L0,L1…) puis (L1,L2…)… avec L0 = A ; l'index tourne (modulo le nombre de paires).
 */
final class TopoVoices {
    private TopoVoices() {
    }

    /** Une voix du téléphone : nom technique, langue (« fr-FR »), réseau requis, qualité (valeur Android, plus grand = mieux). */
    static final class Entry {
        final String name;
        final String language;
        final boolean networkRequired;
        final int quality;

        Entry(String name, String language, boolean networkRequired, int quality) {
            this.name = name == null ? "" : name;
            this.language = language == null ? "" : language;
            this.networkRequired = networkRequired;
            this.quality = quality;
        }
    }

    /** Résultat : {@code a} null = aucune voix française ; {@code b} null = une seule voix (le texte {@code say} le dit). */
    static final class Pick {
        final Entry a;
        final Entry b;
        final int pairIndex;
        final int pairCount;
        final String say;

        Pick(Entry a, Entry b, int pairIndex, int pairCount, String say) {
            this.a = a;
            this.b = b;
            this.pairIndex = pairIndex;
            this.pairCount = pairCount;
            this.say = say;
        }

        boolean single() {
            return a != null && b == null;
        }
    }

    static final String SAY_NONE = UiText.t("topo_no_voice", "Aucune voix française installée : rien à écouter.");
    static final String SAY_SINGLE = UiText.t("topo_single_voice", "Une seule voix française utilisable : l'échantillon se lira à une seule voix.");

    /**
     * @param all     toutes les voix du moteur (non françaises comprises, doublons tolérés)
     * @param region  région du téléphone (« FR », « BE »… ; vide si inconnue)
     * @param current nom de la voix actuelle de Clovis (vide si aucune)
     * @param index   numéro de paire demandé (0 = la première ; tourne s'il dépasse, négatif toléré)
     */
    static Pick choose(List<Entry> all, String region, String current, int index) {
        List<Entry> french = frenchSorted(all, region);
        if (french.isEmpty()) {
            return new Pick(null, null, 0, 0, SAY_NONE);
        }
        Entry a = french.get(0);
        String wanted = current == null ? "" : current;
        for (Entry e : french) {
            if (!wanted.isEmpty() && e.name.equals(wanted)) {
                a = e;
                break;
            }
        }
        List<Entry> line = new ArrayList<>();
        line.add(a);
        for (Entry e : french) {
            if (e != a) {
                line.add(e);
            }
        }
        List<Entry[]> pairs = new ArrayList<>();
        for (int i = 0; i < line.size(); i++) {
            for (int j = i + 1; j < line.size(); j++) {
                if (!sameSpeaker(line.get(i), line.get(j))) {
                    pairs.add(new Entry[] {line.get(i), line.get(j)});
                }
            }
        }
        if (pairs.isEmpty()) {
            return new Pick(a, null, 0, 0, SAY_SINGLE);
        }
        int n = pairs.size();
        int wrapped = ((index % n) + n) % n;
        Entry[] pair = pairs.get(wrapped);
        return new Pick(pair[0], pair[1], wrapped, n, UiText.t("topo_pair", "Paire %1$d sur %2$d.", wrapped + 1, n));
    }

    /** Les voix françaises, sans doublon de nom, dans l'ordre décrit plus haut. */
    static List<Entry> frenchSorted(List<Entry> all, String region) {
        List<Entry> out = new ArrayList<>();
        if (all == null) {
            return out;
        }
        List<String> seen = new ArrayList<>();
        for (Entry e : all) {
            if (e != null && !e.name.isEmpty() && isWanted(e.language) && !seen.contains(e.name)) {
                seen.add(e.name);
                out.add(e);
            }
        }
        final String wantedRegion = normalRegion(region);
        Collections.sort(out, (x, y) -> {
            int byRegion = Boolean.compare(regionOf(y.language).equals(wantedRegion) && !wantedRegion.isEmpty(),
                    regionOf(x.language).equals(wantedRegion) && !wantedRegion.isEmpty());
            if (byRegion != 0) {
                return byRegion;
            }
            int byNetwork = Boolean.compare(x.networkRequired, y.networkRequired);
            if (byNetwork != 0) {
                return byNetwork;
            }
            int byQuality = Integer.compare(y.quality, x.quality);
            return byQuality != 0 ? byQuality : x.name.compareTo(y.name);
        });
        return out;
    }

    /** Langue des voix cherchées : « fr » (le comportement d'origine) tant que TopoSynth n'a pas posé celle du réglage. */
    static volatile String wantedLanguage = "fr";

    /** La voix est-elle dans la langue voulue ? Français : {@link #isFrench} ; autre langue : même code de langue. */
    static boolean isWanted(String language) {
        String wanted = wantedLanguage;
        return "fr".equals(wanted) ? isFrench(language) : languagePart(language).equals(wanted);
    }

    /** « fr », « fra », « fr-FR », « fr_BE », « fra-FRA » : français ; « fry » (frison) ou « fil » non. */
    static boolean isFrench(String language) {
        String lang = languagePart(language);
        return lang.equals("fr") || lang.equals("fra");
    }

    /** Région en deux lettres majuscules (« FR »), vide si absente ou inconnue ; « FRA », « BEL », « CAN », « CHE » acceptés. */
    static String regionOf(String language) {
        String tag = language == null ? "" : language.replace('_', '-');
        int dash = tag.indexOf('-');
        return dash < 0 ? "" : normalRegion(tag.substring(dash + 1));
    }

    private static String normalRegion(String raw) {
        if (raw == null) {
            return "";
        }
        int dash = raw.indexOf('-');
        String r = (dash < 0 ? raw : raw.substring(0, dash)).trim().toUpperCase(Locale.ROOT);
        switch (r) {
            case "FRA":
                return "FR";
            case "BEL":
                return "BE";
            case "CAN":
                return "CA";
            case "CHE":
                return "CH";
            case "LUX":
                return "LU";
            default:
                return r.length() == 2 ? r : "";
        }
    }

    private static String languagePart(String language) {
        String tag = language == null ? "" : language.replace('_', '-');
        int dash = tag.indexOf('-');
        return (dash < 0 ? tag : tag.substring(0, dash)).trim().toLowerCase(Locale.ROOT);
    }

    /** Locuteur lu dans le nom (« fr-fr-x-frb-local » donne « frb ») ; vide si le nom ne le dit pas. */
    static String speakerOf(String voiceName) {
        if (voiceName == null) {
            return "";
        }
        int marker = voiceName.indexOf("-x-");
        if (marker < 0) {
            return "";
        }
        String rest = voiceName.substring(marker + 3);
        int dash = rest.indexOf('-');
        return (dash < 0 ? rest : rest.substring(0, dash)).toLowerCase(Locale.ROOT);
    }

    /** Même locuteur lisible des deux côtés : ce n'est pas une seconde voix. Un nom illisible compte comme différent. */
    static boolean sameSpeaker(Entry x, Entry y) {
        String sx = speakerOf(x.name);
        return !sx.isEmpty() && sx.equals(speakerOf(y.name));
    }

    /**
     * Choisit UNE seule voix masculine française de haute qualité pour le secours local solo :
     * préfère le réseau ({@code frb-network}) quand {@code preferNetwork} vaut vrai, et retombe
     * proprement sur la meilleure voix masculine hors ligne sinon, sans jamais choisir une voix féminine
     * tant qu'une voix masculine existe.
     */
    static Entry chooseSoloMale(List<Entry> all, String region, String preferred, boolean preferNetwork) {
        List<Entry> wanted = frenchSorted(all, region);
        if (wanted.isEmpty()) {
            return null;
        }
        String prefName = preferred == null ? "" : preferred;
        Entry prefEntry = null;
        for (Entry e : wanted) {
            if (!prefName.isEmpty() && e.name.equals(prefName) && maleRank(e) > 0) {
                prefEntry = e;
                break;
            }
        }
        if (prefEntry != null) {
            Entry upgraded = null;
            for (Entry e : wanted) {
                if (e.networkRequired == preferNetwork && (e == prefEntry || sameSpeaker(prefEntry, e))) {
                    if (upgraded == null || e.quality > upgraded.quality) {
                        upgraded = e;
                    }
                }
            }
            return upgraded != null ? upgraded : prefEntry;
        }
        final String wantedRegion = normalRegion(region);
        List<Entry> sorted = new ArrayList<>(wanted);
        Collections.sort(sorted, (x, y) -> {
            int byMale = Integer.compare(maleRank(y), maleRank(x));
            if (byMale != 0) {
                return byMale;
            }
            int byNet = Boolean.compare(y.networkRequired == preferNetwork, x.networkRequired == preferNetwork);
            if (byNet != 0) {
                return byNet;
            }
            int byQual = Integer.compare(y.quality, x.quality);
            if (byQual != 0) {
                return byQual;
            }
            int byRegion = Boolean.compare(
                    regionOf(y.language).equals(wantedRegion) && !wantedRegion.isEmpty(),
                    regionOf(x.language).equals(wantedRegion) && !wantedRegion.isEmpty());
            return byRegion != 0 ? byRegion : x.name.compareTo(y.name);
        });
        return sorted.get(0);
    }

    /** Score masculinité d'une voix : 3 = frb (référence Google FR homme), 2 = autre homme connu, 1 = inconnu, 0 = femme. */
    static int maleRank(Entry e) {
        if (e == null) {
            return 0;
        }
        String sp = speakerOf(e.name);
        String lower = e.name.toLowerCase(Locale.ROOT);
        if (sp.equals("frb")) {
            return 3;
        }
        if (sp.equals("frd") || sp.equals("cab") || sp.equals("cad")
                || (lower.contains("male") && !lower.contains("female"))) {
            return 2;
        }
        if (sp.equals("fra") || sp.equals("frc") || sp.equals("vlf") || sp.equals("caa") || sp.equals("cac")
                || sp.equals("frca") || lower.contains("female")) {
            return 0;
        }
        return 1;
    }
}
