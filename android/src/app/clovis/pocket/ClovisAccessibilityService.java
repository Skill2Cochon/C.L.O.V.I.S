package app.clovis.pocket;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Service d'accessibilité maison (lot 3, L5 ; notes internes §4). Jamais activé par le code : l'utilisateur
 * l'active dans Réglages > Accessibilité. Il n'écoute que le changement de fenêtre (pour `activityName`), ne garde aucun
 * texte entre deux appels et ne fait rien de lui-même : il n'agit que sur une requête signée du pont
 * ({@link AndroidScreenActions}). Fils : les nœuds sont lus et touchés sur le fil `clovis-a11y`, les rappels de geste et
 * de capture arrivent sur `clovis-a11y-retour` ; le pont attend avec un délai, jamais le fil principal.
 * Journal : états et classes d'erreur seulement, jamais de texte d'écran, de libellé ni de numéro.
 * Gardes (lot 4 A1, R0) : le paquet de la fenêtre active est relu DANS la tâche qui agit ou lit ({@link #guardHere}) :
 * écran de permission ou d'installation, Réglages pendant la fenêtre d'une page d'accès, volet ouvert. Clovis n'y
 * appuie, n'y écrit ni n'y valide jamais rien : il n'accorde rien à la place de l'utilisateur.
 */
public final class ClovisAccessibilityService extends AccessibilityService {
    private static final String TAG = "ClovisBridge";
    private static volatile ClovisAccessibilityService instance;

    private HandlerThread worker;
    private HandlerThread callbacks;
    private Handler workerHandler;
    private Handler callbackHandler;
    /** Dernier TYPE_WINDOW_STATE_CHANGED : paquet et classe (noms techniques, jamais journalisés). */
    private volatile String lastPackage = "";
    private volatile String lastClass = "";
    /** 1.61 (D1) : horloge monotone ({@code SystemClock.elapsedRealtime}) du dernier changement de fenêtre vu, écrite APRÈS lastPackage. */
    private volatile long lastWindowMs;

    /** Paquet de la dernière fenêtre et moment où elle est apparue (lus dans cet ordre : jamais un faux « après lancement »). */
    static final class WindowSeen {
        final String packageName;
        final long atMs;

        WindowSeen(String packageName, long atMs) {
            this.packageName = packageName;
            this.atMs = atMs;
        }
    }

    /** 1.61 (D1) : le couple (paquet, moment) de la dernière fenêtre vue, pour {@link LaunchProof#window}. */
    WindowSeen windowSeen() {
        long at = lastWindowMs;
        return new WindowSeen(lastPackage, at);
    }

    static ClovisAccessibilityService current() {
        return instance;
    }

    static boolean connected() {
        return instance != null;
    }

    /** Volet des notifications (ou autre fenêtre système) au premier plan : paquet de la fenêtre active. */
    boolean systemUiOnTop() {
        return ScreenRules.SYSTEM_UI.equals(activeWindowPackage());
    }

    /** Activé par l'utilisateur dans les réglages (lecture seule ; relié ou non). */
    static boolean enabledInSettings(Context context) {
        try {
            String setting = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            ComponentName self = new ComponentName(context, ClovisAccessibilityService.class);
            return ScreenRules.serviceEnabled(setting, self.getPackageName(), self.getClassName());
        } catch (RuntimeException e) {
            Log.w(TAG, "accessibilité : réglage illisible (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        worker = new HandlerThread("clovis-a11y");
        worker.start();
        callbacks = new HandlerThread("clovis-a11y-retour");
        callbacks.start();
        workerHandler = new Handler(worker.getLooper());
        callbackHandler = new Handler(callbacks.getLooper());
        instance = this;
        Log.i(TAG, "accessibilité reliée");
        AccessReporter.changed(this);
        ListenHub.pokeCalls();
        ControlSession.onAccessibilityConnected(this);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        CharSequence cls = event.getClassName();
        if (CallOverlay.owns(pkg, cls, getPackageName())
                || ControlAuraOverlay.owns(pkg, cls, getPackageName())) {
            return;     // nos propres fenêtres (appel, halo) ne faussent ni lastPackage ni lastClass
        }
        lastPackage = pkg == null ? "" : pkg.toString();
        lastClass = cls == null ? "" : cls.toString();
        lastWindowMs = SystemClock.elapsedRealtime();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        CallOverlay.relayout();     // rotation, taille de police : pastille, rond et anneau se reposent
        ControlAuraOverlay.relayout();
    }

    @Override
    public void onInterrupt() {
        // aucun retour parlé ni sonore à couper
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        release();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        release();
        super.onDestroy();
    }

    private void release() {
        CallOverlay.detachAll();    // aucune fenêtre d'appel oubliée à la déconnexion ou à la destruction
        ControlAuraOverlay.detachAll();
        if (instance == this) {
            instance = null;
            Log.i(TAG, "accessibilité déliée");
            AccessReporter.changed(this);
            ListenHub.pokeCalls();
        }
        if (worker != null) {
            worker.quitSafely();
        }
        if (callbacks != null) {
            callbacks.quitSafely();
        }
    }

    // ------------------------------------------------------------------ fil d'accessibilité

    /**
     * Exécute `task` sur `clovis-a11y` et attend au plus `timeoutMs`. Délai dépassé -> 504 timeout ; une tâche qui
     * n'avait pas commencé est abandonnée pour de bon (aucun geste, appel ni lancement après la réponse), une tâche
     * déjà commencée est dite « peut-être faite » ({@link ScreenRules.Ticket}).
     */
    <T> T onWorker(Callable<T> task, long timeoutMs) throws PhoneActions.Failure {
        Handler handler = workerHandler;
        if (handler == null || instance != this) {
            throw new PhoneActions.Failure("a11y_off", null);
        }
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Exception> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        ScreenRules.Ticket ticket = new ScreenRules.Ticket();
        boolean posted = handler.post(() -> {
            if (!ticket.start()) {
                return;                         // le pont a déjà répondu 504 : rien n'est fait
            }
            try {
                value.set(task.call());
            } catch (Exception e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        if (!posted) {
            throw new PhoneActions.Failure("a11y_off", null);
        }
        try {
            await(done, timeoutMs);
        } catch (PhoneActions.Failure late) {
            boolean neverStarted = ticket.abandon();
            Log.w(TAG, "accessibilité : délai dépassé (" + (neverStarted ? "abandonnée" : "commencée") + ")");
            throw new PhoneActions.Failure("timeout", ScreenRules.timeoutText(neverStarted));
        }
        Exception error = failure.get();
        if (error instanceof PhoneActions.Failure) {
            throw (PhoneActions.Failure) error;
        }
        if (error != null) {
            Log.w(TAG, "accessibilité : échec (" + error.getClass().getSimpleName() + ")");
            throw new PhoneActions.Failure("internal", null);
        }
        return value.get();
    }

    private static void await(CountDownLatch done, long timeoutMs) throws PhoneActions.Failure {
        try {
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new PhoneActions.Failure("timeout", null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PhoneActions.Failure("timeout", null);
        }
    }

    // ------------------------------------------------------------------ lecture (sur clovis-a11y)

    String activeWindowPackage() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return "";
        }
        try {
            CharSequence pkg = root.getPackageName();
            return pkg == null ? "" : pkg.toString();
        } finally {
            recycle(root);
        }
    }

    /**
     * Garde des écrans système pour `route`, avec le paquet `pkg` lu dans la tâche courante (fil clovis-a11y).
     * Refus : Failure("system_screen") ou Failure("shade"), rien n'est fait.
     */
    static void guardHere(String route, String pkg) throws PhoneActions.Failure {
        String code = ScreenRules.guard(route, pkg, ScreenRules.PROCESS_WINDOW.active());
        if (code != null) {
            Log.i(TAG, "garde : " + route + " refusé (" + code + ")");
            throw new PhoneActions.Failure(code, ScreenRules.guardText(code));
        }
    }

    ScreenActions.State readState(String currentApp, int[] size) throws PhoneActions.Failure {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        int tries = 1;
        while (root == null && tries < ScreenRules.ROOT_TRIES) {     // 1.29 : fenêtre en transition, nouvel essai
            SystemClock.sleep(ScreenRules.ROOT_RETRY_MS);
            root = getRootInActiveWindow();
            tries++;
        }
        if (root == null) {
            Log.i(TAG, "écran : racine absente après " + tries + " essais (paquet "
                    + ScreenRules.packageClass(lastPackage) + ")");
            throw new PhoneActions.Failure(ScreenRules.SCREEN_UNREADABLE, ScreenRules.SCREEN_UNREADABLE_TEXT);
        }
        try {
            CharSequence pkgValue = root.getPackageName();
            String pkg = pkgValue == null ? "" : pkgValue.toString();
            if (BridgeFormat.isBlocked(pkg)) {
                return new ScreenActions.State(null, pkg);      // rien n'est lu : le pont refuse (403 blocked)
            }
            guardHere(ScreenRoutes.STATE, pkg);                 // volet ouvert : aucun nœud lu
            AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            String focusedId = null;
            boolean editable = false;
            if (focus != null) {
                focusedId = ScreenDump.orEmpty(focus.getViewIdResourceName());
                editable = focus.isEditable();
                recycle(focus);
            }
            String activity = pkg.equals(lastPackage) ? lastClass : "";
            ScreenDump.Phone phone = new ScreenDump.Phone(pkg, activity, currentApp, focusedId, editable,
                    editable && focusedId != null);
            ScreenDump.Stats stats = new ScreenDump.Stats();
            ScreenActions.State state = new ScreenActions.State(
                    ScreenDump.state(new NodeView(root), phone, size[0], size[1], stats), pkg);
            Log.i(TAG, "écran : nœuds " + stats.nodes() + ", profondeur max " + stats.maxDepth()
                    + ", coupé profondeur " + (stats.cutDepth() ? "oui" : "non")
                    + ", coupé nœuds " + (stats.cutNodes() ? "oui" : "non")
                    + ", coupé octets " + (stats.cutBytes() ? "oui" : "non")
                    + ", paquet " + ScreenRules.packageClass(pkg));
            return state;
        } finally {
            recycle(root);
        }
    }

    /** {largeur, hauteur} réelles de l'écran (rotation comprise). */
    int[] screenSize() {
        WindowManager windows = getSystemService(WindowManager.class);
        Rect box = windows.getMaximumWindowMetrics().getBounds();
        return new int[] {box.width(), box.height()};
    }

    // ------------------------------------------------------------------ saisie et touches (sur clovis-a11y)

    /**
     * Champ qui a le focus de saisie, éditable, hors liste noire et hors écran gardé (fenêtre active ET paquet du
     * champ) ; mot de passe refusé si `refusePassword`.
     */
    private AccessibilityNodeInfo field(boolean refusePassword, String route) throws PhoneActions.Failure {
        guardHere(route, activeWindowPackage());
        AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (node == null) {
            throw new PhoneActions.Failure("no_field", AppLocale.t(R.string.err_no_field));
        }
        CharSequence pkg = node.getPackageName();
        String fieldPackage = pkg == null ? "" : pkg.toString();
        if (BridgeFormat.isBlocked(fieldPackage)) {
            recycle(node);
            throw new PhoneActions.Failure("blocked", ScreenRoutes.BLOCKED_TEXT);
        }
        try {
            guardHere(route, fieldPackage);
        } catch (PhoneActions.Failure refused) {
            recycle(node);
            throw refused;
        }
        if (!node.isEditable()) {
            recycle(node);
            throw new PhoneActions.Failure("no_field", AppLocale.t(R.string.err_field_readonly));
        }
        if (refusePassword && node.isPassword()) {
            recycle(node);
            throw new PhoneActions.Failure("password", AppLocale.t(R.string.err_password_field));
        }
        return node;
    }

    Boolean typeText(String text, boolean clear) throws PhoneActions.Failure {
        AccessibilityNodeInfo node = field(true, ScreenRoutes.TEXT);
        try {
            String existing = clear ? "" : String.valueOf(node.getText() == null ? "" : node.getText());
            setText(node, ScreenRules.compose(existing, node.isShowingHintText(), text, clear));
            return Boolean.TRUE;
        } finally {
            recycle(node);
        }
    }

    Boolean key(String key) throws PhoneActions.Failure {
        AccessibilityNodeInfo node = field("delete".equals(key), ScreenRoutes.KEY);
        try {
            if ("enter".equals(key)) {
                if (!node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
                    throw new PhoneActions.Failure("no_enter", AppLocale.t(R.string.err_no_enter));
                }
            } else if ("delete".equals(key)) {
                CharSequence current = node.getText();
                setText(node, ScreenRules.deleteLast(current == null ? "" : current.toString(),
                        node.isShowingHintText()));
            } else {
                AccessibilityNodeInfo next = node.focusSearch(View.FOCUS_FORWARD);
                if (next == null) {
                    throw new PhoneActions.Failure("not_found", AppLocale.t(R.string.err_no_next_field));
                }
                try {
                    if (!next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
                        throw new PhoneActions.Failure("not_found", AppLocale.t(R.string.err_no_next_field));
                    }
                } finally {
                    recycle(next);
                }
            }
            return Boolean.TRUE;
        } finally {
            recycle(node);
        }
    }

    private static void setText(AccessibilityNodeInfo node, String value) throws PhoneActions.Failure {
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_field_refused));
        }
    }

    // ------------------------------------------------------------------ gestes (rappel sur clovis-a11y-retour)

    /** Touche globale (1..4) après la garde, dans la même tâche. */
    Boolean globalAction(int action) throws PhoneActions.Failure {
        guardHere(ScreenRoutes.GLOBAL, activeWindowPackage());
        return performGlobalAction(action);
    }

    /** Appui ou glissement (`route` = /v1/tap ou /v1/swipe, pour la garde). */
    void stroke(String route, int startX, int startY, int endX, int endY, int durationMs)
            throws PhoneActions.Failure {
        Path path = new Path();
        path.moveTo(startX, startY);
        if (startX != endX || startY != endY) {
            path.lineTo(endX, endY);
        }
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, durationMs)).build();
        AtomicReference<Boolean> completed = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        GestureResultCallback callback = new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription description) {
                completed.set(Boolean.TRUE);
                done.countDown();
            }

            @Override
            public void onCancelled(GestureDescription description) {
                completed.set(Boolean.FALSE);
                done.countDown();
            }
        };
        // Liste noire et gardes relues dans la MÊME tâche que le geste : aucune app protégée, aucun écran de
        // permission ni volet ne peut passer devant entre les deux.
        Boolean dispatched = onWorker(() -> {
            String pkg = activeWindowPackage();
            if (BridgeFormat.isBlocked(pkg)) {
                throw new PhoneActions.Failure("blocked", ScreenRoutes.BLOCKED_TEXT);
            }
            guardHere(route, pkg);
            return dispatchGesture(gesture, callback, callbackHandler);
        }, ScreenRules.NODE_WAIT_MS);
        if (!Boolean.TRUE.equals(dispatched)) {
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_gesture_refused));
        }
        try {
            await(done, durationMs + ScreenRules.GESTURE_WAIT_MS);
        } catch (PhoneActions.Failure late) {
            throw new PhoneActions.Failure("timeout", ScreenRules.timeoutText(false));     // geste déjà parti
        }
        if (!Boolean.TRUE.equals(completed.get())) {
            ControlSession.onUserTakeover(this);
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_gesture_cancelled));
        }
    }

    // ------------------------------------------------------------------ capture (rappel sur clovis-a11y-retour)

    /** PNG de l'écran ; un seul nouvel essai après 1 s si Android juge l'intervalle trop court. */
    byte[] capture() throws PhoneActions.Failure {
        Object first = captureOnce();
        if (first instanceof Integer && (Integer) first == ScreenRules.SHOT_INTERVAL_SHORT) {
            try {
                Thread.sleep(ScreenRules.SCREENSHOT_RETRY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PhoneActions.Failure("timeout", null);
            }
            first = captureOnce();
        }
        if (first instanceof byte[]) {
            return (byte[]) first;
        }
        int error = first instanceof Integer ? (Integer) first : ScreenRules.SHOT_INTERNAL;
        Log.w(TAG, "capture refusée (erreur " + error + ")");
        String code = ScreenRules.screenshotCode(error);
        throw new PhoneActions.Failure(code, "secure".equals(code)
                ? AppLocale.t(R.string.err_screen_protected) : AppLocale.t(R.string.err_capture_refused));
    }

    /** byte[] (PNG) ou Integer (code d'erreur de takeScreenshot). */
    private Object captureOnce() throws PhoneActions.Failure {
        AtomicReference<Object> outcome = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Handler handler = callbackHandler;
        if (handler == null) {
            throw new PhoneActions.Failure("a11y_off", null);
        }
        Executor executor = handler::post;
        TakeScreenshotCallback callback = new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult result) {
                try {
                    outcome.set(encode(result));
                } catch (RuntimeException e) {
                    Log.w(TAG, "capture : encodage impossible (" + e.getClass().getSimpleName() + ")");
                    outcome.set(ScreenRules.SHOT_INTERNAL);
                } finally {
                    done.countDown();
                }
            }

            @Override
            public void onFailure(int errorCode) {
                outcome.set(errorCode);
                done.countDown();
            }
        };
        onWorker(() -> {
            takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback);
            return Boolean.TRUE;
        }, ScreenRules.NODE_WAIT_MS);
        await(done, ScreenRules.SCREENSHOT_WAIT_MS);
        return outcome.get();
    }

    private static byte[] encode(ScreenshotResult result) {
        HardwareBuffer buffer = result.getHardwareBuffer();
        try {
            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
            if (hardware == null) {
                throw new IllegalStateException("bitmap");
            }
            Bitmap soft = hardware.copy(Bitmap.Config.ARGB_8888, false);
            hardware.recycle();
            if (soft == null) {
                throw new IllegalStateException("copie");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            soft.compress(Bitmap.CompressFormat.PNG, 100, out);
            soft.recycle();
            return out.toByteArray();
        } finally {
            buffer.close();
        }
    }

    // ------------------------------------------------------------------ lancements (sur clovis-a11y)

    /** startActivity depuis le service lié (NEW_TASK) : jamais depuis l'arrière-plan sans service. */
    Boolean launch(android.content.Intent intent) {
        startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        return Boolean.TRUE;
    }

    @SuppressWarnings("deprecation")
    static void recycle(AccessibilityNodeInfo node) {
        if (node != null) {
            try {
                node.recycle();     // sans effet depuis Android 13, nécessaire avant
            } catch (IllegalStateException e) {
                // déjà rendu
            }
        }
    }

    /** Adaptateur d'un nœud Android pour ScreenDump (aucun texte lu sur un champ de mot de passe). */
    private static final class NodeView implements ScreenDump.Node {
        private final AccessibilityNodeInfo node;
        private final boolean owned;

        NodeView(AccessibilityNodeInfo node) {
            this(node, false);
        }

        private NodeView(AccessibilityNodeInfo node, boolean owned) {
            this.node = node;
            this.owned = owned;
        }

        @Override
        public String className() {
            return string(node.getClassName());
        }

        @Override
        public String text() {
            return node.isPassword() ? "" : string(node.getText());
        }

        @Override
        public String contentDescription() {
            return node.isPassword() ? "" : string(node.getContentDescription());
        }

        @Override
        public String resourceId() {
            return node.getViewIdResourceName();
        }

        @Override
        public boolean password() {
            return node.isPassword();
        }

        @Override
        public boolean visible() {
            return node.isVisibleToUser();
        }

        @Override
        public int[] bounds() {
            Rect box = new Rect();
            node.getBoundsInScreen(box);
            return new int[] {box.left, box.top, box.right, box.bottom};
        }

        @Override
        public int childCount() {
            return node.getChildCount();
        }

        @Override
        public ScreenDump.Node child(int i) {
            AccessibilityNodeInfo child = node.getChild(i);
            return child == null ? null : new NodeView(child, true);
        }

        @Override
        public void release() {
            if (owned) {
                recycle(node);
            }
        }

        private static String string(CharSequence value) {
            return value == null ? "" : value.toString();
        }
    }
}
