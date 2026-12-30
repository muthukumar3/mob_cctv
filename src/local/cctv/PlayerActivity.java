package local.cctv;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;
import java.io.File;
import java.util.List;

/** Plays one recording, then the next. Also opens videos for Gallery and Files. Controls stay in the upper half. */
public class PlayerActivity extends Activity {
    private VideoView video;
    private TextView title;
    private File clip;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Ui.dp(this, 36), 0, 0);
        title = new TextView(this);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        video = new VideoView(this);
        FrameLayout frame = new FrameLayout(this);
        frame.addView(video, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                getResources().getDisplayMetrics().widthPixels * 9 / 16));
        video.setMediaController(new MediaController(this));

        Uri uri = getIntent().getData();
        if (uri == null) { finish(); return; }
        if ("file".equals(uri.getScheme())) {
            File f = new File(uri.getPath());
            if (Clips.newestFirst().contains(f)) clip = f;
        }
        if (clip != null) {
            LinearLayout buttons = new LinearLayout(this);
            buttons.addView(button("Older", 1), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            buttons.addView(button("Newer", -1), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            root.addView(buttons);
            video.setOnCompletionListener(p -> move(-1));
            title.setText(Clips.title(clip));
        }
        setContentView(root);
        video.setVideoURI(uri);
        video.start();
    }

    private Button button(String text, int step) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> move(step));
        return b;
    }

    private void move(int step) {
        List<File> all = Clips.newestFirst();
        int i = all.indexOf(clip);
        if (i < 0 || i + step < 0 || i + step >= all.size()) return;
        clip = all.get(i + step);
        title.setText(Clips.title(clip));
        video.setVideoURI(Uri.fromFile(clip));
        video.start();
    }

    @Override protected void onStop() { video.pause(); super.onStop(); }
}
