package app.jarvis.pocket;

import java.lang.reflect.Field;

/**
 * Référence EXACTE du spectre mel (banc seulement, hors APK, java pur) : DFT naïve de 512 points en double, sans FFT,
 * pour départager l'ancien modèle et {@link MelSpectrum} sur les cellules très profondes. Même définition que
 * MelSpectrum (trame de 512 au pas de 160, Hann périodique de 400 au décalage 56, puissance |X|², 10·log10 avec
 * plancher 1e-10, coupure à 80 dB sous le maximum de toute la sortie) et MÊME banc de filtres mel : les poids sont lus
 * par réflexion dans l'instance de MelSpectrum, rien n'est recalculé ici.
 *
 * <p>Précision : les facteurs e^(-2πi·m/512) viennent d'une table sur l'indice réduit m mod 512 (jamais d'angle
 * grandissant) ; l'erreur d'arrondi double de chaque bin est estimée (non mesurée) à 1e-10 en amplitude absolue pour un
 * sinus de 30000, contre 0,1 à 1 pour les bins les plus profonds (≈ 140 dB sous la trame), soit environ 1e-8 dB, très
 * loin sous la borne de 1e-4 du banc. Aucune FFT, aucun float intermédiaire : l'entrée (des entiers int16) est exacte en double.
 */
final class MelExactReference {
    /** Sortie : dB bruts (non arrondis en float) et niveau total de chaque trame (Parseval : 512 · Σ (fenêtre · x)²). */
    record Frames(double[][] db, double[] frameDb) {
    }

    /** Écart d'un résultat (échelle x/10+2) à la référence : max, cellules au-dessus de la borne, dont profondes. */
    record Gap(double max, int over, int cells, int deepCells, double deepMax, int frame, int band, double depth) {
    }

    private final int[] bandStart;
    private final double[][] bandWeights;
    private final double[] window = new double[MelSpectrum.WINDOW];
    private final double[] cosT = new double[MelSpectrum.FRAME];
    private final double[] sinT = new double[MelSpectrum.FRAME];

    MelExactReference(MelSpectrum spectrum) throws ReflectiveOperationException {
        bandStart = (int[]) read(spectrum, "bandStart");
        bandWeights = (double[][]) read(spectrum, "bandWeights");
        for (int i = 0; i < window.length; i++) {
            window[i] = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / MelSpectrum.WINDOW);
        }
        for (int m = 0; m < MelSpectrum.FRAME; m++) {
            cosT[m] = Math.cos(2.0 * Math.PI * m / MelSpectrum.FRAME);
            sinT[m] = Math.sin(2.0 * Math.PI * m / MelSpectrum.FRAME);
        }
    }

    private static Object read(MelSpectrum spectrum, String name) throws ReflectiveOperationException {
        Field field = MelSpectrum.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(spectrum);
    }

    Frames frames(float[] x) {
        int rows = MelSpectrum.frameCount(x.length);
        int offset = (MelSpectrum.FRAME - MelSpectrum.WINDOW) / 2;
        double[][] db = new double[rows][MelSpectrum.BANDS];
        double[] frameDb = new double[rows];
        double[] power = new double[MelSpectrum.BINS];
        double peak = Double.NEGATIVE_INFINITY;
        for (int r = 0; r < rows; r++) {
            double[] v = new double[MelSpectrum.WINDOW];
            double energy = 0;
            for (int i = 0; i < v.length; i++) {
                v[i] = window[i] * x[r * MelSpectrum.HOP + offset + i];
                energy += v[i] * v[i];
            }
            frameDb[r] = 10.0 * Math.log10(Math.max(MelSpectrum.FRAME * energy, 1e-10));
            for (int k = 0; k < MelSpectrum.BINS; k++) {
                double re = 0;
                double im = 0;
                for (int i = 0; i < v.length; i++) {
                    int m = (k * (offset + i)) & (MelSpectrum.FRAME - 1);
                    re += v[i] * cosT[m];
                    im -= v[i] * sinT[m];
                }
                power[k] = re * re + im * im;
            }
            for (int b = 0; b < MelSpectrum.BANDS; b++) {
                double sum = 0;
                for (int j = 0; j < bandWeights[b].length; j++) {
                    sum += bandWeights[b][j] * power[bandStart[b] + j];
                }
                db[r][b] = 10.0 * Math.log10(Math.max(sum, MelSpectrum.FLOOR));
                peak = Math.max(peak, db[r][b]);
            }
        }
        for (double[] row : db) {
            for (int b = 0; b < row.length; b++) {
                row[b] = Math.max(row[b], peak - MelSpectrum.TOP_DB);
            }
        }
        return new Frames(db, frameDb);
    }

    /** Écart de {@code scaled} (dB bruts déjà ramenés à x/10+2) à la référence mise à la même échelle. */
    static Gap gap(float[][] scaled, Frames exact, double limit, double deepDb) {
        double max = 0;
        double deepMax = 0;
        int over = 0;
        int cells = 0;
        int deep = 0;
        int frame = 0;
        int band = 0;
        double depth = 0;
        for (int r = 0; r < scaled.length; r++) {
            for (int b = 0; b < scaled[r].length; b++) {
                double d = Math.abs(scaled[r][b] - (exact.db()[r][b] / 10.0 + 2.0));
                double dep = exact.frameDb()[r] - exact.db()[r][b];
                cells++;
                over += d > limit ? 1 : 0;
                if (dep >= deepDb) {
                    deep++;
                    deepMax = Math.max(deepMax, d);
                }
                if (d >= max) {
                    max = d;
                    frame = r;
                    band = b;
                    depth = dep;
                }
            }
        }
        return new Gap(max, over, cells, deep, deepMax, frame, band, depth);
    }
}
