package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * === ANTI_DELETE === (persistent store)
 * Keeps the set of messages that were deleted by their sender but are held visible
 * by the anti-delete feature. Persisted to SharedPreferences so the "This message was
 * deleted by the sender" label survives closing/reopening the chat (and app restarts),
 * because MessageObject.antiDeleteHeld is a transient runtime flag that resets whenever
 * message objects are rebuilt from the database.
 */
public class AntiDeleteStore {

    private static final String PREF_NAME = "antidelete_store";
    private static final String KEY_HELD = "held";
    private static final String TIMER_PREFS_NAME = "screentime_timer";
    private static final String KEY_ENABLED = "anti_delete_enabled";
    private static final int MAX_ENTRIES = 20000;

    private static volatile SharedPreferences prefs;
    // === HELLEGRAM_FIX: antidelete_thread ===
    // Concurrent set: lock-free reads from the UI/render thread while writers add/remove.
    private static volatile Set<String> held;
    // Snapshot of the anti-delete global flag, loaded early in ApplicationLoader.onCreate
    // so MessagesController (stage thread) never depends on ScreenTimeTracker being constructed.
    private static volatile boolean enabled;

    private static synchronized void ensureInit() {
        Context ctx = ApplicationLoader.applicationContext;
        if (prefs == null) {
            if (ctx != null) {
                prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            }
        }
        if (held == null) {
            Set<String> set = ConcurrentHashMap.newKeySet();
            if (prefs != null) {
                Set<String> stored = prefs.getStringSet(KEY_HELD, null);
                if (stored != null) {
                    set.addAll(stored);
                }
            }
            held = set;
        }
        if (ctx != null) {
            enabled = ctx.getSharedPreferences(TIMER_PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false);
        }
    }

    /** Warm up the store early (app start) so reads on the render/UI thread are cheap. */
    public static synchronized void init() {
        ensureInit();
    }

    /** Current anti-delete flag (safe from any thread). */
    public static boolean isEnabled() {
        return enabled;
    }

    /** Called by ScreenTimeTracker.setAntiDeleteEnabled: prefs are written there; keep the cached flag in sync. */
    public static void setEnabled(boolean value) {
        enabled = value;
    }

    private static String key(long dialogId, int messageId) {
        return dialogId + ":" + messageId;
    }

    /** Mark a message as held by anti-delete so the label persists across reloads. */
    public static synchronized void markHeld(long dialogId, int messageId) {
        ensureInit();
        Set<String> h = held;
        if (h == null || prefs == null) {
            return;
        }
        if (h.size() >= MAX_ENTRIES && !h.contains(key(dialogId, messageId))) {
            return;
        }
        if (h.add(key(dialogId, messageId))) {
            prefs.edit().putStringSet(KEY_HELD, new HashSet<>(h)).apply();
        }
    }

    /**
     * Whether this message is held by anti-delete (persisted).
     * Fast, lock-free read for the render hotspot; assumes init() ran at app start
     * (held is volatile and populated in ApplicationLoader.onCreate before any render).
     */
    public static boolean isHeld(long dialogId, int messageId) {
        Set<String> h = held;
        if (h == null) {
            return false;
        }
        return h.contains(key(dialogId, messageId));
    }

    /** Drop all held messages for a dialog (e.g. when its history is cleared). */
    public static synchronized void clearDialog(long dialogId) {
        ensureInit();
        Set<String> h = held;
        if (h == null || prefs == null) {
            return;
        }
        String prefix = dialogId + ":";
        ArrayList<String> toRemove = null;
        for (String k : h) {
            if (k.startsWith(prefix)) {
                if (toRemove == null) {
                    toRemove = new ArrayList<>();
                }
                toRemove.add(k);
            }
        }
        if (toRemove != null) {
            h.removeAll(toRemove);
            prefs.edit().putStringSet(KEY_HELD, new HashSet<>(h)).apply();
        }
    }
}
