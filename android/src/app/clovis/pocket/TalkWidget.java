package app.clovis.pocket;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * Widget 1x1 direct « Parler à C.L.O.V.I.S. » (2.0) : un seul bouton rond avec la mascotte rubis translucide.
 * Un appui lance immédiatement l'écoute vocale (fonctionne aussi si la veille du mot d'éveil est coupée).
 */
public final class TalkWidget extends AppWidgetProvider {
    private static final int REQUEST_TALK = 21;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, views(context));
        }
    }

    private static RemoteViews views(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_talk);
        views.setOnClickPendingIntent(R.id.widget_talk_button, talkIntent(context));
        return views;
    }

    static PendingIntent talkIntent(Context context) {
        Intent intent = new Intent(Intent.ACTION_ASSIST)
                .setClass(context, MainActivity.class)
                .putExtra(Config.EXTRA_ASSIST_DECIDED, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, REQUEST_TALK, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
