package app.jarvis.pocket;

import app.jarvis.pocket.CopilotTrace.Why;
import app.jarvis.pocket.ParleWindowPlan.Mode;
import app.jarvis.pocket.ParleWindowPlan.Plan;

/** Banc PC de {@link ParleWindowPlan} (1.48, L9) : « parle » sans mot d'éveil, grammaire seule, refus. */
public final class ParleWindowPlanCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        Plan a = ParleWindowPlan.decide(true, true, true, false);
        expect("veille + empreinte : comme avant", a.mode == Mode.STANDBY_PRINT && a.why == Why.AUCUNE && a.open());
        Plan b = ParleWindowPlan.decide(true, false, true, false);
        expect("veille sans empreinte : grammaire seule (et plus de refus)", b.mode == Mode.STANDBY_GRAMMAR
                && b.why == Why.EMPREINTE_ABSENTE && b.open());
        Plan c = ParleWindowPlan.decide(false, true, true, false);
        expect("veille arrêtée + empreinte : micro court propre", c.mode == Mode.OWN_MIC_PRINT
                && c.why == Why.VEILLE_ARRETEE);
        Plan d = ParleWindowPlan.decide(false, false, true, false);
        expect("veille arrêtée sans empreinte : micro court, grammaire seule", d.mode == Mode.OWN_MIC_GRAMMAR
                && d.why == Why.VEILLE_ARRETEE && d.open());
        Plan e = ParleWindowPlan.decide(true, true, false, false);
        expect("appel en cours : fermée", e.mode == Mode.NONE && e.why == Why.APPEL && !e.open());
        Plan f = ParleWindowPlan.decide(false, true, true, true);
        expect("micro pris : fermée", f.mode == Mode.NONE && f.why == Why.MICRO_PRIS);
        expect("l'appel prime sur le micro pris", ParleWindowPlan.decide(true, true, false, true).why == Why.APPEL);
        expect("grammaire seule : « parle » à 0,85", ParleWindowPlan.grammarOnlyAccepts("parle", 0.85));
        expect("grammaire seule : 0,84 refusé", !ParleWindowPlan.grammarOnlyAccepts("parle", 0.84));
        expect("grammaire seule : autre mot refusé", !ParleWindowPlan.grammarOnlyAccepts("parles", 1.0)
                && !ParleWindowPlan.grammarOnlyAccepts(null, 1.0));
        expect("casse et espaces tolérés", ParleWindowPlan.grammarOnlyAccepts(" Parle ", 0.9));
        // Lot B : décision complète, grammaire seule, contrôle de voix, micro pris.
        expect("fenêtre coupée à la compilation : fermée", !ParleWindowPlan.decide(false, false, true, true, true, false).open());
        Plan saver = ParleWindowPlan.decide(true, true, true, true, true, false);
        expect("économiseur actif : pas de fenêtre (règle L7)", !saver.open() && saver.why == Why.AUCUNE);
        expect("économiseur éteint : décision ordinaire", ParleWindowPlan.decide(true, false, true, true, true, false).mode == Mode.STANDBY_PRINT);
        expect("viaStandby et ownMic", ParleWindowPlan.decide(true, true, true, false).viaStandby()
                && ParleWindowPlan.decide(false, false, true, false).ownMic()
                && !ParleWindowPlan.decide(true, false, true, false).ownMic()
                && !ParleWindowPlan.decide(false, true, false, false).viaStandby());
        expect("grammaire seule : 0,84 refusé, 0,85 accepté", !ParleWindowPlan.grammarAccepts(true, 0.84)
                && ParleWindowPlan.grammarAccepts(true, 0.85));
        expect("grammaire seule : mots refusés = refusé même à 1,0", !ParleWindowPlan.grammarAccepts(false, 1.0));
        expect("grammaire seule : confiance NaN refusée", !ParleWindowPlan.grammarAccepts(true, Double.NaN));
        ParleWindowPlan.After ok = ParleWindowPlan.afterVoice(true, CommandGate.Verdict.ACCEPT);
        expect("voix reconnue : ACCEPTED sans phrase", ok.result == PresenceWindow.Result.ACCEPTED && ok.refusalPhrase == null);
        ParleWindowPlan.After no = ParleWindowPlan.afterVoice(true, CommandGate.Verdict.REJECT);
        expect("voix refusée : REJECTED + phrase de refus", no.result == PresenceWindow.Result.REJECTED
                && CommandGate.REFUSAL_PHRASE.equals(no.refusalPhrase));
        ParleWindowPlan.After bypass = ParleWindowPlan.afterVoice(true, CommandGate.Verdict.BYPASS);
        expect("BYPASS (passage écran) jamais rendu pour « parle » : refusé", bypass.result == PresenceWindow.Result.REJECTED
                && CommandGate.REFUSAL_PHRASE.equals(bypass.refusalPhrase));
        ParleWindowPlan.After word = ParleWindowPlan.afterVoice(false, CommandGate.Verdict.ACCEPT);
        expect("mot refusé : REJECTED sans phrase, le contrôle n'y change rien", word.result == PresenceWindow.Result.REJECTED
                && word.refusalPhrase == null);
        expect("contrôle absent (null) : accepté", ParleWindowPlan.afterVoice(true, null).result == PresenceWindow.Result.ACCEPTED);
        expect("micro libre", !ParleWindowPlan.micTaken(false, false, false, false, false, false, false));
        for (int i = 0; i < 7; i++) {
            boolean[] flags = new boolean[7];
            flags[i] = true;
            expect("micro pris par la cause n° " + i, ParleWindowPlan.micTaken(flags[0], flags[1], flags[2], flags[3], flags[4],
                    flags[5], flags[6]));
        }
        reprise2();
        attestation();
        System.out.println(failures == 0 ? "ParleWindowPlanCheck OK (" + cases + " cas)"
                : "ParleWindowPlanCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Reprise 2 de la finition : mode du micro, micro de la page, économiseur, fil de veille qui meurt. */
    /** 1.57 : attestation de voix portée par la fenêtre « parle ». */
    private static void attestation() {
        expect("VERIFIED : ACCEPTED, accepte", ParleWindowPlan.afterVoice(true, CommandGate.Verdict.VERIFIED).result
                == PresenceWindow.Result.ACCEPTED
                && "accepte".equals(ParleWindowPlan.afterVoice(true, CommandGate.Verdict.VERIFIED).voiceCheck));
        expect("ACCEPT : ACCEPTED, eteint", "eteint".equals(ParleWindowPlan.afterVoice(true, CommandGate.Verdict.ACCEPT).voiceCheck)
                && ParleWindowPlan.afterVoice(true, CommandGate.Verdict.ACCEPT).result == PresenceWindow.Result.ACCEPTED);
        expect("null : ACCEPTED, eteint", "eteint".equals(ParleWindowPlan.afterVoice(true, null).voiceCheck)
                && ParleWindowPlan.afterVoice(true, null).result == PresenceWindow.Result.ACCEPTED);
        ParleWindowPlan.After no = ParleWindowPlan.afterVoice(true, CommandGate.Verdict.REJECT);
        expect("REJECT : REJECTED, phrase de refus, refuse", no.result == PresenceWindow.Result.REJECTED
                && CommandGate.REFUSAL_PHRASE.equals(no.refusalPhrase) && "refuse".equals(no.voiceCheck));
        ParleWindowPlan.After by = ParleWindowPlan.afterVoice(true, CommandGate.Verdict.BYPASS);
        expect("BYPASS : REJECTED, eteint", by.result == PresenceWindow.Result.REJECTED && "eteint".equals(by.voiceCheck));
        ParleWindowPlan.After word = ParleWindowPlan.afterVoice(false, CommandGate.Verdict.VERIFIED);
        expect("mot refusé : REJECTED, eteint même avec VERIFIED", word.result == PresenceWindow.Result.REJECTED
                && "eteint".equals(word.voiceCheck));
        for (PresenceWindow.Result r : new PresenceWindow.Result[] {PresenceWindow.Result.REJECTED,
                PresenceWindow.Result.INTERRUPTED, PresenceWindow.Result.NOTHING}) {
            expect("deliveryCheck " + r + " + accepte : eteint", "eteint".equals(ParleWindowPlan.deliveryCheck(r, "accepte")));
        }
        expect("deliveryCheck ACCEPTED + accepte", "accepte".equals(ParleWindowPlan.deliveryCheck(PresenceWindow.Result.ACCEPTED, "accepte")));
        expect("deliveryCheck ACCEPTED + ACCEPTE : eteint", "eteint".equals(ParleWindowPlan.deliveryCheck(PresenceWindow.Result.ACCEPTED, "ACCEPTE")));
        expect("deliveryCheck ACCEPTED + null : eteint", "eteint".equals(ParleWindowPlan.deliveryCheck(PresenceWindow.Result.ACCEPTED, null)));
    }

    private static void reprise2() {
        // Grave : « à la demande » sans le service du mot d'éveil = silence, jamais de micro court.
        MicMode cachedOnDemand = ParleWindowPlan.effectiveMicMode(false, MicMode.CONTINUOUS, "on_demand");
        expect("service arrêté : le mode vient du cache, pas du bus remis à continuous", cachedOnDemand == MicMode.ON_DEMAND);
        Plan od = ParleWindowPlan.decide(true, false, ParleWindowPlan.micModeAllows(cachedOnDemand, true), false, false, true, false);
        expect("on_demand sans client : fenêtre fermée (mode_micro), jamais OWN_MIC", od.mode == Mode.NONE
                && od.why == Why.MODE_MICRO && !od.ownMic());
        expect("ancien calcul (6 arguments) ouvrait le micro court : le défaut existait",
                ParleWindowPlan.decide(true, false, false, false, true, false).ownMic());
        expect("service en marche : son mode fait foi", ParleWindowPlan.effectiveMicMode(true, MicMode.ON_DEMAND, "")
                == MicMode.ON_DEMAND && ParleWindowPlan.effectiveMicMode(true, null, "on_demand") == MicMode.CONTINUOUS);
        expect("sans cache : continuous", ParleWindowPlan.effectiveMicMode(false, MicMode.ON_DEMAND, "") == MicMode.CONTINUOUS
                && ParleWindowPlan.effectiveMicMode(false, null, "inconnu") == MicMode.CONTINUOUS);
        // Moyen : conditional, téléphone verrouillé = pas d'écoute.
        expect("conditional verrouillé : écoute interdite", !ParleWindowPlan.micModeAllows(MicMode.CONDITIONAL, false));
        expect("conditional déverrouillé : permise", ParleWindowPlan.micModeAllows(MicMode.CONDITIONAL, true));
        expect("continuous : toujours permise", ParleWindowPlan.micModeAllows(MicMode.CONTINUOUS, false)
                && ParleWindowPlan.micModeAllows(null, false));
        Plan locked = ParleWindowPlan.decide(true, false, false, false, true, true, false);
        expect("conditional verrouillé, veille sans mot d'éveil : NONE mode_micro (et pas OWN_MIC)",
                locked.mode == Mode.NONE && locked.why == Why.MODE_MICRO);
        expect("économiseur prime sur le mode (raison « aucune », comme avant)",
                ParleWindowPlan.decide(true, true, false, false, true, true, false).why == Why.AUCUNE);
        expect("mode permis : décision d'avant", ParleWindowPlan.decide(true, false, true, false, false, true, false).mode
                == Mode.OWN_MIC_GRAMMAR);
        // Moyen : micro de la page ou apprentissage (activityMic) = micro pris, et la fenêtre en cours cède.
        expect("micro de la page : micro pris", ParleWindowPlan.micTaken(false, false, false, false, false, false, true));
        expect("fenêtre ordinaire : continue", !ParleWindowPlan.mustStop(false, false, true, false, false, false, true, true,
                false, false));
        expect("micro de la page pendant la fenêtre : elle s'arrête", ParleWindowPlan.mustStop(false, false, true, false, false,
                false, true, true, true, false));
        // Faible : économiseur allumé pendant la fenêtre.
        expect("économiseur pendant la fenêtre : elle s'arrête", ParleWindowPlan.mustStop(false, false, true, false, false,
                false, true, true, false, true));
        boolean[] base = {false, false, true, false, false, false, true, true, false, false};
        for (int i = 0; i < base.length; i++) {
            boolean[] f = base.clone();
            f[i] = !f[i];
            expect("arrêt par la cause n° " + i, ParleWindowPlan.mustStop(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], f[8], f[9]));
        }
        // Moyen : fil de veille dont l'arrêt est demandé mais encore vivant.
        expect("aucun fil de veille : ouverture", ParleWindowPlan.standbyWait(false, 0) == ParleWindowPlan.StandbyWait.OPEN);
        expect("fil de veille vivant : attente", ParleWindowPlan.standbyWait(true, 2999) == ParleWindowPlan.StandbyWait.WAIT);
        expect("fil de veille vivant après 3 s : micro_pris", ParleWindowPlan.standbyWait(true, 3000) == ParleWindowPlan.StandbyWait.FAIL);
        expect("fil mort après attente : ouverture", ParleWindowPlan.standbyWait(false, 5000) == ParleWindowPlan.StandbyWait.OPEN);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
