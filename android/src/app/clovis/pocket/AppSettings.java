package app.clovis.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Réglages décidés par l'app (cahier 1.15, §2.2), dans ses SharedPreferences : chaque clé a une liste fermée de valeurs
 * (ou des bornes) et un défaut, le choix de l'auteur ; une valeur absente ou invalide donne le défaut. Le service relit les
 * valeurs à chaud (rien à redémarrer). Journal {@code ClovisWake} : nom de la clé seulement, jamais la valeur reçue.
 * <p>
 * Clés : {@code wake_phrase} ({@code hey} / {@code nom}, défaut {@code hey}), {@code quiet_vibrate} (vrai / faux, défaut
 * vrai), {@code copilot_per_hour} (1 à 20, défaut 8), {@code address_form}, {@code assist_stops_speech} (vrai / faux,
 * défaut vrai : un appui long pendant que Clovis parle le fait taire), {@code phrase_end_patience} ({@code courte} /
 * {@code normale} / {@code longue}, défaut {@code normale} : silence qui clôt une phrase, 1.28), {@code dictation_lang_guard} (vrai / faux, défaut vrai : texte
 * de la dictée française de secours quand la dictée haute précision rend de l'anglais, 1.30), {@code hide_confirm_when_locked}
 * (vrai / faux, défaut faux : verrouillé, la carte d'accord ne montre qu'un texte neutre, 1.32), {@code voice_stream}
 * ({@code ring} / {@code notification} / {@code alarm} / {@code media}, défaut {@code ring} : volume sur lequel Clovis
 * parle, 1.45). Le pont JS (getAppSettings, setAppSetting) s'appuie sur cette classe ;
 * les valeurs arrivent du pont en chaînes ("hey" / "nom", "true" / "false", "1" à "20").
 */
final class AppSettings {
    static final String KEY_WAKE_PHRASE = SettingValues.KEY_WAKE_PHRASE;
    static final String KEY_QUIET_VIBRATE = SettingValues.KEY_QUIET_VIBRATE;
    static final String KEY_PER_HOUR = SettingValues.KEY_PER_HOUR;
    static final String KEY_ADDRESS_FORM = SettingValues.KEY_ADDRESS_FORM;
    static final String KEY_ASSIST_STOPS_SPEECH = SettingValues.KEY_ASSIST_STOPS_SPEECH;
    static final String KEY_ASSISTANT_NAME = SettingValues.KEY_ASSISTANT_NAME;
    static final String KEY_VOICEPRINT_NAME = SettingValues.KEY_VOICEPRINT_NAME;
    static final String KEY_PHRASE_END_PATIENCE = SettingValues.KEY_PHRASE_END_PATIENCE;
    static final String KEY_DICTATION_LANG_GUARD = SettingValues.KEY_DICTATION_LANG_GUARD;
    static final String KEY_HIDE_CONFIRM_WHEN_LOCKED = SettingValues.KEY_HIDE_CONFIRM_WHEN_LOCKED;
    static final String KEY_VOICE_STREAM = SettingValues.KEY_VOICE_STREAM;

    /** Cache du mode d'écoute du serveur (1.42) : jamais exposé à la page ni à setAppSetting. */
    private static final String KEY_LISTEN_MODE_SEEN = "listen_mode_seen";

    private static final String TAG = "ClovisWake";
    private static final String PREFS = "clovis_app_settings";

    private AppSettings() {
    }

    // ---- lecture

    /** Mode du mot d'éveil ; valeur absente ou invalide : {@link WakeDecision#DEFAULT_MODE}. */
    static WakeDecision.Mode wakeMode(Context context) {
        WakeDecision.Mode mode = WakeDecision.Mode.fromSetting(prefs(context).getString(KEY_WAKE_PHRASE, null));
        return mode != null ? mode : WakeDecision.DEFAULT_MODE;
    }

    /** Nom de l'assistant au réveil ; absent ou invalide : {@link WakeName#DEFAULT} (« Jarvis »). Relu à chaud. */
    static WakeName assistantName(Context context) {
        WakeName name;
        try {
            name = WakeName.parse(prefs(context).getString(KEY_ASSISTANT_NAME, null));
        } catch (ClassCastException e) {
            name = null;
        }
        return name != null ? name : WakeName.DEFAULT;
    }

    /** Nom pour lequel l'empreinte du mot d'éveil a été apprise ; absent : « Jarvis » (empreinte de la 1.24). */
    static WakeName voiceprintName(Context context) {
        WakeName name;
        try {
            name = WakeName.parse(prefs(context).getString(KEY_VOICEPRINT_NAME, null));
        } catch (ClassCastException e) {
            name = null;
        }
        return name != null ? name : WakeName.DEFAULT;
    }

    /** Vrai si l'empreinte enregistrée a été apprise pour le nom actuel (sinon elle ne doit pas servir à l'étage 1). */
    static boolean voiceprintMatchesName(Context context) {
        return WakeName.plain(voiceprintName(context).display).equals(WakeName.plain(assistantName(context).display));
    }

    /**
     * Forme de l'empreinte du mot d'éveil enregistrée (1.26) : {@code hey_name} (formule entière apprise), {@code name}
     * (nom seul, toutes les empreintes d'avant la 1.26), ou chaîne vide s'il n'y a pas d'empreinte lisible.
     */
    static String voiceprintForm(Context context) {
        return formOf(VoiceprintStore.load(context));
    }

    private static String formOf(VoiceprintMatcher.Voiceprint print) {
        return print == null ? "" : print.form;
    }

    /**
     * Séparation de l'empreinte du mot d'éveil contre le nom dit seul (1.26 bis) : « bonne », « moyenne », « faible »,
     * « inconnue » (aucun clip « nom seul » mesuré, ou fichier d'avant), ou chaîne vide s'il n'y a pas d'empreinte lisible.
     * Calculée au curseur de sensibilité ACTUEL : « faible » dès que le vrai seuil de l'étage 1 (relâchement et curseur
     * compris) n'est plus au-dessus du nom seul appris ; elle peut donc changer quand le curseur bouge.
     */
    static String voiceprintSeparation(Context context) {
        return separationOf(VoiceprintStore.load(context), VoiceprintStore.sensitivity(context));
    }

    /** Étiquette de séparation de cette empreinte à ce cran (pure). */
    static String separationOf(VoiceprintMatcher.Voiceprint print, int sensitivity) {
        return print == null ? "" : print.separation(sensitivity).label;
    }

    /** Consigne de l'étape « nom seul » de l'apprentissage (mode hey seulement ; vide en mode nom). */
    static String aloneCall(Context context) {
        return wakeMode(context) == WakeDecision.Mode.HEY
                ? AppLocale.t(context, R.string.enroll_alone_call, assistantName(context).display) : "";
    }

    /** Après un apprentissage réussi (auto-test passé pour un nom libre) : empreinte et nom vont ensemble. */
    static void markLearned(Context context, WakeName name) {
        WakeName safe = name == null ? WakeName.DEFAULT : name;
        prefs(context).edit().putString(KEY_VOICEPRINT_NAME, safe.display).putString(KEY_ASSISTANT_NAME, safe.display)
                .apply();
        Log.i(TAG, "réglage écrit : " + KEY_ASSISTANT_NAME + " (après apprentissage)");
    }

    /** Empreinte oubliée : le nom appris est oublié avec elle (le nom choisi reste). */
    static void forgetLearnedName(Context context) {
        prefs(context).edit().remove(KEY_VOICEPRINT_NAME).apply();
    }

    /** Vrai : le copilote se tait en silencieux et en vibreur. Valeur absente : vrai. */
    static boolean quietVibrate(Context context) {
        return prefs(context).getBoolean(KEY_QUIET_VIBRATE, SettingValues.QUIET_VIBRATE_DEFAULT);
    }

    /** Vrai : un appui long pendant que Clovis parle le fait taire sans ouvrir l'écoute. Valeur absente : vrai. Relu à chaque appui. */
    static boolean assistStopsSpeech(Context context) {
        try {
            return prefs(context).getBoolean(KEY_ASSIST_STOPS_SPEECH, SettingValues.ASSIST_STOPS_SPEECH_DEFAULT);
        } catch (ClassCastException e) {
            return SettingValues.ASSIST_STOPS_SPEECH_DEFAULT;
        }
    }

    /** Vrai : garde de langue de la dictée ({@link LangGuard}). Valeur absente : vrai. Relu à chaque dictée. */
    static boolean dictationLangGuard(Context context) {
        if (!"fr".equals(AppLocale.lang(context))) {
            return false;   // la garde bascule vers Vosk FRANÇAIS : hors français elle abîmerait la dictée (voir LangGuard)
        }
        try {
            return prefs(context).getBoolean(KEY_DICTATION_LANG_GUARD, SettingValues.DICTATION_LANG_GUARD_DEFAULT);
        } catch (ClassCastException e) {
            return SettingValues.DICTATION_LANG_GUARD_DEFAULT;
        }
    }

    /** Vrai : verrouillé, la carte d'accord ne montre qu'un texte neutre. Valeur absente : faux. Relu à chaque carte. */
    static boolean hideConfirmWhenLocked(Context context) {
        try {
            return prefs(context).getBoolean(KEY_HIDE_CONFIRM_WHEN_LOCKED, SettingValues.HIDE_CONFIRM_WHEN_LOCKED_DEFAULT);
        } catch (ClassCastException e) {
            return SettingValues.HIDE_CONFIRM_WHEN_LOCKED_DEFAULT;
        }
    }

    /** Questions spontanées par heure, au plus ; valeur absente ou hors bornes : le défaut. Relue à chaque question. */
    static int copilotPerHour(Context context) {
        int stored;
        try {
            stored = prefs(context).getInt(KEY_PER_HOUR, SettingValues.PER_HOUR_DEFAULT);
        } catch (ClassCastException e) {
            return SettingValues.PER_HOUR_DEFAULT;
        }
        return SettingValues.inPerHourRange(stored) ? stored : SettingValues.PER_HOUR_DEFAULT;
    }

    /** Forme d'adresse de la question du copilote ; absente ou invalide : {@code monsieur}. Relue à chaque question. */
    static String addressForm(Context context) {
        String parsed;
        try {
            parsed = SettingValues.parseAddressForm(prefs(context).getString(KEY_ADDRESS_FORM, null));
        } catch (ClassCastException e) {
            parsed = null;
        }
        return parsed != null ? parsed : SettingValues.ADDRESS_FORM_DEFAULT;
    }

    /** Patience de fin de phrase ; absente ou invalide : {@link PhraseEnd#DEFAULT}. Relue au début de chaque capture. */
    static PhraseEnd.Patience phraseEndPatience(Context context) {
        PhraseEnd.Patience patience;
        try {
            patience = PhraseEnd.Patience.fromSetting(prefs(context).getString(KEY_PHRASE_END_PATIENCE, null));
        } catch (ClassCastException e) {
            patience = null;
        }
        return patience != null ? patience : PhraseEnd.DEFAULT;
    }

    /**
     * Volume de la voix de Clovis ({@link VoiceStream}) : {@code ring}, {@code notification}, {@code alarm} ou
     * {@code media} ; absent ou invalide : {@code ring}. Relu avant chaque morceau de phrase et chaque bip.
     */
    static String voiceStream(Context context) {
        String stored;
        try {
            stored = prefs(context).getString(KEY_VOICE_STREAM, null);
        } catch (ClassCastException e) {
            stored = null;
        }
        return SettingValues.voiceStreamOrDefault(stored);
    }

    /** 1.48 : contrôle du locuteur actif (réglage sur « on », modèle présent, empreinte apprise). */
    static boolean speakerCheck(Context context) {
        return SpeakerSettings.enabled(context);
    }

    // ---- écriture (valeurs du pont, en chaînes)

    /** Écrit le mot d'éveil ({@code "hey"} ou {@code "nom"}) ; faux, rien d'écrit, si la valeur n'est pas dans la liste. */
    static boolean setWakePhrase(Context context, String value) {
        WakeDecision.Mode mode = WakeDecision.Mode.fromSetting(value);
        if (mode == null) {
            return refuse(KEY_WAKE_PHRASE);
        }
        prefs(context).edit().putString(KEY_WAKE_PHRASE, mode.setting).apply();
        Log.i(TAG, "réglage écrit : " + KEY_WAKE_PHRASE + " = " + mode.setting);
        return true;
    }

    /**
     * Valide et écrit {@code key} ; faux (rien d'écrit, journal sans la valeur) si la clé est inconnue ou la valeur invalide.
     * Un réglage de l'app ne peut qu'être choisi dans sa liste fermée : aucune clé du serveur n'est acceptée ici.
     */
    static boolean set(Context context, String key, String value) {
        if (KEY_WAKE_PHRASE.equals(key)) {
            return setWakePhrase(context, value);
        }
        if (KEY_ASSISTANT_NAME.equals(key)) {
            WakeName parsed = SettingValues.parseAssistantName(value, voiceprintName(context).display);
            if (parsed == null) {
                return refuse(key);
            }
            prefs(context).edit().putString(key, parsed.display).apply();
            Log.i(TAG, "réglage écrit : " + key);
            return true;
        }
        if (key != null && SettingValues.BOOL_KEYS.contains(key)) {   // List.of refuse null
            Boolean parsed = SettingValues.parseBool(value);
            if (parsed == null) {
                return refuse(key);
            }
            prefs(context).edit().putBoolean(key, parsed).apply();
            Log.i(TAG, "réglage écrit : " + key + " = " + parsed);
            return true;
        }
        if (KEY_PER_HOUR.equals(key)) {
            Integer parsed = SettingValues.parsePerHour(value);
            if (parsed == null) {
                return refuse(key);
            }
            prefs(context).edit().putInt(key, parsed).apply();
            Log.i(TAG, "réglage écrit : " + key + " = " + parsed);
            return true;
        }
        if (KEY_ADDRESS_FORM.equals(key)) {
            String parsed = SettingValues.parseAddressForm(value);
            if (parsed == null) {
                return refuse(key);
            }
            prefs(context).edit().putString(key, parsed).apply();
            Log.i(TAG, "réglage écrit : " + key + " = " + parsed);
            return true;
        }
        if (KEY_PHRASE_END_PATIENCE.equals(key)) {
            String parsed = SettingValues.parsePhraseEndPatience(value);
            if (parsed == null) {
                return refuse(key);
            }
            prefs(context).edit().putString(key, parsed).apply();
            Log.i(TAG, "réglage écrit : " + key + " = " + parsed);
            return true;
        }
        if (KEY_VOICE_STREAM.equals(key)) {
            String parsed = SettingValues.parseVoiceStream(value);
            if (parsed == null) {
                return refuse(key);
            }
            prefs(context).edit().putString(key, parsed).apply();
            Log.i(TAG, "réglage écrit : " + key + " = " + parsed);
            return true;
        }
        if (AppLocale.KEY.equals(key)) {   // contrat i18n : « auto » ou un code de langue (AppLocale)
            String parsed = AppLocale.parse(value);
            if (parsed == null) {
                return refuse(key);
            }
            prefs(context).edit().putString(key, parsed).apply();
            Log.i(TAG, "réglage écrit : " + key + " = " + parsed);
            return true;
        }
        if (SpeakerSettings.KEY.equals(key)) {   // 1.48 : vérification du locuteur (faux sans empreinte ni modèle)
            return SpeakerSettings.set(context, value);
        }
        return refuse("clé inconnue");
    }

    // ---- état pour la page

    /**
     * JSON de {@code getAppSettings()} : les trois réglages, leurs bornes ({@code schema}) et l'état de l'accès aux
     * notifications (lecture seule : L'utilisateur l'accorde lui-même dans Android).
     */
    static String toJson(Context context, boolean notificationAccess) {
        // Une seule lecture de l'empreinte par appel (forme et séparation viennent de la même).
        VoiceprintMatcher.Voiceprint print = VoiceprintStore.load(context);
        try {
            JSONObject schema = new JSONObject()
                    .put(KEY_WAKE_PHRASE, new JSONObject().put("values", new org.json.JSONArray().put("hey").put("nom")))
                    .put(KEY_ADDRESS_FORM, new JSONObject().put("values", new org.json.JSONArray()
                            .put(SettingValues.ADDRESS_MONSIEUR).put(SettingValues.ADDRESS_MADAME).put(SettingValues.ADDRESS_NONE)))
                    .put(KEY_PER_HOUR, new JSONObject().put("min", SettingValues.PER_HOUR_MIN).put("max", SettingValues.PER_HOUR_MAX))
                    .put(KEY_ASSISTANT_NAME, new JSONObject().put("min_letters", WakeName.MIN_LETTERS)
                            .put("max_letters", WakeName.MAX_LETTERS).put("max_words", WakeName.MAX_WORDS))
                    .put(KEY_PHRASE_END_PATIENCE, new JSONObject().put("values", new org.json.JSONArray()
                            .put("courte").put("normale").put("longue")))
                    .put(KEY_VOICE_STREAM, new JSONObject().put("values",
                            new org.json.JSONArray(SettingValues.VOICE_STREAM_VALUES)));
            return new JSONObject().put(KEY_WAKE_PHRASE, wakeMode(context).setting)
                    .put(KEY_QUIET_VIBRATE, quietVibrate(context)).put(KEY_PER_HOUR, copilotPerHour(context))
                    .put(KEY_ADDRESS_FORM, addressForm(context))
                    .put(KEY_ASSIST_STOPS_SPEECH, assistStopsSpeech(context))
                    .put(KEY_PHRASE_END_PATIENCE, phraseEndPatience(context).setting)
                    .put(KEY_DICTATION_LANG_GUARD, dictationLangGuard(context))
                    .put(KEY_HIDE_CONFIRM_WHEN_LOCKED, hideConfirmWhenLocked(context))
                    .put(KEY_VOICE_STREAM, voiceStream(context))
                    .put(AppLocale.KEY, AppLocale.setting(context))
                    .put(SpeakerSettings.KEY, speakerCheck(context))
                    .put(KEY_ASSISTANT_NAME, assistantName(context).display)
                    .put("wake_call", wakeMode(context).callFor(assistantName(context)))
                    .put("voiceprint_name", voiceprintName(context).display)
                    .put("voiceprint_matches_name", voiceprintMatchesName(context))
                    .put("voiceprint_form", formOf(print))
                    .put("voiceprint_separation", separationOf(print, VoiceprintStore.sensitivity(context)))
                    .put("enroll_alone_call", aloneCall(context))
                    .put("notification_access", notificationAccess).put("schema", schema).toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    /**
     * 1.42 : dernier {@code listen_mode} vu du serveur (clé privée, pas un réglage de la page). Lu AVANT
     * {@code startForeground} ; absent : chaîne vide (donc continuous au démarrage, comme la 1.41).
     */
    static String listenModeSeen(Context context) {
        try {
            String value = prefs(context).getString(KEY_LISTEN_MODE_SEEN, "");
            return value == null ? "" : value;
        } catch (ClassCastException e) {
            return "";
        }
    }

    /** Garde le dernier mode valide vu ; un mode inconnu n'écrit rien. */
    static void rememberListenMode(Context context, MicMode mode) {
        if (mode == null || mode.key().equals(listenModeSeen(context))) {
            return; // valeur inchangée : aucune écriture disque de plus à chaque lecture (continuous comme 1.41)
        }
        prefs(context).edit().putString(KEY_LISTEN_MODE_SEEN, mode.key()).apply();
    }

    private static boolean refuse(String what) {
        Log.w(TAG, "réglage refusé : " + what);
        return false;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
