package org.telegram.ui;

import android.app.Activity;
import android.os.SystemClock;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ConnectionsManager;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.Bulletin;

// === HELLEGRAM_FIX: reload_action ===
// Shared manual-Reload gate + state-aware bulletin.
// - debounces Reload taps (~10 s): one reload at a time across all three screens
// - tells ConnectionsManager when a manual reload happened so the watchdog stays quiet for 60 s
// - polls the connection state instead of a single 15 s check, so a slow proxy connect is
//   reported as "Connected" when it finishes and only truly-offline results show "Still offline"
public final class HellegramReload {

    private static final long DEBOUNCE_MS = 10000;
    private static final long AWAIT_CONNECTED_MS = 45000;
    private static final long POLL_MS = 500;

    private static long lastStartElapsed;
    private static boolean awaiting;
    private static long awaitStartElapsed;
    private static BaseFragment awaitFragment;

    private HellegramReload() {
    }

    /** Returns false when a Reload is already in progress (debounce window). */
    public static boolean tryBegin() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastStartElapsed < DEBOUNCE_MS) {
            return false;
        }
        lastStartElapsed = now;
        ConnectionsManager.noteManualReload();
        return true;
    }

    public static void showReconnecting(BaseFragment fragment) {
        final Activity parent = fragment.getParentActivity();
        if (parent == null) {
            return;
        }
        awaiting = true;
        awaitFragment = fragment;
        awaitStartElapsed = SystemClock.elapsedRealtime();
        Bulletin.SimpleLayout layout = new Bulletin.SimpleLayout(parent, fragment.getResourceProvider());
        layout.textView.setText("Reconnecting...");
        Bulletin.make(fragment, layout, 0).show();
        AndroidUtilities.cancelRunOnUIThread(pollRunnable);
        AndroidUtilities.runOnUIThread(pollRunnable, POLL_MS);
    }

    private static final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!awaiting) {
                return;
            }
            BaseFragment fragment = awaitFragment;
            Activity parent = fragment != null ? fragment.getParentActivity() : null;
            if (parent == null) {
                awaiting = false;
                return;
            }
            int state = ConnectionsManager.getInstance(fragment.getCurrentAccount()).getConnectionState();
            long elapsed = SystemClock.elapsedRealtime() - awaitStartElapsed;
            if (state == ConnectionsManager.ConnectionStateConnected || state == ConnectionsManager.ConnectionStateUpdating) {
                finish(fragment, parent, "Connected");
            } else if (elapsed >= AWAIT_CONNECTED_MS) {
                finish(fragment, parent, "Still offline - check network/proxy");
            } else {
                AndroidUtilities.runOnUIThread(this, POLL_MS);
            }
        }
    };

    private static void finish(BaseFragment fragment, Activity parent, String text) {
        awaiting = false;
        Bulletin.SimpleLayout layout = new Bulletin.SimpleLayout(parent, fragment.getResourceProvider());
        layout.textView.setText(text);
        Bulletin.make(fragment, layout, 2500).show();
    }
}
