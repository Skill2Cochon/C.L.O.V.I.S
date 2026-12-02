package app.jarvis.pocket;

import app.jarvis.pocket.CopilotWatcher.Snapshot;

import java.util.ArrayList;
import java.util.List;

/**
 * Banc PC (java pur) du tri des entrées de {@code /api/copilot/pending} : {@link CopilotKinds} et le compteur de
 * {@link CopilotWatcher.Snapshot#unknownKinds}. Un type inconnu est écarté et compté ; la ligne de journal ne porte
 * qu'un nombre. usage : CopilotWatcherCheck
 */
public final class CopilotWatcherCheck {
    private static int failures;

    public static void main(String[] args) {
        kinds();
        tally();
        snapshot();
        privacy();
        logOnChange();
        muteLines();
        System.out.println(failures == 0 ? "CopilotWatcherCheck OK" : "CopilotWatcherCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void kinds() {
        expect("types connus : message et call", CopilotKinds.known("message") && CopilotKinds.known("call"));
        expect("1.48 : le type notice (avis sans modèle) est connu", CopilotKinds.known("notice"));
        expect("type inconnu, vide ou null : écarté", !CopilotKinds.known("sms") && !CopilotKinds.known("")
                && !CopilotKinds.known(null) && !CopilotKinds.known("Message"));
        expect("identifiants b1 à b9 chiffres", CopilotKinds.validId("b1") && CopilotKinds.validId("b900000001")
                && CopilotKinds.validId("b8"));
        expect("identifiants mal formés refusés", !CopilotKinds.validId("") && !CopilotKinds.validId("b")
                && !CopilotKinds.validId("c1") && !CopilotKinds.validId("b1234567890") && !CopilotKinds.validId(null)
                && !CopilotKinds.validId("b1 "));
    }

    private static void tally() {
        CopilotKinds.Tally t = new CopilotKinds.Tally();
        expect("message valide gardé", t.accept("b3", "message"));
        expect("appel valide gardé", t.accept("b4", "call"));
        expect("rang du PC gardé (message)", t.accept("b900000007", "message"));
        expect("1.51 : topo gardé (b7 + AAAAMMJJ), reconnu à part", t.accept("b720261128", "message")
                && CopilotKinds.isTopoId("b720261128") && !CopilotKinds.isPcId("b720261128"));
        expect("1.51 : b7 mal formé, rappel et PC ne sont pas des topos", !CopilotKinds.isTopoId("b7")
                && !CopilotKinds.isTopoId("b72026112") && !CopilotKinds.isTopoId("b7202611280")
                && !CopilotKinds.isTopoId("b820261128") && !CopilotKinds.isTopoId("b900000001")
                && !CopilotKinds.isTopoId(null));
        expect("aucun inconnu pour l'instant", t.unknown() == 0);
        expect("type inconnu écarté", !t.accept("b5", "voicemail"));
        expect("type absent écarté", !t.accept("b6", ""));
        expect("type inconnu avec un mauvais id : écarté aussi", !t.accept("x", "autre"));
        expect("trois entrées de type inconnu comptées", t.unknown() == 3);
        expect("id mal formé d'un type connu : ignoré, pas compté", !t.accept("zz", "message") && t.unknown() == 3);
        CopilotKinds.Tally empty = new CopilotKinds.Tally();
        expect("réponse sans entrée : zéro", empty.unknown() == 0);
    }

    private static void snapshot() {
        List<CopilotWatcher.Item> ready = new ArrayList<>();
        Snapshot withUnknown = new Snapshot("aa", 1, 0, true, false, false, ready, new ArrayList<>(), 0, 2);
        expect("l'instantané porte le compte des types inconnus", withUnknown.unknownKinds == 2);
        Snapshot old = new Snapshot("aa", 1, 0, true, false, false, ready);
        expect("constructeurs d'avant : zéro", old.unknownKinds == 0);
        Snapshot nine = new Snapshot("aa", 1, 0, true, false, false, ready, new ArrayList<>(), 120);
        expect("constructeur à neuf arguments : zéro", nine.unknownKinds == 0 && nine.askWindowS == 120);
        expect("compte négatif ramené à zéro", new Snapshot("aa", 1, 0, true, false, false, ready, new ArrayList<>(),
                0, -4).unknownKinds == 0);
    }

    private static void privacy() {
        expect("la ligne dit « N entrées écartées (type inconnu) »",
                "copilote : 3 entrées écartées (type inconnu)".equals(CopilotKinds.discardedLine(3)));
        String line = CopilotKinds.discardedLine(1);
        expect("la ligne ne porte que le nombre (aucun id, aucun type)", line.matches("copilote : [0-9]+ entrées écartées "
                + "\\(type inconnu\\)"));
    }

    /** 1.41 (S11) : la ligne « entrées écartées » ne revient que si le nombre change. */
    private static void logOnChange() {
        expect("rien d'écarté : pas de ligne", !CopilotKinds.shouldLogDiscarded(0, 0));
        expect("premier écart : une ligne", CopilotKinds.shouldLogDiscarded(0, 2));
        expect("même nombre au sondage suivant : pas de ligne", !CopilotKinds.shouldLogDiscarded(2, 2));
        expect("le nombre change : une ligne", CopilotKinds.shouldLogDiscarded(2, 3));
        expect("retour à zéro : pas de ligne", !CopilotKinds.shouldLogDiscarded(3, 0));
    }

    /** 1.41 (J7) : le mutisme du rang du PC est dit, à part de celui des dossiers, sans contenu. */
    private static void muteLines() {
        expect("personne de muet : aucune ligne", CopilotKinds.muteLine(false, false) == null);
        expect("dossiers muets : ligne d'avant", "copilote : muet après 2 questions sans réponse"
                .equals(CopilotKinds.muteLine(true, false)));
        expect("PC muet : ligne du PC", "copilote : PC muet après 2 questions sans réponse"
                .equals(CopilotKinds.muteLine(false, true)));
        expect("les deux muets : la ligne des dossiers puis celle du PC", CopilotKinds.muteLine(true, true)
                .contains("muet après") && CopilotKinds.muteLine(true, true).contains("PC muet"));
        expect("levée : une ligne par rang levé", "copilote : mutisme levé".equals(CopilotKinds.unmuteLine(true, false))
                && "copilote : mutisme du PC levé".equals(CopilotKinds.unmuteLine(false, true))
                && CopilotKinds.unmuteLine(false, false) == null);
    }
}
