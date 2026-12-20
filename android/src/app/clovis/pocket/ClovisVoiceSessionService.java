package app.clovis.pocket;

import android.content.Context;
import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

/**
 * Session d'interaction vocale : délègue immédiatement à {@link AssistTrigger} sans conserver ni inspecter le contenu
 * de l'écran (vie privée).
 */
public final class ClovisVoiceSessionService extends VoiceInteractionSessionService {
    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new ClovisSession(this);
    }

    private static final class ClovisSession extends VoiceInteractionSession {
        ClovisSession(Context context) {
            super(context);
        }

        @Override
        public void onShow(Bundle args, int showFlags) {
            super.onShow(args, showFlags);
            AssistTrigger.handle(getContext(), BluetoothAssistPlan.ACTION_VOICE_INTERACTION);
            hide();
        }

        @Override
        public void onHandleAssist(AssistState state) {
            // Aucun contenu d'écran n'est lu ni transmis.
        }
    }
}
