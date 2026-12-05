const socket = io();
const $ = (id) => document.getElementById(id);
let peer = null;
let controlChannel = null;
let pendingIce = [];
let gesture = null;
let lastPointAt = 0;
const savedCode = localStorage.getItem("novaRemoteCode") || "";
if (savedCode) $("code").value = savedCode;

function requestViewerConnection() {
  const code = $("code").value.trim();
  if (!/^\d{6}$/.test(code)) return status("6桁のコードを入力してください。");
  localStorage.setItem("novaRemoteCode", code);
  const viewerToken = localStorage.getItem("novaRemoteToken:" + code) || "";
  socket.emit("viewer:request", { code, viewerToken }, (result) => {
    status(result?.ok ? (result.waitingForApproval ? "Android側の承認を待っています。" : "登録済み端末に再接続しています。") : (result?.error || "接続できません。コードを確認してください。"));
  });
}

function status(message) { $("viewerStatus").textContent = message; }
const remoteVideo = $("remoteVideo");
const viewport = document.querySelector(".viewport");
const fullscreenButton = $("fullscreenBtn");
const playButton = $("playVideoBtn");
function isFullscreen() {
  return document.fullscreenElement === viewport || viewport.classList.contains("is-fullscreen");
}
function syncFullscreenButton() {
  const active = isFullscreen();
  fullscreenButton.textContent = active ? "全画面解除" : "全画面";
  fullscreenButton.setAttribute("aria-label", active ? "全画面を解除" : "全画面表示");
}
async function exitViewerFullscreen() {
  if (document.fullscreenElement === viewport) {
    await document.exitFullscreen();
  } else {
    viewport.classList.remove("is-fullscreen");
    document.body.classList.remove("fullscreen-open");
  }
  syncFullscreenButton();
}
fullscreenButton.addEventListener("click", async () => {
  try {
    if (isFullscreen()) {
      await exitViewerFullscreen();
    } else if (viewport.requestFullscreen && document.fullscreenEnabled) {
      await viewport.requestFullscreen();
    } else {
      viewport.classList.add("is-fullscreen");
      document.body.classList.add("fullscreen-open");
    }
    syncFullscreenButton();
  } catch (_) {
    // iOS Safari does not consistently support element fullscreen; use CSS fullscreen.
    viewport.classList.add("is-fullscreen");
    document.body.classList.add("fullscreen-open");
    syncFullscreenButton();
  }
});
document.addEventListener("fullscreenchange", syncFullscreenButton);
playButton.addEventListener("click", async () => {
  try {
    await remoteVideo.play();
    playButton.classList.add("hidden");
    status("Android画面を表示中です。");
  } catch (_) {
    status("映像を再生できません。接続状態を確認してください。");
  }
});
remoteVideo.addEventListener("playing", () => playButton.classList.add("hidden"));
remoteVideo.addEventListener("pause", () => {
  if (remoteVideo.srcObject) playButton.classList.remove("hidden");
});
syncFullscreenButton();
function setLive(on) {
  $("liveState").textContent = on ? "CONNECTED" : "OFFLINE";
  viewport.classList.toggle("is-live", on);
  remoteVideo.style.display = on ? "block" : "none";
  $("placeholder").style.display = on ? "none" : "block";
  if (!on) playButton.classList.add("hidden");
}
function closePeer() {
  if (controlChannel) { try { controlChannel.close(); } catch (_) {} }
  if (peer) { try { peer.close(); } catch (_) {} }
  controlChannel = null;
  peer = null;
  pendingIce = [];
  setLive(false);
}
async function iceConfig() {
  try {
    const response = await fetch("/ice-config", { cache: "no-store" });
    if (response.ok) return await response.json();
  } catch (_) {}
  return { iceServers: [{ urls: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"] }] };
}
async function startViewerPeer() {
  closePeer();
  const config = await iceConfig();
  peer = new RTCPeerConnection(config);
  controlChannel = peer.createDataChannel("nova-control", { ordered: true });
  controlChannel.onopen = () => status("映像・操作チャネルを確立しました。");
  controlChannel.onclose = () => status("操作チャネルが切断されました。");
  peer.ontrack = async (event) => {
    const video = $("remoteVideo");
    // Mobile Safari/Chrome need inline, muted playback for WebRTC video.
    video.autoplay = true;
    video.muted = true;
    video.defaultMuted = true;
    video.playsInline = true;
    video.controls = false;
    video.setAttribute("autoplay", "");
    video.setAttribute("muted", "");
    video.setAttribute("playsinline", "");
    video.setAttribute("webkit-playsinline", "");
    const stream = event.streams && event.streams[0]
      ? event.streams[0]
      : new MediaStream([event.track]);
    video.srcObject = stream;
    video.style.display = "block";
    setLive(true);
    status("映像トラックを受信しました。映像データを待っています…");
    playButton.classList.remove("hidden");
    try {
      await video.play();
    } catch (error) {
      status("自動再生がブロックされました。右下ではなく中央の「映像を再生」を押してください。");
      playButton.classList.remove("hidden");
      const resumePlayback = () => {
        video.play().then(() => {
          status("Android画面を表示中です。");
        }).catch(() => {});
      };
      video.addEventListener("click", resumePlayback, { once: true });
      video.addEventListener("touchend", resumePlayback, { once: true });
    }
  };
  $("remoteVideo").onloadedmetadata = () => {
    status("映像を受信しました。画面サイズ: " + $("remoteVideo").videoWidth + "×" + $("remoteVideo").videoHeight);
  };
  $("remoteVideo").onplaying = () => status("Android画面を表示中です。");
  $("remoteVideo").onloadeddata = () => {
    if ($("remoteVideo").videoWidth > 0) status("Android画面を受信しています。");
  };
  // Returning to a mobile browser tab may suspend media playback.
  document.addEventListener("visibilitychange", () => {
    const video = $("remoteVideo");
    if (!document.hidden && video.srcObject && video.paused) {
      video.play().catch(() => status("映像部分をタップして再生してください。"));
    }
  });
  $("remoteVideo").onerror = () => status("映像要素エラー: " + ($("remoteVideo").error?.message || "再生できません"));
  peer.onicecandidate = (event) => {
    if (event.candidate) socket.emit("signal", { type: "ice", candidate: event.candidate.toJSON() });
  };
  peer.onconnectionstatechange = () => {
    if (!peer) return;
    if (peer.connectionState === "failed" || peer.connectionState === "disconnected") {
      status("映像接続が不安定です。ネットワークまたはTURN設定を確認してください。");
    }
  };
  // Explicit recvonly transceiver is more reliable on iOS Safari than the legacy offerToReceiveVideo option.
  peer.addTransceiver("video", { direction: "recvonly" });
  const offer = await peer.createOffer();
  await peer.setLocalDescription(offer);
  socket.emit("signal", { type: "offer", sdp: offer.sdp });
}
async function handleSignal(payload) {
  if (!payload || typeof payload !== "object") return;
  if (payload.type === "answer" && peer) {
    await peer.setRemoteDescription({ type: "answer", sdp: payload.sdp });
    for (const candidate of pendingIce) await peer.addIceCandidate(candidate);
    pendingIce = [];
  } else if (payload.type === "ice" && payload.candidate && peer) {
    const candidate = new RTCIceCandidate(payload.candidate);
    if (peer.remoteDescription) await peer.addIceCandidate(candidate);
    else pendingIce.push(candidate);
  }
}
function videoPoint(event) {
  const video = $("remoteVideo");
  const rect = video.getBoundingClientRect();
  const vw = video.videoWidth || rect.width;
  const vh = video.videoHeight || rect.height;
  const scale = Math.min(rect.width / vw, rect.height / vh);
  const shownW = vw * scale;
  const shownH = vh * scale;
  const left = rect.left + (rect.width - shownW) / 2;
  const top = rect.top + (rect.height - shownH) / 2;
  return {
    x: Math.max(0, Math.min(1, (event.clientX - left) / shownW)),
    y: Math.max(0, Math.min(1, (event.clientY - top) / shownH))
  };
}
const video = $("remoteVideo");
function sendControl(packet, force = false) {
  if (!controlChannel || controlChannel.readyState !== "open") return false;
  if (!force && controlChannel.bufferedAmount > 96 * 1024) return false;
  controlChannel.send(JSON.stringify(packet));
  return true;
}
video.addEventListener("pointerdown", (event) => {
  if (!controlChannel || controlChannel.readyState !== "open") return;
  if (event.pointerType === "mouse" && event.button !== 0) return;
  event.preventDefault();
  video.setPointerCapture(event.pointerId);
  const point = videoPoint(event);
  gesture = {
    startedAt: performance.now(),
    points: [{ ...point, t: 0 }],
    streaming: false,
    lastSentAt: 0
  };
});
video.addEventListener("pointermove", (event) => {
  if (!gesture) return;
  event.preventDefault();
  const now = performance.now() - gesture.startedAt;
  const point = videoPoint(event);
  const previous = gesture.points[gesture.points.length - 1];
  const distance = Math.hypot(point.x - previous.x, point.y - previous.y);
  if (distance < 0.0012) return;
  gesture.points.push({ ...point, t: Math.round(now) });

  // Start a continuous Android stroke only after the pointer has clearly moved.
  if (!gesture.streaming) {
    const totalDistance = gesture.points.reduce((sum, p, i) =>
      i ? sum + Math.hypot(p.x - gesture.points[i - 1].x, p.y - gesture.points[i - 1].y) : 0, 0);
    if (totalDistance < 0.006) return;
    gesture.streaming = sendControl({
      type: "gesture:start",
      point: gesture.points[0]
    });
    if (!gesture.streaming) return;
    const initialPoints = gesture.points.slice(1);
    if (initialPoints.length && sendControl({ type: "gesture:move", points: initialPoints })) {
      gesture.points = [gesture.points[gesture.points.length - 1]];
    }
    gesture.lastSentAt = now;
    return;
  }

  // Keep input near 60 Hz; the reliable ordered data channel preserves stroke order.
  if (now - gesture.lastSentAt >= 16) {
    const points = gesture.points.slice(1);
    if (points.length && sendControl({ type: "gesture:move", points })) {
      gesture.points = [gesture.points[gesture.points.length - 1]];
    }
    gesture.lastSentAt = now;
  }
});
function finishGesture(event) {
  if (!gesture) return;
  event.preventDefault();
  const now = performance.now() - gesture.startedAt;
  const point = videoPoint(event);
  const previous = gesture.points[gesture.points.length - 1];
  if (!previous || Math.hypot(point.x - previous.x, point.y - previous.y) > 0.0005) {
    gesture.points.push({ ...point, t: Math.round(now) });
  }

  if (gesture.streaming) {
    const remaining = gesture.points.slice(1);
    sendControl({ type: "gesture:end", points: remaining }, true);
  } else {
    const points = gesture.points;
    const distance = points.reduce((sum, p, i) =>
      i ? sum + Math.hypot(p.x - points[i - 1].x, p.y - points[i - 1].y) : 0, 0);
    const kind = distance < 0.012 ? (now >= 500 ? "longpress" : "tap") : "swipe";
    sendControl({
      type: "gesture",
      kind,
      durationMs: Math.max(1, Math.min(5000, Math.round(now))),
      points: points.slice(-120)
    });
  }
  gesture = null;
}
video.addEventListener("pointerup", finishGesture);
video.addEventListener("pointercancel", () => {
  if (gesture?.streaming) sendControl({ type: "gesture:end", points: [] }, true);
  gesture = null;
});

$("connect").addEventListener("click", requestViewerConnection);

socket.once("connect", () => {
  if (/^\d{6}$/.test(savedCode)) requestViewerConnection();
});
socket.on("session:approval", async ({ approved, viewerToken }) => {
  const code = $("code").value.trim();
  if (approved && viewerToken && /^\d{6}$/.test(code)) {
    localStorage.setItem("novaRemoteToken:" + code, viewerToken);
  }
  if (!approved) {
    closePeer();
    return status("接続は拒否されました。");
  }
  status("接続を確立しています…");
  try { await startViewerPeer(); }
  catch (error) {
    closePeer();
    status("接続開始に失敗しました: " + (error?.message || "unknown"));
  }
});
socket.on("signal", (payload) => handleSignal(payload).catch((error) => {
  status("通信エラー: " + (error?.message || "unknown"));
}));
socket.on("session:ended", () => {
  closePeer();
  const code = $("code").value.trim();
  if (/^\d{6}$/.test(code)) localStorage.removeItem("novaRemoteToken:" + code);
  status("Android側でセッションが停止しました。");
});
// Closing or refreshing this page only disconnects the viewer.
// The Android host remains active until the Android user presses Stop.
