package app.clovis.pocket;

/**
 * Banc d'essai PC (hors APK) de la validation des réglages de l'app (cahier 1.15 §2.2) : valeurs du pont reçues en
 * chaînes, bornes de copilot_per_hour, rien n'est accepté hors liste. usage : AppSettingsCheck
 */
public final class AppSettingsCheck {
    private static int failures;

    public static void main(String[] args) {
        bool();
        perHour();
        addressForm();
        assistStopsSpeech();
        defaults();
        phraseEndPatience();
        hideConfirmWhenLocked();
        voiceStream();
        System.out.println(failures == 0 ? "AppSettingsCheck OK" : "AppSettingsCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void bool() {
        expect("\"true\" -> vrai", Boolean.TRUE.equals(SettingValues.parseBool("true")));
        expect("\"false\" -> faux", Boolean.FALSE.equals(SettingValues.parseBool("false")));
        for (String bad : new String[] {"1", "0", "oui", "True", "TRUE", " true", "", "null"}) {
            expect("booléen refusé : « " + bad + " »", SettingValues.parseBool(bad) == null);
        }
        expect("booléen null refusé", SettingValues.parseBool(null) == null);
    }

    private static void perHour() {
        expect("1 accepté", Integer.valueOf(1).equals(SettingValues.parsePerHour("1")));
        expect("8 accepté", Integer.valueOf(8).equals(SettingValues.parsePerHour("8")));
        expect("20 accepté", Integer.valueOf(20).equals(SettingValues.parsePerHour("20")));
        for (String bad : new String[] {"0", "21", "99", "-1", "+5", "3.0", "3,5", " 5", "5 ", "abc", "", "100", "true"}) {
            expect("copilot_per_hour refusé : « " + bad + " »", SettingValues.parsePerHour(bad) == null);
        }
        expect("copilot_per_hour null refusé", SettingValues.parsePerHour(null) == null);
    }

    private static void addressForm() {
        for (String ok : new String[] {"monsieur", "madame", "aucune"}) {
            expect("address_form accepté : " + ok, ok.equals(SettingValues.parseAddressForm(ok)));
        }
        for (String bad : new String[] {"Monsieur", "MADAME", "", " madame", "aucun", "true", "1"}) {
            expect("address_form refusé : « " + bad + " »", SettingValues.parseAddressForm(bad) == null);
        }
        expect("address_form null refusé", SettingValues.parseAddressForm(null) == null);
        expect("address_form : clé et défaut monsieur", "address_form".equals(SettingValues.KEY_ADDRESS_FORM)
                && "monsieur".equals(SettingValues.ADDRESS_FORM_DEFAULT));
        expect("question monsieur", "Monsieur ? Êtes-vous présent ?".equals(PresenceGate.question("monsieur")));
        expect("question madame", "Madame ? Êtes-vous présente ?".equals(PresenceGate.question("madame")));
        expect("question aucune", "Vous êtes là ?".equals(PresenceGate.question("aucune")));
        expect("question valeur inconnue -> monsieur", PresenceGate.QUESTION.equals(PresenceGate.question("zzz"))
                && PresenceGate.QUESTION.equals(PresenceGate.question(null)));
        expect("isQuestion reconnaît les trois formes", PresenceGate.isQuestion(PresenceGate.question("monsieur"))
                && PresenceGate.isQuestion(PresenceGate.question("madame")) && PresenceGate.isQuestion(PresenceGate.question("aucune"))
                && !PresenceGate.isQuestion("Je prépare le message, un instant.") && !PresenceGate.isQuestion(null));
    }

    private static void assistStopsSpeech() {
        expect("assist_stops_speech : clé du contrat", "assist_stops_speech".equals(SettingValues.KEY_ASSIST_STOPS_SPEECH));
        expect("assist_stops_speech : défaut vrai (choix de l'auteur)", SettingValues.ASSIST_STOPS_SPEECH_DEFAULT);
        expect("appui long, réglage actif, Clovis parle -> faire taire", SettingValues.assistSilences(true, true));
        expect("appui long, réglage actif, rien ne parle -> écoute", !SettingValues.assistSilences(true, false));
        expect("appui long, réglage coupé, Clovis parle -> écoute", !SettingValues.assistSilences(false, true));
        expect("appui long, réglage coupé, rien ne parle -> écoute", !SettingValues.assistSilences(false, false));
    }

    /** 1.28 : patience de fin de phrase. */
    private static void phraseEndPatience() {
        expect("phrase_end_patience : clé du contrat", "phrase_end_patience".equals(SettingValues.KEY_PHRASE_END_PATIENCE));
        expect("phrase_end_patience : défaut normale", "normale".equals(SettingValues.PHRASE_END_PATIENCE_DEFAULT)
                && PhraseEnd.DEFAULT.setting.equals(SettingValues.PHRASE_END_PATIENCE_DEFAULT));
        for (String ok : new String[] {"courte", "normale", "longue"}) {
            expect("phrase_end_patience accepté : " + ok, ok.equals(SettingValues.parsePhraseEndPatience(ok)));
        }
        for (String bad : new String[] {"Normale", "", " normale", "rapide"}) {
            expect("phrase_end_patience refusé : « " + bad + " »", SettingValues.parsePhraseEndPatience(bad) == null);
        }
        expect("phrase_end_patience null refusé", SettingValues.parsePhraseEndPatience(null) == null);
        expect("dictation_lang_guard : clé du contrat", "dictation_lang_guard".equals(SettingValues.KEY_DICTATION_LANG_GUARD));
        expect("dictation_lang_guard : défaut vrai", SettingValues.DICTATION_LANG_GUARD_DEFAULT);
        expect("réglages vrai / faux acceptés à l'écriture (quiet_vibrate, assist_stops_speech, dictation_lang_guard, hide_confirm_when_locked)",
                SettingValues.BOOL_KEYS.equals(java.util.List.of("quiet_vibrate", "assist_stops_speech",
                        "dictation_lang_guard", "hide_confirm_when_locked")));
    }

    /** 1.32 : carte d'accord masquée sur l'écran verrouillé. */
    private static void hideConfirmWhenLocked() {
        expect("hide_confirm_when_locked : clé du contrat",
                "hide_confirm_when_locked".equals(SettingValues.KEY_HIDE_CONFIRM_WHEN_LOCKED)
                        && AppSettings.KEY_HIDE_CONFIRM_WHEN_LOCKED.equals(SettingValues.KEY_HIDE_CONFIRM_WHEN_LOCKED));
        expect("hide_confirm_when_locked : ÉTEINT par défaut (comportement d'avant)",
                !SettingValues.HIDE_CONFIRM_WHEN_LOCKED_DEFAULT);
        expect("hide_confirm_when_locked : écrit comme les autres réglages vrai / faux",
                SettingValues.BOOL_KEYS.contains(SettingValues.KEY_HIDE_CONFIRM_WHEN_LOCKED));
        expect("réglage allumé + verrouillé -> carte neutre", SettingValues.confirmCardNeutral(true, true));
        expect("réglage allumé + déverrouillé -> carte complète", !SettingValues.confirmCardNeutral(true, false));
        expect("réglage éteint + verrouillé -> carte complète (inchangé)", !SettingValues.confirmCardNeutral(false, true));
        expect("réglage éteint + déverrouillé -> carte complète", !SettingValues.confirmCardNeutral(false, false));
        expect("défaut + verrouillé -> carte complète (inchangé)", !SettingValues.confirmCardNeutral(
                SettingValues.HIDE_CONFIRM_WHEN_LOCKED_DEFAULT, true));
        expect("écran qui s'éteint : réglage allumé + carte complète affichée -> carte reposée en neutre",
                SettingValues.confirmRepostNeutralOnScreenOff(true, true));
        expect("écran qui s'éteint : carte déjà neutre -> rien à reposer",
                !SettingValues.confirmRepostNeutralOnScreenOff(true, false));
        expect("écran qui s'éteint : réglage éteint -> carte laissée telle quelle (inchangé)",
                !SettingValues.confirmRepostNeutralOnScreenOff(false, true));
    }

    /** 1.45 : volume de la voix de Clovis (réglage d'app, même chemin qu'address_form). */
    private static void voiceStream() {
        expect("voice_stream : clé du contrat", "voice_stream".equals(SettingValues.KEY_VOICE_STREAM)
                && AppSettings.KEY_VOICE_STREAM.equals(SettingValues.KEY_VOICE_STREAM));
        expect("voice_stream : défaut ring (choix « Comme la sonnerie »)", "ring".equals(SettingValues.VOICE_STREAM_DEFAULT)
                && VoiceStream.DEFAULT_CHOICE.equals(SettingValues.VOICE_STREAM_DEFAULT));
        expect("voice_stream : quatre valeurs, dans l'ordre du sélecteur", SettingValues.VOICE_STREAM_VALUES.equals(
                java.util.List.of("ring", "notification", "alarm", "media"))
                && SettingValues.VOICE_STREAM_VALUES.equals(VoiceStream.CHOICES));
        for (String ok : new String[] {"ring", "notification", "alarm", "media"}) {
            expect("voice_stream accepté : " + ok, ok.equals(SettingValues.parseVoiceStream(ok)));
        }
        for (String bad : new String[] {"Ring", "RING", "", " ring", "ring ", "music", "voice_call", "call", "sonnerie",
                "2", "true", "notifications", "alarme", "null"}) {
            expect("voice_stream refusé : « " + bad + " »", SettingValues.parseVoiceStream(bad) == null);
        }
        expect("voice_stream null refusé", SettingValues.parseVoiceStream(null) == null);
        expect("voice_stream : valeur absente ou invalide lue -> ring", "ring".equals(SettingValues.voiceStreamOrDefault(null))
                && "ring".equals(SettingValues.voiceStreamOrDefault("zzz"))
                && "ring".equals(SettingValues.voiceStreamOrDefault(""))
                && "alarm".equals(SettingValues.voiceStreamOrDefault("alarm"))
                && "media".equals(SettingValues.voiceStreamOrDefault("media")));
        expect("voice_stream : pas un réglage vrai / faux", !SettingValues.BOOL_KEYS.contains("voice_stream"));
    }

    private static void defaults() {
        expect("défauts = choix de l'auteur (8 par heure, silence en vibreur)", SettingValues.PER_HOUR_DEFAULT == 8
                && SettingValues.QUIET_VIBRATE_DEFAULT);
        expect("bornes 1 à 20", SettingValues.PER_HOUR_MIN == 1 && SettingValues.PER_HOUR_MAX == 20);
        expect("clés du cahier", "wake_phrase".equals(SettingValues.KEY_WAKE_PHRASE)
                && "quiet_vibrate".equals(SettingValues.KEY_QUIET_VIBRATE)
                && "copilot_per_hour".equals(SettingValues.KEY_PER_HOUR));
    }
}
