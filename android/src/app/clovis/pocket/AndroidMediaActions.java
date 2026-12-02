package app.clovis.pocket;

import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * Télécommande média (MediaSessionManager + l'accès aux notifications de Clovis, aucune permission en plus), recherche
 * musicale, niveaux de volume, minuteur / alarme et guidage Maps (1.52). Tout lancement d'activité depuis
 * l'arrière-plan passe par le service d'accessibilité lié ({@link ClovisAccessibilityService#current()} puis
 * {@code onWorker(() -> launch(intent))}, attente {@link ScreenRules#NODE_WAIT_MS}) : nul -> 503 `a11y_off`, aucun
 * lancement tenté. Le rôle d'assistant n'exempte pas Clovis du blocage des lancements. Un blocage d'Android est
 * silencieux : À MESURER sur le téléphone d'essai (notes internes § 14).
 *
 * <p>Journal (étiquette ClovisBridge) : classes, nombres et codes de résultat seulement, jamais un titre, un artiste,
 * une recherche, un lieu ni l'étiquette d'un minuteur.
 */
final class AndroidMediaActions implements MediaActions {
    private static final String TAG = "ClovisBridge";
    private static final String BLOCKED_TEXT = AppLocale.t(R.string.err_app_protected);
    private static final String NO_MUSIC_APP = AppLocale.t(R.string.err_no_music_app);

    private final Context context;

    AndroidMediaActions(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public boolean locked() {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return keyguard == null || keyguard.isKeyguardLocked();     // état inconnu : traité comme verrouillé
    }

    // ------------------------------------------------------------------ télécommande

    private List<MediaController> sessions() throws PhoneActions.Failure {
        MediaSessionManager manager = context.getSystemService(MediaSessionManager.class);
        if (manager == null) {
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_media_sessions_unavailable));
        }
        try {
            List<MediaController> list = manager.getActiveSessions(new ComponentName(context, MessageListener.class));
            return list == null ? Collections.<MediaController>emptyList() : list;
        } catch (SecurityException e) {
            throw new PhoneActions.Failure("listener_off", null);
        } catch (RuntimeException e) {
            Log.w(TAG, "média : lecture des sessions impossible (" + e.getClass().getSimpleName() + ")");
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_media_sessions_unreadable));
        }
    }

    private static int stateOf(MediaController controller) {
        PlaybackState state = controller.getPlaybackState();
        return state == null ? PlaybackState.STATE_NONE : state.getState();
    }

    private static long actionsOf(MediaController controller) {
        PlaybackState state = controller.getPlaybackState();
        return state == null ? 0L : state.getActions();
    }

    private static List<MediaRules.Candidate> candidates(List<MediaController> controllers) {
        List<MediaRules.Candidate> out = new ArrayList<>();
        for (MediaController controller : controllers) {
            out.add(new MediaRules.Candidate(controller.getPackageName(), stateOf(controller)));
        }
        return out;
    }

    @Override
    public Map<String, Object> state() throws PhoneActions.Failure {
        List<MediaController> controllers = sessions();
        int index = MediaRules.pick(candidates(controllers), MediaRules.DEFAULT_PACKAGE);
        Map<String, Object> out = new LinkedHashMap<>();
        if (index < 0) {
            Log.i(TAG, "média : sessions 0, choisie aucune état none");
            out.put("active", Boolean.FALSE);
            out.put("state", MediaRules.NONE);
            out.put("package", "");
            out.put("app", "");
            out.put("title", "");
            out.put("artist", "");
            out.put("position_s", 0L);
            out.put("duration_s", 0L);
            return out;
        }
        MediaController chosen = controllers.get(index);
        String packageName = chosen.getPackageName() == null ? "" : chosen.getPackageName();
        PlaybackState playback = chosen.getPlaybackState();
        String stateName = MediaRules.stateName(stateOf(chosen));
        MediaMetadata metadata = chosen.getMetadata();
        long positionMs = -1;
        if (playback != null) {
            positionMs = MediaRules.extrapolate(playback.getPosition(), playback.getLastPositionUpdateTime(),
                    SystemClock.elapsedRealtime(), playback.getPlaybackSpeed(), MediaRules.PLAYING.equals(stateName));
        }
        Log.i(TAG, "média : sessions " + controllers.size() + ", choisie " + MediaRules.appClass(packageName)
                + " état " + stateName);
        out.put("active", Boolean.TRUE);
        out.put("state", stateName);
        out.put("package", packageName);
        out.put("app", appLabel(packageName));
        out.put("title", text(metadata, MediaMetadata.METADATA_KEY_TITLE));
        out.put("artist", text(metadata, MediaMetadata.METADATA_KEY_ARTIST));
        out.put("position_s", MediaRules.seconds(positionMs));
        out.put("duration_s", MediaRules.seconds(metadata == null ? -1 : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)));
        return out;
    }

    private static String text(MediaMetadata metadata, String key) {
        String value = metadata == null ? null : metadata.getString(key);
        return value == null ? "" : value;
    }

    private String appLabel(String packageName) {
        try {
            PackageManager pm = context.getPackageManager();
            CharSequence label = pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0));
            return label == null ? "" : label.toString();
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return "";
        }
    }

    @Override
    public Map<String, Object> control(String action) throws PhoneActions.Failure {
        String result = "ok";
        try {
            List<MediaController> controllers = sessions();
            int index = MediaRules.pick(candidates(controllers), MediaRules.DEFAULT_PACKAGE);
            if (index < 0) {
                throw new PhoneActions.Failure("no_media", AppLocale.t(R.string.err_nothing_playing));
            }
            MediaController chosen = controllers.get(index);
            String before = MediaRules.stateName(stateOf(chosen));
            if (MediaRules.refusesOnStopped(action, before)) {
                throw new PhoneActions.Failure("no_media", AppLocale.t(R.string.err_nothing_playing));
            }
            try {
                MediaController.TransportControls controls = chosen.getTransportControls();
                switch (action) {
                    case "play":
                        controls.play();
                        break;
                    case "pause":
                        controls.pause();
                        break;
                    case "toggle":
                        if (MediaRules.toggleMeansPause(before)) {
                            controls.pause();
                        } else {
                            controls.play();
                        }
                        break;
                    case "next":
                        controls.skipToNext();
                        break;
                    default:
                        controls.skipToPrevious();
                        break;
                }
            } catch (SecurityException e) {
                throw new PhoneActions.Failure("listener_off", null);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("state", MediaRules.stateAfter(action, before));
            out.put("package", chosen.getPackageName() == null ? "" : chosen.getPackageName());
            return out;
        } catch (PhoneActions.Failure failure) {
            result = failure.code;
            throw failure;
        } finally {
            Log.i(TAG, "média : action " + action + ", résultat " + result);
        }
    }

    /**
     * 1.61 (D3) : « reprends » sans session active. Touche Lecture (DOWN puis UP) envoyée au système, qui la donne à la
     * dernière app de musique ; aucune permission. Jamais pause, suivant ni précédent (la route n'accepte que « play »).
     * Rien ne prouve que la musique reparte : la réponse ne l'affirme pas.
     */
    @Override
    public Map<String, Object> mediaKey() throws PhoneActions.Failure {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) {
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_media_key_unavailable));
        }
        try {
            long now = SystemClock.uptimeMillis();
            audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0));
            audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0));
        } catch (RuntimeException e) {
            Log.w(TAG, "média : touche lecture refusée (" + e.getClass().getSimpleName() + ")");
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_media_key_refused));
        }
        Log.i(TAG, "média : touche lecture envoyée");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("via", "key");
        return out;
    }

    // ------------------------------------------------------------------ recherche musicale

    @Override
    public Map<String, Object> search(String query, String packageName) throws PhoneActions.Failure {
        String via = "";
        String result = "ok";
        try {
            String target = MediaRules.targetPackage(packageName);
            if (BridgeFormat.isBlocked(target)) {
                throw new PhoneActions.Failure("blocked", BLOCKED_TEXT);
            }
            // Voie 1 : la session du paquet visé, sans aucun écran (permise verrouillé).
            List<MediaController> controllers = sessions();
            int index = MediaRules.firstOf(candidates(controllers), target);
            if (index >= 0 && MediaRules.useSessionSearch(actionsOf(controllers.get(index)), locked())) {
                via = "session";
                playFromSearch(controllers.get(index), query);
                return searchResult("session", target, null);
            }
            if (index >= 0) {
                Log.i(TAG, "média : voie session écartée (action de recherche absente)");
            }
            // Voie 2 : l'intention de recherche visant le paquet. Voie 3 : la même sans paquet (app média par défaut).
            Intent withPackage = searchIntent(query).setPackage(target);
            ResolveInfo resolved = resolve(withPackage);
            String launched = target;
            via = "intent";
            Intent intent = withPackage;
            if (resolved == null) {
                intent = searchIntent(query);
                resolved = resolve(intent);
                if (resolved == null) {
                    via = "default";
                    throw new PhoneActions.Failure("no_app", NO_MUSIC_APP);
                }
                via = "default";
                launched = resolved.activityInfo == null ? "" : resolved.activityInfo.packageName;
            }
            if (BridgeFormat.isBlocked(launched)) {
                throw new PhoneActions.Failure("blocked", BLOCKED_TEXT);
            }
            if (locked()) {
                throw new PhoneActions.Failure("locked", null);
            }
            long launchedAt = SystemClock.elapsedRealtime();
            launch(intent, "internal");
            return searchResult(via, launched, confirmWindow(launched, launchedAt));
        } catch (PhoneActions.Failure failure) {
            result = failure.code;
            throw failure;
        } finally {
            Log.i(TAG, "média : recherche voie " + (via.isEmpty() ? "aucune" : via) + ", "
                    + query.codePointCount(0, query.length()) + " car., résultat " + result);
        }
    }

    private static void playFromSearch(MediaController controller, String query) throws PhoneActions.Failure {
        Bundle extras = new Bundle();
        extras.putString(MediaIntents.EXTRA_MEDIA_FOCUS, MediaIntents.FOCUS_ANY);
        try {
            controller.getTransportControls().playFromSearch(query, extras);
        } catch (SecurityException e) {
            throw new PhoneActions.Failure("listener_off", null);
        }
    }

    private static Intent searchIntent(String query) {
        return new Intent(MediaIntents.ACTION_PLAY_FROM_SEARCH)
                .putExtra(MediaIntents.EXTRA_QUERY, query)
                .putExtra(MediaIntents.EXTRA_MEDIA_FOCUS, MediaIntents.FOCUS_ANY);
    }

    private ResolveInfo resolve(Intent intent) throws PhoneActions.Failure {
        try {
            return context.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        } catch (RuntimeException e) {
            Log.w(TAG, "média : résolution impossible (" + e.getClass().getSimpleName() + ")");
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_app_resolve));
        }
    }

    /** {@code confirmed} nul = voie session (rien ne s'ouvre, pas de champ). */
    private static Map<String, Object> searchResult(String via, String packageName, String confirmed) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("via", via);
        out.put("package", packageName == null ? "" : packageName);
        if (confirmed != null) {
            out.put("confirmed", confirmed);
        }
        return out;
    }

    // ------------------------------------------------------------------ volume (lecture)

    @Override
    public Map<String, Object> volumeLevels() throws PhoneActions.Failure {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) {
            throw new PhoneActions.Failure("internal", AppLocale.t(R.string.err_volume_read));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("music", level(audio, AudioManager.STREAM_MUSIC));
        out.put("ring", level(audio, AudioManager.STREAM_RING));
        out.put("alarm", level(audio, AudioManager.STREAM_ALARM));
        return out;
    }

    private static Map<String, Object> level(AudioManager audio, int stream) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("level", (long) audio.getStreamVolume(stream));
        out.put("max", (long) audio.getStreamMaxVolume(stream));
        return out;
    }

    // ------------------------------------------------------------------ minuteur et alarme

    @Override
    public Map<String, Object> clock(ClockPlans.Plan plan) throws PhoneActions.Failure {
        String result = "ok";
        String confirmed = LaunchProof.UNKNOWN;
        try {
            Intent intent = new Intent(plan.intentAction);
            if (plan.isTimer()) {
                intent.putExtra(ClockPlans.EXTRA_LENGTH, plan.lengthSeconds);
            } else {
                intent.putExtra(ClockPlans.EXTRA_HOUR, plan.hour);
                intent.putExtra(ClockPlans.EXTRA_MINUTES, plan.minute);
            }
            if (!plan.message.isEmpty()) {
                intent.putExtra(ClockPlans.EXTRA_MESSAGE, plan.message);
            }
            intent.putExtra(ClockPlans.EXTRA_SKIP_UI, plan.skipUi);
            // Pas de resolveActivity : l'Horloge est visible par <queries> MAIN / LAUNCHER, mais une Horloge absente se
            // dit mieux par ActivityNotFoundException (404 no_app) que par une résolution refusée à tort.
            launch(intent, "permission");
            // 1.61 (D1) : minuteur jamais confirmable ; alarme confirmée seulement sans écran de l'Horloge (skip_ui).
            confirmed = plan.isTimer() || !plan.skipUi ? LaunchProof.timer() : confirmAlarm(plan);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("kind", plan.kind);
            out.put("confirmed", confirmed);
            return out;
        } catch (PhoneActions.Failure failure) {
            result = failure.code;
            throw failure;
        } finally {
            Log.i(TAG, ClockPlans.traceLine(plan, result, confirmed));
        }
    }

    // ------------------------------------------------------------------ guidage

    @Override
    public Map<String, Object> maps(String query, String mode) throws PhoneActions.Failure {
        String via = "maps";
        String result = "ok";
        String confirmed = LaunchProof.UNKNOWN;
        try {
            Intent navigation = new Intent(Intent.ACTION_VIEW, Uri.parse(MediaIntents.navigationUri(query, mode)))
                    .setPackage(MediaRules.MAPS_PACKAGE);
            Intent intent = navigation;
            ResolveInfo resolved = resolve(navigation);
            if (resolved == null) {
                via = "geo";
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse(MediaIntents.geoUri(query)));
                resolved = resolve(intent);
                if (resolved == null) {
                    throw new PhoneActions.Failure("no_app", null);
                }
            }
            String launched = resolved.activityInfo == null ? "" : resolved.activityInfo.packageName;
            if (BridgeFormat.isBlocked(launched)) {
                throw new PhoneActions.Failure("blocked", BLOCKED_TEXT);
            }
            if (locked()) {
                throw new PhoneActions.Failure("locked", null);
            }
            long launchedAt = SystemClock.elapsedRealtime();
            launch(intent, "internal");
            confirmed = confirmWindow(launched, launchedAt);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("via", via);
            out.put("confirmed", confirmed);
            return out;
        } catch (PhoneActions.Failure failure) {
            result = failure.code;
            throw failure;
        } finally {
            Log.i(TAG, "carte : guidage, voie " + via + ", résultat " + result + ", confirmé " + confirmed);
        }
    }

    // ------------------------------------------------------------------ preuves de lancement (1.61, D1)

    /**
     * Relit la prochaine alarme du téléphone toutes les {@link LaunchProof#POLL_MS} pendant {@link LaunchProof#MAX_WAIT_MS}
     * au plus ({@code AlarmManager.getNextAlarmClock}, aucune permission) ; s'arrête au premier « oui ». Le décalage
     * horaire est celui du téléphone à l'heure de déclenchement. Jamais « non » : seulement « oui » ou « inconnu ».
     */
    private String confirmAlarm(ClockPlans.Plan plan) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        if (alarms == null) {
            return LaunchProof.UNKNOWN;
        }
        long deadline = SystemClock.elapsedRealtime() + LaunchProof.MAX_WAIT_MS;
        while (true) {
            try {
                AlarmManager.AlarmClockInfo next = alarms.getNextAlarmClock();
                long trigger = next == null ? 0L : next.getTriggerTime();
                int offsetMin = TimeZone.getDefault().getOffset(trigger) / 60_000;
                if (LaunchProof.YES.equals(LaunchProof.alarm(trigger, offsetMin, plan.hour, plan.minute))) {
                    return LaunchProof.YES;
                }
            } catch (RuntimeException e) {
                return LaunchProof.UNKNOWN;
            }
            if (SystemClock.elapsedRealtime() >= deadline || !pause(LaunchProof.POLL_MS)) {
                return LaunchProof.UNKNOWN;
            }
        }
    }

    /** Attend 2 s au plus que la fenêtre du paquet visé soit vue par l'accessibilité APRÈS le lancement. */
    private static String confirmWindow(String packageName, long launchedAtMs) {
        long deadline = SystemClock.elapsedRealtime() + LaunchProof.MAX_WAIT_MS;
        while (true) {
            ClovisAccessibilityService service = ClovisAccessibilityService.current();
            if (service != null) {
                ClovisAccessibilityService.WindowSeen seen = service.windowSeen();
                if (LaunchProof.YES.equals(LaunchProof.window(seen.packageName, seen.atMs, packageName, launchedAtMs))) {
                    return LaunchProof.YES;
                }
            }
            if (SystemClock.elapsedRealtime() >= deadline || !pause(LaunchProof.POLL_MS)) {
                return LaunchProof.UNKNOWN;
            }
        }
    }

    private static boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ------------------------------------------------------------------ lancement

    /**
     * Lancement depuis le service d'accessibilité lié, sur son fil (exemption de la liste officielle des lancements
     * d'activité depuis l'arrière-plan). Service nul -> 503 `a11y_off` sans rien tenter. Activité introuvable -> 404
     * `no_app` ; SecurityException -> `securityCode` (`permission` pour l'alarme, sans champ `need`).
     */
    private static void launch(Intent intent, String securityCode) throws PhoneActions.Failure {
        ClovisAccessibilityService service = ClovisAccessibilityService.current();
        if (service == null) {
            throw new PhoneActions.Failure("a11y_off", null);
        }
        service.onWorker(() -> {
            try {
                return service.launch(intent);
            } catch (ActivityNotFoundException e) {
                throw new PhoneActions.Failure("no_app", null);
            } catch (SecurityException e) {
                throw new PhoneActions.Failure(securityCode,
                        "permission".equals(securityCode) ? "Alarme" : AppLocale.t(R.string.err_launch_refused));
            }
        }, ScreenRules.NODE_WAIT_MS);
    }
}
