package org.telegram.messenger;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * === ANTI_DELETE === (persistent store)
 * Keeps the set of messages that were deleted by their sender but are held visible
 * by the anti-delete feature. Persisted to SharedPreferences so the "This message was
 * deleted by the sender" label survives closing/reopening the chat (and app restarts),
 * because MessageObject.antiDeleteHeld is a transient runtime flag that resets whenever
 * message objects are rebuilt from the database.
 *
 * === HELLEGRAM_FIX: antidelete_persist ===
 * - per-chat override (Off/On) on top of the global toggle; default follows the global value
 * - entries carry a timestamp and are only pruned once they are older than 90 days
 * - writes are debounced (500 ms) with commit() on a background thread and flushed when the
 *   app goes to the background, so a process death cannot drop recent holds
 */
public class AntiDeleteStore {

    private static final String PREF_NAME = "antidelete_store";
    private static final String KEY_HELD = "held";
    private static final String KEY_PENDING = "pending_ids";
    private static final String KEY_CHAT_ON = "chat_on";
    private static final String KEY_CHAT_OFF = "chat_off";
    private static final String TIMER_PREFS_NAME = "screentime_timer";
    private static final String KEY_ENABLED = "anti_delete_enabled";
    private static final int MAX_ENTRIES = 20000;
    private static final int MAX_PENDING = 5000;
    private static final long RETENTION_MS = 90L * 24L * 60L * 60L * 1000L;

    private static final Object LOCK = new Object();

    private static volatile SharedPreferences prefs;
    // === HELLEGRAM_FIX: antidelete_thread ===
    // Concurrent set: lock-free reads from the UI/render thread while writers add/remove.
    private static volatile Set<String> held;           // "dialogId:mid"
    private static volatile Map<String, Long> heldAt;   // key -> epoch millis
    private static volatile Map<Integer, Long> pending; // mid -> epoch millis (dialog still unknown)
    private static volatile Map<Long, Boolean> chatOverrides; // dialogId -> on/off
    // Snapshot of the anti-delete global flag, loaded early in ApplicationLoader.onCreate
    // so MessagesController (stage thread) never depends on ScreenTimeTracker being constructed.
    private static volatile boolean enabled;
    private static boolean flushScheduled;

    private static synchronized void ensureInit() {
        Context ctx = ApplicationLoader.applicationContext;
        if (prefs == null) {
            if (ctx != null) {
                prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            }
        }
        if (held == null || heldAt == null) {
            Set<String> set = ConcurrentHashMap.newKeySet();
            Map<String, Long> times = new ConcurrentHashMap<>();
            if (prefs != null) {
                Set<String> stored = prefs.getStringSet(KEY_HELD, null);
                if (stored != null) {
                    for (String entry : stored) {
                        if (entry == null) {
                            continue;
                        }
                        int at = entry.lastIndexOf('@');
                        String k = at > 0 ? entry.substring(0, at) : entry;
                        long t = 0;
                        if (at > 0) {
                            try {
                                t = Long.parseLong(entry.substring(at + 1));
                            } catch (Exception ignore) {
                            }
                        }
                        set.add(k);
                        times.put(k, t);
                    }
                }
            }
            heldAt = times;
            held = set;
        }
        if (pending == null) {
            Map<Integer, Long> map = new ConcurrentHashMap<>();
            if (prefs != null) {
                Set<String> stored = prefs.getStringSet(KEY_PENDING, null);
                if (stored != null) {
                    for (String entry : stored) {
                        if (entry == null) {
                            continue;
                        }
                        int at = entry.lastIndexOf('@');
                        try {
                            int id = Integer.parseInt(at > 0 ? entry.substring(0, at) : entry);
                            long t = at > 0 ? Long.parseLong(entry.substring(at + 1)) : 0;
                            map.put(id, t);
                        } catch (Exception ignore) {
                        }
                    }
                }
            }
            pending = map;
        }
        if (chatOverrides == null) {
            Map<Long, Boolean> map = new ConcurrentHashMap<>();
            if (prefs != null) {
                for (String s : prefs.getStringSet(KEY_CHAT_ON, Collections.emptySet())) {
                    try {
                        map.put(Long.parseLong(s), Boolean.TRUE);
                    } catch (Exception ignore) {
                    }
                }
                for (String s : prefs.getStringSet(KEY_CHAT_OFF, Collections.emptySet())) {
                    try {
                        map.put(Long.parseLong(s), Boolean.FALSE);
                    } catch (Exception ignore) {
                    }
                }
            }
            chatOverrides = map;
        }
        if (ctx != null) {
            enabled = ctx.getSharedPreferences(TIMER_PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false);
        }
    }

    /** Warm up the store early (app start) so reads on the render/UI thread are cheap. */
    public static synchronized void init() {
        ensureInit();
    }

    /** Current anti-delete global flag (safe from any thread). */
    public static boolean isEnabled() {
        return enabled;
    }

    /** Called by ScreenTimeTracker.setAntiDeleteEnabled: prefs are written there; keep the cached flag in sync. */
    public static void setEnabled(boolean value) {
        enabled = value;
    }

    /**
     * === HELLEGRAM_FIX: antidelete_perchat ===
     * Effective anti-delete state for a chat: explicit per-chat override, else the global flag.
     */
    public static boolean isEnabledForChat(long dialogId) {
        if (dialogId != 0) {
            Map<Long, Boolean> o = chatOverrides;
            if (o != null) {
                Boolean v = o.get(dialogId);
                if (v != null) {
                    return v;
                }
            }
        }
        return enabled;
    }

    /** True when global is on OR any chat has an explicit On override. */
    public static boolean isEnabledForAny() {
        if (enabled) {
            return true;
        }
        Map<Long, Boolean> o = chatOverrides;
        return o != null && o.containsValue(Boolean.TRUE);
    }

    /** -1 = follow global, 0 = off, 1 = on */
    public static int getChatMode(long dialogId) {
        Map<Long, Boolean> o = chatOverrides;
        if (o != null) {
            Boolean v = o.get(dialogId);
            if (v != null) {
                return v ? 1 : 0;
            }
        }
        return -1;
    }

    public static String getChatModeName(long dialogId) {
        int m = getChatMode(dialogId);
        if (m < 0) {
            return enabled ? "Default (On)" : "Default (Off)";
        }
        return m == 1 ? "On" : "Off";
    }

    public static void setChatMode(long dialogId, int mode) {
        if (dialogId == 0) {
            return;
        }
        ensureInit();
        Map<Long, Boolean> o = chatOverrides;
        SharedPreferences p = prefs;
        if (o == null || p == null) {
            return;
        }
        Set<String> onSet = new HashSet<>(p.getStringSet(KEY_CHAT_ON, Collections.emptySet()));
        Set<String> offSet = new HashSet<>(p.getStringSet(KEY_CHAT_OFF, Collections.emptySet()));
        onSet.remove(String.valueOf(dialogId));
        offSet.remove(String.valueOf(dialogId));
        if (mode == 1) {
            o.put(dialogId, Boolean.TRUE);
            onSet.add(String.valueOf(dialogId));
        } else if (mode == 0) {
            o.put(dialogId, Boolean.FALSE);
            offSet.add(String.valueOf(dialogId));
        } else {
            o.remove(dialogId);
        }
        p.edit().putStringSet(KEY_CHAT_ON, onSet).putStringSet(KEY_CHAT_OFF, offSet).apply();
    }

    public static void showModePickerDialog(BaseFragment fragment, long dialogId, Runnable onChanged) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        final Activity activity = fragment.getParentActivity();
        String[] options = {
                "Default — follow global (" + (enabled ? "On" : "Off") + ")",
                "On — keep messages deleted by the sender in this chat",
                "Off — delete normally in this chat"
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, fragment.getResourceProvider());
        builder.setTitle("Anti-delete");
        builder.setSubtitle(DialogObject.getShortName(dialogId) + " — current: " + getChatModeName(dialogId));
        builder.setItems(options, (dialogInterface, which) -> {
            setChatMode(dialogId, which == 0 ? -1 : (which == 1 ? 1 : 0));
            if (onChanged != null) {
                onChanged.run();
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.show();
    }

    private static String key(long dialogId, int messageId) {
        return dialogId + ":" + messageId;
    }

    private static void pruneLocked(Set<String> h, Map<String, Long> times, Map<Integer, Long> pend, long now) {
        ArrayList<String> dead = null;
        for (Map.Entry<String, Long> e : times.entrySet()) {
            Long t = e.getValue();
            if (t != null && t != 0 && now - t > RETENTION_MS) {
                if (dead == null) {
                    dead = new ArrayList<>();
                }
                dead.add(e.getKey());
            }
        }
        if (dead != null) {
            for (String k : dead) {
                times.remove(k);
                h.remove(k);
            }
        }
        ArrayList<Integer> deadP = null;
        for (Map.Entry<Integer, Long> e : pend.entrySet()) {
            Long t = e.getValue();
            if (t != null && t != 0 && now - t > RETENTION_MS) {
                if (deadP == null) {
                    deadP = new ArrayList<>();
                }
                deadP.add(e.getKey());
            }
        }
        if (deadP != null) {
            for (Integer id : deadP) {
                pend.remove(id);
            }
        }
    }

    private static String oldestKey(Map<String, Long> times) {
        String oldest = null;
        long oldestTime = Long.MAX_VALUE;
        for (Map.Entry<String, Long> e : times.entrySet()) {
            long t = e.getValue() != null ? e.getValue() : 0;
            if (t < oldestTime) {
                oldestTime = t;
                oldest = e.getKey();
            }
        }
        return oldest;
    }

    /** Mark a message as held by anti-delete so the label persists across reloads. */
    public static synchronized void markHeld(long dialogId, int messageId) {
        ensureInit();
        Set<String> h = held;
        Map<String, Long> times = heldAt;
        if (h == null || times == null || prefs == null) {
            return;
        }
        long now = System.currentTimeMillis();
        String k = key(dialogId, messageId);
        pruneLocked(h, times, pending, now);
        if (!h.contains(k)) {
            if (h.size() >= MAX_ENTRIES) {
                String old = oldestKey(times);
                if (old != null) {
                    times.remove(old);
                    h.remove(old);
                }
            }
            h.add(k);
            times.put(k, now);
        } else {
            times.putIfAbsent(k, now);
        }
        if (pending != null) {
            pending.remove(messageId);
        }
        scheduleFlush();
    }

    /** Hold by message id only (non-channel deletes carry no dialog id yet). */
    public static synchronized void markPendingHeld(ArrayList<Integer> ids) {
        ensureInit();
        Map<Integer, Long> pend = pending;
        if (pend == null || prefs == null || ids == null) {
            return;
        }
        long now = System.currentTimeMillis();
        pruneLocked(held, heldAt, pend, now);
        for (int a = 0; a < ids.size(); a++) {
            Integer mid = ids.get(a);
            if (mid == null || mid <= 0) {
                continue;
            }
            if (pend.size() >= MAX_PENDING && !pend.containsKey(mid)) {
                Integer oldest = null;
                long oldestTime = Long.MAX_VALUE;
                for (Map.Entry<Integer, Long> e : pend.entrySet()) {
                    long t = e.getValue() != null ? e.getValue() : 0;
                    if (t < oldestTime) {
                        oldestTime = t;
                        oldest = e.getKey();
                    }
                }
                if (oldest != null) {
                    pend.remove(oldest);
                }
            }
            pend.put(mid, now);
        }
        scheduleFlush();
    }

    /** Turn a pending (dialog unknown) hold into a dialog-scoped hold if it is still pending. */
    public static void claimIfPending(long dialogId, int messageId) {
        Map<Integer, Long> pend = pending;
        if (pend != null && pend.containsKey(messageId)) {
            markHeld(dialogId, messageId);
        }
    }

    /**
     * Whether this message is held by anti-delete (persisted).
     * Fast, lock-free read for the render hotspot; assumes init() ran at app start
     * (held is volatile and populated in ApplicationLoader.onCreate before any render).
     */
    public static boolean isHeld(long dialogId, int messageId) {
        Set<String> h = held;
        if (h != null && dialogId != 0 && h.contains(dialogId + ":" + messageId)) {
            return true;
        }
        Map<Integer, Long> pend = pending;
        // pending entry = deleted before the dialog was known: honour it only when this chat has anti-delete on
        return pend != null && dialogId != 0 && pend.containsKey(messageId) && isEnabledForChat(dialogId);
    }

    /** Drop all held messages for a dialog (e.g. when its history is cleared). */
    public static synchronized void clearDialog(long dialogId) {
        ensureInit();
        Set<String> h = held;
        Map<String, Long> times = heldAt;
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
            if (times != null) {
                for (String k : toRemove) {
                    times.remove(k);
                }
            }
            scheduleFlush();
        }
    }

    /** Debounced persistence: 500 ms after the last change, committed on a background thread. */
    private static void scheduleFlush() {
        synchronized (LOCK) {
            if (flushScheduled) {
                return;
            }
            flushScheduled = true;
        }
        AndroidUtilities.runOnUIThread(() -> {
            synchronized (LOCK) {
                flushScheduled = false;
            }
            flush();
        }, 500);
    }

    /** Persist now (commit()); called from the debounce timer and when the app goes to background. */
    public static void flush() {
        SharedPreferences p = prefs;
        Set<String> h = held;
        Map<String, Long> times = heldAt;
        Map<Integer, Long> pend = pending;
        if (p == null || h == null || times == null) {
            return;
        }
        final HashSet<String> snap = new HashSet<>();
        for (String k : h) {
            Long t = times.get(k);
            snap.add(t != null ? k + "@" + t : k);
        }
        final HashSet<String> psnap = new HashSet<>();
        if (pend != null) {
            for (Map.Entry<Integer, Long> e : pend.entrySet()) {
                psnap.add(e.getKey() + "@" + e.getValue());
            }
        }
        final SharedPreferences.Editor editor = p.edit()
                .putStringSet(KEY_HELD, snap)
                .putStringSet(KEY_PENDING, psnap);
        Utilities.globalQueue.postRunnable(editor::commit);
    }
}
