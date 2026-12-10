package app.clovis.pocket;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Écran et gestes réels du sous-lot L5, par l'instance reliée de {@link ClovisAccessibilityService}. Service absent :
 * 503 a11y_off, jamais d'attente ni d'essai depuis l'arrière-plan. Les vérifications de bornes, de verrouillage et de
 * liste noire sont faites avant, par {@link ScreenRoutes} ; celles qui demandent un nœud (mot de passe, champ actif)
 * sont faites ici, sur le fil d'accessibilité. Journal : route et classe d'erreur, jamais de contenu.
 */
final class AndroidScreenActions implements ScreenActions {
    private static final String TAG = "ClovisBridge";
    private final Context context;

    AndroidScreenActions(Context context) {
        this.context = context.getApplicationContext();
    }

    private static ClovisAccessibilityService service() throws PhoneActions.Failure {
        ClovisAccessibilityService current = ClovisAccessibilityService.current();
        if (current == null) {
            throw new PhoneActions.Failure("a11y_off", null);
        }
        return current;
    }

    @Override
    public boolean connected() {
        return ClovisAccessibilityService.connected();
    }

    @Override
    public boolean locked() {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return keyguard == null || keyguard.isKeyguardLocked();     // état inconnu : traité comme verrouillé
    }

    @Override
    public int[] screenSize() throws PhoneActions.Failure {
        ClovisAccessibilityService service = service();
        return service.onWorker(service::screenSize, ScreenRules.NODE_WAIT_MS);
    }

    @Override
    public String foregroundPackage() throws PhoneActions.Failure {
        ClovisAccessibilityService service = service();
        return service.onWorker(service::activeWindowPackage, ScreenRules.NODE_WAIT_MS);
    }

    @Override
    public State readScreen() throws PhoneActions.Failure {
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.STATE);
        ClovisAccessibilityService service = service();
        return service.onWorker(() -> {
            String pkg = service.activeWindowPackage();
            return service.readState(label(pkg), service.screenSize());
        }, ScreenRules.NODE_WAIT_MS);
    }

    /** Nom affiché de l'app (currentApp du Portal) ; "" si inconnu ou paquet de la liste noire. */
    private String label(String pkg) {
        if (pkg.isEmpty() || BridgeFormat.isBlocked(pkg)) {
            return "";
        }
        try {
            PackageManager pm = context.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return "";
        }
    }

    @Override
    public void tap(int x, int y) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.TAP);
        service().stroke(ScreenRoutes.TAP, x, y, x, y, ScreenRules.TAP_MS);
    }

    @Override
    public void swipe(int startX, int startY, int endX, int endY, int durationMs) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.SWIPE);
        service().stroke(ScreenRoutes.SWIPE, startX, startY, endX, endY, durationMs);
    }

    @Override
    public void typeText(String text, boolean clear) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.TEXT);
        ClovisAccessibilityService service = service();
        service.onWorker(() -> service.typeText(text, clear), ScreenRules.NODE_WAIT_MS);
    }

    @Override
    public void globalAction(int action) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.GLOBAL);
        ClovisAccessibilityService service = service();
        Boolean done = service.onWorker(() -> service.globalAction(action), ScreenRules.NODE_WAIT_MS);
        if (!Boolean.TRUE.equals(done)) {
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_key_refused));
        }
    }

    @Override
    public void key(String key) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.KEY);
        ClovisAccessibilityService service = service();
        service.onWorker(() -> service.key(key), ScreenRules.NODE_WAIT_MS);
    }

    /** queryIntentActivities(MAIN / LAUNCHER) : visible grâce à <queries>, sans QUERY_ALL_PACKAGES. */
    @Override
    public List<ScreenRules.App> apps() throws PhoneActions.Failure {
        PackageManager pm = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ScreenRules.App> out = new ArrayList<>();
        try {
            for (ResolveInfo info : pm.queryIntentActivities(launcher, 0)) {
                if (info.activityInfo == null) {
                    continue;
                }
                ApplicationInfo app = info.activityInfo.applicationInfo;
                String pkg = info.activityInfo.packageName;
                long code = 0;
                String name = "";
                try {
                    PackageInfo pkgInfo = pm.getPackageInfo(pkg, 0);
                    code = pkgInfo.getLongVersionCode();
                    name = pkgInfo.versionName;
                } catch (PackageManager.NameNotFoundException e) {
                    continue;       // désinstallée entre-temps
                }
                out.add(new ScreenRules.App(pkg, String.valueOf(app.loadLabel(pm)),
                        (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0, code, name));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "apps : liste illisible (" + e.getClass().getSimpleName() + ")");
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_apps_list));
        }
        return out;
    }

    @Override
    public void openApp(String packageName) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.APP);
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(packageName);
        if (intent == null) {
            throw new PhoneActions.Failure("not_found", AppLocale.t(R.string.err_app_not_found));
        }
        start(intent, AppLocale.t(R.string.err_app_not_found));
    }

    @Override
    public void openLink(String link) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.LINK);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(link));
        if (opensBlockedApp(intent)) {
            throw new PhoneActions.Failure("blocked", ScreenRoutes.BLOCKED_TEXT);
        }
        start(intent, AppLocale.t(R.string.err_no_app_for_link));
    }

    /**
     * App Link vers une app protégée : même refus que /v1/app. Les apps qui ont une icône sont visibles par le
     * <queries> MAIN / LAUNCHER (la visibilité vaut pour tout le paquet), sans QUERY_ALL_PACKAGES.
     */
    private boolean opensBlockedApp(Intent intent) throws PhoneActions.Failure {
        try {
            PackageManager pm = context.getPackageManager();
            ResolveInfo resolved = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            String target = resolved == null || resolved.activityInfo == null ? null : resolved.activityInfo.packageName;
            List<String> candidates = new ArrayList<>();
            for (ResolveInfo info : pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)) {
                if (info.activityInfo != null) {
                    candidates.add(info.activityInfo.packageName);
                }
            }
            return ScreenRules.linkBlocked(target, candidates);
        } catch (RuntimeException e) {
            Log.w(TAG, "lien : résolution impossible (" + e.getClass().getSimpleName() + ")");
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_link_unverifiable));
        }
    }

    @Override
    public void call(String number) throws PhoneActions.Failure {
        ControlSession.checkUserPriority(context);
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.CALL);
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            throw new PhoneActions.Failure("permission", AppLocale.t(R.string.access_phone), PhoneAccessState.CALL);
        }
        start(new Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)), "Appel impossible.");
    }

    /** Lancement depuis le service d'accessibilité lié, sur son fil. */
    private void start(Intent intent, String notFound) throws PhoneActions.Failure {
        ClovisAccessibilityService service = service();
        service.onWorker(() -> {
            try {
                return service.launch(intent);
            } catch (ActivityNotFoundException e) {
                throw new PhoneActions.Failure("not_found", notFound);
            } catch (SecurityException e) {
                throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_launch_refused));
            }
        }, ScreenRules.NODE_WAIT_MS);
    }

    @Override
    public Shot screenshot() throws PhoneActions.Failure {
        ControlSession.onBridgeScreenAction(context, ScreenRoutes.SCREENSHOT);
        ClovisAccessibilityService service = service();
        String before = service.onWorker(service::activeWindowPackage, ScreenRules.NODE_WAIT_MS);
        if (ScreenRules.capture(before, before) != ScreenRules.Capture.OK) {
            return new Shot(new byte[0], before, before);      // liste noire ou volet ouvert : aucune image prise
        }
        byte[] png = service.capture();
        String after = service.onWorker(service::activeWindowPackage, ScreenRules.NODE_WAIT_MS);
        return new Shot(png, before, after);
    }
}
