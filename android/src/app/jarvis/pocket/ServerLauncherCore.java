package app.jarvis.pocket;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Cœur pur (sans android.*) de {@link ServerLauncher} (1.69, cahier § 3.6, § 3.8, C6, C8) : un seul démarrage à la fois,
 * garde de plantage (3 sorties non demandées en 10 min), choix du mode. Vit dans le processus principal seulement.
 */
final class ServerLauncherCore {
    static final String MODE_TERMUX = "termux";
    static final String MODE_APP = "app";
    static final int MAX_EXITS = 3;
    static final long WINDOW_MS = 10 * 60 * 1000L;

    enum State { IDLE, STARTING, UP }

    enum Verdict { IGNORED, COUNTED, TRIPPED }

    /** Suite à donner à une sortie du serveur : garder la liaison, l'abandonner (port tenu), ou forcer le retour à Termux. */
    enum Action { KEEP, ABANDON, FORCE_TERMUX }

    /** Que fait `ensure` / `restart` : rattrapage (reprise ou surveillance) d'abord, serveur intégré, Termux, ou rien (copie en cours). */
    enum Route { RESUME, LAUNCH_APP, LAUNCH_TERMUX, HOLD }

    static final String ACTION_BOOT = "android.intent.action.BOOT_COMPLETED";
    static final String ACTION_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED";

    private State state = State.IDLE;
    private boolean stopExpected;
    private final Deque<Long> exits = new ArrayDeque<>();

    /** Vrai pour UN SEUL appelant : le premier qui passe de IDLE à STARTING. */
    synchronized boolean requestStart() {
        if (state != State.IDLE) {
            return false;
        }
        state = State.STARTING;
        return true;
    }

    synchronized void markUp() {
        state = State.UP;
    }

    synchronized void markDown() {
        state = State.IDLE;
    }

    synchronized State state() {
        return state;
    }

    /** L'arrêt qui va suivre est voulu : la prochaine sortie ne compte pas. */
    synchronized void expectStop() {
        stopExpected = true;
    }

    synchronized void clearStop() {
        stopExpected = false;
    }

    synchronized void reset() {
        exits.clear();
        stopExpected = false;
    }

    /**
     * Une sortie du processus serveur. Ignorée si l'arrêt était demandé ou si le port était tenu par un autre serveur
     * (« serveur déjà lancé », C7) ; sinon comptée ; la 3e en 10 minutes coupe le circuit.
     */
    synchronized Verdict onExit(long nowMs, boolean portBusy) {
        if (stopExpected) {
            stopExpected = false;
            return Verdict.IGNORED;
        }
        if (portBusy) {
            return Verdict.IGNORED;
        }
        while (!exits.isEmpty() && nowMs - exits.peekFirst() > WINDOW_MS) {
            exits.removeFirst();
        }
        exits.addLast(nowMs);
        return exits.size() >= MAX_EXITS ? Verdict.TRIPPED : Verdict.COUNTED;
    }

    /** Valeur lue des préférences : « app » exactement, sinon « termux » (défaut et retour arrière). */
    static String parseMode(String raw) {
        return MODE_APP.equals(raw) ? MODE_APP : MODE_TERMUX;
    }

    /** Mode d'une installation où rien n'a été choisi : intégré, sauf si Termux est déjà appairé (ses données restent servies). */
    static String defaultMode(boolean pairedWithTermux) {
        return pairedWithTermux ? MODE_TERMUX : MODE_APP;
    }

    /** Marqueur écrit par le serveur en sortant : « occupe » = le port était tenu par un autre serveur. */
    static boolean exitBusy(String marker) {
        return marker != null && marker.trim().equals("occupe");
    }

    static long bootWindowMs(String mode, long termuxMs, long appMs) {
        return MODE_APP.equals(mode) ? appMs : termuxMs;
    }

    /** Mot affiché dans la notification et la boîte du geste caché. */
    static String label(String mode) {
        return MODE_APP.equals(mode) ? UiText.t("server_label_builtin", "intégré") : "Termux";
    }

    /** Texte de la notification : en mode intégré, dit si un autre serveur tient le port (V5, R7). */
    static String label(String mode, boolean portHeld) {
        return MODE_APP.equals(mode) && portHeld ? UiText.t("server_label_builtin_waiting", "intégré (en attente : port tenu par un autre serveur)") : label(mode);
    }

    /** Décision pure après une sortie : port tenu = abandon ; 3e sortie en 10 min = retour Termux ; sinon la liaison reste. */
    static Action actionAfterExit(boolean portBusy, Verdict verdict) {
        if (portBusy) {
            return Action.ABANDON;
        }
        return verdict == Verdict.TRIPPED ? Action.FORCE_TERMUX : Action.KEEP;
    }

    /**
     * Le récepteur de démarrage agit-il ? BOOT_COMPLETED : toujours. MY_PACKAGE_REPLACED : mode intégré seulement
     * (en Termux, une mise à jour de l'APK ne lance rien, comme en 1.68 : V2).
     */
    static boolean bootActionApplies(String action, String mode) {
        if (ACTION_BOOT.equals(action)) {
            return true;
        }
        return ACTION_REPLACED.equals(action) && MODE_APP.equals(mode);
    }

    // ------------------------------------------------------------------ passation des données (cahier passation § 4.5)

    /**
     * Route de `ensure` et de `restart`. Un rattrapage en attente (`resumePending` : copie complète, `.complet` resté dans
     * `.jarvis`, ou préférence « copie en cours » ; faux pendant la copie) passe d'abord, dans LES DEUX modes et avant tout dépôt. Sinon, en mode `termux`, Termux n'est PAS lancé tant que la copie tourne (`handoffActive`) : il
     * reprendrait le port entre `finish` et le changement de mode.
     */
    static Route route(String mode, boolean handoffActive, boolean resumePending) {
        if (resumePending) {
            return Route.RESUME;
        }
        if (MODE_APP.equals(mode)) {
            return Route.LAUNCH_APP;
        }
        return handoffActive ? Route.HOLD : Route.LAUNCH_TERMUX;
    }

    /** Termux peut-il être lancé (nettoyage du serveur errant, retour forcé, branche termux de `switchTo`) ? Jamais pendant la copie. */
    static boolean mayLaunchTermux(boolean handoffActive) {
        return !handoffActive;
    }

    /** Un changement de serveur demandé par l'utilisateur est refusé pendant la copie. */
    static boolean switchAllowed(boolean handoffActive) {
        return !handoffActive;
    }

    /** Texte de la notification du pont : la phrase datée du retour FORCÉ (null = textes 1.73 inchangés) y est ajoutée. */
    static String withNotice(String text, String notice) {
        return notice == null || notice.isEmpty() ? text : text + " " + notice;
    }
}
