package com.wificam.app;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.LinkAddress;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int BG = 0xff101319;
    private static final int PANEL = 0xff191e27;
    private static final int TEXT = 0xfff1f5fa;
    private static final int MUTED = 0xffa9b5c5;
    private static final int ACCENT = 0xff82e6c2;
    private static final int STREAM_PERMISSIONS = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService previewDecoder = Executors.newSingleThreadExecutor();
    private BroadcastService broadcast;
    private List<BroadcastService.Lens> displayedLenses = Collections.emptyList();
    private BroadcastService.Lens displayedLens;
    private byte[] lastPreview;
    private boolean previewPending;
    private boolean bound;
    private boolean resumed;
    private boolean startOnResume;
    private boolean starting;
    private String error = "";
    private Lan lan;
    private Spinner lens;
    private Spinner resolution;
    private Spinner fps;
    private SeekBar quality;
    private TextView qualityLabel;
    private TextView status;
    private TextView address;
    private TextView empty;
    private ImageView preview;
    private Button toggle;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            broadcast = ((BroadcastService.LocalBinder) binder).service();
            updateRotation();
            startIfReady();
            render();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            broadcast = null;
            starting = false;
            render();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        lan = new Lan(this);
        createView();
    }

    private void createView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        LinearLayout page = column(22);
        scroll.addView(page);
        setContentView(scroll);

        TextView title = label("WiFiCam", 34, TEXT);
        title.setTypeface(null, Typeface.BOLD);
        page.addView(title);
        status = label("", 15, ACCENT);
        page.addView(status, spaced(6));
        address = label("", 14, MUTED);
        address.setTextIsSelectable(true);
        page.addView(address, spaced(4));

        FrameLayout stage = new FrameLayout(this);
        stage.setBackground(rounded(0xff090c10, 18));
        stage.setClipToOutline(true);
        page.addView(stage, spaced(18, dp(210)));
        preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        stage.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        empty = label("Трансляция выключена", 14, MUTED);
        empty.setGravity(Gravity.CENTER);
        stage.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        toggle = new Button(this);
        toggle.setAllCaps(false);
        toggle.setTextColor(BG);
        toggle.setTextSize(16);
        toggle.setBackground(rounded(ACCENT, 14));
        toggle.setOnClickListener(view -> {
            if (broadcast == null) return;
            if (broadcast.active()) {
                broadcast.stopBroadcast("");
                render();
            } else {
                requestStart();
            }
        });
        page.addView(toggle, spaced(14, dp(50)));

        LinearLayout controls = column(14);
        controls.setBackground(rounded(PANEL, 18));
        page.addView(controls, spaced(18));
        lens = new Spinner(this);
        resolution = new Spinner(this);
        fps = new Spinner(this);
        setOptions(fps, Arrays.asList("15 FPS", "24 FPS", "30 FPS"));
        fps.setSelection(2);
        addControl(controls, "Камера", lens);
        addControl(controls, "Разрешение", resolution);
        addControl(controls, "Частота кадров", fps);
        qualityLabel = label(getString(R.string.jpeg_quality, 75), 14, TEXT);
        controls.addView(qualityLabel, spaced(7));
        quality = new SeekBar(this);
        quality.setMax(60);
        quality.setProgress(40);
        controls.addView(quality, spaced(2));
        quality.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                int jpegQuality = 35 + value;
                qualityLabel.setText(getString(R.string.jpeg_quality, jpegQuality));
                if (fromUser && broadcast != null) broadcast.setQuality(jpegQuality);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        lens.setOnItemSelectedListener(selection(() -> {
            if (broadcast == null || !broadcast.active()) return;
            broadcast.setLens(lens.getSelectedItemPosition());
            renderControls();
        }));
        resolution.setOnItemSelectedListener(selection(() -> {
            int index = resolution.getSelectedItemPosition();
            if (broadcast != null && displayedLens != null && index >= 0 && index < displayedLens.sizes.size()) {
                broadcast.setSize(displayedLens.sizes.get(index));
            }
        }));
        fps.setOnItemSelectedListener(selection(() -> {
            if (broadcast != null && broadcast.active()) broadcast.setRate(fps.getSelectedItemPosition());
        }));
        setOptions(lens, Collections.singletonList("Камера устройства"));
        setOptions(resolution, Collections.singletonList("720p"));
        setControlsEnabled(false);
        page.addView(label("Трансляция продолжится при выключенном экране. Остановить её можно здесь или в уведомлении.",
                13, MUTED), spaced(12));
        render();
    }


    private void requestStart() {
        List<String> permissions = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.CAMERA);
        }
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            android.content.SharedPreferences settings = getSharedPreferences("wificam", MODE_PRIVATE);
            if (!settings.getBoolean("notification-permission-requested", false)) {
                settings.edit().putBoolean("notification-permission-requested", true).apply();
                permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (!permissions.isEmpty()) {
            requestPermissions(permissions.toArray(new String[0]), STREAM_PERMISSIONS);
        } else {
            startOnResume = true;
            startIfReady();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != STREAM_PERMISSIONS) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startOnResume = true;
            startIfReady();
        } else {
            error = "Разрешите доступ к камере в настройках Android";
            render();
        }
    }

    private void startIfReady() {
        if (!startOnResume || !resumed || broadcast == null) return;
        startOnResume = false;
        if (broadcast.active() || starting) return;

        starting = true;
        error = "";
        broadcast.clearError();
        try {
            startForegroundService(new Intent(this, BroadcastService.class).setAction(BroadcastService.START)
                    .putExtra(BroadcastService.ROTATION, displayRotation()));
        } catch (RuntimeException failure) {
            Log.w("WiFiCam", "Could not request the broadcast service", failure);
            starting = false;
            error = "Не удалось запустить трансляцию";
        }
        render();
    }

    private void renderControls() {
        boolean active = broadcast != null && broadcast.active();
        setControlsEnabled(active);
        if (!active) {
            displayedLens = null;
            displayedLenses = Collections.emptyList();
            return;
        }

        List<BroadcastService.Lens> lenses = broadcast.lenses();
        if (displayedLenses != lenses) {
            displayedLenses = lenses;
            List<String> names = new ArrayList<>();
            for (BroadcastService.Lens choice : lenses) names.add(choice.name);
            setOptions(lens, names);
            lens.setSelection(broadcast.lensIndex());
        }
        BroadcastService.Lens current = lenses.get(broadcast.lensIndex());
        if (displayedLens != current) {
            displayedLens = current;
            List<String> names = new ArrayList<>();
            for (Size size : current.sizes) names.add(size.getWidth() + " × " + size.getHeight());
            setOptions(resolution, names);
            resolution.setSelection(current.sizes.indexOf(broadcast.size()));
        }
        if (fps.getSelectedItemPosition() != broadcast.rateIndex()) fps.setSelection(broadcast.rateIndex());
        if (quality.getProgress() != broadcast.quality() - 35) quality.setProgress(broadcast.quality() - 35);
    }

    private void updatePreview() {
        BroadcastService instance = broadcast;
        if (instance == null || !instance.active() || previewPending) return;

        byte[] jpeg = instance.latestFrame();
        if (jpeg == null || jpeg == lastPreview) return;
        lastPreview = jpeg;
        previewPending = true;
        previewDecoder.execute(() -> {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 2;
            Bitmap frame = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
            ui.post(() -> {
                previewPending = false;
                if (broadcast != instance || lastPreview != jpeg || !instance.active() || frame == null) return;
                preview.setImageBitmap(frame);
                empty.setVisibility(View.GONE);
            });
        });
    }

    private final Runnable previewTicker = new Runnable() {
        @Override public void run() {
            updatePreview();
            ui.postDelayed(this, 125);
        }
    };

    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            updateRotation();
            render();
            ui.postDelayed(this, 700);
        }
    };

    private void render() {
        boolean active = broadcast != null && broadcast.active();
        String serviceError = broadcast == null ? "" : broadcast.error();
        if (active || !serviceError.isEmpty()) starting = false;
        String issue = error.isEmpty() ? serviceError : error;
        int viewers = active ? broadcast.viewers() : 0;
        String message = !issue.isEmpty() ? issue : starting ? "Запуск трансляции…"
                : !active ? "Готово к подключению" : viewers == 0 ? "Ожидание подключения с ПК"
                : "Трансляция активна · подключений: " + viewers;
        status.setText(message);
        status.setTextColor(issue.isEmpty() ? ACCENT : 0xffffa8a8);
        List<LinkAddress> addresses = lan.addresses();
        String endpoint = addresses.isEmpty() ? "Подключите телефон к Wi-Fi"
                : addresses.get(0).getAddress().getHostAddress();
        if (!endpoint.contentEquals(address.getText())) address.setText(endpoint);
        toggle.setEnabled(broadcast != null && !starting);
        toggle.setText(active ? "Остановить трансляцию" : "Начать трансляцию");
        renderControls();
        if (!active) {
            lastPreview = null;
            preview.setImageDrawable(null);
            empty.setVisibility(View.VISIBLE);
        }
        empty.setText(active || starting ? "Ожидание кадра…" : "Трансляция выключена");
    }

    @Override protected void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, BroadcastService.class), connection, BIND_AUTO_CREATE);
        ui.post(heartbeat);
        ui.post(previewTicker);
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        resumed = true;
        startIfReady();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStop() {
        ui.removeCallbacks(heartbeat);
        ui.removeCallbacks(previewTicker);
        if (bound) unbindService(connection);
        bound = false;
        broadcast = null;
        starting = false;
        lastPreview = null;
        preview.setImageDrawable(null);
        empty.setVisibility(View.VISIBLE);
        super.onStop();
    }

    @Override protected void onDestroy() {
        previewDecoder.shutdown();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateRotation();
    }

    private void updateRotation() {
        if (broadcast != null) broadcast.setRotation(displayRotation());
    }

    @SuppressWarnings("deprecation")
    private int displayRotation() {
        return switch (getWindowManager().getDefaultDisplay().getRotation()) {
            case Surface.ROTATION_0 -> 0;
            case Surface.ROTATION_90 -> 90;
            case Surface.ROTATION_180 -> 180;
            case Surface.ROTATION_270 -> 270;
            default -> 0;
        };
    }

    private void setControlsEnabled(boolean enabled) {
        lens.setEnabled(enabled);
        resolution.setEnabled(enabled);
        fps.setEnabled(enabled);
        quality.setEnabled(enabled);
    }

    private static AdapterView.OnItemSelectedListener selection(Runnable action) {
        return new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> view, View item, int position, long id) { action.run(); }
            @Override public void onNothingSelected(AdapterView<?> view) {}
        };
    }

    private void setOptions(Spinner spinner, List<String> choices) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
    }

    private void addControl(LinearLayout container, String name, Spinner control) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label(name, 14, TEXT), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(control, new LinearLayout.LayoutParams(dp(142), dp(46)));
        container.addView(row);
    }

    private LinearLayout column(int padding) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int inset = dp(padding);
        column.setPadding(inset, inset, inset, inset);
        return column;
    }

    private TextView label(String value, int size, int color) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        return label;
    }

    private LinearLayout.LayoutParams spaced(int gap) {
        return spaced(gap, -2);
    }

    private LinearLayout.LayoutParams spaced(int gap, int height) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, height);
        layout.topMargin = dp(gap);
        return layout;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
