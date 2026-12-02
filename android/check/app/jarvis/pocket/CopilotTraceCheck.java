package app.jarvis.pocket;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Banc PC de {@link CopilotTrace} (1.48, L9) : format exact, lignes acceptées par {@link TraceFile}, vocabulaire fermé,
 * aucun texte libre possible (aucune étape ne prend de chaîne), lecture « dumpsys ». Compilé sans android.jar.
 */
public final class CopilotTraceCheck {
    private static final long WALL = 1795428000000L;                  // 2026-11-23T11:00:00.000+01:00
    private static int failures;
    private static int cases;

    static final class Probe implements ListenTrace.Clock, ListenTrace.Sink {
        long now = WALL;
        final List<String> lines = new ArrayList<>();

        public long wallMs() { return now; }
        public int offsetMinutes(long wallMs) { return 60; }
        public void line(String line) { lines.add(line); }

        String last() { return lines.isEmpty() ? "" : lines.get(lines.size() - 1); }
    }

    public static void main(String[] args) throws Exception {
        Probe p = new Probe();
        CopilotTrace t = new CopilotTrace(p, p);
        String head = "2026-11-23T11:00:00.000+01:00 #";
        t.pret("b12", 3, 4);
        expect("PRET : forme exacte", p.last().matches("2026-11-23T11:00:00\\.000\\+01:00 #[0-9a-z]+-12 \\+0ms PRET dossier"
                + " id=12 rev=3 age=4"));
        p.now += 1500;
        t.silence("b12", CopilotTrace.Silence.of("ne-pas-deranger"));
        expect("SILENCE : npd, +1500 ms depuis le premier événement", p.last().endsWith("+1500ms SILENCE dossier raison=npd"));
        t.question("b12");
        expect("QUESTION", p.last().endsWith("QUESTION dossier id=12"));
        t.fenetre("b12", false, CopilotTrace.Why.EMPREINTE_ABSENTE);
        expect("FENETRE non", p.last().endsWith("FENETRE dossier ouverte=non raison=empreinte_absente"));
        t.fenetre("b12", true, CopilotTrace.Why.AUCUNE);
        expect("FENETRE oui", p.last().endsWith("FENETRE dossier ouverte=oui raison=aucune"));
        t.fenetre("b12", false, CopilotTrace.Why.MODELE_ABSENT);
        expect("FENETRE modele_absent (lot B)", p.last().endsWith("FENETRE dossier ouverte=non raison=modele_absent"));
        t.fenetre("b12", false, CopilotTrace.Why.MICRO_PRIS);
        expect("FENETRE micro_pris (lot B)", p.last().endsWith("FENETRE dossier ouverte=non raison=micro_pris"));
        t.fenetre("b12", true, CopilotTrace.Why.VEILLE_ARRETEE);
        expect("FENETRE oui + veille_arretee (micro propre)", p.last().endsWith("FENETRE dossier ouverte=oui raison=veille_arretee"));
        t.fenetre("b12", false, CopilotTrace.Why.MODE_MICRO);
        expect("FENETRE mode_micro (à la demande, ou verrouillé en conditional)",
                p.last().endsWith("FENETRE dossier ouverte=non raison=mode_micro"));
        t.resultat("b12", CopilotTrace.Res.REJECTED);
        expect("RESULTAT rejected (refus de voix ou de mot)", p.last().endsWith("RESULTAT dossier res=rejected"));
        t.resultat("b12", CopilotTrace.Res.NOTHING);
        expect("RESULTAT", p.last().endsWith("RESULTAT dossier res=nothing"));
        t.livraison("b12", 202);
        expect("LIVRAISON", p.last().endsWith("LIVRAISON dossier id=12 http=202"));
        t.sourdine("b12", 2);
        expect("SOURDINE", p.last().endsWith("SOURDINE dossier n=2"));
        t.pret("b13", 1, 0);
        expect("un autre dossier repart à +0 ms", p.last().contains("-13 +0ms PRET"));

        // Raisons de silence : tout le vocabulaire du contrat.
        String[][] map = {{"appel", "appel"}, {"sonnerie", "vibreur"}, {"ne-pas-deranger", "npd"}, {"parole", "parle"},
                {"carte", "carte"}, {"ecoute-muette", "ecoute"}, {"ecoute", "ecoute"}, {"economie", "economie"},
                {"occupe", "occupe"}, {"execution", "occupe"}, {"desactive", "autre"}, {"modeles", "autre"}, {null, "autre"}};
        for (String[] m : map) {
            expect("raison " + m[0], CopilotTrace.Silence.of(m[0]).name().toLowerCase().equals(m[1]));
        }

        // Toute ligne produite est acceptée par TraceFile et par le contrôle de dumpsys.
        boolean all = true;
        for (String line : p.lines) {
            all &= TraceFile.timeOf(line) > 0 && CopilotTrace.wellFormed(line);
        }
        expect("toutes les lignes tiennent le format de TraceFile", all);
        expect("une ligne étrangère est refusée", !CopilotTrace.wellFormed(head + "a-1 +0ms PRET dossier texte=salut")
                && !CopilotTrace.wellFormed("n'importe quoi") && !CopilotTrace.wellFormed(null));

        // Vie privée : l'identifiant brut ne sort jamais, seule sa partie numérique.
        Probe q = new Probe();
        new CopilotTrace(q, q).pret("b12-Sam-Exemple", 1, 1);
        expect("jamais de lettre de l'identifiant dans la ligne", !q.last().contains("Sam") && q.last().contains("id=12"));
        expect("identifiant illisible : 0", CopilotTrace.numberOf("xyz") == 0 && CopilotTrace.numberOf(null) == 0);

        // Trace éteinte : rien n'est écrit.
        CopilotTrace.OFF.pret("b1", 1, 1);
        expect("trace éteinte : silence", CopilotTrace.shared() == CopilotTrace.OFF);

        // Fichier et lecture dumpsys.
        File dir = Files.createTempDirectory("copilote-trace").toFile();
        CopilotTrace.init(dir);
        CopilotTrace.shared().pret("b7", 2, 9);
        CopilotTrace.shared().livraison("b7", 200);
        Thread.sleep(400);
        File file = new File(dir, CopilotTrace.FILE);
        expect("fichier à part trace/copilote.log", file.exists() && file.getPath().endsWith("copilote.log"));
        StringWriter out = new StringWriter();
        CopilotTrace.dump(dir, new PrintWriter(out), new String[] {"copilote", "1"});
        String text = out.toString();
        expect("dump : comptage puis N dernières lignes", text.startsWith("copilote : 2 lignes") && text.contains("LIVRAISON")
                && !text.contains("PRET dossier id=7"));
        StringWriter big = new StringWriter();
        CopilotTrace.dump(dir, new PrintWriter(big), new String[] {"copilote", "99999"});
        expect("dump : N plafonné, tout rendu", big.toString().contains("PRET dossier id=7"));
        System.out.println(failures == 0 ? "CopilotTraceCheck OK (" + cases + " cas)"
                : "CopilotTraceCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
