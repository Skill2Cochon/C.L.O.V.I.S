package app.clovis.pocket;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.Calendar;

/**
 * Rendu expressif dynamique de la mascotte C.L.O.V.I.S. pour les widgets Android (sphère rubis Fresnel +
 * cœur doré + visage vivant qui s'adapte à l'heure, au déverrouillage et aux interactions).
 *
 * <p>Note Android : les {@code AppWidget} n'autorisent pas d'animation continue à 60 ips ni de capteur en
 * arrière-plan ; cette classe rend Clovis vivant par expressions variées et mises à jour à chaque déverrouillage,
 * interaction et changement de tranche horaire.
 */
final class WidgetMascot {
    enum Mood {
        SLEEP, MORNING, CURIOUS_LEFT, CURIOUS_RIGHT, COZY, HAPPY, LISTEN
    }

    private static final int SIZE_PX = 192;
    private static int variationCounter;

    private WidgetMascot() {
    }

    /** Choisit une humeur naturelle selon l'heure et varie subtilement le regard à chaque rafraîchissement. */
    static Mood moodForNow() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int pick = Math.abs(++variationCounter) % 3;
        if (hour >= 23 || hour < 6) {
            return Mood.SLEEP;
        }
        if (hour < 11) {
            return pick == 0 ? Mood.HAPPY : Mood.MORNING;
        }
        if (hour < 18) {
            return pick == 0 ? Mood.CURIOUS_LEFT : (pick == 1 ? Mood.CURIOUS_RIGHT : Mood.HAPPY);
        }
        return pick == 0 ? Mood.CURIOUS_RIGHT : Mood.COZY;
    }

    /** Petite phrase de bulle BD adaptée à l'heure et à l'humeur (jamais aucune donnée privée). */
    static String bubbleText(Context context, Mood mood) {
        if (mood == Mood.LISTEN) {
            return AppLocale.t(R.string.widget_bubble_listen);
        }
        if (mood == Mood.SLEEP) {
            return AppLocale.t(R.string.widget_bubble_sleep);
        }
        if (mood == Mood.MORNING) {
            return AppLocale.t(R.string.widget_bubble_morning);
        }
        if (mood == Mood.HAPPY) {
            return AppLocale.t(R.string.widget_bubble_happy);
        }
        if (mood == Mood.COZY) {
            return AppLocale.t(R.string.widget_bubble_evening);
        }
        return AppLocale.t(R.string.widget_companion_prompt);
    }

    /** Rafraîchit tous les widgets posés sur l'écran d'accueil avec l'humeur donnée (ou selon l'heure si null). */
    static void refreshAll(Context context, Mood forcedMood) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        AppLocale.init(app);
        Mood mood = forcedMood != null ? forcedMood : moodForNow();
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(app);
            if (mgr == null) {
                return;
            }
            int[] compIds = mgr.getAppWidgetIds(new ComponentName(app, CompanionWidget.class));
            if (compIds != null && compIds.length > 0) {
                for (int id : compIds) {
                    mgr.updateAppWidget(id, CompanionWidget.buildViews(app, mood));
                }
            }
            int[] talkIds = mgr.getAppWidgetIds(new ComponentName(app, TalkWidget.class));
            if (talkIds != null && talkIds.length > 0) {
                for (int id : talkIds) {
                    mgr.updateAppWidget(id, TalkWidget.buildViews(app, mood));
                }
            }
        } catch (RuntimeException ignored) {
            // lanceur indisponible
        }
    }

    /** Dessine la mascotte Clovis en 192x192 ARGB_8888 selon l'humeur demandée. */
    static Bitmap render(Mood mood) {
        Mood m = mood != null ? mood : Mood.MORNING;
        Bitmap bmp = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float cx = SIZE_PX * 0.5f;
        float cy = SIZE_PX * 0.5f;
        float r = SIZE_PX * 0.42f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1. Halo doux externe
        int auraColor = (m == Mood.LISTEN || m == Mood.MORNING || m == Mood.HAPPY)
                ? Color.argb(66, 244, 189, 74) : Color.argb(42, 168, 41, 74);
        p.setShader(new RadialGradient(cx, cy, r * 1.15f, auraColor, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r * 1.15f, p);
        p.setShader(null);

        // 2. Corps sphère rubis profond
        p.setShader(new RadialGradient(cx - r * 0.14f, cy - r * 0.16f, r * 1.05f,
                new int[]{Color.rgb(176, 36, 76), Color.rgb(132, 22, 52), Color.rgb(74, 10, 30)},
                new float[]{0f, 0.65f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, p);
        p.setShader(null);

        // 3. Lueur dorée au cœur
        int glowAlpha = m == Mood.SLEEP ? 55 : (m == Mood.LISTEN || m == Mood.HAPPY ? 135 : 95);
        p.setShader(new RadialGradient(cx, cy + 4f, r * 0.72f,
                Color.argb(glowAlpha, 255, 222, 126), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r * 0.92f, p);
        p.setShader(null);

        // 4. Constellation interne dorée (nœuds + liens fins)
        drawNodes(c, cx, cy, r, m);

        // 5. Reflet spéculaire verre Fresnel en haut à gauche
        c.save();
        c.translate(cx - r * 0.34f, cy - r * 0.40f);
        c.rotate(-35f);
        p.setShader(new LinearGradient(0, -r * 0.12f, 0, r * 0.12f,
                Color.argb(148, 255, 248, 232), Color.argb(10, 255, 248, 232), Shader.TileMode.CLAMP));
        c.drawOval(new RectF(-r * 0.26f, -r * 0.11f, r * 0.26f, r * 0.11f), p);
        p.setShader(null);
        c.restore();

        // 6. Contour rubis fin (ou anneau doré en écoute)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(m == Mood.LISTEN ? 4.5f : 3.2f);
        p.setColor(m == Mood.LISTEN ? Color.rgb(244, 189, 74) : Color.argb(215, 72, 10, 28));
        c.drawCircle(cx, cy, r, p);
        p.setStyle(Paint.Style.FILL);

        // 7. Visage kawaii expressif
        drawFace(c, cx, cy, r, m);
        return bmp;
    }

    private static void drawNodes(Canvas c, float cx, float cy, float r, Mood m) {
        float[][] pts = {
                {-0.42f, -0.32f}, {0.40f, -0.34f}, {-0.48f, 0.20f}, {0.46f, 0.22f},
                {0.0f, -0.50f}, {0.0f, 0.48f}, {-0.24f, 0.40f}, {0.26f, 0.38f},
                {-0.28f, -0.10f}, {0.28f, -0.12f}
        };
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setStrokeWidth(2.2f);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setColor(m == Mood.SLEEP ? Color.argb(85, 226, 148, 28) : Color.argb(145, 244, 189, 74));
        int[][] edges = {{0, 4}, {4, 1}, {0, 8}, {1, 9}, {8, 2}, {9, 3}, {2, 6}, {6, 5}, {5, 7}, {7, 3}, {8, 9}};
        for (int[] e : edges) {
            c.drawLine(cx + pts[e[0]][0] * r, cy + pts[e[0]][1] * r,
                    cx + pts[e[1]][0] * r, cy + pts[e[1]][1] * r, line);
        }
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(m == Mood.SLEEP ? Color.argb(130, 244, 189, 74) : Color.argb(215, 255, 224, 138));
        for (float[] pt : pts) {
            c.drawCircle(cx + pt[0] * r, cy + pt[1] * r, 3.3f, dot);
        }
    }

    private static void drawFace(Canvas c, float cx, float cy, float r, Mood m) {
        float shiftX = m == Mood.CURIOUS_LEFT ? -r * 0.11f : (m == Mood.CURIOUS_RIGHT ? r * 0.11f : 0f);
        float shiftY = m == Mood.SLEEP ? r * 0.05f : -r * 0.03f;
        float sep = r * 0.26f;

        Paint eye = new Paint(Paint.ANTI_ALIAS_FLAG);
        eye.setColor(Color.rgb(255, 246, 223));
        eye.setStrokeCap(Paint.Cap.ROUND);

        if (m == Mood.SLEEP) {
            eye.setStyle(Paint.Style.STROKE);
            eye.setStrokeWidth(5.8f);
            for (int s : new int[]{-1, 1}) {
                float x = cx + shiftX + s * sep;
                float y = cy + shiftY;
                Path arc = new Path();
                arc.moveTo(x - 12f, y - 2f);
                arc.quadTo(x, y + 11f, x + 12f, y - 2f);
                c.drawPath(arc, eye);
            }
            // Petits « zZ » dorés discrets
            Paint zPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            zPaint.setColor(Color.rgb(255, 224, 138));
            zPaint.setTextSize(22f);
            zPaint.setFakeBoldText(true);
            c.drawText("z", cx + r * 0.42f, cy - r * 0.44f, zPaint);
            zPaint.setTextSize(16f);
            c.drawText("z", cx + r * 0.62f, cy - r * 0.62f, zPaint);
            return;
        }

        if (m == Mood.HAPPY || m == Mood.MORNING) {
            eye.setStyle(Paint.Style.STROKE);
            eye.setStrokeWidth(6.0f);
            for (int s : new int[]{-1, 1}) {
                float x = cx + shiftX + s * sep;
                float y = cy + shiftY + 3f;
                Path arc = new Path();
                arc.moveTo(x - 12f, y + 4f);
                arc.quadTo(x, y - 13f, x + 12f, y + 4f);
                c.drawPath(arc, eye);
            }
            drawCheeks(c, cx + shiftX, cy + shiftY, r);
            if (m == Mood.HAPPY) {
                Paint star = new Paint(Paint.ANTI_ALIAS_FLAG);
                star.setColor(Color.rgb(255, 232, 150));
                c.drawCircle(cx + r * 0.56f, cy - r * 0.52f, 4.5f, star);
                c.drawCircle(cx - r * 0.58f, cy - r * 0.44f, 3.2f, star);
            }
            return;
        }

        // Yeux ovales brillants (CURIOUS_LEFT, CURIOUS_RIGHT, COZY, LISTEN)
        eye.setStyle(Paint.Style.FILL);
        for (int s : new int[]{-1, 1}) {
            float x = cx + shiftX + s * sep;
            float y = cy + shiftY;
            float rx = m == Mood.LISTEN ? 11.5f : 10.2f;
            float ry = m == Mood.LISTEN ? 17.5f : 15.2f;
            if ((m == Mood.CURIOUS_LEFT && s < 0) || (m == Mood.CURIOUS_RIGHT && s > 0)) {
                ry *= 1.12f;
            }
            c.drawOval(new RectF(x - rx, y - ry, x + rx, y + ry), eye);
        }
        if (m == Mood.COZY) {
            drawCheeks(c, cx + shiftX, cy + shiftY, r);
        }
    }

    private static void drawCheeks(Canvas c, float cx, float cy, float r) {
        Paint blush = new Paint(Paint.ANTI_ALIAS_FLAG);
        blush.setColor(Color.argb(140, 255, 164, 184));
        for (int s : new int[]{-1, 1}) {
            float x = cx + s * r * 0.42f;
            float y = cy + r * 0.18f;
            c.drawOval(new RectF(x - 10f, y - 6f, x + 10f, y + 6f), blush);
        }
    }
}
