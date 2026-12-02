package app.clovis.pocket;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.57 : règles PURES des signaux envoyés au serveur pour déclencher une routine (chargeur, casque ou écouteurs Bluetooth,
 * premier déverrouillage du jour). Aucun Android, aucun org.json (le banc tourne sans le vrai runtime). Contrat :
 * notes internes § 5. Jamais de nom d'appareil, jamais d'adresse : seulement le TYPE.
 */
final class RoutineSignalRules {
    /** Valeurs recopiées d'{@code AudioDeviceInfo}, comme {@link ClockPlans} recopie {@code AlarmClock}. */
    static final int TYPE_WIRED_HEADSET = 3;
    static final int TYPE_WIRED_HEADPHONES = 4;
    static final int TYPE_BLUETOOTH_A2DP = 8;
    static final int TYPE_USB_HEADSET = 22;
    static final int TYPE_BLE_HEADSET = 26;
    static final int TYPE_BLE_SPEAKER = 27;

    static final long CHARGER_STABLE_MS = 3_000L;
    static final long AUDIO_STABLE_MS = 2_000L;
    static final long UNLOCK_DELAY_MS = 2_000L;
    static final long UNLOCK_GUARD_MS = 15L * 60_000L;

    private static final String[] CALM = {"appel", "sonnerie", "ne-pas-deranger"};
    private static final String[] REASONS = {"lancee", "eteint", "debit", "calme", "aucune", "jour", "heure", "deja_fait",
            "rebond", "verrou_prive", "sortie", "occupe"};
    private static final Pattern DAY_DONE = Pattern.compile("\"jour_fait\"\\s*:\\s*(true|false)");
    private static final Pattern TAKEN = Pattern.compile("\"pris\"\\s*:\\s*(true|false)");
    private static final Pattern REASON = Pattern.compile("\"raison\"\\s*:\\s*\"([a-z_]{1,20})\"");
    private static final Pattern WORD = Pattern.compile("[a-z_]{0,24}");

    private RoutineSignalRules() {
    }

    /** « casque » (filaire, USB), « bluetooth » (A2DP, BLE), null pour tout le reste (haut-parleur, HDMI, SCO, diffusion BLE). */
    static String audioKind(int deviceType) {
        switch (deviceType) {
            case TYPE_WIRED_HEADSET:
            case TYPE_WIRED_HEADPHONES:
            case TYPE_USB_HEADSET:
                return "casque";
            case TYPE_BLUETOOTH_A2DP:
            case TYPE_BLE_HEADSET:
            case TYPE_BLE_SPEAKER:
                return "bluetooth";
            default:
                return null;
        }
    }

    /** Vrai si l'une des sorties audio actuelles est un casque ou des écouteurs (voix sans témoin possible). */
    static boolean privateOutput(int[] outputTypes) {
        if (outputTypes == null) {
            return false;
        }
        for (int type : outputTypes) {
            if (audioKind(type) != null) {
                return true;
            }
        }
        return false;
    }

    /** Un état n'est envoyé qu'une fois stable ; une alternance plus rapide n'envoie que l'état final. */
    static final class Debounce {
        private final long stableMs;
        private String pending;
        private long pendingSince;
        private String lastSent;

        Debounce(long stableMs) {
            this.stableMs = stableMs;
        }

        /** Note le nouvel état (le minuteur ne repart que si l'état change). */
        synchronized boolean offer(String key, long nowMs) {
            if (key == null || key.isEmpty()) {
                return false;
            }
            if (key.equals(pending)) {
                return false;
            }
            pending = key;
            pendingSince = nowMs;
            return true;
        }

        /** La clé stable depuis {@code stableMs} et différente du dernier envoi (puis retenue comme envoyée), sinon null. */
        synchronized String due(long nowMs) {
            if (pending == null || nowMs - pendingSince < stableMs || pending.equals(lastSent)) {
                return null;
            }
            lastSent = pending;
            return pending;
        }
    }

    /** Premier déverrouillage du jour : une fois par jour, jamais deux envois à moins de 15 minutes. */
    static final class UnlockGate {
        static final long UNLOCK_DELAY_MS = RoutineSignalRules.UNLOCK_DELAY_MS;
        private boolean pending;

        /** 1.57 (B4) : un envoi est programmé ; un second déverrouillage dans le délai n'en programme pas un deuxième. */
        synchronized boolean begin() {
            if (pending) {
                return false;
            }
            pending = true;
            return true;
        }

        /** L'envoi programmé est parti, a été abandonné ou refusé : une nouvelle programmation redevient possible. */
        synchronized void end() {
            pending = false;
        }

        /** {@code lastPostMs} négatif : aucun envoi encore. */
        boolean due(String today, String doneDay, long lastPostMs, long nowMs) {
            if (today == null || today.isEmpty() || today.equals(doneDay)) {
                return false;
            }
            return lastPostMs < 0 || nowMs - lastPostMs >= UNLOCK_GUARD_MS;
        }
    }

    /** 1.57 (M5) : attente de la routine du matin tant que le topo joue (ou est en pause) au même déverrouillage. */
    static final class UnlockDefer {
        static final long STEP_MS = 5_000L;
        static final long MAX_WAIT_MS = 10L * 60_000L;
        static final long NOW = -1L;
        static final long GIVE_UP = -2L;

        private UnlockDefer() {
        }

        /** {@link #NOW} : envoyer ; {@link #GIVE_UP} : trop long, ne rien envoyer (le jour n'est pas noté) ; sinon délai avant de revoir. */
        static long next(boolean topoBusy, long waitedMs) {
            if (!topoBusy) {
                return NOW;
            }
            return waitedMs >= MAX_WAIT_MS ? GIVE_UP : STEP_MS;
        }
    }

    /** 1.57 (M4) : le corps porte aussi le décalage horaire du téléphone, minutes entières (borne du serveur : -840 à 840). */
    static String body(String type, String etat, String genre, boolean privateOut, String calme, int offsetMin) {
        String five = body(type, etat, genre, privateOut, calme);
        int clamped = Math.max(-840, Math.min(840, offsetMin));
        return five.substring(0, five.length() - 1) + ",\"decalage_min\":" + clamped + "}";
    }

    /** JSON du contrat (§ 3) : rien d'autre que ces cinq clés, aucune chaîne libre. */
    static String body(String type, String etat, String genre, boolean privateOut, String calme) {
        return "{\"type\":\"" + word(type) + "\",\"etat\":\"" + word(etat) + "\",\"genre\":\"" + word(genre)
                + "\",\"sortie_privee\":" + privateOut + ",\"calme\":\"" + calm(calme) + "\"}";
    }

    private static String word(String value) {
        return value != null && WORD.matcher(value).matches() ? value : "";
    }

    private static String calm(String value) {
        for (String reason : CALM) {
            if (reason.equals(value)) {
                return reason;
            }
        }
        return "";
    }

    /** {@code jour_fait} de la réponse du serveur ; faux si illisible. */
    static boolean jourFait(String responseJson) {
        if (responseJson == null) {
            return false;
        }
        Matcher m = DAY_DONE.matcher(responseJson);
        return m.find() && "true".equals(m.group(1));
    }

    /** 1.61 (G2) : le service suit les événements seulement après un 202 portant {@code "pris": true}. */
    static boolean follows(int status, String responseJson) {
        if (status != 202 || responseJson == null) {
            return false;
        }
        Matcher m = TAKEN.matcher(responseJson);
        return m.find() && "true".equals(m.group(1));
    }

    /** {@code raison} de la réponse, seulement si elle est dans la liste fermée du contrat (pour le journal) ; sinon « ? ». */
    static String reason(String responseJson) {
        if (responseJson == null) {
            return "?";
        }
        Matcher m = REASON.matcher(responseJson);
        if (m.find()) {
            for (String known : REASONS) {
                if (known.equals(m.group(1))) {
                    return known;
                }
            }
        }
        return "?";
    }
}
