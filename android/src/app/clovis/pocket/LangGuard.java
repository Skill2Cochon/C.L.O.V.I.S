package app.clovis.pocket;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Garde de langue de la dictée (1.30, idée I08), java pur, testée par LangGuardCheck. Parakeet (multilingue, sans
 * option de langue) peut rendre de l'anglais pour une demande française dite très bas : on prend alors le texte de la
 * dictée française de secours (Vosk), si celui-ci contient au moins un mot français. On compte des mots-outils (mots de
 * 2 lettres ou plus, minuscules, sans accents) ; les anglicismes courants en français (ok, message, email, noms d'apps)
 * ne comptent pas comme de l'anglais. Le texte est une donnée : il n'est ni gardé ni journalisé ici.
 * Limite connue : « thé » sans accent donne « the », compté comme anglais.
 *
 * <p>1.81 : Vosk (modèle français) invente du français sur de l'anglais ; la bascule exige donc aussi que Vosk soit SÛR de
 * lui : au moins 2 mots et une confiance moyenne de ses mots d'au moins {@link #MIN_VOSK_CONFIDENCE}.
 */
final class LangGuard {
    /** Mots-outils français (sans accents). */
    static final Set<String> FRENCH = Set.of(
            "le", "la", "les", "un", "une", "des", "du", "de", "au", "aux", "ce", "cet", "cette", "ces", "mon", "ton",
            "son", "ma", "ta", "sa", "mes", "tes", "ses", "notre", "votre", "nos", "vos", "leur", "leurs", "quel",
            "quelle", "quels", "quelles", "chaque", "aucun", "aucune", "quelque", "quelques", "plusieurs", "certains",
            "certaines", "tout", "toute", "tous", "toutes", "autre", "autres", "meme", "memes", "tel", "telle",
            "tels", "je", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles", "moi", "toi", "soi", "lui", "eux",
            "me", "te", "se", "en", "qui", "que", "quoi", "dont", "ou", "lequel", "laquelle", "lesquels", "celui",
            "celle", "ceux", "celles", "ceci", "cela", "ca", "rien", "personne", "chacun", "chacune", "quelqu",
            "dans", "par", "pour", "sur", "sous", "avec", "sans", "chez", "vers", "entre", "avant", "apres",
            "pendant", "depuis", "contre", "selon", "malgre", "parmi", "derriere", "devant", "envers", "jusqu",
            "jusque", "hors", "pres", "durant", "sauf", "et", "mais", "donc", "or", "ni", "car", "puis", "comme",
            "quand", "lorsque", "puisque", "parce", "quoique", "si", "sinon", "ensuite", "alors", "pourtant",
            "cependant", "toutefois", "ainsi", "ne", "pas", "plus", "moins", "tres", "trop", "peu", "beaucoup",
            "assez", "bien", "mal", "deja", "encore", "toujours", "jamais", "souvent", "parfois", "aussi", "tot",
            "tard", "ici", "voila", "voici", "maintenant", "aujourd", "hui", "demain", "hier", "bientot", "ensemble",
            "vite", "vraiment", "surtout", "seulement", "peut", "oui", "non", "combien", "comment", "pourquoi",
            "partout", "ailleurs", "dessus", "dessous", "dedans", "dehors", "autour", "longtemps", "presque",
            "environ", "tant", "autant", "plutot", "etre", "suis", "es", "est", "sommes", "etes", "sont", "etais",
            "etait", "etions", "etaient", "sera", "serai", "seras", "serons", "serez", "seront", "serait", "seraient",
            "ete", "soit", "soient", "avoir", "ai", "as", "avons", "avez", "ont", "avais", "avait", "avions",
            "avaient", "aura", "aurai", "auras", "aurons", "aurez", "auront", "aurait", "auraient", "eu", "ait",
            "aient", "aller", "vais", "vas", "va", "allons", "allez", "vont", "allait", "ira", "irai", "faire",
            "fais", "fait", "faisons", "faites", "font", "fera", "ferai", "faisait", "pouvoir", "peux", "pouvons",
            "pouvez", "peuvent", "pourrais", "pourrait", "pu", "vouloir", "veux", "veut", "voulons", "voulez",
            "veulent", "voudrais", "voudrait", "voulu", "devoir", "dois", "doit", "devons", "devez", "doivent",
            "devrais", "devrait", "dire", "dis", "dit", "disons", "dites", "disent", "savoir", "sais", "sait",
            "savons", "savez", "savent", "mettre", "mets", "met", "mettez", "envoie", "envoyer", "envoyez", "ouvre",
            "ouvrir", "ouvrez", "lis", "lire", "appelle", "appeler", "regarde", "regarder", "cherche", "chercher",
            "donne", "donner", "montre", "montrer", "prends", "prendre", "ecris", "ecrire", "reponds", "repondre",
            "lance", "lancer", "ferme", "fermer", "arrete", "arreter", "merci", "bonjour", "bonsoir", "salut", "stp",
            "svp", "deux", "trois", "quatre", "cinq", "sept", "huit", "neuf", "dix", "onze", "douze", "vingt",
            "trente", "cent", "mille", "premier", "premiere", "heure", "heures", "jour", "jours", "soir", "matin",
            "semaine");

    /** Mots-outils anglais ; aucun mot qui soit aussi français (an, six, he, us, but, don, ours, mine, these, must). */
    static final Set<String> ENGLISH = Set.of(
            "the", "and", "of", "to", "is", "are", "was", "were", "be", "been", "being", "have", "has", "had",
            "having", "do", "does", "did", "done", "will", "would", "shall", "should", "can", "could", "may", "might",
            "what", "when", "where", "who", "whom", "whose", "why", "how", "which", "this", "that", "those", "there",
            "here", "then", "than", "with", "without", "from", "into", "onto", "about", "after", "before", "over",
            "under", "again", "just", "only", "also", "very", "too", "it", "its", "at", "by", "if", "in", "not", "no",
            "yes", "you", "your", "yours", "we", "our", "they", "them", "their", "theirs", "she", "her", "hers",
            "him", "his", "my", "myself", "yourself", "himself", "herself", "itself", "ourselves", "themselves", "am",
            "isn", "aren", "wasn", "weren", "doesn", "didn", "haven", "hasn", "hadn", "won", "wouldn", "couldn",
            "shouldn", "ll", "ve", "because", "while", "until", "since", "through", "during", "between", "against",
            "among", "within", "around", "above", "below", "behind", "across", "along", "toward", "towards", "upon",
            "some", "any", "every", "many", "much", "more", "most", "other", "another", "each", "both", "such",
            "same", "now", "please", "want", "know", "think", "tell", "say", "said", "get", "got", "make", "take",
            "need", "let", "see", "thanks", "thank", "one", "two", "three", "time", "today", "tomorrow", "yesterday",
            "something", "anything", "nothing", "everything", "someone", "anyone");

    /**
     * Confiance moyenne minimale des mots de Vosk pour qu'il remplace Parakeet (1.81, PROVISOIRE, à régler après mesure).
     * Mesuré sur la dictée : sur du français, médiane 0,94 et 10e centile 0,78 ; sur de l'anglais (charabia « français »),
     * médiane 0,58 et 90e centile 0,78. 0,82 passe au-dessus du 90e centile de l'anglais (moins d'une phrase anglaise sur
     * dix bascule à tort) tout en gardant la grande majorité du français (la médiane est à 0,94) ; une phrase française
     * sous le seuil reste au texte de Parakeet, ce qui est le comportement sans garde, jamais pire.
     * La mesure 173 -> 7 (phrases anglaises basculées à tort) inclut la règle « 1 mot anglais et 0 français » : elle a été
     * prise avec {@code prEn >= 1} quand {@code prFr == 0}, et non avec l'ancien {@code prEn >= 2}.
     */
    static final double MIN_VOSK_CONFIDENCE = 0.82;
    /** Nombre minimal de mots de Vosk pour la bascule : un seul mot ne dit rien de la langue. */
    static final int MIN_VOSK_WORDS = 2;

    private LangGuard() {
    }

    /** Mots de 2 lettres ou plus : minuscules, œ et æ dépliés, accents retirés, découpe sur tout ce qui n'est pas a-z. */
    static List<String> words(String text) {
        if (text == null) {
            return Collections.emptyList();
        }
        String lower = text.toLowerCase(Locale.ROOT).replace("œ", "oe").replace("æ", "ae");
        String plain = Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        List<String> out = new ArrayList<>();
        for (String word : plain.split("[^a-z]+")) {
            if (word.length() >= 2) {
                out.add(word);
            }
        }
        return out;
    }

    static int frenchCount(String text) {
        return count(text, FRENCH);
    }

    static int englishCount(String text) {
        return count(text, ENGLISH);
    }

    private static int count(String text, Set<String> list) {
        int n = 0;
        for (String word : words(text)) {
            n += list.contains(word) ? 1 : 0;
        }
        return n;
    }

    /** Mots français qui sont aussi de l'anglais courant : comptés « anglais » côté Parakeet, jamais « français » côté Vosk (règle v2, à blanc). */
    static final Set<String> AMBIGUOUS = Set.of("on", "me", "or", "as", "car", "son", "met", "plus", "ai");

    /** Raison de la décision APPLIQUÉE (règle 1.38). */
    enum Reason {
        OFF(RequestTrace.Code.GARDE_OFF), VIDE(RequestTrace.Code.GARDE_VIDE), FRANCAIS(RequestTrace.Code.GARDE_FRANCAIS),
        PAS_DE_FRANCAIS_VOSK(RequestTrace.Code.GARDE_PAS_DE_FRANCAIS_VOSK), BASCULE(RequestTrace.Code.GARDE_BASCULE),
        /** 1.81 : Parakeet a l'air anglais et Vosk a du français, mais Vosk n'est pas sûr (moins de 2 mots ou confiance basse). */
        VOSK_PEU_SUR(RequestTrace.Code.GARDE_VOSK_PEU_SUR);

        final RequestTrace.Code code;

        Reason(RequestTrace.Code code) {
            this.code = code;
        }
    }

    /**
     * Jugement immuable : seulement des nombres et la raison, jamais le texte. {@code swap} = règle 1.38 (appliquée) ;
     * {@code swapV2} = règle candidate calculée « à blanc » (non appliquée en 1.39, seuils provisoires).
     */
    static final class Verdict {
        final int prFr;
        final int prEn;
        final int prAmb;
        final int voskFr;
        final int voskFrStrict;
        final int voskEn;
        final boolean swap;
        final boolean swapV2;
        final Reason reason;
        /** 1.81 : mots de Vosk et confiance moyenne de ses mots (nombres seulement). */
        final int voskWords;
        final double voskConf;

        Verdict(int prFr, int prEn, int prAmb, int voskFr, int voskFrStrict, int voskEn, boolean swap, boolean swapV2,
                Reason reason, int voskWords, double voskConf) {
            this.voskWords = voskWords;
            this.voskConf = voskConf;
            this.prFr = prFr;
            this.prEn = prEn;
            this.prAmb = prAmb;
            this.voskFr = voskFr;
            this.voskFrStrict = voskFrStrict;
            this.voskEn = voskEn;
            this.swap = swap;
            this.swapV2 = swapV2;
            this.reason = reason;
        }
    }

    /** Jugement garde allumée, Vosk tenu pour sûr (confiance 1) : pour les bancs ; la dictée passe par la forme à 4 arguments. */
    static Verdict judge(String parakeet, String vosk) {
        return judge(parakeet, vosk, true);
    }

    /** Comme ci-dessus avec la garde réglable, Vosk tenu pour sûr (confiance 1). */
    static Verdict judge(String parakeet, String vosk, boolean enabled) {
        return judge(parakeet, vosk, 1.0, enabled);
    }

    /**
     * Jugement complet. Garde coupée : raison OFF, jamais de bascule. Texte blanc d'un côté : VIDE. Sinon, Parakeet a
     * l'air anglais (aucun mot français et au moins 1 mot anglais, ou anglais au moins 3 fois le français) : alors Vosk
     * sans mot français = PAS_DE_FRANCAIS_VOSK ; Vosk d'au moins {@link #MIN_VOSK_WORDS} mots ET de confiance moyenne
     * {@code voskConf} d'au moins {@link #MIN_VOSK_CONFIDENCE} = BASCULE ; Vosk peu sûr = VOSK_PEU_SUR. Sinon FRANCAIS.
     */
    static Verdict judge(String parakeet, String vosk, double voskConf, boolean enabled) {
        int prFr = frenchCount(parakeet);
        int prEn = englishCount(parakeet);
        int prAmb = ambiguousCount(parakeet);
        int voskFr = frenchCount(vosk);
        int voskFrStrict = voskFr - ambiguousCount(vosk);
        int voskEn = englishCount(vosk);
        boolean blank = isBlank(parakeet) || isBlank(vosk);
        boolean looksEnglish = prFr == 0 ? prEn >= 1 : prEn >= 3 * prFr;
        int voskWords = isBlank(vosk) ? 0 : vosk.trim().split("\\s+").length;
        boolean sure = voskWords >= MIN_VOSK_WORDS && voskConf >= MIN_VOSK_CONFIDENCE;   // NaN : faux
        boolean swap = enabled && !blank && looksEnglish && voskFr >= 1 && sure;
        int prFrStrict = prFr - prAmb;
        int prEnLarge = prEn + prAmb;
        boolean v2 = !blank && ((prFrStrict == 0 && prEnLarge >= 2 && prEn >= 1) || prEn >= 3 * Math.max(prFrStrict, 1))
                && voskFrStrict >= 2 && voskFrStrict > voskEn;
        Reason reason = !enabled ? Reason.OFF : blank ? Reason.VIDE : !looksEnglish ? Reason.FRANCAIS
                : voskFr < 1 ? Reason.PAS_DE_FRANCAIS_VOSK : !sure ? Reason.VOSK_PEU_SUR : Reason.BASCULE;
        return new Verdict(prFr, prEn, prAmb, voskFr, voskFrStrict, voskEn, swap, v2, reason, voskWords, voskConf);
    }

    static int ambiguousCount(String text) {
        return count(text, AMBIGUOUS);
    }

    /** Vrai : prendre le texte de Vosk plutôt que celui de Parakeet (règle 1.38, inchangée). */
    static boolean preferBackup(String parakeet, String vosk) {
        return judge(parakeet, vosk, true).swap;
    }

    static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }
}
