/*
 * Screen Time date/week/retention logic — pure Java, no Android dependencies.
 * Used by ScreenTimeTracker and ScreenTimeActivity for date calculations.
 */
package org.telegram.messenger;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

public final class ScreenTimeDateLogic {

    private static final SimpleDateFormat DAY_FMT = new SimpleDateFormat("yyyyMMdd", Locale.US);
    private static final SimpleDateFormat HUMAN_DAY_FMT = new SimpleDateFormat("EEE, MMM d", Locale.getDefault());

    private ScreenTimeDateLogic() {}

    // ===== Day keys =====

    public static Date parseDayKey(String dayKey, TimeZone tz) {
        try {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd", Locale.US);
            fmt.setTimeZone(tz);
            return fmt.parse(dayKey);
        } catch (Exception e) {
            return new Date();
        }
    }

    public static String dayKey(long timeMillis, TimeZone tz) {
        Calendar cal = Calendar.getInstance(tz);
        cal.setTimeInMillis(timeMillis);
        return DAY_FMT.format(cal.getTime());
    }

    public static String dayKey(Calendar cal) {
        return DAY_FMT.format(cal.getTime());
    }

    public static String todayKey(TimeZone tz) {
        return dayKey(System.currentTimeMillis(), tz);
    }

    public static long dayStartMillis(String dayKey, TimeZone tz) {
        try {
            Date d = DAY_FMT.parse(dayKey);
            Calendar cal = Calendar.getInstance(tz);
            cal.setTime(d);
            cal.set(Calendar.HOUR_OF_DAY, 0);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal.getTimeInMillis();
        } catch (Exception e) {
            return 0;
        }
    }

    public static long dayEndMillis(String dayKey, TimeZone tz) {
        long start = dayStartMillis(dayKey, tz);
        return start + 86400000L; // exclusive
    }

    // ===== Week calculations =====

    public static int firstDayOfWeek(Locale locale) {
        Calendar cal = Calendar.getInstance(TimeZone.getDefault(), locale);
        return cal.getFirstDayOfWeek(); // Calendar.SUNDAY=1, MONDAY=2, etc.
    }

    public static String weekStartKey(String dayKey, Locale locale, TimeZone tz) {
        Calendar cal = Calendar.getInstance(tz, locale);
        try {
            cal.setTime(DAY_FMT.parse(dayKey));
        } catch (Exception e) {
            cal.setTimeInMillis(System.currentTimeMillis());
        }
        int firstDow = cal.getFirstDayOfWeek();
        int currentDow = cal.get(Calendar.DAY_OF_WEEK);
        int diff = (currentDow - firstDow + 7) % 7;
        cal.add(Calendar.DAY_OF_MONTH, -diff);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return DAY_FMT.format(cal.getTime());
    }

    public static String[] weekDayKeys(String weekStartKey, Locale locale, TimeZone tz) {
        String[] keys = new String[7];
        Calendar cal = Calendar.getInstance(tz, locale);
        try {
            cal.setTime(DAY_FMT.parse(weekStartKey));
        } catch (Exception e) {
            cal.setTimeInMillis(System.currentTimeMillis());
            int firstDow = cal.getFirstDayOfWeek();
            int currentDow = cal.get(Calendar.DAY_OF_WEEK);
            int diff = (currentDow - firstDow + 7) % 7;
            cal.add(Calendar.DAY_OF_MONTH, -diff);
        }
        for (int i = 0; i < 7; i++) {
            keys[i] = DAY_FMT.format(cal.getTime());
            cal.add(Calendar.DAY_OF_MONTH, 1);
        }
        return keys;
    }

    public static String addDays(String dayKey, int delta, TimeZone tz) {
        Calendar cal = Calendar.getInstance(tz);
        try {
            cal.setTime(DAY_FMT.parse(dayKey));
        } catch (Exception e) {
            return dayKey;
        }
        cal.add(Calendar.DAY_OF_MONTH, delta);
        return DAY_FMT.format(cal.getTime());
    }

    public static String addWeeks(String weekStartKey, int delta, TimeZone tz) {
        Calendar cal = Calendar.getInstance(tz);
        try {
            cal.setTime(DAY_FMT.parse(weekStartKey));
        } catch (Exception e) {
            return weekStartKey;
        }
        cal.add(Calendar.WEEK_OF_YEAR, delta);
        return DAY_FMT.format(cal.getTime());
    }

    // ===== Human-readable labels =====

    public static String formatDayHuman(String dayKey, Locale locale, TimeZone tz) {
        try {
            Date d = DAY_FMT.parse(dayKey);
            SimpleDateFormat fmt = new SimpleDateFormat("EEE, MMM d", locale);
            fmt.setTimeZone(tz);
            return fmt.format(d);
        } catch (Exception e) {
            return dayKey;
        }
    }

    public static String formatWeekRange(String weekStartKey, Locale locale, TimeZone tz) {
        String[] days = weekDayKeys(weekStartKey, locale, tz);
        try {
            Date start = DAY_FMT.parse(days[0]);
            Date end = DAY_FMT.parse(days[6]);
            SimpleDateFormat fmt = new SimpleDateFormat("MMM d", locale);
            fmt.setTimeZone(tz);
            return fmt.format(start) + " – " + fmt.format(end);
        } catch (Exception e) {
            return weekStartKey;
        }
    }

    // ===== Retention =====

    /** Return cutoff dayKey (inclusive): keep days >= cutoff. */
    public static String retentionCutoffDayKey(TimeZone tz, int windowDays) {
        Calendar cal = Calendar.getInstance(tz);
        cal.setTimeInMillis(System.currentTimeMillis());
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        cal.add(Calendar.DAY_OF_MONTH, -(windowDays - 1));
        return DAY_FMT.format(cal.getTime());
    }
}
