package app.clovis.pocket;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * Vue overlay des 4 bords de l'écran (2.15) : dégradé coloré doux autour du cadre,
 * liseré fin lumineux et centre 100 % transparent. Zéro allocation pendant l'animation.
 */
final class ControlAuraView extends View {
    private static final long PULSE_DURATION_MS = 2600L;

    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path topPath = new Path();
    private final Path bottomPath = new Path();
    private final Path leftPath = new Path();
    private final Path rightPath = new Path();
    private final RectF rimRect = new RectF();

    private Shader topShader;
    private Shader bottomShader;
    private Shader leftShader;
    private Shader rightShader;

    private String colorHex = AuraSpec.DEFAULT_COLOR;
    private int intensity = AuraSpec.DEFAULT_INTENSITY;
    private int lastW;
    private int lastH;
    private float breathPhase;
    private float rimRadiusPx;
    private ValueAnimator pulse;

    ControlAuraView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        edgePaint.setStyle(Paint.Style.FILL);
        edgePaint.setDither(true);
        rimPaint.setStyle(Paint.Style.STROKE);
        float density = context.getResources().getDisplayMetrics().density;
        rimPaint.setStrokeWidth(2.5f * density);
        rimRadiusPx = 24f * density;
    }

    @Override
    public CharSequence getAccessibilityClassName() {
        return ControlAuraOverlay.MARKER;
    }

    void updateStyle(String hex, int newIntensity) {
        String cleanHex = AuraSpec.normalizeColor(hex);
        int clamped = AuraSpec.clampIntensity(newIntensity);
        if (cleanHex.equals(colorHex) && clamped == intensity && topShader != null) {
            return;
        }
        colorHex = cleanHex;
        intensity = clamped;
        rebuildShaders();
        invalidate();
    }

    void startPulse() {
        if (!isAttachedToWindow()) {
            return;
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            breathPhase = 0f;
            invalidate();
            return;
        }
        if (pulse != null && pulse.isRunning()) {
            return;
        }
        stopPulse();
        pulse = ValueAnimator.ofFloat(0f, (float) (2.0 * Math.PI));
        pulse.setDuration(PULSE_DURATION_MS);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setInterpolator(new LinearInterpolator());
        pulse.addUpdateListener(an -> {
            breathPhase = (Float) an.getAnimatedValue();
            invalidate();
        });
        pulse.start();
    }

    void stopPulse() {
        if (pulse != null) {
            pulse.removeAllUpdateListeners();
            pulse.cancel();
            pulse = null;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startPulse();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopPulse();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != lastW || h != lastH) {
            lastW = w;
            lastH = h;
            rebuildShaders();
        }
    }

    private void rebuildShaders() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float bandPx = Math.min(AuraSpec.bandDp(intensity) * density, Math.min(w, h) * 0.35f);
        int rgb = AuraSpec.parseRgb(colorHex);
        int peak = AuraSpec.peakAlpha(intensity, 1.0f);
        int[] stops = AuraSpec.gradientStops(rgb, peak);
        float[] pos = AuraSpec.STOP_POSITIONS;

        topShader = new LinearGradient(0f, 0f, 0f, bandPx, stops, pos, Shader.TileMode.CLAMP);
        bottomShader = new LinearGradient(0f, h, 0f, h - bandPx, stops, pos, Shader.TileMode.CLAMP);
        leftShader = new LinearGradient(0f, 0f, bandPx, 0f, stops, pos, Shader.TileMode.CLAMP);
        rightShader = new LinearGradient(w, 0f, w - bandPx, 0f, stops, pos, Shader.TileMode.CLAMP);

        // Trapèzes jointifs le long des diagonales des coins : raccord uniforme sans sur-opacité aux angles.
        topPath.reset();
        topPath.moveTo(0f, 0f);
        topPath.lineTo(w, 0f);
        topPath.lineTo(w - bandPx, bandPx);
        topPath.lineTo(bandPx, bandPx);
        topPath.close();

        bottomPath.reset();
        bottomPath.moveTo(0f, h);
        bottomPath.lineTo(bandPx, h - bandPx);
        bottomPath.lineTo(w - bandPx, h - bandPx);
        bottomPath.lineTo(w, h);
        bottomPath.close();

        leftPath.reset();
        leftPath.moveTo(0f, 0f);
        leftPath.lineTo(bandPx, bandPx);
        leftPath.lineTo(bandPx, h - bandPx);
        leftPath.lineTo(0f, h);
        leftPath.close();

        rightPath.reset();
        rightPath.moveTo(w, 0f);
        rightPath.lineTo(w, h);
        rightPath.lineTo(w - bandPx, h - bandPx);
        rightPath.lineTo(w - bandPx, bandPx);
        rightPath.close();

        float halfStroke = rimPaint.getStrokeWidth() * 0.5f;
        rimRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke);
        rimPaint.setColor(AuraSpec.rimColor(rgb, peak));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (topShader == null) {
            rebuildShaders();
            if (topShader == null) {
                return;
            }
        }
        float sine = (float) Math.sin(breathPhase);
        float factor = 0.78f + 0.22f * ((sine + 1f) * 0.5f);
        int modAlpha = Math.max(0, Math.min(255, Math.round(255f * factor)));
        edgePaint.setAlpha(modAlpha);

        edgePaint.setShader(topShader);
        canvas.drawPath(topPath, edgePaint);
        edgePaint.setShader(bottomShader);
        canvas.drawPath(bottomPath, edgePaint);
        edgePaint.setShader(leftShader);
        canvas.drawPath(leftPath, edgePaint);
        edgePaint.setShader(rightShader);
        canvas.drawPath(rightPath, edgePaint);

        int rimBaseAlpha = (AuraSpec.rimColor(AuraSpec.parseRgb(colorHex), AuraSpec.peakAlpha(intensity, 1.0f)) >>> 24);
        rimPaint.setAlpha(Math.max(0, Math.min(255, Math.round(rimBaseAlpha * factor))));
        canvas.drawRoundRect(rimRect, rimRadiusPx, rimRadiusPx, rimPaint);
    }
}
