package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Sur quel volume Clovis parle (1.45, plan {@code notes internes} § 2 à 4). Pur : des nombres en entrée, une
 * décision en sortie, aucune dépendance Android (les constantes d'Android sont recopiées et vérifiées par le banc).
 * Une seule décision pour la voix de la page, la voix du service et le bip : {@link #decide}. Le multimédia n'est
 * jamais demandé au moteur : il passe par l'ABSENCE de clé de flux, exactement comme la 1.43.
 * <p>
 * Ordre des replis vers le multimédia (le premier vrai donne la raison) : appel ou sonnerie entrante, casque,
 * puis silencieux / vibreur et Ne pas déranger (sonnerie, notifications) ou Ne pas déranger sans alarmes (alarmes),
 * enfin curseur choisi à zéro ou coupé. Jamais plus muet que la 1.43 : tout doute rend le multimédia.
 * Journal : nombres et codes fermés seulement ; une valeur de réglage inconnue n'y est jamais recopiée.
 */
final class VoiceStream {
    // ---- réglage voice_stream
    static final String RING = "ring";
    static final String NOTIFICATION = "notification";
    static final String ALARM = "alarm";
    static final String MEDIA = "media";
    static final String DEFAULT_CHOICE = RING;
    /** Les quatre valeurs du réglage, dans l'ordre du sélecteur. */
    static final List<String> CHOICES = List.of(RING, NOTIFICATION, ALARM, MEDIA);

    // ---- raisons (liste fermée du plan, règle 2)
    static final String REASON_CHOICE = "choix";
    static final String REASON_SILENT = "silencieux";
    static final String REASON_VIBRATE = "vibreur";
    static final String REASON_DND = "npd";
    static final String REASON_DND_ALARM = "npd_alarme";
    static final String REASON_CALL = "appel";
    static final String REASON_HEADSET = "casque";
    static final String REASON_ZERO = "zero";
    static final String REASON_MEDIA = "media";
    static final List<String> REASONS = List.of(REASON_CHOICE, REASON_SILENT, REASON_VIBRATE, REASON_DND,
            REASON_DND_ALARM, REASON_CALL, REASON_HEADSET, REASON_ZERO, REASON_MEDIA);

    // ---- constantes d'Android recopiées
    /** {@code AudioManager.STREAM_RING}, {@code STREAM_MUSIC}, {@code STREAM_ALARM}, {@code STREAM_NOTIFICATION}. */
    static final int STREAM_RING = 2;
    static final int STREAM_MUSIC = 3;
    static final int STREAM_ALARM = 4;
    static final int STREAM_NOTIFICATION = 5;
    /** {@code TextToSpeech.Engine.KEY_PARAM_STREAM} : la seule clé que {@link Decision#params} peut rendre. */
    static final String PARAM_STREAM = "streamType";
    /** {@code AudioManager.MODE_NORMAL} ; toute autre valeur : appel ou sonnerie entrante. */
    static final int MODE_NORMAL = 0;
    /** {@code AudioManager.RINGER_MODE_SILENT}, {@code RINGER_MODE_VIBRATE}, {@code RINGER_MODE_NORMAL}. */
    static final int RINGER_SILENT = 0;
    static final int RINGER_VIBRATE = 1;
    static final int RINGER_NORMAL = 2;
    /** {@code NotificationManager.INTERRUPTION_FILTER_ALL}, {@code _PRIORITY}, {@code _NONE}, {@code _ALARMS}. */
    static final int FILTER_ALL = 1;
    static final int FILTER_PRIORITY = 2;
    static final int FILTER_NONE = 3;
    static final int FILTER_ALARMS = 4;
    /** {@code NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS}. */
    static final int PRIORITY_CATEGORY_ALARMS = 32;

    /** Politique Ne pas déranger pour les alarmes : illisible, lue sans le bit, lue avec le bit. */
    static final int ALARMS_UNKNOWN = -1;
    static final int ALARMS_BLOCKED = 0;
    static final int ALARMS_ALLOWED = 1;

    /** Début fixe de la lecture d'une notification par la page (vérifié contre la page par pytest). */
    static final String PAGE_NOTIFICATION_PREFIX = "Notification. ";

    /** Les mêmes raisons, par ordre alphabétique : ordre de la ligne du jour. */
    private static final List<String> SORTED_REASONS = sorted(REASONS);
    private static final int MODE_UNREADABLE = -1;
    private static final long DAY_MS = 86_400_000L;
    /** Sorties « casque » (règle 8), {@code AudioDeviceInfo.TYPE_*} : filaire 3 et 4, USB 11, 12 et 22, Bluetooth 7 et 8, BLE 26, 27 et 30, aide auditive 23. */
    private static final int[] HEADSET_TYPES = {3, 4, 7, 8, 11, 12, 22, 23, 26, 27, 30};

    private VoiceStream() {
    }

    private static List<String> sorted(List<String> values) {
        List<String> copy = new ArrayList<>(values);
        Collections.sort(copy);
        return Collections.unmodifiableList(copy);
    }

    /** Niveau d'un curseur. Immuable ; nombres bornés à 0 (une lecture en échec compte comme zéro). */
    static final class Level {
        final int now;
        final int max;
        final boolean muted;

        Level(int now, int max, boolean muted) {
            this.now = Math.max(0, now);
            this.max = Math.max(0, max);
            this.muted = muted;
        }

        static Level of(int now, int max) {
            return new Level(now, max, false);
        }

        /** Vrai si Clovis s'entendrait sur ce curseur : au-dessus de zéro et pas coupé. */
        boolean audible() {
            return now > 0 && !muted;
        }
    }

    /** État du téléphone lu juste avant un morceau de phrase. Immuable (les {@code with…} rendent une copie). */
    static final class State {
        /** {@code AudioManager.getMode()}. */
        final int audioMode;
        /** {@code AudioManager.getRingerMode()}. */
        final int ringerMode;
        /** {@code NotificationManager.getCurrentInterruptionFilter()}. */
        final int interruptionFilter;
        /** {@link #ALARMS_ALLOWED}, {@link #ALARMS_BLOCKED} ou {@link #ALARMS_UNKNOWN} (voir {@link #alarmPolicy}). */
        final int alarmPolicy;
        /** Une sortie casque est reliée (voir {@link #anyHeadset}). */
        final boolean headset;
        final Level ring;
        final Level notification;
        final Level alarm;
        final Level media;

        State(int audioMode, int ringerMode, int interruptionFilter, int alarmPolicy, boolean headset,
              Level ring, Level notification, Level alarm, Level media) {
            this.audioMode = audioMode;
            this.ringerMode = ringerMode;
            this.interruptionFilter = interruptionFilter;
            this.alarmPolicy = alarmPolicy;
            this.headset = headset;
            this.ring = orZero(ring);
            this.notification = orZero(notification);
            this.alarm = orZero(alarm);
            this.media = orZero(media);
        }

        /**
         * État partiel pour le réglage {@code media} (la 1.43 : rien d'autre n'est lu sur le téléphone) : le seul curseur
         * du multimédia, pour le journal. Tout le reste est marqué illisible : avec un autre choix, cet état rend
         * toujours le multimédia, jamais une clé de flux.
         */
        static State mediaOnly(Level media) {
            return new State(MODE_UNREADABLE, RINGER_SILENT, 0, ALARMS_UNKNOWN, false, null, null, null, media);
        }

        /** Niveau du curseur de ce flux ({@code ring}, {@code notification}, {@code alarm}) ; autre nom : le multimédia. */
        Level level(String stream) {
            if (RING.equals(stream)) {
                return ring;
            }
            if (NOTIFICATION.equals(stream)) {
                return notification;
            }
            return ALARM.equals(stream) ? alarm : media;
        }

        State withAudioMode(int value) {
            return new State(value, ringerMode, interruptionFilter, alarmPolicy, headset, ring, notification, alarm, media);
        }

        State withRingerMode(int value) {
            return new State(audioMode, value, interruptionFilter, alarmPolicy, headset, ring, notification, alarm, media);
        }

        State withInterruptionFilter(int value) {
            return new State(audioMode, ringerMode, value, alarmPolicy, headset, ring, notification, alarm, media);
        }

        State withAlarmPolicy(int value) {
            return new State(audioMode, ringerMode, interruptionFilter, value, headset, ring, notification, alarm, media);
        }

        State withHeadset(boolean value) {
            return new State(audioMode, ringerMode, interruptionFilter, alarmPolicy, value, ring, notification, alarm, media);
        }

        /** Copie avec ce curseur changé ; nom inconnu : le multimédia. */
        State withLevel(String stream, Level level) {
            return new State(audioMode, ringerMode, interruptionFilter, alarmPolicy, headset,
                    RING.equals(stream) ? level : ring, NOTIFICATION.equals(stream) ? level : notification,
                    ALARM.equals(stream) ? level : alarm,
                    RING.equals(stream) || NOTIFICATION.equals(stream) || ALARM.equals(stream) ? media : level);
        }

        private static Level orZero(Level level) {
            return level == null ? Level.of(0, 0) : level;
        }
    }

    /** Décision pour un morceau de phrase ou un bip. Immuable. */
    static final class Decision {
        /** Le réglage, ramené à l'une des quatre valeurs ({@code ring} si inconnu). */
        final String choice;
        /** Flux où Clovis parle : {@code ring}, {@code notification}, {@code alarm} ou {@code media}. */
        final String stream;
        /** Une des {@link #REASONS}. */
        final String reason;
        /** Numéro Android du flux final : 2, 5, 4, ou 3 pour le multimédia (journal et bip ; jamais mis dans une clé). */
        final int streamType;
        /** Niveau et maximum du curseur du flux final. */
        final int level;
        final int max;

        Decision(String choice, String stream, String reason, int streamType, int level, int max) {
            this.choice = choice;
            this.stream = stream;
            this.reason = reason;
            this.streamType = streamType;
            this.level = level;
            this.max = max;
        }

        /** Faux pour le multimédia : aucune clé de flux ne doit alors entrer dans le Bundle du morceau. */
        boolean hasStreamKey() {
            return !MEDIA.equals(stream);
        }

        /**
         * Paramètres de flux du morceau, à recopier tels quels dans son Bundle : {@code streamType} = 2, 4 ou 5, ou
         * RIEN pour le multimédia. Non modifiable ; calculé à chaque appel, rien n'est gardé d'un morceau à l'autre.
         */
        Map<String, Integer> params() {
            return hasStreamKey() ? Collections.singletonMap(PARAM_STREAM, streamType) : Collections.emptyMap();
        }

        /** « voix : choix ring, flux 2, raison choix, niveau 5 sur 7 » : codes fermés et nombres entiers seulement. */
        String logLine() {
            return String.format(Locale.ROOT, "voix : choix %s, flux %d, raison %s, niveau %d sur %d",
                    choice, streamType, reason, level, max);
        }
    }

    // ------------------------------------------------------------------ réglage

    /** Une des quatre valeurs, exactement ; autre chose (dont null) : null. */
    static String parseChoice(String value) {
        return value != null && CHOICES.contains(value) ? value : null;
    }

    /**
     * Vrai si ce texte, donné à lire par la page, est une lecture que personne n'a demandée : la notification lue à voix
     * haute ({@code index.html} : « Notification. titre. texte »). Comme la question du copilote, elle n'utilise jamais le
     * flux des alarmes. Seul le début fixe est regardé ; le texte n'est ni gardé ni journalisé.
     */
    static boolean pageSpontaneous(String text) {
        return text != null && text.startsWith(PAGE_NOTIFICATION_PREFIX);
    }

    /** Valeur inconnue ou absente : {@code ring} (règle 1). */
    static String choiceOrDefault(String value) {
        String parsed = parseChoice(value);
        return parsed != null ? parsed : DEFAULT_CHOICE;
    }

    // ------------------------------------------------------------------ décision

    /**
     * Flux final et raison pour un morceau de phrase ou un bip (règles 2 et 4 à 8).
     *
     * @param choice réglage {@code voice_stream} (inconnu ou null : {@code ring})
     * @param state état lu à l'instant ; null (illisible) : multimédia, raison {@code zero}
     * @param spontaneous vrai pour une phrase que Clovis dit de lui-même (question du copilote) : elle n'utilise jamais
     *     le flux des alarmes et prend alors les règles de {@code ring}
     */
    static Decision decide(String choice, State state, boolean spontaneous) {
        String chosen = choiceOrDefault(choice);
        if (MEDIA.equals(chosen)) {
            return media(chosen, REASON_MEDIA, state);
        }
        if (state == null) {
            return media(chosen, REASON_ZERO, null);
        }
        String wanted = spontaneous && ALARM.equals(chosen) ? RING : chosen;
        String fallback = fallbackReason(wanted, state);
        if (fallback != null) {
            return media(chosen, fallback, state);
        }
        Level level = state.level(wanted);
        return new Decision(chosen, wanted, REASON_CHOICE, streamTypeOf(wanted), level.now, level.max);
    }

    /** Flux du bip ({@code ToneGenerator}) : toujours le flux final de la voix, 3 pour le multimédia (la 1.43). */
    static int beepStream(String choice, State state, boolean spontaneous) {
        return decide(choice, state, spontaneous).streamType;
    }

    /**
     * Règle 7 bis : pendant une phrase, vrai tant que la voix peut continuer sur ce flux final. Le multimédia n'est
     * jamais coupé (la 1.43) ; un autre flux s'arrête dès que le mode audio quitte le mode normal. État illisible :
     * comme un mode d'appel.
     */
    static boolean keep(String stream, State state) {
        return keep(stream, state == null ? MODE_UNREADABLE : state.audioMode);
    }

    /** Idem, avec le seul mode audio relu ({@code AudioManager.getMode()}). */
    static boolean keep(String stream, int audioMode) {
        return MEDIA.equals(stream) || audioMode == MODE_NORMAL;
    }

    /** Cause du repli vers le multimédia pour ce flux voulu (jamais {@code media}), ou null s'il peut servir. */
    private static String fallbackReason(String wanted, State state) {
        if (state.audioMode != MODE_NORMAL) {
            return REASON_CALL;
        }
        if (state.headset) {
            return REASON_HEADSET;
        }
        if (ALARM.equals(wanted)) {
            if (!alarmsPass(state)) {
                return REASON_DND_ALARM;
            }
        } else {
            if (state.ringerMode != RINGER_NORMAL) {
                return state.ringerMode == RINGER_VIBRATE ? REASON_VIBRATE : REASON_SILENT;
            }
            if (state.interruptionFilter != FILTER_ALL) {
                return REASON_DND;
            }
        }
        return state.level(wanted).audible() ? null : REASON_ZERO;
    }

    /** Règle 5 bis : filtre « tout », ou filtre priorité / alarmes seulement AVEC le bit des alarmes lu. Sinon non. */
    private static boolean alarmsPass(State state) {
        if (state.interruptionFilter == FILTER_ALL) {
            return true;
        }
        boolean readable = state.interruptionFilter == FILTER_PRIORITY || state.interruptionFilter == FILTER_ALARMS;
        return readable && state.alarmPolicy == ALARMS_ALLOWED;
    }

    private static Decision media(String chosen, String reason, State state) {
        Level level = state == null ? Level.of(0, 0) : state.media;
        return new Decision(chosen, MEDIA, reason, STREAM_MUSIC, level.now, level.max);
    }

    private static int streamTypeOf(String stream) {
        if (RING.equals(stream)) {
            return STREAM_RING;
        }
        if (NOTIFICATION.equals(stream)) {
            return STREAM_NOTIFICATION;
        }
        return ALARM.equals(stream) ? STREAM_ALARM : STREAM_MUSIC;
    }

    // ------------------------------------------------------------------ lectures du téléphone, mises en nombres

    /**
     * Politique des alarmes sous Ne pas déranger : {@code readOk} faux (exception, lecture refusée) rend
     * {@link #ALARMS_UNKNOWN} ; sinon le bit {@link #PRIORITY_CATEGORY_ALARMS} de {@code priorityCategories} décide.
     */
    static int alarmPolicy(boolean readOk, int priorityCategories) {
        if (!readOk) {
            return ALARMS_UNKNOWN;
        }
        return (priorityCategories & PRIORITY_CATEGORY_ALARMS) != 0 ? ALARMS_ALLOWED : ALARMS_BLOCKED;
    }

    /** Vrai si ce type de sortie ({@code AudioDeviceInfo.getType()}) est un casque au sens de la règle 8. */
    static boolean headsetType(int type) {
        for (int known : HEADSET_TYPES) {
            if (known == type) {
                return true;
            }
        }
        return false;
    }

    /** Vrai si l'une des sorties reliées est un casque. Types seulement : jamais de nom ni d'adresse de périphérique. */
    static boolean anyHeadset(int[] types) {
        if (types == null) {
            return false;
        }
        for (int type : types) {
            if (headsetType(type)) {
                return true;
            }
        }
        return false;
    }

    /** Numéro du jour local pour {@link Tally#add} : millisecondes depuis 1970 plus le décalage du fuseau. */
    static long localDay(long nowMs, int zoneOffsetMs) {
        return Math.floorDiv(nowMs + zoneOffsetMs, DAY_MS);
    }

    // ------------------------------------------------------------------ compte par raison

    /**
     * Compte des décisions par raison (règle 11), écrit une fois par jour et à l'arrêt du service. {@code choix} et
     * {@code media} ne sont pas des replis : ils donnent le total, pour dire si les replis sont la règle.
     * État modifiable par nature (un compteur) ; méthodes synchronisées : la page, le service et le bip y écrivent.
     */
    static final class Tally {
        private final Map<String, Integer> counts = new TreeMap<>();
        private long day;
        private boolean started;

        /**
         * Compte une décision de ce jour ({@link #localDay}). Si le jour a changé et que la veille avait un compte,
         * rend la ligne de la veille (à écrire une fois) et repart de zéro ; sinon null. Raison hors liste : ignorée.
         */
        synchronized String add(long dayNumber, String reason) {
            String previous = null;
            if (started && dayNumber != day) {
                previous = flush();
            }
            day = dayNumber;
            started = true;
            if (reason != null && REASONS.contains(reason)) {
                counts.merge(reason, 1, Integer::sum);
            }
            return previous;
        }

        synchronized int count(String reason) {
            Integer value = reason == null ? null : counts.get(reason);
            return value == null ? 0 : value;
        }

        /** Arrêt du service : la ligne en cours, puis compte remis à zéro ; null s'il n'y a rien à écrire. */
        synchronized String flush() {
            if (counts.isEmpty()) {
                return null;
            }
            String line = line();
            counts.clear();
            return line;
        }

        /** « voix : replis du jour appel 0, casque 3, … » : les neuf raisons, par ordre alphabétique. */
        synchronized String line() {
            StringBuilder out = new StringBuilder("voix : replis du jour");
            String separator = " ";
            for (String reason : SORTED_REASONS) {
                out.append(separator).append(reason).append(' ').append(count(reason));   // append(int) : chiffres latins
                separator = ", ";
            }
            return out.toString();
        }
    }
}
