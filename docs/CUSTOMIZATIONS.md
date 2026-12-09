# Hellegram Customizations — Acceptance Checklist

**Fork state**: pre-sync-backup (1725930f4)  
**BASE**: upstream commit 4a0740dc2 "13.4.6 (7421)"  
**Generated**: 2026-12-08 | **Updated**: 2026-12-09 (Tasks 1–4)

---

## 1. Feature Catalog

### 1.1 Screen Time (core feature + history & limits)
**Purpose**: Per-chat daily usage tracking with charts, limits, global timer, joined-chats counter. **Enhanced (2026-12-09)**: Day/week navigation, 31-day rolling retention, per-chat bars, hourly distribution box plot, per-chat & global limit toggles, custom limit input, Bulletin alerts.
**Files**:
- `TMessagesProj/src/main/java/org/telegram/messenger/ScreenTimeTracker.java` (NEW, modified: added `getOldestStoredDay()`, `getDayTotal` fix)
- `TMessagesProj/src/main/java/org/telegram/messenger/ScreenTimeDateLogic.java` (NEW — pure Java date/week logic, `parseDayKey`, `weekDayKeys`, human formatting)
- `TMessagesProj/src/main/java/org/telegram/ui/ScreenTimeActivity.java` (NEW, rewritten: day/week toggle, canvas charts, avatars, limits UI, empty states)
- `TMessagesProj/src/main/java/org/telegram/ui/ScreenTimeBreakdownActivity.java` (NEW, parameterized by `dayKey`/`weekStartKey`)
- `TMessagesProj/src/main/java/org/telegram/ui/Charts/data/ScreenTimeChartData.java` (NEW)
**Entry points**:
- `ScreenTimeTracker.getInstance().trackChatEnter/exit` (called from ChatActivity)
- `ScreenTimeTracker.getInstance().onOtherResumed/onOtherPaused` (called from LaunchActivity onResume/onPause)
- Settings menu id=100 → opens ScreenTimeActivity
**Detection signatures**:
- `class ScreenTimeTracker`
- `class ScreenTimeActivity`
- `class ScreenTimeBreakdownActivity`
- `class ScreenTimeDateLogic`
- `OVER_DIALOG_ID = Long.MIN_VALUE + 1`
- `PREVIEW_LIMIT = 3`

---

### 1.2 Voice-to-Text via @mira Bot — REMOVED (2026-12-09)
**Status**: Removed in branch `sync/changes-after-13.4.6` (commit 74ead1b5e). Official 13.4.6 behavior restored: stock `TranscribeButton` with stock Premium gating. `VoiceToTextViaBot.java` deleted; hunks reverted in ChatActivity, MessagesController, MessageObject, NotificationsController, ChatMessageCell, UndoView, strings.xml.
**Detection**: `class VoiceToTextViaBot` must NOT exist; `BOT_USERNAME = "mira"` must NOT exist.

---

### 1.3 Real-Time Voice Changer (WORLD vocoder + Partisan DSP)
**Purpose**: Live voice modification during calls/voice messages with presets, formant shift, pitch, etc.  
**Files**:
- Native: `TMessagesProj/jni/third_party/world/*` (22 files, WORLD vocoder C++)
- Native: `TMessagesProj/jni/partisan/voicechange/world.cpp` (JNI bridge)
- Java: `TMessagesProj/src/main/java/org/telegram/messenger/partisan/voicechange/*` (~40 files)
- Settings: `TMessagesProj/src/main/java/org/telegram/messenger/partisan/settings/*` (7 setting classes)
- Modified: `TMessagesProj/jni/CMakeLists.txt` (adds `world` lib, links it)
- Modified: `TMessagesProj/build.gradle` + `TMessagesProj_App/build.gradle` (adds TarsosDSP maven + be.tarsos.dsp:core:2.5)
**Entry points**:
- `RealTimeVoiceChanger` (core engine)
- `VoiceChangerUI` (settings UI)
- `VoiceChangeSettings` (persisted config)
**Detection signatures**:
- `package org.telegram.messenger.partisan.voicechange`
- `WorldVocoder` (JNI native methods)
- `VoiceChangeType`, `VoicePreset`, `VoiceChangeSettings`
- `TarsosDSP` dependency in gradle

---

### 1.4 MAX_ACCOUNTS = 100 (no Premium gating)
**Purpose**: Remove Premium requirement for adding accounts; raise hard limit from 3/4/5 to 100 for all users. Client-side gates only — no server spoofing.
**Files**:
- `TMessagesProj/src/main/java/org/telegram/messenger/UserConfig.java`: `MAX_ACCOUNT_COUNT = 100`, `MAX_ACCOUNT_DEFAULT_COUNT = 100`, `getMaxAccountCount()` returns 100
- `TMessagesProj/src/main/java/org/telegram/messenger/ApplicationLoader.java`: two-phase init with `isClientActivated()` guards
- `TMessagesProj/src/main/java/org/telegram/ui/MainTabsActivity.java`, `UserInfoActivity.java`, `LogoutActivity.java`: removed add-account Premium upsells
- `TMessagesProj/jni/tgnet/Defines.h`: `#define MAX_ACCOUNT_COUNT 100`
- `TMessagesProj/jni/tgnet/ConnectionsManager.cpp`: lazy instances array + mutex
- `TMessagesProj/jni/TgNetWrapper.cpp`: `setDelegate` in init/setJava
- `TMessagesProj/src/main/java/org/telegram/messenger/MediaController.java:1735`: guarded per-account observer registration
**Entry points**: Settings → Add Account; no Premium upsell shown.
**Detection signatures**:
- `MAX_ACCOUNT_COUNT = 100` (Java)
- `MAX_ACCOUNT_COUNT 100` (C define)
- `getMaxAccountCount()` returns constant 100
- No `isPremium()` checks in add-account flows

---

### 1.5 Saved Messages Tags for Non-Premium
**Purpose**: Enable tag apply/filter/rename in Saved Messages for non-Premium accounts. Client-side gates removed; server rejection (PREMIUM_ACCOUNT_REQUIRED) handled gracefully with Bulletin + optimistic rollback.
**Files**:
- `TMessagesProj/src/main/java/org/telegram/ui/ChatActivity.java`: removed 4 tag-specific Premium gates (tagSelector delegate, reactionsLayout hint, reaction click, message tag long-press)
- `TMessagesProj/src/main/java/org/telegram/ui/Components/SearchTagsList.java`: removed item click/long-click Premium blocks; disabled premiumLayout banner
- `TMessagesProj/src/main/java/org/telegram/ui/Components/ReactionsContainerLayout.java`: `allReactionsAvailable=true` for TYPE_TAGS; removed `showExpandableReactions` gate; removed `isLocked` for tags
- `TMessagesProj/src/main/java/org/telegram/messenger/SendMessagesHelper.java`: error handling for PREMIUM_ACCOUNT_REQUIRED with rollback + Bulletin
- `TMessagesProj/src/main/res/values/strings.xml`: added `SavedTagRequiresPremium` string
**Detection signatures**:
- No `isPremium()` checks in tag selector/click/long-press handlers
- `allReactionsAvailable = true` for TYPE_TAGS
- `SavedTagRequiresPremium` string exists
- `sendReaction` handles PREMIUM_ACCOUNT_REQUIRED error

---

### 1.6 Sender Mute (per-dialog, per-sender mute)
**Purpose**: Mute notifications from specific users in specific groups/channels.  
**Files**:
- `TMessagesProj/src/main/java/org/telegram/messenger/SenderMuteController.java` (NEW)
- Strings: `MuteSender`, `MuteSenderName`, `UnmuteSender`, `UnmuteSenderName`, `SenderMutedBulletin`, `SenderUnmutedBulletin`
- Modified: `ChatMessageCell.java`, `DialogCell.java` (UI integration)
**Entry points**:
- `SenderMuteController.setMuted(dialogId, senderId, muted)`
- `SenderMuteController.isMuted(dialogId, senderId)`
- Storage: SharedPreferences key `sender_muted_<dialogId>_<senderId>`
**Detection signatures**:
- `class SenderMuteController`
- `KEY_PREFIX = "sender_muted_"`
- `cache` HashMap with `cacheLoaded` flag

---

### 1.5 Forward Sensitivity (per-chat forwarding confirmations)
**Purpose**: 5 modes (Normal → High → Extreme → HighExtreme → UltraExtreme) of forwarding confirmation prompts.  
**Files**:
- `TMessagesProj/src/main/java/org/telegram/messenger/ForwardSensitivity.java` (NEW)
- Modified: `ChatActivity.java`, `SendMessagesHelper.java` (hooks)
**Entry points**:
- `ForwardSensitivity.getMode(dialogId)` / `setMode(dialogId, mode)`
- `ForwardSensitivity.checkForward(...)` returns boolean (true = handled, stop normal flow)
- Storage: SharedPreferences key `fs_<dialogId>` (int 0-4)
**Detection signatures**:
- `class ForwardSensitivity`
- `MODE_NORMAL=0, MODE_HIGH=1, MODE_EXTREME=2, MODE_HIGH_EXTREME=3, MODE_ULTRA_EXTREME=4`
- `PREFS = "forward_sensitivity"`

---

### 1.6 Anti-Delete (persist "deleted by sender" label)
**Purpose**: Keep "This message was deleted by the sender" label visible across app restarts.  
**Files**:
- `TMessagesProj/src/main/java/org/telegram/messenger/AntiDeleteStore.java` (NEW)
- Modified: `MessageObject.java` (integration)
**Entry points**:
- `AntiDeleteStore.init()` (call at app start, from ApplicationLoader)
- `AntiDeleteStore.markHeld(dialogId, messageId)`
- `AntiDeleteStore.isHeld(dialogId, messageId)` (volatile read, lock-free)
- Storage: SharedPreferences `antidelete_store` → key `held` (StringSet)
**Detection signatures**:
- `class AntiDeleteStore`
- `PREF_NAME = "antidelete_store"`, `KEY_HELD = "held"`
- `key(dialogId, messageId)` format `"dialogId:messageId"`

---

### 1.7 Unlimited Pin Limits (ignore server pin limits)
**Purpose**: Remove 5/100/3/4/6 pin caps for dialogs, folders, topics, saved messages.  
**Files**:
- Modified: `MessagesController.java` — defaults changed to 1_000_000; server config handlers ignore server values
**Detection signatures**:
- `maxPinnedDialogsCountDefault = 1000000`
- `maxFolderPinnedDialogsCountDefault = 1000000`
- `topicsPinnedLimit = 1000000`
- `savedDialogsPinnedLimitDefault = 1000000`
- Server config cases: `pinned_dialogs_count_max_default`, `pinned_dialogs_count_max_premium`, `dialog_filters_pinned_limit_default`, `dialog_filters_pinned_limit_premium`, `topics_pinned_limit`, `saved_dialogs_pinned_limit_default`, `saved_dialogs_pinned_limit_premium` → all ignore server value if < 1_000_000

---

### 1.8 Hide Sponsored (Ads) Messages
**Purpose**: `getSponsoredMessages` returns null; ads never fetched/surfaced.  
**Files**:
- Modified: `MessagesController.java` (getSponsoredMessages returns null)
- Original impl preserved as `getSponsoredMessages_`
**Detection signatures**:
- `getSponsoredMessages` returns `null`
- `getSponsoredMessages_` (preserved original)

---

### 1.9 FLAG_SECURE Disabled App-Wide (screenshots allowed)
**Purpose**: Allow screenshots everywhere except payment form.  
**Files**:
- Modified: `LaunchActivity.java` — `flagSecureReason = new FlagSecureReason(getWindow(), () -> false)`
- Modified: `SecretMediaViewer.java`, `SecretVoicePlayer.java`, `PasscodeViewDialog.java`, `PhotoViewer.java` etc. (remove FLAG_SECURE)
**Detection signatures**:
- `flagSecureReason = new FlagSecureReason(getWindow(), () -> false)`
- `SharedConfig.allowScreenCapture` no longer gates FLAG_SECURE

---

### 1.10 Branding & Identity
**Purpose**: Replace "Telegram" with "Hellegram", custom icons, custom API id/hash.  
**Files**:
- `strings.xml`: `AppName` = "Hellegram", `AppNameBeta` = "Hellegram Beta"
- `BuildVars.java`: `APP_ID = 28512531`, `APP_HASH = "38fbd573e801092caa93e1c8ac362137"`
- `DEBUG_VERSION = false`, `LOGS_ENABLED = false`, `DEBUG_PRIVATE_VERSION = false`
- `mipmap-*` icon_foreground.png (custom)
- `drawable/icon_background_sa.xml` (custom)
**Detection signatures**:
- `<string name="AppName">Hellegram</string>`
- `APP_ID = 28512531`
- `icon_background_sa.xml`

---

### 1.11 Build / CI Customizations
**Purpose**: arm64-only native build, ccache, reduced Gradle memory, custom keystore via secret.  
**Files**:
- `.github/workflows/build-apk.yml` (NEW)
- `.circleci/config.yml` (NEW)
- `gradle.properties`: reduced JVM args (`-Xmx2048M`, daemon=false, parallel=false)
- `TMessagesProj/build.gradle`: `abiFilters "arm64-v8a"`, TarsosDSP maven repo
- `TMessagesProj_App/build.gradle`: same
- `TMessagesProj/jni/CMakeLists.txt`: ccache launcher, world lib
**Detection signatures**:
- `abiFilters "arm64-v8a"`
- `USE_CCACHE` env var in CMake
- `build-apk.yml` workflow
- `org.gradle.jvmargs=-Xmx2048M`

---

### 1.12 Misc Added Files
- `TranslateAlert2.java` — custom translate dialog
- Removed: `DebugRecordingCanvas.java`, `DebugRecordingCanvasReplayFragment.java`
- Removed: `tests/test_router_contract.py` (voice-to-text cleanup)

---

## 2. Identity / Config / Branding Rules

| Item | Fork Value | Upstream Value | Rule |
|------|-----------|----------------|------|
| App name | Hellegram / Hellegram Beta | Telegram / Telegram Beta | **Always fork** |
| applicationId / package | (unchanged — org.telegram.messenger) | same | Keep fork if changed; currently same |
| API ID / Hash | 28512531 / 38fbd573e801092caa93e1c8ac362137 | 4 / 014b35b6184100b085b0d0572f9b5103 | **Always fork** |
| Icons (mipmap) | custom icon_foreground.png | Telegram logo | **Always fork** |
| DEBUG/LOGS | false/false/false | true/true/true (debug builds) | **Always fork** |
| Signing keystore | CI secret (not in repo) | N/A | Keep CI secret |
| Flavors | universal (afat = arm64 only) | universal (all ABIs) | **Keep arm64-only** |
| Versioning | BuildVars.BUILD_VERSION_STRING from gradle | same | Keep fork version scheme |
| Firebase google-services.json | placeholder in CI | required | Placeholder for build, real for FCM |
| SafetyNet key | kept from upstream | same | Keep upstream |
| Endpoints | same as upstream | same | Keep upstream |

---

## 3. Systematic Customizations (Global Rules)

### 3.1 Pin Limits → 1_000_000
**Rule**: Any pin limit config (dialogs, folders, topics, saved messages) defaults to 1_000_000 and ignores server config if server value < 1_000_000.  
**Scope**: `MessagesController.java` — 7 server config cases + 7 default values.  
**Re-apply**: After merge, verify ALL pin limit defaults are 1_000_000 and server handlers ignore server values.

### 3.2 FLAG_SECURE → Always False
**Rule**: `FlagSecureReason` predicate returns `false` unconditionally.  
**Scope**: `LaunchActivity.java`; plus any component that manually sets FLAG_SECURE (SecretMediaViewer, PasscodeViewDialog, etc.).  
**Re-apply**: Search for `setFlags.*FLAG_SECURE` or `FlagSecureReason` and ensure predicate is `() -> false`.

### 3.3 Sponsored Messages → Null
**Rule**: `MessagesController.getSponsoredMessages()` returns `null`.  
**Scope**: `MessagesController.java`.  
**Re-apply**: Ensure method returns null; keep original as `_` suffixed method if exists.

### 3.4 Branding Strings → Hellegram
**Rule**: `AppName`/`AppNameBeta` in ALL `res/values*/strings.xml` = "Hellegram"/"Hellegram Beta".  
**Scope**: Every locale strings.xml.  
**Re-apply**: After merge, `grep -r "AppName" res/values*/strings.xml` — all must be Hellegram.

### 3.5 API ID/Hash → Fork Values
**Rule**: `BuildVars.APP_ID = 28512531`, `APP_HASH = "38fbd573e801092caa93e1c8ac362137"`.  
**Scope**: `BuildVars.java`.  
**Re-apply**: After merge, verify these exact values.

### 3.6 Native Build → arm64-v8a Only
**Rule**: `abiFilters "arm64-v8a"` in all build.gradle flavors.  
**Scope**: `TMessagesProj/build.gradle`, `TMessagesProj_App/build.gradle`.  
**Re-apply**: Verify no armeabi-v7a, x86, x86_64 in abiFilters.

### 3.7 WORLD Vocoder → Preserve Native Lib
**Rule**: `third_party/world/` sources + `partisan/voicechange/world.cpp` + CMake `world` lib linked into `tmessages.49`.  
**Scope**: `TMessagesProj/jni/CMakeLists.txt`, `jni/third_party/world/*`, `jni/partisan/voicechange/world.cpp`.  
**Re-apply**: Verify CMakeLists.txt has world lib definition and linking.

### 3.8 TarsosDSP Dependency
**Rule**: `implementation 'be.tarsos.dsp:core:2.5'` + maven repo `https://mvn.0110.be/releases` in both build.gradle files.  
**Re-apply**: Verify both gradle files.

---

## 4. Detection Signatures Summary (grep patterns)

| Feature | Grep Pattern | Expected Files |
|---------|-------------|----------------|
| Screen Time | `class ScreenTimeTracker` | 1 |
| Screen Time UI | `class ScreenTimeActivity` | 1 |
| Screen Time Breakdown | `class ScreenTimeBreakdownActivity` | 1 |
| Screen Time DateLogic | `class ScreenTimeDateLogic` | 1 |
| Screen Time Charts | `class ScreenTimeChartData` | 1 |
| Voice Changer | `package org.telegram.messenger.partisan.voicechange` | ~40 |
| Voice Changer Settings | `package org.telegram.messenger.partisan.settings` | 7 |
| MAX_ACCOUNTS = 100 | `MAX_ACCOUNT_COUNT = 100` in UserConfig / Defines.h | 2 |
| Saved Tags Non-Premium | `allReactionsAvailable = true` for TYPE_TAGS | 1 |
| Sender Mute | `class SenderMuteController` | 1 |
| Forward Sensitivity | `class ForwardSensitivity` | 1 |
| Anti-Delete | `class AntiDeleteStore` | 1 |
| Pin Limits | `1000000` in MessagesController | 7+ |
| FLAG_SECURE | `FlagSecureReason.*false` | 1+ |
| Sponsored Ads | `getSponsoredMessages.*null` | 1 |
| App Name | `AppName.*Hellegram` | all locales |
| API ID | `APP_ID = 28512531` | 1 |
| arm64-only | `abiFilters \"arm64-v8a\"` | 2 |
| WORLD lib | `add_library\(world` | 1 (CMakeLists) |
| TarsosDSP | `tarsos.dsp:core:2.5` | 2 |

---

## 5. Files Deleted in Fork (Must Stay Deleted)
- `TMessagesProj/src/main/java/org/telegram/messenger/utils/DebugRecordingCanvas.java`
- `TMessagesProj/src/main/java/org/telegram/ui/DebugRecordingCanvasReplayFragment.java`

---

## 6. Verification Checklist (Post-Merge)

| Feature | OK/FAIL | Evidence |
|---------|--------|----------|
| Screen Time Tracker | | `grep -c "class ScreenTimeTracker" ...` == 1 |
| Screen Time Activity | | `grep -c "class ScreenTimeActivity" ...` == 1 |
| Screen Time Breakdown | | `grep -c "class ScreenTimeBreakdownActivity" ...` == 1 |
| Screen Time DateLogic | | `grep -c "class ScreenTimeDateLogic" ...` == 1 |
| VoiceToTextViaBot | | `grep -c "class VoiceToTextViaBot" ...` == 0 (REMOVED) |
| MAX_ACCOUNTS = 100 | | `grep "MAX_ACCOUNT_COUNT" UserConfig.java Defines.h` == 100 |
| Saved Tags Non-Premium | | `grep "allReactionsAvailable = true" ReactionsContainerLayout.java` |
| Voice Changer (partisan) | | `find .../partisan/voicechange -name "*.java" | wc -l` ~40 |
| Voice Changer Settings | | `find .../partisan/settings -name "*.java" | wc -l` == 7 |
| SenderMuteController | | `grep -c "class SenderMuteController" ...` == 1 |
| ForwardSensitivity | | `grep -c "class ForwardSensitivity" ...` == 1 |
| AntiDeleteStore | | `grep -c "class AntiDeleteStore" ...` == 1 |
| Pin Limits = 1M | | `grep "1000000" MessagesController.java | wc -l` >= 7 |
| FLAG_SECURE false | | `grep "FlagSecureReason.*false" LaunchActivity.java` |
| Sponsored null | | `grep "getSponsoredMessages.*null" MessagesController.java` |
| AppName = Hellegram | | `grep -r "AppName.*Hellegram" res/values*/strings.xml` (all locales) |
| API ID = 28512531 | | `grep "APP_ID = 28512531" BuildVars.java` |
| arm64-only | | `grep "arm64-v8a" TMessagesProj/build.gradle TMessagesProj_App/build.gradle` |
| WORLD lib in CMake | | `grep "add_library(world" jni/CMakeLists.txt` |
| TarsosDSP dep | | `grep "tarsos.dsp:core:2.5" *build.gradle` |
| Deleted files gone | | `! -f DebugRecordingCanvas.java && ! -f DebugRecordingCanvasReplayFragment.java` |
| CI workflow exists | | `-f .github/workflows/build-apk.yml` |
| Build passes CI | | GitHub Actions green |

---

## 7. Decisions for the Owner (Post-Merge Review)

1. **Voice Changer native libs**: WORLD vocoder added as static lib. If upstream adds conflicting native audio processing, may need merge.
2. **@mira bot dependency**: Voice-to-text relied on external bot. Feature removed; stock transcription restored with Premium gating.
3. **FCM / google-services.json**: CI uses placeholder. Real file needed for push notifications. Add `GOOGLE_SERVICES_JSON` secret.
4. **Signing keystore**: Stored in `RELEASE_KEYSTORE` Actions secret (base64). Verify secret exists in repo settings.
5. **TarsosDSP maven repo**: External dependency (`https://mvn.0110.be/releases`). If repo disappears, build breaks. Consider vendoring.
6. **Screen Time "Chats Joined" counter**: Uses `MessagesController.getJoinedChatsCounts()` which queries local DB. Ensure it works with upstream DB schema changes.
7. **MAX_ACCOUNTS = 100**: Native `ConnectionsManager` uses lazy instance array + mutex. Monitor memory with many active accounts; consider pruning inactive accounts.
8. **Saved Tags Non-Premium**: Client gates removed; server may reject with PREMIUM_ACCOUNT_REQUIRED. **Requires on-device test with a NON-Premium account** to verify graceful degradation (Bulletin + rollback). If server enforces hard, consider local-only tag fallback.
9. **Screen Time history retention**: Rolling 31-day window pruned at app start + daily on chat resume. Verify no data loss on timezone/DST changes.
10. **CI branch trigger**: `sync/changes-after-13.4.6` added to push trigger; latest-build release gated to main/restore branches only.

---

**End of CUSTOMIZATIONS.md** — Use as acceptance checklist after merge.