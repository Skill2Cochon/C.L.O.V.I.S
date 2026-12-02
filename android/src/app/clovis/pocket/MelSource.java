package app.clovis.pocket;

/**
 * Source de trames mel du détecteur. Convention UNIQUE : les trames sont rendues en dB BRUTS (une ligne de 32 bandes par
 * trame) ; la mise à l'échelle x/10+2 reste au détecteur. Entrée : échantillons à l'échelle int16 (non normalisés),
 * 512 au moins. Une instance n'est pas thread-safe. Java pur.
 */
interface MelSource extends AutoCloseable {
    /** Trames en dB bruts pour tous les échantillons de {@code input} (jamais modifié). */
    float[][] frames(float[] input) throws Exception;

    /** Libère les ressources natives éventuelles (sans effet la deuxième fois). */
    @Override
    void close();
}
