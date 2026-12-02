package app.clovis.pocket;

import app.clovis.pocket.CopilotWatcher.Item;
import app.clovis.pocket.CopilotWatcher.Snapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Machine à états de la question « Monsieur ? Êtes-vous présent ? » (pure : le temps est passé en paramètre). Une question
 * par (boot, id, rev) au plus, espacement minimal, plafond horaire, mutisme après deux questions sans réponse.
 * Non thread-safe : fil principal seulement.
 */
final class PresenceGate {
    static final long WINDOW_MS = 8000;
    /** Cadence (cahier 1.15 §5.4) : au moins 60 s entre deux questions. */
    static final long MIN_GAP_MS = 60000;
    /** Règle 1.14 gardée pour un dossier sans âge connu seulement (voir {@link #admissible}). */
    static final long SAME_ID_GAP_MS = 1800000;
    /** Défaut de {@code copilot_per_hour} ; le plafond réel est relu dans les préférences à chaque question. */
    static final int MAX_PER_HOUR = 8;
    /** Défaut de {@code copilot_ask_window_s} (120 s) quand le serveur ne le dit pas. */
    static final long DEFAULT_ASK_WINDOW_MS = 120000;
    /** Après une question spontanée, les chemins A et B livrent le dossier qui l'a déclenchée (décision 4). */
    static final long TRIGGER_WINDOW_MS = 30000;
    static final int MAX_UNANSWERED = 2;
    /** 1.41 : plafond horaire des questions déclenchées par un message du PC (contrat : 6 annonces par heure). */
    static final int PC_MAX_PER_HOUR = 6;
    static final long ASK_TIMEOUT_MS = 20000;
    /** Garde-fou interne : une vérification fraîche ou une fenêtre qui ne rend jamais de résultat ne bloque pas la suite. */
    static final long STALE_MS = 30000;
    private static final long HOUR_MS = 3600000;

    static final String QUESTION = UiText.t("presence_question", "Monsieur ? Êtes-vous présent ?");
    static final String QUESTION_MADAME = UiText.t("presence_question_madam", "Madame ? Êtes-vous présente ?");
    static final String QUESTION_NONE = UiText.t("presence_question_none", "Vous êtes là ?");
    static final String PREPARING_SAY = UiText.t("headless_preparing", "Je prépare le message, un instant.");

    private static final List<String> PARLE_PHRASES = Arrays.asList("parle", "parles", "parlez", "parle moi",
            "je t ecoute", "je vous ecoute", "vas y parle", "oui parle", "je suis la");

    /** Question selon la forme d'adresse ({@code monsieur} / {@code madame} / {@code aucune}) ; autre valeur : monsieur. */
    static String question(String addressForm) {
        if (SettingValues.ADDRESS_MADAME.equals(addressForm)) {
            return QUESTION_MADAME;
        }
        return SettingValues.ADDRESS_NONE.equals(addressForm) ? QUESTION_NONE : QUESTION;
    }

    /** Vrai si le texte est l'une des trois formes de la question spontanée. */
    static boolean isQuestion(String text) {
        return QUESTION.equals(text) || QUESTION_MADAME.equals(text) || QUESTION_NONE.equals(text);
    }

    enum Phase { IDLE, CHECKING, ASKING, WINDOW, DELIVERING }

    /** Suite donnée à une commande du mot d'éveil (chemin A). */
    static final class Command {
        enum Kind { NONE, DELIVER, PREPARING }

        final Kind kind;
        final Item item;
        final String say;

        private Command(Kind kind, Item item, String say) {
            this.kind = kind;
            this.item = item;
            this.say = say;
        }
    }

    private static final Command NO_COMMAND = new Command(Command.Kind.NONE, null, null);

    private Phase phase = Phase.IDLE;
    private long phaseSince;
    private String boot = "";
    private boolean enabled;
    private List<Item> ready = Collections.emptyList();
    private int preparing;

    private final Set<String> asked = new HashSet<>();
    private final Map<String, Long> askedAtById = new HashMap<>();
    private final ArrayDeque<Long> askTimes = new ArrayDeque<>();
    private boolean hasAsked;
    private long lastAskAt;
    private int unanswered;
    // 1.41 : compteurs à part pour le rang du PC (b9 + 8 chiffres). Écart de 60 s (lastAskAt) commun.
    private final ArrayDeque<Long> pcAskTimes = new ArrayDeque<>();
    private int pcUnanswered;
    private boolean undoPc;
    private Item candidate;
    private long askWindowMs = DEFAULT_ASK_WINDOW_MS;
    /** Dossier qui a déclenché la dernière question dite (vide : aucune). */
    private String askedId = "";

    // de quoi défaire la dernière question (contrôle de dernière seconde refusé)
    private List<String> undoTriplets = Collections.emptyList();
    private Map<String, Long> undoIdTimes = Collections.emptyMap();
    private boolean undoHadAsked;
    private long undoLastAskAt;
    private String undoAskedId = "";

    void onSnapshot(String newBoot, boolean newEnabled, List<Item> newReady, int newPreparing, long now) {
        onSnapshot(newBoot, newEnabled, newReady, newPreparing, askWindowMs, now);
    }

    /** {@code newAskWindowMs} : délai maximal, après qu'un dossier est prêt, pour poser la question (§5.4). */
    void onSnapshot(String newBoot, boolean newEnabled, List<Item> newReady, int newPreparing, long newAskWindowMs,
                    long now) {
        if (!newBoot.equals(boot)) {
            asked.clear();
            askedAtById.clear();
            askedId = "";
            boot = newBoot;
        }
        askWindowMs = newAskWindowMs > 0 ? newAskWindowMs : DEFAULT_ASK_WINDOW_MS;
        enabled = newEnabled;
        ready = Collections.unmodifiableList(new ArrayList<>(newReady));
        preparing = newPreparing;
    }

    /** Candidat à la question, ou null. Un candidat passe la porte en CHECKING (le coordinateur fait alors un sondage frais). */
    Item nextToAsk(boolean quiet, long now) {
        return nextToAsk(quiet, now, MAX_PER_HOUR);
    }

    /** {@code perHour} : plafond horaire (réglage {@code copilot_per_hour}), relu par l'appelant à chaque question. */
    Item nextToAsk(boolean quiet, long now, int perHour) {
        releaseStale(now);
        if (!quiet || !enabled || phase != Phase.IDLE) {
            return null;
        }
        if (hasAsked && now - lastAskAt < MIN_GAP_MS) {
            return null;
        }
        pruneHour(now);
        // Un dossier ou un rappel admissible passe toujours avant le rang du PC ; s'il est bloqué (mutisme, plafond),
        // le PC attend derrière lui au lieu de contourner ses compteurs.
        Item regular = firstAdmissible(false, now);
        Item item = regular;
        if (regular != null) {
            if (muted() || askTimes.size() >= Math.max(1, perHour)) {
                return null;
            }
        } else {
            if (pcMuted() || pcAskTimes.size() >= PC_MAX_PER_HOUR) {
                return null;
            }
            item = firstAdmissible(true, now);
        }
        if (item == null) {
            return null;
        }
        candidate = item;
        setPhase(Phase.CHECKING, now);
        return item;
    }

    private Item firstAdmissible(boolean pc, long now) {
        for (Item item : ready) {
            if ((CopilotKinds.isPcId(item.id) || CopilotKinds.isTopoId(item.id)) == pc && admissible(item, now)) {
                return item;
            }
        }
        return null;
    }

    /**
     * Résultat du sondage frais (wait=0). Vrai (question à dire, phase ASKING) seulement si le serveur n'est pas occupé, sans
     * carte, et si le candidat est toujours prêt ; marque alors TOUS les éléments prêts du moment comme demandés.
     */
    boolean onFreshCheck(Snapshot fresh, long now) {
        if (phase != Phase.CHECKING) {
            return false;
        }
        boolean stillReady = false;
        if (fresh != null && fresh.enabled && fresh.boot.equals(boot) && !fresh.busy && !fresh.awaiting) {
            for (Item item : fresh.ready) {
                if (candidate != null && item.id.equals(candidate.id)) {
                    stillReady = true;
                }
            }
        }
        if (!stillReady) {
            candidate = null;
            setPhase(Phase.IDLE, now);
            return false;
        }
        undoHadAsked = hasAsked;
        undoLastAskAt = lastAskAt;
        List<String> added = new ArrayList<>();
        Map<String, Long> previousIdTimes = new HashMap<>();
        for (Item item : fresh.ready) {
            String triplet = triplet(item);
            if (asked.add(triplet)) {
                added.add(triplet);
            }
            if (!previousIdTimes.containsKey(item.id)) {
                previousIdTimes.put(item.id, askedAtById.get(item.id));
            }
            askedAtById.put(item.id, now);
        }
        undoTriplets = added;
        undoIdTimes = previousIdTimes;
        undoAskedId = askedId;
        askedId = candidate.id;
        hasAsked = true;
        lastAskAt = now;
        undoPc = CopilotKinds.isPcId(candidate.id) || CopilotKinds.isTopoId(candidate.id);
        if (undoPc) {
            pcAskTimes.addLast(now);
            pcUnanswered++;
        } else {
            askTimes.addLast(now);
            unanswered++;
        }
        setPhase(Phase.ASKING, now);
        return true;
    }

    /** Contrôle de dernière seconde refusé : la question compte comme non posée. */
    void onAskAborted(long now) {
        if (phase != Phase.ASKING) {
            return;
        }
        asked.removeAll(undoTriplets);
        for (Map.Entry<String, Long> entry : undoIdTimes.entrySet()) {
            if (entry.getValue() == null) {
                askedAtById.remove(entry.getKey());
            } else {
                askedAtById.put(entry.getKey(), entry.getValue());
            }
        }
        hasAsked = undoHadAsked;
        lastAskAt = undoLastAskAt;
        ArrayDeque<Long> times = undoPc ? pcAskTimes : askTimes;
        if (!times.isEmpty()) {
            times.removeLast();
        }
        if (undoPc && pcUnanswered > 0) {
            pcUnanswered--;
        } else if (!undoPc && unanswered > 0) {
            unanswered--;
        }
        undoTriplets = Collections.emptyList();
        undoIdTimes = Collections.emptyMap();
        askedId = undoAskedId;
        candidate = null;
        setPhase(Phase.IDLE, now);
    }

    /** La question vient d'être dite : fenêtre « parle » si l'empreinte existe, sinon fin (chemin A seul). */
    void onAskSpoken(boolean presenceLearned, long now) {
        if (phase != Phase.ASKING) {
            return;
        }
        setPhase(presenceLearned ? Phase.WINDOW : Phase.IDLE, now);
    }

    /** Question jamais finie de dire : abandon, jamais de fenêtre. */
    void onAskTimeout(long now) {
        if (phase == Phase.ASKING) {
            setPhase(Phase.IDLE, now);
        }
    }

    /** ACCEPTED : passe en DELIVERING et rend le plus ancien dossier prêt ; sinon IDLE et null. */
    Item onWindowResult(PresenceWindow.Result r, long now) {
        if (phase != Phase.WINDOW) {
            return null;
        }
        if (r == PresenceWindow.Result.ACCEPTED) {
            Item item = itemForCommand(now);
            if (item != null) {
                answered(item);
                setPhase(Phase.DELIVERING, now);
                return item;
            }
        }
        setPhase(Phase.IDLE, now);
        return null;
    }

    /** Le plus ancien dossier prêt, ou null (ordre de Q12 de 1.14). */
    Item itemForCommand() {
        return enabled && !ready.isEmpty() ? ready.get(0) : null;
    }

    /**
     * Dossier à livrer pour « parle » (chemins A et B). Dans les {@link #TRIGGER_WINDOW_MS} qui suivent une question
     * spontanée : celui qui l'a déclenchée, s'il est encore prêt (la question vient du message qui vient d'arriver, pas d'un
     * vieux dossier). Sinon le plus ancien.
     */
    Item itemForCommand(long now) {
        if (enabled && hasAsked && !askedId.isEmpty() && now - lastAskAt <= TRIGGER_WINDOW_MS) {
            for (Item item : ready) {
                if (item.id.equals(askedId)) {
                    return item;
                }
            }
        }
        return itemForCommand();
    }

    /**
     * 1.33 : jusqu'à quand une commande captée après le mot d'éveil peut être vérifiée comme « parle » par la grammaire
     * fermée (voir {@link CommandParle}) : {@code lastAskAt + askWindowMs} si le copilote est actif, qu'une question a été
     * posée (dossier connu de cette session du serveur), qu'un dossier est prêt et que la livraison n'est pas en cours ;
     * sinon 0. Passé ce délai : 0.
     */
    long parleExpectedUntil(long now) {
        if (!enabled || !hasAsked || askedId.isEmpty() || ready.isEmpty() || phase == Phase.DELIVERING) {
            return 0;
        }
        long until = lastAskAt + askWindowMs;
        return now <= until ? until : 0;
    }

    /** 1.42 : un dossier est prêt à être livré (sans exiger de question posée : « à la demande », le copilote se tait). */
    boolean parleReady() {
        return enabled && !ready.isEmpty() && phase != Phase.DELIVERING;
    }

    /** Vrai si la commande suivant le mot d'éveil est « parle » (ou une formule équivalente). */
    static boolean isParleCommand(String command) {
        return PARLE_PHRASES.contains(WakePhrase.normalize(command));
    }

    /**
     * Chemin A : « Jarvis, parle ». DELIVER (item à livrer, {@code host.deliver(id, "wake")}), PREPARING (dire
     * {@link #PREPARING_SAY}) ou NONE (la commande suit son cours normal). Marche sans question posée ni empreinte « parle ».
     */
    Command onWakeCommand(String command, long now) {
        if (!isParleCommand(command) || phase == Phase.DELIVERING) {
            return NO_COMMAND;
        }
        Item item = itemForCommand(now);
        if (item != null) {
            cancel(now);
            answered(item);
            setPhase(Phase.DELIVERING, now);
            return new Command(Command.Kind.DELIVER, item, null);
        }
        if (enabled && preparing > 0) {
            return new Command(Command.Kind.PREPARING, null, PREPARING_SAY);
        }
        return NO_COMMAND;
    }

    int preparing() {
        return preparing;
    }

    /** Fin de l'exécution de livraison. */
    void onDelivered(long now) {
        if (phase == Phase.DELIVERING) {
            setPhase(Phase.IDLE, now);
        }
    }

    /** Mot d'éveil confirmé, bouton micro, page au premier plan : lève le mutisme. */
    void onUserGesture() {
        unanswered = 0;
        pcUnanswered = 0;
    }

    /** Une réponse de l'utilisateur à un dossier ou à un message du PC : remet à zéro le compteur de son côté. */
    private void answered(Item item) {
        if (CopilotKinds.isPcId(item.id) || CopilotKinds.isTopoId(item.id)) {
            pcUnanswered = 0;
        } else {
            unanswered = 0;
        }
    }

    /** CHECKING, ASKING ou WINDOW -> IDLE (la question reste comptée si elle a déjà été dite). */
    void cancel(long now) {
        if (phase == Phase.CHECKING || phase == Phase.ASKING || phase == Phase.WINDOW) {
            candidate = null;
            setPhase(Phase.IDLE, now);
        }
    }

    boolean muted() {
        return unanswered >= MAX_UNANSWERED;
    }

    /** Mutisme du rang du PC seulement (1.41) : n'éteint pas les questions des dossiers, et inversement. */
    boolean pcMuted() {
        return pcUnanswered >= MAX_UNANSWERED;
    }

    boolean windowPending(long now) {
        return phase == Phase.WINDOW && now - phaseSince <= STALE_MS;
    }

    Phase phase() {
        return phase;
    }

    /**
     * Dossier à demander : jamais déjà demandé (une question par version, cahier 1.15 §5.4) et prêt depuis moins de la
     * fenêtre. La règle 1.14 « même id : 30 min » ne vaut plus que pour un dossier sans âge connu (ancien serveur sans
     * {@code age_s}), où la fenêtre ne protège pas : avec l'âge, la suite d'une conversation se redemande tout de suite.
     */
    boolean admissible(Item item, long now) {
        if (asked.contains(triplet(item))) {
            return false;
        }
        Long last = askedAtById.get(item.id);
        if (!item.ageKnown && last != null && now - last <= SAME_ID_GAP_MS) {
            return false;
        }
        return withinAskWindow(item, now, askWindowMs);
    }

    /**
     * Pur : le dossier est prêt depuis au plus {@code windowMs}. Âge inconnu (ancien serveur sans {@code age_s}) : la
     * fenêtre ne s'applique pas.
     */
    static boolean withinAskWindow(Item item, long now, long windowMs) {
        return !item.ageKnown || item.ageMs(now) <= windowMs;
    }

    private String triplet(Item item) {
        return boot + "|" + item.id + "|" + item.rev;
    }

    private void pruneHour(long now) {
        prune(askTimes, now);
        prune(pcAskTimes, now);
    }

    private static void prune(ArrayDeque<Long> times, long now) {
        while (!times.isEmpty() && now - times.peekFirst() >= HOUR_MS) {
            times.removeFirst();
        }
    }

    private void releaseStale(long now) {
        if ((phase == Phase.CHECKING || phase == Phase.WINDOW) && now - phaseSince > STALE_MS) {
            candidate = null;
            setPhase(Phase.IDLE, now);
        }
    }

    private void setPhase(Phase next, long now) {
        phase = next;
        phaseSince = now;
    }
}
