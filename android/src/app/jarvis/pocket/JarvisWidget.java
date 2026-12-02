package app.jarvis.pocket;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * Widget d'accueil « Jarvis » (1.32) : deux boutons ronds, « Silence » et « Parler ». Le contenu est fixe : ni message, ni
 * nom, ni état de conversation. Chaque bouton envoie un {@link PendingIntent} immuable à {@link WidgetActionReceiver}
 * (composant non exporté de l'app).
 */
public final class JarvisWidget extends AppWidgetProvider {
    private static final int REQUEST_SILENCE = 1;
    private static final int REQUEST_LISTEN = 2;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, views(context));
        }
    }

    private static RemoteViews views(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_jarvis);
        views.setOnClickPendingIntent(R.id.widget_silence, press(context, WidgetDecision.ACTION_SILENCE, REQUEST_SILENCE));
        views.setOnClickPendingIntent(R.id.widget_listen, press(context, WidgetDecision.ACTION_LISTEN, REQUEST_LISTEN));
        return views;
    }

    private static PendingIntent press(Context context, String action, int request) {
        Intent intent = new Intent(context, WidgetActionReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(context, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
