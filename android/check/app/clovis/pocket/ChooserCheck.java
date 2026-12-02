package app.clovis.pocket;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Banc PC (java pur) de la boîte de la copie de ServerHostChooser (cahier passation § 9, test 29) : seulement si § 4.1 est
 * vrai, « Pas maintenant » = aucun appel, textes du § 5.3, phrases du § 5.5, formes des lignes de journal (test 30).
 */
public final class ChooserCheck {
    private static int failures;

    public static void main(String[] args) {
        offer();
        buttons();
        texts();
        returns();
        logLines();
        System.out.println(failures == 0 ? "ChooserCheck OK" : "ChooserCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void offer() {
        HandoffPlan.Decision ok = HandoffPlan.preconditions("termux", false, "termux", true);
        expect("termux, aucune passation, § 4.1 vrai : boîte de la copie", HandoffPlan.offersCopy("termux", 0, ok));
        expect("passation déjà réussie : boîte existante", !HandoffPlan.offersCopy("termux", 1L, ok)
                && !HandoffPlan.mayOfferCopy("termux", 1L));
        expect("mode app : boîte existante", !HandoffPlan.offersCopy("app", 0, ok));
        expect("(b) processus :serveur vivant : boîte existante",
                !HandoffPlan.offersCopy("termux", 0, HandoffPlan.preconditions("termux", true, "termux", true)));
        expect("(c) le port ne dit pas « termux » : boîte existante",
                !HandoffPlan.offersCopy("termux", 0, HandoffPlan.preconditions("termux", false, "app", true))
                        && !HandoffPlan.offersCopy("termux", 0, HandoffPlan.preconditions("termux", false, null, true))
                        && !HandoffPlan.offersCopy("termux", 0, HandoffPlan.preconditions("termux", false, "", true)));
        expect("(f) l'app ne sait pas relancer Termux (autorisation ou Termux absent) : pas de boîte, raison « relance »",
                !HandoffPlan.offersCopy("termux", 0, HandoffPlan.preconditions("termux", false, "termux", false))
                        && "relance".equals(HandoffPlan.preconditions("termux", false, "termux", false).reason));
        expect("(f) jugée en dernier : mode, processus et hôte d'abord", "mode".equals(HandoffPlan.preconditions("app", false, "termux", false).reason)
                && "hote".equals(HandoffPlan.preconditions("termux", false, "app", false).reason));
        expect("délai ou hôte inattendu, mode termux sans jour J : message court, jamais la boîte d'essai",
                "Termux ne répond pas. Réessaie dans un instant.".equals(HandoffPlan.noCopyMessage(null))
                        && HandoffPlan.noCopyMessage(null).equals(HandoffPlan.noCopyMessage(HandoffPlan.preconditions("termux", false, "app", true))));
        expect("relance impossible : message qui dit quoi accorder", HandoffPlan.noCopyMessage(HandoffPlan.preconditions("termux", false, "termux", false))
                .contains("Exécuter des commandes"));
        expect("serveur intégré encore vivant : message court", HandoffPlan.noCopyMessage(HandoffPlan.preconditions("termux", true, "termux", true))
                .contains("Réessaie"));
        expect("un seul message par porte : retour à Termux après passation = la porte se tait (switchTo dit la phrase datée)",
                HandoffPlan.doorToast("Retour à Termux demandé.", "termux", 5L) == null
                        && "Retour à Termux demandé.".equals(HandoffPlan.doorToast("Retour à Termux demandé.", "termux", 0L))
                        && "Serveur : intégré".equals(HandoffPlan.doorToast("Serveur : intégré", "app", 5L)));
        expect("(a) mode app dans les préconditions : refus « mode »",
                "mode".equals(HandoffPlan.preconditions("app", false, "termux", true).reason));
        expect("préconditions inconnues (délai de 3 s) : boîte existante", !HandoffPlan.offersCopy("termux", 0, null));
        expect("jour J négatif ou nul = aucune passation", HandoffPlan.mayOfferCopy("termux", 0)
                && HandoffPlan.mayOfferCopy("termux", -5));
    }

    private static void buttons() {
        AtomicInteger calls = new AtomicInteger();
        expect("« Pas maintenant » : rien ne change, aucun appel", !HandoffPlan.answer(false, calls::incrementAndGet)
                && calls.get() == 0);
        expect("« Copier » : un seul appel", HandoffPlan.answer(true, calls::incrementAndGet) && calls.get() == 1);
        expect("« Copier » sans action : sans effet", !HandoffPlan.answer(true, null));
        expect("boutons « Copier » / « Pas maintenant »", "Copier".equals(HandoffPlan.BUTTON_YES)
                && "Pas maintenant".equals(HandoffPlan.BUTTON_NO));
    }

    private static void texts() {
        expect("titre § 5.3", "Copier tes données dans Clovis ?".equals(HandoffPlan.TITLE));
        String plain = "Ta mémoire, ton style, ta connexion Google et tes réglages sont copiés depuis Termux. Rien n'y est effacé. "
                + "Clovis ne répond pas pendant la copie.";
        expect("texte de la boîte (mot copie, sans essai) : § 5.3", plain.equals(HandoffPlan.dialogText("copie", false)));
        expect("avec données d'essai : phrase de l'essai en dernier", (plain + " Les données de l'essai du serveur intégré "
                + "seront mises de côté, pas effacées.").equals(HandoffPlan.dialogText("copie", true)));
        expect("la boîte ouverte avant l'open ne parle pas de reconnexion", !HandoffPlan.dialogText("copie", false)
                .contains("reconnecter"));
        expect("après coup, colle : message", "Tu devras reconnecter Google une fois.".equals(HandoffPlan.afterCopyNote("colle")));
        expect("après coup, absent : rien", HandoffPlan.afterCopyNote("absent") == null);
        expect("après coup, copie : rien", HandoffPlan.afterCopyNote("copie") == null);
        expect("après coup, mot inconnu ou vide : prudence (message)", HandoffPlan.afterCopyNote("") != null
                && HandoffPlan.afterCopyNote(null) != null);
        expect("échec : « La copie n'a pas abouti. Rien n'a changé. »",
                "La copie n'a pas abouti. Rien n'a changé.".equals(HandoffPlan.FAILED));
        expect("vue d'attente : « en préparation »", HandoffPlan.TITLE_BUSY.contains("en préparation"));
    }

    private static void returns() {
        long day = Instant.parse("2026-12-01T10:30:00Z").toEpochMilli();
        expect("boîte de retour sans passation : texte 1.73", "Revenir au serveur Termux ?".equals(
                HandoffPlan.returnQuestion(0, ZoneOffset.UTC)));
        expect("boîte de retour après passation : date du jour J", ("Revenir au serveur Termux ? Tu retrouveras tes données "
                + "du 01/12/2026.").equals(HandoffPlan.returnQuestion(day, ZoneOffset.UTC)));
    }

    /** Test 30 : formes identiques à handoff_files.describe (jamais un nom du journal, jamais une valeur). */
    private static void logLines() {
        expect("ligne de comptage avec entrées", "memory.json, 1200 octets, 14 entrées".equals(HandoffPlan.countLine("memory.json", 1200, 14)));
        expect("ligne de comptage sans entrées (illisible, trop gros)", "copilot.json, 0 octets".equals(HandoffPlan.countLine("copilot.json", 0, -1)));
        expect("ligne zéro entrée", "notes.json, 2 octets, 0 entrées".equals(HandoffPlan.countLine("notes.json", 2, 0)));
        expect("journal : nombre et octets", "journal, 3 jours, 900 octets".equals(HandoffPlan.journalLine(3, 900)));
        expect("topo : nombre et octets", "topo, 2 fichiers, 5000 octets".equals(HandoffPlan.topoLine(2, 5000)));
        expect("réglages : empreinte de 12 hex", "réglages, empreinte 0123456789ab".equals(HandoffPlan.settingsLine("0123456789ab")));
        expect("google copié / collé / absent", "google, copié".equals(HandoffPlan.googleLine("copie"))
                && "google, client collé, non copié".equals(HandoffPlan.googleLine("colle")) && HandoffPlan.googleLine("absent") == null);
        expect("bilan : N fichiers, M octets, empreintes égales N/N, K ignorés",
                "passation : 7 fichiers, 4096 octets, empreintes égales 7/7, 2 ignorés".equals(HandoffPlan.summaryLine(7, 4096, 2)));
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
