# TempLogger Android app

Connects to the ESP32 TempLogger over Bluetooth LE, downloads the logged
readings, stores them on the phone, and charts them.

## Getting the APK

GitHub builds the app automatically every time files in this repository change
(see the **Actions** tab). When a build finishes, the APK is attached to the
**latest** release:

`https://github.com/<your-username>/<this-repo>/releases/tag/latest`

Open that page on your phone and tap **TempLogger.apk**. Android will ask you to
allow installs from your browser the first time ("Install unknown apps").

New builds install over the old one and keep your stored data, because the
signing key (`app/debug.keystore`) is kept in the repository. Don't delete it.

## Using the app

- **Connect**: finds the logger by name ("TempLogger") and connects.
  It syncs automatically on connect.
- **Sync**: downloads readings logged since the last sync.
  **Long-press Sync** to re-download the whole log.
- **6H / 24H / 7D / 30D / All**: chart range, ending at the latest reading.
- **Touch and drag on the chart** to read individual values.
- **Save CSV**: saves all readings to a file (Downloads, Drive, etc.).
- **Clear phone data**: deletes the app's copy only. The SD card isn't touched.

Requires the matching ESP32 firmware (`ESP32_TempLogger_RTC.ino` with the
`SINCE` command).

## Building on a computer (optional)

Open the folder in Android Studio, or with Gradle 8.7+ and the Android SDK
installed run `gradle assembleDebug`.
