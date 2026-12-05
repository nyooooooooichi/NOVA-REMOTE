# NOVA Remote

Consent-based remote viewing and control prototype for an Android device, using an iPhone or Chrome browser as the viewer/controller.

## Current prototype
- Node.js + Express + Socket.IO signaling server
- Six-digit pairing code
- Android-host approval gate before signaling is relayed
- Responsive browser pairing UI
- Android host implementation plan in `ANDROID/README.md`

## Run locally
```bash
npm install
npm start
``
Open `http://localhost:3000`.

## Current limitations
This is the signaling and web UI foundation only. It does not yet capture Android's screen or inject remote touch events. Those require the Android companion app, explicit Android permissions, and WebRTC media/control implementation.

## Safety and privacy
- No hidden capture or permission bypass.
- Android screen capture starts only after the Android user accepts the system prompt.
- Each viewer must be approved on the Android device.
- The Android user can stop sharing at any time.
- Production deployment must use HTTPS/WSS, short-lived pairing codes, rate limiting, and authenticated session ownership.
