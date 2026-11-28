package app.pitwall.led;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONObject;

import java.net.URLDecoder;
import java.net.URLEncoder;

/**
 * Shows F1's own sign-in page. After the user signs in, F1 sets a "login-session" cookie whose
 * data.subscriptionToken is the F1 TV access token. Only that token is stored (TokenStore);
 * the app never sees or keeps the password.
 */
public class LoginActivity extends Activity {

    private static final String LOGIN_URL = "https://account.formula1.com/#/en/login?redirect=";
    private static final String AFTER_LOGIN = "https://www.formula1.com/en.html";
    private static final int BG = Color.parseColor("#08090B");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private boolean done = false;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (done) return;
            check();
            handler.postDelayed(this, 1000);
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(14);
        bar.setPadding(pad, dp(10), dp(8), dp(10));

        TextView msg = new TextView(this);
        msg.setText("Sign in with your F1 TV account. Pit Wall keeps only the access token F1 gives back, never your password.");
        msg.setTextColor(Color.parseColor("#E9EBEE"));
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        bar.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setAllCaps(false);
        cancel.setTypeface(Typeface.DEFAULT_BOLD);
        cancel.setOnClickListener(v -> finishWith(RESULT_CANCELED));
        bar.addView(cancel);
        root.addView(bar);

        web = new WebView(this);
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        // F1's sign-in page treats embedded browsers like a normal mobile browser without the "wv" marker
        s.setUserAgentString(s.getUserAgentString().replace("; wv", ""));

        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) { check(); }
        });

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
                if (web.canGoBack()) web.goBack(); else finishWith(RESULT_CANCELED);
            });
        }

        try {
            web.loadUrl(LOGIN_URL + URLEncoder.encode(AFTER_LOGIN, "UTF-8"));
        } catch (Exception e) {
            web.loadUrl(LOGIN_URL);
        }
        handler.postDelayed(poll, 1500);
    }

    private void check() {
        if (done) return;
        String token = findToken();
        if (token != null) {
            TokenStore.save(this, token);
            finishWith(RESULT_OK);
        }
    }

    private String findToken() {
        CookieManager cm = CookieManager.getInstance();
        String[] hosts = {"https://www.formula1.com", "https://formula1.com", "https://account.formula1.com", "https://f1tv.formula1.com"};
        for (String h : hosts) {
            String all = cm.getCookie(h);
            if (all == null) continue;
            for (String part : all.split(";")) {
                String p = part.trim();
                if (!p.startsWith("login-session=")) continue;
                String value = p.substring("login-session=".length());
                for (int i = 0; i < 3 && value.contains("%"); i++) {
                    try { value = URLDecoder.decode(value, "UTF-8"); } catch (Exception ignored) { break; }
                }
                try {
                    JSONObject o = new JSONObject(value);
                    JSONObject data = o.optJSONObject("data");
                    String t = data != null ? data.optString("subscriptionToken", "") : o.optString("subscriptionToken", "");
                    if (!t.isEmpty()) return t;
                } catch (Exception ignored) { }
            }
        }
        return null;
    }

    private void finishWith(int result) {
        if (done) return;
        done = true;
        handler.removeCallbacks(poll);
        setResult(result);
        finish();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else finishWith(RESULT_CANCELED);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(poll);
        if (web != null) web.destroy();
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
