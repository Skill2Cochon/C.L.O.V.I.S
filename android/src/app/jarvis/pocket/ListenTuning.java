package app.jarvis.pocket;

/**
 * Réglages de l'écoute muette (1.36) que les essais C1 à C5 pourront changer : des constantes, aucune logique, aucune
 * dépendance Android. Les sources audio sont des NOMS (traduits en {@code MediaRecorder.AudioSource} par la boucle).
 */
final class ListenTuning {
    private ListenTuning() {
    }

    // --- Audio ---
    static final int SAMPLE_RATE_HZ = 16000;
    /** Bloc de lecture : 1 280 échantillons = 80 ms (comme {@code HotwordDetector.CHUNK}). */
    static final int BLOCK_SAMPLES = 1280;
    static final int BLOCK_MS = 80;
    /** Source dans la pièce (nom de {@code MediaRecorder.AudioSource}). */
    static final String ROOM_AUDIO_SOURCE = "VOICE_RECOGNITION";
    /** Source pendant un appel (essai C4 : VOICE_RECOGNITION contre UNPROCESSED contre MIC). */
    static final String CALL_AUDIO_SOURCE = "VOICE_RECOGNITION";
    /** Aucune annulation d'écho en appel : on veut le son du haut-parleur. */
    static final boolean CALL_ECHO_CANCEL = false;
    /** Sortie = écouteur : préférer le micro du haut, collé à l'écouteur (essai C3). */
    static final boolean CALL_PREFER_TOP_MIC_ON_EARPIECE = true;
    /** Niveau (RMS) au-dessus duquel une voix compte comme entendue (critère des essais C1 à C5). */
    static final int LEVEL_THRESHOLD = 1000;

    // --- Parole et tranches ---
    static final int SPEECH_FLOOR_RMS = 350;
    /** Parole = RMS au moins égal à ce facteur fois le bloc le plus calme de la tranche (et au plancher). */
    static final int SPEECH_NOISE_FACTOR = 3;
    /**
     * Niveau calme supposé tant qu'aucun bloc plus calme n'a été vu (départ de la première tranche) : le plancher de
     * parole divisé par le facteur, arrondi au-dessus. Ainsi une parole à niveau constant, ou une tranche ouverte en
     * pleine parole, est comptée comme parole.
     */
    static final int INITIAL_QUIET_RMS = SPEECH_FLOOR_RMS / SPEECH_NOISE_FACTOR + 1;
    static final int ROOM_MIN_SLICE_MS = 20000;
    static final int CALL_MIN_SLICE_MS = 6000;
    static final int MAX_SLICE_MS = 60000;
    static final int PAUSE_CUT_MS = 700;
    /** Une tranche avec moins de parole que cela est jetée sans calcul. */
    static final int MIN_SPEECH_MS = 1000;
    /**
     * 1.46, appel seulement : à l'arrêt de l'écoute ou au changement de sortie, la tranche en cours est calculée dès
     * cette durée de parole (3 blocs), pour que la fin d'un appel ne soit plus jetée sans calcul.
     */
    static final int CALL_TAIL_MIN_SPEECH_MS = 240;
    /**
     * 1.46, appel seulement : une tranche qui a moins de {@link #MIN_SPEECH_MS} de parole n'est pas coupée par une pause
     * ordinaire (elle attend la suite), mais elle l'est après ce temps de calme d'affilée. Sans cela un silence, ou un
     * bruit bref suivi de silence, courait jusqu'à {@link #MAX_SLICE_MS} : phrase coupée à 60 s, minute de son à calculer
     * à la fin de l'appel.
     */
    static final int CALL_POOR_PAUSE_MS = 20000;
    /** Tranches en attente (en plus de celle en calcul). */
    static final int MAX_PENDING_SLICES = 1;
    static final int MAX_TEXT_CHARS = 4000;

    // --- Délais ---
    static final int CONFIRM_TIMEOUT_MS = 60000;
    static final int ARMING_TIMEOUT_MS = 2000;
    static final int PING_INTERVAL_MS = 30000;
    /** Fenêtre qui suit un mot d'éveil pour entendre la phrase d'arrêt. */
    static final int STOP_WINDOW_MS = 3000;
    static final int NOTIFICATION_CHECK_MS = 60000;

    // --- Arrêts automatiques ---
    static final int BATTERY_STOP_PCT = 15;
    /** {@code PowerManager.THERMAL_STATUS_SEVERE}. */
    static final int THERMAL_STOP_STATUS = 3;

    // --- Appels : pastille, rond et contour (lot 4). Distances en dp, durées en ms. ---
    /** Diamètre du point vert de l'indicateur de micro d'Android (mesure à confirmer par la sonde adb). */
    static final float DOT_DIAMETER_DP = 6f;
    /** Diamètre du rond orange d'attente (jamais dessiné sur le point vert). */
    static final float WAIT_DIAMETER_DP = 8f;
    /** Distance du point vert au bord droit de la zone utile (hors encoche de coin). */
    static final float DOT_END_MARGIN_DP = 12f;
    /**
     * Décalages de calibrage du point, par orientation (adb : {@code RingProbeReceiver}). 1.46 : portrait recalé sur la
     * mesure (anneau vu à 2,5 px du point réel avec -8 dp, +1 dp) : -8,6 dp, +0,4 dp, soit le centre en
     * (1018,05 ; 87,05) sur l'écran mesuré pour un point réel en (1018 ; 87). Paysage non mesuré, laissé à 0.
     */
    static final float DOT_DX_PORTRAIT_DP = -8.6f;
    static final float DOT_DX_LANDSCAPE_DP = 0f;
    static final float DOT_DY_DP = 0.4f;
    /** Décalage supplémentaire de la place d'attente (à gauche du point). */
    static final float DOT_WAIT_DX_DP = 0f;
    /** Décalage vertical de la pastille par rapport au milieu de la barre d'état. */
    static final float PILL_DY_DP = 0f;
    static final float PILL_WIDTH_DP = 380f;
    /** La pastille suit la taille de police du système jusqu'à cette échelle (au-delà, le texte passe sur 2 lignes). */
    static final float PILL_FONT_SCALE_MAX = 1.6f;
    static final float PILL_SIDE_MARGIN_DP = 8f;
    /** Les cibles tactiles de la pastille débordent de cette hauteur sous la barre d'état, pas plus. */
    static final float PILL_OVERFLOW_DP = 8f;
    static final float STATUS_BAR_FALLBACK_DP = 24f;
    static final float RING_GAP_DP = 2f;
    static final float RING_STROKE_DP = 2.5f;
    /** Orange de l'app (#DE8A62), opaque. */
    static final int RING_COLOR = 0xFFDE8A62;
    /** Liseré sombre (noir à 35 %) pour les barres d'état claires. */
    static final int RING_HALO_COLOR = 0x59000000;
    static final float RING_HALO_DP = 1f;
    /** Décalages et tailles acceptés par la sonde adb (hors bornes : valeur par défaut). */
    static final int PROBE_OFFSET_MAX_DP = 200;
    static final int PROBE_SIZE_MIN_DP = 4;
    static final int PROBE_SIZE_MAX_DP = 40;
    static final int PROBE_SECONDS_DEFAULT = 8;
    static final int PROBE_SECONDS_MAX = 20;

    static final long PROMPT_AFTER_ANSWER_MS = 30000L;
    /** Un avis d'appel plus récent que cela, en mode normal, compte comme une sonnerie (messagerie sans mode sonnerie). */
    static final long RING_FRESH_MS = 60000L;
    /** Un avis d'appel plus vieux que cela ne désigne pas l'appel en cours (vieux salon vocal, chronomètre oublié). */
    static final long CALL_ATTRIB_MS = 180000L;
    static final long CALL_END_GRACE_MS = 1500L;
    static final long CALL_POLL_FAST_MS = 500L;
    static final long CALL_POLL_SLOW_MS = 2000L;
    /** Temps de la grande puce du micro : le rond reste à sa place d'attente avant de glisser sur le point. */
    static final long MIC_CHIP_MS = 5000L;
    static final long PILL_OK_MS = 1200L;
    static final long START_RETRY_MS = 500L;
    static final long START_RETRY_MAX_MS = 5000L;
    /** Plafond d'attente d'un départ d'écoute d'appel sans nouvelle du pilote. */
    static final long START_GUARD_MS = 12000L;
    /** Relecture des réglages au début d'une sonnerie : 1 s au plus, sinon le dernier état connu. */
    static final long REFRESH_WAIT_MS = 1000L;
    /** Décalage d'1 px toutes les 10 minutes contre le marquage des écrans OLED. */
    static final long OLED_SHIFT_MS = 600000L;
}
