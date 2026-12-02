package app.jarvis.pocket;

import app.jarvis.pocket.CallRoute.Decision;
import app.jarvis.pocket.CallRoute.Hearing;
import app.jarvis.pocket.CallRoute.Output;

/** Banc d'essai PC de {@link CallRoute} : ce qu'entend l'écoute selon la sortie audio, étiquette, aide une fois par appel. */
public final class CallRouteCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        room();
        inCall();
        hintOnce();
        outputChange();
        unknown();
        androidTypes();
        endNote();
        System.out.println(failures == 0 ? "CallRouteCheck OK (" + cases + " cas)"
                : "CallRouteCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean is(Decision d, Hearing h, String label, boolean hint) {
        return d.hearing == h && label.equals(d.label) && d.showHint == hint;
    }

    private static void room() {
        for (Output o : Output.values()) {
            expect("pièce, sortie " + o + " : piece / both / pas d'aide",
                    is(CallRoute.initial().decide(o, false), Hearing.BOTH, "piece", false));
        }
    }

    private static void inCall() {
        expect("appel, haut-parleur : appel_mixte / both / pas d'aide",
                is(CallRoute.initial().decide(Output.SPEAKER, true), Hearing.BOTH, "appel_mixte", false));
        expect("appel, écouteur : appel_vous / self_likely / aide",
                is(CallRoute.initial().decide(Output.EARPIECE, true), Hearing.SELF_LIKELY, "appel_vous", true));
        expect("appel, casque filaire : appel_vous / self_only / aide",
                is(CallRoute.initial().decide(Output.WIRED, true), Hearing.SELF_ONLY, "appel_vous", true));
        expect("appel, Bluetooth : appel_vous / self_only / aide",
                is(CallRoute.initial().decide(Output.BLUETOOTH, true), Hearing.SELF_ONLY, "appel_vous", true));
        expect("chaînes d'envoi : both, self_likely, self_only", "both".equals(Hearing.BOTH.wire)
                && "self_likely".equals(Hearing.SELF_LIKELY.wire) && "self_only".equals(Hearing.SELF_ONLY.wire));
        expect("texte de l'aide, exact", CallRoute.HINT_TEXT.equals("Je n'entends que toi. Mets le haut-parleur pour "
                + "que j'entende aussi ton interlocuteur."));
    }

    private static void hintOnce() {
        Decision first = CallRoute.initial().decide(Output.EARPIECE, true);
        Decision second = first.next.decide(Output.EARPIECE, true);
        expect("aide : une seule fois par appel", first.showHint && !second.showHint);
        Decision glitch = second.next.decide(Output.EARPIECE, false);
        Decision back = glitch.next.decide(Output.EARPIECE, true);
        expect("inCall brièvement faux : l'aide ne revient pas", !back.showHint && !glitch.showHint);
        Decision afterCall = back.next.callEnded().decide(Output.EARPIECE, true);
        expect("fin d'appel explicite : l'aide revient à l'appel suivant", afterCall.showHint);
        expect("callEnded ne modifie pas l'objet source", !back.next.decide(Output.EARPIECE, true).showHint);
        expect("l'ancien objet n'a pas bougé", CallRoute.initial().decide(Output.EARPIECE, true).showHint
                && first.showHint);
    }

    private static void outputChange() {
        Decision spk = CallRoute.initial().decide(Output.SPEAKER, true);
        Decision bt = spk.next.decide(Output.BLUETOOTH, true);
        expect("haut-parleur puis Bluetooth en cours d'appel : étiquette appel_vous", "appel_vous".equals(bt.label)
                && bt.hearing == Hearing.SELF_ONLY);
        expect("la première bascule vers une sortie sans l'autre montre l'aide", bt.showHint);
        Decision back = bt.next.decide(Output.SPEAKER, true);
        expect("retour au haut-parleur : appel_mixte, pas de nouvelle aide", is(back, Hearing.BOTH, "appel_mixte", false));
        Decision ear = back.next.decide(Output.EARPIECE, true);
        expect("écouteur après : étiquette change, aide déjà montrée", "appel_vous".equals(ear.label) && !ear.showHint);
    }

    private static void unknown() {
        Decision d = CallRoute.initial().decide(Output.UNKNOWN, true);
        expect("sortie inconnue en appel : self_only", is(d, Hearing.SELF_ONLY, "appel_vous", true));
    }

    private static void androidTypes() {
        expect("type 1 (écouteur) -> EARPIECE", CallRoute.outputFromAndroidType(1) == Output.EARPIECE);
        expect("type 2 (haut-parleur) -> SPEAKER", CallRoute.outputFromAndroidType(2) == Output.SPEAKER);
        expect("types 3, 4, 22 (filaire, USB) -> WIRED", CallRoute.outputFromAndroidType(3) == Output.WIRED
                && CallRoute.outputFromAndroidType(4) == Output.WIRED && CallRoute.outputFromAndroidType(22) == Output.WIRED);
        expect("types 7, 8, 26 (Bluetooth) -> BLUETOOTH", CallRoute.outputFromAndroidType(7) == Output.BLUETOOTH
                && CallRoute.outputFromAndroidType(8) == Output.BLUETOOTH
                && CallRoute.outputFromAndroidType(26) == Output.BLUETOOTH);
        expect("type inconnu ou négatif -> UNKNOWN", CallRoute.outputFromAndroidType(999) == Output.UNKNOWN
                && CallRoute.outputFromAndroidType(-1) == Output.UNKNOWN);
    }

    private static void endNote() {
        expect("fin : que des tranches appel_vous -> phrase", "Je n'ai entendu que ta voix pendant l'appel."
                .equals(CallRoute.endNote(0, 4)));
        expect("fin : au moins une tranche mixte -> rien", CallRoute.endNote(1, 4) == null);
        expect("fin : aucune tranche d'appel -> rien", CallRoute.endNote(0, 0) == null);
        expect("fin : que du mixte -> rien", CallRoute.endNote(3, 0) == null);
    }
}
