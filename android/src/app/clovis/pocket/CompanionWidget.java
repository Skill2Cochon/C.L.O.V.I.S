package app.clovis.pocket;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * Widget 4x2 « Compagnon C.L.O.V.I.S. » (2.2) : mascotte rubis translucide + bulle BD fixe (ouvrir l'app, zéro doublon)
 * et trois boutons tactiles distincts : Parler (écoute directe), Réunion (écoute silencieuse) et Silence immédiat.
 */
public final class CompanionWidget extends AppWidgetProvider {
    private static final int REQUEST_OPEN = 31;
    private static final int REQUEST_SILENCE = 32;
    private static final int REQUEST_MEETING = 33;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        AppLocale.init(context);
        WidgetMascot.Mood mood = WidgetMascot.moodForNow();
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, buildViews(context, mood));
        }
    }

    static RemoteViews buildViews(Context context, WidgetMascot.Mood mood) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_companion);
        views.setImageViewBitmap(R.id.widget_comp_mascot, WidgetMascot.render(mood));
        views.setTextViewText(R.id.widget_comp_bubble, WidgetMascot.bubbleText(context, mood));
        PendingIntent open = openIntent(context);
        views.setOnClickPendingIntent(R.id.widget_comp_mascot, open);
        views.setOnClickPendingIntent(R.id.widget_comp_bubble, open);
        views.setOnClickPendingIntent(R.id.widget_comp_talk, TalkWidget.talkIntent(context));
        views.setOnClickPendingIntent(R.id.widget_comp_meeting, meetingIntent(context));
        views.setOnClickPendingIntent(R.id.widget_comp_silence, silenceIntent(context));
        return views;
    }

    private static PendingIntent openIntent(Context context) {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .setClass(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, REQUEST_OPEN, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent meetingIntent(Context context) {
        Intent intent = new Intent(Config.ACTION_WIDGET_MEETING)
                .setClass(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, REQUEST_MEETING, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent silenceIntent(Context context) {
        Intent intent = new Intent(context, WidgetActionReceiver.class)
                .setAction(WidgetDecision.ACTION_SILENCE);
        return PendingIntent.getBroadcast(context, REQUEST_SILENCE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
