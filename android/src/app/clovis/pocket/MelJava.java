package app.clovis.pocket;

/** Notre calcul du spectre ({@link MelSpectrum}) derrière {@link MelSource} : dB bruts, Java pur, rien à fermer. */
final class MelJava implements MelSource {
    private final MelSpectrum spectrum = new MelSpectrum();

    @Override
    public float[][] frames(float[] input) {
        return spectrum.frames(input, input.length);
    }

    @Override
    public void close() {
        // aucune ressource
    }
}
