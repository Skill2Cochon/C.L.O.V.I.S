package app.clovis.pocket;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Rapport de problème : assemblage pur (jamais d'import android.*). Il ne contient que la marque, le modèle, les versions et
 * des piles d'appels. Rien n'est envoyé par l'application : l'utilisateur lit, corrige, puis publie lui-même sur GitHub.
 */
final class BugReport {
    /** Au-delà, le navigateur ou GitHub refuse l'adresse : le rapport complet passe par le presse-papiers. */
    static final int MAX_URL = 6000;
    static final String TRUNCATED = UiText.t("bug_truncated", "\n\n(Rapport coupé : colle ici la suite, elle est dans ton presse-papiers.)");

    private BugReport() {
    }

    /** Faits techniques du téléphone ; tout champ absent devient « ? ». */
    static final class Facts {
        String app;
        String android;
        String brand;
        String model;
        String abi;
        String server;
        String exits;
        String crash;
        String serverErrors;
    }

    static String text(Facts facts) {
        StringBuilder out = new StringBuilder();
        out.append(UiText.t("bug_what_happened", "## Ce qui s'est passé\n\n(Écris ici ce que tu faisais. Ne mets ni nom, ni numéro, ni message privé.)\n\n"));
        out.append(UiText.t("bug_phone_heading", "## Téléphone\n\n"));
        row(out, "Application", facts.app);
        row(out, "Android", facts.android);
        row(out, UiText.t("access_phone", "Téléphone"), word(facts.brand) + " " + word(facts.model));
        row(out, "Processeur", facts.abi);
        row(out, "Serveur", facts.server);
        block(out, UiText.t("bug_recent_exits", "Arrêts récents"), facts.exits);
        block(out, UiText.t("bug_last_crash", "Dernier plantage de l'application"), facts.crash);
        block(out, "Erreurs du serveur", facts.serverErrors);
        return out.toString();
    }

    private static void row(StringBuilder out, String name, String value) {
        out.append("- ").append(name).append(" : ").append(word(value)).append('\n');
    }

    private static void block(StringBuilder out, String name, String value) {
        if (value != null && !value.trim().isEmpty()) {
            out.append("\n## ").append(name).append("\n\n```\n").append(value.trim().replace("```", "'''")).append("\n```\n");
        }
    }

    private static String word(String value) {
        return value == null || value.trim().isEmpty() ? "?" : value.trim().replaceAll("[\\r\\n`]", " ");
    }

    /** Adresse de création d'un ticket, toujours sous {@link #MAX_URL} : le corps est coupé si besoin. */
    static String issueUrl(String base, String body) {
        String head = base + "?labels=bug&title=" + encode(UiText.t("bug_issue_title", "Problème sur mon téléphone")) + "&body=";
        String full = head + encode(body);
        if (full.length() <= MAX_URL) {
            return full;
        }
        int low = 0;
        int high = body.length();
        while (low < high) {
            int middle = (low + high + 1) / 2;
            if ((head + encode(cut(body, middle) + TRUNCATED)).length() <= MAX_URL) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return head + encode(cut(body, low) + TRUNCATED);
    }

    static boolean isCut(String base, String body) {
        return issueUrl(base, body).contains(encode(TRUNCATED));
    }

    private static String cut(String body, int length) {
        int end = length > 0 && length < body.length() && Character.isHighSurrogate(body.charAt(length - 1)) ? length - 1 : length;
        return body.substring(0, end);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
