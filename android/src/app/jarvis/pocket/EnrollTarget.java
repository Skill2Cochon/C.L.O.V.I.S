package app.jarvis.pocket;

/** Mot à apprendre par l'apprentissage de voix : « Jarvis » (mot d'éveil) ou « parle » (porte vocale du copilote). */
enum EnrollTarget {
    WAKE("voiceprint.json", "Jarvis"),
    PRESENCE("voiceprint-parle.json", "parle");

    /** Nom du fichier privé de l'empreinte (embeddings seulement, jamais d'audio). */
    final String file;
    /** Mot prononcé pendant la séance. */
    final String word;

    EnrollTarget(String file, String word) {
        this.file = file;
        this.word = word;
    }

    /** {@code "presence"} donne PRESENCE ; tout le reste (null compris) donne WAKE. */
    static EnrollTarget from(String id) {
        return "presence".equals(id) ? PRESENCE : WAKE;
    }
}
