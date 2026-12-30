package local.cctv;

import android.os.Environment;
import java.io.File;
import java.util.*;

/** Finds finished recordings. */
class Clips {
    static final String CLIP = "\\d{2}-\\d{2}-\\d{2}\\.mp4", DAY = "\\d{4}-\\d{2}-\\d{2}";

    static File root() { return new File(Environment.getExternalStorageDirectory(), "CCTV"); }

    static List<File> newestFirst() {
        List<File> all = new ArrayList<>();
        File[] days = root().listFiles((d, n) -> n.matches(DAY));
        if (days == null) return all;
        for (File day : days) {
            File[] clips = day.listFiles((d, n) -> n.matches(CLIP));
            if (clips != null) all.addAll(Arrays.asList(clips));
        }
        all.sort(Collections.reverseOrder());
        return all;
    }

    static String title(File clip) {
        return clip.getParentFile().getName() + "   " + clip.getName().replace(".mp4", "").replace('-', ':');
    }
}
