package app.clovis.pocket;

import java.util.EnumSet;

/**
 * Baux du transcripteur du processus (1.48, lot A), Java pur : un bail par propriétaire (mot d'éveil, appel, pièce,
 * fenêtre « parle »). Le modèle se charge au premier bail (si l'hôte le permet : haute précision, pas de plantage
 * précédent, fichiers présents), se ferme {@code graceMs} après le dernier bail rendu (fermeture annulée par un nouveau
 * bail), tout de suite si l'interrupteur est coupé. Un échec rétrograde et ne recharge pas tant qu'un bail reste pris.
 * Fil unique de l'appelant (fil principal du cœur) : aucune synchronisation.
 */
final class SttLeasePlan {
    enum Owner { WAKE, CALL, ROOM, PARLE }

    enum Action { NONE, LOAD, CLOSE_NOW, CLOSE_LATER, CANCEL_CLOSE }

    /** Parakeet (environ 1 Go) : 30 s de grâce. */
    static final long PARAKEET_GRACE_MS = 30_000L;
    /** Vosk (lot B, fenêtre « parle ») : 60 s de grâce. */
    static final long VOSK_GRACE_MS = 60_000L;

    private final EnumSet<Owner> leases = EnumSet.noneOf(Owner.class);
    private boolean loaded;
    private boolean loading;
    private boolean failed;
    private boolean closePending;

    /** Prend un bail ; LOAD si le modèle doit se charger, CANCEL_CLOSE si une fermeture différée doit être annulée. */
    Action acquire(Owner who) {
        if (who == null) {
            return Action.NONE;
        }
        leases.add(who);
        if (closePending) {
            closePending = false;
            return Action.CANCEL_CLOSE;
        }
        return wantsLoad() ? Action.LOAD : Action.NONE;
    }

    /** Rend un bail ; CLOSE_LATER quand le dernier est rendu et qu'un modèle est chargé ou en chargement. */
    Action release(Owner who) {
        if (who == null || !leases.remove(who) || !leases.isEmpty()) {
            return Action.NONE;
        }
        failed = false;   // plus personne : un prochain bail repart de zéro (comme un service neuf)
        if (loaded || loading) {
            closePending = true;
            return Action.CLOSE_LATER;
        }
        return Action.NONE;
    }

    /** Le délai de grâce est écoulé : CLOSE_NOW si personne n'a repris de bail entre-temps. */
    Action onCloseDue() {
        if (!closePending || !leases.isEmpty()) {
            return Action.NONE;
        }
        closePending = false;
        if (!loaded) {
            return Action.NONE;   // encore en chargement : onLoaded refermera
        }
        loaded = false;
        return Action.CLOSE_NOW;
    }

    /** L'hôte a lancé le chargement (après ses propres contrôles). */
    void onLoadStarted() {
        loading = true;
    }

    /** L'hôte n'a pas chargé (interrupteur coupé, fichiers absents, plantage précédent) : rien n'est en mémoire. */
    void onLoadSkipped() {
        loading = false;
    }

    /** Modèle chargé ; CLOSE_LATER si tous les baux ont été rendus pendant le chargement. */
    Action onLoaded() {
        loading = false;
        loaded = true;
        if (leases.isEmpty()) {
            closePending = true;
            return Action.CLOSE_LATER;
        }
        return Action.NONE;
    }

    /** Chargement en échec : pas de nouvel essai tant qu'un bail reste pris. */
    void onLoadFailed() {
        loading = false;
        loaded = false;
        failed = !leases.isEmpty();
    }

    /** Le moteur a échoué pendant un calcul : rétrogradé, pas rechargé. */
    void onEngineFailed() {
        loaded = false;
        failed = true;
    }

    /** Interrupteur coupé : CLOSE_NOW si un modèle est chargé. */
    Action switchOff() {
        closePending = false;
        if (!loaded) {
            return Action.NONE;
        }
        loaded = false;
        return Action.CLOSE_NOW;
    }

    /** Interrupteur rallumé : LOAD si un bail attend et que rien n'est chargé. */
    Action switchOn() {
        failed = false;
        return wantsLoad() ? Action.LOAD : Action.NONE;
    }

    private boolean wantsLoad() {
        return !leases.isEmpty() && !loaded && !loading && !failed;
    }

    /**
     * L'état « dictée » de la page revient-il à « aucune » après cette action ? Seulement quand le modèle est vraiment
     * fermé faute de bail (grâce écoulée) ; jamais pendant un bail (appel écouté) ni pendant la grâce.
     */
    static boolean clearsDictationState(Action action, boolean anyLease) {
        return action == Action.CLOSE_NOW && !anyLease;
    }

    /**
     * 2.18 : WakeService ne tient le bail WAKE (Parakeet ~1 Go) que quand le mot d'éveil est actif (hors économiseur)
     * ou qu'une séance micro est réellement ouverte (appui manuel, écoute de suite, réponse en mode à la demande).
     */
    static boolean wakeWantsLease(boolean wakeWordActive, boolean standbyActive, boolean powerSaver) {
        return standbyActive || (wakeWordActive && !powerSaver);
    }

    boolean held(Owner who) {
        return leases.contains(who);
    }

    boolean anyLease() {
        return !leases.isEmpty();
    }

    boolean loading() {
        return loading;
    }

    boolean loaded() {
        return loaded;
    }
}
