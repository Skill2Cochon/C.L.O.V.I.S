package app.jarvis.pocket;

import app.jarvis.pocket.TopoPlayState.Mode;

/** Banc PC de {@link TopoPlayState} (1.51) : repos, lecture, pause (cause), fin, arrêt ; position et temps écouté. */
public final class TopoPlayStateCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        TopoPlayState rest = TopoPlayState.rest(0);
        expect("repos au départ", rest.mode == Mode.REST && !rest.playing() && !rest.active());
        TopoPlayState play = rest.start(40, 1_000);
        expect("lecture depuis 40 s", play.mode == Mode.PLAY && play.positionS == 40 && play.playing() && play.active());
        TopoPlayState tick = play.tick(52, 13_000);
        expect("la position avance, 12 s écoutées", tick.positionS == 52 && tick.listenedS() == 12);
        TopoPlayState paused = tick.pause(TopoPlayState.CAUSE_CALL, 53, 14_000);
        expect("pause appel : position et cause gardées", paused.mode == Mode.PAUSE && paused.cause.equals("appel")
                && paused.positionS == 53 && paused.listenedS() == 13);
        expect("durée de la pause", paused.pausedMs(14_000 + 90_000L) == 90_000L);
        TopoPlayState back = paused.resume(104_000);
        expect("reprise : même position, cause effacée", back.mode == Mode.PLAY && back.positionS == 53 && back.cause.isEmpty());
        expect("la pause n'est pas comptée comme écoutée", back.tick(63, 114_000).listenedS() == 23);
        TopoPlayState done = back.tick(300, 104_000 + 5_000).end(110_000);
        expect("fin : position remise à 0", done.mode == Mode.END && done.positionS == 0 && !done.active());
        expect("rejouable après la fin depuis 0", done.start(0, 200_000).playing());
        TopoPlayState stopped = tick.stop(60, 20_000);
        expect("arrêt en lecture : position gardée", stopped.mode == Mode.STOP && stopped.positionS == 60 && !stopped.active());
        expect("arrêt depuis la pause", paused.stop(53, 30_000).mode == Mode.STOP);
        expect("reprise après arrêt à la demande", stopped.start(stopped.positionS, 40_000).positionS == 60);
        // Transitions interdites : sans effet
        expect("pause hors lecture : inchangée", rest.pause("appui", 0, 1).mode == Mode.REST
                && stopped.pause("appui", 0, 1).mode == Mode.STOP);
        expect("reprise hors pause : inchangée", play.resume(2_000).mode == Mode.PLAY && rest.resume(1).mode == Mode.REST);
        expect("fin hors lecture : inchangée", paused.end(1).mode == Mode.PAUSE && rest.end(1).mode == Mode.REST);
        expect("tick hors lecture : inchangé", paused.tick(99, 20_000).positionS == 53);
        expect("arrêt au repos : inchangé", rest.stop(0, 1).mode == Mode.REST);
        expect("position négative ramenée à 0", rest.start(-5, 0).positionS == 0);
        expect("cause inconnue ramenée à 'appui'", tick.pause("inconnue", 5, 1).cause.equals("appui"));
        expect("durée écoutée jamais négative (horloge reculée)", play.tick(41, 500).listenedS() == 0);
        expect("causes connues", TopoPlayState.known("voix") && TopoPlayState.known("appui") && TopoPlayState.known("appel")
                && TopoPlayState.known("focus") && TopoPlayState.known("jarvis") && TopoPlayState.known("bruit")
                && TopoPlayState.known("notification") && !TopoPlayState.known("alarme"));
        // 1.61 : hold, la pause rendue définitive
        TopoPlayState held = paused.hold(TopoPlayState.CAUSE_VOICE, 99_000L);
        expect("hold depuis PAUSE : cause changée, position, temps écouté et début de pause gardés",
                held.mode == Mode.PAUSE && held.cause.equals("voix") && held.positionS == paused.positionS
                && held.listenedMs == paused.listenedMs && held.sinceMs == paused.sinceMs);
        expect("hold : toujours en pause (pas de reprise)", held.paused() && !held.playing());
        expect("hold depuis PLAY : inchangé", tick.hold("voix", 50_000L) == tick);
        expect("hold depuis REST : inchangé", rest.hold("voix", 50_000L) == rest);
        expect("hold depuis END : inchangé", done.hold("voix", 50_000L) == done);
        expect("hold depuis STOP : inchangé", stopped.hold("voix", 50_000L) == stopped);
        expect("hold, cause inconnue : repli sur « appui »", paused.hold("alarme", 1L).cause.equals("appui"));
        // onSilence : l'ancien chemin (resume puis pause) et hold donnent la même pause
        TopoPlayState jarvisPause = tick.pause(TopoPlayState.CAUSE_JARVIS, 52, 14_000);
        TopoPlayState before = jarvisPause.resume(20_000).pause(TopoPlayState.CAUSE_PRESS, jarvisPause.positionS, 20_000);
        TopoPlayState after = jarvisPause.hold(TopoPlayState.CAUSE_PRESS, 20_000);
        expect("onSilence : même mode, cause, position et temps écouté qu'avant",
                before.mode == after.mode && before.cause.equals(after.cause) && before.positionS == after.positionS
                && before.listenedMs == after.listenedMs);
        // 1.61 (relecture) : silence pendant une pause « focus » ou « appel » : la pause devient « appui », jamais reprise seule
        TopoPlayState focusPause = tick.pause(TopoPlayState.CAUSE_FOCUS, 52, 14_000);
        TopoPlayState callPause = tick.pause(TopoPlayState.CAUSE_CALL, 52, 14_000);
        TopoPlayState focusHeld = focusPause.hold(TopoPlayState.CAUSE_PRESS, 20_000);
        TopoPlayState callHeld = callPause.hold(TopoPlayState.CAUSE_PRESS, 20_000);
        expect("silence sur pause focus ou appel : visée par onSilence, puis plus de reprise seule",
                TopoGate.pauseBecomesFinal(focusPause.cause) && TopoGate.pauseBecomesFinal(callPause.cause)
                && TopoGate.autoResumes(focusPause.cause, 1_000L) && TopoGate.autoResumes(callPause.cause, 1_000L)
                && focusHeld.cause.equals("appui") && callHeld.cause.equals("appui")
                && !TopoGate.autoResumes(focusHeld.cause, 1_000L) && !TopoGate.autoResumes(callHeld.cause, 1_000L)
                && focusHeld.positionS == focusPause.positionS && callHeld.sinceMs == callPause.sinceMs);
        System.out.println(failures == 0 ? "TopoPlayStateCheck OK (" + cases + " cas)"
                : "TopoPlayStateCheck : " + failures + " échec(s)");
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
