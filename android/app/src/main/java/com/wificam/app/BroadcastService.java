package com.wificam.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.util.Size;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public final class BroadcastService extends Service {
    static final String START = "com.wificam.app.START_BROADCAST";
    static final String ROTATION = "rotation";
    private static final String STOP = "com.wificam.app.STOP_BROADCAST";
    private static final String CHANNEL = "broadcast";
    private static final int NOTIFICATION = 1;
    private static final int[] FRAME_RATES = {15, 24, 30};
    private static final Size DEFAULT_SIZE = new Size(1280, 720);
    private static final List<Size> PREFERRED_SIZES = Arrays.asList(
            new Size(640, 480), DEFAULT_SIZE, new Size(1920, 1080));

    static final class Lens {
        final String id;
        final String name;
        final List<Size> sizes;

        Lens(String id, String name, List<Size> sizes) {
            this.id = id;
            this.name = name;
            this.sizes = sizes;
        }
    }

    final class LocalBinder extends Binder {
        BroadcastService service() { return BroadcastService.this; }
    }

    private final LocalBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private StreamServer server;
    private CameraStream capture;
    private PowerManager.WakeLock wakeLock;
    private List<Lens> lenses = Collections.emptyList();
    private int lensIndex;
    private Size size = DEFAULT_SIZE;
    private int rateIndex = 2;
    private int quality = 75;
    private volatile int rotation;
    private int generation;
    private String error = "";

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && START.equals(intent.getAction())) {
            if (!active()) startBroadcast(intent.getIntExtra(ROTATION, 0));
        } else {
            stopBroadcast("");
        }
        return START_NOT_STICKY;
    }

    private void startBroadcast(int degrees) {
        error = "";
        rotation = degrees;
        int session = ++generation;
        try {
            Notification notification = createNotification();
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
            } else {
                startForeground(NOTIFICATION, notification);
            }
            keepCpuAwake();
            populateCameras(session);
        } catch (IOException | CameraAccessException | RuntimeException failure) {
            Log.w("WiFiCam", "Could not start the broadcast", failure);
            stopBroadcast("Не удалось запустить трансляцию");
        }
    }

    private void populateCameras(int session) throws IOException, CameraAccessException {
        Lan lan = new Lan(this);
        WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
        server = new StreamServer(lan, wifi, deviceId(), Build.MODEL, message -> fail(session, message));
        StreamServer destination = server;
        capture = new CameraStream(getSystemService(CameraManager.class), destination::publish,
                message -> fail(session, message), () -> rotation);
        List<Lens> supported = new ArrayList<>();
        addLens(supported, CameraCharacteristics.LENS_FACING_BACK, "Задняя");
        addLens(supported, CameraCharacteristics.LENS_FACING_FRONT, "Передняя");
        addLens(supported, CameraCharacteristics.LENS_FACING_EXTERNAL, "Внешняя");
        if (supported.isEmpty()) {
            stopBroadcast("Подходящая камера недоступна");
            return;
        }
        lenses = Collections.unmodifiableList(supported);
        lensIndex = 0;
        size = preferredSize(lenses.get(lensIndex), DEFAULT_SIZE);
        capture.setQuality(quality);
        applyMode();
    }

    private void addLens(List<Lens> supported, int facing, String name)
            throws CameraAccessException {
        String id = capture.findLens(facing);
        if (id == null) return;
        List<Size> available = Arrays.asList(capture.sizes(id));
        List<Size> selected = new ArrayList<>();
        for (Size preferred : PREFERRED_SIZES) {
            if (available.contains(preferred)) selected.add(preferred);
        }
        if (selected.isEmpty()) {
            available.stream().filter(size -> Math.max(size.getWidth(), size.getHeight()) <= 1920
                    && Math.min(size.getWidth(), size.getHeight()) <= 1080)
                    .max(Comparator.comparingLong(CameraStream::pixels)).ifPresent(selected::add);
        }
        if (!selected.isEmpty()) supported.add(new Lens(id, name, Collections.unmodifiableList(selected)));
    }

    private static Size preferredSize(Lens lens, Size preferred) {
        return lens.sizes.contains(preferred) ? preferred : lens.sizes.get(0);
    }

    private String deviceId() {
        SharedPreferences settings = getSharedPreferences("wificam", MODE_PRIVATE);
        String id = settings.getString("device-id", null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            settings.edit().putString("device-id", id).apply();
        }
        return id;
    }

    @SuppressLint("WakelockTimeout") // The active broadcast owns the lock and releases it on every exit.
    private void keepCpuAwake() {
        PowerManager power = getSystemService(PowerManager.class);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WiFiCam:Broadcast");
        wakeLock.acquire();
    }

    private Notification createNotification() {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                getString(R.string.broadcast_channel), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, BroadcastService.class)
                .setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_broadcast)
                .setContentTitle(getString(R.string.broadcast_notification_title))
                .setContentText(getString(R.string.broadcast_notification_text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, getString(R.string.broadcast_stop), stop).build());
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    boolean active() { return server != null; }
    String error() { return error; }
    void clearError() { error = ""; }
    int viewers() { return server == null ? 0 : server.viewers(); }
    byte[] latestFrame() { return server == null ? null : server.latestFrame(); }
    List<Lens> lenses() { return lenses; }
    int lensIndex() { return lensIndex; }
    Size size() { return size; }
    int rateIndex() { return rateIndex; }
    int quality() { return quality; }

    void setRotation(int degrees) { rotation = degrees; }

    void setLens(int index) {
        if (!active() || index < 0 || index >= lenses.size() || index == lensIndex) return;
        lensIndex = index;
        size = preferredSize(lenses.get(index), size);
        applyMode();
    }

    void setSize(Size value) {
        if (!active() || value.equals(size) || !lenses.get(lensIndex).sizes.contains(value)) return;
        size = value;
        applyMode();
    }

    void setRate(int index) {
        if (!active() || index < 0 || index >= FRAME_RATES.length || index == rateIndex) return;
        rateIndex = index;
        applyMode();
    }

    void setQuality(int value) {
        quality = value;
        if (capture != null) capture.setQuality(value);
    }

    private void applyMode() {
        capture.start(lenses.get(lensIndex).id, size, FRAME_RATES[rateIndex]);
    }

    private void fail(int session, String message) {
        main.post(() -> {
            if (generation == session && active()) stopBroadcast(message);
        });
    }

    void stopBroadcast(String message) {
        error = message;
        releaseBroadcast();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void releaseBroadcast() {
        ++generation;
        if (capture != null) capture.close();
        if (server != null) server.close();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        capture = null;
        server = null;
        wakeLock = null;
        lenses = Collections.emptyList();
    }

    @Override public void onDestroy() {
        releaseBroadcast();
        super.onDestroy();
    }
}
