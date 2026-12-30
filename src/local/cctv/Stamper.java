package local.cctv;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.opengl.*;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Copies camera frames to the encoder with the date, time and camera name drawn on top. Use from one thread. */
class Stamper {
    private static final int TEXT_LINES = 24, MARGIN = 24;
    private static final String VERTEX =
            "attribute vec2 pos; attribute vec2 tex; varying vec2 uv;"
            + "void main() { gl_Position = vec4(pos, 0.0, 1.0); uv = tex; }";
    private static final String CAMERA_FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision mediump float; varying vec2 uv; uniform samplerExternalOES image;"
            + "void main() { gl_FragColor = texture2D(image, uv); }";
    private static final String LABEL_FRAGMENT =
            "precision mediump float; varying vec2 uv; uniform sampler2D image;"
            + "void main() { gl_FragColor = texture2D(image, uv); }";

    final SurfaceTexture frames;
    final Surface cameraTarget;
    private final int width, height;
    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface window;
    private final int cameraProgram, labelProgram, cameraTexture;
    private final Label time, name;
    private final SimpleDateFormat clock = new SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.US);
    private String shownTime = "";
    private final boolean showTime, flip;

    /** An empty camera name is not drawn. Flip turns the picture by half a turn, for a phone mounted upside down. */
    Stamper(Surface encoder, int width, int height, String cameraName, boolean showTime, boolean flip) {
        this.showTime = showTime;
        this.flip = flip;
        this.width = width;
        this.height = height;
        time = new Label(height / TEXT_LINES);
        name = new Label(height / TEXT_LINES);
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        check(EGL14.eglInitialize(display, v, 0, v, 1), "initialize");
        int[] want = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE};
        EGLConfig[] config = new EGLConfig[1];
        check(EGL14.eglChooseConfig(display, want, 0, config, 0, 1, v, 0) && v[0] > 0, "config");
        context = EGL14.eglCreateContext(display, config[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        window = EGL14.eglCreateWindowSurface(display, config[0], encoder, new int[]{EGL14.EGL_NONE}, 0);
        check(EGL14.eglMakeCurrent(display, window, window, context), "make current");
        cameraProgram = program(CAMERA_FRAGMENT);
        labelProgram = program(LABEL_FRAGMENT);
        cameraTexture = texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
        frames = new SurfaceTexture(cameraTexture);
        frames.setDefaultBufferSize(width, height);
        cameraTarget = new Surface(frames);
        if (!cameraName.isEmpty()) name.set(cameraName, width - 2 * MARGIN);
    }

    /** Draws the frame last taken with frames.updateTexImage() and sends it to the encoder. */
    void draw() {
        String now = clock.format(new Date());
        if (showTime && !now.equals(shownTime)) {
            time.set(now, width - 2 * MARGIN);
            shownTime = now;
        }
        GLES20.glViewport(0, 0, width, height);
        GLES20.glDisable(GLES20.GL_BLEND);
        // The texture's own matrix is ignored on purpose: it turns the picture for a phone held upright,
        // while the recording is landscape.
        quad(cameraProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture, 0, 0, width, height, flip);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        if (time.texture != 0) {
            quad(labelProgram, GLES20.GL_TEXTURE_2D, time.texture, MARGIN, MARGIN, time.w, time.h, false);
        }
        if (name.texture != 0) {
            quad(labelProgram, GLES20.GL_TEXTURE_2D, name.texture,
                    width - MARGIN - name.w, height - MARGIN - name.h, name.w, name.h, false);
        }
        EGLExt.eglPresentationTimeANDROID(display, window, soundClock(frames.getTimestamp()));
        check(EGL14.eglSwapBuffers(display, window), "swap");
    }

    /** Camera times may count sleep time; the sound uses System.nanoTime(), so convert to that to stay in step. */
    private static long soundClock(long cameraNs) {
        long mono = System.nanoTime(), boot = android.os.SystemClock.elapsedRealtimeNanos();
        return Math.abs(boot - cameraNs) < Math.abs(mono - cameraNs) ? cameraNs - (boot - mono) : cameraNs;
    }

    void release() {
        cameraTarget.release();
        frames.release();
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        EGL14.eglDestroySurface(display, window);
        EGL14.eglDestroyContext(display, context);
        EGL14.eglReleaseThread();
    }

    /** Draws a texture into a rectangle given in pixels from the top left. */
    private void quad(int program, int target, int texture, int x, int y, int w, int h, boolean flip) {
        float l = 2f * x / width - 1, r = 2f * (x + w) / width - 1;
        float t = 1 - 2f * y / height, b = 1 - 2f * (y + h) / height;
        FloatBuffer points = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        float p = flip ? 1 : 0, q = 1 - p;
        points.put(new float[]{l, t, p, p, r, t, q, p, l, b, p, q, r, b, q, q});
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(target, texture);
        int pos = GLES20.glGetAttribLocation(program, "pos"), tex = GLES20.glGetAttribLocation(program, "tex");
        points.position(0);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, points);
        GLES20.glEnableVertexAttribArray(pos);
        points.position(2);
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, points);
        GLES20.glEnableVertexAttribArray(tex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static int texture(int target) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(target, id[0]);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return id[0];
    }

    private static int program(String fragment) {
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, VERTEX));
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment));
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        check(ok[0] == GLES20.GL_TRUE, "link " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    private static int shader(int type, String source) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, source);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        check(ok[0] == GLES20.GL_TRUE, "shader " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new IllegalStateException("graphics: " + what + " 0x" + Integer.toHexString(EGL14.eglGetError()));
    }

    /** White text with a black outline, readable on any background. */
    private static class Label {
        final int size;
        int texture, w, h;

        Label(int size) { this.size = size; }

        void set(String text, int maxWidth) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTextSize(size);
            p.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            if (p.measureText(text) > maxWidth - 12) p.setTextSize(size * (maxWidth - 12) / p.measureText(text));
            Paint.FontMetrics m = p.getFontMetrics();
            w = (int) Math.ceil(p.measureText(text)) + 12;
            h = (int) Math.ceil(m.descent - m.ascent) + 12;
            Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(image);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(7);
            p.setColor(Color.BLACK);
            c.drawText(text, 6, 6 - m.ascent, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.WHITE);
            c.drawText(text, 6, 6 - m.ascent, p);
            if (texture == 0) texture = texture(GLES20.GL_TEXTURE_2D);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, image, 0);
            image.recycle();
        }

        private static int texture(int target) { return Stamper.texture(target); }
    }
}
