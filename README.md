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

## Current status (0.2.0)

- Web UI moved to `web/`.
- Signaling server moved to `server/`.
- Six-digit pairing code with a five-minute expiry.
- Host approval gate before signaling is relayed.
- Basic per-socket pairing-attempt throttling.
- Android app requirements documented in `android/README.md`.

**Important:** The current version is still a pairing/signaling prototype. It does not yet capture the Android screen, establish a WebRTC video stream, or perform remote touch input. Those features require the Android companion app and explicit Android permissions.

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
