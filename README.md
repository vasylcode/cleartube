# cleartube

No YouTube account, API key, backend, analytics, or third-party runtime libraries. Requires Android TV / Google TV 8.0 or newer with a working Android System WebView. ClearTube relies on **YouTube's public RSS feeds** and **yout-ube.com** for playback.

```sh
adb connect TV_IP:DEBUGGING_PORT
adb install -r ~/cleartube.apk
adb disconnect
```

## Development

Native Java 17 Android views and WebView; no third-party runtime dependencies.

- JDK 17, Gradle 8.11.1 (included wrapper), Android Gradle Plugin 8.9.1.
- Android SDK: compile/target API 35, minimum API 26 (Android 8.0).
- Build-tools 35.0.0; platform-tools for ADB. Android Studio is not required.
- Test-only dependencies: JUnit 4.13.2, org.json 20240303, kxml2 2.3.0.

Install the JDK and Android SDK command-line tools, accept the SDK licenses,
and install `platforms;android-35`, `build-tools;35.0.0`, and `platform-tools`.
Set `JAVA_HOME` to the JDK directory and `ANDROID_HOME` to the SDK directory;
ensure `$JAVA_HOME/bin` is on `PATH`. From the project root:

```sh
./gradlew assembleDebug lintDebug testDebugUnitTest

# Optional network check: live channel-handle discovery and RSS parsing
./gradlew :app:liveSmoke
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`. Gradle signs it with
`~/.android/debug.keystore`. Preserve the signing key to update an installed
app without uninstalling it. Release builds (`./gradlew assembleRelease`)
require separate signing before installation/distribution.

Offline tests cover parsing and data handling. Playback and remote navigation
must be tested on a TV; successful compilation does not verify WebView playback.
