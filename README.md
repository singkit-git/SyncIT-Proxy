# SyncIT Proxy — Standalone Android APK Project

Native Kotlin Android application embedding real Tor (`info.guardianproject:tor-android:0.4.9.18.1` / `libtor.so`), multi-instance SOCKS5 proxy pool, SQLite per-proxy IP blacklists, Unique IP mode, country exit selection, Telnet Control API (`14999`), and persistent Foreground Service with notification actions.

## Option 1: Build APK Without Installing Android Studio (GitHub Actions — ~2 min)
1. Create a new GitHub repository (public or private).
2. Extract this ZIP and upload/push all files inside `SyncIT-Proxy-android/` to the root of that repo (make sure `.github/workflows/build-apk.yml` is included).
3. Open the **Actions** tab -> click **Build SyncIT Proxy APK** -> **Run workflow** (or wait for the automatic push build).
4. Download **SyncITProxy-debug-apk** from the Artifacts section and install `app-debug.apk` on your phone.

## Option 2: Build Locally on Windows (Android Studio or CLI)
1. Open the `SyncIT-Proxy-android` folder in **Android Studio** (with JDK 17 + Android SDK API 35).
2. Wait for Gradle sync (`AGP 8.10.1` / `Gradle 8.11.1` / `Kotlin 2.2.20`).
3. Click **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
4. Output APK: `app\build\outputs\apk\debug\app-debug.apk`.
