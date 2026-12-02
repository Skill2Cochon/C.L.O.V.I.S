package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc PC (java pur) de {@link CommandParle} (1.33) : « parle » entendu par la grammaire fermée dans l'audio d'une commande
 * captée après le mot d'éveil. Mots et confiances inventés. Sortie 0 = tout est bon.
 */
public final class CommandParleCheck {
    private static int failures;

    public static void main(String[] args) {
        WakeName jarvis = WakeName.DEFAULT;
        expect("[parle 0.9] accepté", ok(jarvis, w("parle"), c(0.9)));
        expect("[parle 0.80] accepté (seuil inclus)", ok(jarvis, w("parle"), c(0.80)));
        expect("[parle 0.79] refusé", !ok(jarvis, w("parle"), c(0.79)));
        expect("[jarvis, parle] accepté", ok(jarvis, w("jarvis", "parle"), c(0.2, 0.9)));
        expect("[jarvis, parle 0.5] refusé", !ok(jarvis, w("jarvis", "parle"), c(0.9, 0.5)));
        expect("[[unk], parle] accepté (fin de « Jarvis » et bip)", ok(jarvis, w("[unk]", "parle"), c(0.0, 0.9)));
        expect("[parle, [unk]] refusé (rien après « parle »)", !ok(jarvis, w("parle", "[unk]"), c(0.9, 0.0)));
        expect("[[unk], [unk], parle] refusé (un seul mot de tête)", !ok(jarvis, w("[unk]", "[unk]", "parle"),
                c(0.0, 0.0, 0.9)));
        expect("[[unk], jarvis, parle] refusé", !ok(jarvis, w("[unk]", "jarvis", "parle"), c(0.0, 0.9, 0.9)));
        expect("[jarvis, jarvis, parle] refusé", !ok(jarvis, w("jarvis", "jarvis", "parle"), c(0.9, 0.9, 0.9)));
        expect("deux « parle » refusés", !ok(jarvis, w("parle", "parle"), c(0.9, 0.9)));
        expect("[jarvis, parle, parle] refusé", !ok(jarvis, w("jarvis", "parle", "parle"), c(0.9, 0.9, 0.9)));
        expect("[jarvis] seul refusé", !ok(jarvis, w("jarvis"), c(0.9)));
        expect("[[unk]] seul refusé", !ok(jarvis, w("[unk]"), c(0.9)));
        expect("aucun mot refusé", !ok(jarvis, w(), c()));

        // leurres : jamais acceptés, ni en tête, ni après, ni seuls
        boolean decoyAccepted = false;
        for (String decoy : PresenceDecision.decoys()) {
            decoyAccepted |= ok(jarvis, w(decoy), c(0.99)) || ok(jarvis, w(decoy, "parle"), c(0.99, 0.99))
                    || ok(jarvis, w("parle", decoy), c(0.99, 0.99)) || ok(jarvis, w("jarvis", decoy), c(0.99, 0.99));
        }
        expect("les " + PresenceDecision.decoyCount() + " leurres refusés (seuls, avant, après)", !decoyAccepted);
        expect("[paris, parle] refusé", !ok(jarvis, w("paris", "parle"), c(0.99, 0.99)));
        expect("[parle, paris] refusé", !ok(jarvis, w("parle", "paris"), c(0.99, 0.99)));

        // confiance absente, nulle ou NaN
        expect("confiances absentes refusées", !CommandParle.accepts(w("parle"), new ArrayList<Double>(), jarvis));
        expect("confiance null refusée", !CommandParle.accepts(w("parle"), Arrays.asList((Double) null), jarvis));
        expect("confiance NaN refusée", !ok(jarvis, w("parle"), c(Double.NaN)));
        expect("liste de mots null refusée", !CommandParle.accepts(null, c(0.9), jarvis));
        expect("liste de confiances null refusée", !CommandParle.accepts(w("parle"), null, jarvis));
        expect("mot null ignoré, [null, parle] accepté comme [parle]",
                CommandParle.accepts(Arrays.asList(null, "parle"), Arrays.asList(0.0, 0.9), jarvis));
        expect("casse et espaces ignorés", ok(jarvis, w(" Jarvis ", "PARLE"), c(0.9, 0.9)));

        // nom d'assistant personnalisé
        WakeName pegase = WakeName.parse("Pégase");
        WakeName duo = WakeName.parse("Mon Ami");
        expect("noms de banc valides", pegase != null && !pegase.isDefault && duo != null && duo.words.size() == 2);
        expect("nom libre : [pégase, parle] accepté", ok(pegase, w("pégase", "parle"), c(0.9, 0.9)));
        expect("nom libre : [[unk], parle] accepté", ok(pegase, w("[unk]", "parle"), c(0.0, 0.9)));
        expect("nom libre : [parle] accepté", ok(pegase, w("parle"), c(0.9)));
        expect("nom libre : [jarvis, parle] refusé", !ok(pegase, w("jarvis", "parle"), c(0.9, 0.9)));
        expect("nom libre : [pégase] seul refusé", !ok(pegase, w("pégase"), c(0.9)));
        expect("nom libre : [pégase, parle, [unk]] refusé", !ok(pegase, w("pégase", "parle", "[unk]"), c(0.9, 0.9, 0.0)));
        expect("nom à deux mots : [mon, ami, parle] accepté", ok(duo, w("mon", "ami", "parle"), c(0.9, 0.9, 0.9)));
        expect("nom à deux mots : [ami, parle] refusé (nom incomplet)", !ok(duo, w("ami", "parle"), c(0.9, 0.9)));
        expect("nom à deux mots : [mon, parle] refusé", !ok(duo, w("mon", "parle"), c(0.9, 0.9)));
        expect("nom null = Jarvis", ok(null, w("jarvis", "parle"), c(0.9, 0.9)));
        expect("MIN_CONFIDENCE reste 0,80", PresenceDecision.MIN_CONFIDENCE == 0.80);

        // 19/11 : la grammaire avale le mot qui précède « parle » ; le texte de la dictée ne peut être remplacé que s'il est
        // vide ou d'un seul mot (une fois le nom d'éveil retiré)
        expect("remplaçable : texte null", CommandParle.replaces(null));
        expect("remplaçable : texte vide ou blanc", CommandParle.replaces("") && CommandParle.replaces("  "));
        expect("remplaçable : un prénom (« Paul »)", CommandParle.replaces("Paul"));
        expect("remplaçable : un mot avec ponctuation (« Paul. »)", CommandParle.replaces("Paul."));
        expect("remplaçable : « parle » exact", CommandParle.replaces("parle") && CommandParle.replaces("Parle."));
        expect("remplaçable : « Jarvis, parle » (le nom est retiré)", CommandParle.replaces("Jarvis, parle"));
        expect("remplaçable : « Hey Jarvis, Paul »", CommandParle.replaces("Hey Jarvis, Paul"));
        expect("remplaçable : « Hey Jarvis » seul (rien après le nom)", CommandParle.replaces("Hey Jarvis"));
        expect("PAS remplaçable : « ne parle »", !CommandParle.replaces("ne parle"));
        expect("PAS remplaçable : « Jarvis, ne parle »", !CommandParle.replaces("Jarvis, ne parle"));
        expect("PAS remplaçable : « on parle », « je parle », « ça parle »",
                !CommandParle.replaces("on parle") && !CommandParle.replaces("Je parle.") && !CommandParle.replaces("ça parle"));
        expect("PAS remplaçable : « parle plus fort », « Non, rien, oublie »",
                !CommandParle.replaces("parle plus fort") && !CommandParle.replaces("Non, rien, oublie"));
        expect("PAS remplaçable : « Hey Jarvis, on parle »", !CommandParle.replaces("Hey Jarvis, on parle"));

        // décision « faut-il vérifier » (WakeService.checkParle) : une seule raison de sauter, dans un ordre fixe
        short[] some = new short[] {1};
        expect("vérifier : manuel, audio, vérificateur, attendu -> null (manuel : jamais)",
                "manuel".equals(CommandParle.skipReason(true, some, true, true)));
        expect("vérifier : tout est réuni -> null", CommandParle.skipReason(false, some, true, true) == null);
        expect("sauter : audio null -> « audio trop long »",
                "audio trop long".equals(CommandParle.skipReason(false, null, true, true)));
        expect("sauter : audio vide -> « audio vide »",
                "audio vide".equals(CommandParle.skipReason(false, new short[0], true, true)));
        expect("sauter : vérificateur absent", "vérificateur absent".equals(CommandParle.skipReason(false, some, false, true)));
        expect("sauter : réponse non attendue", "non attendu".equals(CommandParle.skipReason(false, some, true, false)));
        expect("ordre : audio trop long passe avant vérificateur et attente",
                "audio trop long".equals(CommandParle.skipReason(false, null, false, false)));

        // 1.42 : sans mot d'éveil (« à la demande »), une capture manuelle ne saute plus ; avec, l'ordre 1.41 est intact
        expect("1.42 mot d'éveil actif : manuel saute comme avant",
                "manuel".equals(CommandParle.skipReason(true, true, some, true, true)));
        expect("1.42 sans mot d'éveil : manuel avec dossier prêt -> vérifier (null)",
                CommandParle.skipReason(true, false, some, true, true) == null);
        expect("1.42 sans mot d'éveil : manuel sans dossier prêt -> « non attendu »",
                "non attendu".equals(CommandParle.skipReason(true, false, some, true, false)));
        expect("1.42 sans mot d'éveil : audio trop long passe encore avant",
                "audio trop long".equals(CommandParle.skipReason(true, false, null, true, true)));
        expect("1.42 sans mot d'éveil : vérificateur absent",
                "vérificateur absent".equals(CommandParle.skipReason(true, false, some, false, true)));
        boolean same = true;
        for (int mask = 0; mask < 16; mask++) {
            boolean m = (mask & 1) != 0;
            boolean v = (mask & 2) != 0;
            boolean e = (mask & 4) != 0;
            short[] audio = (mask & 8) != 0 ? some : null;
            String old4 = CommandParle.skipReason(m, audio, v, e);
            String new5 = CommandParle.skipReason(m, true, audio, v, e);
            same &= old4 == null ? new5 == null : old4.equals(new5);
        }
        expect("1.42 ancienne signature = nouvelle avec mot d'éveil actif (16 combinaisons)", same);

        System.out.println(failures == 0 ? "CommandParleCheck OK" : "CommandParleCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static boolean ok(WakeName name, List<String> words, List<Double> confs) {
        return CommandParle.accepts(words, confs, name);
    }

    private static List<String> w(String... words) {
        return new ArrayList<>(Arrays.asList(words));
    }

    private static List<Double> c(double... values) {
        List<Double> out = new ArrayList<>();
        for (double v : values) {
            out.add(v);
        }
        return out;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
