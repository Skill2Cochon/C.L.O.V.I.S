package app.jarvis.pocket;

/**
 * Banc PC (java pur) de {@link VoiceTrace} (1.28) : trace des durées de la voix. usage : VoiceTraceCheck
 */
public final class VoiceTraceCheck {
    private static final String PAGE = VoiceTrace.VOICE_PAGE;
    private static final String SERVICE = VoiceTrace.VOICE_SERVICE;
    private static int failures;

    public static void main(String[] args) {
        formats();
        linking();
        firstSoundAndDone();
        voices();
        forgotten();
        System.out.println(failures == 0 ? "VoiceTraceCheck OK" : "VoiceTraceCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-74s %s%n", label, ok ? "OK" : "ECHEC");
    }

    /** Uniquement des chiffres et des mots fixes. */
    private static boolean fixedWords(String line) {
        String rest = line.replaceAll("[0-9]", "");
        for (String word : new String[] {"trace n°", "parole demandée", "ms après la commande", "premier son",
                "ms après la demande de parole", "moteur prêt", "oui", "non", "parole", "ms", "voix", "page", "service",
                "morceaux", "morceau", "-"}) {
            rest = rest.replace(word, "");
        }
        return rest.replaceAll("[ :(),]", "").isEmpty();
    }

    private static void formats() {
        VoiceTrace t = new VoiceTrace();
        for (int i = 0; i < 11; i++) {
            t.onCommandSent(0);
            t.onSpeakRequested(PAGE, 0, true);
            t.onSpeechCut(PAGE);
        }
        t.onCommandSent(10000);
        String l1 = t.onSpeakRequested(PAGE, 11840, true);
        expect("format 1 exact", "trace n° 12 : parole demandée 1840 ms après la commande (voix page)".equals(l1));
        String l2 = t.onFirstSound(PAGE, 12150);
        expect("format 2 exact", "trace n° 12 : premier son 310 ms après la demande de parole (voix page, moteur prêt oui)"
                .equals(l2));
        String l3 = t.onSpeechDone(PAGE, 16350, 2);
        expect("format 3 exact", "trace n° 12 : parole 4200 ms (voix page, 2 morceaux)".equals(l3));
        expect("chaque ligne : chiffres et mots fixes seulement", fixedWords(l1) && fixedWords(l2) && fixedWords(l3));
        VoiceTrace cold = new VoiceTrace();
        cold.onSpeakRequested(SERVICE, 500, false);
        String noLink = cold.onFirstSound(SERVICE, 900);
        expect("moteur pas prêt et sans commande : « - » et « non »",
                "trace n° - : premier son 400 ms après la demande de parole (voix service, moteur prêt non)".equals(noLink)
                        && fixedWords(noLink));
        expect("un seul morceau : « 1 morceau »", "trace n° - : parole 100 ms (voix service, 1 morceau)"
                .equals(cold.onSpeechDone(SERVICE, 1000, 1)));
    }

    private static void linking() {
        VoiceTrace t = new VoiceTrace();
        expect("demande sans commande : pas de ligne 1", t.onSpeakRequested(PAGE, 100, true) == null);
        expect("demande sans commande : n° « - »", t.onFirstSound(PAGE, 200).startsWith("trace n° - :"));
        t.onCommandSent(1000);
        expect("commande 1 : ligne 1", t.onSpeakRequested(PAGE, 1500, true).startsWith("trace n° 1 :"));
        expect("deuxième demande dans les 120 s : pas de ligne 1", t.onSpeakRequested(PAGE, 5000, true) == null);
        expect("deuxième demande : même n°", t.onFirstSound(PAGE, 5100).startsWith("trace n° 1 :"));
        t.onCommandSent(10000);
        expect("le n° avance", t.onSpeakRequested(PAGE, 10500, true).startsWith("trace n° 2 :"));
        VoiceTrace late = new VoiceTrace();
        late.onCommandSent(0);
        expect("demande à 120 001 ms : pas de ligne 1", late.onSpeakRequested(PAGE, 120001, true) == null);
        expect("demande à 120 001 ms : n° « - »", late.onFirstSound(PAGE, 120100).startsWith("trace n° - :"));
        VoiceTrace edge = new VoiceTrace();
        edge.onCommandSent(0);
        expect("demande à 120 000 ms pile : rattachée", edge.onSpeakRequested(PAGE, 120000, true) != null);
        VoiceTrace negative = new VoiceTrace();
        negative.onCommandSent(1000);
        expect("délai négatif : 0", negative.onSpeakRequested(PAGE, 900, true).contains("demandée 0 ms"));
    }

    private static void firstSoundAndDone() {
        VoiceTrace t = new VoiceTrace();
        t.onCommandSent(0);
        t.onSpeakRequested(PAGE, 100, true);
        expect("ligne 2 une fois", t.onFirstSound(PAGE, 200) != null);
        expect("deuxième premier son : null", t.onFirstSound(PAGE, 300) == null);
        expect("fin : ligne 3", t.onSpeechDone(PAGE, 900, 1) != null);
        expect("fin répétée : null (état effacé)", t.onSpeechDone(PAGE, 1000, 1) == null);
        t.onSpeakRequested(PAGE, 2000, true);
        expect("fin sans premier son : null", t.onSpeechDone(PAGE, 2500, 1) == null);
        t.onFirstSound(PAGE, 2600);
        t.onSpeechCut(PAGE);
        expect("coupure : pas de ligne 3", t.onSpeechDone(PAGE, 3000, 1) == null);
        expect("coupure : pas de premier son ensuite", t.onFirstSound(PAGE, 3100) == null);
        t.onSpeakRequested(PAGE, 4000, true);
        t.onFirstSound(PAGE, 4100);
        t.onSpeakRequested(PAGE, 5000, false);
        String replaced = t.onFirstSound(PAGE, 5300);
        expect("nouvelle demande sur la même voix : remplace l'ancienne", replaced != null
                && replaced.contains("premier son 300 ms") && replaced.contains("moteur prêt non"));
    }

    private static void voices() {
        VoiceTrace t = new VoiceTrace();
        t.onCommandSent(0);
        t.onSpeakRequested(PAGE, 100, true);
        t.onSpeakRequested(SERVICE, 200, true);
        t.onFirstSound(PAGE, 300);
        t.onSpeechCut(SERVICE);
        expect("voix page et service indépendantes", t.onSpeechDone(PAGE, 800, 1) != null
                && t.onFirstSound(SERVICE, 900) == null);
        expect("voix inconnue : null partout", t.onSpeakRequested("autre", 100, true) == null
                && t.onFirstSound("autre", 200) == null && t.onSpeechDone("autre", 300, 1) == null
                && t.onSpeakRequested(null, 100, true) == null);
        t.onSpeechCut(null);
        expect("étiquette du journal", "JarvisWake".equals(VoiceTrace.TAG) && VoiceTrace.LINK_MS == 120000);
    }

    /** Relecture 1.28 : une commande muette (arrêt, nouvelle capture) ne capte plus la parole suivante. */
    private static void forgotten() {
        VoiceTrace t = new VoiceTrace();
        t.onCommandSent(1000);
        t.forgetCommand();
        expect("commande oubliée : pas de ligne 1", t.onSpeakRequested(SERVICE, 5000, true) == null);
        expect("commande oubliée : n° « - »", t.onFirstSound(SERVICE, 5100).startsWith("trace n° - :"));
        t.onCommandSent(9000);
        String next = t.onSpeakRequested(PAGE, 9400, true);
        expect("commande suivante : ligne 1, n° 2, 400 ms", next != null && next.startsWith("trace n° 2 :")
                && next.contains("demandée 400 ms"));
        VoiceTrace ongoing = new VoiceTrace();
        ongoing.onCommandSent(0);
        ongoing.onSpeakRequested(PAGE, 100, true);
        ongoing.forgetCommand();
        String first = ongoing.onFirstSound(PAGE, 300);
        expect("parole déjà demandée : garde son n° après l'oubli", first != null && first.startsWith("trace n° 1 :"));
    }
}
