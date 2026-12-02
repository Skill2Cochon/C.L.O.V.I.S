package app.jarvis.pocket;

/**
 * Banc PC (java pur) de {@link FollowUpTiming} (1.27) : délai du journal et fenêtre du bip. usage : FollowUpTimingCheck
 */
public final class FollowUpTimingCheck {
    private static final long BEEP_MS = 120;
    private static final long CHUNK_MS = 80;
    private static int failures;

    public static void main(String[] args) {
        journal();
        keptFrom();
        beepIgnored();
        presenceBeep();
        System.out.println(failures == 0 ? "FollowUpTimingCheck OK" : "FollowUpTimingCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-74s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void presenceBeep() {
        expect("beepDelayMs : 40 ms après la fin de la parole", FollowUpTiming.beepDelayMs(5040, 5000) == 40);
        expect("beepDelayMs : pile à la fin", FollowUpTiming.beepDelayMs(5000, 5000) == 0);
        expect("beepDelayMs : fin de parole inconnue -> -1", FollowUpTiming.beepDelayMs(5040, -1) == -1);
        expect("beepDelayMs : bip impossible -> -1", FollowUpTiming.beepDelayMs(-1, 5000) == -1);
        expect("beepDelayMs : périmé -> -1", FollowUpTiming.beepDelayMs(5000 + FollowUpTiming.STALE_MS + 1, 5000) == -1);
        expect("beepDelayMs : exactement STALE_MS -> gardé", FollowUpTiming.beepDelayMs(5000 + FollowUpTiming.STALE_MS, 5000)
                == FollowUpTiming.STALE_MS);
        expect("beepDelayMs : bip avant la fin notée -> -1", FollowUpTiming.beepDelayMs(4900, 5000) == -1);
        String line = FollowUpTiming.beepLine(5040, 5000, 3000);
        expect("beepLine : délai et micro déjà ouvert", line.equals(
                "fenêtre « parle » : bip 40 ms après la fin de la parole (micro déjà ouvert oui)"));
        expect("beepLine : micro ouvert après la fin de la parole", FollowUpTiming.beepLine(5300, 5000, 5100)
                .endsWith("(micro déjà ouvert non)"));
        expect("beepLine : inconnu", FollowUpTiming.beepLine(5040, -1, 3000).contains("inconnue"));
        expect("beepLine : nombres seulement", line.replaceAll("[^0-9]", "").equals("40"));
    }

    private static void journal() {
        String held = FollowUpTiming.line(10000, "page", 10012, 8000);
        expect("micro tenu : « 12 ms … chemin page, micro déjà ouvert oui »", held.equals(
                "écoute de suite : micro prêt 12 ms après la fin de la parole (chemin page, micro déjà ouvert oui)"));
        String fresh = FollowUpTiming.line(10000, "service", 10230, 10230);
        expect("micro rouvert : « 230 ms … chemin service, micro déjà ouvert non »", fresh.equals(
                "écoute de suite : micro prêt 230 ms après la fin de la parole (chemin service, micro déjà ouvert non)"));
        expect("aucune fin de parole connue : délai inconnu", FollowUpTiming.line(-1, "page", 500, 400)
                .equals("écoute de suite : micro prêt (fin de la parole inconnue, chemin page)"));
        expect("fin de parole trop ancienne : délai inconnu", FollowUpTiming.line(0, "", FollowUpTiming.STALE_MS + 1, 1)
                .contains("inconnue, chemin ?"));
        FollowUpTiming t = new FollowUpTiming();
        t.onSpeechEnd(2000, FollowUpTiming.PATH_SERVICE);
        expect("instance : dernière fin et chemin gardés", t.speechEndAt() == 2000 && "service".equals(t.path())
                && t.line(2040, 100).contains("40 ms") && t.line(2040, 100).contains("ouvert oui"));
        String digitsOnly = held.replaceAll("[^0-9]", "");
        expect("journal : nombres seulement (aucun mot entendu)", digitsOnly.equals("12"));
    }

    private static void keptFrom() {
        expect("rien lu : premier échantillon = ouverture du micro", FollowUpTiming.keptFrom(500, 0) == 500);
        expect("déjà lu : fin de la dernière lecture", FollowUpTiming.keptFrom(500, 900) == 900);
    }

    /** Le bip démarre au plus tôt au début du flux gardé : aucun bloc qui contient bip + 150 ms d'écho ne compte. */
    private static void beepIgnored() {
        long grace = FollowUpTiming.beepGraceMs(1005, 1000, BEEP_MS);
        expect("fenêtre du bip = décalage 5 + max(400, 120 + 150) = 405 ms", grace == 405);
        boolean anyInside = false;
        for (long end = CHUNK_MS; end <= 2000; end += CHUNK_MS) {
            boolean counts = FollowUpTiming.pastBeep(end, CHUNK_MS, grace);
            boolean overlapsBeep = end - CHUNK_MS < grace;
            anyInside |= counts && overlapsBeep;
        }
        expect("aucun bloc qui chevauche le bip ne compte comme parole", !anyInside);
        // Relecture 1.27 (A3 / M2) : la queue du bip tardive (latence de sortie + entrée + écho) jusqu'à 400 ms après
        // son début ne compte pas comme parole (le probe : un bloc [280, 360] comptait avec 270 ms).
        expect("A3 : bloc [280, 360] (queue tardive du bip) : ignoré", !FollowUpTiming.pastBeep(360, CHUNK_MS, grace));
        expect("A3 : bloc [320, 400] : ignoré (au moins 400 ms après le début du bip)",
                !FollowUpTiming.pastBeep(400, CHUNK_MS, grace));
        expect("bloc [480, 560] : compte", FollowUpTiming.pastBeep(560, CHUNK_MS, grace));
        expect("bip lancé tard : fenêtre décalée d'autant", FollowUpTiming.beepGraceMs(1300, 1000, BEEP_MS) == 700);
        expect("bip lancé 120 ms avant le flux gardé (saut de fin de voix) : 400 - 120 = 280 ms",
                FollowUpTiming.beepGraceMs(1000, 1120, BEEP_MS) == 280);
        expect("bip très ancien : fenêtre nulle, jamais négative", FollowUpTiming.beepGraceMs(0, 5000, BEEP_MS) == 0);
        expect("A4 : « oui » vu en mots pendant le bip : compte comme parole (fin en 2,5 s, pas 8 s)",
                FollowUpTiming.wordsCountAsSpeech(280, false, true));
        expect("A4 : aucun mot : rien ne change", !FollowUpTiming.wordsCountAsSpeech(280, false, false));
        expect("A4 : parole déjà vue : la règle des mots ne relance rien", !FollowUpTiming.wordsCountAsSpeech(280, true, true));
        expect("A4 : autres captures (délai fixe) : règle inchangée", !FollowUpTiming.wordsCountAsSpeech(
                FollowUpTiming.DEFAULT_GRACE, false, true));
        expect("bip impossible : délai habituel de la capture (-1)", FollowUpTiming.beepGraceMs(-1, 1000, BEEP_MS)
                == FollowUpTiming.DEFAULT_GRACE);
        expect("écho : même marge que PresenceWindow (150 ms)", PresenceWindow.IGNORE_AFTER_BEEP_MS == 150);
    }
}
