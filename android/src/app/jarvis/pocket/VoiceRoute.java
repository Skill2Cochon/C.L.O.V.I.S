package app.jarvis.pocket;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.TimeZone;
import java.util.function.BooleanSupplier;

/**
 * Sur quel volume Jarvis parle, côté téléphone (1.45, plan {@code notes internes} § 3). Classe mince : elle lit
 * {@link AudioManager} et {@link NotificationManager}, met ces lectures en nombres et laisse {@link VoiceStream} décider.
 * Elle ne règle rien : aucun mode audio, aucun volume, aucune sortie, aucun focus ne sont demandés. Le flux part morceau
 * par morceau dans le Bundle de {@link VoiceLevelProbe#params(VoiceStream.Decision)} ; le multimédia n'a aucune clé.
 * <p>
 * Une instance par voix (page, service) : décision à chaque morceau, une ligne de journal {@code JarvisVoice} par phrase
 * au plus, compte du jour par raison, et sondage de la règle 7 bis (mode audio relu toutes les 500 ms, fil principal,
 * seulement pendant une phrase sur un autre flux que le multimédia). Journal : nombres et codes fermés ; types de sortie
 * seulement, jamais le nom ni l'adresse d'un périphérique.
 */
final class VoiceRoute {
    static final String TAG = "JarvisVoice";
    /** Règle 7 bis : intervalle de relecture du mode audio pendant une phrase hors multimédia. */
    static final long POLL_MS = 500L;

    /** Compte par raison, commun à la voix de la page et à celle du service (même processus). */
    private static final VoiceStream.Tally TALLY = new VoiceStream.Tally();

    /** Parties pures (banc {@code VoiceRouteCheck}) : aucune classe Android ici. */
    static final class Pure {
        private Pure() {
        }

        /**
         * Numéro de flux à poser dans le Bundle d'un morceau : 2 (sonnerie), 4 (alarmes) ou 5 (notifications), sinon
         * null. Jamais 3 : le multimédia passe par l'absence de clé, comme la 1.43.
         */
        static Integer streamKey(VoiceStream.Decision decision) {
            if (decision == null) {
                return null;
            }
            Integer type = decision.params().get(VoiceStream.PARAM_STREAM);
            boolean allowed = type != null && (type == VoiceStream.STREAM_RING || type == VoiceStream.STREAM_ALARM
                    || type == VoiceStream.STREAM_NOTIFICATION);
            return allowed ? type : null;
        }

        /** Nombre de sessions audio d'une voix : une par flux (voir {@link #sessionSlot}). */
        static final int SESSION_SLOTS = 4;

        /**
         * Case de la session audio d'un morceau, d'après sa clé de flux ({@link #streamKey}). Une session ne porte
         * jamais deux flux : le mélangeur d'Android refuse une piste quand sa session a encore une piste d'une autre
         * stratégie de routage, et la phrase serait perdue. Sans clé (multimédia) : case 0, la session de la 1.43.
         */
        static int sessionSlot(Integer streamKey) {
            if (streamKey == null) {
                return 0;
            }
            switch (streamKey) {
                case VoiceStream.STREAM_RING:
                    return 1;
                case VoiceStream.STREAM_ALARM:
                    return 2;
                case VoiceStream.STREAM_NOTIFICATION:
                    return 3;
                default:
                    return 0;
            }
        }

        /**
         * JSON du contrat de {@code JarvisNative.getVoiceVolumes()} : réglage, flux où Jarvis parlerait maintenant pour
         * répondre à une demande, raison, et les quatre curseurs. État illisible : chaîne vide (pas de ligne dans la page).
         */
        static String volumesJson(String choice, VoiceStream.State state) {
            if (state == null) {
                return "";
            }
            VoiceStream.Decision d = VoiceStream.decide(choice, state, false);
            StringBuilder out = new StringBuilder(192);
            out.append("{\"choice\":\"").append(d.choice).append("\",\"final\":\"").append(d.stream)
                    .append("\",\"reason\":\"").append(d.reason).append("\",\"levels\":{");
            level(out, VoiceStream.RING, state.ring).append(',');
            level(out, VoiceStream.NOTIFICATION, state.notification).append(',');
            level(out, VoiceStream.ALARM, state.alarm).append(',');
            level(out, VoiceStream.MEDIA, state.media).append("}}");
            return out.toString();
        }

        private static StringBuilder level(StringBuilder out, String name, VoiceStream.Level level) {
            // append(int) : chiffres latins quelle que soit la langue du téléphone
            return out.append('"').append(name).append("\":{\"now\":").append(level.now).append(",\"max\":")
                    .append(level.max).append('}');
        }
    }

    /**
     * Suivi d'une phrase (pur, banc {@code VoiceRouteCheck}) : la ligne de journal du premier morceau seulement, et le
     * flux à surveiller pour la règle 7 bis. État modifiable par nature ; une instance neuve par phrase.
     */
    static final class Phrase {
        private boolean logged;
        /** Flux hors multimédia d'un morceau de la phrase ; null : rien à surveiller. */
        private String watched;

        /** Un morceau vient d'être décidé : rend la ligne à journaliser (premier morceau), sinon null. */
        String onChunk(VoiceStream.Decision decision) {
            if (decision == null) {
                return null;
            }
            if (decision.hasStreamKey()) {
                watched = decision.stream;
            }
            if (logged) {
                return null;
            }
            logged = true;
            return decision.logLine();
        }

        /** Vrai si la phrase a un morceau sur un autre flux que le multimédia : le sondage est alors utile. */
        boolean watching() {
            return watched != null;
        }

        /** Règle 7 bis : faux quand la voix doit s'arrêter (mode audio sorti du mode normal, flux hors multimédia). */
        boolean keep(int audioMode) {
            return watched == null || VoiceStream.keep(watched, audioMode);
        }
    }

    private final Context context;
    private final BooleanSupplier speaking;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::poll;

    private volatile Phrase phrase;
    private boolean spontaneous;
    private Runnable cut;

    /** @param speaking vrai tant que la voix concernée parle (le sondage s'éteint seul sinon) */
    VoiceRoute(Context context, BooleanSupplier speaking) {
        this.context = context.getApplicationContext();
        this.speaking = speaking;
    }

    /**
     * Nouvelle phrase (fil principal).
     *
     * @param spontaneous vrai pour une phrase que Jarvis dit de lui-même (question du copilote)
     * @param cut arrêt de la voix concernée, appelé sur le fil principal si la règle 7 bis coupe la phrase
     */
    void begin(boolean spontaneous, Runnable cut) {
        main.removeCallbacks(poll);
        this.spontaneous = spontaneous;
        this.cut = cut;
        phrase = new Phrase();
    }

    /**
     * Flux du prochain morceau (fil principal) : état relu à l'instant, décision, journal (une ligne par phrase au
     * plus), sondage armé si le morceau n'est pas sur le multimédia. Ne lève jamais : tout échec rend le multimédia.
     */
    VoiceStream.Decision next() {
        VoiceStream.Decision decision = decide(context, spontaneous, true);
        Phrase current = phrase;
        if (current == null) {
            return decision;
        }
        String line = current.onChunk(decision);
        if (line != null) {
            Log.i(TAG, line);
            count(decision.reason);
        }
        if (current.watching()) {
            main.removeCallbacks(poll);
            main.postDelayed(poll, POLL_MS);
        }
        return decision;
    }

    /** Phrase coupée ou voix détruite (tout fil) : plus de sondage. */
    void end() {
        phrase = null;
        main.removeCallbacks(poll);
    }

    private void poll() {
        Phrase current = phrase;
        if (current == null || !speaking.getAsBoolean()) {
            phrase = null;
            return; // phrase finie : rien n'est relu
        }
        int mode = audioMode(context);
        if (current.keep(mode)) {
            main.postDelayed(poll, POLL_MS);
            return;
        }
        phrase = null;
        Log.i(TAG, "voix : phrase coupée, mode audio " + mode);
        Runnable stop = cut;
        if (stop != null) {
            stop.run();
        }
    }

    // ------------------------------------------------------------------ entrées sans instance

    /** Flux du bip ({@code ToneGenerator}) : le flux final de la voix, 3 pour le multimédia (la 1.43). Tout fil. */
    static int beepStream(Context context, boolean spontaneous) {
        return decide(context, spontaneous, false).streamType;
    }

    /** JSON de {@code JarvisNative.getVoiceVolumes()} ; chaîne vide si l'état est illisible. Tout fil. */
    static String volumesJson(Context context) {
        try {
            return Pure.volumesJson(AppSettings.voiceStream(context), read(context));
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Arrêt du service : écrit le compte du jour en cours, s'il y en a un. */
    static void flush() {
        String line = TALLY.flush();
        if (line != null) {
            Log.i(TAG, line);
        }
    }

    /**
     * @param mediaLevel réglage « media » seulement : vrai pour lire le curseur du multimédia (journal de la voix), faux
     *     pour ne rien lire du tout (bip). Avec ce réglage l'état du téléphone ne change rien à la décision : comme en
     *     1.43, il n'est pas lu avant le bip ni avant un morceau.
     */
    private static VoiceStream.Decision decide(Context context, boolean spontaneous, boolean mediaLevel) {
        String choice = null;
        VoiceStream.State state = null;
        try {
            choice = AppSettings.voiceStream(context);
            if (!VoiceStream.MEDIA.equals(choice)) {
                state = read(context);
            } else if (mediaLevel) {
                AudioManager audio = context.getSystemService(AudioManager.class);
                state = audio == null ? null : VoiceStream.State.mediaOnly(VoiceStream.Level.of(
                        audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "voix : état illisible (" + e.getClass().getSimpleName() + ")");
        }
        return VoiceStream.decide(choice, state, spontaneous); // état null : multimédia
    }

    private static void count(String reason) {
        long now = System.currentTimeMillis();
        String yesterday = TALLY.add(VoiceStream.localDay(now, TimeZone.getDefault().getOffset(now)), reason);
        if (yesterday != null) {
            Log.i(TAG, yesterday);
        }
    }

    // ------------------------------------------------------------------ lectures du téléphone (aucune écriture)

    /** État du téléphone en nombres ; null si le service audio manque. */
    private static VoiceStream.State read(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) {
            return null;
        }
        NotificationManager notes = context.getSystemService(NotificationManager.class);
        int filter = notes == null ? 0 : notes.getCurrentInterruptionFilter(); // 0 = inconnu : traité comme « pas tout »
        return new VoiceStream.State(audio.getMode(), audio.getRingerMode(), filter, alarmPolicy(notes, filter),
                headset(audio), level(audio, AudioManager.STREAM_RING), level(audio, AudioManager.STREAM_NOTIFICATION),
                level(audio, AudioManager.STREAM_ALARM), level(audio, AudioManager.STREAM_MUSIC));
    }

    private static VoiceStream.Level level(AudioManager audio, int stream) {
        return new VoiceStream.Level(audio.getStreamVolume(stream), audio.getStreamMaxVolume(stream),
                audio.isStreamMute(stream));
    }

    /**
     * Règle 5 bis : la politique n'est lue que sous Ne pas déranger ; lecture refusée ou en échec = inconnue. C'est la
     * politique APPLIQUÉE qui est lue (consolidée : celle du mode ou de la règle automatique en cours), pas celle par
     * défaut de l'utilisateur : un mode qui coupe les alarmes alors que le défaut les permet rendrait Jarvis muet.
     */
    private static int alarmPolicy(NotificationManager notes, int filter) {
        if (notes == null || filter == VoiceStream.FILTER_ALL) {
            return VoiceStream.ALARMS_UNKNOWN;
        }
        try {
            NotificationManager.Policy policy = notes.getConsolidatedNotificationPolicy();
            return VoiceStream.alarmPolicy(policy != null, policy == null ? 0 : policy.priorityCategories);
        } catch (RuntimeException e) {
            return VoiceStream.alarmPolicy(false, 0);
        }
    }

    /** Règle 8 : une sortie casque est reliée. Types seulement. */
    private static boolean headset(AudioManager audio) {
        AudioDeviceInfo[] outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        int[] types = new int[outputs == null ? 0 : outputs.length];
        for (int i = 0; i < types.length; i++) {
            types[i] = outputs[i].getType();
        }
        return VoiceStream.anyHeadset(types);
    }

    /** Mode audio relu par le sondage ; illisible : -1, traité comme un appel. */
    private static int audioMode(Context context) {
        try {
            AudioManager audio = context.getSystemService(AudioManager.class);
            return audio == null ? -1 : audio.getMode();
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
