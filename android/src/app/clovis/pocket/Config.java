package app.clovis.pocket;

/** Constantes partagées de l'application. */
final class Config {
    static final String SERVER_HOST = "127.0.0.1";
    static final int SERVER_PORT = 8765;
    static final String SERVER_URL = "http://" + SERVER_HOST + ":" + SERVER_PORT;

    static final String ACTION_PAIR = "app.clovis.pocket.PAIR";
    static final String EXTRA_PAIR_KEY = "k";
    /** Appui long déjà tranché par AssistActivity : MainActivity ouvre l'écoute sans refaire la décision. */
    static final String EXTRA_ASSIST_DECIDED = "app.clovis.pocket.extra.ASSIST_DECIDED";
    /** Bouton jaune « Réunion » du widget Compagnon : ouvre l'app et déclenche l'écoute silencieuse. */
    static final String ACTION_WIDGET_MEETING = "app.clovis.pocket.WIDGET_MEETING";
    static final String HEADER_KEY = "X-Clovis-Key";

    static final int PING_TIMEOUT_MS = 1500;
    static final int PROBE_TIMEOUT_MS = 2000;
    static final int UPLOAD_TIMEOUT_MS = 30000;
    static final long BOOT_WINDOW_MS = 25000;
    static final long BOOT_RETRY_MS = 1000;

    static final int MAX_UPLOAD_BYTES = 12 * 1024 * 1024;
    static final int MAX_IMAGE_SOURCE_BYTES = 40 * 1024 * 1024;
    static final int MAX_SHARE_FILES = 8;
    static final int MAX_IMAGE_SIDE = 1600;
    static final int JPEG_QUALITY = 85;
    static final int MAX_RESPONSE_BYTES = 64 * 1024;

    static final String TERMUX_PACKAGE = "com.termux";
    static final String TERMUX_SERVICE = "com.termux.app.RunCommandService";
    static final String TERMUX_ACTION_RUN = "com.termux.RUN_COMMAND";
    static final String TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND";
    static final String TERMUX_EXTRA_PATH = "com.termux.RUN_COMMAND_PATH";
    static final String TERMUX_EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND";
    static final String TERMUX_SERVER_PATH = "/data/data/com.termux/files/usr/bin/clovis-server";
    /** Entrée standard de la commande (Termux 0.115 et plus) : le secret du pont n'est jamais passé en argument. */
    static final String TERMUX_EXTRA_STDIN = "com.termux.RUN_COMMAND_STDIN";
    /** Enregistrement du secret du pont (setup/clovis-bridge-register, installé par termux-deploy.sh). */
    static final String TERMUX_REGISTER_PATH = "/data/data/com.termux/files/usr/bin/clovis-bridge-register";

    // Pont local (lot 3, notes internes §2) : adresse de bouclage seulement, port fixe.
    static final String BRIDGE_HOST = "127.0.0.1";
    static final int BRIDGE_PORT = 8766;

    static final String GOOGLE_TTS_ENGINE = "com.google.android.tts";
    static final String TTS_LANGUAGE_TAG = "fr-FR";
    static final String STT_LANGUAGE_TAG = "fr-BE";
    static final String SHARED_TEXT_NAME = "partage.txt";

    static final String STT_FALLBACK_TAG = "fr-FR";
    static final String STT_BELGIAN_TAG = "fr-BE";
    static final String VOICE_PREVIEW_TEXT = UiText.t("voice_preview_text", "Bonjour, je suis Clovis. Voici ma voix.");

    static final int HTTP_TIMEOUT_MS = 8000;
    static final int EVENTS_WAIT_S = 20;
    static final int EVENTS_TIMEOUT_MS = (EVENTS_WAIT_S + 10) * 1000;
    /** Délai glissant : le suivi d'une exécution s'arrête ce temps après le dernier événement utile (RunDeadline). */
    static final long HEADLESS_RUN_MS = 3 * 60 * 1000L;
    /** Garde absolu d'une exécution sans interface, quoi qu'il arrive. */
    static final long HEADLESS_RUN_MAX_MS = 30 * 60 * 1000L;
    /** Notification poussée au serveur (MessageListener) : délai court, l'échec est ignoré (le sondage reste le filet). */
    static final int NOTIFY_TIMEOUT_MS = 3000;
    static final long SERVER_WAIT_MS = 20000;

    // Boîte d'envoi serveur -> app (1.17) : sondage long, comme le copilote. LONG_POLL_S du serveur = 20.
    static final int OUTBOX_WAIT_S = 20;
    static final long OUTBOX_BACKOFF_MIN_MS = 3000;
    static final long OUTBOX_BACKOFF_MAX_MS = 60000;
    static final int OUTBOX_FILE_TIMEOUT_MS = 15000;

    // Copilote proactif
    static final int COPILOT_WAIT_S = 20;
    static final long COPILOT_BACKOFF_MIN_MS = 5000;
    static final long COPILOT_BACKOFF_MAX_MS = 60000;
    static final long COPILOT_UNPAIRED_RETRY_MS = 600000;
    static final long COPILOT_LAUNCH_GAP_MS = 600000;
    static final long COPILOT_DOWN_BEFORE_LAUNCH_MS = 120000;
    /** Fenêtre d'écoute du mot « parle » (chemin B). Figé selon la porte G0 (PresenceVoiceprintCheck : passée au banc). */
    static final boolean PRESENCE_WINDOW_ENABLED = true;

    /** Dépôt public : création d'un ticket. L'application n'y envoie rien, elle ouvre le navigateur. */
    static final String ISSUES_URL = "https://github.com/Skill2Cochon/C.L.O.V.I.S/issues/new";

    private Config() {
    }
}
