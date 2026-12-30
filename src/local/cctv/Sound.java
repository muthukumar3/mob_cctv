package local.cctv;

import android.media.*;
import android.os.Handler;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Records the microphone as AAC on its own thread and hands each packet to the recorder's thread. */
class Sound extends Thread {
    interface Sink {
        void format(Sound from, MediaFormat f);
        void packet(Sound from, byte[] data, long ptsUs, int flags);
    }

    private static final int RATE = 24_000, BITRATE = 48_000, SAMPLES = 1024;

    private final Handler handler;
    private final Sink sink;
    private final boolean clearVoice;
    private volatile boolean stopped;
    volatile boolean failed;

    Sound(Handler handler, boolean clearVoice, Sink sink) {
        super("sound");
        this.handler = handler;
        this.sink = sink;
        this.clearVoice = clearVoice;
        start();
    }

    void finish() { stopped = true; }

    @Override public void run() {
        AudioRecord mic = null;
        MediaCodec codec = null;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            // The normal microphone mode cuts deep voices on some phones: on an Honor 9N, 25 dB below 300 Hz.
            mic = new AudioRecord(clearVoice ? MediaRecorder.AudioSource.VOICE_RECOGNITION : MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SAMPLES * 2 * 8));
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("microphone");
            MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, SAMPLES * 2);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            mic.startRecording();

            short[] pcm = new short[SAMPLES];
            Voice voice = new Voice(RATE);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long nextUs = -1;
            while (!stopped) {
                int n = mic.read(pcm, 0, pcm.length);
                if (n <= 0) throw new IllegalStateException("microphone read " + n);
                long lengthUs = n * 1_000_000L / RATE;
                long heardUs = System.nanoTime() / 1000 - lengthUs;
                // Count samples for even timing, but follow the clock if the two drift apart.
                if (nextUs < 0 || heardUs - nextUs > 150_000) nextUs = heardUs;
                if (clearVoice) voice.process(pcm, n);
                int in = codec.dequeueInputBuffer(100_000);
                if (in >= 0) {
                    ByteBuffer b = codec.getInputBuffer(in);
                    b.clear();
                    b.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, 0, n);
                    codec.queueInputBuffer(in, 0, n * 2, nextUs, 0);
                }
                nextUs += lengthUs;
                drain(codec, info);
            }
        } catch (Exception e) {
            failed = true;
            Log.w("CCTV", "No sound: " + e);
        } finally {
            if (mic != null) mic.release();
            if (codec != null) codec.release();
        }
    }

    private void drain(MediaCodec codec, MediaCodec.BufferInfo info) {
        for (int i; (i = codec.dequeueOutputBuffer(info, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER; ) {
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = codec.getOutputFormat();
                handler.post(() -> sink.format(this, f));
            } else if (i >= 0) {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    byte[] data = new byte[info.size];
                    ByteBuffer b = codec.getOutputBuffer(i);
                    b.position(info.offset);
                    b.get(data);
                    long pts = info.presentationTimeUs;
                    int flags = info.flags;
                    handler.post(() -> sink.packet(this, data, pts, flags));
                }
                codec.releaseOutputBuffer(i, false);
            }
        }
    }
}
