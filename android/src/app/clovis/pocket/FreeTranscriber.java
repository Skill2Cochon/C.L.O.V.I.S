package app.clovis.pocket;

import java.io.IOException;

/**
 * Moteur de dictée libre d'une commande : {@code start()}, {@code feed(bloc)} pour chaque bloc d'audio (16 kHz mono),
 * puis {@code finish()} pour le texte. Deux implémentations : Vosk (en flux) et Parakeet (une passe à la fin).
 * Non thread-safe : utilisé par le seul fil audio.
 */
interface FreeTranscriber {
    /** Commence une nouvelle dictée (efface la précédente). */
    void start() throws IOException;

    /** Envoie un bloc d'audio PCM 16 bits. */
    void feed(short[] chunk);

    /** Texte final ; chaîne vide si rien n'a été reconnu. Libère l'état de la dictée. */
    String finish();

    /** Abandonne la dictée en cours sans calcul final. */
    void abort();

    /** Nom du moteur pour le journal ({@code vosk} ou {@code parakeet}). */
    String engineName();

    /** Calcul final détaché de la dictée : s'exécute hors du fil audio, sur un seul fil à la fois. */
    interface Decoding {
        /** Texte final ; lève {@link ParakeetTranscriber.DecodeFailedException} si le moteur échoue. */
        String run();
    }

    /**
     * Pour un moteur dont le calcul final est long : copie l'audio, remet la dictée à zéro et rend le calcul à exécuter
     * hors du fil audio. Null si {@link #finish()} est déjà rapide (Vosk).
     */
    default Decoding detach() {
        return null;
    }

    /** Vrai si un texte de secours (Vosk en parallèle) doit être gardé pendant la capture. */
    default boolean needsBackup() {
        return false;
    }

    /**
     * Texte vu jusqu'ici, partiel compris (1.28, décision de fin de phrase) ; null si le moteur ne sait pas le dire
     * (Parakeet). Jamais journalisé.
     */
    default String tailText() {
        return null;
    }

    /** Durée d'audio maximale que le moteur garde en entier, en ms. */
    default long maxAudioMs() {
        return Long.MAX_VALUE;
    }
}
