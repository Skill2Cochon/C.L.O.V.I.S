package app.jarvis.pocket;

import android.util.Log;

import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Capture d'une commande (ou d'une réponse oui/non) sur l'AudioRecord de la veille : alimente la transcription et décide
 * de la fin d'après la parole détectée. Tourne sur le fil audio du service. Journal : causes et durées seulement.
 */
final class CommandCapture {
    /** Lecture bloquante d'un bloc complet ; faux si le micro est perdu ou si l'arrêt est demandé. */
    interface ChunkSource {
        boolean read(short[] chunk);
    }

    /** Réglages d'une capture. */
    static final class Spec {
        final String label;
        final long noSpeechMs;
        final long silenceMs;
        final long maxMs;
        final CommandTranscriber.Mode mode;
        /** Fin de phrase adaptative (1.28, {@link PhraseEnd}) ; faux = {@link #silenceMs} fixe (fenêtre oui/non). */
        final boolean adaptive;

        Spec(String label, long noSpeechMs, long silenceMs, long maxMs, CommandTranscriber.Mode mode,
                boolean adaptive) {
            this.label = label;
            this.noSpeechMs = noSpeechMs;
            this.silenceMs = silenceMs;
            this.maxMs = maxMs;
            this.mode = mode;
            this.adaptive = adaptive;
        }
    }

    /** Résultat d'une capture. */
    static final class Result {
        final String text;
        final String verdictText;
        final String cause;
        /** Plus petite confiance Vosk parmi les mots OUI de la grammaire (0 si indisponible). */
        final double yesConfidence;
        /** Calcul final encore à faire hors du fil audio (Parakeet) ; null si {@link #text} est déjà le texte final. */
        final FreeTranscriber.Decoding decoding;
        /** Texte de secours de Vosk, capté en parallèle de Parakeet (vide sans Parakeet). */
        final String backupText;
        /** De la parole a été détectée pendant la capture. */
        final boolean speech;
        /** La capture s'est arrêtée parce que le moteur de dictée est plein (pas à cause de l'utilisateur). */
        final boolean limitReached;
        /** 1.51 : attestation du contrôle de voix de CETTE commande ({@link VoiceCheck}), posée par {@code WakeService.gateAllows}. */
        volatile String voiceCheck = VoiceCheck.OFF;
        /** Le texte vient du secours Vosk parce que Parakeet a échoué ou n'a rien rendu. */
        final boolean fellBack;
        /** 1.30 : le texte vient du secours Vosk parce que la garde de langue ({@link LangGuard}) l'a préféré. */
        final boolean langSwapped;
        /**
         * 1.33 : l'audio de la capture (préambule compris) si elle a duré {@link #PARLE_MAX_SAMPLES} échantillons (6 s) au
         * plus, sinon null. Sert à la vérification de « parle » par la grammaire fermée ; jamais écrit ni journalisé.
         */
        final short[] audio;
        /**
         * 1.33 : la grammaire fermée a entendu « parle » dans {@link #audio} ET le texte de la dictée était vide ou d'un seul
         * mot ({@link CommandParle#replaces}) ; le texte final est alors « parle ». Faux si le texte a gardé celui de la dictée.
         */
        final boolean parleHeard;
        /**
         * 1.39 : moteur du texte FINAL (parakeet, vosk, vosk_secours, vosk_garde, parle, aucun) ; vide tant qu'un calcul
         * différé n'est pas fini. Sert la trace des demandes, jamais affiché.
         */
        final String engine;
        /** 1.39 : jugement de la garde de langue (nombres et raison, jamais le texte) ; null si Vosk a servi de secours ou si rien n'a été jugé. */
        final LangGuard.Verdict guard;
        /** 1.39 : identifiant de la tentative dans la trace des demandes ("" = non tracée), porté avec la demande. */
        final String traceId;
        /**
         * 1.48 : audio donné au contrôle du locuteur ({@link CommandGate}) : comme {@link #audio} pour une commande courte, et
         * pour une longue les 6 dernières secondes de la capture (jamais null si de l'audio a été lu). Jamais écrit ni journalisé.
         */
        final short[] gateAudio;
        /** 1.81 : confiance moyenne des mots du texte de secours Vosk ({@link CommandTranscriber#freeConfidence}) ; NO_CONFIDENCE sans mot. */
        final double voskConf;
        /** 1.81 : parole mesurée de la capture en ms (blocs au-dessus du seuil) ; -1 si non mesurée. Sert au rappel ({@link WakeRecall}). */
        final long voicedMs;

        Result(String text, String verdictText, String cause, double yesConfidence) {
            this(text, verdictText, cause, yesConfidence, null, "", false, false, false, false);
        }

        Result(String text, String verdictText, String cause, double yesConfidence, FreeTranscriber.Decoding decoding,
                String backupText, boolean speech, boolean limitReached, boolean fellBack, boolean langSwapped) {
            this(text, verdictText, cause, yesConfidence, decoding, backupText, speech, limitReached, fellBack,
                    langSwapped, null, false);
        }

        Result(String text, String verdictText, String cause, double yesConfidence, FreeTranscriber.Decoding decoding,
                String backupText, boolean speech, boolean limitReached, boolean fellBack, boolean langSwapped,
                short[] audio, boolean parleHeard) {
            this(text, verdictText, cause, yesConfidence, decoding, backupText, speech, limitReached, fellBack,
                    langSwapped, audio, parleHeard, "", null, "");
        }

        Result(String text, String verdictText, String cause, double yesConfidence, FreeTranscriber.Decoding decoding,
                String backupText, boolean speech, boolean limitReached, boolean fellBack, boolean langSwapped,
                short[] audio, boolean parleHeard, String engine, LangGuard.Verdict guard, String traceId) {
            this(text, verdictText, cause, yesConfidence, decoding, backupText, speech, limitReached, fellBack,
                    langSwapped, audio, parleHeard, engine, guard, traceId, audio);
        }

        Result(String text, String verdictText, String cause, double yesConfidence, FreeTranscriber.Decoding decoding,
                String backupText, boolean speech, boolean limitReached, boolean fellBack, boolean langSwapped,
                short[] audio, boolean parleHeard, String engine, LangGuard.Verdict guard, String traceId,
                short[] gateAudio) {
            this(text, verdictText, cause, yesConfidence, decoding, backupText, speech, limitReached, fellBack, langSwapped,
                    audio, parleHeard, engine, guard, traceId, gateAudio, CommandTranscriber.NO_CONFIDENCE, -1);
        }

        Result(String text, String verdictText, String cause, double yesConfidence, FreeTranscriber.Decoding decoding,
                String backupText, boolean speech, boolean limitReached, boolean fellBack, boolean langSwapped,
                short[] audio, boolean parleHeard, String engine, LangGuard.Verdict guard, String traceId,
                short[] gateAudio, double voskConf, long voicedMs) {
            this.voskConf = voskConf;
            this.voicedMs = voicedMs;
            this.gateAudio = gateAudio;
            this.text = text;
            this.verdictText = verdictText;
            this.cause = cause;
            this.yesConfidence = yesConfidence;
            this.decoding = decoding;
            this.backupText = backupText;
            this.speech = speech;
            this.limitReached = limitReached;
            this.fellBack = fellBack;
            this.langSwapped = langSwapped;
            this.audio = audio;
            this.parleHeard = parleHeard;
            this.engine = engine;
            this.guard = guard;
            this.traceId = traceId;
        }

        /** Copie portant l'identifiant de trace (1.39). */
        Result withTraceId(String id) {
            return new Result(text, verdictText, cause, yesConfidence, decoding, backupText, speech, limitReached,
                    fellBack, langSwapped, audio, parleHeard, engine, guard, id, gateAudio, voskConf, voicedMs);
        }

        /**
         * 1.33 : la grammaire fermée a entendu « parle » dans {@link #audio}. Le texte devient « parle » seulement si celui de
         * la dictée est vide ou d'un seul mot ({@link CommandParle#replaces}) : la grammaire avale le mot qui précède « parle »
         * (« ne parle », « on parle »), alors qu'un texte de deux mots ou plus est une vraie phrase. Avec un calcul différé
         * (Parakeet), le texte n'est pas encore connu : le calcul est gardé et {@link #resolved} décidera.
         */
        Result withParleHeard() {
            if (decoding == null && !CommandParle.replaces(text)) {
                return this;
            }
            return new Result("parle", verdictText, cause, yesConfidence, decoding, backupText, speech, limitReached,
                    fellBack, langSwapped, audio, true, decoding == null ? "parle" : "", null, traceId, gateAudio, voskConf,
                    voicedMs);
        }

        /**
         * Résultat final une fois le calcul de Parakeet fait. Parakeet vide ou en échec : texte de Vosk, si le secours en a un
         * et (pour un texte vide) si de la parole a été détectée ; sinon vide.
         */
        Result resolved(String engineText, boolean engineFailed) {
            return resolved(engineText, engineFailed, false);
        }

        /**
         * Comme {@link #resolved(String, boolean)}, avec la garde de langue (1.30, réglage {@code dictation_lang_guard}) :
         * Parakeet a l'air anglais et Vosk a du français, on prend le texte de Vosk. Journal : nombres seulement.
         */
        Result resolved(String engineText, boolean engineFailed, boolean langGuard) {
            if (parleHeard && CommandParle.replaces(engineFailed ? "" : engineText)) {
                return new Result("parle", verdictText, cause, yesConfidence, null, backupText, speech, limitReached,
                        false, false, audio, true, "parle", null, traceId, gateAudio, voskConf, voicedMs);
            }
            boolean useBackup = engineFailed || (engineText.isEmpty() && speech);
            // 1.39 : jugée même quand le texte est blanc (raison VIDE) et quand la garde est coupée (raison OFF) ; la
            // décision appliquée reste celle de la 1.38. La ligne de journal est écrite par WakeService, depuis ce jugement.
            LangGuard.Verdict verdict = useBackup ? null : LangGuard.judge(engineText, backupText, voskConf, langGuard);
            boolean swap = verdict != null && verdict.swap;
            String chosen = (useBackup || swap) ? backupText : engineText;
            String engine = chosen.isEmpty() ? "aucun" : swap ? "vosk_garde" : useBackup ? "vosk_secours" : "parakeet";
            return new Result(chosen, verdictText, cause, yesConfidence, null, backupText, speech, limitReached,
                    useBackup && !backupText.isEmpty(), swap, audio, false, engine, verdict, traceId, gateAudio, voskConf,
                    voicedMs);
        }

        /** Rien d'entendu : ni texte libre, ni mot réel de la grammaire (un simple {@code [unk]} est du bruit). */
        boolean isEmpty() {
            return text.isEmpty() && VerdictGrammar.hasNoWords(verdictText);
        }
    }

    private static final String TAG = "JarvisWake";
    /**
     * 1.33 : 6 s d'audio à 16 kHz ; au-delà, la capture n'est plus une commande courte et {@link Result#audio} est null. Le
     * plafond doit couvrir une capture « parle » dite bas : préambule 0,32 s + dernière voix + pause de fin de 2,5 s au plus
     * (règle « debut ») ; ou « aucune parole » à 4 s + 0,32 s de préambule. 4 s ne le couvrait pas (défaut du 19/11).
     */
    static final int PARLE_MAX_SAMPLES = 6 * CommandTranscriber.SAMPLE_RATE;
    static final String CAUSE_INTERRUPTED = "interrompue";
    static final String CAUSE_MANUAL_STOP = "arrêt manuel";
    static final String CAUSE_MAX_DURATION = "durée maximale";
    static final String CAUSE_SILENCE = "silence";
    static final String CAUSE_NO_SPEECH = "aucune parole";
    private static final int CHUNK_MS = HotwordDetector.CHUNK * 1000 / CommandTranscriber.SAMPLE_RATE;
    private static final long COMMAND_NO_SPEECH_MS = 4000;
    // Pause la plus longue de la fin de phrase adaptative (égale à PhraseEnd.HOLD_MS) ; la base dépend du réglage.
    private static final long COMMAND_SILENCE_MS = PhraseEnd.HOLD_MS;
    // Pas de limite pratique : tant que l'utilisateur parle, on écoute. Simple garde-fou contre un micro bloqué.
    private static final long COMMAND_MAX_MS = 120000;
    private static final long REPLY_NO_SPEECH_MS = 5000;
    private static final long REPLY_SILENCE_MS = 1000;
    private static final long REPLY_MAX_MS = 8000;
    private static final double NOISE_FACTOR = 3.0;
    private static final long SPEECH_GRACE_MS = 400;
    private static final double SPEECH_RMS = 350.0;

    static final Spec COMMAND = new Spec("commande", COMMAND_NO_SPEECH_MS, COMMAND_SILENCE_MS, COMMAND_MAX_MS,
            CommandTranscriber.Mode.FREE, true);
    static final Spec COMMAND_WITH_VERDICT = new Spec("commande", COMMAND_NO_SPEECH_MS, COMMAND_SILENCE_MS,
            COMMAND_MAX_MS, CommandTranscriber.Mode.FREE_AND_VERDICT, true);
    // Écoute de suite : fin silencieuse si personne ne parle dans les 8 s (le temps de réfléchir à sa réponse).
    static final long FOLLOW_UP_NO_SPEECH_MS = 8000;
    static final Spec FOLLOW_UP = new Spec("suite", FOLLOW_UP_NO_SPEECH_MS, COMMAND_SILENCE_MS, COMMAND_MAX_MS,
            CommandTranscriber.Mode.FREE, true);
    static final Spec REPLY =new Spec("réponse", REPLY_NO_SPEECH_MS, REPLY_SILENCE_MS, REPLY_MAX_MS,
            CommandTranscriber.Mode.VERDICT_ONLY, false);

    private final CommandTranscriber transcriber;
    private final ChunkSource source;
    private final BooleanSupplier stopped;
    private final Supplier<FreeTranscriber> freeSource;
    private final Supplier<PhraseEnd.Patience> patienceSource;
    /** 1.33 : audio de la capture en cours, gardé si elle tient dans {@link #PARLE_MAX_SAMPLES} (fil audio seul). */
    private final CaptureAudio captured = new CaptureAudio(PARLE_MAX_SAMPLES);

    /**
     * {@code freeSource} donne, au début de chaque capture, le moteur de dictée libre à utiliser (Parakeet ou Vosk) ;
     * {@code transcriber} ne sert plus qu'à la grammaire oui/non. {@code patience} (1.28, null toléré) donne le réglage
     * « patience de fin de phrase », relu au début de chaque capture.
     */
    CommandCapture(CommandTranscriber transcriber, ChunkSource source, BooleanSupplier stopped,
            Supplier<FreeTranscriber> freeSource, Supplier<PhraseEnd.Patience> patience) {
        this.transcriber = transcriber;
        this.source = source;
        this.stopped = stopped;
        this.freeSource = freeSource;
        this.patienceSource = patience;
    }

    Result run(Spec spec) throws Exception {
        return run(spec, Collections.<short[]>emptyList());
    }

    /**
     * Comme {@link #run(Spec)}, avec des blocs déjà lus (juste après le mot d'éveil) rejoués en tête de la transcription.
     * Ils ne comptent ni dans la durée ni dans la détection de parole/silence : seule la transcription les reçoit.
     */
    Result run(Spec spec, List<short[]> preroll) throws Exception {
        return run(spec, preroll, FollowUpTiming.DEFAULT_GRACE);
    }

    /**
     * Comme {@link #run(Spec, List)} ; {@code graceMs} ≥ 0 (écoute de suite, 1.27) : aucun bloc qui commence avant
     * {@code graceMs} (bip + écho, voir {@link FollowUpTiming#beepGraceMs}) ne compte comme de la parole, à la place du
     * délai fixe de 400 ms. Tous les blocs restent transcrits.
     */
    Result run(Spec spec, List<short[]> preroll, long graceMs) throws Exception {
        Log.i(TAG, spec.label + " : début");
        WakeBus.captureActive = true;
        WakeBus.captureStopRequested = false;
        try {
            return capture(spec, preroll, graceMs);
        } finally {
            WakeBus.captureActive = false;
            WakeBus.captureStopRequested = false;
        }
    }

    private Result capture(Spec spec, List<short[]> preroll, long graceMs) throws Exception {
        PhraseEnd.Patience patience = readPatience();
        FreeTranscriber free = spec.mode == CommandTranscriber.Mode.VERDICT_ONLY ? null : freeSource.get();
        try {
            return capture(spec, preroll, free, graceMs, patience);
        } catch (Exception | LinkageError e) {
            if (free != null) {
                free.abort();
            }
            throw e;
        }
    }

    /** Réglage de patience ; absent, null ou en échec : {@link PhraseEnd#DEFAULT}. */
    private PhraseEnd.Patience readPatience() {
        if (patienceSource == null) {
            return PhraseEnd.DEFAULT;
        }
        try {
            PhraseEnd.Patience value = patienceSource.get();
            return value == null ? PhraseEnd.DEFAULT : value;
        } catch (RuntimeException e) {
            return PhraseEnd.DEFAULT;
        }
    }

    /**
     * Reconnaisseurs Vosk à alimenter. Le libre ne sert que de secours à un moteur qui peut échouer (Parakeet) ; la
     * grammaire ne sert que si une carte attend un verdict.
     */
    private static CommandTranscriber.Mode transcriberMode(CommandTranscriber.Mode mode, FreeTranscriber free) {
        if (free != null && free.needsBackup()) {
            return mode;
        }
        return mode == CommandTranscriber.Mode.FREE ? CommandTranscriber.Mode.NONE : CommandTranscriber.Mode.VERDICT_ONLY;
    }

    private void feedAll(FreeTranscriber free, short[] block) {
        captured.push(block);
        transcriber.feed(block);
        if (free != null) {
            free.feed(block);
        }
    }

    private Result capture(Spec spec, List<short[]> preroll, FreeTranscriber free, long graceMs,
            PhraseEnd.Patience patience) throws Exception {
        transcriber.start(transcriberMode(spec.mode, free));
        if (free != null) {
            free.start();
        }
        captured.begin();
        for (short[] block : preroll) {
            feedAll(free, block);
        }
        short[] chunk = new short[HotwordDetector.CHUNK];
        long elapsedMs = 0;
        long lastSpeechMs = 0;
        boolean speech = false;
        double quietest = Double.MAX_VALUE;
        // Le moteur de dictée peut garder moins d'audio que la capture : on s'arrête avant qu'il n'efface le début.
        long engineMaxMs = free == null ? Long.MAX_VALUE : free.maxAudioMs();
        long maxMs = Math.min(spec.maxMs, engineMaxMs);
        PhraseEnd.Tracker tracker = new PhraseEnd.Tracker(patience, CHUNK_MS);
        long[] readStats = new long[2];       // [0] = lectures du texte, [1] = plus lente (ms)
        String lastTail = "absent";           // classe du dernier texte lu (jamais le texte)
        double loudest = 0;                   // niveau max après la grâce (journal)
        int weakBlocks = 0;                   // blocs après la grâce entre S/3 et S (journal)
        String cause;
        while (true) {
            if (stopped.getAsBoolean() || !source.read(chunk)) {
                cause = CAUSE_INTERRUPTED;
                break;
            }
            feedAll(free, chunk);
            elapsedMs += CHUNK_MS;
            double level = rms(chunk);
            quietest = Math.min(quietest, level);
            // Parole = nettement au-dessus du bruit de fond de la pièce (et d'un plancher fixe).
            boolean pastGrace = graceMs < 0 ? elapsedMs > SPEECH_GRACE_MS
                    : FollowUpTiming.pastBeep(elapsedMs, CHUNK_MS, graceMs);
            double threshold = Math.max(SPEECH_RMS, NOISE_FACTOR * quietest);
            if (pastGrace) {
                loudest = Math.max(loudest, level);
                if (level >= threshold / 3 && level < threshold) {
                    weakBlocks++;
                }
            }
            if (pastGrace && level >= threshold) {
                speech = true;
                lastSpeechMs = elapsedMs;
                tracker.onVoiced(elapsedMs);
            } else if (FollowUpTiming.wordsCountAsSpeech(graceMs, speech, transcriber.hasText())) {
                // 1.27 bis : réponse très courte dite pendant le bip (« oui ») : fin après la pause habituelle, pas 8 s.
                speech = true;
                lastSpeechMs = elapsedMs;
                tracker.onWords(elapsedMs);
            }
            if (spec.adaptive && tracker.needsSnapshot(elapsedMs)) {
                // 1.29 : instantané du texte 400 ms après la dernière parole, pour voir s'il grandit (voix faible).
                tracker.takeSnapshot(readTail(free, readStats));
            }
            if (spec.adaptive && tracker.needsDecision(elapsedMs)) {
                // Une lecture du texte de Vosk quand le silence atteint la base (jamais journalisée).
                String raw = readTail(free, readStats);
                lastTail = PhraseEnd.tailClass(raw);
                if (!tracker.restartOnWords(elapsedMs, raw)) {
                    tracker.decide(PhraseEnd.lastWord(raw));
                }
            }
            boolean silenceDone = spec.adaptive ? tracker.ended(elapsedMs) : elapsedMs - lastSpeechMs >= spec.silenceMs;
            cause = WakeBus.captureStopRequested ? CAUSE_MANUAL_STOP
                    : endCause(spec, maxMs, speech, elapsedMs, silenceDone);
            if (cause != null) {
                break;
            }
        }
        boolean discard = stopped.getAsBoolean() || CAUSE_INTERRUPTED.equals(cause);
        if (discard) {
            // Arrêt demandé ou micro perdu : pas de calcul final, on ferme les reconnaisseurs tout de suite.
            transcriber.abort();
            if (free != null) {
                free.abort();
            }
            Log.i(TAG, spec.label + " : fin (" + cause + ", " + elapsedMs + " ms, jetée)");
            return new Result("", "", cause, CommandTranscriber.NO_CONFIDENCE);
        }
        boolean limitReached = CAUSE_MAX_DURATION.equals(cause) && maxMs < spec.maxMs;
        if (limitReached) {
            Log.w(TAG, spec.label + " : limite du moteur " + free.engineName() + " atteinte (" + elapsedMs + " ms)");
        }
        // Parakeet : le calcul final est détaché et se fera hors du fil audio ; sinon le moteur rend son texte tout de suite.
        FreeTranscriber.Decoding decoding = free != null ? free.detach() : null;
        String text = free != null && decoding == null ? free.finish() : "";
        String backupText = transcriber.finish();
        String verdictText = transcriber.verdictText();
        double confidence = transcriber.verdictYesConfidence();
        double voskConf = transcriber.freeConfidence();   // 1.81 : valable après finish()
        boolean bySilence = CAUSE_SILENCE.equals(cause);
        PhraseEnd.Choice choice = !bySilence ? null
                : spec.adaptive ? tracker.endChoice(elapsedMs) : PhraseEnd.fixed(spec.silenceMs);
        int reads = (int) readStats[0];
        String pausePart = spec.adaptive
                ? PhraseEnd.logPart(choice, elapsedMs - lastSpeechMs, tracker.patience(), tracker.longestPauseMs(),
                        tracker.voicedMs(), reads, readStats[1], tracker.restarts(), lastTail, tracker.spanMs())
                : PhraseEnd.logPart(choice, elapsedMs - lastSpeechMs, null, tracker.longestPauseMs(),
                        tracker.voicedMs(), reads, readStats[1]);
        boolean heard = quietest != Double.MAX_VALUE;
        long finalThreshold = (long) (heard ? Math.max(SPEECH_RMS, NOISE_FACTOR * quietest) : SPEECH_RMS);
        String levelPart = ", seuil niveau " + finalThreshold + ", bruit min " + (heard ? (long) quietest : 0)
                + ", niveau max " + (long) loudest + ", blocs faibles " + weakBlocks;
        Log.i(TAG, spec.label + " : fin (" + cause + ", " + elapsedMs + " ms, " + pausePart + ", "
                + (decoding != null ? "calcul différé, " + backupText.length() + " caractères de secours"
                        : text.length() + " caractères")
                + ", moteur " + (free != null ? free.engineName() : "aucun") + levelPart + ")");
        String engine = decoding != null ? "" : text.isEmpty() ? "aucun" : free != null ? free.engineName() : "aucun";
        return new Result(text, verdictText, cause, confidence, decoding, backupText, speech, limitReached, false,
                false, captured.audio(), false, engine, null, "", captured.gateAudio(), voskConf, tracker.voicedMs());
    }

    /** Texte de Vosk (puis du moteur libre si Vosk n'en a pas) ; compte la lecture. Jamais journalisé. */
    private String readTail(FreeTranscriber free, long[] readStats) {  // readStats[0] = lectures, [1] = plus lente (ms)
        long readStart = System.nanoTime();
        String raw = transcriber.tailText();
        if (raw == null && free != null) {
            raw = free.tailText();
        }
        readStats[0]++;
        readStats[1] = Math.max(readStats[1], (System.nanoTime() - readStart) / 1_000_000);
        return raw;
    }

    /** Code de trace d'une cause de capture (comparée aux constantes du paquet) ; « autre » sinon. */
    static RequestTrace.Code causeCode(String cause) {
        if (CAUSE_SILENCE.equals(cause)) {
            return RequestTrace.Code.SILENCE;
        } else if (CAUSE_MAX_DURATION.equals(cause)) {
            return RequestTrace.Code.DUREE_MAXIMALE;
        } else if (CAUSE_NO_SPEECH.equals(cause)) {
            return RequestTrace.Code.AUCUNE_PAROLE;
        } else if (CAUSE_INTERRUPTED.equals(cause)) {
            return RequestTrace.Code.INTERROMPUE;
        } else if (CAUSE_MANUAL_STOP.equals(cause)) {
            return RequestTrace.Code.ARRET_MANUEL;
        }
        return RequestTrace.Code.AUTRE;
    }

    /** Code de trace du moteur retenu ({@link Result#engine}) ; « autre » si inconnu. */
    static RequestTrace.Code engineCode(String engine) {
        if ("parakeet".equals(engine)) {
            return RequestTrace.Code.PARAKEET;
        } else if ("vosk".equals(engine)) {
            return RequestTrace.Code.VOSK;
        } else if ("vosk_secours".equals(engine)) {
            return RequestTrace.Code.VOSK_SECOURS;
        } else if ("vosk_garde".equals(engine)) {
            return RequestTrace.Code.VOSK_GARDE;
        } else if ("parle".equals(engine)) {
            return RequestTrace.Code.PARLE;
        }
        return "aucun".equals(engine) ? RequestTrace.Code.AUCUN : RequestTrace.Code.AUTRE;
    }

    /** Cause d'arrêt, ou null si la capture continue. */
    static String endCause(Spec spec, long maxMs, boolean speech, long elapsedMs, boolean silenceDone) {
        if (speech && silenceDone) {
            return CAUSE_SILENCE;
        }
        if (elapsedMs >= maxMs) {
            return CAUSE_MAX_DURATION;
        }
        return !speech && elapsedMs >= spec.noSpeechMs ? CAUSE_NO_SPEECH : null;
    }

    private static double rms(short[] chunk) {
        double sum = 0;
        for (short sample : chunk) {
            sum += (double) sample * sample;
        }
        return Math.sqrt(sum / chunk.length);
    }
}
