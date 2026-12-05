# NOVA Remote — Android Host

Android companion application for the user's own Android device.

## Target
- Kotlin / Android Studio
- Android 8.0+ (API 26+); initial device validation target: SCG07 / Android 13
- Target SDK 35
- WebRTC Android SDK: `io.github.webrtc-sdk:android:150.7871.09`

## Build
Open the repository root in Android Studio, allow Gradle sync, then build:
` :android:app:assembleDebug `

GitHub Actions also builds a debug APK when Android project files change. The APK is uploaded as the `nova-remote-debug-apk` workflow artifact.

## Start a session
1. Deploy the signaling server with HTTPS.
2. Enter the server's HTTPS base URL in NOVA Remote.
3. Tap **画面共有を開始** and accept Android's system screen-capture prompt.
4. Copy the six-digit code displayed by the Android app into the controller page.
5. Approve every incoming viewer request on the Android device.
6. For remote gestures, explicitly enable NOVA Remote in Android Accessibility settings.

## Implemented in this prototype
- MediaProjection-based screen capture through a visible foreground service
- WebRTC screen video track, hardware encoder/decoder preference, 60 FPS capture request, up to 1920 px long edge
- Socket.IO pairing and explicit host approval
- WebRTC DataChannel for normalized tap, long-press, and swipe gestures
- Optional TURN ICE configuration fetched from the signaling server
- Persistent notification with a Stop Sharing action

## Important limitations
- This is an early integration build. It has not yet been validated end-to-end on the SCG07.
- Android AccessibilityService dispatches a complete gesture after the browser pointer is released. It is not raw continuous multitouch injection; Android does not expose that capability to ordinary apps.
- A 60 FPS capture request is a target, not a guarantee. Device thermals, encoder support, network quality, and browser decoding determine actual performance.
- TURN is needed for reliable internet connectivity across restrictive NATs. Configure `TURN_URL` and `TURN_SHARED_SECRET` on the server and configure the TURN relay with the same REST shared secret.
- The app only connects to HTTPS signaling endpoints.

## Privacy and security
- No hidden capture, stealth mode, permission bypass, shell execution, or background auto-approval.
- Screen capture requires Android's system consent each session.
- Each viewer requires approval on the Android device.
- The Android user can stop sharing from the app or persistent notification.
