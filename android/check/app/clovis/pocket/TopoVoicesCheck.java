package app.clovis.pocket;

import app.clovis.pocket.TopoVoices.Entry;
import app.clovis.pocket.TopoVoices.Pick;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Banc PC de la version 0 du topo autonome : choix des deux voix ({@link TopoVoices}), texte de l'échantillon
 * ({@link TopoSample}) et lecture de l'en-tête WAV ({@link TopoWav}). Java pur, sans Android.
 */
public final class TopoVoicesCheck {
    private static int failures;
    private static int cases;

    private static Entry v(String name, String lang, boolean network, int quality) {
        return new Entry(name, lang, network, quality);
    }

    private static List<Entry> list(Entry... e) {
        return new ArrayList<>(Arrays.asList(e));
    }

    public static void main(String[] args) {
        Entry frLocalB = v("fr-fr-x-frb-local", "fr-FR", false, 400);
        Entry frLocalC = v("fr-fr-x-frc-local", "fr-FR", false, 400);
        Entry frLocalD = v("fr-fr-x-frd-local", "fr-FR", false, 300);
        Entry frNetB = v("fr-fr-x-frb-network", "fr-FR", true, 500);
        Entry beLocal = v("fr-be-x-bea-local", "fr-BE", false, 500);
        Entry enLocal = v("en-us-x-iom-local", "en-US", false, 500);

        Pick none = TopoVoices.choose(list(enLocal), "FR", "", 0);
        expect("aucune voix française : pas de voix et le dit", none.a == null && none.b == null && !none.single()
                && none.say.equals(TopoVoices.SAY_NONE));
        expect("liste vide ou nulle : aucune voix, sans exception", TopoVoices.choose(null, "FR", null, 0).a == null
                && TopoVoices.choose(list(), "", "", 3).a == null);

        Pick one = TopoVoices.choose(list(enLocal, frLocalB), "FR", "", 0);
        expect("une seule voix française : une seule voix, dit dans le résultat", one.single() && one.a == frLocalB
                && one.b == null && one.say.equals(TopoVoices.SAY_SINGLE) && one.pairCount == 0);

        Pick sameSpeaker = TopoVoices.choose(list(frNetB, frLocalB), "FR", "", 0);
        expect("même locuteur hors ligne et réseau : pas une seconde voix", sameSpeaker.single());

        Pick two = TopoVoices.choose(list(frLocalB, frLocalC), "FR", "", 0);
        expect("deux locuteurs : A et B distincts, A = meilleure, B = l'autre",
                !two.single() && two.a == frLocalB && two.b == frLocalC && two.pairCount == 1 && two.pairIndex == 0);

        Pick region = TopoVoices.choose(list(beLocal, frLocalD, frLocalB), "FR", "", 0);
        expect("région du téléphone d'abord, même moins bien notée", region.a == frLocalB);
        Pick regionBe = TopoVoices.choose(list(frLocalB, beLocal), "BE", "", 0);
        expect("région belge du téléphone : la voix belge d'abord", regionBe.a == beLocal && regionBe.b == frLocalB);
        Pick regionIso3 = TopoVoices.choose(list(beLocal, frLocalB), "FRA", "", 0);
        expect("région en trois lettres acceptée", regionIso3.a == frLocalB);

        Pick offline = TopoVoices.choose(list(v("fr-fr-x-frz-network", "fr-FR", true, 500), frLocalD), "FR", "", 0);
        expect("hors ligne de préférence, même de qualité plus basse", offline.a == frLocalD);
        Pick quality = TopoVoices.choose(list(frLocalD, frLocalB), "FR", "", 0);
        expect("à région et réseau égaux : meilleure qualité d'abord", quality.a == frLocalB && quality.b == frLocalD);

        Pick current = TopoVoices.choose(list(frLocalB, frLocalC, frLocalD), "FR", frLocalD.name, 0);
        expect("A = voix actuelle de Clovis si elle est française", current.a == frLocalD && current.b != frLocalD);
        Pick currentEn = TopoVoices.choose(list(frLocalB, frLocalC, enLocal), "FR", enLocal.name, 0);
        expect("voix actuelle non française : A = la meilleure", currentEn.a == frLocalB);
        Pick currentUnknown = TopoVoices.choose(list(frLocalB, frLocalC), "FR", "voix-disparue", 0);
        expect("voix actuelle introuvable : A = la meilleure", currentUnknown.a == frLocalB);

        Pick sameFirst = TopoVoices.choose(list(frLocalB, frNetB, frLocalC), "FR", frLocalB.name, 0);
        expect("B a un locuteur différent de A (pas la variante réseau de A)", sameFirst.b == frLocalC);

        Pick noSpeaker = TopoVoices.choose(list(v("voix-un", "fr-FR", false, 300), v("voix-deux", "fr-FR", false, 300)), "FR", "", 0);
        expect("noms sans locuteur lisible : deux voix différentes", !noSpeaker.single() && !noSpeaker.a.name.equals(noSpeaker.b.name));
        expect("locuteur lu dans le nom", TopoVoices.speakerOf("fr-fr-x-frb-local").equals("frb")
                && TopoVoices.speakerOf("fr-fr-x-vlf#male_1-local").equals("vlf#male_1")
                && TopoVoices.speakerOf("voix-un").isEmpty() && TopoVoices.speakerOf(null).isEmpty());

        Pick dup = TopoVoices.choose(list(frLocalB, frLocalB, frLocalC), "FR", "", 0);
        expect("doublons de nom ignorés", dup.pairCount == 1 && dup.a == frLocalB && dup.b == frLocalC);
        expect("« fry » (frison) n'est pas du français", !TopoVoices.isFrench("fry-NL") && TopoVoices.isFrench("fra-FRA")
                && TopoVoices.isFrench("fr_CA") && TopoVoices.isFrench("fr") && !TopoVoices.isFrench(null));

        List<Entry> four = list(frLocalB, frLocalC, frLocalD, beLocal);
        Pick p0 = TopoVoices.choose(four, "FR", "", 0);
        expect("quatre voix : six paires, indice 0 = A et sa meilleure voisine", p0.pairCount == 6 && p0.pairIndex == 0
                && p0.a == frLocalB);
        Set<String> seen = new HashSet<>();
        boolean allDistinct = true;
        for (int i = 0; i < 6; i++) {
            Pick p = TopoVoices.choose(four, "FR", "", i);
            allDistinct &= p.a != p.b && seen.add(p.a.name + "+" + p.b.name) && p.pairIndex == i;
        }
        expect("les six paires sont distinctes et jamais A = B", allDistinct);
        expect("l'index tourne : 6 revient à 0, -1 donne la dernière",
                TopoVoices.choose(four, "FR", "", 6).pairIndex == 0
                        && TopoVoices.choose(four, "FR", "", -1).pairIndex == 5
                        && TopoVoices.choose(four, "FR", "", 13).pairIndex == 1);
        expect("même appel, même résultat (ordre stable)",
                TopoVoices.choose(list(frLocalC, frLocalB, frLocalD, beLocal), "FR", "", 2).a.name
                        .equals(TopoVoices.choose(four, "FR", "", 2).a.name));

        // Texte de l'échantillon
        List<TopoSample.Line> lines = TopoSample.lines();
        int words = TopoSample.wordCount();
        expect("texte : environ 150 mots", words >= 135 && words <= 165);
        expect("texte : deux interlocuteurs qui alternent", TopoSample.firstLineOf(0) == 0 && TopoSample.firstLineOf(1) == 1
                && lines.get(0).voice == 0 && lines.get(1).voice == 1);
        boolean tidy = true;
        for (TopoSample.Line l : lines) {
            tidy &= !l.text.isEmpty() && l.text.length() < 400 && !l.text.contains("@") && !l.text.contains("http");
        }
        expect("texte : répliques courtes, ni adresse ni lien", tidy);

        // En-tête WAV
        byte[] wav = wavHeader(22050, 1, 16, 44100);
        TopoWav info = TopoWav.parse(wav, wav.length + 44100);
        expect("WAV 22 050 Hz mono 16 bits, 44 100 octets de son : 1 000 ms", info.wav && info.sampleRate == 22050
                && info.channels == 1 && info.bitsPerSample == 16 && info.durationMs == 1000);
        TopoWav stream = TopoWav.parse(wavHeader(24000, 1, 16, 0), 44 + 96000);
        expect("taille de données nulle (flux) : reste du fichier, 2 000 ms", stream.wav && stream.durationMs == 2000);
        expect("fichier qui n'est pas un WAV : inconnu, durée -1", !TopoWav.parse("OggS0000000000000".getBytes(), 17).wav
                && TopoWav.parse(new byte[3], 3).durationMs == -1 && TopoWav.parse(null, 0).durationMs == -1);

        // Solo masculin haute qualité (chooseSoloMale)
        Entry frNetC = v("fr-fr-x-frc-network", "fr-FR", true, 500);
        Entry frNetA = v("fr-fr-x-fra-network", "fr-FR", true, 500);
        List<Entry> pixelPool = list(beLocal, frLocalC, frNetC, frNetA, frLocalD, frLocalB, frNetB);
        expect("solo en ligne : préfère frb-network même si région BE et femmes présentes",
                TopoVoices.chooseSoloMale(pixelPool, "BE", "", true) == frNetB);
        expect("solo en ligne : upgrade frb-local vers frb-network",
                TopoVoices.chooseSoloMale(pixelPool, "BE", frLocalB.name, true) == frNetB);
        expect("solo hors ligne : choisit frb-local (masculin, jamais une femme)",
                TopoVoices.chooseSoloMale(pixelPool, "BE", "", false) == frLocalB);
        expect("solo : ignore une préférence féminine et prend l'homme haute qualité",
                TopoVoices.chooseSoloMale(pixelPool, "FR", frLocalC.name, true) == frNetB);

        System.out.println(failures == 0 ? "TopoVoicesCheck OK (" + cases + " cas)"
                : "TopoVoicesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** En-tête WAV de 44 octets (RIFF, fmt PCM, data). */
    private static byte[] wavHeader(int rate, int channels, int bits, int dataSize) {
        byte[] b = new byte[44];
        put(b, 0, "RIFF");
        le32(b, 4, 36 + dataSize);
        put(b, 8, "WAVE");
        put(b, 12, "fmt ");
        le32(b, 16, 16);
        b[20] = 1;
        b[22] = (byte) channels;
        le32(b, 24, rate);
        le32(b, 28, rate * channels * bits / 8);
        b[32] = (byte) (channels * bits / 8);
        b[34] = (byte) bits;
        put(b, 36, "data");
        le32(b, 40, dataSize);
        return b;
    }

    private static void put(byte[] b, int at, String s) {
        for (int i = 0; i < 4; i++) {
            b[at + i] = (byte) s.charAt(i);
        }
    }

    private static void le32(byte[] b, int at, int value) {
        for (int i = 0; i < 4; i++) {
            b[at + i] = (byte) (value >>> (8 * i));
        }
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
