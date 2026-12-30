package local.cctv;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.util.Log;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;

/**
 * Sends finished clips to a Telegram channel, oldest first, and deletes each one only after Telegram has
 * confirmed a file of the same size. The clips still on the phone are the list of pending uploads.
 * Never log exception messages or addresses here: they can contain the bot token.
 */
class Uploader extends Thread {
    private static final String TAG = "CCTV";
    private static final long IDLE_MS = 20_000, MIN_GAP_MS = 3_500, MAX_BACKOFF_MS = 15 * 60_000,
            NETWORK_RETRY_MS = 15_000, STALL_MS = 45_000;
    private static final long MAX_BYTES = 50_000_000;

    static volatile String status = "Telegram: not set up";

    private final Context context;
    private final SharedPreferences prefs;
    private volatile boolean stopped;
    private volatile HttpURLConnection active;
    private volatile long lastProgressMs;
    private volatile boolean sending;
    private final Object bell = new Object();
    private boolean rung;
    private String lastSent = "";
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        private Network current;
        @Override public void onAvailable(Network n) {
            // An upload begun on the old network would hang there, so start it again on the new one.
            if (current != null && !current.equals(n)) dropConnection();
            current = n;
        }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
            if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) ring();
        }
        @Override public void onLost(Network n) { dropConnection(); }
    };

    Uploader(Context c) {
        super("uploader");
        context = c.getApplicationContext();
        prefs = Settings.telegram(context);
    }

    void shutdown() {
        stopped = true;
        context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        ring();
        dropConnection();
    }

    private void dropConnection() {
        HttpURLConnection c = active;
        if (c != null) new Thread(c::disconnect).start();
    }

    /** Called regularly: gives up on an upload that has stopped moving, so that it is retried. */
    void checkStall() {
        if (sending && SystemClock.elapsedRealtime() - lastProgressMs > STALL_MS) {
            Log.w(TAG, "Upload stalled, reconnecting");
            lastProgressMs = SystemClock.elapsedRealtime();
            dropConnection();
        }
    }

    /** Ends a pause early, for example when the internet is back. */
    private void ring() {
        synchronized (bell) { rung = true; bell.notifyAll(); }
    }

    private void pause(long ms) throws InterruptedException {
        long end = SystemClock.elapsedRealtime() + ms;
        synchronized (bell) {
            for (long left; !rung && (left = end - SystemClock.elapsedRealtime()) > 0; ) bell.wait(left);
            rung = false;
        }
    }

    @Override public void run() {
        context.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
        long backoff = 0;
        while (!stopped) {
            try {
                File clip = nextClip();
                if (!prefs.contains("token") || !prefs.contains("chat")) {
                    status = "Telegram: not set up";
                } else if (clip == null) {
                    show(online() ? "connected, all uploaded" : "no internet");
                } else if (!online()) {
                    show(Settings.WIFI_ONLY.on(context) ? "waiting for Wi-Fi" : "no internet, will continue by itself");
                } else {
                    long wait = send(clip);
                    if (wait == 0) {
                        backoff = 0;
                        sleep(MIN_GAP_MS); // Telegram allows bots about 20 messages a minute in one chat
                        continue;
                    }
                    if (wait > 0) {
                        sleep(wait); // Telegram asked for this pause, so do not cut it short
                    } else if (wait == SKIPPED) {
                        backoff = 0;
                    } else if (wait == NETWORK_PROBLEM) {
                        backoff = 0;
                        pause(NETWORK_RETRY_MS);
                    } else {
                        backoff = Math.min(Math.max(30_000, backoff * 2), MAX_BACKOFF_MS);
                        sleep(backoff);
                    }
                    continue;
                }
                pause(IDLE_MS);
            } catch (InterruptedException e) {
                // shutdown() was called, or the loop simply checks again
            } catch (Exception e) {
                Log.w(TAG, "Uploader: " + e.getClass().getSimpleName());
                try { sleep(IDLE_MS); } catch (InterruptedException ignored) { }
            }
        }
    }

    private void show(String what) {
        status = "Telegram: " + what + "\n" + Clips.newestFirst().size() + " pending, "
                + prefs.getInt("sent", 0) + " uploaded ("
                + prefs.getLong("sentBytes", 0) / 1_000_000 + " MB)" + lastSent;
    }

    private File nextClip() {
        List<File> all = Clips.newestFirst();
        for (int i = all.size() - 1; i >= 0; i--) {
            long size = all.get(i).length();
            if (size > 0 && size < MAX_BYTES) return all.get(i);
        }
        return null;
    }

    private boolean online() {
        ConnectivityManager m = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities n = m.getNetworkCapabilities(m.getActiveNetwork());
        return n != null && (!Settings.WIFI_ONLY.on(context) || n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private static final long REFUSED = -1, NETWORK_PROBLEM = -2, SKIPPED = -3;

    /** Returns 0 when sent, a wait in ms when Telegram asks for one, or one of the two codes above. */
    private long send(File clip) {
        String when = clip.getParentFile().getName() + "_" + clip.getName();
        long size = clip.length();
        String mark = "----cctv" + UUID.randomUUID();
        byte[] head = (field(mark, "chat_id", prefs.getString("chat", ""))
                + field(mark, "caption", Clips.title(clip).replaceAll(" +", " "))
                + field(mark, "supports_streaming", "true")
                + field(mark, "disable_notification", "true")
                + sizeFields(mark, clip)
                + "--" + mark + "\r\nContent-Disposition: form-data; name=\"video\"; filename=\"" + when
                + "\"\r\nContent-Type: video/mp4\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + mark + "--\r\n").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(Telegram.API + "/bot" + prefs.getString("token", "") + "/sendVideo").openConnection();
            active = c;
            c.setConnectTimeout(30_000);
            c.setReadTimeout(120_000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + mark);
            c.setFixedLengthStreamingMode(head.length + size + tail.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(head);
                byte[] buf = new byte[32 * 1024];
                long done = 0;
                int shown = -1;
                lastProgressMs = SystemClock.elapsedRealtime();
                sending = true;
                try (InputStream in = new FileInputStream(clip)) {
                    for (int n; (n = in.read(buf)) > 0; ) {
                        if (!clip.exists()) throw new FileNotFoundException(); // deleted by hand: do not send it
                        out.write(buf, 0, n);
                        done += n;
                        lastProgressMs = SystemClock.elapsedRealtime();
                        int percent = (int) (done * 100 / size);
                        if (percent / 10 != shown) {
                            shown = percent / 10;
                            show("connected, uploading " + clip.getName() + " " + percent + "%");
                        }
                    }
                }
                if (!clip.exists()) throw new FileNotFoundException();
                out.write(tail);
            } finally {
                sending = false; // waiting for the answer has its own time limit
            }
            int code = c.getResponseCode();
            JSONObject reply = new JSONObject(Telegram.read(code < 400 ? c.getInputStream() : c.getErrorStream()));
            if (code == 200 && reply.optBoolean("ok")) {
                if (confirmedSize(reply.getJSONObject("result")) != size) {
                    Log.w(TAG, "Kept " + when + ": Telegram confirmed a different size");
                    show("size mismatch, will retry");
                    return REFUSED;
                }
                lastSent = "\nLast upload " + new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new Date());
                prefs.edit().putInt("sent", prefs.getInt("sent", 0) + 1)
                        .putLong("sentBytes", prefs.getLong("sentBytes", 0) + size).commit();
                boolean gone = clip.delete() || !clip.exists();
                clip.getParentFile().delete(); // succeeds only when empty
                android.media.MediaScannerConnection.scanFile(context, new String[]{clip.getPath()}, null, null);
                Log.i(TAG, "Uploaded " + when + (gone ? " and deleted it" : " but could not delete it"));
                return gone ? 0 : REFUSED;
            }
            JSONObject extra = reply.optJSONObject("parameters");
            int after = extra == null ? 0 : extra.optInt("retry_after");
            Log.w(TAG, "Telegram refused " + when + ": " + code + " " + reply.optString("description"));
            show("refused (" + code + "), will retry");
            return after > 0 ? (after + 1) * 1000L : REFUSED;
        } catch (FileNotFoundException e) {
            Log.i(TAG, "Skipped " + when + ": it was deleted on the phone");
            return SKIPPED;
        } catch (Exception e) {
            Log.w(TAG, "Upload of " + when + " failed: " + e.getClass().getSimpleName());
            show("connection dropped, trying again");
            return NETWORK_PROBLEM;
        } finally {
            active = null;
            if (c != null) c.disconnect();
        }
    }

    /** Telegram may file a silent video under a different kind, so look at each. */
    private static long confirmedSize(JSONObject message) {
        for (String kind : new String[]{"video", "document", "animation"}) {
            JSONObject o = message.optJSONObject(kind);
            if (o != null) return o.optLong("file_size", -1);
        }
        return -1;
    }

    /** Telegram shows the right shape before the video is opened if it is told the size. */
    private static String sizeFields(String mark, File clip) {
        android.media.MediaMetadataRetriever m = new android.media.MediaMetadataRetriever();
        try {
            m.setDataSource(clip.getPath());
            return field(mark, "width", m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                    + field(mark, "height", m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
        } catch (RuntimeException e) {
            return "";
        } finally {
            try { m.release(); } catch (Exception ignored) { }
        }
    }

    private static String field(String mark, String name, String value) {
        return "--" + mark + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }
}
