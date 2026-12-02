package app.jarvis.pocket;

import android.content.Context;
import android.content.res.Configuration;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Langue de l'interface Android (contrat i18n du 02/12/2026) : UN seul endroit.
 *
 * <p>Le réglage serveur {@code ui_lang} ({@code auto}, {@code en}, {@code fr}, …) arrive par la page, qui l'écrit avec
 * {@code setAppSetting("ui_lang", valeur)} ({@link AppSettings}) ; il est gardé dans les préférences de l'app.
 * {@code auto} (ou absent) : on ne force rien, Android choisit {@code values-fr} ou {@code values} selon la langue du
 * système. Sinon on rend un contexte à locale forcée ({@link #wrap}) pour que {@code getString} suive le choix.
 * La même résolution sert aux voix et à la dictée ({@link #ttsTag}, {@link #sttTag}).
 */
final class AppLocale {
    static final String KEY = "ui_lang";
    static final String AUTO = "auto";
    /** Codes acceptés (contrat) ; « auto » en plus. */
    static final List<String> LANGS = Arrays.asList("en", "fr", "es", "pt-BR", "hi", "id", "zh-CN", "ru", "de", "ja");

    private static final String PREFS = "jarvis_app_settings";   // les mêmes que AppSettings
    private static volatile Context appContext;

    private AppLocale() {
    }

    /** À poser une fois par processus (ClovisApp) : sert aux textes sans contexte sous la main. */
    static void init(Context base) {
        Context app = base.getApplicationContext();
        appContext = app != null ? app : base;
        UiText.install(AppLocale::byKey);
    }

    /** Résolution par clé pour les classes pures ({@link UiText}) : la langue choisie, sinon le repli français. */
    private static String byKey(String key, String fr) {
        Context app = appContext;
        if (app == null) {
            return fr;
        }
        Context localized = wrap(app);
        int id = localized.getResources().getIdentifier(key, "string", localized.getPackageName());
        return id == 0 ? fr : localized.getString(id);
    }

    /** « auto » ou un code de {@link #LANGS} exactement ; autre chose : null (refusé). */
    static String parse(String value) {
        if (AUTO.equals(value)) {
            return AUTO;
        }
        return value != null && LANGS.contains(value) ? value : null;
    }

    /** Réglage stocké : « auto » par défaut. */
    static String setting(Context context) {
        Context base = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        SharedPreferences prefs = base.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String parsed = parse(prefs.getString(KEY, AUTO));
        return parsed == null ? AUTO : parsed;
    }

    /** Résolution du contrat : {@code fr*} → fr ; code exact de la liste (pt* → pt-BR, zh* → zh-CN) ; sinon en. */
    static String resolve(String setting, Locale system) {
        if (setting != null && !AUTO.equals(setting) && LANGS.contains(setting)) {
            return setting;
        }
        String language = system.getLanguage();
        if ("fr".equals(language)) {
            return "fr";
        }
        if ("pt".equals(language)) {
            return "pt-BR";
        }
        if ("zh".equals(language)) {
            return "zh-CN";
        }
        if ("in".equals(language) || "id".equals(language)) {
            return "id";
        }
        return LANGS.contains(language) ? language : "en";
    }

    /** Langue résolue (« en », « fr », …) pour ce contexte. */
    static String lang(Context context) {
        return resolve(setting(context), Locale.getDefault());
    }

    static Locale locale(Context context) {
        return Locale.forLanguageTag(lang(context));
    }

    /** Contexte à locale forcée si le réglage n'est pas « auto » ; le contexte donné sinon. */
    static Context wrap(Context context) {
        String setting = setting(context);
        if (AUTO.equals(setting)) {
            return context;
        }
        Locale locale = Locale.forLanguageTag(setting);
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.setLocale(locale);
        return context.createConfigurationContext(configuration);
    }

    /** Texte de l'interface dans la langue choisie ; {@code args} comme {@code String.format}. */
    static String t(Context context, int id, Object... args) {
        Context localized = wrap(context);
        return args.length == 0 ? localized.getString(id) : localized.getString(id, args);
    }

    /** Idem sans contexte sous la main (processus pas encore initialisé : repli sur la langue du système). */
    static String t(int id, Object... args) {
        Context app = appContext;
        return app != null ? t(app, id, args) : benchText(id, args);
    }

    /**
     * Banc seulement (pas d'Android, donc pas d'init) : la table des textes français (R$string.bench) que build.sh génère dans
     * android/build/bench-r (check/gen_bench_strings.py). Sur le téléphone, le processus est toujours initialisé.
     */
    private static String benchText(int id, Object[] args) {
        try {
            String text = (String) Class.forName("app.jarvis.pocket.R$string").getMethod("bench", int.class)
                    .invoke(null, id);
            return args.length == 0 ? text : String.format(Locale.ROOT, text, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("AppLocale.init n'a pas été appelé", e);
        }
    }

    /** Contexte de l'application (init obligatoire). */
    static Context context() {
        Context app = appContext;
        if (app == null) {
            throw new IllegalStateException("AppLocale.init n'a pas été appelé");
        }
        return app;
    }

    /** Sans contexte : langue du réglage si le processus est initialisé, sinon le français d'origine. */
    static String ttsTag() {
        Context app = appContext;
        return app == null ? Config.TTS_LANGUAGE_TAG : ttsTag(app);
    }

    static String sttTag() {
        Context app = appContext;
        return app == null ? Config.STT_FALLBACK_TAG : sttTag(app);
    }

    /** Langue résolue sans contexte (« fr » tant que le processus n'est pas initialisé). */
    static String lang() {
        Context app = appContext;
        return app == null ? "fr" : lang(app);
    }

    /** Étiquette de langue de la voix de synthèse : fr-FR, en-US (en-GB si le système est britannique), sinon la locale. */
    static String ttsTag(Context context) {
        return voiceTag(lang(context), Locale.getDefault(), Config.TTS_LANGUAGE_TAG);
    }

    /** Étiquette de la dictée de repli : mêmes règles que la voix. */
    static String sttTag(Context context) {
        return voiceTag(lang(context), Locale.getDefault(), Config.STT_FALLBACK_TAG);
    }

    /** Pure (testable sans Android) : français → {@code frTag} (le choix d'avant) ; anglais → en-US ou en-GB ; autres → leur locale. */
    static String voiceTag(String lang, Locale system, String frTag) {
        switch (lang) {
            case "fr":
                return frTag;
            case "en":
                return "en".equals(system.getLanguage()) && "GB".equals(system.getCountry()) ? "en-GB" : "en-US";
            case "es":
                return "es-ES";
            case "hi":
                return "hi-IN";
            case "id":
                return "id-ID";
            case "ru":
                return "ru-RU";
            case "de":
                return "de-DE";
            case "ja":
                return "ja-JP";
            default:
                return lang;   // pt-BR, zh-CN : déjà une étiquette complète
        }
    }
}
