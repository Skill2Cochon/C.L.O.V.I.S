package app.jarvis.pocket;

import java.io.File;
import java.nio.file.Files;

/** Banc PC de {@link SpeakerPrint} et {@link SpeakerPrintStore} (fichier) : aller-retour, refus des JSON hors contrat. */
public final class SpeakerPrintCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) throws Exception {
        float[] mean = new float[192];
        for (int i = 0; i < mean.length; i++) {
            mean[i] = (float) Math.sin(i * 0.37) / 7f;
        }
        SpeakerPrint p = new SpeakerPrint(mean, 8, 0.50, 0.52, 1700000000000L);
        String json = p.toJson();
        SpeakerPrint q = SpeakerPrint.parse(json);
        expect("aller-retour", q != null && q.dim == 192 && q.n == 8 && Math.abs(q.threshold - 0.50) < 1e-6
                && Math.abs(q.intraMin - 0.52) < 1e-6 && q.createdMs == 1700000000000L);
        boolean same = q != null;
        for (int i = 0; same && i < mean.length; i++) {
            same = q.mean[i] == mean[i];
        }
        expect("moyenne identique au bit près", same);
        expect("contrat : clés", json.contains("\"version\":2") && json.contains("\"model\":\"wespeaker_en_voxceleb_CAM++_cmn\"")
                && json.contains("\"dim\":192") && json.contains("\"n\":8") && json.contains("\"created_ms\":"));
        expect("null refusé", SpeakerPrint.parse(null) == null);
        expect("texte quelconque refusé", SpeakerPrint.parse("pas du json") == null);
        expect("mauvais modèle refusé", SpeakerPrint.parse(json.replace("CAM++", "autre")) == null);
        expect("mauvaise version refusée", SpeakerPrint.parse(json.replace("\"version\":2", "\"version\":1")) == null);
        expect("dim incohérente refusée", SpeakerPrint.parse(json.replace("\"dim\":192", "\"dim\":191")) == null);
        expect("seuil hors bornes refusé", SpeakerPrint.parse(json.replace("0.500000", "0.900000")) == null
                && SpeakerPrint.parse(json.replace("0.500000", "0.100000")) == null);
        expect("NaN refusé", SpeakerPrint.parse(json.replaceFirst("\\[[^,]*,", "[NaN,")) == null);
        expect("tronqué refusé", SpeakerPrint.parse(json.substring(0, json.length() / 2)) == null);

        File dir = Files.createTempDirectory("spk").toFile();
        File f = new File(dir, SpeakerPrintStore.FILE_NAME);
        expect("fichier absent : null", SpeakerPrintStore.loadFile(f) == null);
        expect("écriture", SpeakerPrintStore.saveFile(f, p));
        SpeakerPrint r = SpeakerPrintStore.loadFile(f);
        expect("relecture", r != null && r.n == 8 && r.dim == 192 && !SpeakerPrintStore.staleFile(f));
        Files.write(f.toPath(), "{".getBytes("UTF-8"));
        expect("fichier abîmé : null", SpeakerPrintStore.loadFile(f) == null);
        expect("fichier abîmé : à réapprendre", SpeakerPrintStore.staleFile(f));
        Files.write(f.toPath(), json.replace("\"version\":2", "\"version\":1").replace("_cmn", "").getBytes("UTF-8"));
        expect("empreinte d'avant la 1.80 : illisible, à réapprendre", SpeakerPrintStore.loadFile(f) == null && SpeakerPrintStore.staleFile(f));
        SpeakerPrintStore.saveFile(f, p);
        SpeakerPrintStore.clearFile(f);
        expect("effacement", !f.exists() && SpeakerPrintStore.loadFile(f) == null && !SpeakerPrintStore.staleFile(f));
        dir.delete();
        expect("bornes : 0,44 et 0,56 refusés, 0,45 et 0,55 lus", SpeakerPrint.parse(json.replace("0.500000", "0.440000")) == null
                && SpeakerPrint.parse(json.replace("0.500000", "0.560000")) == null
                && SpeakerPrint.parse(json.replace("0.500000", "0.450000")) != null
                && SpeakerPrint.parse(json.replace("0.500000", "0.550000")) != null);
        expect("contrôle : allumé + empreinte périmée = reste actif", SpeakerPrintStore.controlOn(true, true, false, true));
        expect("contrôle : jamais apprise, éteint ou sans modèle = inactif", !SpeakerPrintStore.controlOn(true, true, false, false)
                && !SpeakerPrintStore.controlOn(false, true, true, true) && !SpeakerPrintStore.controlOn(true, false, true, true));
        expect("contrôle : apprise = actif", SpeakerPrintStore.controlOn(true, true, true, false));
        System.out.println(failures == 0 ? "SpeakerPrintCheck OK (" + cases + " cas)"
                : "SpeakerPrintCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void expect(String name, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + name);
        }
    }
}
