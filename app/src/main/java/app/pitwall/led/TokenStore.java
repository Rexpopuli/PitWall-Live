package app.pitwall.led;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/**
 * Keeps the F1 TV access token (never the password) in the app's private storage.
 * The token is a JWT that F1 issues after sign-in; it lasts about four to seven days.
 */
public final class TokenStore {
    private static final String PREFS = "f1tv";
    private static final String KEY = "subscriptionToken";

    private TokenStore() { }

    public static void save(Context c, String token) {
        prefs(c).edit().putString(KEY, token).apply();
    }

    public static void clear(Context c) {
        prefs(c).edit().remove(KEY).apply();
    }

    /** The token if it is still valid for at least a minute, otherwise null. */
    public static String valid(Context c) {
        String t = prefs(c).getString(KEY, null);
        if (t == null || t.isEmpty()) return null;
        long exp = expiryMillis(t);
        if (exp > 0 && exp < System.currentTimeMillis() + 60_000) return null;
        return t;
    }

    /** JSON for the page: {"signedIn":true,"exp":1700000000000} */
    public static String accountJson(Context c) {
        try {
            String t = prefs(c).getString(KEY, null);
            JSONObject o = new JSONObject();
            boolean ok = t != null && valid(c) != null;
            o.put("signedIn", ok);
            if (ok) o.put("exp", expiryMillis(t));
            return o.toString();
        } catch (Exception e) {
            return "{\"signedIn\":false}";
        }
    }

    static long expiryMillis(String jwt) {
        try {
            String[] parts = jwt.split("\\.");
            if (parts.length < 2) return 0;
            byte[] payload = Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            JSONObject o = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            return o.optLong("exp", 0) * 1000L;
        } catch (Exception e) {
            return 0;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
