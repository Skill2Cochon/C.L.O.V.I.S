package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.List;

/** Banc PC de {@link EchoGate} (1.81, défaut C) et de son accord avec {@link BargeIn#denial} : l'écoute pendant la parole ne change pas. */
public final class EchoGateCheck {
    private static int failures;

    public static void main(String[] args) {
        List<Boolean> calls = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        EchoGate gate = new EchoGate(calls::add, lines::add);

        gate.park();
        expect("C1. coupure du démarrage : un appel (false), ni compte ni ligne", calls.equals(List.of(false))
                && gate.changes() == 0 && lines.isEmpty() && gate.summary() == null);
        gate.park();
        gate.want(false);
        expect("C1. déjà coupé : aucun nouvel appel", calls.size() == 1);
        gate.want(true);
        expect("C2. la parole commence : appel true, première ligne « actif »", calls.equals(List.of(false, true))
                && lines.equals(List.of(EchoGate.LINE_ON)));
        for (int i = 0; i < 50; i++) {
            gate.want(true);
        }
        expect("C2. 50 tours pendant la parole : toujours 2 appels", calls.size() == 2);
        gate.want(false);
        gate.want(true);
        gate.want(false);
        expect("C3. changements suivants : appels faits, pas de nouvelle ligne", calls.size() == 5 && lines.size() == 1);
        expect("C3. compte : 4 changements, résumé en nombre", gate.changes() == 4
                && "annuleur d'écho : 4 changements".equals(gate.summary()));
        expect("C3. un seul changement : singulier", single().summary().equals("annuleur d'écho : 1 changement"));

        // Première ligne = premier changement, même vers « coupé » (sans park).
        List<String> first = new ArrayList<>();
        EchoGate direct = new EchoGate(on -> { }, first::add);
        direct.want(false);
        direct.want(true);
        expect("C4. sans park : « coupé » au premier changement seulement", first.equals(List.of(EchoGate.LINE_OFF)));

        // Exception : la suite est coupée, une seule ligne, classe seulement.
        List<Boolean> seen = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        EchoGate broken = new EchoGate(on -> {
            seen.add(on);
            if (on) {
                throw new IllegalStateException("texte entendu");
            }
        }, errors::add);
        broken.park();
        broken.want(true);
        broken.want(false);
        broken.want(true);
        expect("C5. exception au rallumage : 2 appels (coupe, rallumage), la suite est coupée",
                seen.equals(List.of(false, true)));
        expect("C5. une ligne, la classe seulement (jamais le message)", errors.size() == 1
                && errors.get(0).equals("annuleur d'écho : bascule impossible (IllegalStateException)")
                && !errors.get(0).contains("texte entendu"));
        expect("C5. coupé par l'exception : plus sûr pour l'écoute pendant la parole", !broken.usable());
        EchoGate stuckOn = new EchoGate(on -> {
            throw new UnsupportedOperationException();
        }, s -> { });
        stuckOn.want(true);
        stuckOn.park();
        expect("C5. effet resté actif (jamais coupé) : reste utilisable", stuckOn.usable() && stuckOn.changes() == 0);
        EchoGate linkage = new EchoGate(on -> {
            if (on) {
                throw new NoClassDefFoundError("x");
            }
        }, s -> { });
        linkage.park();
        linkage.want(true);
        expect("C5. erreur de liaison : même traitement", !linkage.usable());
        expect("C5. état sain : utilisable", gate.usable());

        // Accord avec BargeIn.denial : la décision d'écouter pendant la parole ne dépend que de « annuleur éprouvé »
        // (EchoCancel.active, inchangé : attaché + éprouvé), pas de l'état courant de l'interrupteur.
        expect("D1. éprouvé, nom absent : écoute permise", BargeIn.denial(false, true, false) == null);
        expect("D1. ni annuleur ni empreinte : refus", BargeIn.WHY_NO_ECHO.equals(BargeIn.denial(false, false, false)));
        expect("D1. nom dans la phrase : refus même avec annuleur", BargeIn.WHY_NAME.equals(BargeIn.denial(true, true, true)));
        expect("D1. topo sans empreinte : refus", BargeIn.WHY_TOPO.equals(BargeIn.denial(false, true, false, true)));
        System.out.println(failures == 0 ? "EchoGateCheck OK" : "EchoGateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static EchoGate single() {
        EchoGate g = new EchoGate(on -> { }, s -> { });
        g.want(false);
        return g;
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-90s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
