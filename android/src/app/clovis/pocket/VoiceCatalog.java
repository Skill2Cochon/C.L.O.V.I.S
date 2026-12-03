package app.clovis.pocket;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Moteurs et voix TTS : listes pour la page, application des réglages à un TextToSpeech. */
final class VoiceCatalog {
    private static final String FRENCH = "fr";
    private static final String FRENCH_ISO3 = "fra";

    private VoiceCatalog() {
    }

    /** Applique langue, voix, vitesse et hauteur. L'appelant garantit que le moteur est initialisé. */
    static void apply(TextToSpeech tts, VoiceSettings settings) {
        Voice chosen = findVoice(tts, settings.voice());
        if (chosen != null && isFrench(chosen)) {
            tts.setVoice(chosen);
        } else {
            tts.setLanguage(Locale.forLanguageTag(AppLocale.ttsTag()));
        }
        tts.setSpeechRate(settings.rate());
        tts.setPitch(settings.pitch());
    }

    private static Voice findVoice(TextToSpeech tts, String name) {
        if (name.isEmpty()) {
            return null;
        }
        try {
            Set<Voice> voices = tts.getVoices();
            if (voices != null) {
                for (Voice voice : voices) {
                    if (name.equals(voice.getName())) {
                        return voice;
                    }
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    static String enginesJson(Context context) {
        JSONArray array = new JSONArray();
        PackageManager pm = context.getPackageManager();
        List<ResolveInfo> services = pm.queryIntentServices(new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0);
        for (ResolveInfo info : services) {
            if (info.serviceInfo == null) {
                continue;
            }
            try {
                array.put(new JSONObject().put("id", info.serviceInfo.packageName)
                        .put("label", String.valueOf(info.loadLabel(pm))));
            } catch (JSONException e) {
                // entrée ignorée
            }
        }
        return array.toString();
    }

    /** Voix françaises du moteur, hors ligne d'abord, meilleure qualité d'abord. */
    static String voicesJson(TextToSpeech tts) {
        List<Voice> french = new ArrayList<>();
        try {
            Set<Voice> all = tts == null ? null : tts.getVoices();
            if (all != null) {
                for (Voice voice : all) {
                    if (isFrench(voice) && isInstalled(voice)) {
                        french.add(voice);
                    }
                }
            }
        } catch (RuntimeException e) {
            return "[]";
        }
        Collections.sort(french, (a, b) -> {
            int offline = Boolean.compare(a.isNetworkConnectionRequired(), b.isNetworkConnectionRequired());
            return offline != 0 ? offline : Integer.compare(b.getQuality(), a.getQuality());
        });
        JSONArray array = new JSONArray();
        for (Voice voice : french) {
            try {
                array.put(new JSONObject().put("id", voice.getName()).put("label", label(voice))
                        .put("offline", !voice.isNetworkConnectionRequired()));
            } catch (JSONException e) {
                // entrée ignorée
            }
        }
        return array.toString();
    }

    private static boolean isFrench(Voice voice) {
        Locale locale = voice.getLocale();
        if (locale == null) {
            return false;
        }
        String wanted = new Locale(AppLocale.lang().split("-")[0]).getLanguage();   // « fr » : l'ancien comportement
        String have = locale.getLanguage();
        return wanted.equals(have) || (FRENCH.equals(wanted) && FRENCH_ISO3.equals(have));
    }

    private static boolean isInstalled(Voice voice) {
        Set<String> features = voice.getFeatures();
        return features == null || !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
    }

    private static String label(Voice voice) {
        String name = voice.getName();
        int marker = name.indexOf("-x-");
        String shortName = marker >= 0 ? name.substring(marker + 3) : name;
        String network = AppLocale.t(voice.isNetworkConnectionRequired() ? R.string.voice_network_required
                : R.string.voice_offline);
        return voice.getLocale().getDisplayName(AppLocale.locale(AppLocale.context())) + " · " + qualityName(voice.getQuality())
                + " (" + network + ") · " + shortName;
    }

    private static String qualityName(int quality) {
        if (quality >= Voice.QUALITY_VERY_HIGH) {
            return AppLocale.t(R.string.voice_quality_very_high);
        }
        if (quality >= Voice.QUALITY_HIGH) {
            return AppLocale.t(R.string.voice_quality_high);
        }
        if (quality >= Voice.QUALITY_NORMAL) {
            return AppLocale.t(R.string.voice_quality_normal);
        }
        return AppLocale.t(R.string.voice_quality_low);
    }

    static String settingsJson(VoiceSettings settings) {
        try {
            return new JSONObject().put("engine", settings.engine()).put("voice", settings.voice())
                    .put("rate", settings.rate()).put("pitch", settings.pitch()).toString();
        } catch (JSONException e) {
            return "{}";
        }
    }
}
