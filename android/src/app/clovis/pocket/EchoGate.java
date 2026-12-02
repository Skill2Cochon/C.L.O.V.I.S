package app.clovis.pocket;

import java.util.function.Consumer;

/**
 * Interrupteur de l'annuleur d'écho (1.81, défaut C), java pur, banc EchoGateCheck. L'annuleur ne sert qu'à entendre le mot
 * d'éveil pendant la parole de Clovis ; actif en permanence il rabote aussi la voix de l'utilisateur pendant la dictée. Le
 * fil de veille dit seulement ce qu'il veut ({@link #want}) à chaque tour de boucle : la porte retient le dernier état
 * connu et n'appelle l'effet qu'au changement. Une exception de l'effet coupe la suite des appels (jamais de nouvel essai
 * dans une boucle de 80 ms). Journal : une ligne au premier changement, puis un nombre ({@link #summary}), jamais de contenu.
 * Un seul fil (celui de la veille).
 */
final class EchoGate {
    static final String LINE_ON = "annuleur d'écho : actif";
    static final String LINE_OFF = "annuleur d'écho : coupé";

    /** Allume ou coupe l'effet ; lève une exception s'il refuse. */
    interface Switch {
        void set(boolean on);
    }

    private final Switch effect;
    private final Consumer<String> journal;
    /** Dernier état connu : l'annuleur vient d'être attaché et éprouvé, donc actif. */
    private boolean last = true;
    private boolean dead;
    private int changes;

    EchoGate(Switch effect, Consumer<String> journal) {
        this.effect = effect;
        this.journal = journal;
    }

    /** Coupure du démarrage, juste après l'attache : ni compte ni ligne de journal (ce n'est pas un usage). */
    void park() {
        apply(false, false);
    }

    /** L'état voulu ; l'effet n'est appelé que si cet état diffère du dernier connu. */
    void want(boolean on) {
        apply(on, true);
    }

    /** Faux si l'effet est coupé et ne peut plus être rallumé (exception) : l'écoute pendant la parole n'est plus sûre. */
    boolean usable() {
        return !dead || last;
    }

    int changes() {
        return changes;
    }

    /** Ligne de fin (nombre de changements), ou null si rien n'a changé. */
    String summary() {
        return changes == 0 ? null : "annuleur d'écho : " + changes + " changement" + (changes > 1 ? "s" : "");
    }

    private void apply(boolean on, boolean counted) {
        if (dead || on == last) {
            return;
        }
        try {
            effect.set(on);
        } catch (RuntimeException | LinkageError e) {
            dead = true;
            journal.accept("annuleur d'écho : bascule impossible (" + e.getClass().getSimpleName() + ")");
            return;
        }
        last = on;
        if (counted) {
            changes++;
            if (changes == 1) {
                journal.accept(on ? LINE_ON : LINE_OFF);
            }
        }
    }
}
