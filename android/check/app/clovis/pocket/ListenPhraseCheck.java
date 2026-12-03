package app.clovis.pocket;

/** Banc d'essai PC de {@link ListenPhrase} : phrases de démarrage et d'arrêt, normalisées, en égalité stricte. */
public final class ListenPhraseCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        normalize();
        start();
        stop();
        System.out.println(failures == 0 ? "ListenPhraseCheck OK (" + cases + " cas)"
                : "ListenPhraseCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void normalize() {
        expect("normalise : casse, accents, ponctuation",
                "arrete l ecoute".equals(ListenPhrase.normalize("  Arrête l'écoute !  ")));
        expect("normalise : apostrophe typographique", "arrete l ecoute".equals(ListenPhrase.normalize("arrête l’écoute")));
        expect("normalise : null -> vide", "".equals(ListenPhrase.normalize(null)));
        expect("normalise : espaces multiples", "a b".equals(ListenPhrase.normalize("a   \t b")));
    }

    private static void start() {
        String[] yes = {"écoute la conversation", "Écoute notre conversation", "écoute cette conversation",
                "Jarvis, écoute la conversation", "hey Jarvis écoute la conversation",
                "ÉCOUTE LA CONVERSATION !",
                // 1.71 : vocabulaire fermé (cahier L2-a)
                "Hey Jarvis, commence une écoute silencieuse pour une réunion",
                "commencer une écoute silencieuse pour une réunion", "écoute ma réunion",
                "lance l'écoute pour ma réunion", "écoute la réunion s'il te plaît",
                "démarre l'écoute de la conversation", "écoute silencieuse",
                "commence une écoute silencieuse pour la réunion", "Écoute silencieuse.",
                // dictée réaliste : majuscules, ponctuation, apostrophes droites et courbes
                "Hey Jarvis, écoute la réunion, s'il te plaît.", "Hey Jarvis, écoute la réunion, s’il te plaît !",
                "JARVIS : LANCE L’ÉCOUTE POUR MA RÉUNION", "  hey   jarvis...  écoute   cette réunion  ",
                "Commence l'écoute muette de la réunion",
                "écouter la réunion", "démarrer l’écoute de cette conversation",
                // 1.71 : verbe de départ + « écoute » suffit, sans objet ni qualité
                "lance l'écoute", "commence l'écoute", "démarre l'écoute", "lancer l'écoute", "commencer l'écoute",
                "démarrer l'écoute", "lance l'écoute, s'il te plaît", "Hey Jarvis, lance l'écoute",
                "hey Jarvis commence l'écoute s'il te plaît", "Jarvis, démarre l’écoute !",
                // 1.71 : « silence » est une qualité SEULEMENT juste après « en » ; « écoute en silence » date de la 1.36
                "écoute en silence", "Écoute en silence.", "écoute ma discussion en silence",
                "écoute la réunion en silence", "Hey Jarvis, écoute en silence", "écoute en silence s'il te plaît",
                // 1.96 : parité anglaise (réunion, conversation, écoute silencieuse)
                "listen to the meeting", "Hey Jarvis, listen to our conversation", "listen to this discussion please",
                "transcribe the meeting", "transcribe our conversation", "start listening", "begin listening",
                "start transcription", "start silent listening", "listen quietly", "listen silently"};
        for (String s : yes) {
            expect("démarrage accepté : " + s, ListenPhrase.isStart(s));
        }
        String[] no = {"", "écoute", "écoute s'il te plaît", "écoute la musique", "écoute la conversation de la table d'à côté",
                "n'écoute pas la conversation", "peux-tu écouter la conversation", "arrête l'écoute", "bonjour",
                // 1.71 : refus prioritaires et hors vocabulaire
                "écoute-moi", "écoute l'appel", "lance l'écoute de l'appel", "lance l'écoute de la musique",
                "ne lance pas l'écoute", "écoute la réunion demain",
                "écoute, la réunion est annulée", "écoute mon topo", "lance la réunion",
                "écoute la réunion de la réunion de la réunion de",
                "Hey Jarvis, écoute l'appel téléphonique", "écoute la réunion par téléphone",
                "écoute la réunion de l'appel", "écoute la réunion hier", "écoute la radio en silence",
                "écoute le podcast", "ne m'écoute pas en silence", "écoute la réunion jamais",
                "arrête l'écoute de la réunion", "stop écoute silencieuse", "fin de l'écoute de la réunion",
                "hey Jarvis jarvis écoute la réunion", "Jarvis stop", "écoute la réunion, quelle heure est-il",
                "écoute la réunion si tu peux", "écoute ma réunion et ma conversation 1",
                // 1.71 (relecture C4) : « silence » est un ordre de silence, jamais une qualité d'écoute
                "écoute, silence", "écoute silence", "silence", "écoute silence s'il te plaît",
                "Hey Jarvis, écoute, silence", "en silence", "écoute en silence silence", "écoute silence en silence",
                "écoute la réunion silence",
                // 1.96 : refus anglais (appel, musique, négation, question, hors vocabulaire)
                "listen to me", "listen to the music", "listen to the phone call", "don't listen to the meeting",
                "do not start listening", "listen to the briefing", "can you listen to the meeting",
                "stop listening to the meeting", "listen to the meeting tomorrow"};
        for (String s : no) {
            expect("démarrage refusé : « " + s + " »", !ListenPhrase.isStart(s));
        }
        expect("démarrage : null refusé", !ListenPhrase.isStart(null));
        expect("démarrage : 8 mots acceptés", ListenPhrase.isStart("écoute la réunion de la conversation pour ma"));
        expect("démarrage : 9 mots refusés (vocabulaire seul)",
                !ListenPhrase.isStart("écoute la réunion de la conversation pour ma de"));
        expect("démarrage : texte démesuré refusé", !ListenPhrase.isStart(
                "écoute la réunion " + "a".repeat(100000)) && !ListenPhrase.isStart(" ".repeat(100000) + "écoute ma réunion"));
    }

    private static void stop() {
        String[] yes = {"arrête l'écoute", "Arrête d'écouter", "fin de l'écoute", "stop écoute", "Jarvis, stop",
                "hey Jarvis stop", "Jarvis arrête l'écoute", "ARRÊTE L'ÉCOUTE.",
                "stop listening", "Hey Jarvis, stop listening", "end listening", "stop transcription",
                "end transcription", "finish listening"};
        for (String s : yes) {
            expect("arrêt accepté : " + s, ListenPhrase.isStop(s));
        }
        String[] no = {"", "stop", "arrête", "arrête la musique", "arrête l'écoute de la radio", "ne t'arrête pas",
                "écoute la conversation", "Jarvis quelle heure est-il", "stop écoute demain"};
        for (String s : no) {
            expect("arrêt refusé : « " + s + " »", !ListenPhrase.isStop(s));
        }
        expect("arrêt : null refusé", !ListenPhrase.isStop(null));
        expect("démarrage et arrêt disjoints", !ListenPhrase.isStop("écoute la conversation")
                && !ListenPhrase.isStart("arrête l'écoute"));
    }
}
