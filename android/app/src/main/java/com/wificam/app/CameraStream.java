package com.wificam.app;

import android.annotation.SuppressLint;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

final class CameraStream implements AutoCloseable {
    private final CameraManager manager;
    private final HandlerThread thread = new HandlerThread("WiFiCam capture");
    private final Handler handler;
    private final Consumer<byte[]> frames;
    private final Consumer<String> errors;
    private final IntSupplier displayDegrees;
    private final ByteArrayOutputStream jpeg = new ByteArrayOutputStream(256 * 1024);
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;
    private byte[] nv21 = new byte[0];
    private byte[] rotated = new byte[0];
    private byte[] row = new byte[0];
    private long nextFrame;
    private volatile int quality = 75;
    private volatile boolean closed;
    private int generation;

    CameraStream(CameraManager manager, Consumer<byte[]> frames, Consumer<String> errors, IntSupplier displayDegrees) {
        this.manager = manager;
        this.frames = frames;
        this.errors = errors;
        this.displayDegrees = displayDegrees;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    String findLens(int facing) throws CameraAccessException {
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
            Integer direction = characteristics.get(CameraCharacteristics.LENS_FACING);
            StreamConfigurationMap formats = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (direction != null && direction == facing && formats != null
                    && formats.getOutputSizes(ImageFormat.YUV_420_888) != null) return id;
        }
        return null;
    }

    Size[] sizes(String id) throws CameraAccessException {
        StreamConfigurationMap map = manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return new Size[0];
        Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
        return Arrays.stream(sizes)
                .filter(size -> size.getWidth() % 2 == 0 && size.getHeight() % 2 == 0)
                .sorted(Comparator.comparingLong(CameraStream::pixels))
                .toArray(Size[]::new);
    }

    static long pixels(Size size) { return (long) size.getWidth() * size.getHeight(); }

    void setQuality(int quality) { this.quality = quality; }

    void start(String id, Size size, int fps) {
        handler.post(() -> open(id, size, fps));
    }

    @SuppressLint("MissingPermission")
    private void open(String id, Size size, int fps) {
        if (closed) return;
        release();
        int capture = ++generation;
        try {
            CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
            Integer sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            boolean front = Integer.valueOf(CameraCharacteristics.LENS_FACING_FRONT)
                    .equals(characteristics.get(CameraCharacteristics.LENS_FACING));
            int orientation = sensor == null ? 0 : sensor;
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(source -> {
                try (Image image = source.acquireLatestImage()) {
                    long now = SystemClock.elapsedRealtimeNanos();
                    if (image == null || !active(capture) || now < nextFrame - 2_000_000) return;
                    long interval = 1_000_000_000L / fps;
                    nextFrame = Math.max(nextFrame + interval, now);
                    int degrees = (orientation + (front ? displayDegrees.getAsInt() : -displayDegrees.getAsInt()) + 360) % 360;
                    frames.accept(encode(image, degrees, quality));
                } catch (RuntimeException error) {
                    fail(capture, "Не удалось обработать кадр");
                }
            }, handler);
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) {
                    if (!active(capture)) {
                        device.close();
                        return;
                    }
                    camera = device;
                    configure(device, characteristics, capture, fps);
                }

                @Override public void onDisconnected(CameraDevice device) {
                    device.close();
                    fail(capture, "Камера отключилась");
                }

                @Override public void onError(CameraDevice device, int code) {
                    device.close();
                    fail(capture, "Камера недоступна (" + code + ")");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException error) {
            fail(capture, "Не удалось открыть камеру");
        }
    }

    @SuppressWarnings("deprecation")
    private void configure(CameraDevice device, CameraCharacteristics characteristics, int capture, int fps) {
        try {
            CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(reader.getSurface());
            Range<Integer>[] rates = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (rates != null && rates.length > 0) {
                Range<Integer> rate = Arrays.stream(rates).min(Comparator
                        .comparingInt((Range<Integer> candidate) -> Math.abs(candidate.getUpper() - fps))
                        .thenComparing(Comparator.comparingInt((Range<Integer> candidate) -> candidate.getLower()).reversed()))
                        .get();
                request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, rate);
            }
            device.createCaptureSession(Collections.singletonList(reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (!active(capture)) {
                        configured.close();
                        return;
                    }
                    session = configured;
                    try {
                        configured.setRepeatingRequest(request.build(), null, handler);
                    } catch (CameraAccessException | IllegalStateException error) {
                        fail(capture, "Не удалось запустить захват");
                    }
                }

                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    failed.close();
                    fail(capture, "Режим камеры недоступен");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException error) {
            fail(capture, "Режим камеры недоступен");
        }
    }

    private byte[] encode(Image image, int degrees, int quality) {
        int width = image.getWidth();
        int height = image.getHeight();
        int luma = width * height;
        int length = luma + luma / 2;
        if (nv21.length < length) nv21 = new byte[length];
        Image.Plane[] planes = image.getPlanes();
        copyPlane(planes[0], width, height, 0, 1);
        copyPlane(planes[2], width / 2, height / 2, luma, 2);
        copyPlane(planes[1], width / 2, height / 2, luma + 1, 2);
        byte[] pixels = nv21;
        if (degrees != 0) {
            if (rotated.length < length) rotated = new byte[length];
            rotatePlane(width, height, 0, 1, degrees);
            rotatePlane(width / 2, height / 2, luma, 2, degrees);
            pixels = rotated;
        }
        int outputWidth = degrees % 180 == 0 ? width : height;
        int outputHeight = degrees % 180 == 0 ? height : width;
        jpeg.reset();
        YuvImage yuv = new YuvImage(pixels, ImageFormat.NV21, outputWidth, outputHeight, null);
        if (!yuv.compressToJpeg(new Rect(0, 0, outputWidth, outputHeight), quality, jpeg)) {
            throw new IllegalStateException("JPEG encoder failed");
        }
        return jpeg.toByteArray();
    }

    private void copyPlane(Image.Plane plane, int width, int height, int offset, int step) {
        ByteBuffer source = plane.getBuffer();
        int start = source.position();
        int stride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        int rowLength = (width - 1) * pixelStride + 1;
        if (row.length < rowLength) row = new byte[rowLength];
        for (int y = 0; y < height; y++) {
            source.position(start + y * stride);
            if (step == 1 && pixelStride == 1) {
                source.get(nv21, offset, width);
                offset += width;
            } else {
                source.get(row, 0, rowLength);
                for (int x = 0; x < width; x++, offset += step) nv21[offset] = row[x * pixelStride];
            }
        }
    }

    private void rotatePlane(int width, int height, int offset, int step, int degrees) {
        int xStep = degrees == 180 ? -1 : degrees == 90 ? height : -height;
        for (int y = 0; y < height; y++) {
            int first = switch (degrees) {
                case 90 -> height - 1 - y;
                case 180 -> (height - y) * width - 1;
                default -> (width - 1) * height + y;
            };
            int from = offset + y * width * step;
            int to = offset + first * step;
            for (int x = 0; x < width; x++, to += xStep * step) {
                rotated[to] = nv21[from++];
                if (step == 2) rotated[to + 1] = nv21[from++];
            }
        }
    }

    private boolean active(int capture) { return !closed && generation == capture; }

    private void fail(int capture, String error) {
        if (!active(capture)) return;
        ++generation;
        release();
        errors.accept(error);
    }

    private void release() {
        if (session != null) session.close();
        if (camera != null) camera.close();
        if (reader != null) reader.close();
        session = null;
        camera = null;
        reader = null;
        nextFrame = 0;
    }

    @Override public void close() {
        closed = true;
        handler.post(() -> {
            release();
            thread.quitSafely();
        });
    }
}
