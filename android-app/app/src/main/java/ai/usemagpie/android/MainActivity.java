// The app's window: the page `magpie web` serves, in a WebView.

package ai.usemagpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.PowerManager;
import android.provider.Settings;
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
    private Dialogs chrome;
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
        // The page opens a provider's sign-in page in a new window
        // (window.open, as magpie web does). Without these a WebView answers
        // window.open with null, so the sign-in sheet sits there saying the
        // browser blocked it and nothing ever opens: on a phone that reads as
        // "signing in doesn't work". onCreateWindow below hands the address to
        // a real browser, which is also what providers that refuse a WebView
        // (Google's "disallowed_useragent", most passport pages) want.
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setUserAgentString(settings.getUserAgentString()
                + " magpie-android/" + BuildConfig.VERSION_NAME);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE); // the page is local
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setBackgroundColor(Color.WHITE);
        web.setWebViewClient(new LocalPage());
        chrome = new Dialogs();
        web.setWebChromeClient(chrome);
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true); // chrome://inspect
        }
        frame.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildTrouble(); // the starting screen, and the one a failure leaves

        // both before the core reads anything: a start that finds no settings
        // at all takes the newest copy back, then a copy is refreshed daily
        DataBackup.restoreIfMissing(this);
        DataBackup.maybeSnapshot(this);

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
        askToStay();
    }

    /**
     * Asks once to be left out of battery optimisation.
     *
     * The gateway answers agents on this phone, not the screen: Android
     * freezes a backgrounded app (and a frozen process answers nothing), and
     * the phone's own battery manager is stricter still. A foreground
     * service is what keeps the process out of that freeze; this exemption
     * is what keeps it out of the vendor's deeper one.
     */
    private void askToStay() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        PowerManager power = getSystemService(PowerManager.class);
        if (power == null || power.isIgnoringBatteryOptimizations(getPackageName())) {
            return;
        }
        SharedPreferences prefs = getSharedPreferences("magpie", MODE_PRIVATE);
        if (prefs.getBoolean("battery-asked", false)) {
            return;
        }
        prefs.edit().putBoolean("battery-asked", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("让网关在后台活着")
                .setMessage("安卓会在切后台、息屏一阵之后冻结应用。冻结的进程不处理任何请求，别的 App 打 127.0.0.1:3425 就会一直等。\n\n"
                        + "下一步在系统里允许 magpie「不受电池优化限制」。vivo / iQOO 还要自己再开两个开关：设置 › 电池 › 后台高耗电 里允许 magpie，设置 › 应用管理 › 权限管理 › 自启动 里打开 magpie。")
                .setPositiveButton("去设置", (d, w) -> {
                    Intent ask = new Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName()));
                    try {
                        startActivity(ask);
                    } catch (ActivityNotFoundException e) {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    }
                })
                .setNegativeButton("以后", null)
                .show();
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

    /**
     * Hands a link to whatever opens it — the browser for a sign-in page, the
     * app for weixin:// and the like — or, when the phone has nothing that
     * will, copies it and says where it went. A link that goes nowhere at all
     * is what a sign-in looks like when it "isn't supported" on a phone.
     */
    private boolean out(Uri uri) {
        if (uri == null) {
            return true;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            ClipboardManager clip = getSystemService(ClipboardManager.class);
            if (clip != null) {
                clip.setPrimaryClip(ClipData.newPlainText("magpie", uri.toString()));
            }
            new AlertDialog.Builder(this)
                    .setTitle("打不开浏览器")
                    .setMessage("链接已经复制，粘到浏览器地址栏里打开：\n\n" + uri)
                    .setPositiveButton("好", null)
                    .show();
        }
        return true;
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
            if (chrome != null) {
                chrome.closePopup();
            }
            if (web != null) {
                frame.removeView(web);
                web.destroy();
                web = null;
            }
            // The gateway is not the window's: an agent that sends to
            // 127.0.0.1:3425 keeps being served after the task is swiped
            // away, and the notification's own "停止" is what ends it.
            // Stopping it here is what used to leave a phone whose window
            // was gone with a gateway that never came back.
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
            return out(uri);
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

        /**
         * window.open, from the page: a provider's sign-in page, or a link the
         * page sends out. The new window a WebView would make is a bare
         * WebView with no chrome, no password manager and a user agent most
         * sign-in pages refuse; a throwaway one catches the address and a real
         * browser opens it instead. That browser signs in on this phone, and
         * the provider's redirect to 127.0.0.1:&lt;port&gt;/auth/callback lands
         * back in the core, which has been listening all along.
         */
        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                      Message resultMsg) {
            closePopup();
            final WebView popup = new WebView(MainActivity.this);
            this.popup = popup;
            popup.setLayoutParams(new FrameLayout.LayoutParams(1, 1));
            popup.setVisibility(View.INVISIBLE);
            frame.addView(popup);
            popup.setWebViewClient(new WebViewClient() {
                private boolean hand(String url) {
                    Uri uri = url == null ? null : Uri.parse(url);
                    if (uri == null || "about".equals(uri.getScheme())) {
                        return false;
                    }
                    closePopup();
                    out(uri);
                    return true;
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                    return hand(request.getUrl().toString());
                }

                @SuppressWarnings("deprecation")
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, String url) {
                    return hand(url);
                }

                @Override
                public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                    // a popup that began loading before its first URL was
                    // offered to shouldOverrideUrlLoading
                    if (url != null && (url.startsWith("http://") || url.startsWith("https://"))
                            && !url.startsWith("http://127.0.0.1")
                            && !url.startsWith("http://localhost")) {
                        v.stopLoading();
                        hand(url);
                    }
                }
            });
            WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(popup);
            resultMsg.sendToTarget();
            // a window.open that never names a page would leave an invisible
            // WebView behind; nothing is ever shown from it
            ui.postDelayed(this::closePopup, 5000);
            return true;
        }

        private WebView popup;

        void closePopup() {
            final WebView gone = popup;
            popup = null;
            if (gone == null) {
                return;
            }
            ui.post(() -> {
                try {
                    frame.removeView(gone);
                } catch (Throwable ignored) {
                }
                try {
                    gone.destroy();
                } catch (Throwable ignored) {
                }
            });
        }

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
