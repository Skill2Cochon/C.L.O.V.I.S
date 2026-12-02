package app.clovis.pocket;

/**
 * Valeurs et validation pures des réglages de l'app (cahier 1.15 §2.2), sans dépendance Android : les valeurs arrivent du
 * pont JS en chaînes et rien n'est accepté hors liste ou hors bornes. {@link AppSettings} s'en sert pour lire et écrire.
 */
final class SettingValues {
    static final String KEY_WAKE_PHRASE = "wake_phrase";
    static final String KEY_QUIET_VIBRATE = "quiet_vibrate";
    static final String KEY_PER_HOUR = "copilot_per_hour";
    static final String KEY_ADDRESS_FORM = "address_form";
    /** Appui long sur le bouton d'alimentation pendant que Clovis parle : le faire taire (sans ouvrir l'écoute). */
    static final String KEY_ASSIST_STOPS_SPEECH = "assist_stops_speech";
    /** Nom de l'assistant au réveil (lot 4, A2) ; défaut « Jarvis » (valeur de l'utilisateur). */
    static final String KEY_ASSISTANT_NAME = "assistant_name";
    /** Nom pour lequel l'empreinte du mot d'éveil a été apprise ; absent = « Jarvis » (empreinte de l'utilisateur, 1.24). */
    static final String KEY_VOICEPRINT_NAME = "voiceprint_name";
    /** Patience de fin de phrase (1.28) : courte / normale / longue, défaut normale (voir {@link PhraseEnd}). */
    static final String KEY_PHRASE_END_PATIENCE = "phrase_end_patience";
    static final String PHRASE_END_PATIENCE_DEFAULT = "normale";
    /** Garde de langue de la dictée (1.30, {@link LangGuard}) : vrai / faux, défaut vrai. */
    static final String KEY_DICTATION_LANG_GUARD = "dictation_lang_guard";
    static final boolean DICTATION_LANG_GUARD_DEFAULT = true;
    /** Carte d'accord sur l'écran verrouillé (1.32) : vrai = texte neutre, sans détail ni boutons. Défaut faux (comportement d'avant). */
    static final String KEY_HIDE_CONFIRM_WHEN_LOCKED = "hide_confirm_when_locked";
    static final boolean HIDE_CONFIRM_WHEN_LOCKED_DEFAULT = false;
    /** Volume de la voix de Clovis (1.45, {@link VoiceStream}) : ring / notification / alarm / media, défaut ring. */
    static final String KEY_VOICE_STREAM = "voice_stream";
    static final String VOICE_STREAM_DEFAULT = VoiceStream.DEFAULT_CHOICE;
    static final java.util.List<String> VOICE_STREAM_VALUES = VoiceStream.CHOICES;
    static final String ADDRESS_MONSIEUR = "monsieur";
    static final String ADDRESS_MADAME = "madame";
    static final String ADDRESS_NONE = "aucune";
    static final String ADDRESS_FORM_DEFAULT = ADDRESS_MONSIEUR;

    /** Défauts = choix de l'auteur. */
    static final boolean QUIET_VIBRATE_DEFAULT = true;
    static final boolean ASSIST_STOPS_SPEECH_DEFAULT = true;
    static final int PER_HOUR_MIN = 1;
    static final int PER_HOUR_MAX = 20;
    static final int PER_HOUR_DEFAULT = 8;
    /** Réglages vrai / faux que {@link AppSettings#set} accepte (1.30 : liste lue par le banc, rien n'est refusé en silence). */
    static final java.util.List<String> BOOL_KEYS =
            java.util.List.of(KEY_QUIET_VIBRATE, KEY_ASSIST_STOPS_SPEECH, KEY_DICTATION_LANG_GUARD,
                    KEY_HIDE_CONFIRM_WHEN_LOCKED);

    private SettingValues() {
    }

    /** "true" / "false" exactement ; tout autre texte (dont "1", "oui", null) : null. */
    static Boolean parseBool(String value) {
        if ("true".equals(value)) {
            return Boolean.TRUE;
        }
        return "false".equals(value) ? Boolean.FALSE : null;
    }

    /** Un ou deux chiffres, de 1 à 20 ; signe, espace, décimale, texte : null. */
    static Integer parsePerHour(String value) {
        if (value == null || !value.matches("[0-9]{1,2}")) {
            return null;
        }
        int parsed = Integer.parseInt(value);
        return inPerHourRange(parsed) ? parsed : null;
    }

    /** "monsieur" / "madame" / "aucune" exactement ; autre chose (dont null) : null. */
    static String parseAddressForm(String value) {
        if (ADDRESS_MONSIEUR.equals(value) || ADDRESS_MADAME.equals(value) || ADDRESS_NONE.equals(value)) {
            return value;
        }
        return null;
    }

    /** "courte" / "normale" / "longue" exactement ; autre chose (dont null) : null. */
    static String parsePhraseEndPatience(String value) {
        PhraseEnd.Patience patience = PhraseEnd.Patience.fromSetting(value);
        return patience == null ? null : patience.setting;
    }

    /** "ring" / "notification" / "alarm" / "media" exactement ; autre chose (dont null) : null. */
    static String parseVoiceStream(String value) {
        return VoiceStream.parseChoice(value);
    }

    /** Valeur lue dans les préférences : absente ou invalide, le défaut ({@code ring}). */
    static String voiceStreamOrDefault(String stored) {
        return VoiceStream.choiceOrDefault(stored);
    }

    /**
     * Appui long (rôle d'assistant) : vrai = couper les voix et NE PAS ouvrir l'écoute ; faux = comportement d'avant
     * (ouvrir l'app et écouter). Il faut le réglage actif ET une voix de Clovis (service ou page) en train de parler.
     */
    static boolean assistSilences(boolean assistStopsSpeech, boolean anyVoiceSpeaking) {
        return assistStopsSpeech && anyVoiceSpeaking;
    }

    /**
     * Carte d'accord (1.32) : vrai = la notification montre seulement un texte neutre, sans détail ni boutons. Il faut le
     * réglage allumé ET le téléphone verrouillé ; déverrouillé, ou réglage éteint : la carte complète, comme avant.
     */
    static boolean confirmCardNeutral(boolean hideWhenLocked, boolean deviceLocked) {
        return hideWhenLocked && deviceLocked;
    }

    /** L'écran s'éteint pendant qu'une carte complète est affichée : avec le réglage allumé, elle est reposée en neutre. */
    static boolean confirmRepostNeutralOnScreenOff(boolean hideWhenLocked, boolean fullCardShown) {
        return hideWhenLocked && fullCardShown;
    }

    /**
     * Nom accepté par {@code setAppSetting("assistant_name", …)} : valide, et « Jarvis » ou le nom déjà appris et testé
     * ({@code learnedName}, null = « Jarvis »). Jamais un nom libre non testé (spec du lot 4, §1 écran 5). null sinon.
     */
    static WakeName parseAssistantName(String value, String learnedName) {
        WakeName parsed = WakeName.parse(value);
        if (parsed == null) {
            return null;
        }
        if (parsed.isDefault) {
            return parsed;
        }
        WakeName learned = WakeName.parse(learnedName);
        return learned != null && WakeName.plain(learned.display).equals(WakeName.plain(parsed.display)) ? parsed : null;
    }

    static boolean inPerHourRange(int value) {
        return value >= PER_HOUR_MIN && value <= PER_HOUR_MAX;
    }
}
