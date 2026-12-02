package app.clovis.pocket;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 1.43 : façade statique mince de la MESURE de l'éveil (fichier {@code files/trace/eveil.log}). Toute la logique est dans
 * {@link WakeStats}, {@link WakeStatsLine}, {@link WakeRetry}, {@link WakeChain} (java pur, bancs sur PC). Ici : le jour
 * local, le verrou, le fichier, la minuterie.
 * <ul>
 * <li>Aucun micro, aucun second {@code AudioRecord} : les appels viennent des fils qui lisent déjà le micro.</li>
 * <li>Toute méthode d'événement avale ses erreurs : la mesure ne casse jamais l'éveil. Avant {@link #init} : sans effet.</li>
 * <li>Écriture SEULEMENT à la minuterie de 15 minutes et à {@link #flush} (onDestroy) : jamais à un événement, pour que
 * l'heure du fichier ne date pas une acceptation. Fichier réécrit en entier (temporaire puis renommage) sur un fil
 * à part ; 31 jours, 64 Kio ({@link WakeStatsLine#render}).</li>
 * <li>Vie privée : des entiers, des classes fermées, la date du jour ; aucun texte, aucun son, aucun nom de périphérique.</li>
 * </ul>
 */
final class WakeStatsBook {
    private static final String TAG = "ClovisWakeStats";
    /** Valeur de la clé {@code v} de la ligne V : version de l'app qui écrit. */
    static final int VERSION_CODE = 51;
    static final long TIMER_MINUTES = 15;
    static final int DEFAULT_DUMP_DAYS = 7;
    private static final long FLUSH_WAIT_MS = 1500;

    private static final Object LOCK = new Object();
    private static File file;
    private static ExecutorService writer;
    private static WakeStats today;
    private static WakeRetry retry;
    /** Jours déjà finis (relus du fichier ou clos pendant l'exécution), sans le jour courant. */
    private static final List<WakeStats.Snapshot> past = new ArrayList<>();
    private static boolean dirty;
    /** Jour local en cache (le fil audio n'alloue pas de formateur à chaque bloc). */
    private static final WakeStats.DayCache DAYS = new WakeStats.DayCache(TimeZone::getDefault);
    /** Mode du micro vu à la dernière ouverture : les attentes de {@link WakeRetry} ne sont vidées que s'il change. */
    private static String retryMode = "";
    /** 1.57 : collecte des scores absolus de l'étage 1 et de la voie du « hey » (nombres seulement, rien sur disque). */
    private static final WakeScoreTally TALLY = new WakeScoreTally((id, key) -> today.addTally(id, key));
    /** 1.51 : suite d'un refus par « hey » absent (refusHey, refusHeyPuisAccepte10s). */
    private static final HeyCue.Trail HEY_TRAIL = new HeyCue.Trail();
    /** Niveau de la dernière fenêtre close et du dernier bloc : le niveau d'un événement est le plus haut des deux. */
    private static int windowLevel;
    private static int blockLevel;

    private WakeStatsBook() {
    }

    /** Idempotent ; appelé par chaque entrée qui a un contexte (WakeService, dumpsys). */
    static void init(Context context) {
        try {
            synchronized (LOCK) {
                if (file != null) {
                    return;
                }
                File target = new File(context.getApplicationContext().getFilesDir(), "trace/eveil.log");
                List<WakeStats.Snapshot> loaded = WakeStatsLine.parseAll(readBounded(target));
                String day = dayNow();
                past.clear();
                WakeStats current = null;
                for (WakeStats.Snapshot s : loaded) {
                    if (s.day().equals(day)) {
                        current = WakeStats.from(s);
                    } else {
                        past.add(s);
                    }
                }
                prunePast(day);
                today = current == null ? new WakeStats(day) : current;
                retry = new WakeRetry(today);
                ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "clovis-eveil");
                    thread.setDaemon(true);
                    return thread;
                });
                timer.scheduleWithFixedDelay(WakeStatsBook::onTimer, TIMER_MINUTES, TIMER_MINUTES, TimeUnit.MINUTES);
                writer = timer;
                file = target;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : ouverture impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ---- événements (une ligne chacun dans WakeService)

    /** Fenêtre de 4,8 s close : case de la ligne F, fenêtre muette (niveau 0). */
    static void onWindow(String micModeKey, int level, float score, boolean permitted) {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                windowLevel = level;
                if (!permitted) {
                    return; // micro ouvert pour un bouton ou une écoute de suite : la veille n'écoute pas, rien ne se compte
                }
                today.addWindowMax(WakeChain.mode(micModeKey), level, score);
                if (level == 0) {
                    today.addMuted();
                }
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : fenêtre impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /**
     * Un bloc de l'étage 1. {@code rearm} : sa {@link WakeGate.Rearm#blockReason} (pure) est lue ici ; {@code cooled} = le
     * réfractaire de 2 s est passé ; {@code permitted} = mot d'éveil permis et pas d'arrêt demandé. Compte « bloqué » quand le score atteint le
     * seuil, l'éveil est permis, et quelque chose empêche pourtant le déclenchement.
     */
    static void onBlock(long nowMs, float score, float threshold, int level, WakeGate.Rearm rearm,
                        boolean cooled, boolean permitted) {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                blockLevel = level;
                if (!permitted) {
                    return;
                }
                retry.onBlock(nowMs, score, threshold, level);
                if (score >= threshold && (rearm.blockReason(score, threshold, nowMs) != WakeGate.Rearm.Block.NONE || !cooled)) {
                    today.addBlocked();
                }
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : bloc impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Verdict de l'étage 2 (accepté ou refusé) : N, R, D, T, et la suite (S, A) par {@link WakeRetry}. */
    static void onVerdict(WakeVerifier.Outcome outcome, float stage1Score, float threshold, long verifyMs,
                          boolean cosine) {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                long now = SystemClock.elapsedRealtime();
                int level = Math.max(windowLevel, blockLevel);
                today.addS1Gap(Math.max(0, Math.round((stage1Score - threshold) * 1000f)));
                today.addNameConfidence(outcome.nameConf);
                if (outcome.endGapCs >= 0) {
                    today.addEndGap(outcome.endGapCs);
                }
                today.addVerifyMs(verifyMs);
                TALLY.onVerdict(now, cosine, outcome.accepted, outcome.heyRefused, stage1Score, outcome.heyPath);
                int heyEvent = HEY_TRAIL.onVerdict(now, outcome.accepted, outcome.heyRefused);
                if (heyEvent == HeyCue.Trail.REFUSED) {
                    today.addHeyRefused();
                } else if (heyEvent == HeyCue.Trail.REPEATED) {
                    today.addHeyRepeated();
                }
                if (outcome.accepted) {
                    today.addOk();
                    retry.onAccepted(now, level);
                } else {
                    WakeReject reason = outcome.reject == null ? WakeReject.other() : outcome.reject;
                    today.addRejected(reason, outcome.firstWord);
                    retry.onRejected(now, reason, level);
                }
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : verdict impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Exception de l'étage 2 : un refus (rej) compté à part (exc). */
    static void onException() {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                today.addException();
                retry.onRejected(SystemClock.elapsedRealtime(), WakeReject.other(), Math.max(windowLevel, blockLevel));
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : exception impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Déclenchement de l'étage 1 sorti sans verdict (micro perdu, arrêt). */
    static void onNoVerdict() {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                today.addNoVerdict();
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : sortie sans verdict impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Cran de relèvement du seuil (nombre de crans) : plus haut cran du jour (N garde, V raise_max). */
    static void onGuard(int steps) {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                today.noteGuardSteps(steps);
                today.setValue("raise_max", Integer.toString(Math.max(0, Math.min(99, steps))));
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : relèvement impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Geste au micro : bouton micro, widget ou appui long (nombres seulement). */
    static void onMicGesture() {
        withRetry(true);
    }

    /** STOP, « annule » ou appui long. */
    static void onStop() {
        withRetry(false);
    }

    /** 1.66 : ordre de silence reconnu (nombre seulement). */
    static void onSilence() {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                today.addSilence();
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : silence impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** 1.66 : parole coupée par le mot d'éveil (nombre seulement). */
    static void onBargeCut() {
        bargeCount(false);
    }

    /** 1.66 : coupure suivie d'une commande vide, donc douteuse (nombre seulement). */
    static void onBargeDoubt() {
        bargeCount(true);
    }

    private static void bargeCount(boolean doubt) {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                if (doubt) {
                    today.addBargeDoubt();
                } else {
                    today.addBargeCut();
                }
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : coupure impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Commande vide après un mot d'éveil. */
    static void onEmptyCommand() {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                retry.onEmptyCommand();
                TALLY.onEmptyCommand(SystemClock.elapsedRealtime());
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : commande vide impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** 1.57 : une commande non vide part après un mot d'éveil (compte sc_ok_envoye si une acceptation attend). */
    static void onCommandSent() {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                TALLY.onCommandSent(SystemClock.elapsedRealtime());
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : commande envoyée impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Le micro de veille vient de s'ouvrir : ligne V (réglages et chaîne), lue sur l'AudioRecord déjà ouvert. */
    static void onMicOpened(Context context, android.media.AudioRecord record, WakeEngine engine,
                            VoiceprintMatcher.Voiceprint print, String separation) {
        try {
            WakeChain.Chain chain = WakeChainProbe.read(context, record);
            int sens = Math.max(0, VoiceprintStore.sensitivity(context));
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                String modeKey = WakeChain.mode(WakeBus.micMode.key());
                if (!modeKey.equals(retryMode)) {
                    retry.reset();
                    retryMode = modeKey;
                }
                today.setValue("v", Integer.toString(VERSION_CODE));
                today.setValue("mode", WakeChain.mode(WakeBus.micMode.key()));
                today.setValue("forme", WakeChain.form(print == null ? "" : print.form));
                today.setValue("span", Integer.toString(print == null ? 0 : Math.max(0, Math.min(999, print.span))));
                today.setValue("sep", WakeChain.separation(separation));
                today.setValue("seuil", milli(engine.threshold()));
                today.setValue("base", milli(print == null ? WakeEngine.MODEL_THRESHOLD
                        : print.effectiveThreshold(VoiceprintStore.sensitivity(context))));
                today.setValue("relax", milli(print == null ? 0f : WakeEngine.STAGE1_RELAX));
                today.setValue("sens", Integer.toString(sens));
                today.setValues(chain.toValues());
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : chaîne du micro impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Écrit tout de suite (onDestroy). Attente bornée : l'arrêt du service ne bloque jamais. */
    static void flush() {
        try {
            Future<?> done = submitWrite(true);
            if (done != null) {
                done.get(FLUSH_WAIT_MS, TimeUnit.MILLISECONDS);
            }
        } catch (Exception e) {
            Log.w(TAG, "mesure : écriture finale impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ---- lecture (dumpsys ... eveil [N])

    /** {@code dumpsys activity service app.clovis.pocket/.BridgeService eveil [N]} : les N derniers jours (7 par défaut). */
    static void dump(Context context, PrintWriter out, String[] args) {
        try {
            init(context);
            int days = DEFAULT_DUMP_DAYS;
            if (args.length > 1) {
                try {
                    days = Math.max(1, Math.min(WakeStatsLine.MAX_DAYS, Integer.parseInt(args[1])));
                } catch (NumberFormatException e) {
                    days = DEFAULT_DUMP_DAYS;
                }
            }
            List<WakeStats.Snapshot> all;
            synchronized (LOCK) {
                all = snapshots();
            }
            int from = Math.max(0, all.size() - days);
            String text = WakeStatsLine.render(all.subList(from, all.size()));
            out.print(text.isEmpty() ? "eveil : aucune mesure\n" : text);
        } catch (RuntimeException e) {
            out.println("eveil : illisible (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ---- interne

    private static void withRetry(boolean mic) {
        try {
            synchronized (LOCK) {
                if (today == null) {
                    return;
                }
                rollIfNeeded();
                long now = SystemClock.elapsedRealtime();
                if (mic) {
                    retry.onMicGesture(now);
                } else {
                    retry.onStopGesture(now);
                    TALLY.onStop(now);
                }
                dirty = true;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : geste impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Changement de jour local : le jour fini part dans {@code past}, un jour neuf commence (aucune écriture ici). */
    private static void rollIfNeeded() {
        String day = dayNow();
        if (day.equals(today.day())) {
            return;
        }
        if (!today.isEmpty()) {
            past.add(today.snapshot());
        }
        WakeStats next = null;
        for (Iterator<WakeStats.Snapshot> it = past.iterator(); it.hasNext(); ) {
            WakeStats.Snapshot s = it.next();
            if (s.day().equals(day)) {
                next = WakeStats.from(s);
                it.remove();
            }
        }
        today = next == null ? new WakeStats(day) : next;
        retry = new WakeRetry(today);
        prunePast(day);
        windowLevel = 0;
        blockLevel = 0;
        dirty = true;
    }

    /** Jours finis bornés en mémoire : au plus 31, aucun jour futur lointain (horloge fausse) ni trop ancien. */
    private static void prunePast(String day) {
        List<WakeStats.Snapshot> kept = WakeStats.keepRecent(past, day);
        past.clear();
        past.addAll(kept);
    }

    /** Jours finis puis jour courant (s'il n'est pas vide), par date croissante. */
    private static List<WakeStats.Snapshot> snapshots() {
        List<WakeStats.Snapshot> all = new ArrayList<>(past);
        if (!today.isEmpty()) {
            all.add(today.snapshot());
        }
        return all;
    }

    private static void onTimer() {
        try {
            submitWrite(false);
        } catch (RuntimeException e) {
            Log.w(TAG, "mesure : minuterie impossible (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Prend le texte sous le verrou, l'écrit sur le fil de trace ; rend null si rien n'a changé (et {@code force} faux). */
    private static Future<?> submitWrite(boolean force) {
        final List<WakeStats.Snapshot> all;
        final File target;
        final ExecutorService executor;
        final long dayStart;
        synchronized (LOCK) {
            if (today == null || !(dirty || force)) {
                return null;
            }
            rollIfNeeded();
            all = snapshots();
            dayStart = DAYS.startMs();
            target = file;
            executor = writer;
            dirty = false;
        }
        return executor.submit(() -> {
            try {
                writeAtomic(target, WakeStatsLine.render(all), dayStart);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "mesure : écriture impossible (" + e.getClass().getSimpleName() + ")");
                synchronized (LOCK) {
                    dirty = true;
                }
            }
        });
    }

    private static void writeAtomic(File target, String text, long dayStart) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("dossier de mesure impossible");
        }
        File temp = new File(parent, target.getName() + ".tmp");
        Files.write(temp.toPath(), text.getBytes(StandardCharsets.UTF_8));
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        // La date du fichier ne doit pas être plus fine que le jour : minuit local du jour courant.
        if (dayStart > 0) {
            target.setLastModified(dayStart);
        }
    }

    /** Lit au plus 64 Kio + 1 ; fichier absent ou illisible : texte vide (la mesure repart de zéro). */
    private static String readBounded(File source) {
        if (!source.isFile()) {
            return "";
        }
        try (InputStream in = new FileInputStream(source)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int n;
            while (total <= WakeStatsLine.MAX_BYTES && (n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                total += n;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "mesure : lecture impossible (" + e.getClass().getSimpleName() + ")");
            return "";
        }
    }

    private static String dayNow() {
        return DAYS.dayOf(System.currentTimeMillis());
    }

    private static String milli(float value) {
        return Integer.toString(Math.max(0, Math.min(1000, Math.round(value * 1000f))));
    }
}
