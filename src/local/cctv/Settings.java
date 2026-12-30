package local.cctv;

import android.content.Context;
import android.content.SharedPreferences;

/** Everything the user can change. Each choice has a short list of values; tapping a row moves to the next one. */
class Settings {
    static class Choice {
        final String title;
        private final String key;
        private final String[] labels;
        private final int[] values;
        private final int standard;

        Choice(String key, String title, String[] labels, int[] values, int standard) {
            this.key = key;
            this.title = title;
            this.labels = labels;
            this.values = values;
            this.standard = standard;
        }

        private int index(Context c) {
            int saved = prefs(c).getInt(key, standard);
            for (int i = 0; i < values.length; i++) if (values[i] == saved) return i;
            for (int i = 0; i < values.length; i++) if (values[i] == standard) return i;
            return 0;
        }

        int get(Context c) { return values[index(c)]; }
        boolean on(Context c) { return get(c) != 0; }
        String label(Context c) { return labels[index(c)]; }
        void next(Context c) { prefs(c).edit().putInt(key, values[(index(c) + 1) % values.length]).commit(); }
    }

    private static Choice onOff(String key, String title, boolean standard) {
        return new Choice(key, title, new String[]{"On", "Off"}, new int[]{1, 0}, standard ? 1 : 0);
    }

    private static Choice number(String key, String title, String unit, int standard, int... values) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = values[i] + " " + unit;
        return new Choice(key, title, labels, values, standard);
    }

    static final Choice
            CAMERA = new Choice("camera", "Camera", new String[]{"Back", "Front"}, new int[]{0, 1}, 0),
            HEIGHT = new Choice("height", "Video size", new String[]{"1080p", "720p", "480p"}, new int[]{1080, 720, 480}, 1080),
            FPS = number("fps", "Pictures per second when something moves", "", 10, 5, 10, 15),
            QUALITY = new Choice("quality", "Picture quality", new String[]{"Smaller files", "Normal", "Best"}, new int[]{35, 58, 100}, 58),
            FLIP = onOff("flip", "Turn picture upside down", false),
            CLIP_MINUTES = number("clip", "Clip length (minutes)", "", 2, 1, 2, 5),
            SHOW_NAME = onOff("showName", "Show camera name on video", true),
            SHOW_TIME = onOff("showTime", "Show date and time on video", true),
            SOUND = onOff("sound", "Record sound", true),
            CLEAR_VOICE = onOff("voice", "Make voices clearer", true),
            SAVE_STILL = onOff("saveStill", "Save space when nothing moves", true),
            SENSITIVITY = new Choice("sensitivity", "Movement sensitivity", new String[]{"Low", "Normal", "High"}, new int[]{0, 1, 2}, 1),
            HOLD_SECONDS = number("hold", "Stay at full rate after movement", "seconds", 10, 5, 10, 30, 60),
            PAUSE_DARK = onOff("pauseDark", "Pause when the view is black", true),
            LIGHT_CHECK = number("lightCheck", "Check for light every", "seconds", 15, 5, 15, 30, 60),
            KEEP_FREE_GB = number("keepFree", "Delete oldest clips when free space is below", "GB", 5, 1, 2, 5, 10),
            RESUME = onOff("resume", "Record again after a phone restart, even if it was stopped", false),
            WIFI_ONLY = onOff("wifiOnly", "Upload only on Wi-Fi", false);

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("cctv", Context.MODE_PRIVATE); }
    static SharedPreferences telegram(Context c) { return c.getSharedPreferences("telegram", Context.MODE_PRIVATE); }

    static String cameraName(Context c) { return prefs(c).getString("name", "My camera"); }
    static void setCameraName(Context c, String name) { prefs(c).edit().putString("name", name).commit(); }

    static boolean recording(Context c) { return prefs(c).getBoolean("enabled", false); }
    static void setRecording(Context c, boolean on) { prefs(c).edit().putBoolean("enabled", on).commit(); }
    static boolean usedBefore(Context c) { return prefs(c).contains("enabled"); }
}
