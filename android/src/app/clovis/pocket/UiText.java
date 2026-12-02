package app.clovis.pocket;

import java.util.Locale;

/**
 * Textes de l'interface pour les classes pures (aucune dépendance Android, compilables et testées sans Android).
 *
 * <p>Un texte = une clé de {@code res/values/strings.xml} (anglais) et {@code res/values-fr/strings.xml} (français), plus
 * son texte français d'origine passé en repli. Sur le téléphone, {@link AppLocale} branche la résolution par la langue
 * choisie ({@link #install}) ; sans elle (bancs, tests Python), le texte français est rendu tel quel, comme avant. Le
 * garde-fou de build.sh (check/check_strings.py) vérifie que chaque clé existe dans les deux fichiers et que le repli
 * est identique au texte de {@code values-fr}.
 */
final class UiText {
    /** Résolution par clé, posée par AppLocale au démarrage du processus. */
    interface Resolver {
        /** Texte de {@code key} dans la langue choisie, {@code fr} si la clé est inconnue. Pas de formatage ici. */
        String text(String key, String fr);
    }

    private static volatile Resolver resolver;

    private UiText() {
    }

    static void install(Resolver value) {
        resolver = value;
    }

    /** Texte de la clé ; {@code args} comme {@code String.format} (modèles « %1$s »), sans arguments : texte brut. */
    static String t(String key, String fr, Object... args) {
        Resolver current = resolver;
        String text = current == null ? fr : current.text(key, fr);
        return args.length == 0 ? text : String.format(Locale.ROOT, text, args);
    }
}
