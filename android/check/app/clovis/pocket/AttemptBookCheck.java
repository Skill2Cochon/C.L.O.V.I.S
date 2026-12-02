package app.clovis.pocket;

import app.clovis.pocket.RequestTrace.Code;
import app.clovis.pocket.RequestTrace.Key;
import app.clovis.pocket.RequestTrace.Label;
import app.clovis.pocket.RequestTrace.Num;
import app.clovis.pocket.RequestTrace.Source;
import app.clovis.pocket.RequestTrace.Step;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Banc PC (java pur) de {@link AttemptBook} et {@link WakeTally} (1.39) : identifiants par processus, FIN unique,
 * fermeture en « sans_suite », tentative rejetée, écrivain sur le fil de trace seulement, compteurs de mot d'éveil.
 * Sortie 0 = tout est bon.
 */
public final class AttemptBookCheck {
    private static int failures;

    /** Horloge à la main. */
    static final class Clock implements AttemptBook.Clock {
        long wall;
        long mono;

        Clock(long wall) {
            this.wall = wall;
        }

        @Override
        public long wallMs() {
            return wall;
        }

        @Override
        public long monoMs() {
            return mono;
        }

        @Override
        public int offsetMinutes(long wallMs) {
            return 60;
        }
    }

    private static final Executor DIRECT = Runnable::run;

    private static AttemptBook book(Clock clock, List<String> out) {
        return new AttemptBook(clock, DIRECT, line -> out.add(line));
    }

    public static void main(String[] args) throws Exception {
        long t0 = 1795428000000L;
        // 15. deux processus, même n -> identifiants différents
        List<String> outA = new ArrayList<>();
        List<String> outB = new ArrayList<>();
        AttemptBook a = book(new Clock(t0), outA);
        AttemptBook b = book(new Clock(t0 + 5000), outB);
        a.init();
        b.init();
        String ida = a.begin(Source.BOUTON);
        String idb = b.begin(Source.BOUTON);
        expect("15. même n, ids différents (" + ida + " / " + idb + ")",
                !ida.equals(idb) && ida.endsWith("-1") && idb.endsWith("-1"));
        expect("15. init écrit DEBUT processus", outA.get(0).contains("DEBUT processus"));
        expect("15. id au motif validé", RequestTrace.validId(ida).equals(ida));

        // 16. end deux fois -> une ligne ; ligne après FIN ignorée
        List<String> out = new ArrayList<>();
        Clock clock = new Clock(t0);
        AttemptBook book = book(clock, out);
        String id = book.begin(Source.MOT_EVEIL);
        clock.mono += 840;
        book.step(id, Step.CAPTURE, Label.of(Code.SILENCE), Num.of(Key.N, 1));
        book.end(id, Code.FINI);
        book.end(id, Code.REJETE);
        book.step(id, Step.HTTP, Label.of(Code.OK), Num.of(Key.HTTP, 200));
        long fins = out.stream().filter(l -> l.contains(" FIN ")).count();
        expect("16. une seule ligne FIN, la première gagne", fins == 1 && out.get(out.size() - 1).endsWith("FIN fini"));
        expect("16. aucune ligne après FIN", out.size() == 3);
        expect("16. +840ms relatif au début", out.get(1).contains("#" + id + " +840ms CAPTURE silence n=1"));
        String before = String.join("|", out);
        book.end("inconnu-9", Code.FINI);
        book.step("", Step.HTTP, Label.of(Code.OK));
        expect("16. id inconnu ou vide : rien d'écrit", before.equals(String.join("|", out)));
        List<String> out2 = new ArrayList<>();
        AttemptBook book2 = book(new Clock(t0), out2);
        String id2 = book2.begin(Source.BOUTON);
        book2.end(id2, Code.AUTRE);
        expect("16. FIN hors TERMINAL : ramené à « autre »", out2.get(out2.size() - 1).endsWith("FIN autre"));
        // 1.39 (relecture) : AUTRE est lui-même terminal, donc le cas ci-dessus ne prouvait rien ; SILENCE ne l'est pas.
        List<String> out2b = new ArrayList<>();
        Clock c2b = new Clock(t0);
        AttemptBook book2b = book(c2b, out2b);
        String id2b = book2b.begin(Source.BOUTON);
        book2b.end(id2b, Code.SILENCE);
        expect("16. FIN avec un code non terminal (end) : « autre »", out2b.get(out2b.size() - 1).endsWith("FIN autre"));
        String idOld = book2b.begin(Source.BOUTON);
        c2b.mono += AttemptBook.STALE_MS + 1;
        book2b.begin(Source.BOUTON);
        expect("16. begin ferme en sans_suite (code terminal)", out2b.stream().anyMatch(
                l -> l.contains("#" + idOld + " ") && l.endsWith("FIN sans_suite")));

        // 17. begin ferme en sans_suite avant ENVOI et avant ROUTE page ; jamais après
        List<String> o3 = new ArrayList<>();
        Clock c3 = new Clock(t0);
        AttemptBook b3 = book(c3, o3);
        String early = b3.begin(Source.MOT_EVEIL);
        String sent = b3.begin(Source.BOUTON);       // early est trop jeune : elle reste ouverte (calcul peut-être en cours)
        expect("17. tentative jeune non fermée", o3.stream().noneMatch(l -> l.contains("sans_suite")));
        b3.step(sent, Step.ENVOI, Label.of(Code.OK), Num.of(Key.N, 5));
        String paged = b3.begin(Source.WIDGET);
        b3.step(paged, Step.ROUTE, Label.of(Code.PAGE));
        c3.mono += AttemptBook.STALE_MS + 1;
        String last = b3.begin(Source.SUITE);
        long sansSuite = o3.stream().filter(l -> l.contains("FIN sans_suite")).count();
        expect("17. avant ENVOI : fermée en sans_suite (une seule)", sansSuite == 1 && o3.stream().anyMatch(
                l -> l.contains("#" + early + " ") && l.contains("FIN sans_suite")));
        expect("17. après ENVOI ou ROUTE page : pas fermée", o3.stream().noneMatch(
                l -> (l.contains("#" + sent + " ") || l.contains("#" + paged + " ")) && l.contains("FIN")));
        b3.end(sent, Code.FINI);
        // 1.39 (relecture) : ROUTE sans_interface rend HeadlessRun propriétaire du FIN ; une étape récente repousse l'âge.
        List<String> o3b = new ArrayList<>();
        Clock c3b = new Clock(t0);
        AttemptBook b3b = book(c3b, o3b);
        String headless = b3b.begin(Source.MOT_EVEIL);
        b3b.step(headless, Step.ROUTE, Label.of(Code.SANS_INTERFACE));
        String active = b3b.begin(Source.BOUTON);
        c3b.mono += 25_000;
        b3b.step(active, Step.CAPTURE, Label.of(Code.SILENCE));
        c3b.mono += 6_000;
        b3b.begin(Source.SUITE);
        expect("17. ROUTE sans_interface, puis 31 s, puis begin : pas fermée", o3b.stream().noneMatch(
                l -> l.contains("#" + headless + " ") && l.contains("FIN")));
        expect("17. CAPTURE à 25 s, begin à 31 s : pas fermée", o3b.stream().noneMatch(
                l -> l.contains("#" + active + " ") && l.contains("FIN")));
        expect("17. HeadlessRun écrit son FIN après le begin suivant", o3.stream().anyMatch(
                l -> l.contains("#" + sent + " ") && l.endsWith("FIN fini")));
        expect("17. la dernière reste ouverte", o3.stream().noneMatch(l -> l.contains("#" + last + " ") && l.contains("FIN")));

        // 18. rejected laisse la tentative ouverte intacte et ne ferme rien ; une ligne
        List<String> o4 = new ArrayList<>();
        Clock c4 = new Clock(t0);
        AttemptBook b4 = book(c4, o4);
        String open = b4.begin(Source.BOUTON);
        c4.mono += AttemptBook.STALE_MS + 1;
        int n = o4.size();
        b4.rejected(Source.BOUTON, Code.ECOUTE_MUETTE);
        expect("18. rejected = une seule ligne FIN", o4.size() == n + 1 && o4.get(n).contains(" FIN bouton:ecoute_muette"));
        b4.step(open, Step.CAPTURE, Label.of(Code.SILENCE));
        expect("18. la tentative ouverte continue", o4.get(o4.size() - 1).contains("#" + open + " ")
                && o4.get(o4.size() - 1).contains("CAPTURE"));
        expect("18. rejected hors TERMINAL : ramené à autre", rejectedCode(Code.OK).endsWith("bouton:autre"));

        // 20. écrivain appelé seulement depuis le fil « clovis-trace »
        List<String> threads = Collections.synchronizedList(new ArrayList<>());
        ExecutorService traceThread = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "clovis-trace");
            t.setDaemon(true);
            return t;
        });
        AttemptBook b5 = new AttemptBook(new Clock(t0), traceThread, line -> threads.add(Thread.currentThread().getName()));
        b5.init();
        String id5 = b5.begin(Source.ASSISTANT);
        b5.step(id5, Step.TEXTE, Label.of(Code.VOSK), Num.of(Key.N, 4));
        b5.end(id5, Code.REJETE);
        b5.rejected(Source.WIDGET, Code.IGNORE);
        b5.eveil(Num.of(Key.E1, 2));
        traceThread.shutdown();
        traceThread.awaitTermination(5, TimeUnit.SECONDS);
        boolean onlyTrace = threads.size() == 6;
        for (String name : threads) {
            onlyTrace &= "clovis-trace".equals(name);
        }
        expect("20. écrivain appelé seulement depuis clovis-trace (" + threads.size() + " lignes)", onlyTrace);
        AttemptBook late = new AttemptBook(new Clock(t0), traceThread, line -> threads.add("x"));
        late.begin(Source.BOUTON);
        expect("20. exécuteur fermé : aucune exception, rien d'écrit", threads.size() == 6);

        // 21. WakeTally
        WakeTally tally = new WakeTally(0);
        expect("21. aucune ligne à 0", tally.drain(WakeTally.PERIOD_MS * 3) == null);
        tally.stage1();
        tally.stage1();
        tally.stage2Rejected();
        expect("21. pas avant 30 min", tally.drain(WakeTally.PERIOD_MS - 1) == null);
        Num[] nums = tally.drain(WakeTally.PERIOD_MS * 3);
        expect("21. une ligne agrégée (e1=2 e2=1 ok=0)", nums != null && nums.length == 3
                && nums[0].key == Key.E1 && nums[0].value == 2 && nums[1].key == Key.E2 && nums[1].value == 1
                && nums[2].key == Key.OK && nums[2].value == 0);
        expect("21. remis à zéro après la ligne", tally.drain(WakeTally.PERIOD_MS * 10) == null);
        tally.accepted();
        expect("21. période repart de la dernière ligne", tally.drain(WakeTally.PERIOD_MS * 3 + 1000) == null
                && tally.drain(WakeTally.PERIOD_MS * 4 + 1) != null);
        List<String> o6 = new ArrayList<>();
        book(new Clock(t0), o6).eveil(Num.of(Key.E1, 4), Num.of(Key.E2, 3), Num.of(Key.OK, 1));
        expect("21. ligne EVEIL du livre", o6.get(0).contains(" EVEIL ok e1=4 e2=3 ok=1"));

        System.out.println(failures == 0 ? "AttemptBookCheck OK" : "AttemptBookCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static String rejectedCode(Code code) {
        List<String> o = new ArrayList<>();
        book(new Clock(1795428000000L), o).rejected(Source.BOUTON, code);
        return o.get(0);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
