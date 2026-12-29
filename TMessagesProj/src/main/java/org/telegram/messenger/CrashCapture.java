package org.telegram.messenger;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

// === HELLEGRAM_FIX: crash_capture ===
// Privacy-safe crash capture: stores only time, version, thread name, exception class names
// and stack frames (no exception messages, no chat content). Also reads Android 11+
// historical process exit reasons on the next start.
public class CrashCapture {

    private static final String PREFS_NAME = "hellegram_crash";
    private static final String KEY_CRASH = "last_crash";
    private static final String KEY_LAST_EXIT_TS = "last_exit_ts";
    private static final int MAX_FRAMES = 40;
    private static final int MAX_TRACE_BYTES = 8192;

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

    private static void saveCrash(Thread t, Throwable e) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Time: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("Version: ").append(BuildVars.BUILD_VERSION_STRING).append('\n');
        sb.append("Thread: ").append(t != null ? t.getName() : "?").append('\n');
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 10) {
            sb.append("Exception: ").append(cur.getClass().getName()).append('\n');
            StackTraceElement[] st = cur.getStackTrace();
            int n = Math.min(st.length, MAX_FRAMES);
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
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_CRASH, sb.toString()).commit();
    }

    // Returns the report text (or null when nothing to show) and clears stored crash.
    public static String consumeReport() {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) {
            return null;
        }
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        StringBuilder out = new StringBuilder();
        String crash = prefs.getString(KEY_CRASH, null);
        if (crash != null && crash.length() > 0) {
            out.append("=== Java crash ===\n").append(crash);
        }
        long lastSeen = prefs.getLong(KEY_LAST_EXIT_TS, 0);
        long newest = lastSeen;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                List<ApplicationExitInfo> reasons = am.getHistoricalProcessExitReasons(ctx.getPackageName(), 0, 3);
                if (reasons != null) {
                    for (ApplicationExitInfo r : reasons) {
                        long ts = r.getTimestamp();
                        if (ts <= lastSeen) {
                            continue;
                        }
                        if (ts > newest) {
                            newest = ts;
                        }
                        out.append("=== System exit reason ===\n");
                        out.append("Time: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ts))).append('\n');
                        out.append("Reason: ").append(reasonName(r.getReason())).append('\n');
                        String desc = r.getDescription();
                        if (desc != null) {
                            out.append("Description: ").append(desc).append('\n');
                        }
                        out.append("Importance: ").append(r.getImportance()).append('\n');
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
                                            out.append("Trace:\n").append(new String(buf, 0, total, java.nio.charset.StandardCharsets.UTF_8)).append('\n');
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
                    }
                }
            } catch (Throwable ignore) {
            }
        }
        SharedPreferences.Editor editor = prefs.edit();
        if (crash != null) {
            editor.remove(KEY_CRASH);
        }
        if (newest != lastSeen) {
            editor.putLong(KEY_LAST_EXIT_TS, newest);
        }
        editor.commit();
        if (out.length() == 0) {
            return null;
        }
        return out.toString();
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
}
