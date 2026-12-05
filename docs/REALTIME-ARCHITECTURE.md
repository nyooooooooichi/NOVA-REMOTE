# NOVA Remote — Low-latency architecture

## Media path
- Android captures only after the Android system MediaProjection consent dialog.
- WebRTC carries the screen as a video track; Socket.IO is only the signaling path.
- The browser decodes the stream directly through the native WebRTC stack.
- Use hardware H.264 encode/decode when supported and let WebRTC adapt bitrate to available bandwidth.
- A TURN relay is required for reliable connections across restrictive NATs. Configure `TURN_URL` and `TURN_SHARED_SECRET` on the signaling server. The server issues one-hour HMAC-SHA1 TURN REST credentials per ICE-config request; never expose or commit the shared secret. The TURN server must be configured with the same REST shared secret.

## Control path
- A separate WebRTC DataChannel named `nova-control` carries normalized gesture packets.
- Gesture coordinates are normalized to the displayed video content (0..1), excluding letterbox bars.
- Gesture packet points carry relative timestamps, preserving the shape and timing of a swipe.
- The Android host converts normalized coordinates to its current display dimensions and asks the explicitly enabled AccessibilityService to dispatch the gesture.
- The viewer does not send arbitrary shell commands, package launches, or hidden input injection.

## Latency policy
- Do not send video frames through Socket.IO.
- Do not queue stale pointer samples indefinitely; cap each gesture packet to 120 points.
- Keep gesture data on its own DataChannel so signaling and video do not block input.
- Use reliable ordered delivery for completed gestures. If continuous pointer streaming is added later, use a separate unordered channel with bounded retransmission.

## Platform constraints
- Android MediaProjection requires user consent and a foreground service.
- Accessibility gesture dispatch is an OS-mediated gesture API. It dispatches a complete gesture and is not equivalent to privileged raw multitouch injection.
- Screen capture and remote gestures stop when the Android user stops the session or Android revokes the projection.
