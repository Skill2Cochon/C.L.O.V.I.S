package app.clovis.pocket;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Séance d'apprentissage de la voix, côté activité. La veille du service est mise en pause pendant toute la
 * séance ; chaque enregistrement est réduit à ses embeddings puis l'audio est jeté. Toute la séance tourne sur
 * un fil unique ; les rappels vers la page passent par {@link PageCallbacks}. Aucun audio ni texte dans les journaux.
 */
final class VoiceEnroller {
    static final int REQ_MIC = 5;
    static final String KIND_SPEECH = "speech";
    static final String KIND_WORD = "word";
    /**
     * Nom dit SEUL (sans « Hey »), forme « formule entière » seulement : négatif d'apprentissage (1.26 bis). La page
     * l'envoie par {@code enrollRecord("alone")} après les répétitions de la formule, 3 fois. Sans ces clips (ancienne
     * page), la séance se termine comme avant, séparation « inconnue ».
     */
    static final String KIND_ALONE = "alone";
    /** 2.0 (séance unifiée) : mot « parle » enregistré dans la même séance que le mot d'éveil (partage la lecture). */
    static final String KIND_PRESENCE = "presence";

    private static final String TAG = "ClovisWake";
    private static final int SAMPLE_RATE = 16000;
    private static final int SPEECH_SECONDS = 20;
    private static final float WORD_SECONDS = 2.5f;
    /** Formule entière (« Hey Jarvis », 1.26) : 3 s pour la dire après l'appui (mot seul : 2,5 s, inchangé). */
    private static final float PHRASE_SECONDS = 3.0f;
    private static final int MIN_WORDS = 5;
    private static final float LEVEL_FULL_RMS = 3000f;
    private static final String ASSET_DIR = "wake/";
    private static final String MSG_NO_MIC_FORMAT = AppLocale.t(R.string.enroll_no_mic_format);
    private static final String MSG_SELF_TEST_FAILED = AppLocale.t(R.string.enroll_self_test_failed);
    private static final String MSG_MIC_BUSY = AppLocale.t(R.string.enroll_mic_busy);
    private static final String MSG_NO_DETECTOR = AppLocale.t(R.string.enroll_no_detector);
    private static final String MSG_TOO_QUIET = AppLocale.t(R.string.enroll_too_quiet);
    private static final String MSG_NO_SPEECH = AppLocale.t(R.string.enroll_no_speech);
    private static final String MSG_TOO_LONG_FORMAT = AppLocale.t(R.string.enroll_too_long_format);
    private static final String MSG_CUT_FORMAT = AppLocale.t(R.string.enroll_cut_format);
    private static final String MSG_PHRASE_CUT_FORMAT =
            AppLocale.t(R.string.enroll_late_format);
    private static final String MSG_PHRASE_EARLY_FORMAT = AppLocale.t(R.string.enroll_early_format);
    private static final String MSG_PHRASE_SHORT_FORMAT = AppLocale.t(R.string.enroll_short_format);
    private static final String MSG_PHRASE_SLOW_FORMAT = AppLocale.t(R.string.enroll_slow_format);
    private static final String MSG_PHRASE_NO_HEY_FORMAT = AppLocale.t(R.string.enroll_no_hey_format);
    private static final String MSG_PHRASE_WEAK_FORMAT = AppLocale.t(R.string.enroll_weak_format);
    private static final String MSG_ALONE_TOO_LONG_FORMAT =
            AppLocale.t(R.string.enroll_alone_long_format);
    private static final String MSG_ALONE_CUT_FORMAT =
            AppLocale.t(R.string.enroll_alone_cut_format);
    private static final String MSG_ALONE_NOT_HERE_FORMAT =
            AppLocale.t(R.string.enroll_phrase_only_format);
    private static final String MSG_TOO_SHORT = AppLocale.t(R.string.enroll_too_short);
    private static final String MSG_MISSING = AppLocale.t(R.string.enroll_missing);
    private static final String MSG_WEAK = AppLocale.t(R.string.enroll_weak);
    private static final String MSG_SAVE_FAILED = AppLocale.t(R.string.enroll_save_failed);

    private final Activity activity;
    private final PageCallbacks callbacks;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicInteger generation = new AtomicInteger();

    // Fil principal
    private boolean active;
    /** Mot choisi par la page pour la prochaine séance (« Jarvis » par défaut). */
    private volatile EnrollTarget target = EnrollTarget.WAKE;
    /** Mot de la séance en cours : copié de {@link #target} à {@link #start()}, jamais modifié pendant la séance. */
    private volatile EnrollTarget sessionTarget = EnrollTarget.WAKE;
    /** Nom demandé par {@code startEnroll(name)} pour la prochaine séance ; null = nom actuel du réglage. */
    private volatile WakeName nextName;
    /** Nom de la séance en cours (cible WAKE) ; « Jarvis » pour la séance « parle ». */
    private volatile WakeName sessionName = WakeName.DEFAULT;
    /**
     * Forme apprise pendant la séance en cours (1.26) : {@code hey_name} (cible WAKE et réglage wake_phrase = hey : on
     * fait dire « Hey &lt;nom&gt; ») ou {@code name} (mode nom, et « parle » : rien ne change).
     */
    private volatile String sessionForm = VoiceprintMatcher.FORM_NAME;
    /** Séance d'un nom libre : clips gardés en mémoire jusqu'à l'auto-test, puis effacés. */
    private volatile boolean selfTest;
    /** Dernier résultat de l'auto-test, pour {@code enrollResult()}. */
    private volatile EnrollSelfTest.Result lastResult = EnrollSelfTest.none(WakeName.DEFAULT_DISPLAY, "");

    // Fil de la séance uniquement
    private final List<VoiceprintMatcher.Clip> words = new ArrayList<>();
    private final List<VoiceprintMatcher.Clip> speech = new ArrayList<>();
    /** Clips « nom seul » (négatifs, forme formule) : embeddings seulement, aucun audio gardé, vidés en fin de séance. */
    private final List<VoiceprintMatcher.Clip> alone = new ArrayList<>();
    /** 2.0 (séance unifiée) : clips « parle » calibrés à la fin avec la même lecture de référence. */
    private final List<VoiceprintMatcher.Clip> presenceWords = new ArrayList<>();
    /** Audio brut des répétitions et de la lecture, seulement pour l'auto-test d'un nom libre ; jamais sur disque. */
    private final List<short[]> wordAudio = new ArrayList<>();
    private final List<short[]> speechAudio = new ArrayList<>();
    /** Dernier balayage : aucun span retenu parce que la formule dure plus que les gabarits (message de refus). */
    private boolean sweepTooLong;
    private HotwordDetector detector;

    VoiceEnroller(Activity activity, PageCallbacks callbacks) {
        this.activity = activity;
        this.callbacks = callbacks;
        LearnTrace.init(activity.getFilesDir());   // 1.49 : trace durable des refus (files/trace/apprentissage.log)
    }

    // ---- appelé depuis le fil principal

    /** Choisit le mot de la prochaine séance ; ignoré si une séance est active. Fil principal. */
    void setTarget(EnrollTarget wanted) {
        if (!active && wanted != null) {
            target = wanted;
        }
    }

    /**
     * Séance d'apprentissage du mot d'éveil pour ce nom (lot 4, A2) ; faux (rien ne démarre) si le nom est invalide.
     * Nom libre : auto-test à la fin, empreinte et nom enregistrés seulement s'il passe. « Jarvis » : séance de la 1.24.
     */
    boolean startWithName(String text) {
        WakeName parsed = WakeName.parse(text);
        if (parsed == null || active) {
            return false;
        }
        target = EnrollTarget.WAKE;
        nextName = parsed;
        start();
        return true;
    }

    /** JSON du dernier auto-test (voir {@link EnrollSelfTest.Result#toJson()}). */
    String resultJson() {
        return lastResult.toJson();
    }

    void start() {
        sessionTarget = target;
        WakeName wanted = nextName;
        nextName = null;
        sessionName = sessionTarget != EnrollTarget.WAKE ? WakeName.DEFAULT
                : wanted != null ? wanted : AppSettings.assistantName(activity);
        sessionForm = sessionTarget == EnrollTarget.WAKE && AppSettings.wakeMode(activity) == WakeDecision.Mode.HEY
                ? VoiceprintMatcher.FORM_HEY_NAME : VoiceprintMatcher.FORM_NAME;
        selfTest = sessionTarget == EnrollTarget.WAKE && !sessionName.isDefault;
        lastResult = selfTest ? EnrollSelfTest.running(sessionName.display)
                : EnrollSelfTest.none(sessionName.display, "");
        LearnTrace.shared().seance();
        int gen = generation.incrementAndGet();
        setActive(true);
        worker.execute(() -> clearSession(gen));
    }

    void record(String kind) {
        if (!active) {
            reportStep(kind, false, 0, 0, AppLocale.t(R.string.enroll_not_started));
            return;
        }
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            reportStep(kind, false, 0, 0, String.format(MSG_NO_MIC_FORMAT, sessionName.display));
            return;
        }
        if (KIND_ALONE.equals(kind) && !VoiceprintMatcher.FORM_HEY_NAME.equals(sessionForm)) {
            reportStep(kind, false, 0, 0, String.format(MSG_ALONE_NOT_HERE_FORMAT,
                    WakeDecision.Mode.HEY.callFor(sessionName)));
            return;
        }
        int gen = generation.get();
        worker.execute(() -> recordTask(gen, kind));
    }

    void finish() {
        int gen = generation.get();
        worker.execute(() -> finishTask(gen));
    }

    void cancel() {
        generation.incrementAndGet();
        setActive(false);
        target = EnrollTarget.WAKE;
        nextName = null;
        worker.execute(this::clearSession);
    }

    /** À appeler à la destruction de l'activité. */
    void release() {
        cancel();
        worker.shutdown();
    }

    private void setActive(boolean value) {
        active = value;
        WakeBus.setActivityMic(value);
    }

    // ---- fil de la séance

    private void clearSession(int gen) {
        if (generation.get() == gen) {
            clearSession();
        }
    }

    /** 2.0 : mesure le bruit ambiant pendant ~1,2 s avant la séance (aucun audio gardé) ; rappel {@code onAmbientNoise}. */
    void checkAmbientNoise() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            reportAmbient(false, "no_mic", 0, 0);
            return;
        }
        final int gen = generation.get();
        final boolean pauseWake = !active;
        if (pauseWake) {
            WakeBus.setActivityMic(true);
        }
        worker.execute(() -> {
            short[] pcm = null;
            try {
                pcm = capture(gen, 1.2f);
                if (pcm == null) {
                    reportAmbient(false, "busy", 0, 0);
                    return;
                }
                AmbientNoiseCheck.Verdict v = AmbientNoiseCheck.judge(pcm, HotwordDetector.CHUNK);
                Log.i(TAG, "bruit ambiant : " + v.state.code + " (" + v.db + " dB, rms=" + v.rms + ")");
                reportAmbient(true, v.state.code, v.db, v.rms);
            } catch (RuntimeException e) {
                reportAmbient(false, "error", 0, 0);
            } finally {
                if (pcm != null) {
                    Arrays.fill(pcm, (short) 0);
                }
                if (pauseWake) {
                    main.post(() -> {
                        if (!active) {
                            WakeBus.setActivityMic(false);
                        }
                    });
                }
            }
        });
    }

    private void reportAmbient(boolean ok, String state, int db, int rms) {
        try {
            callbacks.callWithJson("onAmbientNoise", new JSONObject()
                    .put("ok", ok).put("state", state).put("db", db).put("rms", rms));
        } catch (JSONException ignored) {
            // clés constantes
        }
    }

    private void clearSession() {
        words.clear();
        speech.clear();
        alone.clear();
        presenceWords.clear();
        eraseAudio();
        if (detector != null) {
            detector.close();
            detector = null;
        }
    }

    private void recordTask(int gen, String kind) {
        boolean isWord = KIND_WORD.equals(kind);
        boolean isAlone = KIND_ALONE.equals(kind);
        boolean isPresence = KIND_PRESENCE.equals(kind);
        short[] pcm = null;
        boolean kept = false;
        try {
            if (!ensureDetector()) {
                reportStep(kind, false, countFor(kind), 0, MSG_NO_DETECTOR);
                return;
            }
            float seconds = isWord ? (isPhrase() ? PHRASE_SECONDS : WORD_SECONDS)
                    : (isAlone || isPresence) ? WORD_SECONDS : SPEECH_SECONDS;
            pcm = (isWord || isAlone || isPresence)
                    ? captureWord(gen, seconds, isWord && isPhrase())
                    : capture(gen, seconds);
            if (pcm == null) {
                if (generation.get() == gen) {
                    reportStep(kind, false, countFor(kind), 0, MSG_MIC_BUSY);
                }
                return;
            }
            // 2.0 : passe-haut doux (~100 Hz) sur les prises pour couper les ronflements de ventilateur PC
            AmbientNoiseCheck.highPass100Hz(pcm, pcm.length);
            VoiceprintMatcher.Clip clip = VoiceprintMatcher.buildClip(pcm, embedder());
            if (generation.get() != gen) {
                return;
            }
            kept = handleClip(kind, clip, pcm);
        } catch (Exception | LinkageError e) {
            Log.w(TAG, "apprentissage : " + e.getClass().getSimpleName());
            reportStep(kind, false, countFor(kind), 0, MSG_NO_DETECTOR);
        } finally {
            // Audio jamais gardé sauf remis à l'auto-test : mis à zéro aussi sur exception ou séance changée.
            if (pcm != null && !kept) {
                Arrays.fill(pcm, (short) 0);
            }
        }
    }

    /** Compteur rendu à la page : clips « nom seul », clips « parle » unifiés, ou répétitions du mot. */
    private int countFor(String kind) {
        if (KIND_ALONE.equals(kind)) {
            return alone.size();
        }
        if (KIND_PRESENCE.equals(kind)) {
            return presenceWords.size();
        }
        return words.size();
    }

    /** Vrai seulement si {@code pcm} a été gardé pour l'auto-test (sinon l'appelant le met à zéro). */
    private boolean handleClip(String kind, VoiceprintMatcher.Clip clip, short[] pcm) {
        float maxRms = maxRms(clip);
        int level = Math.min(100, Math.round(maxRms * 100f / LEVEL_FULL_RMS));
        boolean isAlone = KIND_ALONE.equals(kind);
        boolean isPresence = KIND_PRESENCE.equals(kind);
        // 1.49 : la lecture est jugée sur un niveau de référence robuste (SpeechShare), plus sur le maximum.
        SpeechShare.Verdict share = (KIND_WORD.equals(kind) || isAlone || isPresence) ? null
                : SpeechShare.judgeClip(clip);
        String problem = isPresence ? checkWord(clip, EnrollTarget.PRESENCE.word, false)
                : KIND_WORD.equals(kind) ? checkWord(clip, sessionWord(), isPhrase())
                : isAlone ? checkAlone(clip, sessionName.display) : checkSpeech(share);
        if (problem != null) {
            traceRefusal(kind, clip, maxRms, share, problem);
            Arrays.fill(pcm, (short) 0);
            reportStep(kind, false, countFor(kind), level, problem);
            return false;
        }
        if (isAlone) {
            // Négatif d'apprentissage : seules les embeddings restent, l'audio est mis à zéro tout de suite.
            alone.add(clip);
            Arrays.fill(pcm, (short) 0);
            reportStep(kind, true, alone.size(), level, "");
            return false;
        }
        if (isPresence) {
            // 2.0 (séance unifiée) : embeddings « parle » seulement, audio immédiatement effacé.
            presenceWords.add(clip);
            Arrays.fill(pcm, (short) 0);
            reportStep(kind, true, presenceWords.size(), level, "");
            return false;
        }
        if (KIND_WORD.equals(kind)) {
            words.add(clip);
        } else {
            speech.add(clip);
        }
        boolean kept = selfTest;
        if (kept) {
            (KIND_WORD.equals(kind) ? wordAudio : speechAudio).add(pcm);
        } else {
            Arrays.fill(pcm, (short) 0);
        }
        reportStep(kind, true, words.size(), level, "");
        return kept;
    }

    /** Ce qu'on dit pendant la séance : l'appel entier « Hey &lt;nom&gt; » (forme hey_name), le nom, ou « parle ». */
    private String sessionWord() {
        if (sessionTarget != EnrollTarget.WAKE) {
            return sessionTarget.word;
        }
        return isPhrase() ? WakeDecision.Mode.HEY.callFor(sessionName) : sessionName.display;
    }

    private boolean isPhrase() {
        return VoiceprintMatcher.FORM_HEY_NAME.equals(sessionForm);
    }

    /** Met à zéro puis lâche l'audio gardé pour l'auto-test (fil de la séance). */
    private void eraseAudio() {
        for (List<short[]> group : Arrays.asList(wordAudio, speechAudio)) {
            for (short[] pcm : group) {
                Arrays.fill(pcm, (short) 0);
            }
            group.clear();
        }
    }

    private static float maxRms(VoiceprintMatcher.Clip clip) {
        float max = 0f;
        for (float v : clip.rms) {
            max = Math.max(max, v);
        }
        return max;
    }

    /**
     * 1.49 : l'étape du mot est jugée par {@link WordShare} (référence robuste du clip, plus le maximum : un pic d'appui
     * ne rend plus le mot « sans parole nette »). Même ordre de refus et mêmes messages qu'avant.
     */
    private static String checkWord(VoiceprintMatcher.Clip clip, String word, boolean phrase) {
        return wordProblem(WordShare.judgeClip(clip, phrase), word, phrase);
    }

    private static String wordProblem(WordShare.Verdict verdict, String word, boolean phrase) {
        switch (verdict.reason) {
            case FAIBLE:
                return MSG_TOO_QUIET;
            case PAS_DE_PAROLE:
                return MSG_NO_SPEECH;
            case TROP_LONG:
                return String.format(MSG_TOO_LONG_FORMAT, word);
            case COUPE:
                return String.format(phrase ? MSG_PHRASE_CUT_FORMAT : MSG_CUT_FORMAT, word);
            case TROP_TOT:
                return String.format(MSG_PHRASE_EARLY_FORMAT, word);
            case COURT:
                return String.format(MSG_PHRASE_SHORT_FORMAT, word);
            default:
                return null;
        }
    }

    /**
     * Nom seul : mêmes contrôles que le mot (niveau, parole nette, longueur, fin coupée), messages propres à l'étape.
     * Entendre la formule entière n'est pas refusé (non exigé ; un tel clip rend la séparation plus sévère, pas fausse).
     */
    private static String checkAlone(VoiceprintMatcher.Clip clip, String name) {
        String problem = checkWord(clip, name, false);
        if (problem == null || MSG_TOO_QUIET.equals(problem) || MSG_NO_SPEECH.equals(problem)) {
            return problem;
        }
        return problem.equals(String.format(MSG_TOO_LONG_FORMAT, name)) ? String.format(MSG_ALONE_TOO_LONG_FORMAT, name)
                : String.format(MSG_ALONE_CUT_FORMAT, name);
    }

    private static String checkSpeech(SpeechShare.Verdict share) {
        return SpeechShare.problemOf(share, MSG_TOO_QUIET, MSG_TOO_SHORT);
    }

    /**
     * 1.49 : un refus d'étape s'écrit, nombres et raison en un mot seulement (jamais d'audio), dans la trace durable
     * {@link LearnTrace} et dans {@code ClovisWake} (même ligne). Lecture ({@link SpeechShare}) et mot, formule et nom seul
     * ({@link WordShare}) : niveau de référence robuste du clip.
     */
    private void traceRefusal(String kind, VoiceprintMatcher.Clip clip, float maxRms, SpeechShare.Verdict share,
                              String problem) {
        LearnTrace.Step step = KIND_WORD.equals(kind) ? LearnTrace.Step.MOT
                : KIND_ALONE.equals(kind) ? LearnTrace.Step.SEUL : LearnTrace.Step.LECTURE;
        String tail = share != null
                ? LearnTrace.shared().refus(step, share.reason == SpeechShare.Reason.FAIBLE ? LearnTrace.Reason.FAIBLE
                        : LearnTrace.Reason.PAS_ASSEZ, share.spoken, share.useful, share.reference, share.max)
                : traceWord(step, clip, KIND_WORD.equals(kind) && isPhrase(), problem);
        Log.i(TAG, "apprentissage refusé : " + tail);
    }

    /** Ligne de refus du mot ou du nom seul : nombres de {@link WordShare} (blocs parlés, utiles, référence, maximum). */
    private static String traceWord(LearnTrace.Step step, VoiceprintMatcher.Clip clip, boolean phrase, String problem) {
        WordShare.Verdict v = WordShare.judgeClip(clip, phrase);
        return LearnTrace.shared().refus(step, reasonOf(problem), v.spoken, v.useful, v.reference, v.max);
    }

    /** Raison en un mot d'un message de refus de l'étape du mot (les messages sont des constantes, jamais journalisés). */
    static LearnTrace.Reason reasonOf(String problem) {
        if (MSG_TOO_QUIET.equals(problem)) {
            return LearnTrace.Reason.FAIBLE;
        }
        if (MSG_NO_SPEECH.equals(problem) || MSG_TOO_SHORT.equals(problem)) {
            return LearnTrace.Reason.PAS_ASSEZ;
        }
        if (problem == null) {
            return LearnTrace.Reason.AUTRE;
        }
        if (fits(problem, MSG_TOO_LONG_FORMAT) || fits(problem, MSG_ALONE_TOO_LONG_FORMAT)) {
            return LearnTrace.Reason.LONG;
        }
        if (fits(problem, MSG_CUT_FORMAT) || fits(problem, MSG_PHRASE_CUT_FORMAT) || fits(problem, MSG_ALONE_CUT_FORMAT)) {
            return LearnTrace.Reason.COUPE;
        }
        if (fits(problem, MSG_PHRASE_EARLY_FORMAT)) {
            return LearnTrace.Reason.TOT;
        }
        return fits(problem, MSG_PHRASE_SHORT_FORMAT) ? LearnTrace.Reason.COURT : LearnTrace.Reason.AUTRE;
    }

    /** Le message est-il ce modèle (« %s » = le nom dit) ? Compare le texte, quelle que soit la langue. */
    private static boolean fits(String problem, String template) {
        int slot = template.indexOf("%s");
        if (slot < 0) {
            return template.equals(problem);
        }
        return problem.startsWith(template.substring(0, slot)) && problem.endsWith(template.substring(slot + 2));
    }

    private void finishTask(int gen) {
        if (generation.get() != gen) {
            return;
        }
        if (words.size() < MIN_WORDS || speech.isEmpty()) {
            eraseAudio();
            if (selfTest) {
                lastResult = EnrollSelfTest.failed(sessionName.display, MSG_MISSING, true);
            }
            reportDone(gen, false, MSG_MISSING, "", 0, "");
            return;
        }
        EnrollTarget session = sessionTarget;
        WakeName name = sessionName;
        String form = sessionForm;
        boolean phrase = VoiceprintMatcher.FORM_HEY_NAME.equals(form);
        if (phrase && VoiceprintMatcher.heyMissingRobust(words, alone)) {
            // La formule ne dure pas plus que le nom seul : empreinte « formule » sans « hey », refusée.
            Log.i(TAG, "apprentissage refusé : formule " + VoiceprintMatcher.robustMedianSpeechMs(words) + " ms, nom seul "
                    + VoiceprintMatcher.robustMedianSpeechMs(alone) + " ms (médianes)");
            eraseAudio();
            String message = String.format(MSG_PHRASE_NO_HEY_FORMAT, sessionWord());
            if (selfTest) {
                lastResult = EnrollSelfTest.failed(name.display, message, true);
            }
            reportDone(gen, false, message, "", 0, "");
            return;
        }
        try {
            VoiceprintMatcher.Voiceprint print = sweep(session, form, System.currentTimeMillis());
            if (print == null) {
                eraseAudio();
                String message = !phrase ? MSG_WEAK : String.format(sweepTooLong ? MSG_PHRASE_SLOW_FORMAT
                        : MSG_PHRASE_WEAK_FORMAT, sessionWord());
                if (selfTest) {
                    lastResult = EnrollSelfTest.failed(name.display, message, true);
                }
                reportDone(gen, false, message, "", 0, "");
                return;
            }
            // Étiquette au curseur de sensibilité actuel (le seuil réel de l'étage 1 en dépend).
            VoiceprintMatcher.Separation separation = print.separation(VoiceprintStore.sensitivity(activity));
            Log.i(TAG, "apprentissage terminé (" + session.name().toLowerCase(java.util.Locale.ROOT) + ", forme "
                    + print.form + ", span " + print.span + ", séparation " + separation.label + ") : "
                    + VoiceprintMatcher.describe(print));
            if (separation == VoiceprintMatcher.Separation.WEAK) {
                Log.w(TAG, "apprentissage : séparation faible, le nom seul risque de réveiller (span " + print.span
                        + ")");
            }
            if (selfTest) {
                EnrollSelfTest.Result result = selfTest(name, phrase);
                lastResult = result;
                if (!result.passed) {
                    reportDone(gen, false, result.reason, "", 0, "");
                    return;
                }
            }
            VoiceprintStore.save(activity, session.file, print);
            if (session == EnrollTarget.WAKE) {
                AppSettings.markLearned(activity, name);
            }
            boolean presenceSaved = false;
            if (session == EnrollTarget.WAKE && presenceWords.size() >= MIN_WORDS) {
                VoiceprintMatcher.Voiceprint pPrint = sweepPresence(System.currentTimeMillis());
                if (pPrint != null) {
                    VoiceprintStore.save(activity, EnrollTarget.PRESENCE.file, pPrint);
                    presenceSaved = true;
                    Log.i(TAG, "apprentissage unifié : « parle » enregistré (" + pPrint.quality().label + ")");
                } else {
                    Log.i(TAG, "apprentissage unifié : « parle » non retenu (qualité insuffisante)");
                }
            }
            reportDone(gen, true, "", print.quality().label, print.clips, separation.label, presenceSaved);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "apprentissage : " + e.getClass().getSimpleName());
            eraseAudio();
            reportDone(gen, false, MSG_SAVE_FAILED, "", 0, "");
        }
    }

    /**
     * Auto-test d'un nom libre sur les clips gardés (modèle Vosk chargé pour la mesure puis fermé). Les clips sont
     * effacés juste après, quoi qu'il arrive. Journal : nombres seulement.
     */
    /**
     * Calibre l'empreinte pour chaque span de {@link VoiceprintMatcher#SWEEP_SPANS} sur les clips en mémoire (embeddings
     * seules), journalise chaque résultat (nombres seulement) et rend celui que choisit {@link VoiceprintMatcher#choose}
     * pour cette forme ; null si aucun ne convient (l'ancienne empreinte reste en place).
     */
    private VoiceprintMatcher.Voiceprint sweep(EnrollTarget session, String form, long nowMs) {
        List<VoiceprintMatcher.Voiceprint> candidates = new ArrayList<>();
        String label = session.name().toLowerCase(java.util.Locale.ROOT);
        // Clips « nom seul » : seulement pour la formule (jamais reçus en forme « name », voir record()).
        List<VoiceprintMatcher.Clip> negatives = VoiceprintMatcher.FORM_HEY_NAME.equals(form) ? alone
                : new ArrayList<VoiceprintMatcher.Clip>();
        Log.i(TAG, "apprentissage, nom seul : " + negatives.size() + " clip(s)"
                + (negatives.isEmpty() ? ", séparation inconnue" : ""));
        for (int span : VoiceprintMatcher.SWEEP_SPANS) {
            VoiceprintMatcher.Voiceprint print = VoiceprintMatcher.calibrate(words, speech, negatives, span, nowMs);
            candidates.add(print);
            Log.i(TAG, "apprentissage, balayage (" + label + ", forme " + form + ") : "
                    + VoiceprintMatcher.describeSpan(print));
        }
        VoiceprintMatcher.Voiceprint chosen = VoiceprintMatcher.choose(candidates, form);
        sweepTooLong = chosen == null && VoiceprintMatcher.FORM_HEY_NAME.equals(form)
                && VoiceprintMatcher.phraseTooLong(candidates);
        Log.i(TAG, "apprentissage, span retenu (" + label + ", forme " + form + ") : "
                + (chosen == null ? "aucun" + (sweepTooLong ? " (formule plus longue que les gabarits)" : "")
                : chosen.span + ", séparation " + chosen.separation(VoiceprintStore.sensitivity(activity)).label));
        return chosen;
    }

    /** 2.0 (séance unifiée) : calibre l'empreinte « parle » à partir de {@link #presenceWords} et de la même lecture {@link #speech}. */
    private VoiceprintMatcher.Voiceprint sweepPresence(long nowMs) {
        List<VoiceprintMatcher.Voiceprint> candidates = new ArrayList<>();
        List<VoiceprintMatcher.Clip> emptyNeg = new ArrayList<>();
        for (int span : VoiceprintMatcher.SWEEP_SPANS) {
            candidates.add(VoiceprintMatcher.calibrate(presenceWords, speech, emptyNeg, span, nowMs));
        }
        return VoiceprintMatcher.choose(candidates, VoiceprintMatcher.FORM_NAME);
    }

    private EnrollSelfTest.Result selfTest(WakeName name, boolean phrase) {
        EnrollSelfTest.Result result;
        short[] reading = joined(speechAudio);
        try {
            File dir = SttModelStore.ensure(activity);
            try (org.vosk.Model model = new org.vosk.Model(dir.getAbsolutePath())) {
                result = EnrollSelfTestRunner.run(model, name, new ArrayList<>(wordAudio), reading, phrase);
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            Log.w(TAG, "auto-test du nom : " + e.getClass().getSimpleName());
            result = EnrollSelfTest.failed(name.display, MSG_SELF_TEST_FAILED, false);
        } finally {
            Arrays.fill(reading, (short) 0);
            eraseAudio();
        }
        Log.i(TAG, String.format(java.util.Locale.ROOT,
                "auto-test du nom : %s (%d/%d reconnus, %d réveil(s) sur %d fenêtres)",
                result.passed ? "réussi" : "échoué", result.recognized, result.confidences.size(), result.readingWakes,
                result.readingWindows));
        return result.erased();
    }

    private static short[] joined(List<short[]> parts) {
        int total = 0;
        for (short[] part : parts) {
            total += part.length;
        }
        short[] out = new short[total];
        int at = 0;
        for (short[] part : parts) {
            System.arraycopy(part, 0, out, at, part.length);
            at += part.length;
        }
        return out;
    }

    // ---- micro et détecteur

    private boolean ensureDetector() {
        if (detector != null) {
            return true;
        }
        try {
            byte[] embedding = readAsset("embedding_model.onnx");
            byte[] wake = readAsset("hey_jarvis_v0.1.onnx");
            detector = new HotwordDetector(embedding, wake);
            return true;
        } catch (Exception | LinkageError e) {
            Log.w(TAG, "détecteur (apprentissage) : " + e.getClass().getSimpleName());
            return false;
        }
    }

    private VoiceprintMatcher.Embedder embedder() {
        final HotwordDetector d = detector;
        return new VoiceprintMatcher.Embedder() {
            @Override
            public float[] embed(short[] block) throws Exception {
                return d.feedEmbedding(block);
            }

            @Override
            public void reset() throws Exception {
                d.reset();
            }
        };
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = activity.getAssets().open(ASSET_DIR + name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** 2.0 : capture mot / formule avec arrêt anticipé VAD (~1,0–1,3 s dès la fin du mot au lieu d'attendre tout le délai). */
    private short[] captureWord(int gen, float maxSeconds, boolean phrase) {
        int maxChunks = Math.max(12, Math.round(maxSeconds * SAMPLE_RATE / HotwordDetector.CHUNK));
        int total = maxChunks * HotwordDetector.CHUNK;
        short[] pcm = new short[total];
        AudioRecord record = openRecord();
        if (record == null) {
            return null;
        }
        AmbientNoiseCheck.WordVad vad = new AmbientNoiseCheck.WordVad(phrase);
        try {
            int got = 0;
            while (got < total && generation.get() == gen) {
                int want = Math.min(HotwordDetector.CHUNK, total - got);
                int n = record.read(pcm, got, want);
                if (n <= 0) {
                    return null;
                }
                int chunkStart = got;
                got += n;
                if (n == HotwordDetector.CHUNK) {
                    float rms = AmbientNoiseCheck.rmsOf(pcm, chunkStart, n);
                    if (vad.feed(rms)) {
                        return Arrays.copyOf(pcm, got);
                    }
                }
            }
            return got == total ? pcm : null;
        } finally {
            releaseRecord(record);
        }
    }

    /** Enregistre {@code seconds} secondes ; null si le micro est inutilisable ou la séance annulée. */
    private short[] capture(int gen, float seconds) {
        int total = Math.round(seconds * SAMPLE_RATE / HotwordDetector.CHUNK) * HotwordDetector.CHUNK;
        short[] pcm = new short[total];
        AudioRecord record = openRecord();
        if (record == null) {
            return null;
        }
        try {
            int got = 0;
            while (got < total && generation.get() == gen) {
                int n = record.read(pcm, got, total - got);
                if (n <= 0) {
                    return null;
                }
                got += n;
            }
            return got == total ? pcm : null;
        } finally {
            releaseRecord(record);
        }
    }

    private AudioRecord openRecord() {
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int bytes = Math.max(min, HotwordDetector.CHUNK * 2 * 4);
        AudioRecord record = null;
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes);
            if (record.getState() == AudioRecord.STATE_INITIALIZED) {
                record.startRecording();
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    return record;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "AudioRecord (apprentissage) : " + e.getClass().getSimpleName());
        }
        releaseRecord(record);
        return null;
    }

    private static void releaseRecord(AudioRecord record) {
        if (record == null) {
            return;
        }
        try {
            if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                record.stop();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "stop AudioRecord (apprentissage) : " + e.getClass().getSimpleName());
        }
        record.release();
    }

    // ---- rappels vers la page

    private void reportStep(String kind, boolean ok, int count, int level, String message) {
        try {
            callbacks.callWithJson("onEnrollStep", new JSONObject().put("kind", kind).put("ok", ok)
                    .put("count", count).put("level", level).put("message", message));
        } catch (JSONException ignored) {
            // les clés sont constantes : ne peut pas arriver
        }
    }

    private void reportDone(int gen, boolean ok, String message, String quality, int samples, String separation) {
        reportDone(gen, ok, message, quality, samples, separation, false);
    }

    /** {@code separation} : « bonne », « moyenne », « faible », « inconnue », ou vide en cas d'échec. */
    private void reportDone(int gen, boolean ok, String message, String quality, int samples, String separation,
                            boolean presenceOk) {
        try {
            callbacks.callWithJson("onEnrollDone", new JSONObject().put("ok", ok).put("message", message)
                    .put("quality", quality).put("samples", samples).put("separation", separation)
                    .put("presenceOk", presenceOk));
        } catch (JSONException ignored) {
            // les clés sont constantes : ne peut pas arriver
        }
        main.post(() -> endSession(gen));
    }

    /** Fin de séance (fil principal) : libère la pause de la veille, sauf si une autre séance a commencé. */
    private void endSession(int gen) {
        if (generation.get() != gen) {
            return;
        }
        setActive(false);
        target = EnrollTarget.WAKE;
        nextName = null;
        try {
            worker.execute(() -> clearSession(gen));
        } catch (RejectedExecutionException e) {
            Log.w(TAG, "séance déjà fermée");
        }
    }
}
