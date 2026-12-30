package local.cctv;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Map;

/** Tap a row to change it. There are no pop-ups, so nothing opens in a part of the screen that cannot be touched. */
public class SettingsActivity extends Activity {
    private LinearLayout page, found;
    private EditText name, token;
    private TextView connection;
    private boolean changed;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        page = Ui.page(this);
        page.addView(Ui.text(this, "Settings", 24));
        page.addView(Ui.text(this, "Tap a line to change it. Changes start when you leave this screen.", 14));

        heading("Picture");
        page.addView(Ui.text(this, "Camera name", 16));
        name = input(Settings.cameraName(this), InputType.TYPE_CLASS_TEXT);
        page.addView(name);
        rows(Settings.SHOW_NAME, Settings.SHOW_TIME, Settings.CAMERA, Settings.HEIGHT, Settings.QUALITY,
                Settings.FPS, Settings.FLIP);
        heading("Sound");
        rows(Settings.SOUND, Settings.CLEAR_VOICE);
        heading("Saving space and power");
        rows(Settings.SAVE_STILL, Settings.SENSITIVITY, Settings.HOLD_SECONDS, Settings.PAUSE_DARK, Settings.LIGHT_CHECK);
        heading("Storage and restart");
        rows(Settings.CLIP_MINUTES, Settings.KEEP_FREE_GB, Settings.RESUME);

        heading("Upload to Telegram");
        page.addView(Ui.text(this, "Clips are deleted from this phone after Telegram has confirmed them.\n\n"
                + "1. In Telegram, message @BotFather and create a bot to get a token.\n"
                + "2. Make the bot an admin of your private channel.\n"
                + "3. Post a new message in the channel.\n"
                + "4. Enter the token here and find the channel.", 14));
        connection = Ui.text(this, "", 16);
        page.addView(connection);
        token = input("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setHint("Bot token");
        page.addView(token);
        page.addView(Ui.button(this, "Find my channel", v -> findChats()));
        found = new LinearLayout(this);
        found.setOrientation(LinearLayout.VERTICAL);
        page.addView(found);
        rows(Settings.WIFI_ONLY);
        page.addView(Ui.button(this, "Disconnect Telegram", v -> {
            Settings.telegram(this).edit().remove("token").remove("chat").remove("title").commit();
            showConnection(null);
        }));
        showConnection(null);
    }

    private void heading(String s) {
        TextView t = Ui.text(this, s, 20);
        t.setPadding(0, Ui.dp(this, 28), 0, Ui.dp(this, 4));
        page.addView(t);
    }

    private EditText input(String value, int type) {
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        e.setSingleLine(true);
        if ((type & InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0) {
            e.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        }
        return e;
    }

    private void rows(Settings.Choice... choices) {
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        for (Settings.Choice c : choices) {
            TextView row = Ui.text(this, "", 16);
            row.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
            row.setBackgroundResource(ripple.resourceId);
            row.setText(c.title + ":  " + c.label(this));
            row.setOnClickListener(v -> {
                c.next(this);
                row.setText(c.title + ":  " + c.label(this));
                changed = true;
            });
            page.addView(row);
        }
    }

    private void showConnection(String message) {
        SharedPreferences p = Settings.telegram(this);
        connection.setText(message != null ? message : p.contains("chat")
                ? "Connected to: " + p.getString("title", "your chat") : "Not connected");
    }

    private void findChats() {
        String typed = token.getText().toString().trim();
        String use = typed.isEmpty() ? Settings.telegram(this).getString("token", "") : typed;
        found.removeAllViews();
        if (!Telegram.looksLikeToken(use)) {
            showConnection("That does not look like a bot token. It should look like 123456789:ABC...");
            return;
        }
        showConnection("Asking Telegram...");
        new Thread(() -> {
            try {
                String bot = Telegram.botName(use);
                Map<String, String> chats = Telegram.chats(use);
                runOnUiThread(() -> offer(use, bot, chats));
            } catch (Telegram.Problem e) {
                runOnUiThread(() -> showConnection(e.getMessage()));
            }
        }).start();
    }

    private void offer(String use, String bot, Map<String, String> chats) {
        if (chats.isEmpty()) {
            showConnection("The bot " + bot + " works, but it has not seen your channel yet. Make it an admin, post a new "
                    + "message there, then try again.");
            return;
        }
        showConnection("The bot " + bot + " works. Tap where the clips should go:");
        chats.forEach((id, title) -> found.addView(Ui.button(this, title, v -> connect(use, id, title))));
    }

    private void connect(String use, String chat, String title) {
        found.removeAllViews();
        showConnection("Sending a test message...");
        String text = Settings.cameraName(this) + " is connected.";
        new Thread(() -> {
            try {
                Telegram.say(use, chat, text);
                Settings.telegram(this).edit().putString("token", use).putString("chat", chat).putString("title", title).commit();
                runOnUiThread(() -> {
                    token.setText("");
                    showConnection(null);
                });
            } catch (Telegram.Problem e) {
                runOnUiThread(() -> showConnection(e.getMessage()));
            }
        }).start();
    }

    @Override protected void onPause() {
        String typed = name.getText().toString().trim();
        if (!typed.equals(Settings.cameraName(this))) {
            Settings.setCameraName(this, typed);
            changed = true;
        }
        if (changed) RecorderService.reload(this);
        changed = false;
        super.onPause();
    }
}
