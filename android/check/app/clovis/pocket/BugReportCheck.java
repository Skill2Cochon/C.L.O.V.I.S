package app.clovis.pocket;

import java.util.Arrays;

/** Banc du rapport de problème : aucun contenu privé, aucune adresse trop longue. */
public final class BugReportCheck {
    private static int done;

    private BugReportCheck() {
    }

    private static void expect(String name, boolean ok) {
        if (!ok) {
            throw new AssertionError(name);
        }
        done++;
    }

    public static void main(String[] args) {
        crashTexts();
        serverLines();
        report();
        urls();
        System.out.println("BugReportCheck : " + done + " contrôles réussis");
    }

    private static void crashTexts() {
        Throwable inner = new IllegalStateException("message de Paul");
        Throwable outer = new RuntimeException("numéro 0000", inner);
        String text = CrashText.of(outer);
        expect("type", text.startsWith("java.lang.RuntimeException\n"));
        expect("cause", text.contains("cause : java.lang.IllegalStateException"));
        expect("jamais le message", !text.contains("Paul") && !text.contains("0000"));
        expect("pile", text.contains("BugReportCheck.crashTexts:"));
        StackTraceElement[] many = new StackTraceElement[500];
        Arrays.fill(many, new StackTraceElement("a.B", "c", "B.java", 1));
        outer.setStackTrace(many);
        expect("pile bornée", CrashText.of(outer).split("a\\.B\\.c:1", -1).length - 1 == CrashText.MAX_FRAMES);
        expect("nul", CrashText.of(null).isEmpty());
    }

    private static void serverLines() {
        String kept = CrashText.server(Arrays.asList(
                "2026-12-01 20:00:00 ERROR clovis : exception non rattrapée : KeyError [server.py:12 do_POST > agent.py:3 run]",
                "2026-12-01 20:00:01 INFO clovis : texte privé de Paul [secret]",
                "ValueError [server.py:1 f] puis un texte", null, ""));
        expect("forme attendue gardée", kept.equals("KeyError [server.py:12 do_POST > agent.py:3 run]"));
        String[] flood = new String[50];
        Arrays.fill(flood, "OSError [a.py:1 f]");
        expect("borné", CrashText.server(Arrays.asList(flood)).split("\n").length == CrashText.MAX_SERVER_LINES);
        expect("chemin refusé", CrashText.server(Arrays.asList("OSError [/data/user/x.py:1 f]")).isEmpty());
    }

    private static void report() {
        BugReport.Facts facts = new BugReport.Facts();
        String empty = BugReport.text(facts);
        expect("champs absents", empty.contains("- Android : ?") && !empty.contains("Erreurs du serveur"));
        facts.model = "X`1\n## faux titre";
        facts.crash = "a\n```\nb";
        String text = BugReport.text(facts);
        expect("pas de ligne injectée", !text.contains("\n## faux titre"));
        expect("bloc jamais refermé avant l'heure", text.split("```", -1).length - 1 == 2);
    }

    private static void urls() {
        String base = "https://example.test/issues/new";
        String small = BugReport.issueUrl(base, "é & #1 + 2");
        expect("encodée", small.endsWith("body=%C3%A9%20%26%20%231%20%2B%202"));
        expect("courte : entière", !BugReport.isCut(base, "court"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            big.append("é😀");
        }
        String cut = BugReport.issueUrl(base, big.toString());
        expect("longue : bornée", cut.length() <= BugReport.MAX_URL && BugReport.isCut(base, big.toString()));
        expect("aucun caractère cassé", !cut.contains("%3F%3F"));
    }
}
