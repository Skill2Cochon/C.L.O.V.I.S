package app.jarvis.pocket;

import java.util.Arrays;

/** Banc PC de {@link ListenOfferGate} : une proposition par appel, applis choisies seulement, fin d'appel. */
public final class ListenOfferGateCheck {
    private static int failures;
    private static int cases;

    static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    public static void main(String[] args) {
        ListenRules rules = ListenRules.none().withApps(Arrays.asList("com.whatsapp"));
        ListenOfferGate g = ListenOfferGate.start();
        ListenOfferGate.Step s = g.step(0, "", rules);
        expect("hors appel : rien", s.act == ListenOfferGate.Act.NONE);
        s = s.next.step(3, "com.whatsapp", rules);
        expect("appel d'une appli choisie : proposition", s.act == ListenOfferGate.Act.OFFER);
        s = s.next.step(3, "com.whatsapp", rules);
        expect("même appel : pas de seconde proposition", s.act == ListenOfferGate.Act.NONE);
        s = s.next.step(2, "com.whatsapp", rules);
        expect("mode 2 pendant le même appel : toujours une seule", s.act == ListenOfferGate.Act.NONE);
        s = s.next.step(0, "", rules);
        expect("fin d'appel signalée", s.act == ListenOfferGate.Act.CALL_ENDED);
        s = s.next.step(0, "", rules);
        expect("fin d'appel signalée une seule fois", s.act == ListenOfferGate.Act.NONE);
        s = s.next.step(3, "com.whatsapp", rules);
        expect("nouvel appel : nouvelle proposition", s.act == ListenOfferGate.Act.OFFER);

        ListenOfferGate g2 = ListenOfferGate.start();
        expect("appli non choisie : rien", g2.step(3, "com.discord", rules).act == ListenOfferGate.Act.NONE);
        expect("paquet inconnu : rien, pas de repli", g2.step(3, "", rules).act == ListenOfferGate.Act.NONE);
        expect("liste vide : jamais", g2.step(3, "com.whatsapp", ListenRules.none()).act == ListenOfferGate.Act.NONE);
        ListenOfferGate.Step late = g2.step(3, "", rules).next.step(3, "com.whatsapp", rules);
        expect("paquet connu en cours d'appel : la proposition arrive alors", late.act == ListenOfferGate.Act.OFFER);
        expect("sonnerie (mode 1) : rien", g2.step(1, "com.whatsapp", rules).act == ListenOfferGate.Act.NONE);
        ListenOfferGate.Step ring = g2.step(1, "com.whatsapp", rules);
        expect("sonnerie sans appel : pas de fin d'appel", ring.next.step(0, "", rules).act == ListenOfferGate.Act.NONE);
        System.out.println(failures == 0 ? "ListenOfferGateCheck OK (" + cases + " cas)"
                : "ListenOfferGateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }
}
