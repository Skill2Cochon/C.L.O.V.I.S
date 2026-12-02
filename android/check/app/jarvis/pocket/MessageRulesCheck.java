package app.jarvis.pocket;

import app.jarvis.pocket.MessageRules.Kind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc d'essai PC (hors APK) de {@link MessageRules} et des bornes de {@link NotifyPayload} : tri des notifications
 * (cahier 1.15 §5.1, décision 3) et reconnaissance des lignes de l'utilisateur. Textes inventés. usage : MessageRulesCheck
 */
public final class MessageRulesCheck {
    private static int failures;

    public static void main(String[] args) {
        classification();
        selfLines();
        watchedList();
        payloadBounds();
        levels();
        System.out.println(failures == 0 ? "MessageRulesCheck OK" : "MessageRulesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static Kind kind(String pkg, boolean jarvis, boolean summary, boolean ongoing) {
        return MessageRules.classify(pkg, jarvis, summary, ongoing, MessageRules.DEFAULT_APPS);
    }

    private static void classification() {
        expect("message WhatsApp : pris", kind("com.whatsapp", false, false, false) == Kind.MESSAGE);
        expect("SMS Google Messages : pris", kind("com.google.android.apps.messaging", false, false, false) == Kind.MESSAGE);
        expect("courriel : pris (le serveur filtre par carnet)", kind("com.google.android.gm", false, false, false) == Kind.MESSAGE);
        expect("jeu : écarté", kind("com.example.game", false, false, false) == Kind.IGNORE);
        expect("mise à jour Play Store : écartée", kind("com.android.vending", false, false, false) == Kind.IGNORE);
        expect("app Jarvis : écartée", kind("app.jarvis.pocket", true, false, false) == Kind.IGNORE);
        expect("app Jarvis même si surveillée : écartée", kind("com.whatsapp", true, false, false) == Kind.IGNORE);
        expect("résumé de groupe : écarté", kind("com.whatsapp", false, true, false) == Kind.IGNORE);
        expect("notification permanente : écartée", kind("com.whatsapp", false, false, true) == Kind.IGNORE);
        expect("paquet nul : écarté", kind(null, false, false, false) == Kind.IGNORE);
        expect("appel manqué (composeur, pas permanent) : call", kind("com.google.android.dialer", false, false, false) == Kind.CALL);
        expect("telecom : call", kind("com.android.server.telecom", false, false, false) == Kind.CALL);
        expect("appel entrant en cours (ONGOING) : écarté", kind("com.google.android.dialer", false, false, true) == Kind.IGNORE);
        expect("call n'a pas besoin d'être dans la liste surveillée", MessageRules.classify("com.google.android.dialer",
                false, false, false, Arrays.asList("com.whatsapp")) == Kind.CALL);
        expect("liste du serveur réduite : Telegram écarté", MessageRules.classify("org.telegram.messenger", false, false,
                false, Arrays.asList("com.whatsapp")) == Kind.IGNORE);
    }

    private static void selfLines() {
        expect("ni sender ni sender_person : ligne de l'utilisateur", MessageRules.isSelfLine(false, false, null, "Alex Test"));
        expect("sender texte : pas de l'utilisateur", !MessageRules.isSelfLine(true, false, null, "Alex Test"));
        expect("sender_person = personne de la conversation : L'utilisateur", MessageRules.isSelfLine(false, true, "Alex Test", "Alex Test"));
        expect("sender_person autre nom : pas de l'utilisateur", !MessageRules.isSelfLine(false, true, "Sam Exemple", "Alex Test"));
        expect("sender_person sans nom connu pour l'utilisateur : pas de l'utilisateur", !MessageRules.isSelfLine(false, true, "Sam Exemple", null));
        expect("sender_person sans nom : pas de l'utilisateur", !MessageRules.isSelfLine(false, true, null, "Alex Test"));
    }

    private static void watchedList() {
        expect("liste de secours = 8 paquets", MessageRules.DEFAULT_APPS.size() == 8);
        expect("avant tout sondage : liste de secours", MessageRules.isWatched("com.whatsapp")
                && !MessageRules.isWatched("com.example.game"));
        MessageRules.setWatched(Arrays.asList("org.telegram.messenger"));
        expect("liste du serveur appliquée", MessageRules.isWatched("org.telegram.messenger")
                && !MessageRules.isWatched("com.whatsapp"));
        MessageRules.setWatched(new ArrayList<>());
        expect("liste vide ignorée (rien ne change)", MessageRules.isWatched("org.telegram.messenger"));
        MessageRules.setWatched(null);
        expect("liste nulle ignorée", MessageRules.isWatched("org.telegram.messenger"));
        expect("classify() sans liste explicite suit la liste active", MessageRules.classify("org.telegram.messenger", false,
                false, false) == Kind.MESSAGE && MessageRules.classify("com.whatsapp", false, false, false) == Kind.IGNORE);
    }

    /** 1.48 (L1) : niveaux par application ; un paquet ignoré n'est jamais envoyé, le composeur ignoré coupe les appels. */
    private static void levels() {
        java.util.Map<String, String> raw = new java.util.LinkedHashMap<>();
        raw.put("com.whatsapp", "important");
        raw.put("com.example.mail", "silent");
        MessageRules.setLevels(NotifLevels.parse(raw));
        expect("L1 : paquet silent pris (le serveur décide)", MessageRules.classify("com.example.mail", false, false, false)
                == Kind.MESSAGE);
        expect("L1 : paquet absent = ignore, rien envoyé", MessageRules.classify("org.telegram.messenger", false, false,
                false) == Kind.IGNORE);
        expect("L1 : composeur absent de la liste : événement d'appel coupé", MessageRules.classify(
                "com.google.android.dialer", false, false, false) == Kind.IGNORE
                && MessageRules.classify("com.android.server.telecom", false, false, false) == Kind.IGNORE);
        raw.put("com.google.android.dialer", "inform");
        MessageRules.setLevels(NotifLevels.parse(raw));
        expect("L1 : composeur inform : appel manqué envoyé", MessageRules.classify("com.google.android.dialer", false,
                false, false) == Kind.CALL);
        MessageRules.setWatched(java.util.Arrays.asList("org.telegram.messenger"));
        expect("L1 : l'ancienne liste n'écrase plus les niveaux", MessageRules.isWatched("com.whatsapp")
                && !MessageRules.isWatched("org.telegram.messenger"));
        MessageRules.setLevels(null);
        expect("L1 : niveaux nuls : liste de secours (9 paquets, sans Outlook depuis la 1.69)", MessageRules.watched().size() == 9
                && MessageRules.levels().callsEnabled());
    }

    private static String repeat(char c, int n) {
        char[] chars = new char[n];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static void payloadBounds() {
        List<NotifyPayload.Line> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add(new NotifyPayload.Line("Sam", "ligne " + i, i, false));
        }
        NotifyPayload p = NotifyPayload.posted("k", "com.whatsapp", "t", 5, repeat('t', 300), repeat('x', 900),
                repeat('c', 300), false, lines);
        expect("15 lignes au plus", p.lines.size() == NotifyPayload.MAX_MESSAGES);
        expect("les plus récentes sont gardées", p.lines.get(0).time == 5 && p.lines.get(14).time == 19);
        expect("texte coupé à 400", p.text.length() == 400);
        expect("titre coupé à 120", p.title.length() == 120);
        expect("conversation coupée à 120", p.conversation.length() == 120);
        NotifyPayload.Line long1 = new NotifyPayload.Line("Sam", repeat('y', 800), 0, true);
        expect("texte d'une ligne coupé à 400, self gardé", long1.text.length() == 400 && long1.self);
        NotifyPayload nulls = NotifyPayload.posted(null, null, null, 0, null, null, null, false, null);
        expect("valeurs nulles : chaînes vides, aucune ligne", nulls.title.isEmpty() && nulls.lines.isEmpty()
                && nulls.key.isEmpty());
        expect("removed et call n'ont pas de texte", NotifyPayload.removed("k", "p", "t").text.isEmpty()
                && "call".equals(NotifyPayload.call("k", "p", 1).event) && "removed".equals(NotifyPayload.removed("k", "p", "").event));
    }
}
