package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Banc PC (java pur) de {@link MediaRules} : choix de la session (lecture d'abord, puis paquet préféré, puis la plus
 * récente), état Android -> chaîne du contrat, actions, bornes des champs, classes d'app du journal.
 */
public final class MediaRulesCheck {
    private static int failures;
    private static int cases;

    private static MediaRules.Candidate c(String pkg, int state) {
        return new MediaRules.Candidate(pkg, state);
    }

    public static void main(String[] args) {
        String yt = MediaRules.DEFAULT_PACKAGE;
        // --- état -> chaîne
        for (int s : new int[] {3, 4, 5, 6, 9, 10, 11}) {
            expect("état " + s + " = playing", "playing".equals(MediaRules.stateName(s)));
        }
        expect("état 2 = paused", "paused".equals(MediaRules.stateName(2)));
        for (int s : new int[] {0, 1, 7, 8, 99, -1}) {
            expect("état " + s + " = stopped", "stopped".equals(MediaRules.stateName(s)));
        }
        // --- choix de session
        expect("aucune candidate : -1", MediaRules.pick(new ArrayList<>(), yt) == -1 && MediaRules.pick(null, yt) == -1);
        expect("une seule : 0", MediaRules.pick(Arrays.asList(c("a.b", 2)), yt) == 0);
        expect("la lecture d'abord, même après le paquet préféré",
                MediaRules.pick(Arrays.asList(c(yt, 2), c("x.y", 3)), yt) == 1);
        expect("deux en lecture : la plus récente (première)",
                MediaRules.pick(Arrays.asList(c("x.y", 3), c("z.w", 3)), yt) == 0);
        expect("rien en lecture : le paquet préféré",
                MediaRules.pick(Arrays.asList(c("x.y", 2), c(yt, 2), c("z.w", 1)), yt) == 1);
        expect("rien en lecture, préféré absent : la plus récente",
                MediaRules.pick(Arrays.asList(c("x.y", 2), c("z.w", 1)), yt) == 0);
        expect("préféré vide : la plus récente", MediaRules.pick(Arrays.asList(c("x.y", 2), c(yt, 2)), "") == 0);
        expect("paquet nul d'une session : traité comme vide", MediaRules.pick(Arrays.asList(c(null, 2)), yt) == 0);
        expect("firstOf : paquet présent", MediaRules.firstOf(Arrays.asList(c("x.y", 3), c(yt, 2)), yt) == 1);
        expect("firstOf : absent -> -1", MediaRules.firstOf(Arrays.asList(c("x.y", 3)), yt) == -1
                && MediaRules.firstOf(null, yt) == -1 && MediaRules.firstOf(Arrays.asList(c("x.y", 3)), "") == -1);
        // --- actions
        for (String a : Arrays.asList("play", "pause", "toggle", "next", "previous")) {
            expect("action permise : " + a, MediaRules.actionAllowed(a));
        }
        for (String a : Arrays.asList("", "stop", "PLAY", "seek", "next ")) {
            expect("action refusée : (" + a + ")", !MediaRules.actionAllowed(a));
        }
        expect("action nulle refusée", !MediaRules.actionAllowed(null));
        expect("état après play/pause", "playing".equals(MediaRules.stateAfter("play", "paused"))
                && "paused".equals(MediaRules.stateAfter("pause", "playing")));
        expect("état après toggle", "paused".equals(MediaRules.stateAfter("toggle", "playing"))
                && "playing".equals(MediaRules.stateAfter("toggle", "paused"))
                && "playing".equals(MediaRules.stateAfter("toggle", "stopped")));
        expect("suivant et précédent gardent l'état lu",
                "paused".equals(MediaRules.stateAfter("next", "paused"))
                && "playing".equals(MediaRules.stateAfter("previous", "playing")));
        expect("toggle : pause seulement si ça joue", MediaRules.toggleMeansPause("playing")
                && !MediaRules.toggleMeansPause("paused") && !MediaRules.toggleMeansPause("stopped"));
        expect("session à l'arrêt : pause, suivant, précédent refusés",
                MediaRules.refusesOnStopped("pause", "stopped") && MediaRules.refusesOnStopped("next", "stopped")
                && MediaRules.refusesOnStopped("previous", "stopped"));
        expect("session à l'arrêt : lecture et toggle permis, rien refusé hors arrêt",
                !MediaRules.refusesOnStopped("play", "stopped") && !MediaRules.refusesOnStopped("toggle", "stopped")
                && !MediaRules.refusesOnStopped("pause", "playing") && !MediaRules.refusesOnStopped("next", "paused")
                && !MediaRules.refusesOnStopped("pause", "paused"));
        expect("états ERROR 7 et NONE 0 comptent comme arrêt",
                MediaRules.refusesOnStopped("pause", MediaRules.stateName(7))
                && MediaRules.refusesOnStopped("next", MediaRules.stateName(0)));
        // --- durées
        expect("secondes : arrondi bas, inconnu et négatif -> 0", MediaRules.seconds(1999) == 1
                && MediaRules.seconds(0) == 0 && MediaRules.seconds(-1) == 0 && MediaRules.seconds(61_000) == 61);
        expect("secondes : borné à l'entier", MediaRules.seconds(Long.MAX_VALUE) == Integer.MAX_VALUE);
        expect("position extrapolée en lecture seulement",
                MediaRules.extrapolate(10_000, 1_000, 3_000, 1f, true) == 12_000
                && MediaRules.extrapolate(10_000, 1_000, 3_000, 1f, false) == 10_000
                && MediaRules.extrapolate(-1, 1_000, 3_000, 1f, true) == -1
                && MediaRules.extrapolate(10_000, 0, 3_000, 1f, true) == 10_000
                && MediaRules.extrapolate(10_000, 5_000, 3_000, 1f, true) == 10_000
                && MediaRules.extrapolate(10_000, 1_000, 3_000, 2f, true) == 14_000);
        // --- classes d'app
        expect("classes d'app", "ytmusic".equals(MediaRules.appClass(yt))
                && "spotify".equals(MediaRules.appClass("com.spotify.music"))
                && "autre".equals(MediaRules.appClass("org.exemple.lecteur"))
                && "aucune".equals(MediaRules.appClass("")) && "aucune".equals(MediaRules.appClass(null)));
        // --- bornes des champs
        expect("recherche : 1 caractère", MediaRules.queryOk("a"));
        expect("recherche : 200 caractères", MediaRules.queryOk("x".repeat(200)));
        expect("recherche : 201 caractères refusés", !MediaRules.queryOk("x".repeat(201)));
        expect("recherche : vide, blanche, nulle refusées", !MediaRules.queryOk("") && !MediaRules.queryOk("   ")
                && !MediaRules.queryOk(null));
        expect("recherche : contrôle refusé (\\n, \\u0000, \\t)", !MediaRules.queryOk("a\nb") && !MediaRules.queryOk("a\u0000")
                && !MediaRules.queryOk("a\tb"));
        expect("recherche : accents et emoji comptés en caractères",
                MediaRules.queryOk("é".repeat(200)) && MediaRules.queryOk("😀".repeat(200))
                && !MediaRules.queryOk("😀".repeat(201)));
        expect("étiquette : 0 à 40", MediaRules.labelOk("") && MediaRules.labelOk("x".repeat(40))
                && !MediaRules.labelOk("x".repeat(41)) && !MediaRules.labelOk(null) && !MediaRules.labelOk("a\nb"));
        expect("paquet : vide ou bien formé", MediaRules.packageOk("") && MediaRules.packageOk(yt)
                && MediaRules.packageOk("app.essai") && MediaRules.packageOk("com.a_b.c9"));
        expect("paquet : mal formé refusé", !MediaRules.packageOk("monpaquet") && !MediaRules.packageOk("a..b")
                && !MediaRules.packageOk("1a.b") && !MediaRules.packageOk("a.b c") && !MediaRules.packageOk("a.b/c")
                && !MediaRules.packageOk(null) && !MediaRules.packageOk("a." + "x".repeat(260)));
        expect("paquet visé : défaut YouTube Music", yt.equals(MediaRules.targetPackage(""))
                && yt.equals(MediaRules.targetPackage(null)) && "x.y".equals(MediaRules.targetPackage("x.y")));
        // --- voie session de la recherche (1.57, D4)
        expect("session : bit 2048 présent -> voie session",
                MediaRules.useSessionSearch(2048L, false) && MediaRules.useSessionSearch(2048L | 4L | 2L, false));
        expect("session : bit absent, déverrouillé -> voie intention",
                !MediaRules.useSessionSearch(0L, false) && !MediaRules.useSessionSearch(4L | 2L | 1024L, false));
        expect("session : bit absent, verrouillé -> reste la session (aucune régression)",
                MediaRules.useSessionSearch(0L, true) && MediaRules.useSessionSearch(4L, true));
        expect("session : constante = PlaybackState.ACTION_PLAY_FROM_SEARCH", MediaRules.ACTION_PLAY_FROM_SEARCH == (1L << 11));
        List<String> states = MediaRules.STATES;
        expect("énumérations du contrat", states.equals(Arrays.asList("playing", "paused", "stopped", "none"))
                && MediaRules.ACTIONS.equals(Arrays.asList("play", "pause", "toggle", "next", "previous"))
                && MediaRules.VIAS.equals(Arrays.asList("session", "intent", "default")));
        // 1.61 (D3) : la touche Lecture n'accepte que « play »
        expect("keyAllowed : play oui", MediaRules.keyAllowed("play"));
        expect("keyAllowed : pause, next, previous, toggle, vide, PLAY, nul non", !MediaRules.keyAllowed("pause")
                && !MediaRules.keyAllowed("next") && !MediaRules.keyAllowed("previous") && !MediaRules.keyAllowed("toggle")
                && !MediaRules.keyAllowed("") && !MediaRules.keyAllowed("PLAY") && !MediaRules.keyAllowed(null));
        System.out.println(failures == 0 ? "MediaRulesCheck OK (" + cases + " cas)" : "MediaRulesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }
}
