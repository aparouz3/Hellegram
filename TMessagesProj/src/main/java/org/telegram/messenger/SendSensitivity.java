package org.telegram.messenger;

import android.app.Activity;

import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.LocaleController;
import org.telegram.ui.LaunchActivity;

/**
 * === HELLEGRAM_FIX: send_confirmation ===
 * Per-dialog send confirmation (like ForwardSensitivity).
 * Modes: OFF (default) / MEDIA_ONLY (photos, videos, GIFs, files, voices, round videos,
 * stickers) / EVERYTHING (adds text, location, contact, poll, inline results).
 * Stored per dialog_id in SharedPreferences ("send_sensitivity").
 * Hooked at user-action level in ChatActivityEnterView / ChatActivity; edits, bot callbacks
 * and forwards are never prompted here.
 */
public class SendSensitivity {

    public static final int MODE_OFF = 0;
    public static final int MODE_MEDIA_ONLY = 1;
    public static final int MODE_EVERYTHING = 2;

    public enum Kind {
        TEXT, MEDIA
    }

    private static final String PREFS = "send_sensitivity";

    private static int getMode(long dialogId) {
        return ApplicationLoader.applicationContext
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getInt("ss_" + dialogId, MODE_OFF);
    }

    public static void setMode(long dialogId, int mode) {
        ApplicationLoader.applicationContext
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putInt("ss_" + dialogId, mode).apply();
    }

    public static String getModeName(int mode) {
        switch (mode) {
            case MODE_MEDIA_ONLY: return "Media only";
            case MODE_EVERYTHING: return "Everything";
            default: return "Off";
        }
    }

    /**
     * Confirm a user send if this dialog's mode requires it.
     * @return true if a confirmation dialog was shown (caller must abort the current flow and
     *         re-enter it via proceed() after user approval) or if confirmation is not needed
     *         (caller proceeds immediately — return value is true only when the dialog shows).
     *         Correction: returns true iff the dialog was shown; false = proceed immediately.
     */
    public static boolean confirm(BaseFragment fragment, long dialogId, Kind kind, int count, final Runnable proceed) {
        if (fragment == null || proceed == null) {
            return false;
        }
        // Never prompt in Saved Messages unless a global default overrides per-chat off.
        int myId = UserConfig.getInstance(UserConfig.selectedAccount).getClientUserId();
        if (dialogId == myId && HellegramSettings.sendConfirmationDefault() == HellegramSettings.SEND_CONFIRM_OFF) {
            return false;
        }
        int mode = getMode(dialogId);
        if (mode == MODE_OFF && HellegramSettings.sendConfirmationDefault() != HellegramSettings.SEND_CONFIRM_OFF) {
            mode = HellegramSettings.sendConfirmationDefault();
        }
        if (mode == MODE_OFF) {
            return false;
        }
        if (mode == MODE_MEDIA_ONLY && kind == Kind.TEXT) {
            return false;
        }
        showConfirmDialog(fragment, dialogId, count, proceed);
        return true;
    }

    private static void showConfirmDialog(final BaseFragment fragment, final long dialogId, final int count, final Runnable proceed) {
        final Activity activity = fragment.getParentActivity();
        if (activity == null) {
            proceed.run();
            return;
        }
        final Theme.ResourcesProvider resourcesProvider = fragment.getResourceProvider();
        final String chatName = DialogObject.getShortName(dialogId);
        final String noun = count == 1 ? "message" : "messages";
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, resourcesProvider);
        builder.setTitle("Sending");
        builder.setMessage("Send " + count + " " + noun + " to " + chatName + "?");
        builder.setPositiveButton("Send", (dialogInterface, i) -> proceed.run());
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.show();
    }

    public static void showModePickerDialog(BaseFragment fragment, long dialogId) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        final Activity activity = fragment.getParentActivity();
        final String chatName = DialogObject.getShortName(dialogId);
        final int currentMode = getMode(dialogId);
        String[] options = {
                getModeName(MODE_OFF) + " — no confirmation",
                getModeName(MODE_MEDIA_ONLY) + " — confirm photos, videos, files, voices, stickers",
                getModeName(MODE_EVERYTHING) + " — confirm every send (text, media, everything)"
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, fragment.getResourceProvider());
        builder.setTitle("Send confirmation");
        builder.setSubtitle(chatName + " — current: " + getModeName(currentMode));
        builder.setItems(options, (dialogInterface, which) -> setMode(dialogId, which));
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.show();
    }
}
