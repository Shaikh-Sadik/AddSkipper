# FocusGuard

Native Android app (Kotlin + Material 3, no root required) combining:

1. **System-wide Ad & Adult Domain Blocker (`AdBlockVpnService`)**
   - Local on-device **DNS-only split-tunnel VPN** (dual-stack IPv4 + IPv6: `10.111.222.1/32` and `fd00:111:222::1/128`).
   - Normal web/video traffic never passes through a proxy tunnel — only DNS lookups (UDP/53) are filtered locally for full speed and low battery use.
   - Blocks ad/tracker and adult domains with `0.0.0.0` / `::` (and `NXDOMAIN` for non-A/AAAA queries like HTTPS/SVCB).
   - Enforces SafeSearch for Google, Bing, and DuckDuckGo by dynamically resolving their SafeSearch VIPs.
   - Includes bundled ad & adult lists plus a manual **Update lists** button in Settings to merge larger open-source hosts lists (AdAway + StevenBlack) over HTTPS.
   - Supports custom blocked and allowed domains.

2. **Adult Content Detector & 24-Hour App Lock (`GuardAccessibilityService`)**
   - Scans browser address bars, search inputs, and social apps (**Reddit, X, Instagram, Threads, Bluesky, Mastodon, Tumblr, Pinterest, Quora, Discord, Telegram, Snapchat**) **100% locally on-device** (nothing leaves your phone).
   - Uses word-boundary matching, obfuscation normalization, and a **Social App Guard** that detects adult subreddits (`r/nsfw`, `r/gonewild`, etc., while allowlisting SFW photography subs like `r/EarthPorn` and `r/FoodPorn`), 18+ / *Potentially sensitive content* warning gates, NSFW badges, and embedded adult links (`onlyfans.com`, etc.).
   - Bounces you immediately out of NSFW posts/profiles in social apps (`Back`), and locks the app for **24 hours** on an explicit adult search or **3 NSFW hits in 10 minutes**.
   - *(Tip: turn off 18+ / Sensitive Media toggles inside Reddit & X settings so warning gates always appear for interception.)*
   - Clock-tamper guard compares both wall clock and monotonic uptime within the same boot session so skipping the phone clock forward does not unlock apps early.
   - Never locks critical system apps (Settings, Phone, Emergency, Home launcher, Keyboards, FocusGuard itself).
   - Optional **Device Admin** uninstall protection in Settings.

3. **Voice-to-Dismiss Alarm (`AlarmRingingService` + `AlarmDismissActivity`)**
   - Exact scheduling with `AlarmManager.setAlarmClock()` (reliable in Doze mode) and `BOOT_COMPLETED` recovery.
   - Wakes over the lock screen with looping `USAGE_ALARM` audio and vibration.
   - Shows a random English paragraph (Short, Medium, or Long) and tracks spoken words in real time with green highlighting using Android `SpeechRecognizer` (prefers offline English pack, falls back to online).
   - Softens alarm volume while listening so your voice is captured cleanly.
   - Includes a **Test 5s** button on the Alarms tab and an exact-typing fallback (paste disabled) if a device has no microphone or speech engine.
   - **Phone Clock App Alarm Detection (`ClockAlarmListenerService` + `ExternalAlarmReceiver`):** reads the next scheduled Clock alarm via `AlarmManager.getNextAlarmClock()` (with one-tap **Import** on the Alarms tab) and automatically intercepts ringing alarms from Google Clock, Samsung Clock, OnePlus/OPPO/Realme, Vivo, Xiaomi/MIUI, Huawei/Honor, and AOSP Clock when Notification Access is enabled. If you dismiss/snooze the Clock app without reading the paragraph, FocusGuard takes over the alarm sound until you finish.

> **Scope note:** YouTube-specific ad skipping and background playback are intentionally skipped in this version.

## Install & First-Time Setup

1. Install `app/build/outputs/apk/debug/app-debug.apk` on your Android phone (Android 8.0 / API 26+).
2. Open **FocusGuard** and grant the prompted permissions:
   - **Start DNS Shield** → approve the local VPN prompt.
   - **Accessibility Guard** → enable FocusGuard in Android Accessibility Settings.
   - **Private DNS warning** (if shown) → set Android *Private DNS* to **Off** so Android doesn't bypass local VPN DNS filtering.
   - **Microphone** & **Notifications** (and **Exact Alarms** on Android 12+).
   - *(Optional)* Enable **Uninstall Protection (Device Admin)** in Settings or on **Shield → Setup Health**.
   - *(Optional, advanced)* **Device Owner Mode (True Hidden App Icons + OS Uninstall Lock):**
     1. Install FocusGuard APK.
     2. Temporarily remove Google/other accounts from *Android Settings → Passwords & accounts* (required by Android for Device Owner activation).
     3. Run from PC with USB debugging enabled:
        ```powershell
        adb shell dpm set-device-owner com.focusguard.app/.guard.GuardDeviceAdminReceiver
        ```
     4. Sign back into your Google account. Locked apps are now **literally hidden** from the Home screen, app drawer, and Recents for 24 hours, auto-restore via exact `AlarmManager` wake-up, and you can toggle **OS-Level Uninstall Lock** or safely **Unhide All Apps & Remove Device Owner** anytime in **Settings**.

## Build From Source

Requires JDK 17 and Android SDK 34 (build-tools `35.0.0`). Set `sdk.dir` in `local.properties`, then:

```powershell
$env:JAVA_HOME = "C:\Program Files (x86)\Android\openjdk\jdk-17.0.14"
.\gradlew.bat assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
