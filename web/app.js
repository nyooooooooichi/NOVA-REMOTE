const socket = io();
const $ = (id) => document.getElementById(id);
let role = null;
let peer = null;
let controlChannel = null;
let pendingIce = [];
let gesture = null;
let lastPointAt = 0;

function status(id, message) { $(id).textContent = message; }
function setLive(on) {
  $("liveState").textContent = on ? "CONNECTED" : "OFFLINE";
  $("remoteVideo").style.display = on ? "block" : "none";
  document.querySelector(".placeholder").style.display = on ? "none" : "block";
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
  controlChannel.onopen = () => status("viewerStatus", "映像・操作チャネルを確立しました。");
  controlChannel.onclose = () => status("viewerStatus", "操作チャネルが切断されました。");
  peer.ontrack = (event) => {
    const stream = event.streams && event.streams[0];
    if (stream) $("remoteVideo").srcObject = stream;
    setLive(true);
    $("remoteVideo").play().catch(() => {});
  };
  peer.onicecandidate = (event) => {
    if (event.candidate) socket.emit("signal", { type: "ice", candidate: event.candidate.toJSON() });
  };
  peer.onconnectionstatechange = () => {
    if (!peer) return;
    if (peer.connectionState === "failed" || peer.connectionState === "disconnected") {
      status("viewerStatus", "映像接続が不安定です。ネットワークまたはTURN設定を確認してください。");
    }
  };
  const offer = await peer.createOffer({ offerToReceiveAudio: false, offerToReceiveVideo: true });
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
video.addEventListener("pointerdown", (event) => {
  if (!controlChannel || controlChannel.readyState !== "open") return;
  if (event.pointerType === "mouse" && event.button !== 0) return;
  event.preventDefault();
  video.setPointerCapture(event.pointerId);
  const point = videoPoint(event);
  gesture = { startedAt: performance.now(), points: [{ ...point, t: 0 }] };
  lastPointAt = 0;
});
video.addEventListener("pointermove", (event) => {
  if (!gesture) return;
  event.preventDefault();
  const now = performance.now() - gesture.startedAt;
  if (now - lastPointAt < 12) return;
  const point = videoPoint(event);
  const previous = gesture.points[gesture.points.length - 1];
  if (Math.abs(point.x - previous.x) + Math.abs(point.y - previous.y) > 0.0015) {
    gesture.points.push({ ...point, t: Math.round(now) });
    lastPointAt = now;
  }
});
function finishGesture(event) {
  if (!gesture) return;
  event.preventDefault();
  const now = performance.now() - gesture.startedAt;
  const point = videoPoint(event);
  const previous = gesture.points[gesture.points.length - 1];
  if (!previous || Math.abs(point.x - previous.x) + Math.abs(point.y - previous.y) > 0.0005) {
    gesture.points.push({ ...point, t: Math.round(now) });
  }
  const points = gesture.points.slice(-120);
  const distance = points.reduce((sum, p, i) => {
    if (!i) return sum;
    return sum + Math.hypot(p.x - points[i - 1].x, p.y - points[i - 1].y);
  }, 0);
  const kind = distance < 0.012 ? (now >= 500 ? "longpress" : "tap") : "swipe";
  const payload = JSON.stringify({
    type: "gesture",
    kind,
    durationMs: Math.max(1, Math.min(5000, Math.round(now))),
    points
  });
  if (controlChannel && controlChannel.readyState === "open") controlChannel.send(payload);
  gesture = null;
}
video.addEventListener("pointerup", finishGesture);
video.addEventListener("pointercancel", () => { gesture = null; });

$("create").addEventListener("click", () => {
  role = "host";
  socket.emit("host:create", (result) => {
    if (!result?.ok) return status("hostStatus", result?.error || "コードを発行できませんでした。");
    $("hostCode").textContent = result.code;
    $("hostCode").classList.remove("hidden");
    status("hostStatus", "接続リクエストを待っています。");
    $("create").disabled = true;
  });
});
$("connect").addEventListener("click", () => {
  const code = $("code").value.trim();
  if (!/^\d{6}$/.test(code)) return status("viewerStatus", "6桁のコードを入力してください。");
  role = "viewer";
  socket.emit("viewer:request", { code }, (result) => {
    status("viewerStatus", result?.ok ? "Android側の承認を待っています。" : (result?.error || "接続できません。コードを確認してください。"));
  });
});
$("approve").addEventListener("click", () => {
  socket.emit("host:approve", { approved: true });
  $("approval").classList.add("hidden");
  status("hostStatus", "接続を承認しました。");
});
$("deny").addEventListener("click", () => {
  socket.emit("host:approve", { approved: false });
  $("approval").classList.add("hidden");
  status("hostStatus", "接続を拒否しました。");
});
socket.on("host:approval-request", () => $("approval").classList.remove("hidden"));
socket.on("session:approval", async ({ approved }) => {
  if (!approved) {
    closePeer();
    return status("viewerStatus", "接続は拒否されました。");
  }
  status("viewerStatus", "接続を確立しています…");
  try { await startViewerPeer(); }
  catch (error) {
    closePeer();
    status("viewerStatus", "接続開始に失敗しました: " + (error?.message || "unknown"));
  }
});
socket.on("signal", (payload) => handleSignal(payload).catch((error) => {
  status("viewerStatus", "通信エラー: " + (error?.message || "unknown"));
}));
socket.on("session:ended", () => {
  closePeer();
  status(role === "host" ? "hostStatus" : "viewerStatus", "セッションが終了しました。");
  $("approval").classList.add("hidden");
  $("create").disabled = false;
  $("hostCode").classList.add("hidden");
});
window.addEventListener("beforeunload", () => socket.emit("session:stop"));
