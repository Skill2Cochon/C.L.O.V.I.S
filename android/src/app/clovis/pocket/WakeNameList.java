package app.clovis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Noms proposés au réveil (lot 4, §1 écran 3) : 2 à 3 syllabes, jamais « Jarvis » (marque), chacun avec des leurres
 * proches choisis à la main. Vocabulaire vérifié le 15/11/2026 sur vosk-model-small-fr-0.22 (le nom et tous ses leurres
 * sont connus du modèle). Banc audio ({@code WakeVerifyCheck}) : PAS encore passé sur ces noms (il demande le modèle et
 * des WAV de synthèse par nom) ; d'où {@code bench: "non vérifié au banc"} dans le JSON pour la page.
 * Les noms courants (prénoms usuels, mots de tous les jours) sont écartés : ils réveilleraient à tort.
 */
final class WakeNameList {
    static final String BENCH_STATUS = "non vérifié au banc";

    static final List<WakeName> PROPOSED = Collections.unmodifiableList(Arrays.asList(
            WakeName.proposal("Hector", "secteur", "lecteur", "acteur", "docteur", "hectare", "recteur"),
            WakeName.proposal("Oscar", "escale", "oscille", "casque", "cascade", "sacre"),
            WakeName.proposal("Orion", "horizon", "oignon", "aurions", "union", "aurore", "million"),
            WakeName.proposal("Pégase", "page", "gaz", "cage", "base", "bagage"),
            WakeName.proposal("Zéphyr", "désir", "saphir", "plaisir", "fil", "réfléchir", "zéro"),
            WakeName.proposal("Ulysse", "lisse", "glisse", "hélice", "police", "justice", "lys"),
            WakeName.proposal("Balthazar", "bazar", "hasard", "salsa", "balance", "catalan"),
            WakeName.proposal("Archibald", "archive", "archer", "archipel", "chimie"),
            WakeName.proposal("Gaspard", "gaspiller", "départ", "gars", "bavard", "regard", "part"),
            WakeName.proposal("Léonard", "lion", "renard", "léopard", "canard", "regard"),
            WakeName.proposal("Neptune", "fortune", "lune", "tribune", "plume", "nette"),
            WakeName.proposal("Saturne", "nocturne", "saturé", "taciturne", "tourne", "retour"),
            WakeName.proposal("Cassandre", "cendre", "casser", "scandale", "attendre", "entendre", "descendre"),
            WakeName.proposal("Athéna", "antenne", "attention", "tenant", "athée", "ananas"),
            WakeName.proposal("Octave", "cave", "octobre", "active", "épave"),
            WakeName.proposal("Edison", "raison", "maison", "saison", "poison", "édition", "bison"),
            WakeName.proposal("Newton", "neutre", "nuit", "menton", "mouton", "bouton"),
            WakeName.proposal("Sirius", "sérieux", "cirque", "curieux", "virus", "sirop"),
            WakeName.proposal("Andromède", "remède", "intermède", "andouille", "dromadaire"),
            WakeName.proposal("Hermès", "messe", "kermesse", "herbe", "tendresse", "permis"),
            WakeName.proposal("Apollon", "ballon", "salon", "pavillon", "papillon", "pantalon", "poulet"),
            WakeName.proposal("Merlin", "moulin", "malin", "marin", "merle", "matin"),
            WakeName.proposal("Sherlock", "cherche", "choc", "bloc", "phoque", "chèque"),
            WakeName.proposal("Watson", "wagon", "ouate", "maison", "tonton"),
            WakeName.proposal("Alfred", "affreux", "frère", "froid", "algue", "freine"),
            WakeName.proposal("Nestor", "trésor", "castor", "dehors", "nettoie", "restaurant"),
            WakeName.proposal("Ambroise", "framboise", "chamois", "ardoise", "bourgeoise", "toise"),
            WakeName.proposal("Barnabé", "bébé", "bavarder", "barbe", "cabaret", "abbé"),
            WakeName.proposal("Isidore", "adore", "isolé", "dorer", "si"),
            WakeName.proposal("Hippolyte", "politique", "polie", "hypocrite", "épilogue", "insolite"),
            WakeName.proposal("Théodore", "adore", "téléphone", "théorie", "décor", "dehors"),
            WakeName.proposal("Kepler", "képi", "plaire", "épeler", "clair"),
            WakeName.proposal("Voltaire", "volontaire", "voleur", "terre", "militaire", "volet"),
            WakeName.proposal("Galilée", "galerie", "gelée", "allée", "galette", "salle"),
            WakeName.proposal("Copernic", "pique-nique", "panique", "technique", "copain", "comprends"),
            WakeName.proposal("Platon", "plateau", "bâton", "plafond", "menton", "tonton"),
            WakeName.proposal("Socrate", "sauce", "crabe", "carte", "démocrate", "sortie"),
            WakeName.proposal("Gédéon", "géant", "région", "pion", "guéri"),
            WakeName.proposal("Anatole", "école", "parole", "totale", "tôle", "natal"),
            WakeName.proposal("Nova", "nouveau", "novembre", "nos", "nombre")));

    private WakeNameList() {
    }

    /** Proposition dont le nom, sans accents ni casse, vaut {@code plain} ; null sinon. */
    static WakeName find(String plain) {
        for (WakeName name : PROPOSED) {
            if (WakeName.plain(name.display).equals(plain)) {
                return name;
            }
        }
        return null;
    }

    /**
     * JSON pour la page : {@code {"names":[{"name","syllables","bench"}],"bench_status"}} ; jamais « Jarvis ». Écrit à la
     * main (classe pure, testée sans Android) : les noms ne contiennent que des lettres, aucun échappement n'est requis.
     */
    static String json() {
        StringBuilder out = new StringBuilder("{\"names\":[");
        for (int i = 0; i < PROPOSED.size(); i++) {
            WakeName name = PROPOSED.get(i);
            out.append(i == 0 ? "" : ",").append("{\"name\":\"").append(name.display).append("\",\"syllables\":")
                    .append(WakeName.roughSyllables(name.display)).append(",\"bench\":\"").append(BENCH_STATUS)
                    .append("\"}");
        }
        return out.append("],\"bench_status\":\"").append(BENCH_STATUS).append("\"}").toString();
    }
}
