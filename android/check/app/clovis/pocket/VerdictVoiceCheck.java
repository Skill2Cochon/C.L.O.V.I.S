package app.clovis.pocket;

import java.util.Map;

/**
 * Banc PC de {@link VerdictVoice} (cahier sécurité § 4) : le « non » part toujours sans contrôle de voix, le « oui »
 * porte sa classe et, seulement quand la voix est vérifiée, la preuve HMAC ; jamais un « oui » pris sans preuve.
 */
public final class VerdictVoiceCheck {
    private static int failures;
    private static int cases;

    /** Porte de voix factice : compte les appels, rend le verdict demandé. */
    static class Gate implements CommandGate.Check {
        int calls;
        CommandGate.Verdict answer = CommandGate.Verdict.VERIFIED;

        @Override
        public CommandGate.Verdict check(short[] wakePcm, short[] commandPcm, boolean unlockedForeground) {
            calls++;
            expect("la porte ne reçoit jamais le mot d'éveil ni le passage écran", wakePcm == null && !unlockedForeground);
            return answer;
        }
    }

    static short[] pcm(int ms) {
        return new short[ms * 16];
    }

    public static void main(String[] args) {
        int[] proofCalls = {0};
        VerdictVoice.Proof proof = (id, nonce) -> {
            proofCalls[0]++;
            return "preuve:" + id + ":" + nonce;
        };
        Gate gate = new Gate();

        // « non » : envoyé sans contrôle, même quand la porte refuserait ; aucun champ de voix.
        gate.answer = CommandGate.Verdict.REJECT;
        Map<String, Object> no = VerdictVoice.plan(false, 12, pcm(800), "n1", true, gate, proof);
        expect("non : texte, verdict faux, id", "non".equals(no.get("text")) && Boolean.FALSE.equals(no.get("verdict"))
                && Long.valueOf(12).equals(no.get("id")));
        expect("non : aucun champ de voix", !no.containsKey("voice_verdict") && !no.containsKey("voice_proof"));
        expect("non : la porte n'est jamais appelée, aucune preuve", gate.calls == 0 && proofCalls[0] == 0);

        // « oui » trop court : classe court, pas de preuve, pas de calcul.
        gate.answer = CommandGate.Verdict.VERIFIED;
        Map<String, Object> shortYes = VerdictVoice.plan(true, 12, pcm(200), "n1", true, gate, proof);
        expect("oui court : classe court", "court".equals(shortYes.get("voice_verdict")) && "oui".equals(shortYes.get("text"))
                && Boolean.TRUE.equals(shortYes.get("verdict")));
        expect("oui court : preuve vide et porte non appelée", "".equals(shortYes.get("voice_proof")) && gate.calls == 0 && proofCalls[0] == 0);

        // Sans empreinte (ou sans modèle) : indisponible, même court ou long.
        Map<String, Object> none = VerdictVoice.plan(true, 12, pcm(1500), "n1", false, gate, proof);
        expect("oui sans empreinte : indisponible", "indisponible".equals(none.get("voice_verdict")) && "".equals(none.get("voice_proof")));
        expect("oui sans empreinte : aucun calcul", gate.calls == 0 && proofCalls[0] == 0);
        expect("oui sans empreinte et court : indisponible (prime sur court)",
                "indisponible".equals(VerdictVoice.plan(true, 12, pcm(100), "n1", false, gate, proof).get("voice_verdict")));

        // Voix vérifiée : preuve liée à la carte et au nonce.
        Map<String, Object> ok = VerdictVoice.plan(true, 12, pcm(1000), "n1", true, gate, proof);
        expect("oui vérifié : classe accepte", "accepte".equals(ok.get("voice_verdict")));
        expect("oui vérifié : preuve de CETTE carte et de CE nonce", "preuve:12:n1".equals(ok.get("voice_proof")) && gate.calls == 1);

        // Voix d'un autre : refuse, jamais de preuve.
        gate.answer = CommandGate.Verdict.REJECT;
        proofCalls[0] = 0;
        Map<String, Object> bad = VerdictVoice.plan(true, 12, pcm(1000), "n1", true, gate, proof);
        expect("oui d'une autre voix : refuse, sans preuve", "refuse".equals(bad.get("voice_verdict")) && "".equals(bad.get("voice_proof"))
                && proofCalls[0] == 0);

        // Porte qui ne juge pas (panne : ACCEPT) : indisponible, jamais accepte.
        gate.answer = CommandGate.Verdict.ACCEPT;
        expect("porte en panne : indisponible", "indisponible".equals(VerdictVoice.plan(true, 12, pcm(1000), "n1", true, gate, proof).get("voice_verdict")));
        Gate boom = new Gate() {
            @Override
            public CommandGate.Verdict check(short[] w, short[] c, boolean u) {
                throw new IllegalStateException("panne");
            }
        };
        expect("porte qui lève : indisponible", "indisponible".equals(VerdictVoice.plan(true, 12, pcm(1000), "n1", true, boom, proof).get("voice_verdict")));

        // Nonce inconnu (page ancienne) : la classe part, la preuve non (le serveur dira « non vérifié »).
        gate.answer = CommandGate.Verdict.VERIFIED;
        proofCalls[0] = 0;
        Map<String, Object> noNonce = VerdictVoice.plan(true, 12, pcm(1000), "", true, gate, proof);
        expect("sans nonce : pas de preuve calculée", "accepte".equals(noNonce.get("voice_verdict")) && "".equals(noNonce.get("voice_proof"))
                && proofCalls[0] == 0);
        expect("audio absent : court", "court".equals(VerdictVoice.plan(true, 12, null, "n1", true, gate, proof).get("voice_verdict")));

        // Après l'envoi : la carte se ferme sauf si le serveur demande l'accord au doigt.
        String finger = "{\"ok\": false, \"finger\": true}";
        expect("202 accepté : carte fermée", VerdictVoice.after(202, "{\"ok\": true, \"confirmation\": true}", "accepte", false) == VerdictVoice.After.CLEAR);
        expect("409 : carte fermée", VerdictVoice.after(409, "", "accepte", false) == VerdictVoice.After.CLEAR);
        expect("202 « au doigt » : carte gardée", VerdictVoice.after(202, finger, "refuse", false) == VerdictVoice.After.KEEP);
        expect("au doigt sans espaces : carte gardée", VerdictVoice.after(202, "{\"ok\":false,\"finger\":true}", "indisponible", false) == VerdictVoice.After.KEEP);
        expect("au doigt après court : fenêtre rouverte une fois", VerdictVoice.after(202, finger, "court", false) == VerdictVoice.After.KEEP_REOPEN);
        expect("au doigt après court, déjà rouverte : carte gardée", VerdictVoice.after(202, finger, "court", true) == VerdictVoice.After.KEEP);
        expect("erreur serveur : carte gardée", VerdictVoice.after(500, "", "accepte", false) == VerdictVoice.After.KEEP
                && VerdictVoice.after(401, null, "", false) == VerdictVoice.After.KEEP);
        expect("finger false n'est pas « au doigt »", VerdictVoice.after(202, "{\"ok\": true, \"finger\": false}", "accepte", false) == VerdictVoice.After.CLEAR);

        // Message de la preuve (cahier § 4) : HMAC-SHA256 hex de « clovis-verdict, id, nonce, accepte » par la clé du pont.
        BridgeAuth auth = new BridgeAuth("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        expect("verdictMac : valeur de référence (HMAC calculé en Python)",
                "5c7b44308a1c440369e93542a74d6761af8b6c440ed7e8bed9c8227c43abc4f1".equals(auth.verdictMac("12", "abcd1234")));
        expect("verdictMac : liée à l'id et au nonce", !auth.verdictMac("13", "abcd1234").equals(auth.verdictMac("12", "abcd1234"))
                && !auth.verdictMac("12", "abcd1235").equals(auth.verdictMac("12", "abcd1234")));

        System.out.println(failures == 0 ? "VerdictVoiceCheck OK (" + cases + " cas)" : "VerdictVoiceCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void expect(String name, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + name);
        }
    }
}
