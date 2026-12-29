# FreeStrum APK

Android application project for FreeStrum, a local-first chord and audio player.

See the build workflow under `.github/workflows/android-apk.yml`. GitHub Actions builds a debug APK and publishes it as a downloadable workflow artifact.

## Build limitations

The current Android app is an offline-first prototype. It supports local audio import, playback, a lightweight chord-candidate estimate, transposition, and a local song library. It does not yet include Spotify OAuth or YouTube import in the Android app. The chord estimator is experimental and should not be treated as a reliable transcription engine.

The debug APK is intended for personal testing, not Play Store distribution. No physical-device test is claimed until the APK has been installed and checked on a device.
