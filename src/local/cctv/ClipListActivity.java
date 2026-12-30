package local.cctv;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.io.File;
import java.util.List;
import java.util.Locale;

/** Newest recordings first. */
public class ClipListActivity extends Activity {
    private ListView list;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        list = new ListView(this);
        // Space at the end lets every row be scrolled to the top, for phones whose touch panel is partly broken.
        list.setPadding(Ui.dp(this, 8), Ui.dp(this, 36), Ui.dp(this, 8), getResources().getDisplayMetrics().heightPixels * 2 / 3);
        list.setClipToPadding(false);
        setContentView(list);
    }

    @Override protected void onResume() {
        super.onResume();
        List<File> clips = Clips.newestFirst();
        list.setAdapter(new ArrayAdapter<File>(this, android.R.layout.simple_list_item_1, clips) {
            @Override public View getView(int i, View old, ViewGroup parent) {
                TextView v = (TextView) super.getView(i, old, parent);
                File f = getItem(i);
                v.setText(String.format(Locale.US, "%s   (%.1f MB)", Clips.title(f), f.length() / 1e6));
                return v;
            }
        });
        list.setOnItemClickListener((p, v, i, id) ->
                startActivity(new Intent(this, PlayerActivity.class).setData(Uri.fromFile(clips.get(i)))));
    }
}
