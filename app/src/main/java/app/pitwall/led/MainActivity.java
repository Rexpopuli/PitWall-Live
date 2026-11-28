package app.pitwall.led;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

/**
 * Pit Wall Live (personal edition): the LED race display with live timing from F1's feed.
 * The page (assets/index.html) does all drawing; this activity hosts it, runs the native
 * live-timing client and handles F1 TV sign-in.
 */
public class MainActivity extends Activity implements LiveClient.Listener {

    private static final String START_URL = "https://appassets.androidplatform.net/assets/index.html";
    private static final int BLACK = Color.parseColor("#08090B");
    private static final int REQ_LOGIN = 42;

    private WebView web;
    private FrameLayout root;
    private boolean displayMode = false;
    private LiveClient live;
    private boolean liveWanted = false;
    private OnBackInvokedCallback backCallback;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.getDecorView().setBackgroundColor(BLACK);

        root = new FrameLayout(this);
        root.setBackgroundColor(BLACK);
        web = new WebView(this);
        web.setBackgroundColor(BLACK);
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);

        // Android 15+ draws edge to edge: keep the page clear of the system bars and camera cut-out.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l = 0, t = 0, r = 0, b = 0;
            if (!displayMode) {
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    l = i.left; t = i.top; r = i.right; b = i.bottom;
                } else {
                    l = insets.getSystemWindowInsetLeft(); t = insets.getSystemWindowInsetTop();
                    r = insets.getSystemWindowInsetRight(); b = insets.getSystemWindowInsetBottom();
                }
            }
            v.setPadding(l, t, r, b);
            return insets;
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " PitWallLive/2.0");

        web.addJavascriptInterface(new Bridge(), "PitWallAndroid");

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("appassets.androidplatform.net".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });

        live = new LiveClient(this);

        // Back: leave display mode first, then close the app. Android 13+ uses the back-callback API
        // (required for apps that target Android 16, where onBackPressed is no longer called).
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(START_URL);
    }

    /* ---------------- bridge called from the page ---------------- */
    private class Bridge {
        @JavascriptInterface
        public void setDisplayMode(final boolean on) { runOnUiThread(() -> applyDisplayMode(on)); }

        @JavascriptInterface
        public void liveConnect() {
            runOnUiThread(() -> { liveWanted = true; live.connect(TokenStore.valid(MainActivity.this)); });
        }

        @JavascriptInterface
        public void liveDisconnect() {
            runOnUiThread(() -> { liveWanted = false; live.disconnect(); });
        }

        @JavascriptInterface
        public void f1tvSignIn() {
            runOnUiThread(() -> startActivityForResult(new Intent(MainActivity.this, LoginActivity.class), REQ_LOGIN));
        }

        @JavascriptInterface
        public void f1tvSignOut() {
            runOnUiThread(() -> {
                TokenStore.clear(MainActivity.this);
                CookieManager.getInstance().removeAllCookies(null);
                pushAccount();
                if (liveWanted) live.connect(null);
            });
        }

        @JavascriptInterface
        public String f1tvAccount() { return TokenStore.accountJson(MainActivity.this); }
    }

    @SuppressWarnings("deprecation")
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN) {
            pushAccount();
            if (resultCode == RESULT_OK && liveWanted) live.connect(TokenStore.valid(this));
        }
    }

    private void pushAccount() {
        js("window.LiveFeed&&LiveFeed.onAccount(" + JSONObject.quote(TokenStore.accountJson(this)) + ")");
    }

    /* ---------------- live feed -> page ---------------- */
    @Override
    public void onFeed(String topic, String json, String timestamp, boolean initial) {
        js("window.LiveFeed&&LiveFeed.onMessage(" + JSONObject.quote(topic) + "," + json + ","
                + (timestamp == null ? "null" : JSONObject.quote(timestamp)) + "," + initial + ")");
    }

    @Override
    public void onStatus(String status, String detail) {
        if ("auth-failed".equals(status)) {
            // keep the stored token so the page can say it was refused; the user can sign in again
        }
        js("window.LiveFeed&&LiveFeed.onStatus(" + JSONObject.quote(status) + "," + (detail == null ? "null" : JSONObject.quote(detail)) + ")");
    }

    private void js(final String code) {
        if (web == null) return;
        web.post(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    /* ---------------- display mode ---------------- */
    @SuppressWarnings("deprecation")
    private void applyDisplayMode(boolean on) {
        displayMode = on;
        setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                if (on) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    c.show(WindowInsets.Type.systemBars());
                }
            }
        } else {
            View d = w.getDecorView();
            d.setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                      | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    : View.SYSTEM_UI_FLAG_VISIBLE);
        }
        root.requestApplyInsets();
    }

    private void handleBack() {
        web.evaluateJavascript("(window.__pwBack && window.__pwBack()) ? 'yes' : 'no'", result -> {
            if (result == null || !result.contains("yes")) finish();
        });
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        // Android 12 and older
        handleBack();
    }

    /* ---------------- lifecycle ---------------- */
    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (liveWanted && !live.isWanted()) live.connect(TokenStore.valid(this));
    }

    @Override
    protected void onStop() {
        // Drop the connection while the app is in the background; it reconnects on return.
        if (live.isWanted()) live.disconnect();
        super.onStop();
    }

    @Override
    protected void onPause() { super.onPause(); web.onPause(); }

    @Override
    protected void onResume() { super.onResume(); web.onResume(); }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        live.shutdown();
        if (web != null) { web.stopLoading(); web.destroy(); web = null; }
        super.onDestroy();
    }
}
