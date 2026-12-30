package local.cctv;

/**
 * Makes speech from the plain microphone mode easier to understand: removes rumble below voices, adds some
 * crispness, and evens out the volume so that quiet or distant voices are lifted and loud ones do not distort.
 */
class Voice {
    private static final double TARGET = 0.10, CEILING = 0.85, ROOM = 0.12, MAX_GAIN = 20, SILENCE = 0.0006;
    private static final double RISE_PER_SECOND = 4.0; // 12 dB a second

    private final int rate;
    private final Filter rumble, crisp;
    private double gain = 4, level;

    Voice(int rate) {
        this.rate = rate;
        rumble = Filter.highPass(rate, 75);
        crisp = Filter.highShelf(rate, 2200, 9);
    }

    void process(short[] pcm, int n) {
        double[] x = new double[n];
        double sum = 0, peak = 1e-9;
        for (int i = 0; i < n; i++) {
            x[i] = crisp.next(rumble.next(pcm[i] / 32768.0));
            sum += x[i] * x[i];
            peak = Math.max(peak, Math.abs(x[i]));
        }
        double seconds = (double) n / rate, loud = Math.sqrt(sum / n);
        level = Math.max(loud, level * Math.pow(0.15, seconds)); // follows speech, not the pauses between words
        double want = gain;
        if (level > SILENCE) want = Math.min(TARGET / level, MAX_GAIN);
        double next = want > gain ? Math.min(want, gain * Math.pow(RISE_PER_SECOND, seconds)) : want;
        next = Math.min(next, CEILING / peak);
        // Going down must happen before the loud part, going up can take the whole block.
        int ramp = next < gain ? Math.min(n, rate / 500) : n;
        for (int i = 0; i < n; i++) {
            double g = i < ramp ? gain + (next - gain) * i / ramp : next;
            double y = x[i] * g;
            if (Math.abs(y) > CEILING) y = Math.signum(y) * (CEILING + ROOM * Math.tanh((Math.abs(y) - CEILING) / ROOM));
            pcm[i] = (short) Math.round(y * 32767);
        }
        gain = next;
    }

    /** Standard second-order filter (RBJ audio cookbook). */
    private static class Filter {
        private final double b0, b1, b2, a1, a2;
        private double z1, z2;

        private Filter(double b0, double b1, double b2, double a0, double a1, double a2) {
            this.b0 = b0 / a0; this.b1 = b1 / a0; this.b2 = b2 / a0; this.a1 = a1 / a0; this.a2 = a2 / a0;
        }

        static Filter highPass(double rate, double hz) {
            double w = 2 * Math.PI * hz / rate, c = Math.cos(w), alpha = Math.sin(w) / Math.sqrt(2);
            return new Filter((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha);
        }

        static Filter highShelf(double rate, double hz, double db) {
            double a = Math.pow(10, db / 40), w = 2 * Math.PI * hz / rate, c = Math.cos(w);
            double s = 2 * Math.sqrt(a) * Math.sin(w) / Math.sqrt(2);
            return new Filter(a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s),
                    (a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s);
        }

        double next(double x) {
            double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }
}
