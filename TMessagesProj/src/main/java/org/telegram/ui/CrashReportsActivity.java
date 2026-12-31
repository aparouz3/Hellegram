package org.telegram.ui;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.CrashCapture;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.io.File;
import java.util.ArrayList;

// === HELLEGRAM_FIX: crash_reports ===
// Browsable crash-report section: list of days (newest first), tap opens the day text,
// export all / clear all from the action bar.
public class CrashReportsActivity extends BaseFragment {

    private ListView listView;
    private DaysAdapter adapter;
    private TextView emptyView;
    private final ArrayList<CrashCapture.DayInfo> days = new ArrayList<>();

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("Crash reports");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == 1) {
                    exportAll();
                } else if (id == 2) {
                    confirmClearAll();
                }
            }
        });
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(1, R.drawable.msg_share);
        menu.addItem(2, R.drawable.msg_delete);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));

        listView = new ListView(context);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setAdapter(adapter = new DaysAdapter(context));
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < days.size()) {
                presentFragment(new CrashReportDayFragment(days.get(position).fileName));
            }
        });
        root.addView(listView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(context);
        emptyView.setText("No crash reports");
        emptyView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        emptyView.setGravity(Gravity.CENTER);
        root.addView(emptyView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        reload();
        return fragmentView = root;
    }

    private void reload() {
        days.clear();
        Context ctx = getContext();
        if (ctx != null) {
            days.addAll(CrashCapture.listDays(ctx));
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        if (listView != null) {
            listView.setVisibility(days.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (emptyView != null) {
            emptyView.setVisibility(days.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private void exportAll() {
        Context ctx = getContext();
        if (ctx == null) {
            return;
        }
        File out = CrashCapture.exportAll(ctx);
        if (out == null) {
            Toast.makeText(ctx, "No crash reports", Toast.LENGTH_SHORT).show();
            return;
        }
        Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".provider", out);
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_STREAM, uri);
        i.putExtra(Intent.EXTRA_SUBJECT, "Hellegram crash reports");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(Intent.createChooser(i, "Share crash reports"), 500);
    }

    private void confirmClearAll() {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity(), getResourceProvider());
        b.setTitle("Clear all crash reports?");
        b.setMessage("All stored crash reports will be deleted.");
        b.setPositiveButton("Clear", (d, w) -> {
            CrashCapture.deleteAll(getContext());
            reload();
        });
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        b.show();
    }

    private class DaysAdapter extends BaseAdapter {
        private final Context context;

        DaysAdapter(Context c) {
            context = c;
        }

        @Override
        public int getCount() {
            return days.size();
        }

        @Override
        public Object getItem(int position) {
            return days.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout layout;
            TextView title, subtitle;
            if (convertView != null) {
                layout = (LinearLayout) convertView;
                title = (TextView) layout.getChildAt(0);
                subtitle = (TextView) layout.getChildAt(1);
            } else {
                layout = new LinearLayout(context);
                layout.setOrientation(LinearLayout.VERTICAL);
                int pad = AndroidUtilities.dp(16);
                layout.setPadding(pad, AndroidUtilities.dp(10), pad, AndroidUtilities.dp(10));
                title = new TextView(context);
                title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
                title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
                layout.addView(title);
                subtitle = new TextView(context);
                subtitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
                subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                layout.addView(subtitle);
            }
            CrashCapture.DayInfo d = days.get(position);
            title.setText(d.day);
            String size = d.size < 1024 ? d.size + " B" : (d.size / 1024) + " KB";
            subtitle.setText(d.entries + (d.entries == 1 ? " entry · " : " entries · ") + size);
            return layout;
        }
    }
}
