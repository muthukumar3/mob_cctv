package local.cctv;

import java.nio.ByteBuffer;

/** Decides from small brightness images whether something is moving and whether the view is black. */
class Scene {
    static final int COLS = 40, ROWS = 30;
    private static final int DARK_LEVEL = 28, DARK_MAX_LIT_BLOCKS = 2;
    private static final float ADAPT = 0.1f;

    boolean motion, dark;
    int changedBlocks, litBlocks, brightest;
    private float[] background;
    private final int motionDiff, motionBlocks;

    /** Sensitivity: 0 low, 1 normal, 2 high. */
    Scene(int sensitivity) {
        motionDiff = new int[]{18, 12, 8}[sensitivity];
        motionBlocks = new int[]{8, 4, 3}[sensitivity];
    }

    /** Average brightness of each grid cell, sampling every second pixel. */
    static int[] blocks(ByteBuffer y, int width, int height, int rowStride, int pixelStride) {
        int[] out = new int[COLS * ROWS];
        for (int r = 0; r < ROWS; r++) {
            int y0 = r * height / ROWS, y1 = (r + 1) * height / ROWS;
            for (int c = 0; c < COLS; c++) {
                int x0 = c * width / COLS, x1 = (c + 1) * width / COLS, sum = 0, n = 0;
                for (int py = y0; py < y1; py += 2) {
                    for (int px = x0; px < x1; px += 2) {
                        sum += y.get(py * rowStride + px * pixelStride) & 0xff;
                        n++;
                    }
                }
                out[r * COLS + c] = sum / n;
            }
        }
        return out;
    }

    void update(int[] now) {
        litBlocks = 0;
        brightest = 0;
        for (int v : now) {
            if (v >= DARK_LEVEL) litBlocks++;
            brightest = Math.max(brightest, v);
        }
        dark = litBlocks <= DARK_MAX_LIT_BLOCKS;
        changedBlocks = 0;
        if (background == null) {
            background = new float[now.length];
            for (int i = 0; i < now.length; i++) background[i] = now[i];
        }
        // Remove the overall brightness shift so automatic exposure changes do not look like movement.
        float shift = 0;
        for (int i = 0; i < now.length; i++) shift += now[i] - background[i];
        shift /= now.length;
        for (int i = 0; i < now.length; i++) {
            float diff = now[i] - background[i];
            if (Math.abs(diff - shift) > motionDiff) changedBlocks++;
            background[i] += ADAPT * diff;
        }
        motion = changedBlocks >= motionBlocks;
    }
}
