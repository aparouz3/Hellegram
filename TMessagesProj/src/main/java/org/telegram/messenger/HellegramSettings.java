package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

// === HELLEGRAM_FIX: hellegram_settings ===
// Central settings store for the Hellegram-only toggles (prefs file "hellegram_settings").
// Pure static getters/setters, no logging.
public class HellegramSettings {

    private static final String PREFS_NAME = "hellegram_settings";

    // Swipe between tabs modes
    public static final int SWIPE_OFF = 0;
    public static final int SWIPE_EDGES = 1;
    public static final int SWIPE_ALWAYS = 2;

    // Send confirmation modes
    public static final int SEND_CONFIRM_OFF = 0;
    public static final int SEND_CONFIRM_MEDIA = 1;
    public static final int SEND_CONFIRM_ALL = 2;

    private static SharedPreferences prefs() {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) {
            return null;
        }
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static boolean getBool(String key, boolean def) {
        SharedPreferences p = prefs();
        return p == null ? def : p.getBoolean(key, def);
    }

    private static void putBool(String key, boolean value) {
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putBoolean(key, value).apply();
        }
    }

    private static int getInt(String key, int def) {
        SharedPreferences p = prefs();
        return p == null ? def : p.getInt(key, def);
    }

    private static void putInt(String key, int value) {
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putInt(key, value).apply();
        }
    }

    // --- Record crash reports (default ON) === HELLEGRAM_FIX: crash_reports ===
    public static boolean crashReportsEnabled() {
        return getBool("record_crash_reports", true);
    }

    public static void setCrashReportsEnabled(boolean value) {
        putBool("record_crash_reports", value);
    }

    // --- legacy: Crash report on next start (default ON) ---
    public static boolean showCrashReportOnNextStart() {
        return getBool("show_crash_report", true);
    }

    public static void setShowCrashReportOnNextStart(boolean value) {
        putBool("show_crash_report", value);
    }

    // --- Ignore content restrictions (default ON) ---
    public static boolean ignoreContentRestrictions() {
        return getBool("ignore_content_restrictions", true);
    }

    public static void setIgnoreContentRestrictions(boolean value) {
        putBool("ignore_content_restrictions", value);
    }

    // --- Auto-reconnect watchdog (default ON) ---
    public static boolean autoReconnectWatchdog() {
        return getBool("auto_reconnect_watchdog", true);
    }

    public static void setAutoReconnectWatchdog(boolean value) {
        putBool("auto_reconnect_watchdog", value);
    }

    // --- Swipe between tabs (default Always) ---
    public static int swipeBetweenTabs() {
        return getInt("swipe_between_tabs", SWIPE_ALWAYS);
    }

    public static void setSwipeBetweenTabs(int mode) {
        putInt("swipe_between_tabs", mode);
    }

    // --- Send confirmation default for new chats (default Off) ---
    public static int sendConfirmationDefault() {
        return getInt("send_confirmation_default", SEND_CONFIRM_OFF);
    }

    public static void setSendConfirmationDefault(int mode) {
        putInt("send_confirmation_default", mode);
    }
}
