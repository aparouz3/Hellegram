package org.telegram.ui;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.CrashCapture;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

// === HELLEGRAM_FIX: crash_reports ===
// Read-only text screen for one day's crash report: share (FileProvider) / save to Downloads (MediaStore).
public class CrashReportDayFragment extends BaseFragment {

    private final String fileName;
    private TextView textView;

    public CrashReportDayFragment(String fileName) {
        this.fileName = fileName;
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(fileName.replace("crash-", "").replace(".txt", ""));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == 1) {
                    shareDay();
                } else if (id == 2) {
                    saveDayToDownloads();
                }
            }
        });
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(1, R.drawable.msg_share);
        menu.addItem(2, R.drawable.msg_download);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));

        ScrollView scrollView = new ScrollView(context);
        textView = new TextView(context);
        textView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        textView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        textView.setTypeface(Typeface.MONOSPACE);
        int pad = AndroidUtilities.dp(14);
        textView.setPadding(pad, pad, pad, pad);
        textView.setTextIsSelectable(true);
        textView.setText(CrashCapture.readDay(context, fileName));
        scrollView.addView(textView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return fragmentView = root;
    }

    private void shareDay() {
        Context ctx = getContext();
        if (ctx == null) {
            return;
        }
        File f = CrashCapture.fileFor(ctx, fileName);
        if (!f.exists()) {
            Toast.makeText(ctx, "Report file missing", Toast.LENGTH_SHORT).show();
            return;
        }
        Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".provider", f);
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_STREAM, uri);
        i.putExtra(Intent.EXTRA_SUBJECT, "Hellegram crash report " + fileName);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(Intent.createChooser(i, "Share crash report"), 500);
    }

    private void saveDayToDownloads() {
        final Context ctx = getContext();
        if (ctx == null) {
            return;
        }
        final String content = CrashCapture.readDay(ctx, fileName);
        boolean ok = false;
        if (Build.VERSION.SDK_INT >= 29) {
            OutputStream os = null;
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Hellegram");
                Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    os = ctx.getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(content.getBytes(StandardCharsets.UTF_8));
                        os.flush();
                        ok = true;
                    }
                }
            } catch (Throwable ignore) {
            } finally {
                if (os != null) {
                    try {
                        os.close();
                    } catch (Throwable ignore) {
                    }
                }
            }
        }
        Toast.makeText(ctx, ok ? "Saved to Downloads/Hellegram" : "Could not save (Android 10+ required)", Toast.LENGTH_SHORT).show();
    }
}
