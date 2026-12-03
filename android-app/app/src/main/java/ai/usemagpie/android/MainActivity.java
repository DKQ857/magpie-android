// The app's window: the page `magpie web` serves, in a WebView.

package ai.usemagpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JsResult;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {

    private WebView web;
    private FrameLayout frame;
    private LinearLayout trouble;
    private TextView why;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean served;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        frame = new FrameLayout(this);
        setContentView(frame);

        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        // the page and the gateway are on this phone's loopback; nothing it
        // loads from outside should mix into it
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setUserAgentString(settings.getUserAgentString()
                + " magpie-android/" + BuildConfig.VERSION_NAME);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE); // the page is local
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setBackgroundColor(Color.WHITE);
        web.setWebViewClient(new LocalPage());
        web.setWebChromeClient(new Dialogs());
        frame.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildTrouble(); // the starting screen, and the one a failure leaves

        Core.startAsync(this);
        startGateway();
        waitForCore(0);

        // the notification the service runs under, on Android 13 and later
        if (!Core.notificationsAllowed(this)) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /**
     * The gateway outlives the window: an agent on the phone sends its
     * requests to 127.0.0.1:3425 while this app is in the background, and
     * Android keeps a process with a foreground service far longer than
     * one without.
     */
    private void startGateway() {
        Intent service = new Intent(this, GatewayService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(service);
        } else {
            startService(service);
        }
    }

    /** Polls the core's own answer instead of blocking the main thread on it. */
    private void waitForCore(int ticks) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        String link = Core.link();
        if (link != null) {
            if (!served) {
                served = true;
                show(link);
            }
            return;
        }
        if (Core.failure() != null) {
            showTrouble(Core.failure());
            return;
        }
        if (ticks * 300 >= 60000) {
            showTrouble(null);
            return;
        }
        ui.postDelayed(() -> waitForCore(ticks + 1), 300);
    }

    private void show(String link) {
        trouble.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        if (!TextUtils.equals(link, web.getUrl())) {
            web.loadUrl(link);
        }
        // once the page is up, ask our releases whether this build is the
        // newest; it returns at once when it checked less than six hours ago
        AppUpdate.check(this);
    }

    private void showTrouble(Throwable e) {
        web.setVisibility(View.GONE);
        trouble.setVisibility(View.VISIBLE);
        String message = e == null ? "magpie 还在启动，或者上一次启动没有成功。" : e.getMessage();
        why.setText(message == null ? e.toString() : message);
    }

    private void buildTrouble() {
        trouble = new LinearLayout(this);
        trouble.setOrientation(LinearLayout.VERTICAL);
        trouble.setGravity(Gravity.CENTER);
        trouble.setBackgroundColor(Color.WHITE);
        trouble.setPadding(dp(24), dp(24), dp(24), dp(24));

        TextView title = new TextView(this);
        title.setText("magpie");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTextColor(Color.rgb(17, 17, 17));
        title.setGravity(Gravity.CENTER);
        trouble.addView(title);

        why = new TextView(this);
        why.setText("正在启动…");
        why.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        why.setTextColor(Color.rgb(85, 85, 85));
        why.setGravity(Gravity.CENTER);
        why.setPadding(0, dp(12), 0, dp(20));
        trouble.addView(why);

        Button again = new Button(this);
        again.setText("重试");
        again.setOnClickListener(v -> {
            why.setText("正在启动…");
            trouble.setVisibility(View.GONE);
            served = false;
            Core.startAsync(MainActivity.this);
            startGateway();
            waitForCore(0);
        });
        trouble.addView(again);
    }

    private int dp(int value) {
        float density = getResources().getDisplayMetrics().density;
        return (int) (value * density + 0.5f);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Android may have taken the process's core down while the app was
        // away (and the page with it): start it again and reload
        if (!Core.ready()) {
            served = false;
            Core.startAsync(this);
            startGateway();
            waitForCore(0);
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) {
            ui.removeCallbacksAndMessages(null);
            if (web != null) {
                frame.removeView(web);
                web.destroy();
                web = null;
            }
            stopService(new Intent(this, GatewayService.class)); // its onDestroy drains
        }
        super.onDestroy();
    }

    /** Keeps the page's own addresses in the WebView, and sends anything else out. */
    private final class LocalPage extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return leave(request.getUrl());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return leave(Uri.parse(url));
        }

        private boolean leave(Uri uri) {
            if (uri == null) {
                return false;
            }
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (("http".equals(scheme) || "https".equals(scheme))
                    && ("127.0.0.1".equals(host) || "localhost".equals(host))) {
                return false; // the page and the gateway
            }
            if ("magpie".equals(scheme)) {
                return Core.open(MainActivity.this, uri);
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (ActivityNotFoundException e) {
                return true; // nothing can open it
            }
            return true;
        }

        @Override
        public void onReceivedError(WebView view, int code, String description, String failing) {
            if (failing != null && failing.startsWith("http://127.0.0.1")) {
                showTrouble(new IllegalStateException(description));
            }
        }
    }

    /** The page asks with alert() and confirm(): a WebView drops them without this. */
    private final class Dialogs extends WebChromeClient {

        @Override
        public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setPositiveButton("好", (d, w) -> result.confirm())
                    .setOnCancelListener(d -> result.cancel())
                    .show();
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setPositiveButton("确定", (d, w) -> result.confirm())
                    .setNegativeButton("取消", (d, w) -> result.cancel())
                    .setOnCancelListener(d -> result.cancel())
                    .show();
            return true;
        }
    }
}
