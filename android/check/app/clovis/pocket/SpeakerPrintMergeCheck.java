package app.clovis.pocket;

/** Banc PC de {@link SpeakerPrintMerge} : fusion incrémentale même voix, plafond 40, remplacement si autre voix. */
public final class SpeakerPrintMergeCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        float[] a = {1f, 0f, 0f, 0f};
        float[] b = {0.9f, 0.43589f, 0f, 0f};   // cos(a, b) = 0.90 >= 0.55 (même locuteur)
        float[] other = {0f, 0f, 1f, 0f};       // cos(a, other) = 0.0 < 0.55 (autre voix)

        SpeakerPrint p1 = new SpeakerPrint(a, 8, 0.48, 0.58, 1_000L);
        SpeakerPrint p2 = new SpeakerPrint(b, 8, 0.52, 0.62, 2_000L);
        SpeakerPrint pOther = new SpeakerPrint(other, 8, 0.50, 0.60, 3_000L);

        expect("sans empreinte précédente : garde la neuve", SpeakerPrintMerge.merge(null, p1) == p1);
        expect("fraîche null : rend null", SpeakerPrintMerge.merge(p1, null) == null);

        SpeakerPrint merged = SpeakerPrintMerge.merge(p1, p2);
        expect("même voix : n cumulé (8 + 8 = 16)", merged != null && merged.n == 16);
        expect("même voix : horodatage neuf", merged != null && merged.createdMs == 2_000L);
        expect("même voix : seuil lissé (0.50)", merged != null && Math.abs(merged.threshold - 0.50) < 1e-6);
        expect("même voix : centroïde proche des deux", merged != null
                && SpeakerDecision.cosine(merged.mean, a) > 0.96
                && SpeakerDecision.cosine(merged.mean, b) > 0.96);

        // Plafond à 40 échantillons après 6 séances
        SpeakerPrint cur = p1;
        for (int i = 0; i < 6; i++) {
            cur = SpeakerPrintMerge.merge(cur, p2);
        }
        expect("plafond cumulé à 40 phrases", cur != null && cur.n == SpeakerPrintMerge.MAX_SAMPLES);

        // Autre voix (< 0.55) : remplace proprement sans polluer l'empreinte
        SpeakerPrint replaced = SpeakerPrintMerge.merge(p1, pOther);
        expect("autre voix : remplace par la neuve", replaced == pOther && replaced.n == 8);

        // Dimension différente : remplace proprement
        SpeakerPrint diffDim = new SpeakerPrint(new float[]{1f, 0f}, 8, 0.50, 0.60, 4_000L);
        expect("dimension différente : remplace par la neuve", SpeakerPrintMerge.merge(p1, diffDim) == diffDim);

        // Aller-retour JSON intact
        SpeakerPrint roundtrip = SpeakerPrint.parse(merged.toJson());
        expect("empreinte fusionnée lisible par SpeakerPrint.parse", roundtrip != null && roundtrip.n == 16);

        System.out.println(failures == 0 ? "SpeakerPrintMergeCheck OK (" + cases + " cas)"
                : "SpeakerPrintMergeCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String name, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + name);
        }
    }
}
