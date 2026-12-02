package app.clovis.pocket;

import java.util.Collections;
import java.util.Map;

/**
 * Interfaces que la boucle d'écoute muette ({@link ListenLoop}) déclare et que le lot 3b branchera sur Android. Java
 * pur. Aucune ne reçoit ni ne rend de texte entendu autrement que par {@link Transcriber} et {@link Server#text}.
 */
final class ListenPorts {
    private ListenPorts() {
    }

    /** Source de blocs audio PCM 16 bits, 16 kHz mono (un bloc = {@link ListenTuning#BLOCK_SAMPLES}). */
    interface AudioSource {
        /** Remplit le bloc. Faux si le micro a été pris ou coupé (lecture impossible). */
        boolean read(short[] block);

        void close();
    }

    /** Résultat d'une transcription terminée. {@code text} n'est jamais journalisé. */
    static final class Done {
        final Slice slice;
        final String text;
        final boolean ok;

        Done(Slice slice, String text, boolean ok) {
            this.slice = slice;
            this.text = text == null ? "" : text;
            this.ok = ok;
        }
    }

    /** Transcripteur non bloquant : {@code start} lance, {@code poll} rend le résultat fini (ou null). Un seul à la fois. */
    interface Transcriber {
        void start(Slice slice);

        Done poll();

        /** Abandonne le calcul en cours et efface son audio et son résultat (fin ou perte de séance). */
        void cancel();
    }

    /** Réponse du serveur. {@code status} 0 = réseau coupé ou illisible. Le corps est une Map JSON (vide si absente). */
    static final class Reply {
        static final Reply NETWORK = new Reply(0, Collections.<String, Object>emptyMap());
        final int status;
        final Map<String, Object> body;

        Reply(int status, Map<String, Object> body) {
            this.status = status;
            this.body = body == null ? Collections.<String, Object>emptyMap() : body;
        }

        String error() {
            return ListenWire.errorOf(body);
        }
    }

    /** Client des routes {@code /api/listen/*} (bloquant : le pilote 3b l'appelle depuis son fil). */
    interface Server {
        Reply start();

        Reply text(String session, int seq, long tMs, String source, String hearing, String text);

        Reply ping(String session);

        Reply stop(String session);

        Reply abort();

        /** Un sondage du résultat, sans attente longue (wait = 0). */
        Reply result(String session);
    }

    /** État du téléphone, relu par la boucle. */
    interface Env {
        long nowMs();

        int audioMode();

        CallRoute.Output output();

        /** Micro repris par une autre appli ou rendu silencieux par le système. */
        boolean micTaken();

        /** -1 si inconnue. */
        int batteryPct();

        boolean charging();

        int thermalStatus();

        boolean notificationVisible();

        boolean parakeetReady();

        boolean serverBusy();

        boolean callPackageSafe();

        /** Un avis d'appel est présent ou une autre appli enregistre en mode communication : la pièce est fermée. */
        default boolean roomBlocked() {
            return false;
        }

        /** Le service d'accessibilité de Clovis est relié. */
        default boolean accessibilityOn() {
            return true;
        }

        int maxMin();

        int silenceMin();
    }

    /** Ce que l'utilisateur voit. Aucun texte entendu : le résumé vient du serveur, après analyse. */
    interface Notifier {
        /** Aide « Je n'entends que toi… » : une fois par appel. */
        void hint(String text);

        /** Refus d'entrée, séance perdue, analyse absente : une phrase prête à afficher. */
        void message(String text);

        /** Résultat de l'analyse et note de fin d'appel (null si aucune). */
        void result(ListenWire.ResultView result, String callNote);
    }

    /** Journal : nombres, types et causes seulement. */
    interface Log {
        void line(String line);
    }

    /** Une tranche d'audio à transcrire. {@code hearing} est null pour la pièce. */
    static final class Slice {
        final short[] pcm;
        final String label;
        final String hearing;
        final int seq;
        final long tMs;
        final int durationMs;

        Slice(short[] pcm, String label, String hearing, int seq, long tMs, int durationMs) {
            this.pcm = pcm;
            this.label = label;
            this.hearing = hearing;
            this.seq = seq;
            this.tMs = tMs;
            this.durationMs = durationMs;
        }
    }
}
