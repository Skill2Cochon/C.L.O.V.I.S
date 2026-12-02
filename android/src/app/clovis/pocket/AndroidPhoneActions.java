package app.clovis.pocket;

import android.Manifest;
import android.app.PendingIntent;
import android.app.WallpaperManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Gestes réels du sous-lot L2 (batterie, volume, lampe, presse-papiers, fond d'écran) et lectures du sous-lot L3
 * (contacts, journal d'appels, SMS, notifications actives), envoi de SMS du sous-lot L4. Aucune autre API. Lectures :
 * permission vérifiée avant la requête, curseur absent = erreur (jamais une liste vide trompeuse), aucun contenu
 * journalisé. SMS : une seule tentative, jamais de nouvel essai ; numéro et texte jamais journalisés.
 */
final class AndroidPhoneActions implements PhoneActions {
    private static final long MAIN_THREAD_WAIT_MS = 3000;
    private static final String TAG = "ClovisBridge";
    private static final String SMS_SENT_ACTION = "app.clovis.pocket.SMS_SENT.";
    private static final String EXTRA_PART = "part";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Context context;

    AndroidPhoneActions(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public Map<String, Object> battery() throws Failure {
        Intent sticky = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (sticky == null) {
            throw new Failure("internal", AppLocale.t(R.string.err_battery_unavailable));
        }
        return BridgeFormat.battery(
                sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
                sticky.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
                sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
                sticky.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN),
                sticky.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0));
    }

    @Override
    public Map<String, Object> setVolume(int streamType, int level) throws Failure {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) {
            throw new Failure("internal", AppLocale.t(R.string.err_volume_unavailable));
        }
        int max = audio.getStreamMaxVolume(streamType);
        int target = Math.max(0, Math.min(level, max));
        try {
            audio.setStreamVolume(streamType, target, 0);
        } catch (SecurityException e) {
            throw new Failure("dnd", null);   // Ne pas déranger refuse le changement
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("level", (long) audio.getStreamVolume(streamType));
        out.put("max", (long) max);
        return Collections.unmodifiableMap(out);
    }

    @Override
    public Map<String, Object> torch(boolean on) throws Failure {
        CameraManager cameras = context.getSystemService(CameraManager.class);
        if (cameras == null) {
            throw new Failure("not_found", AppLocale.t(R.string.err_no_flashlight));
        }
        try {
            String id = flashCamera(cameras);
            if (id == null) {
                throw new Failure("not_found", AppLocale.t(R.string.err_no_flashlight));
            }
            cameras.setTorchMode(id, on);
        } catch (CameraAccessException | IllegalArgumentException e) {
            throw new Failure("internal", AppLocale.t(R.string.err_flashlight_unavailable));
        }
        return Collections.singletonMap("on", (Object) on);
    }

    /** Caméra du dos avec flash d'abord, sinon n'importe quelle caméra avec flash, sinon null. */
    private static String flashCamera(CameraManager cameras) throws CameraAccessException {
        String any = null;
        for (String id : cameras.getCameraIdList()) {
            CameraCharacteristics info = cameras.getCameraCharacteristics(id);
            Boolean flash = info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            if (!Boolean.TRUE.equals(flash)) {
                continue;
            }
            Integer facing = info.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                return id;
            }
            if (any == null) {
                any = id;
            }
        }
        return any;
    }

    @Override
    public void setClipboard(String text) throws Failure {
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
                clipboard.setPrimaryClip(ClipData.newPlainText("Clovis", text));
            } catch (RuntimeException e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        try {
            if (!done.await(MAIN_THREAD_WAIT_MS, TimeUnit.MILLISECONDS)) {
                throw new Failure("timeout", null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure("timeout", null);
        }
        if (failure.get() != null) {
            throw new Failure("internal", AppLocale.t(R.string.err_clipboard));
        }
    }

    @Override
    public void setWallpaper(byte[] image, boolean lockscreen) throws Failure {
        if (context.checkSelfPermission(Manifest.permission.SET_WALLPAPER) != PackageManager.PERMISSION_GRANTED) {
            throw new Failure("permission", AppLocale.t(R.string.access_wallpaper));
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new Failure("bad_request", AppLocale.t(R.string.err_image_unreadable));
        }
        int which = lockscreen ? WallpaperManager.FLAG_LOCK : WallpaperManager.FLAG_SYSTEM;
        try {
            int id = WallpaperManager.getInstance(context).setStream(new ByteArrayInputStream(image), null, true,
                    which);
            if (id == 0) {
                throw new Failure("internal", AppLocale.t(R.string.err_wallpaper_refused));
            }
        } catch (IOException e) {
            throw new Failure("internal", AppLocale.t(R.string.err_wallpaper_refused));
        } catch (SecurityException e) {
            throw new Failure("permission", AppLocale.t(R.string.access_wallpaper));
        }
    }

    // ------------------------------------------------------------------ lectures (L3)

    /** Requêtes recopiées de Termux:API (ContactListAPI.listContacts, lignes 37-39 et 51). */
    private static final String[] PHONE_COLUMNS = {
        ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.CONTACT_ID};
    private static final String PHONE_SELECTION = ContactsContract.CommonDataKinds.Phone.CONTACT_ID
            + " IS NOT NULL AND " + ContactsContract.CommonDataKinds.Phone.NUMBER + " IS NOT NULL";
    private static final String[] CALL_COLUMNS = {
        CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE,
        CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_ID};
    private static final String[] LOOKUP_COLUMNS = {ContactsContract.PhoneLookup.DISPLAY_NAME};

    /**
     * Même lecture que termux-contact-list : numéros (sans tri), puis fiches Contacts triées par DISPLAY_NAME par le
     * fournisseur ; association pure dans {@link BridgeFormat#termuxContacts}. Projections identiques (null = toutes
     * les colonnes, comme Termux) pour que le fournisseur rende le même ordre.
     */
    @Override
    public List<PhoneRows.Contact> contacts() throws Failure {
        require(Manifest.permission.READ_CONTACTS, AppLocale.t(R.string.access_contacts));
        List<PhoneRows.PhoneNumber> numbers = new ArrayList<>();
        try (Cursor phones = query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, PHONE_COLUMNS, PHONE_SELECTION,
                null, AppLocale.t(R.string.access_contacts))) {
            int number = phones.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER);
            int contactId = phones.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID);
            while (phones.moveToNext()) {
                numbers.add(new PhoneRows.PhoneNumber(phones.getInt(contactId), phones.getString(number)));
            }
        }
        List<PhoneRows.Person> people = new ArrayList<>();
        try (Cursor cursor = query(ContactsContract.Contacts.CONTENT_URI, null, null,
                ContactsContract.Contacts.DISPLAY_NAME, AppLocale.t(R.string.access_contacts))) {
            int name = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME);
            int id = cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID);
            while (cursor.moveToNext()) {
                people.add(new PhoneRows.Person(cursor.getInt(id), cursor.getString(name)));
            }
        }
        return BridgeFormat.termuxContacts(numbers, people);
    }

    @Override
    public List<PhoneRows.Call> callLog(int limit) throws Failure {
        require(Manifest.permission.READ_CALL_LOG, AppLocale.t(R.string.access_call_log));
        List<PhoneRows.Call> out = new ArrayList<>();
        try (Cursor cursor = query(CallLog.Calls.CONTENT_URI, CALL_COLUMNS, null, CallLog.Calls.DATE + " DESC",
                AppLocale.t(R.string.access_call_log))) {
            while (out.size() < limit && cursor.moveToNext()) {
                out.add(new PhoneRows.Call(cursor.getString(0), cursor.getString(1), cursor.getInt(2),
                        cursor.getLong(3), cursor.getLong(4), cursor.getString(5)));
            }
        }
        return out;
    }

    /**
     * Même requête que termux-sms-list -t all (SmsInboxAPI.getAllSms et getSortOrder, lignes 300-304 et 385-398) :
     * Sms.CONTENT_URI, toutes les colonnes, tri « date DESC LIMIT n OFFSET 0 » passé au fournisseur ; lignes gardées
     * dans l'ordre du curseur (BridgeFormat.smsList les inverse sans départage).
     */
    @Override
    public List<PhoneRows.Sms> smsList(int limit) throws Failure {
        require(Manifest.permission.READ_SMS, "SMS");
        boolean book = granted(Manifest.permission.READ_CONTACTS);
        Map<String, String> names = new HashMap<>();
        List<PhoneRows.Sms> out = new ArrayList<>();
        String order = Telephony.Sms.DATE + " DESC LIMIT " + Math.max(0, limit) + " OFFSET 0";
        try (Cursor cursor = query(Telephony.Sms.CONTENT_URI, null, null, order, "SMS")) {
            int address = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS);
            int type = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE);
            int body = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY);
            int date = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE);
            int thread = cursor.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID);
            int read = cursor.getColumnIndex(Telephony.Sms.READ);
            int id = cursor.getColumnIndexOrThrow(Telephony.Sms._ID);
            while (out.size() < limit && cursor.moveToNext()) {
                String number = cursor.getString(address);
                String sender = book ? senderOf(number, names) : "";
                out.add(new PhoneRows.Sms(cursor.getInt(id), number, sender, cursor.getInt(type),
                        cursor.getString(body), cursor.getLong(date), cursor.getInt(thread),
                        read >= 0 && cursor.getInt(read) != 0));
            }
        }
        return out;
    }

    /**
     * Nom du carnet pour un numéro (PhoneLookup, comme termux-sms-list) ; "" si inconnu ou illisible. Cache par lecture.
     */
    private String senderOf(String address, Map<String, String> names) {
        if (address == null || address.trim().isEmpty()) {
            return "";
        }
        String known = names.get(address);
        if (known != null) {
            return known;
        }
        String name = "";
        android.net.Uri uri = android.net.Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                android.net.Uri.encode(address));
        try (Cursor cursor = context.getContentResolver().query(uri, LOOKUP_COLUMNS, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                name = PhoneRows.orEmpty(cursor.getString(0));
            }
        } catch (RuntimeException e) {
            name = "";      // carnet refusé ou numéro illisible : pas de nom, le SMS reste lu
        }
        names.put(address, name);
        return name;
    }

    @Override
    public List<PhoneRows.Notice> notifications() throws Failure {
        return MessageListener.snapshot();
    }

    private void require(String permission, String label) throws Failure {
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            throw new Failure("permission", label, PhoneAccessState.idOfPermission(permission));
        }
    }

    /** Curseur non nul ou Failure : refus d'Android (permission retirée entre-temps) ou fournisseur absent. */
    private Cursor query(android.net.Uri uri, String[] columns, String selection, String order, String label)
            throws Failure {
        ContentResolver resolver = context.getContentResolver();
        Cursor cursor;
        try {
            cursor = resolver.query(uri, columns, selection, null, order);
        } catch (SecurityException e) {
            throw new Failure("permission", label);
        }
        if (cursor == null) {
            throw new Failure("internal", AppLocale.t(R.string.err_read_failed, label));
        }
        return cursor;
    }

    // ------------------------------------------------------------------ envoi de SMS (L4)

    /**
     * sendMultipartTextMessage avec un accusé par partie : PendingIntent explicite (setPackage), FLAG_IMMUTABLE et
     * FLAG_ONE_SHOT, action propre à cet envoi (jeton aléatoire), récepteur RECEIVER_NOT_EXPORTED (Android 13+), retiré
     * à la fin. Un seul appel à SmsManager : aucune relance après une erreur ou un délai.
     */
    @Override
    public int sendSms(String number, List<String> parts) throws Failure {
        require(Manifest.permission.SEND_SMS, AppLocale.t(R.string.access_send_sms));
        SmsManager sms = smsManager();
        if (sms == null) {
            throw new Failure("internal", AppLocale.t(R.string.err_sms_unavailable));
        }
        String action = SMS_SENT_ACTION + Long.toHexString(RANDOM.nextLong()) + Long.toHexString(RANDOM.nextLong());
        SmsRules.Receipt receipt = new SmsRules.Receipt(parts.size());
        CountDownLatch done = new CountDownLatch(parts.size());
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ignored, Intent intent) {
                if (intent == null || !action.equals(intent.getAction())) {
                    return;
                }
                if (receipt.record(intent.getIntExtra(EXTRA_PART, -1), getResultCode())) {
                    done.countDown();
                }
            }
        };
        IntentFilter filter = new IntentFilter(action);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);     // action secrète et propre à l'envoi
        }
        try {
            ArrayList<PendingIntent> sent = new ArrayList<>();
            for (int i = 0; i < parts.size(); i++) {
                Intent intent = new Intent(action).setPackage(context.getPackageName()).putExtra(EXTRA_PART, i);
                sent.add(PendingIntent.getBroadcast(context, i, intent,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
            }
            try {
                sms.sendMultipartTextMessage(number, null, new ArrayList<>(parts), sent, null);
            } catch (SecurityException e) {
                throw new Failure("permission", AppLocale.t(R.string.access_send_sms), PhoneAccessState.SMS_SEND);
            } catch (IllegalArgumentException e) {
                throw new Failure("bad_request", AppLocale.t(R.string.err_sms_refused));
            }
            boolean all = awaitReceipt(done);
            return verdict(receipt, all, parts.size());
        } finally {
            try {
                context.unregisterReceiver(receiver);
            } catch (IllegalArgumentException e) {
                // déjà retiré : rien à faire
            }
        }
    }

    private static boolean awaitReceipt(CountDownLatch done) {
        try {
            return done.await(SmsRules.RECEIPT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Journal : nombres et classe de résultat seulement. */
    private static int verdict(SmsRules.Receipt receipt, boolean all, int parts) throws Failure {
        SmsRules.Outcome outcome = receipt.outcome();
        Log.i(TAG, "SMS : " + parts + " partie(s), accusé " + outcome + (all ? "" : " (délai)"));
        switch (outcome) {
            case SENT:
                return parts;
            case PARTIAL:
                throw new Failure("internal", SmsRules.PARTIAL_TEXT);
            case FAILED:
                throw new Failure("internal", SmsRules.failureText(receipt.firstError()));
            default:
                throw new Failure("timeout", SmsRules.TIMEOUT_TEXT);
        }
    }

    @SuppressWarnings("deprecation")
    private SmsManager smsManager() {
        if (Build.VERSION.SDK_INT >= 31) {
            return context.getSystemService(SmsManager.class);
        }
        return SmsManager.getDefault();
    }

    @Override
    public Map<String, Boolean> permissions() {
        Map<String, Boolean> out = new LinkedHashMap<>();
        out.put("SET_WALLPAPER", granted(Manifest.permission.SET_WALLPAPER));
        out.put("READ_CONTACTS", granted(Manifest.permission.READ_CONTACTS));
        out.put("READ_CALL_LOG", granted(Manifest.permission.READ_CALL_LOG));
        out.put("READ_SMS", granted(Manifest.permission.READ_SMS));
        out.put("SEND_SMS", granted(Manifest.permission.SEND_SMS));
        out.put("CALL_PHONE", granted(Manifest.permission.CALL_PHONE));
        return Collections.unmodifiableMap(out);
    }

    private boolean granted(String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public boolean accessibilityConnected() {
        return ClovisAccessibilityService.connected();     // L5 : activé par l'utilisateur, jamais par le code
    }

    @Override
    public boolean listenerConnected() {
        return MessageListener.connected();
    }
}
