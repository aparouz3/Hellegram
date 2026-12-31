package org.telegram.messenger;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

// === HELLEGRAM_FIX: crash_capture ===
// Privacy-safe crash capture: stores only time, version, device info, thread name,
// exception class names and stack frames (no exception messages, no chat content).
// Reports live in getFilesDir()/crash_reports/crash-YYYY-MM-DD.txt (one file per day, appended).
// === HELLEGRAM_FIX: crash_reports ===
// Stored, browsable section instead of a startup dialog. No popup on next start.
public class CrashCapture {

    private static final String DIR_NAME = "crash_reports";
    private static final String PREFS_NAME = "hellegram_crash";
    private static final String KEY_LAST_EXIT_TS = "last_exit_ts";
    private static final int MAX_FRAMES = 40;
    private static final int MAX_FILE_BYTES = 512 * 1024;
    private static final int MAX_TRACE_BYTES = 8192;
    private static final int KEEP_DAYS = 30;
    private static final String ENTRY_SEP = "================";
    private static final String TIME_FMT = "yyyy-MM-dd HH:mm:ss Z";
    private static final String DAY_FMT = "yyyy-MM-dd";

    public static void install() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    saveCrash(t, e);
                } catch (Throwable ignore) {
                }
                if (previous != null) {
                    previous.uncaughtException(t, e);
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid());
                    System.exit(10);
                }
            }
        });
    }

    /** Called on app start (background): import new ApplicationExitInfo entries, prune old files. */
    public static void onAppStart(final Context ctx) {
        if (ctx == null) {
            return;
        }
        Utilities.globalQueue.postRunnable(() -> {
            try {
                if (!HellegramSettings.crashReportsEnabled()) {
                    return;
                }
                processExitInfo(ctx);
                pruneOld(ctx);
            } catch (Throwable ignore) {
            }
        });
    }

    private static String appVersion(Context ctx) {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Throwable t) {
            return BuildVars.BUILD_VERSION_STRING;
        }
    }

    private static File reportsDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static File fileFor(Context ctx, String fileName) {
        return new File(reportsDir(ctx), fileName);
    }

    private static String dayFormat(long ts) {
        return new SimpleDateFormat(DAY_FMT, Locale.US).format(new Date(ts));
    }

    private static String timeFormat(long ts) {
        return new SimpleDateFormat(TIME_FMT, Locale.US).format(new Date(ts));
    }

    private static void saveCrash(Thread t, Throwable e) {
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null || !HellegramSettings.crashReportsEnabled()) {
                return;
            }
            long now = System.currentTimeMillis();
            StringBuilder sb = new StringBuilder();
            sb.append(ENTRY_SEP).append(" ").append(timeFormat(now)).append(" ").append(ENTRY_SEP).append('\n');
            sb.append("Source: uncaught exception\n");
            sb.append("Time: ").append(timeFormat(now)).append('\n');
            sb.append("App: ").append(appVersion(ctx)).append("\n");
            sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
            sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
            sb.append("Thread: ").append(t != null ? t.getName() : "?").append('\n');
            sb.append("Exception chain: ");
            Throwable chain = e;
            boolean first = true;
            int chainDepth = 0;
            while (chain != null && chainDepth < 10) {
                if (!first) {
                    sb.append(" -> ");
                }
                sb.append(chain.getClass().getName());
                first = false;
                Throwable cause = chain.getCause();
                if (cause == chain) {
                    break;
                }
                chain = cause;
                chainDepth++;
            }
            sb.append('\n');
            Throwable cur = e;
            int depth = 0;
            while (cur != null && depth < 10) {
                sb.append((depth == 0 ? "Exception: " : "Caused by: ")).append(cur.getClass().getName()).append('\n');
                StackTraceElement[] st = cur.getStackTrace();
                int n = st == null ? 0 : Math.min(st.length, MAX_FRAMES);
                for (int i = 0; i < n; i++) {
                    sb.append("  at ").append(st[i].toString()).append('\n');
                }
                Throwable cause = cur.getCause();
                if (cause == cur) {
                    break;
                }
                cur = cause;
                depth++;
            }
            appendEntry(ctx, dayFormat(now), sb.toString());
        } catch (Throwable ignore) {
        }
    }

    private static void processExitInfo(Context ctx) {
        if (Build.VERSION.SDK_INT < 30 || !HellegramSettings.crashReportsEnabled()) {
            return;
        }
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            long lastSeen = prefs.getLong(KEY_LAST_EXIT_TS, 0);
            long newest = lastSeen;
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return;
            }
            List<ApplicationExitInfo> reasons = am.getHistoricalProcessExitReasons(ctx.getPackageName(), 0, 10);
            if (reasons != null) {
                for (int i = reasons.size() - 1; i >= 0; i--) {
                    ApplicationExitInfo r = reasons.get(i);
                    long ts = r.getTimestamp();
                    if (ts <= lastSeen) {
                        continue;
                    }
                    if (ts > newest) {
                        newest = ts;
                    }
                    StringBuilder sb = new StringBuilder();
                    sb.append(ENTRY_SEP).append(" ").append(timeFormat(ts)).append(" ").append(ENTRY_SEP).append('\n');
                    sb.append("Source: system exit info (added on next start)\n");
                    sb.append("Time: ").append(timeFormat(ts)).append('\n');
                    sb.append("App: ").append(appVersion(ctx)).append("\n");
                    sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
                    sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
                    sb.append("Reason: ").append(reasonName(r.getReason())).append('\n');
                    sb.append("Importance: ").append(r.getImportance()).append('\n');
                    String desc = r.getDescription();
                    if (desc != null) {
                        sb.append("Description: ").append(desc).append('\n');
                    }
                    if (r.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE || r.getReason() == ApplicationExitInfo.REASON_ANR) {
                        try {
                            InputStream is = r.getTraceInputStream();
                            if (is != null) {
                                try {
                                    byte[] buf = new byte[MAX_TRACE_BYTES];
                                    int total = 0;
                                    int read;
                                    while (total < buf.length && (read = is.read(buf, total, buf.length - total)) > 0) {
                                        total += read;
                                    }
                                    if (total > 0) {
                                        sb.append("Trace:\n").append(new String(buf, 0, total, StandardCharsets.UTF_8)).append('\n');
                                    }
                                } finally {
                                    try {
                                        is.close();
                                    } catch (Throwable ignore) {
                                    }
                                }
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                    appendEntry(ctx, dayFormat(ts), sb.toString());
                }
            }
            if (newest != lastSeen) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, newest).apply();
            }
        } catch (Throwable ignore) {
        }
    }

    /**
     * Append one entry to the day file. Synchronous write + fsync (safe inside the crash handler).
     * Caps the file at MAX_FILE_BYTES by dropping the oldest entries first.
     */
    private static synchronized void appendEntry(Context ctx, String day, String entry) {
        try {
            File dir = reportsDir(ctx);
            File f = new File(dir, "crash-" + day + ".txt");
            byte[] entryBytes = entry.getBytes(StandardCharsets.UTF_8);
            if (f.exists() && f.length() + entryBytes.length > MAX_FILE_BYTES) {
                String existing = readFileText(f);
                ArrayList<String> parts = splitEntries(existing);
                int count = parts.size();
                while (count > 0) {
                    int total = entryBytes.length;
                    for (int i = parts.size() - count; i < parts.size(); i++) {
                        total += parts.get(i).getBytes(StandardCharsets.UTF_8).length;
                    }
                    if (total <= MAX_FILE_BYTES) {
                        break;
                    }
                    count--;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = parts.size() - count; i < parts.size(); i++) {
                    sb.append(parts.get(i));
                }
                sb.append(entry);
                writeFileSync(f, sb.toString().getBytes(StandardCharsets.UTF_8), false);
                return;
            }
            writeFileSync(f, entryBytes, true);
        } catch (Throwable ignore) {
        }
    }

    private static void writeFileSync(File f, byte[] data, boolean append) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(f, append);
            fos.write(data);
            fos.flush();
            try {
                fos.getFD().sync();
            } catch (Throwable ignore) {
            }
        } catch (Throwable ignore) {
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    private static String readFileText(File f) {
        StringBuilder sb = new StringBuilder();
        InputStream is = null;
        try {
            is = new FileInputStream(f);
            byte[] buf = new byte[8192];
            int read;
            while ((read = is.read(buf)) > 0) {
                sb.append(new String(buf, 0, read, StandardCharsets.UTF_8));
            }
        } catch (Throwable ignore) {
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (Throwable ignore) {
                }
            }
        }
        return sb.toString();
    }

    private static ArrayList<String> splitEntries(String text) {
        ArrayList<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        int start = 0;
        int pos = text.indexOf(ENTRY_SEP, 0);
        while (pos >= 0) {
            // only a separator at the start of a line begins an entry
            if (pos == 0 || text.charAt(pos - 1) == '\n') {
                if (pos > start) {
                    out.add(text.substring(start, pos));
                }
                start = pos;
            }
            pos = text.indexOf(ENTRY_SEP, pos + ENTRY_SEP.length());
        }
        if (start < text.length()) {
            out.add(text.substring(start));
        }
        return out;
    }

    private static void pruneOld(Context ctx) {
        try {
            File dir = reportsDir(ctx);
            File[] files = dir.listFiles();
            if (files == null) {
                return;
            }
            SimpleDateFormat fmt = new SimpleDateFormat(DAY_FMT, Locale.US);
            long cutoff = System.currentTimeMillis() - (long) KEEP_DAYS * 24L * 60L * 60L * 1000L;
            for (File f : files) {
                if (f == null || !f.getName().startsWith("crash-") || !f.getName().endsWith(".txt")) {
                    continue;
                }
                long ts = 0;
                try {
                    String day = f.getName().substring(6, f.getName().length() - 4);
                    Date d = fmt.parse(day);
                    if (d != null) {
                        ts = d.getTime();
                    }
                } catch (Throwable ignore) {
                }
                if (ts == 0) {
                    ts = f.lastModified();
                }
                if (ts < cutoff) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignore) {
        }
    }

    private static String reasonName(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_CRASH:
                return "CRASH";
            case ApplicationExitInfo.REASON_CRASH_NATIVE:
                return "CRASH_NATIVE";
            case ApplicationExitInfo.REASON_ANR:
                return "ANR";
            case ApplicationExitInfo.REASON_LOW_MEMORY:
                return "LOW_MEMORY";
            case ApplicationExitInfo.REASON_SIGNALED:
                return "SIGNALED";
            case ApplicationExitInfo.REASON_EXIT_SELF:
                return "EXIT_SELF";
            case ApplicationExitInfo.REASON_USER_REQUESTED:
                return "USER_REQUESTED";
            case ApplicationExitInfo.REASON_USER_STOPPED:
                return "USER_STOPPED";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED:
                return "DEPENDENCY_DIED";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE:
                return "EXCESSIVE_RESOURCE_USAGE";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE:
                return "PERMISSION_CHANGE";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE:
                return "INITIALIZATION_FAILURE";
            case ApplicationExitInfo.REASON_OTHER:
                return "OTHER";
            case ApplicationExitInfo.REASON_UNKNOWN:
                return "UNKNOWN";
            default:
                return "REASON_" + reason;
        }
    }

    // ---- UI helpers (crash reports section) ----

    public static class DayInfo {
        public String fileName;
        public String day;
        public long size;
        public int entries;
    }

    /** List of day files, newest first. */
    public static ArrayList<DayInfo> listDays(Context ctx) {
        ArrayList<DayInfo> out = new ArrayList<>();
        if (ctx == null) {
            return out;
        }
        try {
            File[] files = reportsDir(ctx).listFiles();
            if (files == null) {
                return out;
            }
            for (File f : files) {
                if (f == null || !f.isFile() || !f.getName().startsWith("crash-") || !f.getName().endsWith(".txt")) {
                    continue;
                }
                DayInfo d = new DayInfo();
                d.fileName = f.getName();
                d.day = f.getName().substring(6, f.getName().length() - 4);
                d.size = f.length();
                String text = readFileText(f);
                int count = 0;
                int pos = text.indexOf(ENTRY_SEP);
                while (pos >= 0) {
                    if (pos == 0 || text.charAt(pos - 1) == '\n') {
                        count++;
                    }
                    pos = text.indexOf(ENTRY_SEP, pos + ENTRY_SEP.length());
                }
                d.entries = count;
                out.add(d);
            }
            java.util.Collections.sort(out, (a, b) -> b.day.compareTo(a.day));
        } catch (Throwable ignore) {
        }
        return out;
    }

    public static String readDay(Context ctx, String fileName) {
        if (ctx == null) {
            return "";
        }
        return readFileText(fileFor(ctx, fileName));
    }

    public static void deleteAll(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            File[] files = reportsDir(ctx).listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f != null && f.isFile()) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        } catch (Throwable ignore) {
        }
    }

    /** Concatenated export of every day file; returns the file or null. */
    public static File exportAll(Context ctx) {
        if (ctx == null) {
            return null;
        }
        try {
            ArrayList<DayInfo> days = listDays(ctx);
            if (days.isEmpty()) {
                return null;
            }
            File outDir = new File(ctx.getCacheDir(), "crash_reports_export");
            //noinspection ResultOfMethodCallIgnored
            outDir.mkdirs();
            File out = new File(outDir, "hellegram-crash-reports-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt");
            StringBuilder sb = new StringBuilder();
            for (DayInfo d : days) {
                sb.append("#### ").append(d.day).append(" ####\n");
                sb.append(readDay(ctx, d.fileName));
                sb.append('\n');
            }
            writeFileSync(out, sb.toString().getBytes(StandardCharsets.UTF_8), false);
            return out;
        } catch (Throwable ignore) {
            return null;
        }
    }
}
