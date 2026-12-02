package app.jarvis.pocket;

import android.content.Context;
import android.util.Log;

/**
 * Contrôle de voix avant l'envoi d'une commande ({@link CommandGate}), déplacé à l'identique depuis
 * {@code WakeService.gateAllows} (1.66) pour tenir sous 2 500 lignes. Sans crochet installé : toujours oui (1.47). Refus : la
 * demande n'est pas transmise et la phrase de refus est dite.
 */
final class GateTry {
    private static final String TAG = "JarvisWake";

    private GateTry() {
    }

    static boolean allows(Context context, WakeClip wakeClip, JarvisCore core, CommandCapture.Result result,
                          WakeService.CaptureKind kind) {
        // Passage « écran » : seulement pour le bouton micro (cahier L8) ; un mot d'éveil ou une écoute de suite ne
        // l'obtiennent pas parce que l'app est devant.
        boolean unlockedForeground = CommandGate.screenBypass(kind == WakeService.CaptureKind.MANUAL,
                MainActivity.foreground, DeviceLockReporter.lockedNow(context));
        // Lot C : le mot d'éveil n'est donné que pour la tentative née de ce mot d'éveil (liée à son identifiant), une fois.
        short[] wakePcm = wakeClip.take(result.traceId);
        CommandGate.Verdict verdict = CommandGate.run(wakePcm, result.gateAudio, unlockedForeground);
        result.voiceCheck = VoiceCheck.of(verdict);
        if (CommandGate.passes(verdict)) {
            return true;
        }
        Log.i(TAG, "commande refusée par le contrôle de voix");
        core.voice().say(CommandGate.REFUSAL_PHRASE);
        return false;
    }
}
