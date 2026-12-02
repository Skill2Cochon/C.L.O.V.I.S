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
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.List;

import app.clovis.pocket.CallPrompt.Show;

/**
 * Fenêtres d'appel (1.36, lot 4) : pastille (fond et texte sans appui, boutons dans leur propre petite fenêtre), rond
 * d'attente, anneau. Android MINCE : les décisions viennent de {@link CallPrompt}, les positions de {@link RingPlacement}.
 * Contexte = service d'accessibilité de Clovis (déjà accordé), fenêtres {@code TYPE_ACCESSIBILITY_OVERLAY} sans focus ;
 * seuls les boutons captent un appui, le reste de la barre d'état (volet, puce d'appel) reste utilisable. Tout se passe
 * sur le fil principal. Chaque retrait est protégé ; rien ne reste affiché après {@link #detachAll()}.
 */
final class CallOverlay {
    private static final String TAG = "ClovisListen";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile CallOverlay live;

    interface Buttons {
        void transcribe();

        void no();
    }

    /**
     * Le service ignore les événements d'accessibilité de nos fenêtres (ils fausseraient lastPackage et lastClass) :
     * classe d'accessibilité de nos vues ET paquet de Clovis (une autre appli ne peut pas se faire ignorer en l'imitant).
     */
    static boolean owns(CharSequence packageName, CharSequence className, String ownPackage) {
        return className != null && CallOverlayViews.MARKER.contentEquals(className) && packageName != null
                && ownPackage != null && ownPackage.contentEquals(packageName);
    }

    static void detachAll() {
        CallOverlay o = live;
        if (o != null) {
            runMain(o::detach);
        }
    }

    static void relayout() {
        CallOverlay o = live;
        if (o != null) {
            runMain(o::layoutAgain);
        }
    }

    private static void runMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            MAIN.post(r);
        }
    }

    private final Buttons buttons;
    private ClovisAccessibilityService owner;
    private WindowManager wm;
    private View pill;
    private View pillBtns;
    private int pillBtnsWidth;
    private Runnable pillYes;
    private Runnable pillNo;
    private View dot;
    private View ring;
    private Show shown = Show.NONE;
    private Show refused = Show.NONE;
    private boolean hidden;
    private boolean pillOk;
    private RingPlacement.Layout layout;
    private Runnable probeEnd;
    private final List<Animator> anims = new ArrayList<>();
    private final List<View> fading = new ArrayList<>();

    CallOverlay(Buttons buttons) {
        this.buttons = buttons;
        live = this;
    }

    boolean isShown() {
        return pill != null || pillBtns != null || dot != null || ring != null;
    }

    // ------------------------------------------------------------------ affichage demandé par la machine

    /**
     * Montre ce que la machine demande. Faux = accessibilité reliée mais fenêtre refusée (la machine bascule alors sur la
     * notification) ; une forme déjà refusée n'est pas redemandée (vrai). Vrai aussi quand rien n'est à montrer ou qu'il
     * n'y a pas d'accessibilité (la machine le sait déjà).
     */
    boolean render(Show show, boolean shadeOpen) {
        ClovisAccessibilityService svc = ClovisAccessibilityService.current();
        if (svc != owner) {
            dropViews();
            owner = svc;
            wm = svc == null ? null : svc.getSystemService(WindowManager.class);
            refused = Show.NONE;
        }
        if (show == Show.NONE || svc == null) {
            if (shown != Show.NONE) {
                dropViews();
            }
            shown = Show.NONE;
            refused = Show.NONE;
            return true;
        }
        if (wm == null) {
            return false;
        }
        if (!OverlayRetry.retry(show, refused)) {
            return true;                                        // déjà refusée telle quelle : pas de nouvel ajout
        }
        try {
            if (probeEnd != null) {
                dropViews();                                    // une forme d'essai ne retire jamais la vraie (et l'inverse)
            }
            RingPlacement.Layout before = layout;
            layout = computeLayout(svc, null);
            hidden = shadeOpen;
            if (show != shown || (show == Show.PILL_OK) != pillOk) {
                swap(svc, show);
            } else if (!layout.sameAs(before)) {
                reposition(svc, before);                        // décalage OLED, rotation, police : la pose suit
            }
            applyVisibility();
            refused = Show.NONE;
            return true;
        } catch (RuntimeException e) {                          // BadTokenException, fenêtre refusée, etc.
            Log.w(TAG, "fenêtre d'appel refusée : " + e.getClass().getSimpleName());
            dropViews();
            shown = Show.NONE;
            refused = show;
            return false;
        }
    }

    private void swap(Context ctx, Show show) {
        boolean slide = ValueAnimator.areAnimatorsEnabled();
        View oldDot = dot;
        Show before = shown;
        shown = show;
        pillOk = show == Show.PILL_OK;
        if (show == Show.PILL || show == Show.PILL_OK) {
            removeQuiet(dot);
            dot = null;
            removeQuiet(ring);
            ring = null;
            buildPill(ctx, slide ? 150 : 0, buttons::transcribe, buttons::no);
            if (show == Show.PILL) {
                final View p = pill;                            // la vue elle-même, jamais le champ relu plus tard
                p.post(() -> p.announceForAccessibility(CallOverlayViews.ASK));
            }
        } else if (show == Show.DOT) {
            removeQuiet(ring);
            ring = null;
            removePill();
            if (dot == null) {
                dot = CallOverlayViews.dot(ctx, layout);
                WindowManager.LayoutParams lp = dotParams();
                int toX = lp.x;
                boolean fromPill = slide && before == Show.PILL_OK;
                if (fromPill) {                                  // la pastille se réduit en rond, qui glisse à sa place
                    lp.x = layout.pillLeft + layout.pillWidth / 2 - Math.round(layout.waitRadius);
                }
                add(dot, lp, slide ? 150 : 0);
                if (fromPill) {
                    slide(dot, 200, toX, false, true);
                }
            } else {
                update(dot, dotParams());
            }
        } else {                                                // RING : le rond glisse sur le point et devient l'anneau
            removePill();
            ring = CallOverlayViews.ring(ctx, layout);
            add(ring, ringParams(), slide ? 150 : 0);
            if (oldDot != null) {
                dot = null;
                if (slide) {
                    slide(oldDot, 200, Math.round(layout.dotX - layout.waitRadius), true, false);
                } else {
                    removeQuiet(oldDot);
                }
            }
        }
    }

    /** Pastille : fond et texte (sans appui), puis boutons dans leur fenêtre (sauf « accord » : texte seul). */
    private void buildPill(Context ctx, int fadeMs, Runnable yes, Runnable no) {
        removePill();
        pillYes = yes;
        pillNo = no;
        CallOverlayViews.PillRoot btns = null;
        int bw = 0;
        if (!pillOk) {
            btns = CallOverlayViews.pillButtons(ctx, layout, yes, no);
            bw = CallOverlayViews.buttonsWidth(btns);
        }
        pillBtnsWidth = bw;
        pill = CallOverlayViews.pillBody(ctx, layout, pillOk, bw);
        add(pill, bodyParams(), fadeMs);
        if (btns != null) {
            pillBtns = btns;
            add(pillBtns, buttonsParams(), fadeMs);
        }
    }

    private void removePill() {
        removeQuiet(pill);
        removeQuiet(pillBtns);
        pill = null;
        pillBtns = null;
    }

    private void add(View v, WindowManager.LayoutParams lp, int fadeMs) {
        if (fadeMs > 0) {
            v.setAlpha(0f);
        }
        wm.addView(v, lp);
        if (fadeMs > 0) {
            v.animate().alpha(1f).setDuration(fadeMs).start();
        }
    }

    /**
     * Glisse la fenêtre de la vue sur l'axe horizontal EN DÉPLAÇANT la fenêtre (la vue seule sortirait de son cadre de
     * quelques dp et serait coupée). {@code fadeOut} : disparaît en fin de course puis la fenêtre est retirée. Le
     * gestionnaire de fenêtres est celui du départ : un détachement en cours de route ne laisse aucune vue.
     */
    private void slide(View v, long ms, int toX, boolean fadeOut, boolean scaleUp) {
        final WindowManager m = wm;
        final WindowManager.LayoutParams lp = (WindowManager.LayoutParams) v.getLayoutParams();
        final int fromX = lp.x;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(ms);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(an -> {
            float f = (Float) an.getAnimatedValue();
            lp.x = fromX + Math.round((toX - fromX) * f);
            if (fadeOut) {
                v.setAlpha(1f - f);
            }
            if (scaleUp) {
                v.setScaleX(0.95f + 0.05f * f);
                v.setScaleY(0.95f + 0.05f * f);
            }
            try {
                m.updateViewLayout(v, lp);
            } catch (RuntimeException e) {
                an.cancel();
            }
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator an) {
                anims.remove(an);
                if (fadeOut) {
                    fading.remove(v);
                    removeQuiet(v, m);
                }
            }
        });
        anims.add(a);
        if (fadeOut) {
            fading.add(v);
        }
        a.start();
    }

    // ------------------------------------------------------------------ positions

    private RingPlacement.Layout computeLayout(Context ctx, RingPlacement.Input override) {
        RingPlacement.Input in = override != null ? override : new RingPlacement.Input();
        WindowMetrics metrics = wm.getMaximumWindowMetrics();
        Rect b = metrics.getBounds();
        in.widthPx = b.width();
        in.heightPx = b.height();
        in.density = ctx.getResources().getDisplayMetrics().density;
        in.fontScale = ctx.getResources().getConfiguration().fontScale;
        WindowInsets insets = metrics.getWindowInsets();
        in.statusBarPx = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
        if (in.statusBarPx <= 0) {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            in.statusBarPx = id > 0 ? ctx.getResources().getDimensionPixelSize(id) : 0;
        }
        DisplayCutout cut = insets.getDisplayCutout();
        if (cut != null) {
            List<Rect> rects = cut.getBoundingRects();
            in.cutouts = new int[rects.size()][];
            for (int i = 0; i < rects.size(); i++) {
                Rect r = rects.get(i);
                in.cutouts[i] = new int[] {r.left, r.top, r.right, r.bottom};
            }
        }
        try {
            in.rotation = wm.getDefaultDisplay().getRotation();
        } catch (RuntimeException e) {
            in.rotation = 0;
        }
        in.shiftPx = (int) ((System.currentTimeMillis() / ListenTuning.OLED_SHIFT_MS) % 3) - 1;
        return RingPlacement.compute(in);
    }

    /** Orientation ou taille changées : tout se repose, la pastille est reconstruite (trou et largeurs du portrait). */
    private void layoutAgain() {
        ClovisAccessibilityService svc = ClovisAccessibilityService.current();
        if (svc == null || wm == null || !isShown()) {
            return;
        }
        try {
            RingPlacement.Layout before = layout;
            layout = computeLayout(svc, null);
            reposition(svc, before);
            applyVisibility();
        } catch (RuntimeException e) {
            Log.w(TAG, "fenêtre d'appel : repose refusée (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** La disposition a changé : la pastille est reconstruite si son cadre change, le reste est simplement déplacé. */
    private void reposition(Context ctx, RingPlacement.Layout before) {
        if (pill != null && !layout.samePill(before)) {
            buildPill(ctx, 0, pillYes, pillNo);
        } else if (pill != null) {
            update(pill, bodyParams());
            update(pillBtns, buttonsParams());
        }
        update(dot, dotParams());
        update(ring, ringParams());
    }

    private void update(View v, WindowManager.LayoutParams lp) {
        if (v != null) {
            wm.updateViewLayout(v, lp);
        }
    }

    private WindowManager.LayoutParams params(int w, int h, int x, int y, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | (touchable ? 0 : WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setTitle("clovis-appel");
        return lp;
    }

    /** Fond et texte : aucun appui (la barre d'état et le volet restent utilisables sous la pastille). */
    private WindowManager.LayoutParams bodyParams() {
        return params(layout.pillWidth, layout.pillHeight, layout.pillLeft, layout.pillTop, false);
    }

    /** Boutons : la seule zone qui capte un appui, collée au bord droit de la pastille. */
    private WindowManager.LayoutParams buttonsParams() {
        return params(pillBtnsWidth, layout.pillHeight + layout.pillOverflow,
                layout.pillLeft + layout.pillWidth - pillBtnsWidth, layout.pillTop, true);
    }

    private WindowManager.LayoutParams dotParams() {
        int s = Math.round(layout.waitRadius * 2);
        return params(s, s, Math.round(layout.waitX - layout.waitRadius), Math.round(layout.waitY - layout.waitRadius),
                false);
    }

    private WindowManager.LayoutParams ringParams() {
        int s = ring == null ? 0 : CallOverlayViews.ringSize(ring.getContext(), layout);
        return params(s, s, Math.round(layout.dotX - s / 2f), Math.round(layout.dotY - s / 2f), false);
    }

    // ------------------------------------------------------------------ retrait

    /** Volet des notifications ouvert : tout est caché, tout revient à la fermeture. */
    private void applyVisibility() {
        int v = hidden ? View.INVISIBLE : View.VISIBLE;
        for (View x : new View[] {pill, pillBtns, dot, ring}) {
            if (x != null) {
                x.setVisibility(v);
            }
        }
    }

    private void removeQuiet(View v) {
        removeQuiet(v, wm);
    }

    private static void removeQuiet(View v, WindowManager m) {
        if (v == null) {
            return;
        }
        try {
            if (m != null) {
                m.removeViewImmediate(v);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "fenêtre d'appel : retrait ignoré (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void dropViews() {
        for (Animator a : new ArrayList<>(anims)) {
            a.removeAllListeners();
            a.cancel();
        }
        anims.clear();
        for (View v : new ArrayList<>(fading)) {
            removeQuiet(v);
        }
        fading.clear();
        removePill();
        removeQuiet(dot);
        removeQuiet(ring);
        dot = null;
        ring = null;
        if (probeEnd != null) {
            MAIN.removeCallbacks(probeEnd);
            probeEnd = null;
        }
    }

    /** Service délié, déconnexion, destruction : aucune vue oubliée. */
    void detach() {
        dropViews();
        shown = Show.NONE;
        refused = Show.NONE;
        owner = null;
        wm = null;
    }

    // ------------------------------------------------------------------ forme d'essai (adb)

    /**
     * Montre une forme seule avec des textes fixes pendant {@code seconds}. Faux si une fenêtre d'appel est déjà montrée,
     * sans accessibilité ou fenêtre refusée. Jamais le micro, jamais une route. Un vrai appel qui arrive pendant l'essai
     * le remplace (voir {@link #render}).
     */
    boolean probe(String mode, RingPlacement.Input in, int seconds) {
        ClovisAccessibilityService svc = ClovisAccessibilityService.current();
        if (svc == null || isShown()) {
            return false;
        }
        owner = svc;
        wm = svc.getSystemService(WindowManager.class);
        try {
            layout = computeLayout(svc, in);
            if ("pill".equals(mode)) {
                pillOk = false;
                buildPill(svc, 0, () -> { }, () -> { });
            } else if ("dot".equals(mode)) {
                dot = CallOverlayViews.dot(svc, layout);
                add(dot, dotParams(), 0);
            } else {
                ring = CallOverlayViews.ring(svc, layout);
                add(ring, ringParams(), 0);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "forme d'essai refusée : " + e.getClass().getSimpleName());
            dropViews();
            return false;
        }
        probeEnd = () -> {
            probeEnd = null;
            dropViews();
        };
        MAIN.postDelayed(probeEnd, seconds * 1000L);
        return true;
    }
}
