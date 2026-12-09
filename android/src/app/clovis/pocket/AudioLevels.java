package app.clovis.pocket;

import android.os.SystemClock;

import java.util.Locale;

/**
 * Transmet le niveau sonore à la page (window.clovisNative.onAudioLevel(niveau, source)) pour la Couronne. Seulement
 * quand la page est au premier plan ({@link WakeBus#link} non nul) ; aucun son gardé, aucun niveau écrit dans logcat.
 * N'ouvre ni ne ferme jamais le micro : on ne fait que lire un nombre déjà calculé par celui qui l'a ouvert.
 */
final class AudioLevels {
    static final String SOURCE_MIC = "mic";
    static final String SOURCE_VOICE = "voice";
    /** 2.10 : la voix du topo du matin (MP3 ou voix locale) : la page anime le lecteur du topo avec elle. */
    static final String SOURCE_TOPO = "topo";

    /** Ce que l'activité offre : un appel à la page qui n'est jamais mis en file (perdu si la page n'est pas prête). */
    interface Sink {
        void onAudioLevel(String jsArguments);
    }

    static volatile Sink sink;

    /** La voix de Clovis a envoyé un niveau non final (entre son premier envoi et son zéro final) ; heure du dernier. */
    private static volatile boolean voiceOpen;
    private static volatile boolean topoOpen;
    private static volatile long lastTopoMs;
    private static volatile long lastVoiceMs;

    private AudioLevels() {
    }

    /** Vrai si un niveau a une chance d'arriver à la page (évite tout calcul sinon). */
    static boolean pageListening() {
        return sink != null && WakeBus.link != null;
    }

    static void publish(double level, String source) {
        Sink current = sink;
        if (current == null || WakeBus.link == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (SOURCE_VOICE.equals(source)) {
            voiceOpen = true;
            lastVoiceMs = now;
        } else if (SOURCE_TOPO.equals(source)) {
            topoOpen = true;
            lastTopoMs = now;
        } else if (LevelMeter.micYieldsToVoice(voiceOpen, now - lastVoiceMs)
                || LevelMeter.micYieldsToVoice(topoOpen, now - lastTopoMs)) {
            return; // la voix parle : la page ne lit qu'elle, et la cadence commune reste à 15 par seconde
        }
        current.onAudioLevel(String.format(Locale.ROOT, "%.3f, \"%s\"", level, source));
    }

    /** Une source (micro du service, micro de la page, voix) : lissage, cadence et zéro final. Un seul fil par canal. */
    static final class Channel {
        private final String source;
        private final LevelMeter meter = new LevelMeter();

        Channel(String source) {
            this.source = source;
        }

        /** Niveau cible 0..1 déjà converti ; transmis si la cadence le permet. */
        void offer(double target, long nowMs) {
            if (!pageListening()) {
                meter.finish(); // page absente : on repartira de zéro à son retour
                return;
            }
            double out = meter.offer(target, nowMs);
            if (!Double.isNaN(out)) {
                publish(out, source);
            }
        }

        /** Un bloc lu par le micro de veille (déplacé de WakeService en 1.66) : page absente, rien n'est calculé ni envoyé. */
        void report(short[] chunk, long nowMs) {
            if (!pageListening()) {
                finish(); // page absente : rien n'est envoyé, on repartira de zéro
                return;
            }
            try {
                offer(LevelMeter.fromPeak16(LevelMeter.peakOf(chunk, chunk.length)), nowMs);
            } catch (RuntimeException e) {
                // jamais d'effet sur l'écoute ; rien n'est journalisé (pas de valeur dans logcat)
            }
        }

        /** La source s'arrête : un dernier 0 si une valeur non nulle a été envoyée. */
        void finish() {
            if (meter.finish()) {
                publish(0, source);
            }
            if (SOURCE_VOICE.equals(source)) {
                voiceOpen = false; // zéro final de la voix : le micro reprend aussitôt
            } else if (SOURCE_TOPO.equals(source)) {
                topoOpen = false;
            }
        }
    }
}
