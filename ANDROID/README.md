# NOVA Remote Android Host

Android host app target: Android 13+ (initial device validation: SCG07 / Android 13).

## Planned implementation
- Kotlin + AndroidX
- MediaProjection for user-approved screen capture
- Foreground service with a persistent notification while sharing
- Explicit, user-visible session approval
- AccessibilityService only after the device owner explicitly enables it in Android Settings
- WebRTC video transport and Socket.IO signaling
- A persistent in-app Stop Sharing action and Android notification action

## Security requirements
- No hidden capture, stealth mode, or automatic permission bypass.
- Screen capture starts only after the Android user grants the system prompt.
- Each remote viewer must be approved on the Android device.
- Stop sharing immediately when the Android user ends the session.
- Pairing codes are short-lived in production and should be rate-limited.
