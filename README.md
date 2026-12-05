# NOVA Remote

Android端末を、iPhone SafariまたはPC/Chromebook Chromeから、所有者の明示的な許可を得て遠隔表示・操作するプロジェクトです。

## Repository structure

```text
NOVA-REMOTE/
├── android/          # Android host app (Kotlin / Android Studio)
├── web/              # iPhone Safari / Chrome controller UI
│   ├── index.html
│   ├── style.css
│   └── app.js
├── server/           # Node.js + Socket.IO signaling server
│   └── index.js
├── package.json
└── README.md
```

## Run the web and signaling prototype

Requirements: Node.js 20+

```bash
npm install
npm start
```

Open `http://localhost:3000`.

## Current status (0.3.0 development)

- Web UI moved to `web/`; signaling server moved to `server/`.
- Six-digit pairing code with five-minute expiry and basic attempt throttling.
- Android host app scaffold: MediaProjection capture, foreground service, approval prompt, and AccessibilityService gesture dispatch.
- WebRTC viewer negotiation and a separate DataChannel for normalized gesture packets.
- Browser pointer coordinates are mapped against the actual video content, excluding letterbox bars.
- GitHub Actions workflow builds a debug APK artifact on Android source changes.

**Important:** This is an early integration build, not a verified release. End-to-end streaming and remote gestures have not yet been tested on the SCG07. The standard Android AccessibilityService gesture API dispatches a completed tap/swipe/long-press gesture; it is not raw continuous multitouch injection. Internet connections behind restrictive NATs may require a TURN server.

## Platform design

- Android: host device; MediaProjection for user-approved screen capture.
- iPhone Safari / Chrome: viewer and controller.
- Server: pairing, approval state, and WebRTC signaling.
- Local Wi-Fi and internet access are both intended. Internet deployment must use HTTPS/WSS.

## Privacy and security

- No hidden screen capture or permission bypass.
- Android screen capture starts only after the system permission prompt is accepted.
- Every viewer must be approved by the Android user.
- The Android user can stop sharing at any time.
- Pairing expiry and basic attempt throttling are implemented in the prototype; production still requires stronger identity/authentication, secure deployment, and security review.
