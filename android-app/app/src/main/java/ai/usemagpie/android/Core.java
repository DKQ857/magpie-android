// The app's page, its gateway, and the one notification that says they run.

package ai.usemagpie.android;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.Manifest;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.security.SecureRandom;

import aiusemagpie.magpiecore.Magpiecore;

/**
 * The Go core, started once for the whole process.
 *
 * <ul>
 *   <li>{@code Magpiecore.init(home, cache)} points magpie at the app's
 *       private folders; Android gives every app its own and nothing outside
 *       it is writable (the /sdcard Go would fall back to is not).</li>
 *   <li>{@code start(addr, key)} serves the gateway on 127.0.0.1:3425 and the
 *       page on 127.0.0.1:3430, and answers with the link that signs a
 *       browser in. The key is kept in SharedPreferences, so a WebView that
 *       signed in once stays signed in after a restart.</li>
 *   <li>{@code stop()} drains the gateway, saving its sessions and usage.</li>
 * </ul>
 *
 * The work is done on a background thread: a first run reads and writes
 * magpie's and the agents' folders, and Android kills an app whose main
 * thread is busy for five seconds.
 */
public final class Core {

    private static final String TAG = "magpie";
    private static final String PREFS = "magpie";
    private static final String KEY_WEB = "web-key";

    private static final Object LOCK = new Object();
    private static volatile boolean ready;
    private static volatile String link;
    private static volatile Throwable failure;

    private Core() {
    }

    public static String link() {
        return link;
    }

    public static Throwable failure() {
        return failure;
    }

    public static boolean ready() {
        return ready;
    }

    /** Where agents on this phone point: http://127.0.0.1:3425, "" while nothing serves. */
    public static String gateway() {
        try {
            return ready ? Magpiecore.gatewayURL() : "";
        } catch (Throwable e) {
            return "";
        }
    }

    /** Starts the core if it isn't running; returns at once. */
    public static void startAsync(final Context context) {
        synchronized (LOCK) {
            if (ready) {
                return;
            }
        }
        final Context app = context.getApplicationContext();
        Thread thread = new Thread(() -> start(app), "magpie-core");
        thread.setDaemon(true);
        thread.start();
    }

    /** Blocks until the first start has answered, so a reload can use the link. */
    public static String await(long millis) {
        long until = SystemClock.uptimeMillis() + millis;
        synchronized (LOCK) {
            while (!ready && failure == null && SystemClock.uptimeMillis() < until) {
                try {
                    LOCK.wait(Math.max(1, until - SystemClock.uptimeMillis()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return link;
    }

    private static void start(Context context) {
        String result;
        Throwable problem = null;
        try {
            Magpiecore.init(context.getFilesDir().getAbsolutePath(),
                    context.getCacheDir().getAbsolutePath());
            result = Magpiecore.start("127.0.0.1:3430", webKey(context), bun(context));
            Log.i(TAG, "page " + result + " · gateway " + Magpiecore.gatewayURL());
        } catch (Throwable e) {
            problem = e;
            result = null;
            Log.e(TAG, "the core did not start", e);
        }
        synchronized (LOCK) {
            link = result;
            failure = problem;
            ready = result != null;
            LOCK.notifyAll();
        }
    }

    /**
     * The Bun plugins run on, as the copy this APK ships: a native library,
     * which is the one folder Android 10 and later lets an app execute from.
     * magpie's own download goes to the cache folder, where execve is
     * refused, so without this every plugin install ends in "permission
     * denied". "" when the build carries no Bun: magpie then does what it
     * does on a desktop, and plugins stay unavailable.
     */
    private static String bun(Context context) {
        try {
            File lib = new File(context.getApplicationInfo().nativeLibraryDir, "libbun.so");
            if (lib.isFile()) {
                Log.i(TAG, "plugins: Bun at " + lib);
                return lib.getAbsolutePath();
            }
        } catch (Throwable e) {
            Log.w(TAG, "plugins: no Bun in this build", e);
        }
        return "";
    }

    /**
     * One key for this app's page, made on the first run.
     *
     * MAGPIE_WEB_KEY needs 16 characters at least; it is what stands between
     * another app on the phone (or a browser on the network, if the page is
     * ever served on one) and the keys behind the page.
     */
    private static String webKey(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = prefs.getString(KEY_WEB, null);
        if (key != null && key.length() >= 16) {
            return key;
        }
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        key = sb.toString();
        prefs.edit().putString(KEY_WEB, key).apply();
        return key;
    }

    /** Stops the page and drains the gateway. */
    public static void stop() {
        synchronized (LOCK) {
            if (!ready) {
                return;
            }
            ready = false;
            link = null;
        }
        try {
            Magpiecore.stop();
        } catch (Throwable e) {
            Log.w(TAG, "stop", e);
        }
    }

    /** Opens a link the page handed to the system, in the app's own window. */
    public static boolean open(Context context, Uri uri) {
        if (uri == null) {
            return false;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, uri, context, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
        return true;
    }

    /** Whether this build may post the notification the service runs under. */
    static boolean notificationsAllowed(Context context) {
        if (Build.VERSION.SDK_INT < 33) {
            return true;
        }
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }
}
