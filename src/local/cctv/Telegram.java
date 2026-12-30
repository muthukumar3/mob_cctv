package local.cctv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Short calls to the Telegram Bot API. Never log or show exception messages from here: the address contains the token.
 */
class Telegram {
    static final String API = "https://api.telegram.org";

    /** A problem with a message that is safe to show. */
    static class Problem extends Exception {
        Problem(String message) { super(message); }
    }

    static boolean looksLikeToken(String s) { return s.matches("\\d{6,}:[A-Za-z0-9_-]{30,}"); }

    static String botName(String token) throws Problem {
        return "@" + ((JSONObject) call(token, "getMe")).optString("username");
    }

    /** Chats that have recently been in contact with the bot, as id and name. */
    static Map<String, String> chats(String token) throws Problem {
        Map<String, String> found = new LinkedHashMap<>();
        JSONArray updates = (JSONArray) call(token, "getUpdates");
        for (int i = 0; i < updates.length(); i++) {
            JSONObject u = updates.optJSONObject(i);
            for (String kind : new String[]{"channel_post", "message", "my_chat_member"}) {
                JSONObject about = u.optJSONObject(kind);
                JSONObject chat = about == null ? null : about.optJSONObject("chat");
                if (chat == null) continue;
                String name = chat.optString("title");
                if (name.isEmpty()) name = "Private chat with " + chat.optString("first_name");
                found.put(chat.optString("id"), name);
            }
        }
        return found;
    }

    static void say(String token, String chat, String text) throws Problem {
        try {
            call(token, "sendMessage?chat_id=" + URLEncoder.encode(chat, "UTF-8") + "&text=" + URLEncoder.encode(text, "UTF-8"));
        } catch (IOException e) {
            throw new Problem("Could not send a test message.");
        }
    }

    private static Object call(String token, String method) throws Problem {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(API + "/bot" + token + "/" + method).openConnection();
            c.setConnectTimeout(15_000);
            c.setReadTimeout(20_000);
            int code = c.getResponseCode();
            JSONObject reply = new JSONObject(read(code < 400 ? c.getInputStream() : c.getErrorStream()));
            if (!reply.optBoolean("ok")) {
                throw new Problem(code == 401 || code == 404 ? "Telegram does not know this token. Check it and try again."
                        : "Telegram refused: " + reply.optString("description"));
            }
            return reply.get("result");
        } catch (Problem p) {
            throw p;
        } catch (Exception e) {
            throw new Problem("Could not reach Telegram. Check the internet connection.");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String read(InputStream in) throws IOException {
        if (in == null) return "{}";
        try (InputStream s = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = s.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }
}
