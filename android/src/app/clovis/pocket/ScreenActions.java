package app.clovis.pocket;

import java.util.List;
import java.util.Map;

/**
 * Écran et gestes servis par le pont (lot 3, L5). Interface pure : le routeur et les bancs ne dépendent pas d'Android ;
 * {@code AndroidScreenActions} passe par le service d'accessibilité de Clovis. Arguments déjà validés par
 * {@link BridgeRouter} (bornes, schéma, verrouillage, liste noire). Le service ne fait rien de lui-même : il n'agit
 * que sur ces appels, eux-mêmes déclenchés par une requête signée du pont. Refus : {@link PhoneActions.Failure}.
 */
interface ScreenActions {

    /** Capture PNG et paquet de la fenêtre active lu juste avant et juste après l'image. */
    final class Shot {
        final byte[] png;
        final String packageBefore;
        final String packageAfter;

        Shot(byte[] png, String packageBefore, String packageAfter) {
            this.png = png;
            this.packageBefore = packageBefore;
            this.packageAfter = packageAfter;
        }
    }

    /** État lu en une fois : forme du Portal (ScreenDump.state) et paquet de la fenêtre active. */
    final class State {
        final Map<String, Object> state;
        final String packageName;

        State(Map<String, Object> state, String packageName) {
            this.state = state;
            this.packageName = packageName;
        }
    }

    /** Service d'accessibilité de Clovis relié. */
    boolean connected();

    /** Écran de verrouillage affiché (KeyguardManager.isKeyguardLocked). */
    boolean locked();

    /** {largeur, hauteur} de l'écran en pixels. */
    int[] screenSize() throws PhoneActions.Failure;

    /** Paquet de la fenêtre active ("" si aucune). */
    String foregroundPackage() throws PhoneActions.Failure;

    State readScreen() throws PhoneActions.Failure;

    /** Appui de ScreenRules.TAP_MS ; rend après le rappel de fin de geste. */
    void tap(int x, int y) throws PhoneActions.Failure;

    void swipe(int startX, int startY, int endX, int endY, int durationMs) throws PhoneActions.Failure;

    /** ACTION_SET_TEXT sur le champ qui a le focus de saisie ; mot de passe : Failure("password"). */
    void typeText(String text, boolean clear) throws PhoneActions.Failure;

    /** performGlobalAction(1..4). */
    void globalAction(int action) throws PhoneActions.Failure;

    /** enter (ACTION_IME_ENTER), delete, tab. */
    void key(String key) throws PhoneActions.Failure;

    /** Apps lançables, sans QUERY_ALL_PACKAGES. */
    List<ScreenRules.App> apps() throws PhoneActions.Failure;

    void openApp(String packageName) throws PhoneActions.Failure;

    void openLink(String link) throws PhoneActions.Failure;

    /** ACTION_CALL vers `number` (déjà nettoyé) ; CALL_PHONE absente : Failure("permission", "Téléphone"). */
    void call(String number) throws PhoneActions.Failure;

    Shot screenshot() throws PhoneActions.Failure;

    /** Téléphone sans service d'accessibilité : tout est refusé par 503 a11y_off, jamais d'attente. */
    ScreenActions OFF = new ScreenActions() {
        private PhoneActions.Failure off() {
            return new PhoneActions.Failure("a11y_off", null);
        }

        @Override
        public boolean connected() {
            return false;
        }

        @Override
        public boolean locked() {
            return false;
        }

        @Override
        public int[] screenSize() throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public String foregroundPackage() throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public State readScreen() throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void tap(int x, int y) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void swipe(int startX, int startY, int endX, int endY, int durationMs) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void typeText(String text, boolean clear) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void globalAction(int action) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void key(String key) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public List<ScreenRules.App> apps() throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void openApp(String packageName) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void openLink(String link) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public void call(String number) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public Shot screenshot() throws PhoneActions.Failure {
            throw off();
        }
    };
}
