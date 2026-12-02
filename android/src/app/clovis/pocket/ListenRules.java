package app.clovis.pocket;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Règles pures de l'écoute muette : applis d'appel choisies, proposition d'appel, tranches gardées, arrêts automatiques.
 * Aucune règle ne jette une tranche à cause de sa langue : Parakeet choisit la langue, l'analyse reçoit tout.
 * Liste d'applis immuable ; vide = vide (jamais de défaut).
 */
final class ListenRules {
    private final Set<String> apps;

    private ListenRules(Set<String> apps) {
        this.apps = apps;
    }

    static ListenRules none() {
        return new ListenRules(Collections.<String>emptySet());
    }

    /** Copie immuable ; null, vide et espaces ignorés. */
    ListenRules withApps(Collection<String> packages) {
        Set<String> copy = new LinkedHashSet<>();
        if (packages != null) {
            for (String p : packages) {
                if (p != null && !p.trim().isEmpty()) {
                    copy.add(p.trim());
                }
            }
        }
        return new ListenRules(Collections.unmodifiableSet(copy));
    }

    boolean isListed(String pkg) {
        return pkg != null && apps.contains(pkg);
    }

    /** Modes audio d'un appel : 2 ({@code MODE_IN_CALL}) et 3 ({@code MODE_IN_COMMUNICATION}). */
    static boolean isCallMode(int audioMode) {
        return audioMode == 2 || audioMode == 3;
    }

    /** Proposer « Écouter cet appel ? » : appel, appli listée au paquet sûr (pas de repli), une fois par appel. */
    boolean shouldOffer(int audioMode, String callPackage, boolean alreadyOffered) {
        return !alreadyOffered && isCallMode(audioMode) && isListed(callPackage);
    }

    /** Une tranche n'est gardée que si elle a assez de parole ; sa langue n'entre jamais en compte. */
    static boolean keepSlice(int speechMs) {
        return speechMs >= ListenTuning.MIN_SPEECH_MS;
    }

    /**
     * 1.46 : en appel, une tranche coupée par l'arrêt de l'écoute ({@code flush}) ou par un changement de sortie
     * ({@code route}) est gardée dès {@link ListenTuning#CALL_TAIL_MIN_SPEECH_MS} de parole. Toute autre coupe, et la
     * pièce : la règle de {@link #keepSlice(int)}.
     */
    static boolean keepSlice(int speechMs, boolean call, String reason) {
        boolean tail = call && (SliceCutter.REASON_FLUSH.equals(reason) || SliceCutter.REASON_ROUTE.equals(reason));
        return tail ? speechMs >= ListenTuning.CALL_TAIL_MIN_SPEECH_MS : keepSlice(speechMs);
    }

    /**
     * 1.46 : en appel, une pause ne coupe pas une tranche qui serait jetée faute de parole : la tranche continue, jusqu'à
     * la parole suivante, l'arrêt, un changement de sortie ou le plafond de durée. Elle est quand même coupée (et jetée)
     * après {@link ListenTuning#CALL_POOR_PAUSE_MS} de calme d'affilée ({@code pauseMs}) : un silence ne court plus
     * jusqu'au plafond. Dans la pièce, la pause coupe toujours.
     */
    static boolean pauseCuts(boolean call, int speechMs, int pauseMs) {
        return !call || keepSlice(speechMs) || pauseMs >= ListenTuning.CALL_POOR_PAUSE_MS;
    }

    /** Un texte transcrit part au serveur s'il n'est pas vide, quelle que soit sa langue. */
    static boolean sendable(String text) {
        return text != null && !text.trim().isEmpty();
    }

    /** Borne à 4 000 caractères sans couper une paire de substitution. */
    static String clip(String text) {
        if (text == null) {
            return "";
        }
        int max = ListenTuning.MAX_TEXT_CHARS;
        if (text.length() <= max) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max;
        return text.substring(0, end);
    }

    /**
     * Cause d'arrêt automatique, ou null. Ordre : notification invisible, batterie (&le; 15 % hors charge, -1 = inconnue),
     * chaleur (&ge; SEVERE), durée maximale, silence long. Les minutes sont celles des réglages serveur.
     */
    static ListenState.CloseReason autoClose(long elapsedMs, long silentMs, int maxMin, int silenceMin, int batteryPct,
            boolean charging, int thermalStatus, boolean notificationVisible) {
        if (!notificationVisible) {
            return ListenState.CloseReason.NOTIFICATION_HIDDEN;
        }
        if (batteryPct >= 0 && batteryPct <= ListenTuning.BATTERY_STOP_PCT && !charging) {
            return ListenState.CloseReason.BATTERY;
        }
        if (thermalStatus >= ListenTuning.THERMAL_STOP_STATUS) {
            return ListenState.CloseReason.HEAT;
        }
        if (elapsedMs >= maxMin * 60000L) {
            return ListenState.CloseReason.MAX_DURATION;
        }
        if (silentMs >= silenceMin * 60000L) {
            return ListenState.CloseReason.SILENCE;
        }
        return null;
    }
}
