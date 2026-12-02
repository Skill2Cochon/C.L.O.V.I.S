package app.clovis.pocket;

import java.util.List;

/**
 * Banc PC (java pur) de {@link SmsRules} (lot 3, L4) : numéro (nettoyage, motif du contrat, refus des codes USSD),
 * longueur du texte, découpage (GSM 7 bits, table d'extension, UCS-2, paires de substitution), registre « une requête
 * ne part qu'une fois » et accusé d'envoi (toutes les parties, doublons ignorés, envoi partiel signalé).
 * Sortie 0 = tout est bon.
 */
public final class SmsRulesCheck {
    private static int failures;

    public static void main(String[] args) {
        numbers();
        lengths();
        splitting();
        ledger();
        receipt();
        System.out.println(failures == 0 ? "SmsRulesCheck OK" : "SmsRulesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void numbers() {
        expect("numéro : espaces, points, tirets, parenthèses retirés",
                "+32470000001".equals(SmsRules.cleanNumber("+32 (470) 00.00-01")));
        expect("numéro : espace insécable retiré", "0470000001".equals(SmsRules.cleanNumber("0470 000 001")));
        expect("numéro : 2 chiffres acceptés, 20 acceptés", "12".equals(SmsRules.cleanNumber("12"))
                && SmsRules.cleanNumber("9".repeat(20)) != null && SmsRules.cleanNumber("+" + "9".repeat(20)) != null);
        String[] refused = {null, "", "1", "+", "*123#", "#31#0470000001", "12*34", "0".repeat(21), "++3247",
            "+32+470", "0470 abc", "tel:0470000001", "0470\n000001", "0470\t000001", "0470/000001", "0470,000001",
            "٠٤٧٠", "０４７０００", "0470000001;"};
        for (String raw : refused) {
            expect("numéro refusé (" + (raw == null ? "null" : raw.length() + " car.") + ")",
                    SmsRules.cleanNumber(raw) == null);
        }
    }

    private static void lengths() {
        expect("texte : 1 caractère accepté", SmsRules.textAllowed("x"));
        expect("texte : 1 600 caractères acceptés", SmsRules.textAllowed("x".repeat(1600)));
        expect("texte : 1 601 caractères refusés", !SmsRules.textAllowed("x".repeat(1601)));
        expect("texte : 1 600 emoji = 1 600 caractères (points de code)", SmsRules.textAllowed("😀".repeat(1600))
                && !SmsRules.textAllowed("😀".repeat(1601)));
        expect("texte : vide, blanc ou null refusé", !SmsRules.textAllowed("") && !SmsRules.textAllowed("  \n ")
                && !SmsRules.textAllowed(null));
    }

    private static void splitting() {
        expect("découpage : 160 GSM -> 1 partie", SmsRules.split("a".repeat(160)).size() == 1);
        List<String> two = SmsRules.split("a".repeat(161));
        expect("découpage : 161 GSM -> 153 + 8", two.size() == 2 && two.get(0).length() == 153
                && two.get(1).length() == 8);
        expect("découpage : 306 GSM -> 2 parties, 307 -> 3", SmsRules.split("a".repeat(306)).size() == 2
                && SmsRules.split("a".repeat(307)).size() == 3);
        expect("découpage : 1 600 GSM -> 11 parties", SmsRules.split("a".repeat(1600)).size() == 11);
        expect("découpage : accents GSM (é è à ù ç majuscule) restent en 7 bits",
                SmsRules.isGsm("éèàùÇÉÄÖÑÜäöñü@£$¥") && SmsRules.split("é".repeat(160)).size() == 1);
        expect("extension : 80 « € » = 160 septets -> 1 partie ; 81 -> 2", SmsRules.split("€".repeat(80)).size() == 1
                && SmsRules.split("€".repeat(81)).size() == 2);
        List<String> escaped = SmsRules.split("a".repeat(152) + "€" + "b".repeat(10));
        expect("extension : jamais coupée (152 + « € » -> la partie 1 s'arrête à 152)", escaped.size() == 2
                && escaped.get(0).length() == 152 && escaped.get(1).equals("€" + "b".repeat(10)));
        expect("UCS-2 : « ç » minuscule (hors GSM) -> 70 unités = 1 partie, 71 -> 67 + 4",
                SmsRules.split("ç".repeat(70)).size() == 1 && SmsRules.split("ç".repeat(71)).size() == 2
                        && SmsRules.split("ç".repeat(71)).get(0).length() == 67);
        expect("UCS-2 : 35 emoji = 70 unités -> 1 partie", SmsRules.split("😀".repeat(35)).size() == 1);
        boolean pairs = true;
        StringBuilder rebuilt = new StringBuilder();
        String emoji = "x" + "😀".repeat(100);
        for (String part : SmsRules.split(emoji)) {
            pairs &= part.length() <= SmsRules.UCS2_PART_UNITS && !Character.isHighSurrogate(part.charAt(part.length() - 1))
                    && !Character.isLowSurrogate(part.charAt(0));
            rebuilt.append(part);
        }
        expect("UCS-2 : aucune paire de substitution coupée, parties ≤ 67 unités", pairs);
        expect("découpage : concaténation = texte d'origine", rebuilt.toString().equals(emoji)
                && String.join("", SmsRules.split("a".repeat(500))).equals("a".repeat(500)));
        expect("découpage : un seul caractère hors GSM passe tout le texte en UCS-2",
                SmsRules.split("a".repeat(100) + "ç").size() == 2);
        expect("découpage : vide -> aucune partie", SmsRules.split("").isEmpty() && SmsRules.split(null).isEmpty());
    }

    private static void ledger() {
        SmsRules.Ledger ledger = new SmsRules.Ledger(3);
        expect("registre : premier passage accepté, le second refusé", ledger.claim("n1") && !ledger.claim("n1"));
        expect("registre : identifiant vide ou null refusé", !ledger.claim("") && !ledger.claim(null));
        ledger.claim("n2");
        ledger.claim("n3");
        expect("registre : n1 toujours connu tant que la mémoire n'est pas pleine", !ledger.claim("n1"));
        ledger.claim("n4");
        expect("registre borné : le plus ancien sort (l'horloge signée refuse déjà un rejeu aussi vieux)",
                !ledger.claim("n4") && !ledger.claim("n3") && !ledger.claim("n2") && ledger.claim("n1"));
    }

    private static void receipt() {
        int ok = SmsRules.Receipt.RESULT_OK;
        SmsRules.Receipt one = new SmsRules.Receipt(1);
        expect("accusé : en attente au départ", one.outcome() == SmsRules.Outcome.PENDING && !one.complete());
        expect("accusé : 1 partie confirmée -> envoyé", one.record(0, ok) && one.complete()
                && one.outcome() == SmsRules.Outcome.SENT);
        expect("accusé : doublon ignoré", !one.record(0, 1) && one.outcome() == SmsRules.Outcome.SENT);
        SmsRules.Receipt three = new SmsRules.Receipt(3);
        three.record(0, ok);
        three.record(2, ok);
        expect("accusé : 2 sur 3 -> encore en attente (délai = timeout, rien n'est renvoyé)",
                three.outcome() == SmsRules.Outcome.PENDING && !three.complete());
        expect("accusé : indice inconnu ignoré", !three.record(3, ok) && !three.record(-1, ok));
        three.record(1, 4);
        expect("accusé : une partie refusée après d'autres -> envoi partiel signalé",
                three.complete() && three.outcome() == SmsRules.Outcome.PARTIAL && three.firstError() == 4);
        SmsRules.Receipt failed = new SmsRules.Receipt(2);
        failed.record(0, 2);
        expect("accusé : premier refus -> échec, code gardé", failed.outcome() == SmsRules.Outcome.FAILED
                && failed.firstError() == 2);
        expect("accusé : aucune partie -> échec", new SmsRules.Receipt(0).outcome() == SmsRules.Outcome.FAILED);
        expect("phrases d'erreur sans contenu, une par cas", SmsRules.failureText(2).contains("radio")
                && SmsRules.failureText(4).contains("réseau") && SmsRules.failureText(1).contains("refusé")
                && SmsRules.TIMEOUT_TEXT.contains("rien n'est renvoyé")
                && SmsRules.PARTIAL_TEXT.contains("rien n'est renvoyé"));
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-80s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
