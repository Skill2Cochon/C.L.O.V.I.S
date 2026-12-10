package app.clovis.pocket;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Découverte locale Wi-Fi des appareils Google Cast (_googlecast._tcp.) sans cloud ni API payante.
 * Utilise NsdManager + MulticastLock (durée bornée 3,5 s), filtre en IPv4 RFC 1918 via CastRecords
 * et publie la liste au serveur Python local (/api/home/cast/report).
 */
final class CastDiscovery {
    private static final String TAG = "ClovisCast";
    private static final String SERVICE_TYPE = "_googlecast._tcp.";
    private static final long SCAN_WINDOW_MS = 3500L;
    private static final long AUTO_THROTTLE_MS = 5 * 60_000L;

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "clovis-cast-scan");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean SCANNING = new AtomicBoolean(false);
    private static volatile long lastAutoScanElapsed;

    private CastDiscovery() {
    }

    /** Scan opportuniste au retour sur Clovis (1 fois toutes les 5 min au plus). */
    static void maybeScan(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (lastAutoScanElapsed != 0L && now - lastAutoScanElapsed < AUTO_THROTTLE_MS) {
            return;
        }
        lastAutoScanElapsed = now;
        scanNow(context);
    }

    /** Scan immédiat demandé depuis Réglages → Connexions ou un appel de mise à jour. */
    static void scanNow(Context context) {
        final Context app = context.getApplicationContext();
        if (!SCANNING.compareAndSet(false, true)) {
            return;
        }
        try {
            IO.execute(() -> {
                try {
                    runScan(app);
                } finally {
                    SCANNING.set(false);
                }
            });
        } catch (RuntimeException e) {
            SCANNING.set(false);
            Log.w(TAG, "cast : scan refusé (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static void runScan(Context app) {
        String key = new PairingStore(app).key();
        if (key == null || key.isEmpty()) {
            return;
        }
        NsdManager nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) {
            return;
        }
        WifiManager wifi = (WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        final List<CastRecords.Device> found = Collections.synchronizedList(new ArrayList<>());
        NsdManager.DiscoveryListener listener = null;
        try {
            if (wifi != null) {
                try {
                    lock = wifi.createMulticastLock("clovis-cast");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                } catch (RuntimeException e) {
                    Log.w(TAG, "cast : verrou multicast indisponible (" + e.getClass().getSimpleName() + ")");
                }
            }
            CountDownLatch started = new CountDownLatch(1);
            listener = new NsdManager.DiscoveryListener() {
                @Override
                public void onDiscoveryStarted(String regType) {
                    started.countDown();
                }

                @Override
                public void onServiceFound(NsdServiceInfo info) {
                    if (info == null || found.size() >= CastRecords.MAX_DEVICES) {
                        return;
                    }
                    try {
                        nsd.resolveService(info, new NsdManager.ResolveListener() {
                            @Override
                            public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                            }

                            @Override
                            public void onServiceResolved(NsdServiceInfo resolved) {
                                CastRecords.Device dev = toDevice(resolved);
                                if (dev != null) {
                                    found.add(dev);
                                }
                            }
                        });
                    } catch (RuntimeException ignored) {
                    }
                }

                @Override
                public void onServiceLost(NsdServiceInfo info) {
                }

                @Override
                public void onDiscoveryStopped(String serviceType) {
                }

                @Override
                public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                    started.countDown();
                }

                @Override
                public void onStopDiscoveryFailed(String serviceType, int errorCode) {
                }
            };
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            started.await(800, TimeUnit.MILLISECONDS);
            Thread.sleep(SCAN_WINDOW_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            Log.w(TAG, "cast : découverte en échec (" + e.getClass().getSimpleName() + ")");
        } finally {
            if (listener != null) {
                try {
                    nsd.stopServiceDiscovery(listener);
                } catch (RuntimeException ignored) {
                }
            }
            if (lock != null) {
                try {
                    if (lock.isHeld()) {
                        lock.release();
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        report(key, found);
    }

    @SuppressWarnings("deprecation")
    private static CastRecords.Device toDevice(NsdServiceInfo info) {
        if (info == null) {
            return null;
        }
        InetAddress addr = info.getHost();
        if (!(addr instanceof Inet4Address)) {
            return null;
        }
        String host = addr.getHostAddress();
        int port = info.getPort();
        if (!CastRecords.isLanIpv4(host) || !CastRecords.validPort(port)) {
            return null;
        }
        Map<String, byte[]> attrs = info.getAttributes();
        String fn = txt(attrs, "fn");
        String md = txt(attrs, "md");
        String id = txt(attrs, "id");
        String name = fn.isEmpty() ? info.getServiceName() : fn;
        return new CastRecords.Device(name, md, host, port, id);
    }

    private static String txt(Map<String, byte[]> attrs, String key) {
        if (attrs == null) {
            return "";
        }
        byte[] raw = attrs.get(key);
        return raw == null ? "" : new String(raw, StandardCharsets.UTF_8);
    }

    private static void report(String key, List<CastRecords.Device> raw) {
        try {
            List<CastRecords.Device> clean = CastRecords.sanitize(raw);
            if (clean.isEmpty()) {
                return;
            }
            JSONObject body = new JSONObject(CastRecords.toJsonPayload(clean));
            ClovisHttp.postJson("/api/home/cast/report", key, body, 5000);
            Log.i(TAG, "cast : " + clean.size() + " appareil(s) transmis");
        } catch (Exception e) {
            Log.w(TAG, "cast : envoi impossible (" + e.getClass().getSimpleName() + ")");
        }
    }
}
