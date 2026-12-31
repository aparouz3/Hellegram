/*
 * Screen Time Activity — shows per-chat daily screen time.
 * Custom canvas-based charts (no dependency on Telegram's chart package which
 * requires SharedUiComponents and has complex onMeasure behavior that crashes
 * when used outside StatisticActivity).
 * Features: bar chart per chat, hourly distribution curve, box plot,
 * small avatars (like Storage usage list), per-chat time limits with
 * in-app Bulletin notification, live timer display toggle per chat,
 * global timer on/off toggle, custom limit input.
 * Day/Week navigation with history, monthly pruning.
 */
package org.telegram.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.tlgen.TLGen_Chat;
import org.telegram.tlgen.TLGen_User;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.ScreenTimeDateLogic;
import org.telegram.messenger.ScreenTimeTracker;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeDescription;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

public class ScreenTimeActivity extends BaseFragment {

    private static final long OTHER_DIALOG_ID = Long.MIN_VALUE + 1; // special ID for "Other" (non-chat) time

    // View types
    private static final int TYPE_NAV_ROW = 0;
    private static final int TYPE_MODE_TOGGLE = 1;
    private static final int TYPE_TOTAL = 2;
    private static final int TYPE_TIMER_TOGGLE = 3;
    private static final int TYPE_JOINED_CHATS = 4;
    private static final int TYPE_DESC = 5;
    private static final int TYPE_CHART_HEADER = 6;
    private static final int TYPE_BAR_CHART = 7;
    private static final int TYPE_HOURLY_CHART = 8;
    private static final int TYPE_BOX_PLOT = 9;
    private static final int TYPE_CHART_DESC = 10;
    private static final int TYPE_WEEK_BARS = 11;
    private static final int TYPE_EMPTY = 12;

    private RecyclerListView listView;
    private ListAdapter adapter;
    private List<long[]> data;
    private long maxTime = 1;

    private long[] hourlyTotal;
    private long[] boxPlot;
    private int[] joinedCounts = {0, 0, 0};

    // Navigation state
    private boolean weekMode = false;
    private String selectedDay;      // yyyyMMdd
    private String selectedWeekStart; // yyyyMMdd (start of selected week)

    private String todayKey;
    private String currentWeekStart;
    private String oldestStoredDay;

    // Row types array (rebuilt on data changes)
    private int[] rowTypes = new int[0];

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(LocaleController.getString("ScreenTime_Title", R.string.ScreenTime_Title));
        actionBar.setAllowOverlayTitle(true);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });
        actionBar.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        actionBar.setTitleColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));

        fragmentView = new RecyclerListView(context);
        listView = (RecyclerListView) fragmentView;
        listView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        listView.setAdapter(adapter = new ListAdapter(context));
        listView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        listView.setOnItemClickListener((view, position) -> {
            int type = adapter.getItemViewType(position);
            if (type == TYPE_TOTAL) {
                if (weekMode) {
                    presentFragment(ScreenTimeBreakdownActivity.ofWeek(selectedWeekStart));
                } else {
                    presentFragment(ScreenTimeBreakdownActivity.ofDay(selectedDay));
                }
            } else if (type == TYPE_TIMER_TOGGLE) {
                boolean newVal = ScreenTimeTracker.getInstance().toggleGlobalTimer();
                refreshData();
                Bulletin.SimpleLayout layout = new Bulletin.SimpleLayout(getContext(), getResourceProvider());
                layout.imageView.setImageResource(R.drawable.msg_check_s);
                layout.textView.setText(newVal ? "Timer enabled in chat list" : "Timer disabled in chat list");
                Bulletin.make(this, layout, 2500).show();
            } else if (type == TYPE_MODE_TOGGLE) {
                weekMode = !weekMode;
                rebuildAndRefresh();
            }
        });

        return fragmentView;
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshData();
    }

    @Override
    public void onPause() {
        super.onPause();
    }

    private void rebuildAndRefresh() {
        rowTypes = rebuildRows();
        refreshData();
    }

    private int[] rebuildRows() {
        List<Integer> types = new ArrayList<>();
        TimeZone tz = TimeZone.getDefault();
        Locale locale = Locale.getDefault();

        // Common: nav row + mode toggle
        types.add(TYPE_NAV_ROW);
        types.add(TYPE_MODE_TOGGLE);

        if (weekMode) {
            // Week view
            types.add(TYPE_TOTAL);         // Week total
            types.add(TYPE_TIMER_TOGGLE);  // global timer toggle
            types.add(TYPE_JOINED_CHATS);  // chats joined
            types.add(TYPE_DESC);          // description
            types.add(TYPE_CHART_HEADER);  // "Daily Breakdown"
            types.add(TYPE_WEEK_BARS);     // 7 bars
            types.add(TYPE_CHART_DESC);    // desc
        } else {
            // Day view
            types.add(TYPE_TOTAL);         // Day total
            types.add(TYPE_TIMER_TOGGLE);
            types.add(TYPE_JOINED_CHATS);
            types.add(TYPE_DESC);

            boolean hasData = !data.isEmpty() || ScreenTimeTracker.getInstance().getDayTotal(selectedDay) > 0;
            if (hasData) {
                types.add(TYPE_CHART_HEADER);
                types.add(TYPE_BAR_CHART);
                types.add(TYPE_CHART_DESC);
                types.add(TYPE_CHART_HEADER);
                types.add(TYPE_HOURLY_CHART);
                types.add(TYPE_CHART_DESC);
                types.add(TYPE_CHART_HEADER);
                types.add(TYPE_BOX_PLOT);
                types.add(TYPE_CHART_DESC);
            } else {
                types.add(TYPE_EMPTY);
            }
        }

        int[] arr = new int[types.size()];
        for (int i = 0; i < types.size(); i++) {
            arr[i] = types.get(i);
        }
        return arr;
    }

    private int getJoinedChatsPosition() {
        for (int i = 0; i < rowTypes.length; i++) {
            if (rowTypes[i] == TYPE_JOINED_CHATS) return i;
        }
        return -1;
    }

    private void refreshData() {
        ScreenTimeTracker tracker = ScreenTimeTracker.getInstance();
        TimeZone tz = TimeZone.getDefault();
        Locale locale = Locale.getDefault();

        todayKey = ScreenTimeDateLogic.todayKey(tz);
        currentWeekStart = ScreenTimeDateLogic.weekStartKey(todayKey, locale, tz);
        oldestStoredDay = tracker.getOldestStoredDay();

        if (selectedDay == null) {
            selectedDay = todayKey;
        }
        if (selectedWeekStart == null) {
            selectedWeekStart = currentWeekStart;
        }

        // Ensure selected day is within bounds
        if (oldestStoredDay != null && selectedDay.compareTo(oldestStoredDay) < 0) {
            selectedDay = oldestStoredDay;
        }
        if (selectedDay.compareTo(todayKey) > 0) {
            selectedDay = todayKey;
        }
        // Ensure selected week is within bounds
        if (oldestStoredDay != null) {
            String oldestWeekStart = ScreenTimeDateLogic.weekStartKey(oldestStoredDay, locale, tz);
            if (selectedWeekStart.compareTo(oldestWeekStart) < 0) {
                selectedWeekStart = oldestWeekStart;
            }
        }
        if (selectedWeekStart.compareTo(currentWeekStart) > 0) {
            selectedWeekStart = currentWeekStart;
        }

        if (weekMode) {
            loadWeekData();
        } else {
            loadDayData();
        }

        // Load joined chats count off UI thread
        Utilities.globalQueue.postRunnable(() -> {
            int[] counts;
            try {
                counts = getMessagesController().getJoinedChatsCounts();
            } catch (Exception e) {
                counts = null;
            }
            if (counts != null) {
                final int[] finalCounts = counts;
                AndroidUtilities.runOnUIThread(() -> {
                    joinedCounts = finalCounts;
                    if (adapter != null) {
                        int pos = getJoinedChatsPosition();
                        if (pos >= 0) adapter.notifyItemChanged(pos);
                    }
                });
            }
        });

        rowTypes = rebuildRows();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void loadDayData() {
        ScreenTimeTracker tracker = ScreenTimeTracker.getInstance();
        TimeZone tz = TimeZone.getDefault();
        data = tracker.getDayPerChat(selectedDay);
        long otherMs = tracker.getOtherTimeForDay(selectedDay);
        if (otherMs > 1000) {
            data.add(new long[]{OTHER_DIALOG_ID, otherMs});
            data.sort((a, b) -> Long.compare(b[1], a[1]));
        }
        maxTime = 1;
        if (data != null) {
            for (long[] entry : data) {
                if (entry[1] > maxTime) {
                    maxTime = entry[1];
                }
            }
        }
        hourlyTotal = tracker.getDayHourly(selectedDay);
        boxPlot = tracker.getDayBoxPlot(selectedDay);
    }

    private void loadWeekData() {
        ScreenTimeTracker tracker = ScreenTimeTracker.getInstance();
        Locale locale = Locale.getDefault();
        TimeZone tz = TimeZone.getDefault();
        String[] days = ScreenTimeDateLogic.weekDayKeys(selectedWeekStart, locale, tz);
        data = tracker.getPerChatForDays(days);
        // Add "Other" for the week
        long otherTotal = 0;
        for (String day : days) {
            otherTotal += tracker.getOtherTimeForDay(day);
        }
        if (otherTotal > 1000) {
            data.add(new long[]{OTHER_DIALOG_ID, otherTotal});
            data.sort((a, b) -> Long.compare(b[1], a[1]));
        }
        maxTime = 1;
        if (data != null) {
            for (long[] entry : data) {
                if (entry[1] > maxTime) {
                    maxTime = entry[1];
                }
            }
        }
        // Hourly/box for week: aggregate
        hourlyTotal = new long[24];
        for (String day : days) {
            long[] dayHourly = tracker.getDayHourly(day);
            for (int i = 0; i < 24; i++) {
                hourlyTotal[i] += dayHourly[i];
            }
        }
        // Box plot for week
        List<Long> activeHours = new ArrayList<>();
        for (long v : hourlyTotal) {
            if (v > 0) activeHours.add(v);
        }
        if (activeHours.isEmpty()) {
            boxPlot = new long[]{0, 0, 0, 0, 0};
        } else {
            Long[] arr = activeHours.toArray(new Long[0]);
            java.util.Arrays.sort(arr);
            int n = arr.length;
            long min = arr[0];
            long max = arr[n - 1];
            long q1 = arr[n / 4];
            long median = n % 2 == 0 ? (arr[n/2 - 1] + arr[n/2]) / 2 : arr[n / 2];
            long q3 = arr[3 * n / 4];
            boxPlot = new long[]{min, q1, median, q3, max};
        }
    }

    private TLGen_User getUser(long dialogId) {
        try {
            return getMessagesController().getUser(dialogId);
        } catch (Exception e) {
            return null;
        }
    }

    private TLGen_Chat getChat(long dialogId) {
        try {
            return getMessagesController().getChat(-dialogId);
        } catch (Exception e) {
            return null;
        }
    }

    private String getChatName(long dialogId) {
        if (dialogId == OTHER_DIALOG_ID) {
            return "Other";
        }
        TLGen_User user = getUser(dialogId);
        if (user != null) {
            return UserObject.getUserName(user);
        }
        TLGen_Chat chat = getChat(dialogId);
        if (chat != null) {
            return chat.title;
        }
        return "Unknown";
    }

    private void showLimitDialog(long dialogId) {
        String chatName = getChatName(dialogId);
        ScreenTimeTracker tracker = ScreenTimeTracker.getInstance();
        long currentLimit = tracker.getLimit(dialogId);

        String[] options = {
            "Remove limit",
            "5 minutes",
            "15 minutes",
            "30 minutes",
            "1 hour",
            "2 hours",
            "Custom..."
        };
        long[] optionValues = {0, 5*60*1000L, 15*60*1000L, 30*60*1000L, 60*60*1000L, 2*60*60*1000L, -1};

        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity(), getResourceProvider());
        builder.setTitle("Time limit for " + chatName);
        builder.setItems(options, (dialog, which) -> {
            if (which == 6) {
                showCustomLimitDialog(dialogId, chatName);
            } else {
                applyLimit(dialogId, chatName, optionValues[which], options[which]);
            }
        });
        builder.setNegativeButton("Cancel", null);

        boolean timerVisible = tracker.isTimerVisible(dialogId);
        builder.setPositiveButton(timerVisible ? "Hide timer" : "Show timer", (d, w) -> {
            tracker.toggleTimerVisible(dialogId);
            refreshData();
        });
        // === FORWARD_SENSITIVITY START ===
        builder.setNeutralButton("Forwarding sensitivity: " + org.telegram.messenger.ForwardSensitivity.getModeName(dialogId), (d, w) -> {
            d.dismiss();
            org.telegram.messenger.ForwardSensitivity.showModePickerDialog(ScreenTimeActivity.this, dialogId);
            refreshData();
        });
        // === FORWARD_SENSITIVITY END ===

        builder.create().show();
    }

    private void showCustomLimitDialog(long dialogId, String chatName) {
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity(), getResourceProvider());
        builder.setTitle("Custom limit for " + chatName);

        LinearLayout container = new LinearLayout(getParentActivity());
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(16), AndroidUtilities.dp(24), AndroidUtilities.dp(8));

        TextView label = new TextView(getParentActivity());
        label.setText("Enter minutes:");
        label.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        container.addView(label, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        EditText input = new EditText(getParentActivity());
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("e.g. 45");
        input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setBackgroundDrawable(Theme.createEditTextDrawable(getParentActivity(), true));
        container.addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 0, 8, 0, 0));

        builder.setView(container);
        builder.setPositiveButton("Set", (d, w) -> {
            String text = input.getText().toString().trim();
            try {
                int minutes = Integer.parseInt(text);
                if (minutes > 0) {
                    applyLimit(dialogId, chatName, minutes * 60 * 1000L, minutes + " minutes");
                }
            } catch (NumberFormatException ignored) {}
        });
        builder.setNegativeButton("Cancel", null);
        builder.create().show();
        input.requestFocus();
    }

    private void applyLimit(long dialogId, String chatName, long limitMs, String label) {
        ScreenTimeTracker tracker = ScreenTimeTracker.getInstance();
        tracker.setLimit(dialogId, limitMs);
        tracker.resetAlert(dialogId);
        refreshData();

        Bulletin.SimpleLayout layout = new Bulletin.SimpleLayout(getContext(), getResourceProvider());
        layout.imageView.setImageResource(R.drawable.msg_check_s);
        if (limitMs == 0) {
            layout.textView.setText("Time limit removed for " + chatName);
        } else {
            layout.textView.setText("Limit set: " + label + " for " + chatName);
        }
        Bulletin.make(this, layout, 3000).show();
    }

    // =================== Adapter ===================

    private class ListAdapter extends RecyclerListView.SelectionAdapter {

        private final Context context;

        public ListAdapter(Context ctx) {
            context = ctx;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            int pos = holder.getAdapterPosition();
            if (pos < 0 || pos >= rowTypes.length) return false;
            int type = rowTypes[pos];
            return type == TYPE_TOTAL || type == TYPE_TIMER_TOGGLE || type == TYPE_MODE_TOGGLE;
        }

        @Override
        public int getItemViewType(int position) {
            if (position < 0 || position >= rowTypes.length) return TYPE_EMPTY;
            return rowTypes[position];
        }

        @Override
        public int getItemCount() {
            return rowTypes.length;
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view;
            switch (viewType) {
                case TYPE_NAV_ROW:
                    view = new NavRow(context);
                    break;
                case TYPE_MODE_TOGGLE:
                    view = new TextCell(context, getResourceProvider());
                    break;
                case TYPE_TOTAL:
                    view = new TextCell(context, getResourceProvider());
                    break;
                case TYPE_TIMER_TOGGLE:
                case TYPE_JOINED_CHATS:
                    view = new TextCell(context, getResourceProvider());
                    break;
                case TYPE_DESC:
                case TYPE_CHART_DESC:
                case TYPE_EMPTY:
                    view = new TextInfoPrivacyCell(context);
                    break;
                case TYPE_CHART_HEADER:
                    view = new HeaderCell(context, getResourceProvider());
                    break;
                case TYPE_BAR_CHART:
                    view = new BarChartContainer(context);
                    break;
                case TYPE_HOURLY_CHART:
                    view = new HourlyChartContainer(context);
                    break;
                case TYPE_BOX_PLOT:
                    view = new BoxPlotContainer(context);
                    break;
                case TYPE_WEEK_BARS:
                    view = new WeekBarsView(context);
                    break;
                default:
                    view = new TextInfoPrivacyCell(context);
            }
            return new RecyclerView.ViewHolder(view) {};
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            int type = getItemViewType(position);
            TimeZone tz = TimeZone.getDefault();
            Locale locale = Locale.getDefault();

            if (type == TYPE_NAV_ROW) {
                ((NavRow) holder.itemView).bind(
                        weekMode,
                        selectedDay,
                        selectedWeekStart,
                        todayKey,
                        currentWeekStart,
                        oldestStoredDay,
                        locale,
                        tz
                );
            } else if (type == TYPE_MODE_TOGGLE) {
                TextCell cell = (TextCell) holder.itemView;
                String value = weekMode
                        ? LocaleController.getString("ScreenTime_Week", R.string.ScreenTime_Week)
                        : LocaleController.getString("ScreenTime_Day", R.string.ScreenTime_Day);
                cell.setTextAndValue(
                        LocaleController.getString("ScreenTime_View", R.string.ScreenTime_View),
                        value,
                        true
                );
            } else if (type == TYPE_TOTAL) {
                TextCell cell = (TextCell) holder.itemView;
                if (weekMode) {
                    long total = ScreenTimeTracker.getInstance().getWeekTotalForKeys(
                            ScreenTimeDateLogic.weekDayKeys(selectedWeekStart, locale, tz));
                    cell.setTextAndValue(
                            LocaleController.getString("ScreenTime_WeekTotal", R.string.ScreenTime_WeekTotal),
                            ScreenTimeTracker.formatDuration(total),
                            true
                    );
                } else {
                    long total = ScreenTimeTracker.getInstance().getDayTotal(selectedDay);
                    cell.setTextAndValue(
                            LocaleController.getString("ScreenTime_DayTotal", R.string.ScreenTime_DayTotal),
                            ScreenTimeTracker.formatDuration(total),
                            true
                    );
                }
            } else if (type == TYPE_TIMER_TOGGLE) {
                boolean globalTimer = ScreenTimeTracker.getInstance().isGlobalTimerEnabled();
                ((TextCell) holder.itemView).setTextAndValue(
                        "Show timer in chat list",
                        globalTimer ? "On" : "Off",
                        true
                );
            } else if (type == TYPE_JOINED_CHATS) {
                ((TextCell) holder.itemView).setTextAndValue(
                        "Chats joined",
                        joinedCounts[0] + " (" + joinedCounts[1] + " groups, " + joinedCounts[2] + " channels)",
                        false
                );
            } else if (type == TYPE_DESC) {
                if (weekMode) {
                    ((TextInfoPrivacyCell) holder.itemView).setText(
                            "Swipe or tap arrows to navigate weeks. Tap a day in the breakdown to view its details."
                    );
                } else {
                    ((TextInfoPrivacyCell) holder.itemView).setText(
                            "Swipe or tap arrows to navigate days. Tap Day's Total to see per-chat breakdown. Tap a chat there to set a daily limit."
                    );
                }
            } else if (type == TYPE_CHART_HEADER) {
                HeaderCell cell = (HeaderCell) holder.itemView;
                // Determine which chart header this is by finding preceding chart types
                int chartIndex = 0;
                for (int i = 0; i < position; i++) {
                    if (rowTypes[i] == TYPE_BAR_CHART || rowTypes[i] == TYPE_HOURLY_CHART || rowTypes[i] == TYPE_BOX_PLOT || rowTypes[i] == TYPE_WEEK_BARS) {
                        chartIndex++;
                    }
                }
                if (weekMode) {
                    cell.setText(LocaleController.getString("ScreenTime_DailyBreakdown", R.string.ScreenTime_DailyBreakdown));
                } else {
                    if (chartIndex == 0) {
                        cell.setText(LocaleController.getString("ScreenTime_TimePerChat", R.string.ScreenTime_TimePerChat));
                    } else if (chartIndex == 1) {
                        cell.setText(LocaleController.getString("ScreenTime_HourlyDistribution", R.string.ScreenTime_HourlyDistribution));
                    } else {
                        cell.setText(LocaleController.getString("ScreenTime_UsageSpread", R.string.ScreenTime_UsageSpread));
                    }
                }
            } else if (type == TYPE_BAR_CHART) {
                ((BarChartContainer) holder.itemView).setData(data, maxTime);
            } else if (type == TYPE_HOURLY_CHART) {
                ((HourlyChartContainer) holder.itemView).setData(hourlyTotal);
            } else if (type == TYPE_BOX_PLOT) {
                ((BoxPlotContainer) holder.itemView).setData(boxPlot);
            } else if (type == TYPE_CHART_DESC) {
                int chartIndex = 0;
                for (int i = 0; i < position; i++) {
                    if (rowTypes[i] == TYPE_BAR_CHART || rowTypes[i] == TYPE_HOURLY_CHART || rowTypes[i] == TYPE_BOX_PLOT || rowTypes[i] == TYPE_WEEK_BARS) {
                        chartIndex++;
                    }
                }
                if (weekMode) {
                    ((TextInfoPrivacyCell) holder.itemView).setText(
                            "Daily breakdown for the selected week. Tap a day to open its day view."
                    );
                } else {
                    if (chartIndex == 0) {
                        ((TextInfoPrivacyCell) holder.itemView).setText(
                                "Bar chart comparing screen time across all chats for the selected day."
                        );
                    } else if (chartIndex == 1) {
                        ((TextInfoPrivacyCell) holder.itemView).setText(
                                "Screen time per hour of the day. Helps identify peak usage times."
                        );
                    } else {
                        ((TextInfoPrivacyCell) holder.itemView).setText(
                                "Distribution of screen time across active hours. The box shows Q1–Q3 with the median marked in red. Whiskers show min and max."
                        );
                    }
                }
            } else if (type == TYPE_WEEK_BARS) {
                ((WeekBarsView) holder.itemView).bind(
                        selectedWeekStart,
                        locale,
                        tz,
                        ScreenTimeTracker.getInstance(),
                        dayKey -> {
                            weekMode = false;
                            selectedDay = dayKey;
                            rebuildAndRefresh();
                        }
                );
            } else if (type == TYPE_EMPTY) {
                ((TextInfoPrivacyCell) holder.itemView).setText(
                        LocaleController.getString("ScreenTime_NoDataForDay", R.string.ScreenTime_NoDataForDay)
                );
            }
        }
    }

    // =================== Nav Row ===================

    private class NavRow extends LinearLayout {
        private ImageView prevArrow;
        private TextView titleView;
        private TextView todayShortcut;
        private ImageView nextArrow;
        private boolean isWeekMode;
        private String selectedDay;
        private String selectedWeekStart;
        private String todayKey;
        private String currentWeekStart;
        private String oldestStoredDay;
        private Locale locale;
        private TimeZone tz;

        public NavRow(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(12));
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            // Force LTR for arrow direction stability in RTL
            setLayoutDirection(LAYOUT_DIRECTION_LTR);

            prevArrow = new ImageView(context);
            prevArrow.setImageResource(R.drawable.ic_ab_back);
            prevArrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
            prevArrow.setColorFilter(Theme.getColor(Theme.key_actionBarDefaultIcon));
            prevArrow.setOnClickListener(v -> navigatePrev());
            prevArrow.setPadding(AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4), 0);
            addView(prevArrow, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 0, 0));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
            titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            titleView.setGravity(Gravity.CENTER);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            addView(titleView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 12, 0, 12, 0));

            todayShortcut = new TextView(context);
            todayShortcut.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            todayShortcut.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            todayShortcut.setGravity(Gravity.CENTER);
            todayShortcut.setOnClickListener(v -> navigateToToday());
            todayShortcut.setPadding(AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8), 0);
            todayShortcut.setVisibility(GONE);
            addView(todayShortcut, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 0, 0));

            nextArrow = new ImageView(context);
            nextArrow.setImageResource(R.drawable.ic_ab_back);
            nextArrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
            nextArrow.setColorFilter(Theme.getColor(Theme.key_actionBarDefaultIcon));
            nextArrow.setScaleX(-1); // mirror to point right
            nextArrow.setOnClickListener(v -> navigateNext());
            nextArrow.setPadding(AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4), 0);
            addView(nextArrow, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 0, 0));
        }

        public void bind(boolean weekMode, String selectedDay, String selectedWeekStart,
                         String todayKey, String currentWeekStart, String oldestStoredDay,
                         Locale locale, TimeZone tz) {
            this.isWeekMode = weekMode;
            this.selectedDay = selectedDay;
            this.selectedWeekStart = selectedWeekStart;
            this.todayKey = todayKey;
            this.currentWeekStart = currentWeekStart;
            this.oldestStoredDay = oldestStoredDay;
            this.locale = locale;
            this.tz = tz;
            updateTitleAndArrows();
        }

        private void updateTitleAndArrows() {
            if (isWeekMode) {
                String label = ScreenTimeDateLogic.formatWeekRange(selectedWeekStart, locale, tz);
                if (selectedWeekStart.equals(currentWeekStart)) {
                    label = LocaleController.getString("ScreenTime_ThisWeek", R.string.ScreenTime_ThisWeek);
                }
                titleView.setText(label);
                todayShortcut.setText(LocaleController.getString("ScreenTime_ThisWeek", R.string.ScreenTime_ThisWeek));
                todayShortcut.setVisibility(selectedWeekStart.equals(currentWeekStart) ? GONE : VISIBLE);

                // Prev week enabled if week before oldest stored week
                boolean prevEnabled = true;
                if (oldestStoredDay != null) {
                    String oldestWeekStart = ScreenTimeDateLogic.weekStartKey(oldestStoredDay, locale, tz);
                    prevEnabled = !selectedWeekStart.equals(oldestWeekStart);
                }
                prevArrow.setEnabled(prevEnabled);
                prevArrow.setAlpha(prevEnabled ? 1f : 0.3f);

                // Next week enabled if not current week
                boolean nextEnabled = !selectedWeekStart.equals(currentWeekStart);
                nextArrow.setEnabled(nextEnabled);
                nextArrow.setAlpha(nextEnabled ? 1f : 0.3f);
            } else {
                // Day mode
                String label;
                if (selectedDay.equals(todayKey)) {
                    label = LocaleController.getString("ScreenTime_Today", R.string.ScreenTime_Today);
                } else {
                    label = ScreenTimeDateLogic.formatDayHuman(selectedDay, locale, tz);
                }
                titleView.setText(label);
                todayShortcut.setText(LocaleController.getString("ScreenTime_Today", R.string.ScreenTime_Today));
                todayShortcut.setVisibility(selectedDay.equals(todayKey) ? GONE : VISIBLE);

                // Prev day enabled if not oldest
                boolean prevEnabled = oldestStoredDay == null || !selectedDay.equals(oldestStoredDay);
                prevArrow.setEnabled(prevEnabled);
                prevArrow.setAlpha(prevEnabled ? 1f : 0.3f);

                // Next day enabled if not today
                boolean nextEnabled = !selectedDay.equals(todayKey);
                nextArrow.setEnabled(nextEnabled);
                nextArrow.setAlpha(nextEnabled ? 1f : 0.3f);
            }
        }

        private void navigatePrev() {
            if (isWeekMode) {
                selectedWeekStart = ScreenTimeDateLogic.addWeeks(selectedWeekStart, -1, tz);
            } else {
                selectedDay = ScreenTimeDateLogic.addDays(selectedDay, -1, tz);
            }
            ScreenTimeActivity.this.weekMode = isWeekMode;
            ScreenTimeActivity.this.selectedDay = selectedDay;
            ScreenTimeActivity.this.selectedWeekStart = selectedWeekStart;
            ScreenTimeActivity.this.refreshData();
        }

        private void navigateNext() {
            if (isWeekMode) {
                if (!selectedWeekStart.equals(currentWeekStart)) {
                    selectedWeekStart = ScreenTimeDateLogic.addWeeks(selectedWeekStart, 1, tz);
                }
            } else {
                if (!selectedDay.equals(todayKey)) {
                    selectedDay = ScreenTimeDateLogic.addDays(selectedDay, 1, tz);
                }
            }
            ScreenTimeActivity.this.weekMode = isWeekMode;
            ScreenTimeActivity.this.selectedDay = selectedDay;
            ScreenTimeActivity.this.selectedWeekStart = selectedWeekStart;
            ScreenTimeActivity.this.refreshData();
        }

        private void navigateToToday() {
            if (isWeekMode) {
                ScreenTimeActivity.this.weekMode = false;
                ScreenTimeActivity.this.selectedDay = todayKey;
            } else {
                ScreenTimeActivity.this.selectedDay = todayKey;
            }
            ScreenTimeActivity.this.refreshData();
        }
    }

    // =================== Week Bars View ===================

    private class WeekBarsView extends View {
        private String weekStart;
        private Locale locale;
        private TimeZone tz;
        private ScreenTimeTracker tracker;
        private DayClickListener onDayClick;
        private String[] dayKeys;
        private long[] dayTotals;
        private long maxDayTotal = 1;
        private int barHeight = AndroidUtilities.dp(160);
        private int labelHeight = AndroidUtilities.dp(24);
        private int paddingTop = AndroidUtilities.dp(12);
        private int paddingBottom = AndroidUtilities.dp(12);
        private int paddingLeft = AndroidUtilities.dp(16);
        private int paddingRight = AndroidUtilities.dp(16);
        private int activeBar = -1;

        public interface DayClickListener {
            void onDayClick(String dayKey);
        }

        public WeekBarsView(Context context) {
            super(context);
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        }

        public void bind(String weekStart, Locale locale, TimeZone tz,
                         ScreenTimeTracker tracker,
                         DayClickListener onDayClick) {
            this.weekStart = weekStart;
            this.locale = locale;
            this.tz = tz;
            this.tracker = tracker;
            this.onDayClick = onDayClick;
            this.dayKeys = ScreenTimeDateLogic.weekDayKeys(weekStart, locale, tz);
            this.dayTotals = new long[7];
            maxDayTotal = 1;
            for (int i = 0; i < 7; i++) {
                dayTotals[i] = tracker.getDayTotal(dayKeys[i]);
                if (dayTotals[i] > maxDayTotal) {
                    maxDayTotal = dayTotals[i];
                }
            }
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(
                    MeasureSpec.getSize(widthMeasureSpec),
                    barHeight + labelHeight + paddingTop + paddingBottom
            );
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getAction() == MotionEvent.ACTION_UP && onDayClick != null) {
                int w = getWidth();
                int barAreaW = w - paddingLeft - paddingRight;
                float x = event.getX() - paddingLeft;
                if (x >= 0 && x < barAreaW) {
                    int index = (int) (x * 7 / barAreaW);
                    if (index >= 0 && index < 7) {
                        onDayClick.onDayClick(dayKeys[index]);
                        return true;
                    }
                }
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (dayKeys == null) return;

            int w = getWidth();
            int h = getHeight();
            int chartW = w - paddingLeft - paddingRight;
            int chartH = barHeight;
            int chartTop = paddingTop;
            int chartBottom = chartTop + chartH;

            float barWidth = chartW / 7f;
            float barGap = barWidth * 0.15f;
            float actualBarW = barWidth - barGap;

            Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            barPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextSize(AndroidUtilities.dp(10));
            textPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            textPaint.setTextAlign(Paint.Align.CENTER);
            // textPaint.setTextDirection(Paint.TextDirection.LTR); // API 29+

            Calendar cal = Calendar.getInstance(tz, locale);
            SimpleDateFormat dayFmt = new SimpleDateFormat("E", locale);
            dayFmt.setTimeZone(tz);

            for (int i = 0; i < 7; i++) {
                float left = paddingLeft + i * barWidth + barGap / 2f;
                float right = left + actualBarW;

                // Day label
                try {
                    cal.setTime(ScreenTimeDateLogic.parseDayKey(dayKeys[i], tz));
                    String label = dayFmt.format(cal.getTime()).substring(0, 1).toUpperCase(locale);
                    canvas.drawText(label, left + actualBarW / 2f, h - paddingBottom - AndroidUtilities.dp(2), textPaint);
                } catch (Exception ignored) {}

                // Bar
                float ratio = maxDayTotal > 0 ? (float) dayTotals[i] / maxDayTotal : 0;
                float barH = ratio * chartH;
                float top = chartBottom - barH;
                float bottom = chartBottom;

                if (barH > 0) {
                    int color = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText);
                    LinearGradient gradient = new LinearGradient(left, top, left, bottom, color, 0xFF4FC3F7, Shader.TileMode.CLAMP);
                    barPaint.setShader(gradient);
                    RectF rect = new RectF(left, top, right, bottom);
                    canvas.drawRoundRect(rect, AndroidUtilities.dp(2), AndroidUtilities.dp(2), barPaint);
                    barPaint.setShader(null);
                }

                // Value on top if tall enough
                if (barH > AndroidUtilities.dp(24)) {
                    String valStr = ScreenTimeTracker.formatDurationShort(dayTotals[i]);
                    float textW = textPaint.measureText(valStr);
                    canvas.drawText(valStr, left + actualBarW / 2f, top - AndroidUtilities.dp(2), textPaint);
                }

                // Highlight today
                if (dayKeys[i].equals(todayKey)) {
                    Paint todayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    todayPaint.setStyle(Paint.Style.STROKE);
                    todayPaint.setStrokeWidth(AndroidUtilities.dp(1.5f));
                    todayPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
                    RectF rect = new RectF(left - AndroidUtilities.dp(2), top - AndroidUtilities.dp(2), right + AndroidUtilities.dp(2), bottom + AndroidUtilities.dp(2));
                    canvas.drawRoundRect(rect, AndroidUtilities.dp(2), AndroidUtilities.dp(2), todayPaint);
                }
            }
        }
    }

    // =================== Custom Bar Chart ===================

    private class BarChartContainer extends FrameLayout {
        private BarChartView chartView;

        public BarChartContainer(Context context) {
            super(context);
            setPadding(0, 0, 0, 0);
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            chartView = new BarChartView(context);
            addView(chartView);
        }

        public void setData(List<long[]> data, long maxTime) {
            chartView.setData(data, maxTime);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = AndroidUtilities.dp(240);
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            );
            int pad = AndroidUtilities.dp(16);
            chartView.measure(
                    MeasureSpec.makeMeasureSpec(w - pad * 2, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h - AndroidUtilities.dp(8), MeasureSpec.EXACTLY)
            );
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int pad = AndroidUtilities.dp(16);
            chartView.layout(pad, AndroidUtilities.dp(4), getWidth() - pad, getHeight() - AndroidUtilities.dp(4));
        }
    }

    private class BarChartView extends View {
        private List<long[]> chartData;
        private long chartMaxTime = 1;
        private final Paint barPaint;
        private final Paint textPaint;
        private final Paint gridPaint;

        public BarChartView(Context context) {
            super(context);
            barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            barPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextSize(AndroidUtilities.dp(10));
            textPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            gridPaint.setStrokeWidth(1);
            gridPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            gridPaint.setAlpha(40);
        }

        public void setData(List<long[]> data, long maxTime) {
            chartData = data;
            chartMaxTime = Math.max(maxTime, 1);
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            if (h <= 0) h = AndroidUtilities.dp(200);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (chartData == null || chartData.isEmpty()) return;
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            int paddingLeft = AndroidUtilities.dp(4);
            int paddingRight = AndroidUtilities.dp(4);
            int paddingTop = AndroidUtilities.dp(8);
            int paddingBottom = AndroidUtilities.dp(24);
            int chartW = w - paddingLeft - paddingRight;
            int chartH = h - paddingTop - paddingBottom;
            int n = chartData.size();

            // Draw grid lines
            for (int i = 0; i <= 4; i++) {
                float y = paddingTop + (chartH * i / 4f);
                canvas.drawLine(paddingLeft, y, w - paddingRight, y, gridPaint);
            }

            float barWidth = chartW / (float) n;
            float barGap = barWidth * 0.2f;
            float actualBarW = barWidth - barGap;

            for (int i = 0; i < n; i++) {
                long[] entry = chartData.get(i);
                float ratio = (float) entry[1] / chartMaxTime;
                float barH = ratio * chartH;
                float left = paddingLeft + i * barWidth + barGap / 2f;
                float top = paddingTop + chartH - barH;
                float right = left + actualBarW;
                float bottom = paddingTop + chartH;

                // Gradient bar
                int color = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText);
                LinearGradient gradient = new LinearGradient(left, top, left, bottom, color, 0xFF4FC3F7, Shader.TileMode.CLAMP);
                barPaint.setShader(gradient);
                RectF rect = new RectF(left, top, right, bottom);
                canvas.drawRoundRect(rect, AndroidUtilities.dp(2), AndroidUtilities.dp(2), barPaint);
                barPaint.setShader(null);

                // Draw value on top of bar if tall enough
                if (barH > AndroidUtilities.dp(20)) {
                    String valStr = formatShort(entry[1]);
                    float textW = textPaint.measureText(valStr);
                    canvas.drawText(valStr, left + (actualBarW - textW) / 2f, top - AndroidUtilities.dp(2), textPaint);
                }
            }

            // Draw x-axis label
            String label = n + " chats";
            float labelW = textPaint.measureText(label);
            canvas.drawText(label, (w - labelW) / 2f, h - AndroidUtilities.dp(6), textPaint);
        }

        private String formatShort(long ms) {
            long minutes = ms / 60000;
            if (minutes >= 60) {
                long hours = minutes / 60;
                long mins = minutes % 60;
                return hours + "h" + (mins > 0 ? " " + mins + "m" : "");
            }
            return minutes + "m";
        }
    }

    // =================== Custom Hourly Chart ===================

    private class HourlyChartContainer extends FrameLayout {
        private HourlyChartView chartView;

        public HourlyChartContainer(Context context) {
            super(context);
            setPadding(0, 0, 0, 0);
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            chartView = new HourlyChartView(context);
            addView(chartView);
        }

        public void setData(long[] hourly) {
            chartView.setData(hourly);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = AndroidUtilities.dp(240);
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            );
            int pad = AndroidUtilities.dp(16);
            chartView.measure(
                    MeasureSpec.makeMeasureSpec(w - pad * 2, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h - AndroidUtilities.dp(8), MeasureSpec.EXACTLY)
            );
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int pad = AndroidUtilities.dp(16);
            chartView.layout(pad, AndroidUtilities.dp(4), getWidth() - pad, getHeight() - AndroidUtilities.dp(4));
        }
    }

    private class HourlyChartView extends View {
        private long[] hourly;
        private long maxVal = 1;
        private final Paint linePaint;
        private final Paint fillPaint;
        private final Paint textPaint;
        private final Paint gridPaint;

        public HourlyChartView(Context context) {
            super(context);
            linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(AndroidUtilities.dp(2));
            linePaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            fillPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            fillPaint.setAlpha(40);
            textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextSize(AndroidUtilities.dp(9));
            textPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            gridPaint.setStrokeWidth(1);
            gridPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            gridPaint.setAlpha(40);
        }

        public void setData(long[] data) {
            hourly = data;
            maxVal = 1;
            if (data != null) {
                for (long v : data) {
                    if (v > maxVal) maxVal = v;
                }
            }
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            if (h <= 0) h = AndroidUtilities.dp(200);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (hourly == null) return;
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            int paddingLeft = AndroidUtilities.dp(8);
            int paddingRight = AndroidUtilities.dp(8);
            int paddingTop = AndroidUtilities.dp(8);
            int paddingBottom = AndroidUtilities.dp(20);
            int chartW = w - paddingLeft - paddingRight;
            int chartH = h - paddingTop - paddingBottom;

            // Grid lines
            for (int i = 0; i <= 4; i++) {
                float y = paddingTop + (chartH * i / 4f);
                canvas.drawLine(paddingLeft, y, w - paddingRight, y, gridPaint);
            }

            float stepX = chartW / 23f;

            // Build path for filled area
            android.graphics.Path path = new android.graphics.Path();
            android.graphics.Path linePath = new android.graphics.Path();
            path.moveTo(paddingLeft, paddingTop + chartH);
            boolean first = true;
            for (int i = 0; i < 24; i++) {
                float x = paddingLeft + i * stepX;
                float ratio = (float) hourly[i] / maxVal;
                float y = paddingTop + chartH - ratio * chartH;
                if (first) {
                    linePath.moveTo(x, y);
                    first = false;
                } else {
                    linePath.lineTo(x, y);
                }
                path.lineTo(x, y);
            }
            path.lineTo(paddingLeft + 23 * stepX, paddingTop + chartH);
            path.close();

            canvas.drawPath(path, fillPaint);
            canvas.drawPath(linePath, linePaint);

            // Hour labels (every 4 hours)
            for (int i = 0; i < 24; i += 4) {
                String label = String.format("%02d", i);
                float x = paddingLeft + i * stepX;
                float labelW = textPaint.measureText(label);
                canvas.drawText(label, x - labelW / 2f, h - AndroidUtilities.dp(6), textPaint);
            }
        }
    }

    // =================== Box Plot ===================

    private class BoxPlotContainer extends FrameLayout {
        private BoxPlotView boxPlotView;

        public BoxPlotContainer(Context context) {
            super(context);
            setPadding(0, 0, 0, 0);
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            boxPlotView = new BoxPlotView(context);
            addView(boxPlotView);
        }

        public void setData(long[] data) {
            if (boxPlotView != null) {
                boxPlotView.setData(data);
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = AndroidUtilities.dp(220);
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            );
            if (boxPlotView != null) {
                int pad = AndroidUtilities.dp(16);
                boxPlotView.measure(
                        MeasureSpec.makeMeasureSpec(w - pad * 2, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h - AndroidUtilities.dp(8), MeasureSpec.EXACTLY)
                );
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            if (boxPlotView != null) {
                int pad = AndroidUtilities.dp(16);
                boxPlotView.layout(pad, AndroidUtilities.dp(4), getWidth() - pad, getHeight() - AndroidUtilities.dp(4));
            }
        }
    }

    private class BoxPlotView extends View {
        private long[] box;
        private final Paint boxPaint;
        private final Paint linePaint;
        private final Paint textPaint;
        private final Paint medianPaint;
        private final Paint fillPaint;
        private final RectF boxRect;

        public BoxPlotView(Context context) {
            super(context);
            box = new long[]{0,0,0,0,0};
            boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            boxPaint.setStyle(Paint.Style.STROKE);
            boxPaint.setStrokeWidth(AndroidUtilities.dp(2));
            boxPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            linePaint.setStrokeWidth(AndroidUtilities.dp(2));
            linePaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            medianPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            medianPaint.setStrokeWidth(AndroidUtilities.dp(3));
            medianPaint.setColor(Theme.getColor(Theme.key_text_RedBold));
            fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            fillPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
            fillPaint.setAlpha(40);
            textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextSize(AndroidUtilities.dp(11));
            textPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            boxRect = new RectF();
        }

        public void setData(long[] b) {
            if (b != null && b.length == 5) {
                box = b;
            }
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            if (h <= 0) h = AndroidUtilities.dp(200);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            int chartH = h - AndroidUtilities.dp(28);
            int bottom = chartH;

            long maxVal = box[4] > 0 ? box[4] : 1;
            int centerX = w / 2;
            float boxW = AndroidUtilities.dp(60);

            float minY = bottom - (box[0] * 1f / maxVal) * chartH;
            float q1Y = bottom - (box[1] * 1f / maxVal) * chartH;
            float q3Y = bottom - (box[3] * 1f / maxVal) * chartH;
            float medianY = bottom - (box[2] * 1f / maxVal) * chartH;
            float maxY = bottom - (box[4] * 1f / maxVal) * chartH;

            canvas.drawLine(centerX, maxY, centerX, q3Y, linePaint);
            canvas.drawLine(centerX, q1Y, centerX, minY, linePaint);

            canvas.drawLine(centerX - boxW/2, maxY, centerX + boxW/2, maxY, linePaint);
            canvas.drawLine(centerX - boxW/2, minY, centerX + boxW/2, minY, linePaint);

            boxRect.set(centerX - boxW/2, q3Y, centerX + boxW/2, q1Y);
            canvas.drawRect(boxRect, fillPaint);
            canvas.drawRect(boxRect, boxPaint);

            canvas.drawLine(centerX - boxW/2, medianY, centerX + boxW/2, medianY, medianPaint);

            String[] labels = {"min", "Q1", "median", "Q3", "max"};
            float[] ys = {minY, q1Y, medianY, q3Y, maxY};
            for (int i = 0; i < 5; i++) {
                String label = labels[i] + ": " + ScreenTimeTracker.formatDuration(box[i]);
                canvas.drawText(label, centerX + boxW/2 + AndroidUtilities.dp(8), ys[i] + AndroidUtilities.dp(4), textPaint);
            }
        }
    }

    @Override
    public ArrayList<ThemeDescription> getThemeDescriptions() {
        ArrayList<ThemeDescription> list = new ArrayList<>();
        list.add(new ThemeDescription(fragmentView, ThemeDescription.FLAG_BACKGROUND, null, null, null, null, Theme.key_windowBackgroundWhite));
        return list;
    }
}
