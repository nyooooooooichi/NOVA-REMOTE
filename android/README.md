# NOVA Remote — Android Host

Android companion application project.

## Target
- Kotlin
- Android 13+ (initial device validation: Samsung SCG07 / Android 13)
- Android Studio / Gradle

## Planned capabilities
- Pairing code display and session management
- User-approved screen capture through MediaProjection
- Foreground service with a persistent notification while sharing
- Per-viewer approval on the Android device
- WebRTC video transport and Socket.IO signaling
- Remote gestures through AccessibilityService, only after the device owner explicitly enables it in Android Settings
- Persistent in-app and notification Stop Sharing actions

## Privacy and security
- No hidden capture, stealth mode, or permission bypass.
- Screen capture starts only after the Android user accepts the system prompt.
- Each remote viewer must be approved on the Android device.
- The Android user can stop sharing at any time.
- Pairing codes expire and connection attempts are rate-limited by the server.

The Android Studio project files will be added in the next implementation milestone.