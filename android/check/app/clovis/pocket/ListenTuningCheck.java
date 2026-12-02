package app.clovis.pocket;

/** Banc d'essai PC de {@link ListenTuning} : cohérence des constantes que les essais C1 à C5 pourront changer. */
public final class ListenTuningCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        expect("bloc : 1 280 échantillons à 16 kHz = 80 ms",
                ListenTuning.BLOCK_SAMPLES * 1000 / ListenTuning.SAMPLE_RATE_HZ == ListenTuning.BLOCK_MS);
        expect("durée de tranche : 60 s", ListenTuning.MAX_SLICE_MS == 60000);
        expect("tranche d'appel plus courte que celle de la pièce",
                ListenTuning.CALL_MIN_SLICE_MS < ListenTuning.ROOM_MIN_SLICE_MS);
        expect("minimums sous le maximum", ListenTuning.ROOM_MIN_SLICE_MS < ListenTuning.MAX_SLICE_MS);
        expect("seuil de niveau 1 000 (essai C1)", ListenTuning.LEVEL_THRESHOLD == 1000);
        expect("source d'appel : VOICE_RECOGNITION", "VOICE_RECOGNITION".equals(ListenTuning.CALL_AUDIO_SOURCE));
        expect("source de la pièce : VOICE_RECOGNITION", "VOICE_RECOGNITION".equals(ListenTuning.ROOM_AUDIO_SOURCE));
        expect("aucune annulation d'écho en appel", !ListenTuning.CALL_ECHO_CANCEL);
        expect("micro du haut préféré à l'écouteur", ListenTuning.CALL_PREFER_TOP_MIC_ON_EARPIECE);
        expect("pause de coupure 700 ms, parole minimale 1 s",
                ListenTuning.PAUSE_CUT_MS == 700 && ListenTuning.MIN_SPEECH_MS == 1000);
        expect("queue d'appel (1.46) : calculée dès 240 ms de parole, soit 3 blocs, sous la parole minimale",
                ListenTuning.CALL_TAIL_MIN_SPEECH_MS == 240 && ListenTuning.CALL_TAIL_MIN_SPEECH_MS % ListenTuning.BLOCK_MS == 0
                        && ListenTuning.CALL_TAIL_MIN_SPEECH_MS < ListenTuning.MIN_SPEECH_MS);
        expect("appel, tranche pauvre en parole : coupée après 20 s de calme d'affilée (blocs entiers, sous le plafond)",
                ListenTuning.CALL_POOR_PAUSE_MS == 20000 && ListenTuning.CALL_POOR_PAUSE_MS % ListenTuning.BLOCK_MS == 0
                        && ListenTuning.CALL_POOR_PAUSE_MS > ListenTuning.CALL_MIN_SLICE_MS
                        && ListenTuning.CALL_POOR_PAUSE_MS < ListenTuning.MAX_SLICE_MS);
        expect("seuils de parole 350 et facteur 3",
                ListenTuning.SPEECH_FLOOR_RMS == 350 && ListenTuning.SPEECH_NOISE_FACTOR == 3);
        expect("file : une tranche en attente", ListenTuning.MAX_PENDING_SLICES == 1);
        expect("texte envoyé : 4 000 caractères", ListenTuning.MAX_TEXT_CHARS == 4000);
        expect("délais : confirmation 60 s, armement 2 s, battement 30 s",
                ListenTuning.CONFIRM_TIMEOUT_MS == 60000 && ListenTuning.ARMING_TIMEOUT_MS == 2000
                        && ListenTuning.PING_INTERVAL_MS == 30000);
        expect("batterie 15 %, chaleur SEVERE (3)",
                ListenTuning.BATTERY_STOP_PCT == 15 && ListenTuning.THERMAL_STOP_STATUS == 3);
        expect("fenêtre de la phrase d'arrêt : 3 s", ListenTuning.STOP_WINDOW_MS == 3000);
        System.out.println(failures == 0 ? "ListenTuningCheck OK (" + cases + " cas)"
                : "ListenTuningCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
