package local.cctv;

import android.app.Activity;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Small helpers for screens built in code. */
class Ui {
    static int dp(Activity a, int n) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, n, a.getResources().getDisplayMetrics()));
    }

    /**
     * A scrolling column with empty space below, so that every row can be scrolled to the top of the screen. That keeps
     * the app usable on old phones where part of the touch panel has stopped working.
     */
    static LinearLayout page(Activity a) {
        LinearLayout column = new LinearLayout(a);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(a, 16), dp(a, 36), dp(a, 16), a.getResources().getDisplayMetrics().heightPixels * 2 / 3);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(column);
        a.setContentView(scroll);
        return column;
    }

    static TextView text(Activity a, String s, int size) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(size);
        t.setPadding(0, dp(a, 8), 0, dp(a, 8));
        return t;
    }

    static Button button(Activity a, String s, View.OnClickListener onClick) {
        Button b = new Button(a);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(onClick);
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }
}
