// A copy of magpie's own folder, taken before anything replaces the app.
//
// An update is supposed to keep the app's data: the installer replaces the
// APK and leaves /data/data/ai.usemagpie.android alone, and the two builds
// here are signed with one key, so the system installs over 0.1.5507 as an
// upgrade rather than refusing and forcing an uninstall. But "supposed to"
// is the wrong word to rely on for a provider list somebody typed in by
// hand: a vendor installer that insists on a clean install, or a crash that
// leaves settings.json at its length and all zeroes (upstream #1505, which
// 0.1.5507 learned to read back from its .bak), and the providers are gone.
//
// So: a zip of the app's files before the installer runs, kept where an
// update does not touch it (the app's external folder) and, on Android 10
// and later, also in Download/magpie where it survives even an uninstall.
// On a start that finds no settings at all, the newest copy is put back.

package ai.usemagpie.android;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class DataBackup {

    private static final String TAG = "magpie";
    private static final String PREFIX = "magpie-backup-";
    private static final String PREFS = "magpie";
    private static final String KEY_AT = "backup-at";
    /** One a day is enough for a folder that changes when a setting does. */
    private static final long EVERY = 24L * 60 * 60 * 1000;
    /** The external folder keeps this many; older ones go. */
    private static final int KEEP = 3;

    private DataBackup() {
    }

    /** Where the providers, routes and other settings are kept. */
    private static File config(Context context) {
        return new File(context.getFilesDir(), ".config/magpie");
    }

    /**
     * Whether there is anything of the user's to copy or to put back. The
     * two files that hold it are written by different parts of magpie, and
     * a phone can well have one and not the other: providers.json is what
     * the page saves, settings.json what the settings page does.
     */
    private static boolean hasData(Context context) {
        File dir = config(context);
        return new File(dir, "providers.json").isFile()
                || new File(dir, "settings.json").isFile();
    }

    /** Both of them gone: the shape of "the update took them", not "never used". */
    private static boolean lost(Context context) {
        File dir = config(context);
        return new File(dir, "providers.json").length() <= 2
                && new File(dir, "settings.json").length() <= 2;
    }

    /**
     * Takes a copy at most once a day, so an app that simply ran keeps one
     * around without anyone asking.
     */
    static void maybeSnapshot(Context context) {
        if (context == null) {
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - prefs.getLong(KEY_AT, 0) < EVERY) {
            return;
        }
        if (!hasData(context)) {
            return; // nothing to copy yet
        }
        snapshot(context, "daily");
    }

    /**
     * Zips the app's files into the external folder (and Download/magpie on
     * Android 10+), off the caller's thread.
     */
    static void snapshot(final Context context, final String why) {
        final Context app = context.getApplicationContext();
        Thread thread = new Thread(() -> take(app, why), "magpie-backup");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * The same, and back only when the copy is on disk: what the updater
     * uses, since the installer must not run before it.
     */
    static void snapshotNow(Context context, String why) {
        final Context app = context.getApplicationContext();
        Thread thread = new Thread(() -> take(app, why), "magpie-backup-now");
        thread.setDaemon(true);
        thread.start();
        try {
            thread.join(4000); // past that the installer goes ahead anyway
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void take(Context app, String why) {
        try {
            File home = app.getFilesDir();
            File external = app.getExternalFilesDir(null);
            String name = PREFIX + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(new Date()) + ".zip";
            File tmp = new File(app.getCacheDir(), name);
            int files = zip(home, tmp);
            if (files == 0) {
                tmp.delete();
                return;
            }
            if (external != null) {
                File out = new File(external, name);
                copy(tmp, out);
                prune(external);
            }
            publish(app, tmp, name);
            tmp.delete();
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_AT, System.currentTimeMillis()).apply();
            Log.i(TAG, "backup (" + why + "): " + files + " files, " + name);
        } catch (Throwable e) {
            Log.w(TAG, "backup (" + why + ") failed", e);
        }
    }

    /**
     * Puts the newest copy back when the app has no settings at all — the
     * one shape of "the update lost them" this can tell apart from a user
     * who cleared them on purpose.
     */
    static void restoreIfMissing(Context context) {
        if (context == null) {
            return;
        }
        if (!lost(context)) {
            return;
        }
        File external = context.getExternalFilesDir(null);
        File[] copies = external == null ? null : external.listFiles(
                (d, n) -> n.startsWith(PREFIX) && n.endsWith(".zip"));
        if (copies == null || copies.length == 0) {
            return;
        }
        Arrays.sort(copies, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        File newest = copies[0];
        try {
            int files = unzip(newest, context.getFilesDir());
            Log.i(TAG, "restored " + files + " files from " + newest.getName());
        } catch (Throwable e) {
            Log.w(TAG, "restore from " + newest.getName() + " failed", e);
        }
    }

    /** Writes the copy where a user can reach it, past an uninstall. */
    private static void publish(Context context, File zip, String name) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return; // no MediaStore Downloads to write into
        }
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
        values.put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/magpie");
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = null;
        try {
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                return;
            }
            try (InputStream in = new FileInputStream(zip);
                 OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    return;
                }
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            Log.i(TAG, "backup also in Download/magpie/" + name);
        } catch (Throwable e) {
            Log.w(TAG, "backup to Download failed", e);
            if (uri != null) {
                try {
                    resolver.delete(uri, null, null);
                } catch (Throwable ignored) {
                    // the half-written entry goes with the next clean-up
                }
            }
        }
    }

    private static int zip(File dir, File to) throws Exception {
        List<File> files = new ArrayList<>();
        collect(dir, files);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(to))) {
            byte[] buf = new byte[64 * 1024];
            for (File f : files) {
                String name = dir.toURI().relativize(f.toURI()).getPath();
                out.putNextEntry(new ZipEntry(name));
                try (InputStream in = new FileInputStream(f)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                out.closeEntry();
            }
        }
        return files.size();
    }

    private static void collect(File dir, List<File> into) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File f : children) {
            if (f.isDirectory()) {
                collect(f, into);
            } else if (f.isFile() && f.length() > 0) {
                into.add(f);
            }
        }
    }

    private static int unzip(File zip, File home) throws Exception {
        int files = 0;
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            byte[] buf = new byte[64 * 1024];
            while ((entry = in.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                File out = new File(home, entry.getName());
                File parent = out.getParentFile();
                if (parent != null) {
                    parent.mkdirs();
                }
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        os.write(buf, 0, n);
                    }
                }
                files++;
            }
        }
        return files;
    }

    private static void copy(File from, File to) throws Exception {
        try (InputStream in = new FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private static void prune(File dir) {
        File[] copies = dir.listFiles((d, n) -> n.startsWith(PREFIX) && n.endsWith(".zip"));
        if (copies == null || copies.length <= KEEP) {
            return;
        }
        Arrays.sort(copies, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = KEEP; i < copies.length; i++) {
            copies[i].delete();
        }
    }
}
