# GMW-B5000 Sync

<p align="center">
  <img src="images/gw_b5600.png" width="160" alt="Casio G-Shock Square">
</p>

An unofficial, stripped-down Android fork of [izivkov/CasioGShockSmartSync](https://github.com/izivkov/CasioGShockSmartSync) tailored specifically for the **Casio GMW-B5000** — focused on accurate NTP time sync, travelling timezone support, reliable background syncing (including HyperOS / Android 12+), and screen-off Find My Phone.

Uses package ID `org.avmedia.gmwb5000sync`, so it can be installed alongside the upstream app.

> **Disclaimer:** This project is unofficial and not affiliated with or endorsed by Casio Computer Co., Ltd.

---

## Features Kept & Added

- **True NTP Time Sync + Live Timezone**
  - Built-in RFC 4330 SNTP client (`time.cloudflare.com` by default, with automatic failover to `time.google.com` and `pool.ntp.org`, 24-hour cache, and phone-clock fallback when offline).
  - Configurable NTP server in **Settings → Time Adjustment**.
  - Syncs Home Time (slot 0), UTC offset, and DST rules against your phone's **live** IANA timezone automatically when travelling.
  - Awaits all 15 BLE setup writes (`0x1D`, `0x1E`, `0x1F`) before sampling NTP-corrected UTC time and transmitting `0x09`, bypassing two upstream `GShockAPI 1.9.0` `TimeIO` accuracy bugs (stale queued timestamp and double-applied DST offset).
  - On-screen clock ticks are aligned to exact NTP whole-second boundaries.
- **Background Sync Reliability (Android 12+ / HyperOS)**
  - Uses `AssociationRequest.DEVICE_PROFILE_WATCH` with Companion Device Manager.
  - Uses a `PendingIntent` BLE fallback scan (`SCAN_MODE_BALANCED`) with a short-lived `connectedDevice` foreground service (`WatchSyncForegroundService`) and shared partial wake lock (`WatchWakeLock`).
  - Re-arms on device boot and app update (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`) and Bluetooth state changes.
- **World Times (Slots 1–5)**
  - Read and edit all 5 GMW-B5000 World Time slots directly via registers `0x1D`, `0x1E`, and `0x1F`.
- **Alarms, Timer & Settings**
  - 5 watch alarms + hourly signal chime, countdown timer, and GMW-B5000 settings.
- **Reliable Find My Phone (including locked / screen-off)**
  - Promotes `WatchSyncForegroundService` to `mediaPlayback` and holds a CPU wake lock while ringing.
  - Adds alarm-usage vibration, DND-safe volume control, URI fallback chain (`TYPE_ALARM` → `TYPE_RINGTONE` → `TYPE_NOTIFICATION` → `ToneGenerator`), debounced lift-to-stop detection, and an ongoing notification with a **Stop** action.
  - Does not cut off when the watch's BLE link drops.

## Removed from Upstream

To keep the APK small and minimize permissions, this fork removes features unrelated to the GMW-B5000:

- Voice commands, health/step/workout tracking, calendar/events sync, camera/music remote actions, notification forwarding, solar/location helpers, watch face/font customization, and Play Store build flavor.
- Unused dependencies (`camerax`, `exifinterface`, `adhan2`, `rrule`, `sunrisesunsetcalculator`, `transport-api`).
- Unused permissions (`CAMERA`, `RECORD_AUDIO`, `CALL_PHONE`, `READ_CALENDAR`, `ACCESS_COARSE_LOCATION`, `WRITE_EXTERNAL_STORAGE`, `ACCESS_NOTIFICATION_POLICY`).

---

## Permissions

| Permission | Purpose |
| :--- | :--- |
| `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT` | BLE discovery and communication with the GMW-B5000 (API 31+) |
| `BLUETOOTH`, `BLUETOOTH_ADMIN`, `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`) | Legacy BLE scanning on Android 11 and below |
| `REQUEST_COMPANION_*` | Companion Device Manager watch profile and background presence wake |
| `INTERNET` | NTP UDP port 123 queries (no analytics, no Casio cloud account) |
| `RECEIVE_BOOT_COMPLETED` | Re-arm presence observation and fallback scan after reboot |
| `POST_NOTIFICATIONS` | Optional sync result notifications and Find My Phone Stop notification |
| `WAKE_LOCK`, `FOREGROUND_SERVICE*`, `MODIFY_AUDIO_SETTINGS`, `VIBRATE` | Keep CPU awake during background sync and ring/vibrate reliably for Find My Phone |

---

## Phone Setup Tips (Xiaomi / Poco HyperOS & Strict OEMs)

1. Set **Battery saver** to **No restrictions (Unrestricted)** for *GMW-B5000 Sync*.
2. Enable **Autostart** (if available on your OEM ROM) so background wakes survive reboots.
3. Open the app once after installing or updating so Companion Device Manager presence observation and the fallback scan are registered.
4. Make sure the official Casio Watches app is not running or competing for the watch connection.

---

## Building from Source

**Requirements:**
- JDK 21
- Android SDK with `platforms;android-37.0` and `build-tools;37.0.0`

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/android-sdk

# Run unit tests
./gradlew :app:testDebugUnitTest

# Build debug APK
./gradlew :app:assembleDebug

# Build minified release APK (R8 enabled)
./gradlew :app:assembleRelease
```

> **Signing note:** Release builds automatically use `signingConfigs.release` when `KEYSTORE_PATH` (default `app/release.keystore`), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` are set, and fall back to `signingConfigs.debug` for local builds without a keystore. GitHub Releases signed by Actions require the `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` repository secrets.

---

## Credits & License

This fork is licensed under the **Apache License 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).

Fork changes were developed with contributions from **Gemini** (AI coding assistant).

All original architecture, BLE protocol reverse-engineering, and core app functionality are created and maintained by **Ivo Zivkov** in:
- [izivkov/CasioGShockSmartSync](https://github.com/izivkov/CasioGShockSmartSync)
- [izivkov/GShockAPI](https://github.com/izivkov/GShockAPI)
