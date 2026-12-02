package app.clovis.pocket;

/**
 * 1.51, lot immédiat : le « Hey » devient obligatoire (partie pure, aucune dépendance Android ni Vosk).
 * <p>
 * Quand le nom est le PREMIER mot rendu par Vosk, rien dans la règle de formule n'exigeait un son avant lui : « Jarvis »
 * dit seul réveillait. Cette classe mesure, sur le tampon de 2 s, le son voisé qui finit à la fin du nom rendu par Vosk :
 * trames de {@link #FRAME_MS} ms comptées en REMONTANT depuis la fin du nom, jusqu'à {@link #LOOKBACK_MS} ms avant le
 * début du nom ; une trame est voisée si son niveau vaut au moins max({@link #NOISE_FACTOR} × bruit, {@link
 * #NAME_PEAK_RATIO} × pic du nom) ; les creux de {@link #MAX_INNER_GAP_MS} ms au plus sont tolérés. Le son qui suit la
 * fin du nom (une commande enchaînée) n'est jamais lu.
 * <p>
 * Le « hey » est entendu (f = 1) si l'UNE des deux conditions tient :
 * <ol>
 * <li>(i) l'avance du son voisé sur le début du nom est entre {@link #FALLBACK_MIN_LEAD_MS} et {@link #MAX_LEAD_MS} ms
 * (le « hey » précède le nom) ;</li>
 * <li>(ii) le « hey » est avalé dans l'horodatage du nom : avance sous {@link #FALLBACK_MIN_LEAD_MS} ms mais durée du son
 * voisé continu, jusqu'à la fin du nom, entre {@link #SWALLOWED_MIN_SPAN_MS} et {@link #SWALLOWED_MAX_SPAN_MS} ms (un
 * « Jarvis » seul mesuré fait 390 ms). Réservée au nom par défaut (« Jarvis », seul mesuré) : les bornes absolues ne
 * valent pas pour un nom libre, qui n'a que (i) jusqu'au lot apprentissage ; et le mot rendu doit durer au moins
 * {@link #SWALLOWED_MIN_NAME_MS} ms.</li>
 * </ol>
 * Dans l'intervalle du nom, un creux n'interrompt jamais la remontée et n'est pas compté (fin faible d'un /s/, pause
 * entre deux mots d'un nom libre) ; le plafond de {@link #MAX_INNER_GAP_MS} ne vaut qu'avant le début du nom.
 * Rien de mesurable (audio trop court, début NaN, silence) : refus, jamais d'acceptation par défaut. La résolution est
 * celle d'une trame (10 ms). Aucun texte, des nombres seulement.
 */
final class HeyCue {
    static final int FRAME_MS = 10;
    /** Remontée au plus avant le DÉBUT du nom (le son avant lui, au-delà de {@link #MAX_LEAD_MS}, est déjà un refus). */
    static final int LOOKBACK_MS = 800;
    static final int MAX_INNER_GAP_MS = 150;
    /** (i) borne basse de l'avance, ms (1.55 : 120 -> 80, les vrais « hey » de l'utilisateur précèdent le nom de 100 à 118 ms). */
    static final int FALLBACK_MIN_LEAD_MS = 80;
    /** = {@code PhraseRule.MAX_UNHEARD_S} en millisecondes. */
    static final int MAX_LEAD_MS = 450;
    /** (ii) bornes de la durée voisée, inclusives, à régler sur les journaux. */
    static final int SWALLOWED_MIN_SPAN_MS = 560;
    static final int SWALLOWED_MAX_SPAN_MS = 1000;
    /** (ii) le « hey » avalé doit être DANS le mot rendu par Vosk : durée minimale de ce mot (défaut 3 de la reprise). */
    static final int SWALLOWED_MIN_NAME_MS = 560;
    static final double NOISE_FACTOR = 3.0;
    static final double NAME_PEAK_RATIO = 0.1;
    /** Refus par « hey » absent suivi d'une acceptation en ce délai (inclusif) : l'utilisateur a répété. */
    static final long REPEAT_WINDOW_MS = 10000;

    private static final int FRAME_SAMPLES = FRAME_MS * WakeDecision.SAMPLE_RATE / 1000;
    private static final int MAX_GAP_FRAMES = MAX_INNER_GAP_MS / FRAME_MS;
    private static final int LOOKBACK_FRAMES = LOOKBACK_MS / FRAME_MS;

    private HeyCue() {
    }

    /** Mesure immuable ; {@link #measurable} faux : tous les nombres valent -1. */
    static final class Measure {
        static final Measure NONE = new Measure(false, -1, -1, -1, -1, -1, -1);

        final boolean measurable;
        /** Début du nom (Vosk) moins début du son voisé, ms ; négatif si le son ne commence qu'après le début du nom. */
        final int leadMs;
        /** Fin du nom moins début du son voisé, ms (durée du son voisé continu qui finit avec le nom). */
        final int spanMs;
        /** Durée du mot rendu par Vosk, ms (journal seulement). */
        final int nameMs;
        /** Millisecondes voisées AVANT le début du nom (journal : montre un « hey » trop faible). */
        final int voicedLeadMs;
        /** Seuil de niveau réellement appliqué, RMS arrondi (journal) ; -1 si non mesurable. */
        final int levelLimit;
        /** Pic du nom, RMS arrondi (journal) ; -1 si non mesurable. */
        final int peak;

        Measure(boolean measurable, int leadMs, int spanMs, int nameMs, int voicedLeadMs) {
            this(measurable, leadMs, spanMs, nameMs, voicedLeadMs, -1, -1);
        }

        Measure(boolean measurable, int leadMs, int spanMs, int nameMs, int voicedLeadMs, int levelLimit, int peak) {
            this.levelLimit = levelLimit;
            this.peak = peak;
            this.measurable = measurable;
            this.leadMs = leadMs;
            this.spanMs = spanMs;
            this.nameMs = nameMs;
            this.voicedLeadMs = voicedLeadMs;
        }
    }

    /** Mesure sur {@code audio} (16 kHz) du nom entre {@code nameStart} et {@code nameEnd} (secondes) ; plancher de bruit en RMS. */
    static Measure measure(short[] audio, double nameStart, double nameEnd, double noiseFloor) {
        if (audio == null || Double.isNaN(nameStart) || Double.isNaN(nameEnd) || Double.isNaN(noiseFloor)
                || nameStart < 0 || !(nameEnd > nameStart)) {
            return Measure.NONE;
        }
        long end = Math.round(nameEnd * WakeDecision.SAMPLE_RATE);
        long start = Math.round(nameStart * WakeDecision.SAMPLE_RATE);
        if (end > audio.length) {
            if (end - audio.length > FRAME_SAMPLES) {
                return Measure.NONE;
            }
            end = audio.length;
        }
        int nameFrames = (int) ((end - start) / FRAME_SAMPLES);
        if (nameFrames < 1) {
            return Measure.NONE;
        }
        int endSample = (int) end;
        double peak = 0.0;
        for (int k = 0; k < nameFrames; k++) {
            peak = Math.max(peak, frameRms(audio, endSample - (k + 1) * FRAME_SAMPLES));
        }
        if (!(peak > 0.0)) {
            return Measure.NONE;
        }
        double limit = Math.max(NOISE_FACTOR * Math.max(0.0, noiseFloor), NAME_PEAK_RATIO * peak);
        int last = -1;
        int gap = 0;
        int voicedLead = 0;
        for (int k = 0; k < nameFrames + LOOKBACK_FRAMES; k++) {
            int from = endSample - (k + 1) * FRAME_SAMPLES;
            if (from < 0) {
                break;
            }
            if (frameRms(audio, from) >= limit) {
                last = k;
                gap = 0;
                if (k >= nameFrames) {
                    voicedLead++;
                }
            } else if (k >= nameFrames && ++gap > MAX_GAP_FRAMES) {
                break;
            }
        }
        if (last < 0) {
            return Measure.NONE;
        }
        long soundStart = endSample - (long) (last + 1) * FRAME_SAMPLES;
        int span = (last + 1) * FRAME_MS;
        int lead = (int) Math.round((start - soundStart) * 1000.0 / WakeDecision.SAMPLE_RATE);
        int nameMs = (int) Math.round((nameEnd - nameStart) * 1000.0);
        return new Measure(true, lead, span, nameMs, voicedLead * FRAME_MS, (int) Math.round(limit),
                (int) Math.round(peak));
    }

    /** f : le « hey » est-il entendu ? Mesure absente ou non mesurable : faux. */
    static boolean heyHeard(Measure m, WakeName name) {
        if (m == null || !m.measurable) {
            return false;
        }
        boolean heyBeforeName = heyBeforeName(m);
        boolean defaultName = name == null || name.isDefault;
        boolean heySwallowed = defaultName && m.leadMs < FALLBACK_MIN_LEAD_MS && m.nameMs >= SWALLOWED_MIN_NAME_MS
                && m.spanMs >= SWALLOWED_MIN_SPAN_MS && m.spanMs <= SWALLOWED_MAX_SPAN_MS;
        return heyBeforeName || heySwallowed;
    }

    /** Règle (i) seule : un son voisé précède réellement le nom (avance entre les deux bornes) ; mesure absente : faux. */
    static boolean heyBeforeName(Measure m) {
        return m != null && m.measurable && m.leadMs >= FALLBACK_MIN_LEAD_MS && m.leadMs <= MAX_LEAD_MS;
    }

    /** Ligne du démarrage (constantes, nombres seulement). */
    static String describe() {
        return "indice hey repli avance " + FALLBACK_MIN_LEAD_MS + "-" + MAX_LEAD_MS + " ms, durée "
                + SWALLOWED_MIN_SPAN_MS + "-" + SWALLOWED_MAX_SPAN_MS + " ms";
    }

    /** Champ du journal {@code diag2} : {@code hey=av/dur/nom/voisé/lim/règle/f} (nombres ; -1 si non mesurable). */
    static String field(Measure m, boolean heard) {
        Measure v = m == null ? Measure.NONE : m;
        return "hey=av" + v.leadMs + "/dur" + v.spanMs + "/nom" + v.nameMs + "/voisé" + v.voicedLeadMs + "/lim"
                + v.levelLimit + "/pic" + v.peak + "/repli/f" + (heard ? 1 : 0);
    }

    private static double frameRms(short[] audio, int from) {
        double sum = 0.0;
        for (int i = from; i < from + FRAME_SAMPLES; i++) {
            sum += (double) audio[i] * audio[i];
        }
        return Math.sqrt(sum / FRAME_SAMPLES);
    }

    /**
     * Suite d'un refus par « hey » absent (compteurs durables refusHey et refusHeyPuisAccepte10s). L'horloge est en
     * entrée ; les instants restent en mémoire.
     */
    static final class Trail {
        static final int NONE = 0;
        static final int REFUSED = 1;
        static final int REPEATED = 2;

        private long refusedAt = -1;

        /** Un verdict de l'étage 2 ; rend {@link #REFUSED}, {@link #REPEATED} (accepté en {@link #REPEAT_WINDOW_MS} après) ou {@link #NONE}. */
        int onVerdict(long nowMs, boolean accepted, boolean heyRefused) {
            if (heyRefused) {
                refusedAt = nowMs;
                return REFUSED;
            }
            if (!accepted) {
                return NONE;
            }
            boolean repeated = refusedAt >= 0 && nowMs - refusedAt <= REPEAT_WINDOW_MS;
            refusedAt = -1;
            return repeated ? REPEATED : NONE;
        }
    }
}
