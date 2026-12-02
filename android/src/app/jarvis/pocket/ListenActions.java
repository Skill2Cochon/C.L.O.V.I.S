package app.jarvis.pocket;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.AlarmClock;
import android.util.Log;
import android.widget.Toast;

/**
 * Lance l'action d'une proposition ACCEPTÉE (1.36, lot 3b) : minuteur ou alarme PRÉREMPLIS (l'utilisateur valide dans
 * l'appli Horloge), brouillon de mail. Jamais d'envoi, d'appel ni de paiement. Mail : {@code mailto:} NU (sans paramètre)
 * avec {@code EXTRA_SUBJECT} et {@code EXTRA_TEXT} ; jamais de texte concaténé dans l'URI (aucun destinataire ne peut
 * s'y glisser). L'action a déjà été validée par {@link ListenAction#parse}. Rend la cause d'échec (phrase fixe) ou
 * {@code null}. Minuteur et alarme demandent la permission normale {@code SET_ALARM}, au manifeste depuis la 1.38 ;
 * si Android refuse malgré tout, la cause le dit.
 *
 * <p>1.46 : la durée du minuteur est {@link ListenAction#seconds} (le reste à courir rendu par le serveur), et non
 * plus {@code minutes x 60}. L'Horloge s'ouvre toujours ({@code EXTRA_SKIP_UI} faux). Le contenu de l'intent est décidé par
 * {@link Plan} (pur, testé sur PC) ; chaque lancement écrit l'étape LANCE de {@link ListenTrace} (type et issue, jamais
 * l'étiquette).
 *
 * <p>Relecture de la 1.46 : le reste rendu par le serveur vaut à l'accord. Un minuteur lancé plus tard (bouton de la
 * page) part avec ce qui reste À CE MOMENT ({@link ListenAction#due}) ; s'il ne reste rien, rien ne part : la phrase
 * {@link Texts#LATE} est montrée à l'écran et l'étape LANCE dit {@code trop_tard}. Cette classe ne dépend que d'Android et de
 * classes pures (son banc PC la compile sans le reste de l'app).
 */
final class ListenActions {
    /**
     * Les trois phrases fixes, dans une classe à part : lire l'une d'elles ne charge pas ListenActions (donc pas Android),
     * ce que le banc PC de l'écoute exige (il tourne sans android.jar).
     */
    static final class Texts {
        static final String NO_ALARM_PERMISSION = UiText.t("listen_no_alarm_permission", "Android refuse de préparer l'alarme : l'autorisation d'alarme manque à Jarvis.");
        static final String NO_APP = UiText.t("listen_no_app", "Aucune application ne peut prendre cette action.");
        /** Minuteur lancé après la fin du délai annoncé : la même phrase fixe que le serveur. */
        static final String LATE = UiText.t("listen_late", "Délai déjà passé.");

        private Texts() {
        }
    }

    private static final String TAG = "JarvisListen";

    /** {@code CalendarContract.Events.CONTENT_URI} : l'intent d'insertion n'exige aucune permission. */
    static final String CALENDAR_EVENTS_URI = "content://com.android.calendar/events";

    private ListenActions() {
    }

    /**
     * 1.48 (L5) : annule un minuteur ({@code timer} vrai) ou une alarme lancés d'office, par l'action Android
     * {@code ACTION_DISMISS_TIMER} / {@code ACTION_DISMISS_ALARM}. Vrai si l'intent est parti.
     */
    static boolean dismiss(Context context, boolean timer) {
        Intent intent = new Intent(timer ? AlarmClock.ACTION_DISMISS_TIMER : AlarmClock.ACTION_DISMISS_ALARM)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!timer) {
            intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT);
        }
        try {
            context.startActivity(intent);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "annulation : échec (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** Ce que l'intent portera : pur (aucune classe Android chargée), {@link #intentFor} ne fait que le recopier. */
    static final class Plan {
        /** L'utilisateur valide dans l'Horloge : jamais de minuteur ni d'alarme posés sans son écran. */
        static final boolean SKIP_UI = false;
        final String intentAction;
        final String data;
        final int lengthSeconds;
        final int hour;
        final int minute;
        final String message;
        final String subject;
        final String body;
        final boolean skipUi;
        final ListenTrace.Action type;

        private Plan(String intentAction, String data, int lengthSeconds, int hour, int minute, String message,
                String subject, String body, ListenTrace.Action type) {
            this.intentAction = intentAction;
            this.data = data;
            this.lengthSeconds = lengthSeconds;
            this.hour = hour;
            this.minute = minute;
            this.message = message;
            this.subject = subject;
            this.body = body;
            this.skipUi = SKIP_UI;
            this.type = type;
        }

        static Plan of(ListenAction a) {
            switch (a.kind) {
                case TIMER:
                    return new Plan(AlarmClock.ACTION_SET_TIMER, "", a.seconds, 0, 0, a.label, "", "", a.traceType());
                case ALARM:
                    return new Plan(AlarmClock.ACTION_SET_ALARM, "", 0, a.hour, a.minute, a.label, "", "",
                            a.traceType());
                case CALENDAR:
                    return new Plan(Intent.ACTION_INSERT, CALENDAR_EVENTS_URI, 0, 0, 0, a.label, "", "", a.traceType());
                default:
                    return new Plan(Intent.ACTION_SENDTO, "mailto:", 0, 0, 0, "", a.subject, a.body, a.traceType());
            }
        }

        /** Issue fermée d'un lancement, d'après la cause rendue par {@link ListenActions#run} ({@code null} = parti). */
        static ListenTrace.Launch launchOf(String cause) {
            if (cause == null) {
                return ListenTrace.Launch.PARTI;
            }
            if (Texts.LATE.equals(cause)) {
                return ListenTrace.Launch.TROP_TARD;
            }
            return Texts.NO_ALARM_PERMISSION.equals(cause) ? ListenTrace.Launch.REFUSE : ListenTrace.Launch.SANS_APPLI;
        }

        /** Étape LANCE : le type et l'issue. L'étiquette, l'objet et le corps n'y entrent pas. */
        static void traceLaunch(ListenTrace trace, ListenAction a, String cause) {
            trace.lance(of(a).type, launchOf(cause));
        }
    }

    static Intent intentFor(ListenAction a) {
        Plan p = Plan.of(a);
        switch (a.kind) {
            case TIMER:
                return new Intent(p.intentAction).putExtra(AlarmClock.EXTRA_LENGTH, p.lengthSeconds)
                        .putExtra(AlarmClock.EXTRA_MESSAGE, p.message).putExtra(AlarmClock.EXTRA_SKIP_UI, p.skipUi);
            case ALARM:
                return new Intent(p.intentAction).putExtra(AlarmClock.EXTRA_HOUR, p.hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, p.minute).putExtra(AlarmClock.EXTRA_MESSAGE, p.message)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, p.skipUi);
            case CALENDAR:
                // Sans permission : l'agenda s'ouvre, l'utilisateur enregistre (CalendarContract.Events, constantes en dur).
                return new Intent(p.intentAction, Uri.parse(p.data)).putExtra("title", p.message)
                        .putExtra("beginTime", a.beginMs).putExtra("endTime", a.endMs);
            default:
                return new Intent(p.intentAction, Uri.parse(p.data)).putExtra(Intent.EXTRA_SUBJECT, p.subject)
                        .putExtra(Intent.EXTRA_TEXT, p.body);
        }
    }

    static String run(Context context, ListenAction action) {
        ListenAction due = action.due(SystemClock.elapsedRealtime());
        String cause = due == null ? Texts.LATE : start(context, due);
        Plan.traceLaunch(ListenTrace.shared(), action, cause);
        if (due == null) {
            sayLate(context);
        }
        return cause;
    }

    /** Dit en clair pourquoi rien n'est parti, à la place d'un minuteur qui sonnerait tard. Phrase fixe. */
    private static void sayLate(Context context) {
        try {
            Toast.makeText(context, Texts.LATE, Toast.LENGTH_LONG).show();
        } catch (RuntimeException e) {
            Log.w(TAG, "action : avis non montré (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static String start(Context context, ListenAction action) {
        Intent intent = intentFor(action);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        try {
            context.startActivity(intent);
            return null;
        } catch (SecurityException e) {
            Log.w(TAG, "action : autorisation refusée");
            return Texts.NO_ALARM_PERMISSION;
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "action : aucune appli");
            return Texts.NO_APP;
        } catch (RuntimeException e) {
            Log.w(TAG, "action : échec (" + e.getClass().getSimpleName() + ")");
            return Texts.NO_APP;
        }
    }
}
