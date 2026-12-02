package app.jarvis.pocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Vues des fenêtres d'appel (1.36, lot 4) : pastille (fond et texte, puis boutons dans leur propre fenêtre), rond
 * d'attente, anneau. Android mince : aucune décision ici, les positions viennent de {@link RingPlacement}. Textes FIXES
 * (ni nom, ni numéro, ni appli), identiques écran verrouillé. Chaque vue annonce {@link #MARKER} comme classe
 * d'accessibilité : le service ignore les événements de nos fenêtres.
 */
final class CallOverlayViews {
    static final String MARKER = "app.jarvis.pocket.CallOverlay";
    static final String ASK = "Transcrire cet appel ?";
    static final String OK = "D'accord, dès que tu décroches. Préviens ton interlocuteur.";
    static final String YES = "Transcrire";
    static final String NO = "Non";

    private CallOverlayViews() {
    }

    /** Rond orange plein (place d'attente). Ne capte rien. */
    static final class Dot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Dot(Context context) {
            super(context);
            paint.setColor(ListenTuning.RING_COLOR);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f, paint);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return MARKER;
        }
    }

    /** Anneau creux autour du point vert, avec un liseré sombre fixe pour les barres claires. Ne capte rien. */
    static final class Ring extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float stroke;
        private final float halo;

        Ring(Context context, float stroke, float halo) {
            super(context);
            this.stroke = stroke;
            this.halo = halo;
            paint.setStyle(Paint.Style.STROKE);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float c = getWidth() / 2f;
            float outer = c - halo;
            paint.setStrokeWidth(halo);
            paint.setColor(ListenTuning.RING_HALO_COLOR);
            canvas.drawCircle(c, c, outer + halo / 2f, paint);                    // liseré dehors
            canvas.drawCircle(c, c, outer - stroke - halo / 2f, paint);           // liseré dedans
            paint.setStrokeWidth(stroke);
            paint.setColor(ListenTuning.RING_COLOR);
            canvas.drawCircle(c, c, outer - stroke / 2f, paint);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return MARKER;
        }
    }

    /** Fond noir et texte de la pastille : ne capte aucun appui (la barre d'état reste utilisable dessous). */
    static final class PillBody extends FrameLayout {
        PillBody(Context context) {
            super(context);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return MARKER;
        }
    }

    /** Racine des boutons : seule zone touchable ; glissement vers le haut = « Non ». */
    static final class PillRoot extends FrameLayout {
        private float downY;
        private final Runnable no;
        private final float swipePx;

        PillRoot(Context context, Runnable no) {
            super(context);
            this.no = no;
            this.swipePx = 20 * context.getResources().getDisplayMetrics().density;
            setFilterTouchesWhenObscured(true);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downY = e.getRawY();
            } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE && downY - e.getRawY() > swipePx) {
                downY = Float.MAX_VALUE;
                post(no);        // jamais au milieu de la distribution du toucher : la fenêtre est retirée juste après
                return true;
            }
            return false;
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return MARKER;
        }
    }

    static Dot dot(Context context, RingPlacement.Layout l) {
        return new Dot(context);
    }

    static Ring ring(Context context, RingPlacement.Layout l) {
        return new Ring(context, l.ringStroke, ListenTuning.RING_HALO_DP * context.getResources().getDisplayMetrics().density);
    }

    static int ringSize(Context context, RingPlacement.Layout l) {
        float halo = ListenTuning.RING_HALO_DP * context.getResources().getDisplayMetrics().density;
        return Math.round(2 * (l.ringOuterRadius + halo));
    }

    /** Largeur à donner à la fenêtre des boutons (mesurée : suit la police et la langue). */
    static int buttonsWidth(PillRoot root) {
        root.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return Math.max(1, root.getMeasuredWidth());
    }

    /**
     * Fond noir et texte blanc de la pastille ; texte à gauche du trou de la caméra s'il y en a un, sinon sur la largeur
     * libre à gauche des boutons ({@code buttonsWidth}). « Accord » = texte seul, en taille automatique.
     */
    static PillBody pillBody(Context context, RingPlacement.Layout l, boolean ok, int buttonsWidth) {
        float d = context.getResources().getDisplayMetrics().density;
        int h = l.pillHeight;
        int pad = Math.round(14 * d);
        PillBody root = new PillBody(context);
        View bg = new View(context);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.BLACK);
        shape.setCornerRadius(h / 2f);
        bg.setBackground(shape);
        bg.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h, Gravity.TOP));
        TextView text = new TextView(context);
        text.setText(ok ? OK : ASK);
        text.setTextColor(Color.WHITE);
        text.setMaxLines(2);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setPadding(pad, 0, pad / 2, 0);
        if (ok) {
            text.setAutoSizeTextTypeUniformWithConfiguration(8, 13, 1, TypedValue.COMPLEX_UNIT_SP);
        } else {
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        }
        int width = l.holeLeft >= 0 ? l.holeLeft : Math.max(1, l.pillWidth - (ok ? 0 : buttonsWidth));
        root.addView(text, new FrameLayout.LayoutParams(width, h, Gravity.TOP | Gravity.START));
        return root;
    }

    /** Boutons « Non » et « Transcrire », alignés à droite de la pastille (sous le fond, dans leur fenêtre). */
    static PillRoot pillButtons(Context context, RingPlacement.Layout l, Runnable yes, Runnable no) {
        float d = context.getResources().getDisplayMetrics().density;
        int h = l.pillHeight;
        int over = l.pillOverflow;
        int pad = Math.round(14 * d);
        PillRoot root = new PillRoot(context, no);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(button(context, NO, false, h, over, pad, no));
        row.addView(button(context, YES, true, h, over, pad, yes));
        root.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h + over, Gravity.TOP | Gravity.END));
        return root;
    }

    private static TextView button(Context context, String label, boolean filled, int h, int over, int pad, Runnable on) {
        float d = context.getResources().getDisplayMetrics().density;
        TextView b = new TextView(context);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setClickable(true);
        b.setFilterTouchesWhenObscured(true);
        b.setMinWidth(Math.round(56 * d));
        b.setPadding(pad, 0, pad, over);
        if (filled) {
            GradientDrawable fill = new GradientDrawable();
            fill.setColor(ListenTuning.RING_COLOR);
            fill.setCornerRadius(h);
            int v = Math.round(h / 8f);
            b.setBackground(new InsetDrawable(fill, 0, v, 0, over + v));
            b.setTextColor(0xFF1A1A1A);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            lp.setMarginEnd(Math.round(6 * d));
            b.setLayoutParams(lp);
        } else {
            b.setTextColor(Color.WHITE);
            b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        b.setOnClickListener(v -> on.run());
        return b;
    }
}
