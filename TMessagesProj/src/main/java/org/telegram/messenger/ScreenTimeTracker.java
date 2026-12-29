/*
 * Screen Time Tracker for Telegram
 * Tracks per-chat daily screen time (like Digital Wellbeing).
 * Stores elapsed milliseconds per dialog_id per day in SharedPreferences.
 * Supports per-chat time limits with in-app notification when reached.
 * Also tracks hourly distribution (which hour of the day time is spent).
 * Supports per-chat live timer visibility toggle.
 */
package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

public class ScreenTimeTracker {

    private static final int SCHEMA_VERSION = 2;

    private static ScreenTimeTracker instance;
    private final SharedPreferences prefs;
    private final SharedPreferences limitPrefs;
    private final SharedPreferences timerPrefs;

    private long currentDialogId = 0;
    private long currentStartTime = 0;
    private boolean tracking = false;
    private boolean otherTracking = false;
    private long otherStartTime = 0;
    private boolean appInBackground = false;

    private final Set<Long> alreadyAlerted = new HashSet<>();

    public interface LimitReachedListener {
        void onLimitReached(long dialogId, long limitMs);
    }
    private LimitReachedListener limitListener;

    public static boolean antiDeleteEnabled = false;

    // === HELLEGRAM_FIX: screentime_threading ===
    // Serialize access to shared tracking state (reads from UI-second runnables, writes from
    // onResume/onPause and possibly from the network thread at instance creation).
    private final Object lock = new Object();

    private ScreenTimeTracker() {
        prefs = ApplicationLoader.applicationContext.getSharedPreferences("screentime", Context.MODE_PRIVATE);
        limitPrefs = ApplicationLoader.applicationContext.getSharedPreferences("screentime_limits", Context.MODE_PRIVATE);
        timerPrefs = ApplicationLoader.applicationContext.getSharedPreferences("screentime_timer", Context.MODE_PRIVATE);
        antiDeleteEnabled = timerPrefs.getBoolean("anti_delete_enabled", false);

        // Schema migration
        int version = prefs.getInt("schema_version", 1);
        if (version < SCHEMA_VERSION) {
            // v1 -> v2: keys already per-day; no transformation needed
            prefs.edit().putInt("schema_version", SCHEMA_VERSION).apply();
        }

        pruneIfNeeded();
    }

    public boolean isAntiDeleteEnabled() {
        return antiDeleteEnabled;
    }

    public void setAntiDeleteEnabled(boolean enabled) {
        antiDeleteEnabled = enabled;
        timerPrefs.edit().putBoolean("anti_delete_enabled", enabled).apply();
        AntiDeleteStore.setEnabled(enabled); // === HELLEGRAM_FIX: antidelete_thread ===
    }

    public boolean toggleAntiDelete() {
        setAntiDeleteEnabled(!antiDeleteEnabled);
        return antiDeleteEnabled;
    }

    public static synchronized ScreenTimeTracker getInstance() {
        if (instance == null) {
            instance = new ScreenTimeTracker();
        }
        return instance;
    }

    // ===== Pruning =====

    private void pruneIfNeeded() {
        // === HELLEGRAM_FIX: screentime_threading ===
        // Never prune on the calling thread (startup or UI-thread onResume): run on the global
        // background queue so SharedPreferences getAll/apply() never block the UI thread.
        Utilities.globalQueue.postRunnable(new Runnable() {
            @Override
            public void run() {
                pruneIfNeededInternal();
            }
        });
    }

    private void pruneIfNeededInternal() {
        long now = System.currentTimeMillis();
        String today = ScreenTimeDateLogic.todayKey(TimeZone.getDefault());
        String lastPrune = prefs.getString("last_prune_day", "");
        if (today.equals(lastPrune)) return;

        String cutoff = ScreenTimeDateLogic.retentionCutoffDayKey(TimeZone.getDefault(), 31);
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.length() >= 8 && key.substring(0, 8).matches("\\d{8}")) {
                if (key.substring(0, 8).compareTo(cutoff) < 0) {
                    editor.remove(key);
                }
            }
        }
        editor.putString("last_prune_day", today);
        editor.apply();
    }

    // ===== Day keys =====

    private String dayKey(long timeMillis) {
        return ScreenTimeDateLogic.dayKey(timeMillis, TimeZone.getDefault());
    }

    private String todayKey() {
        return ScreenTimeDateLogic.todayKey(TimeZone.getDefault());
    }

    private String chatDayKey(String dayKey, long dialogId) {
        return dayKey + "_" + dialogId;
    }

    private String hourKey(String dayKey, long dialogId, int hour) {
        return dayKey + "_h" + hour + "_" + dialogId;
    }

    private String hourTotalKey(String dayKey, int hour) {
        return dayKey + "_hour" + hour;
    }

    private String msgCountKey(String dayKey, long dialogId) {
        return dayKey + "_msgcount_" + dialogId;
    }

    // ===== Chat tracking =====

    public synchronized void onChatResumed(long dialogId) {
        if (otherTracking) {
            flushOther();
            otherTracking = false;
        }
        flushCurrent();
        currentDialogId = dialogId;
        currentStartTime = System.currentTimeMillis();
        tracking = true;
        appInBackground = false;
        pruneIfNeeded(); // once per day
    }

    public synchronized void onChatPaused(long dialogId) {
        flushCurrent();
        if (appInBackground) {
            tracking = false;
            currentDialogId = 0;
            return;
        }
        if (dialogId != currentDialogId) {
            return;
        }
        tracking = false;
        currentDialogId = 0;
        onOtherResumed();
    }

    // ===== Other (non-chat) screen time tracking =====

    public synchronized void onOtherResumed() {
        appInBackground = false;
        if (tracking) {
            flushCurrent();
            tracking = false;
            currentDialogId = 0;
        }
        if (!otherTracking) {
            otherTracking = true;
            otherStartTime = System.currentTimeMillis();
        }
    }

    public synchronized void onOtherPaused() {
        appInBackground = true;
        flushCurrent();
        flushOther();
        tracking = false;
        currentDialogId = 0;
        otherTracking = false;
    }

    private synchronized void flushOther() {
        if (otherTracking && otherStartTime > 0) {
            long now = System.currentTimeMillis();
            long elapsed = now - otherStartTime;
            if (elapsed > 0 && elapsed < 86400000L) {
                flushOtherRange(otherStartTime, now, elapsed);
            }
        }
        otherStartTime = System.currentTimeMillis();
    }

    private void flushOtherRange(long start, long end, long elapsed) {
        long segStart = start;
        while (segStart < end) {
            String dayKey = dayKey(segStart);
            long segEnd = ScreenTimeDateLogic.dayEndMillis(dayKey, TimeZone.getDefault());
            long chunkEnd = Math.min(end, segEnd);
            long chunk = chunkEnd - segStart;
            if (chunk > 0) {
                String key = dayKey + "_other";
                long newTotal = prefs.getLong(key, 0) + chunk;
                prefs.edit().putLong(key, newTotal).apply();
                recordHourlyOther(dayKey, segStart, chunkEnd, chunk);
            }
            segStart = chunkEnd;
        }
    }

    public synchronized long getOtherTimeToday() {
        flushOther();
        if (otherTracking && otherStartTime > 0) {
            return prefs.getLong(todayKey() + "_other", 0) + (System.currentTimeMillis() - otherStartTime);
        }
        return prefs.getLong(todayKey() + "_other", 0);
    }

    public long getOtherTimeForDay(String dayKey) {
        if (todayKey().equals(dayKey)) {
            return getOtherTimeToday();
        }
        return prefs.getLong(dayKey + "_other", 0);
    }

    private synchronized void flushCurrent() {
        if (tracking && currentDialogId != 0 && currentStartTime > 0) {
            long now = System.currentTimeMillis();
            long elapsed = now - currentStartTime;
            if (elapsed > 0 && elapsed < 86400000L) {
                long segStart = currentStartTime;
                while (segStart < now) {
                    String dayKey = dayKey(segStart);
                    long segEnd = ScreenTimeDateLogic.dayEndMillis(dayKey, TimeZone.getDefault());
                    long chunkEnd = Math.min(now, segEnd);
                    long chunk = chunkEnd - segStart;
                    if (chunk > 0) {
                        String key = chatDayKey(dayKey, currentDialogId);
                        long newTotal = prefs.getLong(key, 0) + chunk;
                        prefs.edit().putLong(key, newTotal).apply();
                        recordHourly(dayKey, currentDialogId, segStart, chunkEnd, chunk);
                        checkLimit(currentDialogId, newTotal);
                    }
                    segStart = chunkEnd;
                }
            }
        }
        currentStartTime = System.currentTimeMillis();
    }

    public synchronized long getLiveChatTime(long dialogId) {
        long base = prefs.getLong(chatDayKey(todayKey(), dialogId), 0);
        if (tracking && currentDialogId == dialogId && currentStartTime > 0) {
            long now = System.currentTimeMillis();
            String dayStartKey = todayKey();
            long dayStart = ScreenTimeDateLogic.dayStartMillis(dayStartKey, TimeZone.getDefault());
            long liveStart = Math.max(currentStartTime, dayStart);
            if (now > liveStart) {
                base += (now - liveStart);
            }
        }
        return base;
    }

    // ===== Hourly recording =====

    private void recordHourly(String dayKey, long dialogId, long start, long end, long elapsed) {
        SharedPreferences.Editor editor = prefs.edit();
        long cur = start;
        long remaining = elapsed;
        while (remaining > 0 && cur < end) {
            Calendar cal = Calendar.getInstance(TimeZone.getDefault());
            cal.setTimeInMillis(cur);
            int hour = cal.get(Calendar.HOUR_OF_DAY);
            long hourEnd = ScreenTimeDateLogic.dayStartMillis(dayKey, TimeZone.getDefault()) + (hour + 1) * 3600000L;
            long chunk = Math.min(remaining, hourEnd - cur);
            if (chunk > 0) {
                editor.putLong(hourKey(dayKey, dialogId, hour), prefs.getLong(hourKey(dayKey, dialogId, hour), 0) + chunk);
                editor.putLong(hourTotalKey(dayKey, hour), prefs.getLong(hourTotalKey(dayKey, hour), 0) + chunk);
                remaining -= chunk;
                cur += chunk;
            } else {
                break;
            }
        }
        editor.apply();
    }

    private void recordHourlyOther(String dayKey, long start, long end, long elapsed) {
        SharedPreferences.Editor editor = prefs.edit();
        long cur = start;
        long remaining = elapsed;
        while (remaining > 0 && cur < end) {
            Calendar cal = Calendar.getInstance(TimeZone.getDefault());
            cal.setTimeInMillis(cur);
            int hour = cal.get(Calendar.HOUR_OF_DAY);
            long hourEnd = ScreenTimeDateLogic.dayStartMillis(dayKey, TimeZone.getDefault()) + (hour + 1) * 3600000L;
            long chunk = Math.min(remaining, hourEnd - cur);
            if (chunk > 0) {
                editor.putLong(hourTotalKey(dayKey, hour), prefs.getLong(hourTotalKey(dayKey, hour), 0) + chunk);
                remaining -= chunk;
                cur += chunk;
            } else {
                break;
            }
        }
        editor.apply();
    }

    private synchronized void checkLimit(long dialogId, long totalMs) {
        long limit = getLimit(dialogId);
        if (limit > 0 && totalMs >= limit && !alreadyAlerted.contains(dialogId)) {
            alreadyAlerted.add(dialogId);
            if (limitListener != null) {
                limitListener.onLimitReached(dialogId, limit);
            }
        }
    }

    public synchronized boolean checkLimitLive(long dialogId) {
        long limit = getLimit(dialogId);
        if (limit <= 0) return false;
        long total = getLiveChatTime(dialogId);
        if (total >= limit && !alreadyAlerted.contains(dialogId)) {
            alreadyAlerted.add(dialogId);
            if (limitListener != null) {
                limitListener.onLimitReached(dialogId, limit);
            }
            return true;
        }
        return false;
    }

    // ===== Limit management =====

    public void setLimit(long dialogId, long limitMs) {
        if (limitMs <= 0) {
            limitPrefs.edit().remove(String.valueOf(dialogId)).apply();
        } else {
            limitPrefs.edit().putLong(String.valueOf(dialogId), limitMs).apply();
        }
    }

    public long getLimit(long dialogId) {
        return limitPrefs.getLong(String.valueOf(dialogId), 0);
    }

    public boolean hasLimit(long dialogId) {
        return limitPrefs.getLong(String.valueOf(dialogId), 0) > 0;
    }

    public void removeLimit(long dialogId) {
        limitPrefs.edit().remove(String.valueOf(dialogId)).apply();
    }

    // ===== Timer visibility =====

    public void setTimerVisible(long dialogId, boolean visible) {
        timerPrefs.edit().putBoolean(String.valueOf(dialogId), visible).apply();
    }

    public boolean isTimerVisible(long dialogId) {
        if (!isGlobalTimerEnabled()) return false;
        return timerPrefs.getBoolean(String.valueOf(dialogId), true);
    }

    public boolean toggleTimerVisible(long dialogId) {
        boolean newVal = !timerPrefs.getBoolean(String.valueOf(dialogId), true);
        setTimerVisible(dialogId, newVal);
        return newVal;
    }

    // ===== Global timer toggle =====

    private static final String GLOBAL_TIMER_KEY = "global_timer_enabled";

    public boolean isGlobalTimerEnabled() {
        return timerPrefs.getBoolean(GLOBAL_TIMER_KEY, true);
    }

    public void setGlobalTimerEnabled(boolean enabled) {
        timerPrefs.edit().putBoolean(GLOBAL_TIMER_KEY, enabled).apply();
    }

    public boolean toggleGlobalTimer() {
        boolean newVal = !isGlobalTimerEnabled();
        setGlobalTimerEnabled(newVal);
        return newVal;
    }

    // ===== Listener =====

    public synchronized void setLimitReachedListener(LimitReachedListener listener) {
        this.limitListener = listener;
    }

    public synchronized void resetAlert(long dialogId) {
        alreadyAlerted.remove(dialogId);
    }

    public String getOldestStoredDay() {
        String oldest = null;
        for (String key : prefs.getAll().keySet()) {
            if (key.length() >= 8 && key.substring(0, 8).matches("\\d{8}")) {
                String day = key.substring(0, 8);
                if (oldest == null || day.compareTo(oldest) < 0) {
                    oldest = day;
                }
            }
        }
        return oldest;
    }

    // ===== Message counts (per chat, per day) =====

    public int getMessageCountToday(long dialogId) {
        return prefs.getInt(msgCountKey(todayKey(), dialogId), 0);
    }

    public int getMessageCountForDay(String dayKey, long dialogId) {
        return prefs.getInt(msgCountKey(dayKey, dialogId), 0);
    }

    public int getMessageCountTodayTotal() {
        String prefix = todayKey() + "_msgcount_";
        int total = 0;
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(prefix)) {
                total += prefs.getInt(key, 0);
            }
        }
        return total;
    }

    public void incrementMessageCount(long dialogId) {
        if (dialogId == 0) return;
        String key = msgCountKey(todayKey(), dialogId);
        prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).apply();
    }

    // ===== Data queries =====

    public synchronized long getChatTimeToday(long dialogId) {
        flushCurrent();
        return prefs.getLong(chatDayKey(todayKey(), dialogId), 0);
    }

    public long getChatTimeForDay(String dayKey, long dialogId) {
        if (todayKey().equals(dayKey)) {
            return getChatTimeToday(dialogId);
        }
        return prefs.getLong(chatDayKey(dayKey, dialogId), 0);
    }

    public synchronized long getTodayTotal() {
        flushCurrent();
        flushOther();
        long total = 0;
        String prefix = todayKey() + "_";
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(prefix) && !key.contains("_hour") && !key.contains("_h") && !key.contains("_msgcount_")) {
                total += prefs.getLong(key, 0);
            }
        }
        return total;
    }

    public long getDayTotal(String dayKey) {
        if (todayKey().equals(dayKey)) {
            return getTodayTotal();
        }
        long total = 0;
        String prefix = dayKey + "_";
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(prefix) && !key.contains("_hour") && !key.contains("_h") && !key.contains("_msgcount_")) {
                total += prefs.getLong(key, 0);
            }
        }
        return total;
    }

    public List<long[]> getTodayPerChat() {
        flushCurrent();
        flushOther();
        String prefix = todayKey() + "_";
        List<long[]> list = new ArrayList<>();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(prefix) && !key.contains("_hour") && !key.contains("_h") && !key.contains("_msgcount_")) {
                try {
                    long did = Long.parseLong(key.substring(prefix.length()));
                    long ms = prefs.getLong(key, 0);
                    if (ms > 1000) {
                        list.add(new long[]{did, ms});
                    }
                } catch (NumberFormatException ignored) {}
            }
        }
        list.sort((a, b) -> Long.compare(b[1], a[1]));
        return list;
    }

    public List<long[]> getDayPerChat(String dayKey) {
        if (todayKey().equals(dayKey)) {
            return getTodayPerChat();
        }
        String prefix = dayKey + "_";
        List<long[]> list = new ArrayList<>();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(prefix) && !key.contains("_hour") && !key.contains("_h") && !key.contains("_msgcount_")) {
                try {
                    long did = Long.parseLong(key.substring(prefix.length()));
                    long ms = prefs.getLong(key, 0);
                    if (ms > 1000) {
                        list.add(new long[]{did, ms});
                    }
                } catch (NumberFormatException ignored) {}
            }
        }
        list.sort((a, b) -> Long.compare(b[1], a[1]));
        return list;
    }

    public long getWeekTotal(long dialogId) {
        long total = 0;
        String[] days = ScreenTimeDateLogic.weekDayKeys(
                ScreenTimeDateLogic.weekStartKey(todayKey(), Locale.getDefault(), TimeZone.getDefault()),
                Locale.getDefault(), TimeZone.getDefault());
        for (String day : days) {
            total += getChatTimeForDay(day, dialogId);
        }
        return total;
    }

    public long getWeekTotalAll() {
        long total = 0;
        String[] days = ScreenTimeDateLogic.weekDayKeys(
                ScreenTimeDateLogic.weekStartKey(todayKey(), Locale.getDefault(), TimeZone.getDefault()),
                Locale.getDefault(), TimeZone.getDefault());
        for (String day : days) {
            total += getDayTotal(day);
        }
        return total;
    }

    public long getWeekTotalForKeys(String[] days) {
        long total = 0;
        for (String day : days) {
            total += getDayTotal(day);
        }
        return total;
    }

    public List<long[]> getWeekPerChat() {
        String[] days = ScreenTimeDateLogic.weekDayKeys(
                ScreenTimeDateLogic.weekStartKey(todayKey(), Locale.getDefault(), TimeZone.getDefault()),
                Locale.getDefault(), TimeZone.getDefault());
        return getPerChatForDays(days);
    }

    public List<long[]> getPerChatForDays(String[] days) {
        java.util.Map<Long, Long> totals = new java.util.HashMap<>();
        for (String day : days) {
            String prefix = day + "_";
            for (String key : prefs.getAll().keySet()) {
                if (key.startsWith(prefix) && !key.contains("_hour") && !key.contains("_h") && !key.contains("_msgcount_")) {
                    try {
                        long did = Long.parseLong(key.substring(prefix.length()));
                        totals.put(did, totals.getOrDefault(did, 0L) + prefs.getLong(key, 0));
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        List<long[]> list = new ArrayList<>();
        for (java.util.Map.Entry<Long, Long> e : totals.entrySet()) {
            if (e.getValue() > 0) {
                list.add(new long[]{e.getKey(), e.getValue()});
            }
        }
        list.sort((a, b) -> Long.compare(b[1], a[1]));
        return list;
    }

    public long[] getHourlyDistribution() {
        flushCurrent();
        flushOther();
        return getDayHourly(todayKey());
    }

    public long[] getDayHourly(String dayKey) {
        long[] hours = new long[24];
        for (int h = 0; h < 24; h++) {
            hours[h] = prefs.getLong(hourTotalKey(dayKey, h), 0);
        }
        return hours;
    }

    public long[] getHourlyBoxPlot() {
        long[] hours = getHourlyDistribution();
        List<Long> active = new ArrayList<>();
        for (long h : hours) {
            if (h > 0) active.add(h);
        }
        if (active.isEmpty()) {
            return new long[]{0, 0, 0, 0, 0};
        }
        Long[] arr = active.toArray(new Long[0]);
        Arrays.sort(arr);
        int n = arr.length;
        long min = arr[0];
        long max = arr[n - 1];
        long q1 = arr[n / 4];
        long median = n % 2 == 0 ? (arr[n/2 - 1] + arr[n/2]) / 2 : arr[n / 2];
        long q3 = arr[3 * n / 4];
        return new long[]{min, q1, median, q3, max};
    }

    public long[] getDayBoxPlot(String dayKey) {
        long[] hours = getDayHourly(dayKey);
        List<Long> active = new ArrayList<>();
        for (long h : hours) {
            if (h > 0) active.add(h);
        }
        if (active.isEmpty()) {
            return new long[]{0, 0, 0, 0, 0};
        }
        Long[] arr = active.toArray(new Long[0]);
        Arrays.sort(arr);
        int n = arr.length;
        long min = arr[0];
        long max = arr[n - 1];
        long q1 = arr[n / 4];
        long median = n % 2 == 0 ? (arr[n/2 - 1] + arr[n/2]) / 2 : arr[n / 2];
        long q3 = arr[3 * n / 4];
        return new long[]{min, q1, median, q3, max};
    }

    // LRI/RLI/PFI Unicode marks to isolate Latin/number runs in RTL context,
    // preventing bidi reordering from scrambling "1h 5m" into "h1 5m" etc.
    private static final String LRI = "\u2066";
    private static final String PDI = "\u2069";

    public static String formatDuration(long ms) {
        long totalSeconds = ms / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        String result;
        if (hours > 0) {
            result = hours + "h " + minutes + "m";
        } else if (minutes > 0) {
            result = minutes + "m " + seconds + "s";
        } else {
            result = seconds + "s";
        }
        return LRI + result + PDI;
    }

    public static String formatDurationShort(long ms) {
        long totalSeconds = ms / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        String result;
        if (hours > 0) {
            result = String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        } else {
            result = String.format(Locale.US, "%d:%02d", minutes, seconds);
        }
        return LRI + result + PDI;
    }

    public synchronized void resetToday() {
        String prefix = todayKey() + "_";
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : new ArrayList<>(prefs.getAll().keySet())) {
            if (key.startsWith(prefix)) {
                editor.remove(key);
            }
        }
        editor.apply();
        alreadyAlerted.clear();
        otherTracking = false;
        otherStartTime = 0;
    }
}
