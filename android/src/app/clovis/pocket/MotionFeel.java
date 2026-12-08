package app.clovis.pocket;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import java.util.Locale;

/**
 * Ressenti physique de la mascotte C.L.O.V.I.S. (capteurs actifs UNIQUEMENT au premier plan, entre
 * {@code onResume} et {@code onPause} : 0 % batterie en arrière-plan).
 *
 * <p>Combine accéléromètre (inclinaison + secousse), gyroscope (réactivité instantanée) et magnétomètre
 * (détection d'approche d'un aimant / coque MagSafe), et pousse à ~16 Hz vers la WebView
 * ({@code window.clovisNative.onMotion(tiltX, tiltY, shake, mag)}).
 */
final class MotionFeel implements SensorEventListener {
    interface Sink {
        void emit(String jsArgs);
    }

    private static final long EMIT_INTERVAL_MS = 60L;
    private static final long SHAKE_COOLDOWN_MS = 2800L;
    private static final long SHAKE_WINDOW_MS = 500L;
    private static final long MAG_COOLDOWN_MS = 4500L;
    private static final float SHAKE_ACCEL_G = 1.65f;       // ~16.2 m/s² au-delà de la gravité
    private static final float SHAKE_GYRO_RAD = 5.5f;       // rotation vive
    private static final float MAG_SPIKE_UT = 38.0f;        // variation brusque en microteslas (aimant proche)

    private final Context app;
    private final SensorManager sensors;
    private final Sink sink;
    private boolean running;

    private float tiltX;
    private float tiltY;
    private float gyroX;
    private float gyroY;
    private float magBaseline = -1f;

    private long lastEmitMs;
    private long lastPeakMs;
    private long lastShakeMs;
    private long lastMagMs;

    MotionFeel(Context context, Sink sink) {
        this.app = context.getApplicationContext();
        this.sensors = (SensorManager) this.app.getSystemService(Context.SENSOR_SERVICE);
        this.sink = sink;
    }

    void start() {
        if (running || sensors == null) {
            return;
        }
        Sensor accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        Sensor gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        Sensor mag = sensors.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        if (accel != null) {
            sensors.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI);
        }
        if (gyro != null) {
            sensors.registerListener(this, gyro, SensorManager.SENSOR_DELAY_UI);
        }
        if (mag != null) {
            sensors.registerListener(this, mag, SensorManager.SENSOR_DELAY_NORMAL);
        }
        running = true;
    }

    void stop() {
        if (!running || sensors == null) {
            return;
        }
        sensors.unregisterListener(this);
        running = false;
        magBaseline = -1f;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!running || event == null || event.values == null || event.values.length < 3) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean shakeNow = false;
        boolean magNow = false;

        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ACCELEROMETER) {
            float ax = event.values[0];
            float ay = event.values[1];
            float az = event.values[2];
            // Inclinaison douce normalisée [-1, 1] (pencher à droite -> ax négatif -> regard à droite)
            float rawX = clamp(-ax / 6.5f, -1f, 1f);
            float rawY = clamp((ay - 4.2f) / 6.5f, -1f, 1f);
            tiltX = tiltX * 0.78f + rawX * 0.22f;
            tiltY = tiltY * 0.78f + rawY * 0.22f;

            float gForce = (float) Math.sqrt(ax * ax + ay * ay + az * az) / SensorManager.GRAVITY_EARTH;
            float deltaG = Math.abs(gForce - 1.0f);
            if (deltaG >= SHAKE_ACCEL_G) {
                if (now - lastPeakMs <= SHAKE_WINDOW_MS && now - lastShakeMs >= SHAKE_COOLDOWN_MS) {
                    shakeNow = true;
                    lastShakeMs = now;
                    lastPeakMs = 0L;
                    buzzCute();
                } else {
                    lastPeakMs = now;
                }
            }
        } else if (type == Sensor.TYPE_GYROSCOPE) {
            gyroX = clamp(event.values[1] * 0.16f, -0.45f, 0.45f);
            gyroY = clamp(event.values[0] * 0.16f, -0.45f, 0.45f);
            float spin = (float) Math.sqrt(event.values[0] * event.values[0]
                    + event.values[1] * event.values[1]
                    + event.values[2] * event.values[2]);
            if (spin >= SHAKE_GYRO_RAD && now - lastShakeMs >= SHAKE_COOLDOWN_MS) {
                if (now - lastPeakMs <= SHAKE_WINDOW_MS) {
                    shakeNow = true;
                    lastShakeMs = now;
                    lastPeakMs = 0L;
                    buzzCute();
                } else {
                    lastPeakMs = now;
                }
            }
        } else if (type == Sensor.TYPE_MAGNETIC_FIELD) {
            float mx = event.values[0];
            float my = event.values[1];
            float mz = event.values[2];
            float mag = (float) Math.sqrt(mx * mx + my * my + mz * mz);
            if (magBaseline < 0f) {
                magBaseline = mag;
            } else {
                float diff = Math.abs(mag - magBaseline);
                if (diff >= MAG_SPIKE_UT && now - lastMagMs >= MAG_COOLDOWN_MS) {
                    magNow = true;
                    lastMagMs = now;
                }
                magBaseline = magBaseline * 0.94f + mag * 0.06f;
            }
        }

        if (shakeNow || magNow || now - lastEmitMs >= EMIT_INTERVAL_MS) {
            lastEmitMs = now;
            float fx = clamp(tiltX + gyroX, -1f, 1f);
            float fy = clamp(tiltY + gyroY, -1f, 1f);
            gyroX *= 0.7f;
            gyroY *= 0.7f;
            sink.emit(String.format(Locale.ROOT, "%.3f,%.3f,%d,%d", fx, fy, shakeNow ? 1 : 0, magNow ? 1 : 0));
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // rien à faire
    }

    private void buzzCute() {
        try {
            Vibrator vib;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager) app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vib = vm == null ? null : vm.getDefaultVibrator();
            } else {
                vib = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vib != null && vib.hasVibrator()) {
                long[] pattern = {0, 22, 45, 28};
                int[] amps = {0, 75, 0, 110};
                vib.vibrate(VibrationEffect.createWaveform(pattern, amps, -1));
            }
        } catch (RuntimeException ignored) {
            // vibreur indisponible ou permission absente
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
