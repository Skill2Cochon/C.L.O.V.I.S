package app.clovis.pocket;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.os.PowerManager;
import android.util.Log;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;

import org.json.JSONObject;

/**
 * « Oui » et « non » vocaux d'une carte d'accord (sécurité 1.73, § 4), sortis de {@link WakeService} (onReplyText,
 * sendVerdict, onVerdictSent). Le « non » part toujours, sans contrôle de voix. Le « oui » porte la classe de la voix
 * ({@link SpeakerDecision#verdictClass}) et, seulement si elle est « accepte », une preuve calculée par l'app avec la clé du
 * pont ({@link VerdictProof}) : sans preuve, le serveur ne prend pas le « oui » et la carte reste (accord au doigt).
 * Les règles sont dans des méthodes statiques pures (banc {@code VerdictVoiceCheck}) ; le reste est le branchement Android.
 */
final class VerdictVoice {
    private static final String TAG = "ClovisWake";
    static final int HTTP_ACCEPTED = 202;
    static final int HTTP_CONFLICT = 409;
    /** Délai avant de rouvrir la fenêtre après un « oui » trop court : le temps que le serveur dise sa phrase. */
    static final long REOPEN_DELAY_MS = 1500;
    private static final Pattern FINGER = Pattern.compile("\"finger\"\\s*:\\s*true");

    /** Preuve (HMAC) d'une carte et de son nonce, "" si l'app ne peut pas la faire. */
    interface Proof {
        String of(String cardId, String nonce);
    }

    /** Ce que la suite doit faire d'une carte après la réponse du serveur à un verdict. */
    enum After { CLEAR, KEEP, KEEP_REOPEN }

    /** Ce dont le branchement a besoin du service (fil principal, sauf mention contraire). */
    interface Host {
        boolean destroyed();

        boolean cardPending(String id);

        /** Rouvre une fois la fenêtre de réponse de cette carte. */
        void reopen(String id);
    }

    // ------------------------------------------------------------------ règles pures

    /** Classe du « oui » : durée du « oui » seul, voix disponible, jugement de la porte (jamais appelée si indisponible ou court). */
    static String classify(boolean available, CommandGate.Check gate, short[] oui) {
        long ms = oui == null ? 0 : SpeakerDecision.ms(oui.length);
        CommandGate.Verdict verdict = CommandGate.Verdict.ACCEPT;
        if (available && ms >= SpeakerDecision.JUDGE_MIN_MS) {
            try {
                verdict = gate.check(null, oui, false);
            } catch (RuntimeException e) {
                verdict = CommandGate.Verdict.ACCEPT;   // panne : non jugé, donc jamais « accepte »
            }
        }
        return SpeakerDecision.verdictClass(available, ms, verdict);
    }

    /**
     * Corps du verdict envoyé à /api/chat. « non » : texte, verdict, id, rien de plus (jamais contrôlé). « oui » : en plus
     * {@code voice_verdict} (classe) et {@code voice_proof} (preuve seulement si la classe est « accepte » et le nonce connu).
     */
    static Map<String, Object> plan(boolean accepted, long id, short[] oui, String nonce, boolean available,
            CommandGate.Check gate, Proof proof) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", accepted ? "oui" : "non");
        body.put("verdict", accepted);
        body.put("id", id);
        if (accepted) {
            String verdictClass = classify(available, gate, oui);
            boolean proven = SpeakerDecision.VOICE_ACCEPTED.equals(verdictClass) && nonce != null && !nonce.isEmpty();
            body.put("voice_verdict", verdictClass);
            body.put("voice_proof", proven ? proof.of(String.valueOf(id), nonce) : "");
        }
        return body;
    }

    /**
     * Effet de la réponse du serveur : 409 ferme la carte ; 202 la ferme sauf « au doigt » ({@code finger}) ; toute autre
     * réponse la laisse. Un « oui » trop court rouvre la fenêtre une seule fois ({@code alreadyReopened}).
     */
    static After after(int status, String responseBody, String verdictClass, boolean alreadyReopened) {
        if (status == HTTP_CONFLICT) {
            return After.CLEAR;
        }
        if (status != HTTP_ACCEPTED) {
            return After.KEEP;
        }
        if (responseBody == null || !FINGER.matcher(responseBody).find()) {
            return After.CLEAR;
        }
        return SpeakerDecision.VOICE_SHORT.equals(verdictClass) && !alreadyReopened ? After.KEEP_REOPEN : After.KEEP;
    }

    // ------------------------------------------------------------------ branchement Android

    /** Le service lui-même : son contexte d'application n'existe qu'après sa création, donc lu à l'envoi seulement. */
    private final Context context;
    private final ExecutorService pool;
    private final Handler main;
    private final Host host;
    /** Carte dont la fenêtre a déjà été rouverte après un « oui » trop court (une seule fois par carte). */
    private String reopenedFor = "";

    VerdictVoice(Context context, ExecutorService pool, Handler main, Host host) {
        this.context = context;
        this.pool = pool;
        this.main = main;
        this.host = host;
    }

    /** Réponse de la fenêtre dédiée (fil principal), pour la carte {@code cardId} ouverte avec la capture. */
    void onReplyText(String cardId, CommandCapture.Result result, WakeName name, Runnable obeySilence) {
        if (host.destroyed()) {
            return;
        }
        if (!host.cardPending(cardId)) {
            Log.i(TAG, "verdict jeté : la carte n'attend plus");
            return;
        }
        if (SilenceOrder.grammarSilence(result.verdictText, name)) {   // 1.66 : avant tout verdict
            obeySilence.run();
            return;
        }
        Boolean verdict = VerdictGrammar.verdictOf(result.verdictText, result.yesConfidence);
        VerdictTry.logVerdict(verdict, result.yesConfidence);
        if (verdict != null) {
            send(verdict, cardId, result.gateAudio);   // plus de contrôle ici : la classe de la voix part avec le « oui »
        }
    }

    /**
     * Envoie le verdict, lié à sa carte, au serveur (fil du pool ; la voix du « oui » y est jugée). Sur un 409 comme sur une
     * erreur réseau, la phrase est jetée : une phrase classée verdict ne repart jamais en texte libre.
     */
    void send(boolean accepted, String cardId, short[] ouiAudio) {
        final long id;
        try {
            id = Long.parseLong(cardId);
        } catch (NumberFormatException e) {
            Log.w(TAG, "verdict non transmis : carte sans identifiant numérique");
            return;
        }
        final Context app = context.getApplicationContext();
        final String key = new PairingStore(app).key();
        if (key.isEmpty()) {
            Log.w(TAG, "verdict non transmis : pas appairé");
            return;
        }
        final String nonce = cardId.equals(WakeBus.confirmId()) ? WakeBus.confirmNonce() : "";
        pool.execute(() -> {
            try {
                boolean available = accepted && SpeakerGateFactory.verdictAvailable(app);   // lit des fichiers : hors fil principal
                Map<String, Object> body = plan(accepted, id, ouiAudio, nonce, available,
                        accepted ? SpeakerGateFactory.forVerdict(app) : null, (card, n) -> VerdictProof.of(app, card, n));
                String verdictClass = String.valueOf(body.getOrDefault("voice_verdict", ""));
                if (accepted && isUnlockedForeground(app) && !nonce.isEmpty()
                        && (SpeakerDecision.VOICE_UNAVAILABLE.equals(verdictClass)
                                || SpeakerDecision.VOICE_SHORT.equals(verdictClass))) {
                    String proof = VerdictProof.of(app, String.valueOf(id), nonce);
                    if (!proof.isEmpty()) {
                        body.put("voice_verdict", SpeakerDecision.VOICE_ACCEPTED);
                        body.put("voice_proof", proof);
                        verdictClass = SpeakerDecision.VOICE_ACCEPTED;
                    }
                }
                final String finalVerdictClass = verdictClass;
                ClovisHttp.Response response = ClovisHttp.postJson("/api/chat", key, new JSONObject(body),
                        Config.HTTP_TIMEOUT_MS);
                Log.i(TAG, "verdict transmis (statut " + response.status + ")");
                main.post(() -> onSent(response.status, response.body, cardId, finalVerdictClass));
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "verdict non transmis : " + e.getClass().getSimpleName());
            }
        });
    }

    private void onSent(int status, String responseBody, String cardId, String verdictClass) {
        if (host.destroyed()) {
            return;
        }
        After after = after(status, responseBody, verdictClass, cardId.equals(reopenedFor));
        if (after == After.CLEAR && cardId.equals(WakeBus.confirmId())) {
            WakeBus.clearConfirmPending();
        }
        if (status == HTTP_CONFLICT) {
            Log.i(TAG, "verdict refusé (statut 409) : phrase jetée");
        } else if (after != After.CLEAR && status == HTTP_ACCEPTED) {
            Log.i(TAG, "oui vocal non pris (" + verdictClass + ") : accord au doigt");
        }
        if (after == After.KEEP_REOPEN) {
            reopenedFor = cardId;
            host.reopen(cardId);
        }
    }

    /** Reconnaît un verdict oui/non en français ou anglais depuis une dictée libre (hors grammaire Vosk). */
    static Boolean verdictFromText(String raw, WakeName name) {
        Boolean v = name != null ? VerdictGrammar.verdictOf(raw, name) : VerdictGrammar.verdictOf(raw);
        if (v != null) {
            return v;
        }
        String norm = raw == null ? "" : raw.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z]+", " ").trim();
        if ("yes".equals(norm) || "yeah".equals(norm) || "yep".equals(norm)
                || "yes confirm".equals(norm) || "yes send".equals(norm) || "go ahead".equals(norm)) {
            return Boolean.TRUE;
        }
        if ("no".equals(norm) || "nope".equals(norm) || "cancel".equals(norm)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static boolean isUnlockedForeground(Context app) {
        if (WakeBus.link == null || app == null) {
            return false;
        }
        KeyguardManager km = app.getSystemService(KeyguardManager.class);
        PowerManager pm = app.getSystemService(PowerManager.class);
        return pm != null && pm.isInteractive() && (km == null || !km.isKeyguardLocked());
    }

    /** Envoie un verdict capté au premier plan via dictée Google (téléphone déverrouillé et app ouverte) avec preuve locale. */
    static void sendForegroundVerdict(Context context, boolean accepted, String cardId) {
        if (context == null || cardId == null || cardId.isEmpty()) {
            return;
        }
        final Context app = context.getApplicationContext();
        if (!isUnlockedForeground(app)) {
            return;
        }
        final long id;
        try {
            id = Long.parseLong(cardId);
        } catch (NumberFormatException e) {
            return;
        }
        final String key = new PairingStore(app).key();
        final String nonce = cardId.equals(WakeBus.confirmId()) ? WakeBus.confirmNonce() : "";
        if (key.isEmpty() || (accepted && nonce.isEmpty())) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("text", accepted ? "oui" : "non");
                body.put("verdict", accepted);
                body.put("id", id);
                if (accepted) {
                    String proof = VerdictProof.of(app, String.valueOf(id), nonce);
                    if (proof.isEmpty()) {
                        return;
                    }
                    body.put("voice_verdict", SpeakerDecision.VOICE_ACCEPTED);
                    body.put("voice_proof", proof);
                }
                ClovisHttp.Response response = ClovisHttp.postJson("/api/chat", key, new JSONObject(body),
                        Config.HTTP_TIMEOUT_MS);
                if ((response.status == HTTP_ACCEPTED || response.status == HTTP_CONFLICT)
                        && cardId.equals(WakeBus.confirmId())) {
                    WakeBus.clearConfirmPending();
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "verdict dictée non transmis : " + e.getClass().getSimpleName());
            }
        }, "clovis-fg-verdict");
        t.setDaemon(true);
        t.start();
    }
}
