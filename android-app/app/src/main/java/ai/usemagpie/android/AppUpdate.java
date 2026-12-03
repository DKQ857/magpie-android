// Asking our own releases whether a newer APK is out, and handing it to the
// system installer.
//
// magpie's own updater (internal/gui/update.go) replaces the desktop binary or
// .app it runs from and restarts it. On Android there is neither: the Go code
// lives in libgojni.so inside this APK, and an app can't install itself. So the
// port does it the Android way: ask this repository's releases, download the
// APK into the cache, and let PackageInstaller show the system's own "install?"
// dialog. The last tap is always the user's — a sideloaded app has no
// INSTALL_PACKAGES permission, and nothing here pretends otherwise.

package ai.usemagpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public final class AppUpdate {

    private static final String TAG = "magpie";
    private static final String PREFS = "magpie";
    private static final String KEY_CHECKED = "update-checked-at";
    private static final String KEY_SKIPPED = "update-skipped";
    private static final String KEY_SKIPPED_AT = "update-skipped-at";

    /** "稍后" buys a day, not forever: there is no manual "check now" button to fall back on. */
    private static final long SNOOZE = 24L * 60 * 60 * 1000;

    /** Gitee first: the phone is usually in China, and api.github.com is slow there. */
    private static final String[] FEEDS = {
            "https://gitee.com/api/v5/repos/authdkq/magpie-android/releases/latest",
            "https://api.github.com/repos/DKQ857/magpie-android/releases/latest",
    };

    /** Six hours: often enough to be noticed, rare enough to cost nothing. */
    private static final long EVERY = 6L * 60 * 60 * 1000;

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean busy;

    private AppUpdate() {
    }

    /** What a feed said: the newer version, and where its APK is. */
    private static final class Release {
        final String version;
        final String apk;
        final long size;

        Release(String version, String apk, long size) {
            this.version = version;
            this.apk = apk;
            this.size = size;
        }
    }

    /**
     * Looks once per {@link #EVERY} and offers what it finds. Cheap to call on
     * every start: without a due check it returns at once.
     */
    public static void check(final Activity activity) {
        if (busy || activity == null || activity.isFinishing()) {
            return;
        }
        final SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long last = prefs.getLong(KEY_CHECKED, 0);
        if (System.currentTimeMillis() - last < EVERY) {
            return;
        }
        busy = true;
        final Context app = activity.getApplicationContext();
        Thread thread = new Thread(() -> {
            Release found = null;
            String problem = null;
            for (String feed : FEEDS) {
                try {
                    found = ask(feed);
                    problem = null;
                    break;
                } catch (Throwable e) {
                    problem = e.getMessage();
                    Log.w(TAG, "update feed " + feed + ": " + e);
                }
            }
            final Release release = found;
            final String why = problem;
            UI.post(() -> {
                busy = false;
                prefs.edit().putLong(KEY_CHECKED, System.currentTimeMillis()).apply();
                if (release == null) {
                    if (why != null) {
                        Log.i(TAG, "no update answer: " + why);
                    }
                    return;
                }
                if (activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                if (release.version.equals(prefs.getString(KEY_SKIPPED, null))
                        && System.currentTimeMillis() - prefs.getLong(KEY_SKIPPED_AT, 0) < SNOOZE) {
                    return; // said "later" to this one today
                }
                offer(activity, prefs, release);
            });
        }, "magpie-update");
        thread.setDaemon(true);
        thread.start();
    }

    /** Reads one feed, and answers null when this build is already the newest. */
    private static Release ask(String feed) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(feed).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Accept", "application/vnd.github+json, application/json");
        c.setRequestProperty("User-Agent", "magpie-android/" + BuildConfig.VERSION_NAME);
        try {
            if (c.getResponseCode() != 200) {
                throw new IllegalStateException("HTTP " + c.getResponseCode());
            }
            StringBuilder sb = new StringBuilder();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    sb.append(new String(buf, 0, n, "UTF-8"));
                }
            }
            JSONObject json = new JSONObject(sb.toString());
            String version = versionOf(json.optString("tag_name", ""));
            if (version == null || compare(version, BuildConfig.VERSION_NAME) <= 0) {
                return null;
            }
            JSONArray assets = json.optJSONArray("assets");
            if (assets == null) {
                return null;
            }
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                String name = asset.optString("name", "");
                String url = asset.optString("browser_download_url", "");
                // the sources .zip/.tar.gz come back in the same list
                if (name.endsWith(".apk") && name.contains("arm64") && url.startsWith("https://")) {
                    return new Release(version, url, asset.optLong("size", 0));
                }
            }
            return null;
        } finally {
            c.disconnect();
        }
    }

    /** "v0.1.5507-android" → "0.1.5507"; anything else is not a version we can order. */
    private static String versionOf(String tag) {
        String v = tag == null ? "" : tag.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        int dash = v.indexOf('-');
        if (dash > 0) {
            v = v.substring(0, dash);
        }
        String[] parts = v.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        for (String p : parts) {
            if (p.isEmpty() || !p.matches("\\d+")) {
                return null;
            }
        }
        return v;
    }

    /** Orders two dotted triples, as semver's numbers do. */
    private static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < 3; i++) {
            int m = Integer.parseInt(x[i]);
            int n = Integer.parseInt(y[i]);
            if (m != n) {
                return m > n ? 1 : -1;
            }
        }
        return 0;
    }

    private static void offer(final Activity activity, final SharedPreferences prefs,
                              final Release release) {
        String size = release.size > 0
                ? String.format("，约 %.1f MB", release.size / 1024.0 / 1024.0)
                : "";
        new AlertDialog.Builder(activity)
                .setTitle("有新版本 " + release.version)
                .setMessage("当前 " + BuildConfig.VERSION_NAME + size
                        + "。下载完成后由系统安装，数据不会丢。")
                .setPositiveButton("下载并安装", (d, w) -> download(activity, release))
                .setNegativeButton("稍后", (d, w) -> prefs.edit()
                        .putString(KEY_SKIPPED, release.version)
                        .putLong(KEY_SKIPPED_AT, System.currentTimeMillis())
                        .apply())
                .show();
    }

    private static void download(final Activity activity, final Release release) {
        final File apk = new File(activity.getCacheDir(), "magpie-" + release.version + ".apk");
        final AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle("正在下载 " + release.version)
                .setMessage("0%")
                .setCancelable(false)
                .create();
        progress.show();
        Thread thread = new Thread(() -> {
            Throwable failed = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(release.apk).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "magpie-android/" + BuildConfig.VERSION_NAME);
                if (c.getResponseCode() != 200) {
                    throw new IllegalStateException("HTTP " + c.getResponseCode());
                }
                long total = release.size > 0 ? release.size : c.getContentLength();
                try (InputStream in = c.getInputStream();
                     OutputStream out = new FileOutputStream(apk)) {
                    byte[] buf = new byte[64 * 1024];
                    long got = 0;
                    int last = -1;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        got += n;
                        if (total > 0) {
                            int percent = (int) (got * 100 / total);
                            if (percent != last) {
                                last = percent;
                                final int shown = percent;
                                UI.post(() -> progress.setMessage(shown + "%"));
                            }
                        }
                    }
                }
            } catch (Throwable e) {
                failed = e;
                Log.w(TAG, "update download: " + e);
            }
            final Throwable problem = failed;
            UI.post(() -> {
                progress.dismiss();
                if (activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                if (problem != null) {
                    new AlertDialog.Builder(activity)
                            .setTitle("下载没有成功")
                            .setMessage(String.valueOf(problem.getMessage()))
                            .setPositiveButton("好", null)
                            .show();
                    return;
                }
                install(activity, apk);
            });
        }, "magpie-update-download");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Hands the APK to PackageInstaller. Without INSTALL_PACKAGES the system
     * answers with STATUS_PENDING_USER_ACTION and the intent that shows its
     * own install dialog ({@link UpdateInstallReceiver}); the tap is the
     * user's, which is the whole point.
     */
    private static void install(Context context, File apk) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !context.getPackageManager().canRequestPackageInstalls()) {
            // the phone must allow this app to install packages at all
            new AlertDialog.Builder(context)
                    .setTitle("需要允许安装应用")
                    .setMessage("这个版本要在系统里允许 magpie「安装未知应用」，装完一次就好。")
                    .setPositiveButton("去设置", (d, w) -> {
                        Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + context.getPackageName()));
                        settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(settings);
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        try {
            // the providers and every other setting, copied before anything
            // replaces this build: an update is meant to keep them, and this
            // is what makes that true even when it isn't
            DataBackup.snapshotNow(context, "before " + "update");
            PackageInstaller installer = context.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(context.getPackageName());
            int id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                try (InputStream in = new FileInputStream(apk);
                     OutputStream out = session.openWrite("magpie.apk", 0, apk.length())) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    session.fsync(out);
                }
                Intent result = new Intent(context, UpdateInstallReceiver.class);
                PendingIntent pending = PendingIntent.getBroadcast(context, id, result,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                session.commit(pending.getIntentSender());
            }
        } catch (Throwable e) {
            Log.e(TAG, "update install", e);
            new AlertDialog.Builder(context)
                    .setTitle("没能交给安装器")
                    .setMessage(String.valueOf(e.getMessage()))
                    .setPositiveButton("好", null)
                    .show();
        }
    }
}
