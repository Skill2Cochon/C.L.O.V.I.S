package app.clovis.pocket;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Banc Java pur (1.49) de {@link LearnTrace} : format de la ligne, vocabulaire fermé, éteinte = rien d'écrit, séance,
 * aller-retour par {@link TraceFile} et lecture par {@code dump}. usage : LearnTraceCheck
 */
public final class LearnTraceCheck {
    private static int failures;
    private static int total;

    private LearnTraceCheck() {
    }

    public static void main(String[] args) throws Exception {
        List<String> lines = new ArrayList<>();
        final long[] now = {1_795_000_000_000L};
        LearnTrace trace = new LearnTrace(new LearnTrace.Clock() {
            @Override
            public long wallMs() {
                return now[0];
            }

            @Override
            public int offsetMinutes(long wallMs) {
                return 60;
            }
        }, lines::add);
        trace.seance();
        now[0] += 1500;
        String tail = trace.refus(LearnTrace.Step.LECTURE, LearnTrace.Reason.PAS_ASSEZ, 37, 250, 812.4f, 15000f);
        expect("la partie de fin rendue", tail.equals("lecture raison=pas_assez parles=37 utiles=250 ref=812 max=15000"));
        expect("une ligne écrite", lines.size() == 1);
        String line = lines.get(0);
        expect("ligne au format de TraceFile", TraceFile.timeOf(line) > 0);
        expect("ligne au vocabulaire fermé", LearnTrace.wellFormed(line));
        expect("+1500ms depuis la séance", line.contains(" +1500ms REFUS "));
        expect("la séance 1 est numérotée", line.contains("-1 +"));
        expect("la ligne finit par la partie rendue", line.endsWith(tail));
        trace.refus(LearnTrace.Step.MOT, LearnTrace.Reason.COUPE, 5, 31, 900f, 900f);
        trace.refus(LearnTrace.Step.SEUL, null, -4, -1, -2f, Float.NaN);
        expect("trois lignes bien formées", lines.size() == 3 && lines.stream().allMatch(LearnTrace::wellFormed));
        expect("raison nulle = autre, nombres négatifs ramenés à 0", lines.get(2).endsWith("seul raison=autre parles=0 utiles=0 ref=0 max=0"));
        expect("une ligne avec du texte est refusée", !LearnTrace.wellFormed(line + " texte=bonjour"));
        expect("un mot inconnu est refusé", !LearnTrace.wellFormed(line.replace("pas_assez", "bonjour")));
        expect("null refusé", !LearnTrace.wellFormed(null));

        List<String> none = new ArrayList<>();
        String off = LearnTrace.OFF.refus(LearnTrace.Step.LECTURE, LearnTrace.Reason.FAIBLE, 0, 250, 20f, 30f);
        expect("trace éteinte : rien d'écrit mais la partie de fin est rendue", none.isEmpty() && off.startsWith("lecture raison=faible"));

        File dir = Files.createTempDirectory("learntrace").toFile();
        File file = new File(dir, LearnTrace.FILE);
        TraceFile store = new TraceFile(file, () -> now[0]);
        for (String l : lines) {
            store.append(l);
        }
        StringWriter text = new StringWriter();
        LearnTrace.dump(dir, new PrintWriter(text, true), new String[] {"apprentissage", "2"});
        String[] out = text.toString().split("\\R");
        expect("dump : ligne de comptage", out[0].startsWith("apprentissage : 3 lignes"));
        expect("dump : les 2 dernières lignes seulement", out.length == 3 && out[2].equals(lines.get(2)));
        StringWriter empty = new StringWriter();
        LearnTrace.dump(null, new PrintWriter(empty, true), new String[] {"apprentissage"});
        expect("dump sans dossier : 0 ligne", empty.toString().startsWith("apprentissage : 0 lignes"));
        file.delete();
        new File(dir, "trace").delete();
        dir.delete();
        System.out.println(failures == 0 ? "LearnTraceCheck OK (" + total + " cas)"
                : "LearnTraceCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        failures += ok ? 0 : 1;
        System.out.printf("%-80s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
