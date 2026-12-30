package local.cctv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.camera2.*;
import android.media.*;
import android.os.*;
import android.util.Log;
import android.util.Range;
import android.view.Surface;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Records the back camera to short MP4 files, deleting the oldest when space runs low.
 * Full frame rate while something moves, one frame per second when still, nothing when the view is black.
 */
public class RecorderService extends Service {
    private static final String TAG = "CCTV";
    /** Telegram bots can send files of up to 50 MB, so a clip ends early rather than grow past that. */
    private static final long MAX_CLIP_BYTES = 44_000_000;
    private static final long STALL_MS = 15_000, RETRY_MS = 5_000;

    private static final long CHECK_MS = 300, DARK_AFTER_MS = 10_000, STILL_CHECK_MS = 500;

    private enum Mode { MOTION, STILL, DARK }

    static volatile String status = "Stopped";

    private HandlerThread thread;
    private Handler handler;
    private PowerManager.WakeLock wakeLock;
    private Uploader uploader;

    // Everything below is used only on the handler thread.
    // Settings, read each time the camera is opened.
    private int width, height, fps;
    private long clipMs, holdMs, lightCheckMs, keepFreeBytes, clipBytes;
    private boolean saveStill, pauseDark;

    private boolean running;
    private MediaCodec codec;
    private Surface input;
    private CameraDevice camera;
    private MediaFormat format;
    private MediaMuxer muxer;
    private int track;
    private File partial, finished;
    private long segmentStartMs, basePtsUs, lastFrameMs;
    private CameraCaptureSession session;
    private ImageReader reader;
    private Stamper stamper;
    private CaptureRequest recordRequest, watchRequest;
    private long nextShotMs;
    private int shots, framesSeen;
    private Scene scene;
    private Mode mode;
    private long lastCheckMs, lastMotionMs, darkSinceMs, lastLogMs;
    private boolean syncRequested;
    private String cameraId;
    private android.util.Size smallSize;
    private LightCheck lightCheck;
    private Sound sound;
    private MediaFormat soundFormat;
    private int soundTrack;
    private long openedMs;
    private final ArrayDeque<SoundPacket> soundQueue = new ArrayDeque<>();

    private static class SoundPacket {
        byte[] data;
        long ptsUs;
        int flags;
    }

    static void start(Context c) { c.startForegroundService(new Intent(c, RecorderService.class)); }
    /** Applies changed settings. */
    static void reload(Context c) {
        if (Settings.usedBefore(c)) c.startForegroundService(new Intent(c, RecorderService.class).putExtra("reload", true));
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("rec", "Recording", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, notice());
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cctv:rec");
        wakeLock.acquire();
        thread = new HandlerThread("recorder");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(watchdog, STALL_MS);
        uploader = new Uploader(this);
        uploader.start();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        startForeground(1, notice());
        boolean reload = i != null && i.getBooleanExtra("reload", false);
        handler.post(() -> {
            if (reload && running) stopCamera();
            applyEnabled();
        });
        return START_STICKY;
    }

    private Notification notice() {
        return new Notification.Builder(this, "rec")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(Settings.recording(this) ? "CCTV is on" : "CCTV is NOT recording")
                .setContentText(Settings.recording(this) ? null : "Uploads continue. Tap to start recording again.")
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0))
                .build();
    }

    /** Stop only stops the camera: this service stays on so that waiting clips are still uploaded. */
    private void applyEnabled() {
        boolean on = Settings.recording(this);
        if (on && !running) {
            running = true;
            Log.i(TAG, "Recording turned on");
            open();
        } else if (!on) {
            if (running) Log.i(TAG, "Recording turned off by the Stop button");
            stopCamera();
            status = "NOT RECORDING. Press Start recording.";
        }
    }

    @Override public void onDestroy() {
        uploader.shutdown();
        handler.post(() -> {
            running = false;
            handler.removeCallbacksAndMessages(null);
            if (lightCheck != null) lightCheck.cancel();
            close();
            status = "Stopped";
            thread.quitSafely();
        });
        try { thread.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        wakeLock.release();
        super.onDestroy();
    }

    private void stopCamera() {
        running = false;
        handler.removeCallbacks(reopen);
        handler.removeCallbacks(lookForLight);
        if (lightCheck != null) lightCheck.cancel();
        lightCheck = null;
        close();
    }

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            if (codec != null && (now - lastCheckMs > STALL_MS
                    || now - lastFrameMs > STALL_MS)) fail("no video frames", null);
            uploader.checkStall();
            handler.postDelayed(this, STALL_MS);
        }
    };
    private final Runnable reopen = this::open;

    private void fail(String why, Throwable t) {
        Log.e(TAG, "Restarting: " + why, t);
        status = "Problem: " + why + " - retrying";
        close();
        handler.removeCallbacks(reopen);
        if (running) handler.postDelayed(reopen, RETRY_MS);
    }

    private void open() {
        if (!running || codec != null) return;
        try {
            if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
                throw new IOException("storage not ready");
            }
            openedMs = lastFrameMs = lastCheckMs = lastMotionMs = SystemClock.elapsedRealtime();
            darkSinceMs = 0;
            mode = Mode.MOTION;
            scene = new Scene(Settings.SENSITIVITY.get(this));
            CameraManager cm = getSystemService(CameraManager.class);
            cameraId = pickCamera(cm, Settings.CAMERA.get(this) == 0
                    ? CameraCharacteristics.LENS_FACING_BACK : CameraCharacteristics.LENS_FACING_FRONT);
            android.hardware.camera2.params.StreamConfigurationMap sizes = cm.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            android.util.Size video = pickVideoSize(
                    sizes.getOutputSizes(android.graphics.SurfaceTexture.class), Settings.HEIGHT.get(this));
            width = video.getWidth();
            height = video.getHeight();
            fps = Settings.FPS.get(this);
            clipMs = Settings.CLIP_MINUTES.get(this) * 60_000L;
            holdMs = Settings.HOLD_SECONDS.get(this) * 1000L;
            lightCheckMs = Settings.LIGHT_CHECK.get(this) * 1000L;
            keepFreeBytes = (long) Settings.KEEP_FREE_GB.get(this) << 30;
            saveStill = Settings.SAVE_STILL.on(this);
            pauseDark = Settings.PAUSE_DARK.on(this);
            syncRequested = false;
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE,
                    (int) ((long) width * height * fps * Settings.QUALITY.get(this) / 1000));
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            useBestCompression(f);
            codec.setCallback(encoderEvents, handler);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = codec.createInputSurface();
            codec.start();
            stamper = new Stamper(input, width, height, Settings.SHOW_NAME.on(this) ? Settings.cameraName(this) : "",
                    Settings.SHOW_TIME.on(this), Settings.FLIP.on(this));
            stamper.frames.setOnFrameAvailableListener(this::onCameraFrame, handler);

            Range<Integer> range = pickFps(cm.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES));
            android.util.Size small = smallSize = pickSmallSize(sizes.getOutputSizes(android.graphics.ImageFormat.YUV_420_888));
            reader = ImageReader.newInstance(small.getWidth(), small.getHeight(),
                    android.graphics.ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(this::check, handler);
            Log.i(TAG, "Video " + video + ", watching for movement at " + small);
            cm.openCamera(cameraId, cameraEvents(codec, range), handler);
            if (Settings.SOUND.on(this)) sound = new Sound(handler, Settings.CLEAR_VOICE.on(this), soundEvents);
            status = "Starting camera";
        } catch (Exception e) {
            fail(String.valueOf(e.getMessage()), e);
        }
    }

    /** Asks for variable bitrate and H.264 High profile where this encoder supports them. */
    private void useBestCompression(MediaFormat f) {
        MediaCodecInfo.CodecCapabilities caps =
                codec.getCodecInfo().getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC);
        boolean vbr = caps.getEncoderCapabilities()
                .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        if (vbr) f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        int level = 0;
        for (MediaCodecInfo.CodecProfileLevel p : caps.profileLevels) {
            if (p.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh) level = Math.max(level, p.level);
        }
        if (level >= MediaCodecInfo.CodecProfileLevel.AVCLevel4) {
            f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
            f.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel4);
        }
        Log.i(TAG, "Encoder " + codec.getName() + " vbr=" + vbr + " highProfileLevel=" + level);
    }

    private static String pickCamera(CameraManager cm, int wanted) throws CameraAccessException, IOException {
        String[] ids = cm.getCameraIdList();
        for (String id : ids) {
            Integer facing = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == wanted) return id;
        }
        if (ids.length == 0) throw new IOException("no camera");
        return ids[0];
    }

    /** The size closest to the wanted height, preferring a wide 16:9 picture. */
    private static android.util.Size pickVideoSize(android.util.Size[] all, int wantedHeight) {
        android.util.Size best = null;
        int bestCost = Integer.MAX_VALUE;
        for (android.util.Size z : all) {
            if (z.getWidth() > 1920 || z.getWidth() < z.getHeight()) continue;
            int notWide = Math.abs(z.getWidth() * 9 - z.getHeight() * 16) / 16;
            int cost = Math.abs(z.getHeight() - wantedHeight) * 4 + notWide;
            if (cost < bestCost) { best = z; bestCost = cost; }
        }
        return best;
    }

    /** Smallest size at least 320 wide: enough to see movement, and cheap to read. */
    private static android.util.Size pickSmallSize(android.util.Size[] all) {
        android.util.Size best = null;
        for (android.util.Size z : all) {
            if (z.getWidth() < 320 || z.getHeight() < 240) continue;
            if (best == null || z.getWidth() * z.getHeight() < best.getWidth() * best.getHeight()) best = z;
        }
        return best;
    }

    private void check(ImageReader r) {
        try (Image image = r.acquireLatestImage()) {
            if (image == null || r != reader || mode == Mode.DARK) return;
            framesSeen++;
            long now = SystemClock.elapsedRealtime();
            if (now - lastCheckMs < CHECK_MS) return;
            lastCheckMs = now;
            Image.Plane y = image.getPlanes()[0];
            scene.update(Scene.blocks(y.getBuffer(), image.getWidth(), image.getHeight(),
                    y.getRowStride(), y.getPixelStride()));
            if (now - lastLogMs >= 5_000) {
                float fps = framesSeen * 1000f / (now - lastLogMs);
                framesSeen = 0;
                lastLogMs = now;
                Log.i(TAG, mode + " changed=" + scene.changedBlocks + " lit=" + scene.litBlocks
                        + " brightest=" + scene.brightest
                        + String.format(Locale.US, " camera=%.1ffps", fps));
            }
            if (scene.dark && pauseDark) {
                if (darkSinceMs == 0) darkSinceMs = now;
            } else {
                darkSinceMs = 0;
            }
            if (scene.motion) lastMotionMs = now;
            Mode next = darkSinceMs != 0 && now - darkSinceMs >= DARK_AFTER_MS ? Mode.DARK
                    : !saveStill || now - lastMotionMs < holdMs ? Mode.MOTION : Mode.STILL;
            if (next != mode && session != null) switchTo(next);
        } catch (Exception e) {
            fail("movement check", e);
        }
    }

    private void switchTo(Mode next) {
        Log.i(TAG, mode + " -> " + next + " changed=" + scene.changedBlocks + " lit=" + scene.litBlocks);
        mode = next;
        if (next == Mode.DARK) {
            handler.post(this::goDark); // after the image being checked has been released
            return;
        }
        if (muxer != null) showRecording();
        startShots();
    }

    /** Closes the camera completely, then looks for light now and then. */
    private void goDark() {
        if (!running || mode != Mode.DARK) return;
        close();
        status = "Paused: view is black. Checks for light every " + lightCheckMs / 1000 + " seconds.";
        handler.removeCallbacks(lookForLight);
        handler.postDelayed(lookForLight, lightCheckMs);
    }

    private final Runnable lookForLight = this::checkLight;

    private void checkLight() {
        if (!running || codec != null || lightCheck != null) return;
        lightCheck = new LightCheck(getSystemService(CameraManager.class), cameraId, smallSize, handler, light -> {
            lightCheck = null;
            if (light) open(); else scheduleLightCheck();
        });
    }

    private void scheduleLightCheck() { handler.postDelayed(lookForLight, lightCheckMs); }

    private void startShots() {
        handler.removeCallbacks(shoot);
        nextShotMs = SystemClock.uptimeMillis();
        shots = 0;
        handler.post(shoot);
    }

    /**
     * Asks the camera for one picture at a time. A repeating request runs at 30 fps on some phones (seen on an
     * Honor 9N) whatever rate is requested, and that keeps them hot.
     */
    private final Runnable shoot = new Runnable() {
        @Override public void run() {
            if (session == null || mode == Mode.DARK) return;
            try {
                boolean record = mode == Mode.MOTION || shots % 2 == 0;
                shots++;
                session.capture(record ? recordRequest : watchRequest, null, handler);
                long gap = mode == Mode.MOTION ? 1000 / fps : STILL_CHECK_MS;
                nextShotMs = Math.max(nextShotMs + gap, SystemClock.uptimeMillis());
                handler.postAtTime(this, nextShotMs);
            } catch (Exception e) { fail("camera request", e); }
        }
    };

    private void onCameraFrame(android.graphics.SurfaceTexture t) {
        if (stamper == null || t != stamper.frames) return;
        try {
            t.updateTexImage();
            if (mode != Mode.DARK) stamper.draw();
        } catch (Exception e) {
            fail("drawing", e);
        }
    }

    private void requestKeyFrame() {
        Bundle b = new Bundle();
        b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
        codec.setParameters(b);
    }

    private void showRecording() {
        status = "Recording (" + (mode == Mode.MOTION ? "movement: full rate" : "still: 1 frame per second")
                + ")\n" + finished.getPath();
    }

    /** Lowest maximum rate that still reaches the wanted one; among those, the lowest minimum, for better night exposure. */
    private Range<Integer> pickFps(Range<Integer>[] all) {
        Range<Integer> best = null;
        for (Range<Integer> r : all) {
            if (r.getUpper() < fps) continue;
            if (best == null || r.getUpper() < best.getUpper()
                    || (r.getUpper().equals(best.getUpper()) && r.getLower() < best.getLower())) best = r;
        }
        return best;
    }

    private CameraDevice.StateCallback cameraEvents(MediaCodec owner, Range<Integer> fps) {
        return new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice d) {
                if (codec != owner) { d.close(); return; }
                camera = d;
                try {
                    // On some phones (seen on an Honor 9N) the video template makes the camera software use twice the processor time.
                    CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                    b.addTarget(stamper.cameraTarget);
                    if (fps != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps);
                    b.addTarget(reader.getSurface());
                    recordRequest = b.build();
                    b.removeTarget(stamper.cameraTarget);
                    watchRequest = b.build();
                    d.createCaptureSession(Arrays.asList(stamper.cameraTarget, reader.getSurface()), new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession s) {
                            if (camera != d) return;
                            session = s;
                            startShots();
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession s) {
                            if (camera == d) fail("camera setup", null);
                        }
                    }, handler);
                } catch (Exception e) { fail("camera setup", e); }
            }
            @Override public void onDisconnected(CameraDevice d) {
                d.close();
                if (codec == owner) fail("camera in use by another app", null);
            }
            @Override public void onError(CameraDevice d, int code) {
                d.close();
                if (codec == owner) fail("camera error " + code, null);
            }
        };
    }

    private final MediaCodec.Callback encoderEvents = new MediaCodec.Callback() {
        @Override public void onInputBufferAvailable(MediaCodec c, int i) {}
        @Override public void onOutputFormatChanged(MediaCodec c, MediaFormat f) { if (c == codec) format = f; }
        @Override public void onError(MediaCodec c, MediaCodec.CodecException e) { if (c == codec) fail("encoder", e); }
        @Override public void onOutputBufferAvailable(MediaCodec c, int i, MediaCodec.BufferInfo info) {
            if (c != codec) return;
            try {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    write(c.getOutputBuffer(i), info);
                }
                c.releaseOutputBuffer(i, false);
            } catch (Exception e) { fail("saving video", e); }
        }
    };

    private final Sound.Sink soundEvents = new Sound.Sink() {
        @Override public void format(Sound from, MediaFormat f) { if (from == sound) soundFormat = f; }
        @Override public void packet(Sound from, byte[] data, long ptsUs, int flags) {
            if (from != sound) return;
            SoundPacket p = new SoundPacket();
            p.data = data;
            p.ptsUs = ptsUs;
            p.flags = flags;
            soundQueue.add(p);
            if (soundQueue.size() > 300) soundQueue.poll(); // about 20 seconds, only if no video is arriving
        }
    };

    /** Writes the sound that belongs before the given video time, so each clip gets exactly its own part. */
    private void writeSoundUntil(long ptsUs) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (!soundQueue.isEmpty() && soundQueue.peek().ptsUs < ptsUs) {
            SoundPacket p = soundQueue.poll();
            if (muxer == null || soundTrack < 0 || p.ptsUs < basePtsUs) continue;
            clipBytes += p.data.length;
            info.set(0, p.data.length, p.ptsUs - basePtsUs, p.flags);
            muxer.writeSampleData(soundTrack, ByteBuffer.wrap(p.data), info);
        }
    }

    private void write(ByteBuffer data, MediaCodec.BufferInfo info) throws IOException {
        long now = SystemClock.elapsedRealtime();
        lastFrameMs = now;
        boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
        if (mode == Mode.DARK) return;
        boolean full = muxer != null && (now - segmentStartMs >= clipMs || clipBytes >= MAX_CLIP_BYTES);
        if (full && !key && !syncRequested) {
            requestKeyFrame(); // when still, the next regular key frame could be most of a minute away
            syncRequested = true;
        }
        if (key && (muxer == null || full)) {
            if (muxer == null && soundFormat == null && sound != null && !sound.failed && now - openedMs < 3_000) {
                requestKeyFrame(); // the microphone needs a moment; a clip's tracks are fixed when it starts
                return;
            }
            writeSoundUntil(info.presentationTimeUs);
            finishSegment();
            startSegment(now, info.presentationTimeUs);
        }
        if (muxer == null) return;
        writeSoundUntil(info.presentationTimeUs);
        info.presentationTimeUs -= basePtsUs;
        clipBytes += info.size;
        muxer.writeSampleData(track, data, info);
    }

    private void startSegment(long now, long ptsUs) throws IOException {
        freeSpace();
        Date d = new Date();
        File dir = new File(Clips.root(), new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d));
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        String name = new SimpleDateFormat("HH-mm-ss", Locale.US).format(d);
        finished = new File(dir, name + ".mp4");
        partial = new File(dir, name + ".mp4.part");
        muxer = new MediaMuxer(partial.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        track = muxer.addTrack(format);
        soundTrack = soundFormat == null ? -1 : muxer.addTrack(soundFormat);
        muxer.start();
        segmentStartMs = now;
        clipBytes = 0;
        syncRequested = false;
        basePtsUs = ptsUs;
        showRecording();
        Log.i(TAG, "Recording " + finished + (soundTrack < 0 ? " without sound" : ""));
    }

    private void finishSegment() {
        if (muxer == null) return;
        MediaMuxer m = muxer;
        muxer = null;
        try {
            m.stop();
            if (partial.renameTo(finished)) {
                MediaScannerConnection.scanFile(this, new String[]{finished.getPath()}, null, null);
            }
        } catch (IllegalStateException e) {
            Log.w(TAG, "Clip not finished: " + partial, e);
        } finally {
            m.release();
        }
    }

    /** Deletes only this app's own clips, oldest first, until enough space is free. */
    private void freeSpace() {
        File root = Clips.root();
        if (!root.isDirectory()) return;
        File[] days = root.listFiles((d, n) -> n.matches(Clips.DAY));
        if (days == null) return;
        Arrays.sort(days);
        for (File day : days) {
            File[] clips = day.listFiles((d, n) -> n.matches(Clips.CLIP + "(\\.part)?"));
            if (clips == null) continue;
            Arrays.sort(clips);
            for (File clip : clips) {
                // Unfinished clips are unplayable leftovers from a power loss; none is open at this point.
                if (clip.getName().endsWith(".part")) { clip.delete(); continue; }
                if (root.getUsableSpace() >= keepFreeBytes) continue;
                if (clip.delete()) {
                    Log.i(TAG, "Deleted old clip " + clip);
                    MediaScannerConnection.scanFile(this, new String[]{clip.getPath()}, null, null);
                }
            }
            day.delete(); // succeeds only when empty
        }
    }

    private void close() {
        CameraDevice cam = camera;
        MediaCodec c = codec;
        Surface s = input;
        ImageReader r = reader;
        handler.removeCallbacks(shoot);
        camera = null; codec = null; input = null; format = null; session = null; reader = null;
        Stamper st = stamper;
        stamper = null;
        if (cam != null) cam.close();
        if (sound != null) sound.finish();
        sound = null;
        finishSegment();
        soundFormat = null;
        soundQueue.clear();
        if (st != null) st.release();
        if (c != null) {
            try { c.stop(); } catch (IllegalStateException e) { Log.w(TAG, "encoder stop", e); }
            c.release();
        }
        if (s != null) s.release();
        if (r != null) r.close();
    }
}
