package local.cctv;

import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import java.util.Collections;

/**
 * Opens the camera for a moment, only at a small size, to see whether there is light again. Used while the view is
 * black, because some phones keep a processor core busy for as long as the camera is open.
 */
class LightCheck {
    interface Result { void done(boolean light); }

    /** Time for automatic exposure to brighten a dim view before calling it black. */
    private static final long LOOK_MS = 2_500, SHOT_MS = 200, GIVE_UP_MS = 8_000;

    private final Handler handler;
    private final Result result;
    private final Scene scene = new Scene(1);
    private final Runnable giveUp = () -> finish(false, "no answer from camera");
    private ImageReader reader;
    private CameraDevice camera;
    private long firstImageMs;
    private boolean finished;

    LightCheck(CameraManager cameras, String id, Size size, Handler handler, Result result) {
        this.handler = handler;
        this.result = result;
        handler.postDelayed(giveUp, GIVE_UP_MS);
        try {
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(this::look, handler);
            cameras.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    if (finished) { d.close(); return; }
                    camera = d;
                    start();
                }
                @Override public void onDisconnected(CameraDevice d) { d.close(); finish(false, "camera in use"); }
                @Override public void onError(CameraDevice d, int code) { d.close(); finish(false, "camera error " + code); }
            }, handler);
        } catch (Exception e) {
            handler.post(() -> finish(false, e.getClass().getSimpleName()));
        }
    }

    private void start() {
        try {
            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(reader.getSurface());
            CaptureRequest request = b.build();
            camera.createCaptureSession(Collections.singletonList(reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession s) {
                            new Runnable() {
                                @Override public void run() {
                                    if (finished) return;
                                    try {
                                        s.capture(request, null, handler);
                                        handler.postDelayed(this, SHOT_MS);
                                    } catch (Exception e) { finish(false, e.getClass().getSimpleName()); }
                                }
                            }.run();
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession s) { finish(false, "camera setup"); }
                    }, handler);
        } catch (Exception e) { finish(false, e.getClass().getSimpleName()); }
    }

    private void look(ImageReader r) {
        boolean decided = false;
        try (Image image = r.acquireLatestImage()) {
            if (image == null || finished) return;
            long now = SystemClock.elapsedRealtime();
            if (firstImageMs == 0) firstImageMs = now;
            Image.Plane y = image.getPlanes()[0];
            scene.update(Scene.blocks(y.getBuffer(), image.getWidth(), image.getHeight(),
                    y.getRowStride(), y.getPixelStride()));
            decided = !scene.dark || now - firstImageMs >= LOOK_MS;
        } catch (IllegalStateException e) {
            finish(false, "image");
        }
        if (decided) finish(!scene.dark, null);
    }

    void cancel() {
        finished = true;
        release();
    }

    private void finish(boolean light, String problem) {
        if (finished) return;
        finished = true;
        release();
        Log.i("CCTV", "Light check: " + (problem != null ? problem : light ? "light" : "black")
                + " lit=" + scene.litBlocks + " brightest=" + scene.brightest);
        result.done(light);
    }

    private void release() {
        handler.removeCallbacks(giveUp);
        if (camera != null) camera.close();
        if (reader != null) reader.close();
    }
}
