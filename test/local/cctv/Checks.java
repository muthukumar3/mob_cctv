package local.cctv;

import java.nio.ByteBuffer;
import java.util.Random;

/** Checks for the parts that need no phone: movement, darkness and voice processing. Run with ./test.sh */
public class Checks {
    private static final int W = 320, H = 240, RATE = 24_000;
    private static final Random random = new Random(1);
    private static int failed;

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "ok    " : "FAIL  ") + what);
        if (!ok) failed++;
    }

    private static int[] picture(int brightness, int noise, int boxX, int boxSize) {
        ByteBuffer b = ByteBuffer.allocate(W * H);
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            boolean box = boxSize > 0 && x >= boxX && x < boxX + boxSize && y >= 100 && y < 100 + boxSize;
            int v = (box ? 230 : brightness) + (noise == 0 ? 0 : random.nextInt(2 * noise + 1) - noise);
            b.put(y * W + x, (byte) Math.max(0, Math.min(255, v)));
        }
        return Scene.blocks(b, W, H, W, 1);
    }

    private static double loudness(short[] s, int from) {
        double sum = 0;
        for (int i = from; i < s.length; i++) sum += (double) s[i] * s[i];
        return 20 * Math.log10(Math.sqrt(sum / (s.length - from)) / 32768 + 1e-9);
    }

    private static short[] voice(double level) {
        short[] s = new short[RATE / 1024 * 1024 * 6];
        for (int i = 0; i < s.length; i++) {
            double t = (double) i / RATE;
            double v = Math.sin(2 * Math.PI * 120 * t) + 0.7 * Math.sin(2 * Math.PI * 500 * t) + 0.4 * Math.sin(2 * Math.PI * 1500 * t);
            s[i] = (short) Math.max(-32768, Math.min(32767, v / 2.1 * level * 32767));
        }
        Voice p = new Voice(RATE);
        short[] block = new short[1024];
        for (int i = 0; i + 1024 <= s.length; i += 1024) {
            System.arraycopy(s, i, block, 0, 1024);
            p.process(block, 1024);
            System.arraycopy(block, 0, s, i, 1024);
        }
        return s;
    }

    public static void main(String[] args) {
        Scene s = new Scene(1);
        boolean moved = false;
        for (int i = 0; i < 30; i++) { s.update(picture(110, 10, 0, 0)); moved |= s.motion; }
        check("camera noise is not movement", !moved);
        check("a lit room is not dark", !s.dark);
        for (int i = 0; i < 30; i++) { s.update(picture(110 + i, 5, 0, 0)); moved |= s.motion; }
        check("slow exposure change is not movement", !moved);
        s.update(picture(139, 5, 60, 40));
        check("something new in view is movement", s.motion);
        for (int i = 0; i < 60; i++) s.update(picture(139, 5, 60, 40));
        check("it stops counting once it stays still", !s.motion);

        s = new Scene(1);
        s.update(picture(8, 6, 0, 0));
        check("a covered lens is dark", s.dark);
        s.update(picture(8, 6, 100, 40));
        check("a lamp in the dark is not dark", !s.dark);

        Scene low = new Scene(0), high = new Scene(2);
        low.update(picture(110, 0, 0, 0)); high.update(picture(110, 0, 0, 0));
        low.update(picture(110, 0, 60, 14)); high.update(picture(110, 0, 60, 14));
        check("high sensitivity sees a small thing that low ignores", high.motion && !low.motion);

        int settled = RATE * 4;
        double quiet = loudness(voice(0.01), settled), normal = loudness(voice(0.1), settled);
        short[] shout = voice(1.0);
        check("quiet voices are lifted (" + Math.round(quiet) + " dB)", quiet > -27);
        check("quiet and normal voices end up similar", Math.abs(quiet - normal) < 7);
        int peak = 0;
        for (short v : shout) peak = Math.max(peak, Math.abs(v));
        check("loud voices do not clip", peak < 32700);
        if (failed > 0) System.exit(1);
    }
}
