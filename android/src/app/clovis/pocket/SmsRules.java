package app.clovis.pocket;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Règles pures de l'envoi de SMS par le pont (lot 3, L4), testées par SmsRulesCheck : numéro (nettoyage puis motif du
 * contrat, aucun code USSD), longueur du texte (1 à 1 600 caractères), découpage en parties (GSM 03.38 7 bits : 160
 * septets seul, 153 par partie ; sinon UCS-2 : 70 unités seul, 67 par partie, jamais de coupure dans une paire de
 * substitution ni dans une séquence d'échappement), registre « une requête ne part qu'une fois » et accusé d'envoi
 * (toutes les parties doivent être confirmées). Aucun nouvel essai automatique n'existe nulle part.
 */
final class SmsRules {
    static final Pattern NUMBER_PATTERN = Pattern.compile("\\+?[0-9]{2,20}");
    static final int TEXT_MAX_CHARS = 1600;
    static final long RECEIPT_TIMEOUT_MS = 20_000;

    static final int GSM_SINGLE_SEPTETS = 160;
    static final int GSM_PART_SEPTETS = 153;
    static final int UCS2_SINGLE_UNITS = 70;
    static final int UCS2_PART_UNITS = 67;

    /** Alphabet GSM 7 bits par défaut (sans le caractère d'échappement 0x1B). */
    private static final String GSM_BASIC = "@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?"
            + "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà";
    /** Table d'extension : chaque caractère coûte 2 septets (échappement + code). */
    private static final String GSM_EXTENSION = "\f^{}\\[~]|€";

    private SmsRules() {
    }

    /** Retire espaces (y compris insécables), points, tirets, parenthèses ; null si le reste n'est pas au motif. */
    static String cleanNumber(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ' || c == ' ' || c == ' ' || c == '.' || c == '-' || c == '(' || c == ')') {
                continue;
            }
            out.append(c);
        }
        String number = out.toString();
        return NUMBER_PATTERN.matcher(number).matches() ? number : null;
    }

    /** Texte acceptable : non vide après espaces retirés, 1 600 caractères (points de code) au plus. */
    static boolean textAllowed(String text) {
        return text != null && !text.trim().isEmpty()
                && text.codePointCount(0, text.length()) <= TEXT_MAX_CHARS;
    }

    /** Coût en septets d'un caractère GSM (1 ou 2) ; 0 s'il est hors alphabet GSM. */
    static int gsmSeptets(char c) {
        if (GSM_BASIC.indexOf(c) >= 0) {
            return 1;
        }
        return GSM_EXTENSION.indexOf(c) >= 0 ? 2 : 0;
    }

    /** Vrai si tout le texte s'écrit en alphabet GSM 7 bits. */
    static boolean isGsm(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (gsmSeptets(text.charAt(i)) == 0) {
                return false;
            }
        }
        return true;
    }

    /** Parties à envoyer, dans l'ordre ; leur concaténation redonne exactement le texte. */
    static List<String> split(String text) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        return isGsm(text) ? splitGsm(text) : splitUcs2(text);
    }

    private static List<String> splitGsm(String text) {
        int total = 0;
        for (int i = 0; i < text.length(); i++) {
            total += gsmSeptets(text.charAt(i));
        }
        if (total <= GSM_SINGLE_SEPTETS) {
            return Collections.singletonList(text);
        }
        List<String> parts = new ArrayList<>();
        int start = 0;
        int used = 0;
        for (int i = 0; i < text.length(); i++) {
            int cost = gsmSeptets(text.charAt(i));
            if (used + cost > GSM_PART_SEPTETS) {
                parts.add(text.substring(start, i));
                start = i;
                used = 0;
            }
            used += cost;
        }
        parts.add(text.substring(start));
        return Collections.unmodifiableList(parts);
    }

    private static List<String> splitUcs2(String text) {
        if (text.length() <= UCS2_SINGLE_UNITS) {
            return Collections.singletonList(text);
        }
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + UCS2_PART_UNITS, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))
                    && Character.isLowSurrogate(text.charAt(end))) {
                end--;          // ne pas couper une paire de substitution (emoji)
            }
            parts.add(text.substring(start, end));
            start = end;
        }
        return Collections.unmodifiableList(parts);
    }

    /**
     * Registre des requêtes d'envoi déjà acceptées (identifiant = X-Bridge-Nonce) : {@link #claim} est vrai une seule
     * fois par identifiant, même si l'envoi échoue ensuite. Mémoire bornée (les plus anciens sortent) : au-delà,
     * l'horloge signée (±10 s) refuse déjà toute requête rejouée.
     */
    static final class Ledger {
        private final int capacity;
        private final Set<String> seen = new HashSet<>();
        private final Deque<String> order = new ArrayDeque<>();

        Ledger(int capacity) {
            this.capacity = Math.max(1, capacity);
        }

        synchronized boolean claim(String id) {
            if (id == null || id.isEmpty() || seen.contains(id)) {
                return false;
            }
            if (order.size() >= capacity) {
                seen.remove(order.removeFirst());
            }
            seen.add(id);
            order.addLast(id);
            return true;
        }
    }

    /** Résultat d'un envoi tel que le pont le rend. */
    enum Outcome { PENDING, SENT, FAILED, PARTIAL }

    /**
     * Accusé d'envoi d'un SMS en `parts` parties : chaque partie compte une fois (doublon et indice inconnu ignorés),
     * `ok` = Activity.RESULT_OK. Pur : le code Android du résultat est passé tel quel.
     */
    static final class Receipt {
        static final int RESULT_OK = -1;       // android.app.Activity.RESULT_OK
        private final int[] results;
        private final boolean[] done;
        private int remaining;

        Receipt(int parts) {
            results = new int[Math.max(0, parts)];
            done = new boolean[results.length];
            remaining = results.length;
        }

        /** Vrai si cette partie vient d'être comptée (première fois). */
        synchronized boolean record(int part, int resultCode) {
            if (part < 0 || part >= results.length || done[part]) {
                return false;
            }
            done[part] = true;
            results[part] = resultCode;
            remaining--;
            return true;
        }

        synchronized boolean complete() {
            return remaining == 0;
        }

        synchronized Outcome outcome() {
            if (results.length == 0) {
                return Outcome.FAILED;
            }
            int ok = 0;
            int failed = 0;
            for (int i = 0; i < results.length; i++) {
                if (done[i]) {
                    if (results[i] == RESULT_OK) {
                        ok++;
                    } else {
                        failed++;
                    }
                }
            }
            if (failed == 0) {
                return remaining == 0 ? Outcome.SENT : Outcome.PENDING;
            }
            return ok > 0 ? Outcome.PARTIAL : Outcome.FAILED;
        }

        /** Premier code d'erreur reçu (pour la phrase), ou RESULT_OK s'il n'y en a pas. */
        synchronized int firstError() {
            for (int i = 0; i < results.length; i++) {
                if (done[i] && results[i] != RESULT_OK) {
                    return results[i];
                }
            }
            return RESULT_OK;
        }
    }

    /** Phrase courte pour un code d'erreur de SmsManager (RESULT_ERROR_*), sans aucun contenu. */
    static String failureText(int resultCode) {
        switch (resultCode) {
            case 2: return UiText.t("sms_radio_off", "SMS non envoyé : radio coupée (mode avion ?).");       // RESULT_ERROR_RADIO_OFF
            case 4: return UiText.t("sms_no_service", "SMS non envoyé : pas de réseau.");                     // RESULT_ERROR_NO_SERVICE
            case 3: return UiText.t("sms_null_pdu", "SMS non envoyé : message refusé par le téléphone.");   // RESULT_ERROR_NULL_PDU
            default: return UiText.t("sms_network_refused", "SMS non envoyé : refusé par le réseau.");
        }
    }

    static final String PARTIAL_TEXT = UiText.t("sms_partial", "SMS envoyé en partie seulement : rien n'est renvoyé automatiquement.");
    static final String TIMEOUT_TEXT = UiText.t("sms_timeout", "Pas d'accusé d'envoi en 20 s : le SMS est peut-être parti, rien n'est renvoyé.");
}
