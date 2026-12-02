package app.jarvis.pocket;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Banc PC (java pur) de {@link LangGuard} (1.30, garde de langue de la dictée) : bascule vers Vosk seulement pour un
 * texte de Parakeet qui a l'air anglais quand Vosk a du français ; anglicismes neutres ; listes propres et disjointes.
 * Phrases inventées. Sortie 0 = tout est bon.
 */
public final class LangGuardCheck {
    private static int failures;

    public static void main(String[] args) {
        String vosk = "quelle heure est il";
        expect("« what time is it » contre Vosk français : Vosk", LangGuard.preferBackup("what time is it", vosk));
        expect("« quelle heure est-il » : Parakeet gardé", !LangGuard.preferBackup("quelle heure est-il", vosk));
        expect("« ok envoie un email à paul » : gardé (anglicismes neutres)",
                !LangGuard.preferBackup("ok envoie un email à paul", "ok envoie un mail a paul"));
        expect("1.81 : un seul mot anglais (« what »), 0 français, Vosk sûr : Vosk (français court mal rendu corrigé)",
                LangGuard.preferBackup("what", vosk));
        expect("« regarde the news » : gardé", !LangGuard.preferBackup("regarde the news", vosk));
        expect("« send the file to the guy de paris » (en 3, fr 1) : Vosk",
                LangGuard.englishCount("send the file to the guy de paris") == 3
                        && LangGuard.frenchCount("send the file to the guy de paris") == 1
                        && LangGuard.preferBackup("send the file to the guy de paris", "envoie le fichier de paris"));
        expect("Parakeet anglais, Vosk sans mot français (« zorglub ») : gardé",
                !LangGuard.preferBackup("what time is it", "zorglub"));
        expect("Parakeet anglais, Vosk vide ou blanc : gardé", !LangGuard.preferBackup("what time is it", "")
                && !LangGuard.preferBackup("what time is it", "   "));
        expect("null ou vide d'un côté : gardé", !LangGuard.preferBackup(null, vosk)
                && !LangGuard.preferBackup("what time is it", null) && !LangGuard.preferBackup("", vosk)
                && !LangGuard.preferBackup(null, null));
        expect("« Où EST le Thé » : fr 3, en 1, gardé", LangGuard.frenchCount("Où EST le Thé") == 3
                && LangGuard.englishCount("Où EST le Thé") == 1 && !LangGuard.preferBackup("Où EST le Thé", vosk));
        expect("« l'heure » compte « heure »", LangGuard.words("l'heure").equals(Arrays.asList("heure"))
                && LangGuard.frenchCount("l'heure") == 1);
        expect("words : null -> vide, accents retirés, œ déplié, mots d'une lettre écartés",
                LangGuard.words(null).isEmpty()
                        && LangGuard.words("À Noël, ŒUVRE é a").equals(Arrays.asList("noel", "oeuvre")));
        expect("3 fois plus d'anglais que de français : Vosk",
                LangGuard.preferBackup("what is the time de it", vosk));
        expect("2 fois plus seulement : gardé", !LangGuard.preferBackup("what is de le the it", vosk));

        expect("listes disjointes", disjoint(LangGuard.FRENCH, LangGuard.ENGLISH));
        expect("listes : [a-z]{2,} seulement", clean(LangGuard.FRENCH) && clean(LangGuard.ENGLISH));
        expect("listes : plus de 280 mots français et plus de 140 anglais (" + LangGuard.FRENCH.size() + ", "
                + LangGuard.ENGLISH.size() + ")", LangGuard.FRENCH.size() > 280 && LangGuard.ENGLISH.size() > 140);
        String[] neutral = {"ok", "okay", "email", "mail", "message", "app", "apps", "whatsapp", "google", "youtube",
            "gmail", "chrome", "spotify", "instagram", "facebook", "messenger", "telegram", "signal", "discord",
            "netflix", "wifi", "bluetooth", "like", "cool", "stop", "play", "call", "show", "news", "open", "look", "go",
            "off", "out", "back", "week", "end", "top", "live", "post", "chat", "timer", "an", "six", "he", "us", "but",
            "don", "ours", "mine", "these", "must"};
        boolean absent = true;
        for (String word : neutral) {
            absent &= !LangGuard.FRENCH.contains(word) && !LangGuard.ENGLISH.contains(word);
        }
        expect("anglicismes et mots aussi français absents des deux listes", absent);

        verdictCases();
        confidenceCases();

        System.out.println(failures == 0 ? "LangGuardCheck OK" : "LangGuardCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Copie FIGÉE de la règle de la 1.38 (ne pas la modifier : elle prouve que la décision appliquée n'a pas bougé). */
    private static boolean rule138(String parakeet, String vosk) {
        if (parakeet == null || vosk == null || parakeet.trim().isEmpty() || vosk.trim().isEmpty()) {
            return false;
        }
        int fr = 0;
        int en = 0;
        for (String w : LangGuard.words(parakeet)) {
            fr += LangGuard.FRENCH.contains(w) ? 1 : 0;
            en += LangGuard.ENGLISH.contains(w) ? 1 : 0;
        }
        int vfr = 0;
        for (String w : LangGuard.words(vosk)) {
            vfr += LangGuard.FRENCH.contains(w) ? 1 : 0;
        }
        return ((fr == 0 && en >= 2) || en >= 3 * Math.max(fr, 1)) && vfr >= 1;
    }

    /** 20 phrases françaises courtes à homographes (Parakeet les rend bien). */
    private static final String[] FRENCH_PHRASES = {
        "mets le son plus fort", "on y va", "appelle-moi plus tard", "il a mis le son", "or on a la clé",
        "car il est tard", "tu me dis quand", "on me l'a dit", "ai-je un message", "plus on avance",
        "met le son bas", "on ne sait pas", "me voilà", "son père a appelé", "je l'ai vu plus tôt",
        "ça me plaît car c'est bon", "on met la lumière", "plus de lumière", "ai confiance", "as-tu mon message"};

    /** 12 phrases anglaises voulues, avec un Vosk français réaliste (il rend des homographes). */
    private static final String[][] ENGLISH_PAIRS = {
        {"send me the file", "on me le fil"}, {"turn on the light", "on le lit"},
        {"call me on the phone", "col me on la fonne"}, {"what time is it", "ouate tamise"},
        {"send it to paul", "on me paul"}, {"open the door for me", "ou pennes the dort for me"},
        {"I want to see more", "ai on me mort"}, {"please call her", "plis col eurent"},
        {"remind me later", "remain me leïtre"}, {"the car is on the road", "le car on rout"},
        {"play some music", "plait sonne musique"}, {"tell me more about it", "telle me mort a baoute"}};

    private static void verdictCases() {
        boolean same = true;
        boolean noV2 = true;
        for (String phrase : FRENCH_PHRASES) {
            LangGuard.Verdict v = LangGuard.judge(phrase, "vosk dit " + phrase);
            same &= v.swap == rule138(phrase, "vosk dit " + phrase) && v.swap == LangGuard.preferBackup(phrase, "vosk dit " + phrase);
            noV2 &= !v.swapV2 && !v.swap;
        }
        expect("1. 20 phrases françaises : swap = règle 1.38 figée, swap faux, swapV2 faux", FRENCH_PHRASES.length == 20 && same && noV2);
        boolean sameEn = true;
        boolean noV2En = true;
        for (String[] pair : ENGLISH_PAIRS) {
            LangGuard.Verdict v = LangGuard.judge(pair[0], pair[1]);
            sameEn &= v.swap == rule138(pair[0], pair[1]);
            noV2En &= !v.swapV2;
        }
        expect("2. 12 phrases anglaises : swap = règle 1.38 figée, swapV2 faux", ENGLISH_PAIRS.length == 12 && sameEn && noV2En);
        LangGuard.Verdict onMe = LangGuard.judge("send me the file", "on me");
        expect("3. Vosk « on me » : voskFr 2, voskFrStrict 0", onMe.voskFr == 2 && onMe.voskFrStrict == 0);
        expect("3. homographes comptés : « call me on the phone » prFr 2, prEn 1, prAmb 2",
                LangGuard.judge("call me on the phone", "x").prAmb == 2 && LangGuard.judge("call me on the phone", "x").prFr == 2);
        expect("4. OFF : garde coupée", LangGuard.judge("what time is it", "quelle heure", false).reason == LangGuard.Reason.OFF
                && !LangGuard.judge("what time is it", "quelle heure", false).swap);
        expect("4. VIDE : Vosk blanc", LangGuard.judge("what time is it", "  ").reason == LangGuard.Reason.VIDE
                && LangGuard.judge("", "quelle heure").reason == LangGuard.Reason.VIDE
                && !LangGuard.judge(null, null).swap);
        expect("4. FRANCAIS : Parakeet a l'air français", LangGuard.judge("quelle heure est-il", "quelle heure").reason
                == LangGuard.Reason.FRANCAIS);
        expect("4. PAS_DE_FRANCAIS_VOSK : anglais voulu, Vosk sans français", LangGuard.judge("what time is it", "zorglub").reason
                == LangGuard.Reason.PAS_DE_FRANCAIS_VOSK);
        LangGuard.Verdict swap = LangGuard.judge("what time is it", "quelle heure est il");
        expect("4. BASCULE : swap, nombres exposés", swap.reason == LangGuard.Reason.BASCULE && swap.swap
                && swap.prEn == 4 && swap.prFr == 0 && swap.voskFr >= 3);
        expect("4. judge ne garde pas le texte (champs numériques seulement)", onlyNumbers(LangGuard.Verdict.class));
        // 5. liste figée des paires où swapV2 diffère de swap
        String[][] probe = {
            {"send it to paul", "envoie le fichier à paul"}, {"call me on the phone", "appelle moi sur le téléphone"},
            {"what time is it", "quelle heure est il"}, {"send me the file", "envoie moi le fichier"},
            {"turn on the light", "allume la lumière dans la cuisine"}, {"quelle heure est-il", "quelle heure est il"},
            {"the weather", "la météo de demain"}, {"hello what is the news", "bonjour quelles sont les nouvelles"},
            // limite connue de la règle v2 : un Vosk qui rend de vrais mots français pour de l'anglais la ferait basculer
            {"turn on the light", "ton on la lumière"}, {"the car is on the road", "de car is on de roue"}};
        StringBuilder diff = new StringBuilder();
        for (int i = 0; i < probe.length; i++) {
            LangGuard.Verdict v = LangGuard.judge(probe[i][0], probe[i][1]);
            if (v.swap != v.swapV2) {
                diff.append(i).append(v.swap ? "a" : "b").append(' ');
            }
        }
        // 1.39 (relecture) : borne voskFrStrict > voskEn, à égalité (2 contre 2) swapV2 reste faux, la règle 1.38 bascule.
        LangGuard.Verdict tie = LangGuard.judge("what is the it", "le la the is");
        expect("5. égalité voskFrStrict == voskEn == 2 : swapV2 faux, swap vrai (règle 1.38)",
                tie.voskFrStrict == 2 && tie.voskEn == 2 && !tie.swapV2 && tie.swap);
        expect("5. paires où swapV2 diffère de swap, liste figée : [" + diff.toString().trim() + "]",
                diff.toString().trim().equals("1b 3b 4b 6a 8b 9b"));
    }

    /** 1.81 : la bascule exige un Vosk sûr (2 mots au moins, confiance moyenne >= MIN_VOSK_CONFIDENCE). */
    private static void confidenceCases() {
        double min = LangGuard.MIN_VOSK_CONFIDENCE;
        expect("6. seuil provisoire nommé : 0,82, entre le 90e centile anglais (0,78) et la médiane française (0,94)",
                min == 0.82 && min > 0.78 && min < 0.94);
        String english = "I will need your help";
        String garbled = "ai oui lui nid yeux or aile";
        LangGuard.Verdict low = LangGuard.judge(english, garbled, 0.58, true);
        expect("6. anglais, Vosk invente du français (confiance 0,58) : Parakeet gardé, raison VOSK_PEU_SUR",
                !low.swap && low.reason == LangGuard.Reason.VOSK_PEU_SUR && low.voskFr >= 1 && low.voskWords == 7);
        LangGuard.Verdict high = LangGuard.judge(english, garbled, 0.94, true);
        expect("6. même texte, Vosk sûr (0,94) : bascule", high.swap && high.reason == LangGuard.Reason.BASCULE);
        expect("6. à 0,82 pile : bascule (>=) ; à 0,8199 : non", LangGuard.judge(english, garbled, min, true).swap
                && !LangGuard.judge(english, garbled, 0.8199, true).swap);
        expect("6. aucune confiance (NO_CONFIDENCE) ou NaN : pas de bascule", !LangGuard.judge(english, garbled,
                0.0, true).swap && !LangGuard.judge(english, garbled, Double.NaN, true).swap);
        LangGuard.Verdict oneWord = LangGuard.judge("what", "heure", 0.99, true);
        expect("6. Vosk d'un seul mot : jamais, même très sûr", !oneWord.swap && oneWord.reason == LangGuard.Reason.VOSK_PEU_SUR
                && oneWord.voskWords == 1);
        expect("6. français court mal rendu (1 mot anglais) : corrigé si Vosk est sûr",
                LangGuard.judge("what", "quelle heure", 0.9, true).swap && LangGuard.judge("play", "mets le son", 0.9, false).reason
                        == LangGuard.Reason.OFF && !LangGuard.judge("play", "mets le son", 0.9, false).swap);
        expect("6. Parakeet français (1 mot anglais parmi 2 français) : jamais de bascule", !LangGuard.judge("ok envoie the mail",
                "ok envoie le mail", 0.99, true).swap);
        expect("6. anglais >= 3 x français : se juge anglais ; 2 x : non", LangGuard.judge("send the file to the guy de paris",
                "envoie le fichier de paris", 0.9, true).swap && !LangGuard.judge("send the file to de paris", "envoie le fichier de paris", 0.9,
                true).swap);
        expect("6. Vosk sans mot français : PAS_DE_FRANCAIS_VOSK prime (même confiance haute)",
                LangGuard.judge("what time is it", "zorglub blip", 0.99, true).reason == LangGuard.Reason.PAS_DE_FRANCAIS_VOSK);
        expect("6. garde coupée : OFF ; texte blanc : VIDE", LangGuard.judge(english, garbled, 0.99, false).reason
                == LangGuard.Reason.OFF && LangGuard.judge(english, " ", 0.99, true).reason == LangGuard.Reason.VIDE);
        expect("6. la confiance est un nombre exposé, sans texte", low.voskConf == 0.58 && onlyNumbers(LangGuard.Verdict.class));
        expect("6. code de trace fermé et unique", LangGuard.Reason.VOSK_PEU_SUR.code == RequestTrace.Code.GARDE_VOSK_PEU_SUR
                && "vosk_peu_sur".equals(RequestTrace.Code.GARDE_VOSK_PEU_SUR.text));
        expect("6. la règle v2 à blanc est conservée (référencée par la trace) : swapV2 ne dépend pas de la confiance",
                LangGuard.judge("turn on the light", "ton on la lumière", 0.1, true).swapV2
                        == LangGuard.judge("turn on the light", "ton on la lumière", 0.99, true).swapV2);
    }

    private static boolean onlyNumbers(Class<?> type) {
        for (java.lang.reflect.Field f : type.getDeclaredFields()) {
            Class<?> t = f.getType();
            if (t == String.class || t == CharSequence.class || t == java.util.List.class) {
                return false;
            }
        }
        return true;
    }

    private static boolean disjoint(Set<String> a, Set<String> b) {
        Set<String> both = new HashSet<>(a);
        both.retainAll(b);
        return both.isEmpty();
    }

    private static boolean clean(Set<String> words) {
        for (String word : words) {
            if (!word.matches("[a-z]{2,}")) {
                return false;
            }
        }
        return true;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
