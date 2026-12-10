package app.clovis.pocket;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.WindowMetrics;

/**
 * Fenêtre overlay du halo de bord d'écran (2.15).
 * Utilise {@code TYPE_ACCESSIBILITY_OVERLAY} via {@link ClovisAccessibilityService} avec
 * {@code FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE} : 0 permission supplémentaire et priorité totale au toucher de l'utilisateur.
 */
final class ControlAuraOverlay {
    static final String MARKER = "app.clovis.pocket.ControlAura";
    private static final String TAG = "ClovisAura";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long FADE_IN_MS = 200L;
    private static final long FADE_OUT_MS = 220L;

    private static ClovisAccessibilityService owner;
    private static WindowManager wm;
    private static ControlAuraView view;
    private static boolean logicalActive;
    private static long previewUntilMs;
    private static Runnable previewTimeout;

    private ControlAuraOverlay() {
    }

    /** Le service d'accessibilité ignore nos propres événements fenêtre (même modèle que {@link CallOverlay}). */
    static boolean owns(CharSequence packageName, CharSequence className, String ownPackage) {
        return className != null && MARKER.contentEquals(className) && packageName != null
                && ownPackage != null && ownPackage.contentEquals(packageName);
    }

    private static void runMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            MAIN.post(r);
        }
    }

    /** Active ou coupe l'aura de travail (respecte {@link AuraPrefs#isEnabled(Context)}). */
    static void setActive(Context ctx, boolean active) {
        final Context app = ctx.getApplicationContext();
        runMain(() -> {
            logicalActive = active;
            syncOnMain(app);
        });
    }

    /** Applique en direct les réglages couleur/intensité/activation si l'aura est affichée. */
    static void refreshStyle(Context ctx) {
        final Context app = ctx.getApplicationContext();
        runMain(() -> syncOnMain(app));
    }

    /** Affiche un aperçu plein écran pendant {@code durationMs} ms même si l'option vient d'être testée. */
    static boolean preview(Context ctx, long durationMs) {
        final Context app = ctx.getApplicationContext();
        final long safeMs = Math.max(500L, Math.min(10_000L, durationMs));
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return startPreviewOnMain(app, safeMs);
        }
        return Boolean.TRUE.equals(UiCall.call(MAIN::post, () -> startPreviewOnMain(app, safeMs), 1000L, Boolean.FALSE));
    }

    static void relayout() {
        runMain(() -> {
            if (view != null && wm != null && owner != null) {
                try {
                    wm.updateViewLayout(view, buildParams(wm));
                } catch (RuntimeException e) {
                    Log.w(TAG, "repose aura refusée : " + e.getClass().getSimpleName());
                }
            }
        });
    }

    static void detachAll() {
        runMain(ControlAuraOverlay::detachImmediate);
    }

    private static boolean startPreviewOnMain(Context app, long durationMs) {
        if (ClovisAccessibilityService.current() == null) {
            return false;
        }
        previewUntilMs = System.currentTimeMillis() + durationMs;
        if (previewTimeout != null) {
            MAIN.removeCallbacks(previewTimeout);
        }
        previewTimeout = () -> {
            previewTimeout = null;
            previewUntilMs = 0L;
            syncOnMain(app);
        };
        MAIN.postDelayed(previewTimeout, durationMs);
        return syncOnMain(app);
    }

    private static boolean shouldDisplay(Context app) {
        return System.currentTimeMillis() < previewUntilMs || (logicalActive && AuraPrefs.isEnabled(app));
    }

    private static boolean syncOnMain(Context app) {
        if (!shouldDisplay(app)) {
            hideAnimated(app);
            return true;
        }
        ClovisAccessibilityService svc = ClovisAccessibilityService.current();
        if (svc == null) {
            detachImmediate();
            return false;
        }
        if (svc != owner) {
            removeViewQuiet();
            owner = svc;
            wm = svc.getSystemService(WindowManager.class);
        }
        if (wm == null) {
            return false;
        }
        String hex = AuraPrefs.colorHex(app);
        int intensity = AuraPrefs.intensity(app);
        if (view == null) {
            ControlAuraView candidate = new ControlAuraView(svc);
            candidate.updateStyle(hex, intensity);
            boolean anim = ValueAnimator.areAnimatorsEnabled();
            candidate.setAlpha(anim ? 0f : 1f);
            try {
                wm.addView(candidate, buildParams(wm));
                view = candidate;
                if (anim) {
                    candidate.animate().setListener(null).alpha(1f).setDuration(FADE_IN_MS).start();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "fenêtre aura refusée : " + e.getClass().getSimpleName());
                view = null;
                return false;
            }
        } else {
            view.animate().setListener(null).cancel();
            view.updateStyle(hex, intensity);
            if (ValueAnimator.areAnimatorsEnabled()) {
                view.animate().setListener(null).alpha(1f).setDuration(120L).start();
            } else {
                view.setAlpha(1f);
            }
            view.startPulse();
        }
        return true;
    }

    private static void hideAnimated(Context app) {
        final ControlAuraView v = view;
        final WindowManager m = wm;
        if (v == null) {
            return;
        }
        v.animate().setListener(null).cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            removeViewQuiet();
            return;
        }
        v.animate().alpha(0f).setDuration(FADE_OUT_MS).setListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (view == v && !shouldDisplay(app)) {
                    v.stopPulse();
                    removeQuiet(v, m);
                    view = null;
                }
            }
        }).start();
    }

    private static void detachImmediate() {
        logicalActive = false;
        previewUntilMs = 0L;
        if (previewTimeout != null) {
            MAIN.removeCallbacks(previewTimeout);
            previewTimeout = null;
        }
        removeViewQuiet();
        owner = null;
        wm = null;
    }

    private static void removeViewQuiet() {
        if (view != null) {
            view.animate().cancel();
            view.stopPulse();
            removeQuiet(view, wm);
            view = null;
        }
    }

    private static void removeQuiet(ControlAuraView v, WindowManager m) {
        if (v == null || m == null) {
            return;
        }
        try {
            m.removeViewImmediate(v);
        } catch (RuntimeException e) {
            Log.w(TAG, "retrait aura ignoré : " + e.getClass().getSimpleName());
        }
    }

    private static WindowManager.LayoutParams buildParams(WindowManager m) {
        Rect bounds = m.getMaximumWindowMetrics().getBounds();
        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                bounds.width(), bounds.height(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setTitle("clovis-aura");
        return lp;
    }
}
