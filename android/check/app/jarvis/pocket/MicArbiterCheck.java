package app.jarvis.pocket;

import app.jarvis.pocket.MicArbiter.Grant;
import app.jarvis.pocket.MicArbiter.Kind;
import app.jarvis.pocket.MicArbiter.Owner;

/** Banc PC de {@link MicArbiter} (1.48, lot A) : un seul détenteur du micro, jetons par génération. */
public final class MicArbiterCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        MicArbiter a = new MicArbiter();
        expect("au départ : libre, la veille peut reprendre", a.holder() == Owner.FREE && !a.blocksStandby());

        Grant listen = a.request(Owner.LISTEN);
        expect("écoute sur micro libre : accordée", listen.kind == Kind.GRANTED && listen.token > 0);
        expect("écoute en cours : la veille ne reprend pas", a.blocksStandby());
        expect("PARLE pendant une écoute : refusé", a.request(Owner.PARLE).kind == Kind.REFUSED);
        expect("STANDBY pendant une écoute : refusé (elle attend)", a.request(Owner.STANDBY).kind == Kind.REFUSED);
        expect("PROBE pendant une écoute : refusé", a.request(Owner.PROBE).kind == Kind.REFUSED);
        expect("jeton périmé : sans effet", !a.release(Owner.LISTEN, listen.token + 99) && a.holder() == Owner.LISTEN);
        expect("autre propriétaire : sans effet", !a.release(Owner.PARLE, listen.token) && a.holder() == Owner.LISTEN);
        expect("jeton courant : micro rendu", a.release(Owner.LISTEN, listen.token) && a.holder() == Owner.FREE);
        expect("double rendu : sans effet", !a.release(Owner.LISTEN, listen.token));
        expect("rendu à 0 : sans effet", !a.release(Owner.LISTEN, 0));

        Grant again = a.request(Owner.LISTEN);
        Grant reentrant = a.request(Owner.LISTEN);
        expect("écoute rentrante : un jeton oublié ne bloque jamais l'écoute", reentrant.kind == Kind.GRANTED
                && reentrant.token != again.token);
        expect("l'ancien jeton de la même écoute est périmé", !a.release(Owner.LISTEN, again.token));
        expect("le nouveau rend le micro", a.release(Owner.LISTEN, reentrant.token));

        Grant standby = a.request(Owner.STANDBY);
        expect("veille sur micro libre : accordée, ne bloque pas la veille", standby.kind == Kind.GRANTED && !a.blocksStandby());
        Grant take = a.request(Owner.LISTEN);
        expect("écoute prend la place de la veille", take.kind == Kind.PREEMPT && take.preempted == Owner.STANDBY);
        expect("jeton de la veille périmé après préemption", !a.release(Owner.STANDBY, standby.token));
        a.release(Owner.LISTEN, take.token);

        Grant parle = a.request(Owner.PARLE);
        expect("PARLE sur micro libre : accordé", parle.kind == Kind.GRANTED);
        Grant over = a.request(Owner.LISTEN);
        expect("écoute prend la place de la fenêtre « parle »", over.kind == Kind.PREEMPT && over.preempted == Owner.PARLE);
        a.release(Owner.LISTEN, over.token);

        Grant probe = a.request(Owner.PROBE);
        expect("mesure adb sur micro libre : accordée", probe.kind == Kind.GRANTED);
        expect("écoute refusée pendant la mesure (règle probeHoldsMic)", a.request(Owner.LISTEN).kind == Kind.REFUSED);
        a.release(Owner.PROBE, probe.token);
        Grant enroll = a.request(Owner.ENROLL);
        expect("écoute refusée pendant un apprentissage", a.request(Owner.LISTEN).kind == Kind.REFUSED);
        a.release(Owner.ENROLL, enroll.token);

        Grant st = a.request(Owner.STANDBY);
        Grant pr = a.request(Owner.PROBE);
        expect("mesure prend la place de la veille", pr.kind == Kind.PREEMPT && pr.preempted == Owner.STANDBY);
        a.release(Owner.PROBE, pr.token);
        expect("PARLE refusé si la veille tient le micro", a.request(Owner.STANDBY).granted()
                && a.request(Owner.PARLE).kind == Kind.REFUSED);
        expect("demande vide ou FREE : refusée", a.request(null).kind == Kind.REFUSED
                && a.request(Owner.FREE).kind == Kind.REFUSED);
        expect("jeton jamais réutilisé", st.token != pr.token && pr.token != probe.token);
        // Lot B : le micro court relit son jeton à chaque bloc.
        MicArbiter h = new MicArbiter();
        Grant mine = h.request(Owner.PARLE);
        expect("holds : jeton courant de PARLE", h.holds(Owner.PARLE, mine.token) && !h.holds(Owner.LISTEN, mine.token)
                && !h.holds(Owner.PARLE, mine.token + 1) && !h.holds(Owner.PARLE, 0) && !h.holds(null, mine.token));
        Grant taken = h.request(Owner.LISTEN);
        expect("LISTEN préempte PARLE", taken.kind == Kind.PREEMPT && taken.preempted == Owner.PARLE);
        expect("holds : PARLE préempté ne tient plus rien", !h.holds(Owner.PARLE, mine.token));
        expect("rendre un jeton PARLE périmé est sans effet", !h.release(Owner.PARLE, mine.token) && h.holder() == Owner.LISTEN);
        h.release(Owner.LISTEN, taken.token);
        expect("holds : micro libre", !h.holds(Owner.PARLE, mine.token));

        System.out.println(failures == 0 ? "MicArbiterCheck OK (" + cases + " cas)" : "MicArbiterCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
