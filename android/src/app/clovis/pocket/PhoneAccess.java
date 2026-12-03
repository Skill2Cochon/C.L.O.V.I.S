package app.clovis.pocket;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Partie Android des autorisations du téléphone (lot 3, L3 ; lot 4, A1 : les 12 accès) : lit l'état réel et,
 * seulement depuis une activité de l'app au premier plan (MainActivity à la demande de l'utilisateur, ou
 * AccessOpenActivity après un « oui » à la carte d'accord), ouvre la demande Android ou l'écran de réglage exact.
 * Rien n'est accordé à la place de l'utilisateur ; aucune demande depuis l'arrière-plan ; les paramètres restreints ne
 * sont pas contournés (refus définitif -> fiche de l'app). Toute page ouverte ouvre la fenêtre de garde des Réglages
 * ({@link ScreenRules#PROCESS_WINDOW}) : Clovis n'y fait aucun geste. Journal : identifiant et action, jamais de contenu.
 */
final class PhoneAccess {
    static final int REQUEST_CODE = 6;   // distinct de VoiceEnroller.REQ_MIC (5) et des REQ_* de MainActivity (1 à 4)
    private static final String TAG = "ClovisBridge";
    private static final String PREFS = "clovis_phone_access";
    private static final String ASKED = "asked_";
    /** Refus définitif constaté par une activité (relu par le pont, qui n'a pas d'activité). */
    private static final String BLOCKED = "blocked_";
    /** Page de l'accès aux notifications ou de l'accessibilité ouverte (paramètres restreints déduits). */
    private static final String VISITED = "visited_";
    /** Indice de Réglages pour surligner une ligne (non public, ignoré s'il n'est pas compris). */
    private static final String FRAGMENT_ARG_KEY = ":settings:fragment_args_key";
    private static final String SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args";

    /** Cache immuable des permissions déclarées dans AndroidManifest.xml (2.0 : exclut les permissions retirées pour le Play Store). */
    private static volatile Set<String> manifestPermissions;

    private PhoneAccess() {
    }

    private static Set<String> declaredPermissions(Context context) {
        Set<String> cached = manifestPermissions;
        if (cached != null) {
            return cached;
        }
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(
                    context.getPackageName(), PackageManager.GET_PERMISSIONS);
            Set<String> set = info != null && info.requestedPermissions != null
                    ? new HashSet<>(Arrays.asList(info.requestedPermissions))
                    : Collections.emptySet();
            manifestPermissions = Collections.unmodifiableSet(set);
            return manifestPermissions;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return Collections.emptySet();
        }
    }

    /** État des accès déclarés dans le manifeste. `activity` (ou null depuis le pont) sert seulement au refus définitif. */
    static List<PhoneAccessState.Item> items(Context context, Activity activity) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> declared = declaredPermissions(context);
        boolean listener = MessageListener.accessGranted(context);
        boolean a11y = PhoneAccessState.accessibilityGranted(ClovisAccessibilityService.connected());
        SharedPreferences.Editor edit = prefs.edit();
        List<PhoneAccessState.Item> out = new ArrayList<>();
        for (String id : PhoneAccessState.IDS) {
            switch (id) {
                case PhoneAccessState.NOTIFICATIONS:
                    out.add(new PhoneAccessState.Item(id, listener, false));
                    break;
                case PhoneAccessState.ACCESSIBILITY:
                    out.add(new PhoneAccessState.Item(id, a11y, false));
                    break;
                case PhoneAccessState.RESTRICTED: {
                    boolean suspected = PhoneAccessState.restrictedSuspected(
                            prefs.getBoolean(VISITED + PhoneAccessState.NOTIFICATIONS, false), listener,
                            prefs.getBoolean(VISITED + PhoneAccessState.ACCESSIBILITY, false), a11y);
                    out.add(new PhoneAccessState.Item(id, !suspected, suspected));
                    break;
                }
                case PhoneAccessState.ASSISTANT_ROLE:
                    out.add(new PhoneAccessState.Item(id, assistantRoleHeld(context), false));
                    break;
                case PhoneAccessState.BATTERY:
                    out.add(new PhoneAccessState.Item(id, batteryExempt(context), false));
                    break;
                case PhoneAccessState.POST_NOTIFICATIONS:
                    out.add(new PhoneAccessState.Item(id, notificationsAllowed(context),
                            runtimeBlocked(context, activity, prefs, edit, id)));
                    break;
                default: {
                    String perm = PhoneAccessState.permissionOf(id);
                    if (perm != null && !declared.isEmpty() && !declared.contains(perm)) {
                        break;   // 2.0 : permission absente du manifeste (ex. SMS / journal d'appels)
                    }
                    out.add(new PhoneAccessState.Item(id, granted(context, id),
                            runtimeBlocked(context, activity, prefs, edit, id)));
                }
            }
        }
        if (listener) {
            edit.remove(VISITED + PhoneAccessState.NOTIFICATIONS);
        }
        if (a11y) {
            edit.remove(VISITED + PhoneAccessState.ACCESSIBILITY);
        }
        edit.apply();
        return out;
    }

    static List<PhoneAccessState.Item> items(Activity activity) {
        return items(activity, activity);
    }

    private static boolean granted(Context context, String id) {
        String permission = PhoneAccessState.permissionOf(id);
        return permission != null && context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** Refus définitif : calculé avec une activité (et retenu), sinon relu (pont, sans activité). */
    private static boolean runtimeBlocked(Context context, Activity activity, SharedPreferences prefs,
                                          SharedPreferences.Editor edit, String id) {
        if (granted(context, id)) {
            edit.remove(BLOCKED + id);
            return false;
        }
        if (activity == null) {
            return prefs.getBoolean(BLOCKED + id, false);
        }
        String permission = PhoneAccessState.permissionOf(id);
        boolean blocked = PhoneAccessState.runtimeBlocked(false, prefs.getBoolean(ASKED + id, false),
                permission != null && activity.shouldShowRequestPermissionRationale(permission));
        edit.putBoolean(BLOCKED + id, blocked);
        return blocked;
    }

    /** Notifications de l'app : permission (Android 13+) ET notifications non coupées dans les réglages de l'app. */
    static boolean notificationsAllowed(Context context) {
        boolean permission = Build.VERSION.SDK_INT < 33
                || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        return permission && manager != null && manager.areNotificationsEnabled();
    }

    private static boolean assistantRoleHeld(Context context) {
        try {
            RoleManager roles = context.getSystemService(RoleManager.class);
            return roles != null && roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)
                    && roles.isRoleHeld(RoleManager.ROLE_ASSISTANT);
        } catch (RuntimeException e) {
            Log.w(TAG, "autorisations : rôle d'assistant illisible (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }

    private static boolean batteryExempt(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        return power != null && power.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    static String json(Activity activity) {
        try {
            return PhoneAccessState.toJson(items(activity));
        } catch (RuntimeException e) {
            Log.w(TAG, "autorisations : état illisible (" + e.getClass().getSimpleName() + ")");
            return "{\"items\":[]}";
        }
    }

    /** Fil principal. Faux si rien n'a été ouvert (inconnu, arrière-plan, déjà accordé, écran introuvable). */
    static boolean request(Activity activity, String id, boolean foreground) {
        return perform(activity, id, foreground) != null;
    }

    /**
     * Fil principal. Action réellement faite (ASK = dialogue d'Android affiché, réponse dans
     * onRequestPermissionsResult), ou null si rien n'a été ouvert.
     */
    static PhoneAccessState.Action perform(Activity activity, String id, boolean foreground) {
        PhoneAccessState.Item item = null;
        for (PhoneAccessState.Item candidate : items(activity)) {
            if (candidate.id.equals(id)) {
                item = candidate;
            }
        }
        if (item == null) {
            return null;   // 2.0 : accès inconnu ou absent du manifeste
        }
        PhoneAccessState.Action action = PhoneAccessState.action(id, item.granted,
                item.blocked, foreground);
        Log.i(TAG, "autorisations : demande " + (PhoneAccessState.known(id) ? id : "inconnue") + " -> " + action);
        boolean done;
        switch (action) {
            case ASK:
                done = ask(activity, id);
                break;
            case OPEN_LISTENER_SETTINGS:
                visited(activity, PhoneAccessState.NOTIFICATIONS);
                done = openListenerSettings(activity);
                break;
            case OPEN_ACCESSIBILITY_SETTINGS:
                visited(activity, PhoneAccessState.ACCESSIBILITY);
                done = openAccessibilitySettings(activity);
                break;
            case OPEN_APP_DETAILS:
                done = open(activity, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", activity.getPackageName(), null)));
                break;
            case OPEN_ROLE_SETTINGS:
                done = open(activity, new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                        || open(activity, new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS));
                break;
            case OPEN_BATTERY_SETTINGS:
                done = openBattery(activity);
                break;
            default:
                return null;
        }
        if (!done) {
            return null;
        }
        ScreenRules.PROCESS_WINDOW.opened();       // page ou dialogue d'Android : Clovis n'y fait aucun geste
        return action;
    }

    /**
     * Demande d'exécution. Notifications de l'app avant Android 13, ou permission déjà là mais notifications coupées :
     * pas de dialogue possible, la page des notifications de l'app s'ouvre (l'utilisateur rallume lui-même).
     */
    private static boolean ask(Activity activity, String id) {
        if (PhoneAccessState.POST_NOTIFICATIONS.equals(id) && (Build.VERSION.SDK_INT < 33
                || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED)) {
            return open(activity, new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
        }
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ASKED + id, true).apply();
        activity.requestPermissions(new String[] {PhoneAccessState.permissionOf(id)}, REQUEST_CODE);
        return true;
    }

    private static void visited(Context context, String id) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(VISITED + id, true).apply();
    }

    /** Boîte Android « Autoriser / Refuser » (permission de manifeste REQUEST_IGNORE_BATTERY_OPTIMIZATIONS). */
    private static boolean openBattery(Activity activity) {
        Intent ask = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", activity.getPackageName(), null));
        return open(activity, ask) || open(activity, new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
    }

    /** Écran de détail de l'accès aux notifications pour Clovis ; repli : liste des accès aux notifications. */
    private static boolean openListenerSettings(Activity activity) {
        Intent detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        new ComponentName(activity, MessageListener.class).flattenToString());
        return open(activity, detail) || open(activity, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    /**
     * 2.0 (Google Play Prominent Disclosure) : affiche une divulgation visible expliquant exactement l'usage du service
     * d'accessibilité avant d'ouvrir Réglages > Accessibilité. L'utilisateur choisit explicitement Continuer ou Refuser.
     */
    private static boolean openAccessibilitySettings(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        Runnable done = () -> {
            if (activity instanceof AccessOpenActivity && !activity.isFinishing()) {
                activity.finish();
            }
        };
        try {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.a11y_disclosure_title)
                    .setMessage(R.string.a11y_description)
                    .setPositiveButton(R.string.a11y_disclosure_continue, (dialog, which) -> {
                        launchAccessibilitySettings(activity);
                        done.run();
                    })
                    .setNegativeButton(R.string.a11y_disclosure_decline, (dialog, which) -> done.run())
                    .setOnCancelListener(dialog -> done.run())
                    .show();
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "autorisations : dialogue accessibilité non ouvert (" + e.getClass().getSimpleName() + ")");
            done.run();
            return false;
        }
    }

    private static boolean launchAccessibilitySettings(Activity activity) {
        String component = new ComponentName(activity, ClovisAccessibilityService.class).flattenToString();
        Bundle args = new Bundle();
        args.putString(FRAGMENT_ARG_KEY, component);
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(FRAGMENT_ARG_KEY, component)
                .putExtra(SHOW_FRAGMENT_ARGS, args);
        return open(activity, intent) || open(activity, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    private static boolean open(Activity activity, Intent intent) {
        try {
            activity.startActivity(intent);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "autorisations : écran non ouvert (" + e.getClass().getSimpleName() + ")");
            return false;
        }
    }
}
