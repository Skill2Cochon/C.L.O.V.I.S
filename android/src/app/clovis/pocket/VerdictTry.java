package app.clovis.pocket;

import android.util.Log;

/**
 * Verdict d'une carte d'accord dit après le mot d'éveil (sorti de {@link WakeService} en 1.66 pour tenir sous 2 500 lignes ;
 * code déplacé à l'identique). Un accord n'est retenu que si le texte libre ne le contredit pas.
 */
final class VerdictTry {
    private static final String TAG = "ClovisWake";
    /** Au-delà, la phrase est une commande, pas un verdict. */
    static final int VERDICT_MAX_FREE_WORDS = 3;

    private VerdictTry() {
    }

    static int wordCount(String text) {
        String plain = WakePhrase.normalize(text);
        return plain.isEmpty() ? 0 : plain.split(" ").length;
    }

    static void logVerdict(Boolean verdict, double yesConfidence) {
        Log.i(TAG, String.format(java.util.Locale.ROOT, "verdict : %s (confiance oui %.2f)",
                verdict == null ? "aucun" : verdict ? "oui" : "non", yesConfidence));
    }

    /** Envoi d'un verdict ({@link VerdictVoice#send}) : l'audio du « oui » part avec lui pour le contrôle de voix, jamais pour un « non ». */
    interface Sender {
        void send(boolean accepted, String cardId, short[] ouiAudio);
    }

    /**
     * Pendant qu'une carte attend : un « oui / non » court est un verdict, pas une commande. Vrai s'il a été envoyé. Appelé AVANT
     * le contrôle de voix des commandes : le « non » n'y est jamais soumis, le « oui » porte sa propre classe de voix.
     */
    static boolean tryVerdict(java.util.function.Predicate<String> cardPending, Sender send, WakeName name,
            String command, String cardId, CommandCapture.Result result) {
        if (cardId.isEmpty() || result.verdictText.isEmpty() || !cardPending.test(cardId)) {
            return false;
        }
        Boolean verdict = VerdictGrammar.crossCheck(WakePhrase.normalize(command), result.verdictText, result.yesConfidence,
                name);
        logVerdict(verdict, result.yesConfidence);
        if (verdict == null || wordCount(command) > VERDICT_MAX_FREE_WORDS) {
            return false;
        }
        send.send(verdict, cardId, result.gateAudio);
        return true;
    }
}
