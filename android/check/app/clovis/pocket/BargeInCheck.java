package app.clovis.pocket;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Banc PC (java pur, B5 du cahier 1.66) de {@link BargeIn} : pas d'écoute si la phrase dite contient le nom choisi,
 * pas d'écoute sans annuleur d'écho ET sans empreinte, attente de la coupure, coupure « douteuse ». Usage : BargeInCheck.
 */
public final class BargeInCheck {
    private static int failures;

    public static void main(String[] args) {
        WakeName pegase = WakeName.parse("Pégase");
        nameGuard(pegase);
        echoGuard();
        speechFlag(pegase);
        cutWait();
        review();
        doubtful();
        System.out.println(failures == 0 ? "BargeInCheck OK" : "BargeInCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-74s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void nameGuard(WakeName pegase) {
        expect("nom par défaut dans la phrase : détecté", BargeIn.phraseHasName("Je n'ai pas compris. Redis Hey Jarvis pour me parler.", WakeName.DEFAULT));
        expect("nom par défaut absent : pas détecté", !BargeIn.phraseHasName("Il fait beau aujourd'hui, monsieur.", WakeName.DEFAULT));
        expect("nom libre dans la phrase : détecté", BargeIn.phraseHasName("Dis Pégase pour me réveiller", pegase));
        expect("nom libre : le nom par défaut ne compte pas", !BargeIn.phraseHasName("Bonjour Jarvis", pegase));
        expect("phrase vide ou null : pas de nom", !BargeIn.phraseHasName("", WakeName.DEFAULT) && !BargeIn.phraseHasName(null, WakeName.DEFAULT));
        expect("nom null : repli sur le nom par défaut", BargeIn.phraseHasName("Hey Jarvis", null));
    }

    private static void echoGuard() {
        expect("nom dans la phrase : refus, même avec écho et empreinte", BargeIn.WHY_NAME.equals(BargeIn.denial(true, true, true)));
        expect("ni écho ni empreinte : refus", BargeIn.WHY_NO_ECHO.equals(BargeIn.denial(false, false, false)));
        expect("écho seul : écoute permise", BargeIn.denial(false, true, false) == null);
        expect("empreinte seule : écoute permise", BargeIn.denial(false, false, true) == null);
        expect("écho et empreinte : écoute permise", BargeIn.denial(false, true, true) == null);
        expect("le nom prime sur l'absence d'écho (raison nom)", BargeIn.WHY_NAME.equals(BargeIn.denial(true, false, false)));
        expect("guard = denial nul", BargeIn.guard(false, true, false) && !BargeIn.guard(true, true, true) && !BargeIn.guard(false, false, false));
    }

    /** Revue 1.66 : nom posé en cours de parole, topo sans empreinte, préambule vide après une coupure. */
    private static void review() {
        BargeIn.speechOver();
        expect("détecteur alimenté tant que le nom n'est pas posé", BargeIn.feedAllowed());
        BargeIn.noteSpeech("Redis Hey Jarvis pour me parler", WakeName.DEFAULT);
        expect("nom posé pendant une parole déjà commencée : détecteur coupé", !BargeIn.feedAllowed());
        BargeIn.speechOver();
        expect("fin de parole : détecteur de nouveau alimenté", BargeIn.feedAllowed());
        expect("topo + écho seul : refus (texte inconnu)", BargeIn.WHY_TOPO.equals(BargeIn.denial(false, true, false, true)));
        expect("topo + empreinte : écoute permise", BargeIn.denial(false, false, true, true) == null);
        expect("hors topo : écho seul permis comme avant", BargeIn.denial(false, true, false, false) == null);
        BargeIn.noteTopo(true);
        boolean on = BargeIn.topoPlaying();
        BargeIn.noteTopo(false);
        expect("drapeau topo", on && !BargeIn.topoPlaying());
        java.util.List<short[]> tail = new java.util.ArrayList<>();
        tail.add(new short[] {1});
        expect("après une coupure, le préambule est vide", BargeIn.preamble(true, tail).isEmpty());
        expect("sans coupure, le préambule est conservé", BargeIn.preamble(false, tail).size() == 1);
    }

    private static void speechFlag(WakeName pegase) {
        BargeIn.speechOver();
        expect("drapeau : faux au départ", !BargeIn.nameInSpeech());
        BargeIn.noteSpeech("Il fait beau", pegase);
        expect("drapeau : phrase sans nom, reste faux", !BargeIn.nameInSpeech());
        BargeIn.noteSpeech("Dis Pégase", pegase);
        expect("drapeau : phrase avec nom, vrai", BargeIn.nameInSpeech());
        BargeIn.noteSpeech("Il fait beau", pegase);
        expect("drapeau : une phrase sans nom ne l'efface pas", BargeIn.nameInSpeech());
        BargeIn.speechOver();
        expect("drapeau : la fin de la parole l'efface", !BargeIn.nameInSpeech());
    }

    private static void cutWait() {
        AtomicInteger cuts = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicLong clock = new AtomicLong();
        // la parole cesse après 3 blocs lus : coupure demandée une fois, 3 blocs gardés pour la commande
        BargeIn.Cut r = BargeIn.cutAndWait(() -> reads.get() < 3, () -> { reads.incrementAndGet(); clock.addAndGet(80); return true; },
                cuts::incrementAndGet, clock::get, BargeIn.CUT_WAIT_MS);
        expect("coupure : une demande, parole finie", r == BargeIn.Cut.DONE && cuts.get() == 1 && reads.get() == 3);
        reads.set(0);
        clock.set(0);
        cuts.set(0);
        BargeIn.Cut late = BargeIn.cutAndWait(() -> true, () -> { reads.incrementAndGet(); clock.addAndGet(80); return true; },
                cuts::incrementAndGet, clock::get, BargeIn.CUT_WAIT_MS);
        expect("coupure : la parole ne cesse pas, délai dépassé", late == BargeIn.Cut.TIMEOUT && cuts.get() == 1 && clock.get() >= BargeIn.CUT_WAIT_MS);
        BargeIn.Cut lost = BargeIn.cutAndWait(() -> true, () -> false, cuts::incrementAndGet, clock::get, BargeIn.CUT_WAIT_MS);
        expect("coupure : micro perdu", lost == BargeIn.Cut.LOST);
        AtomicInteger none = new AtomicInteger();
        BargeIn.Cut quiet = BargeIn.cutAndWait(() -> false, () -> { none.incrementAndGet(); return true; }, () -> { }, clock::get, BargeIn.CUT_WAIT_MS);
        expect("coupure : déjà silencieux, aucun bloc lu en plus", quiet == BargeIn.Cut.DONE && none.get() == 0);
    }

    private static void doubtful() {
        BargeIn.afterCommand(false);
        expect("douteux : rien tant qu'aucune coupure", BargeIn.afterCommand(true) == null);
        BargeIn.noteCut();
        expect("douteux : coupure puis commande vide", BargeIn.DOUBT_LINE.equals(BargeIn.afterCommand(true)));
        expect("douteux : comptée une seule fois", BargeIn.afterCommand(true) == null);
        BargeIn.noteCut();
        expect("douteux : coupure puis vraie commande, pas douteux", BargeIn.afterCommand(false) == null);
        expect("douteux : la vraie commande a consommé la coupure", BargeIn.afterCommand(true) == null);
    }
}
