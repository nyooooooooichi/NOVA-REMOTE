const express = require("express");
const http = require("http");
const path = require("path");
const { Server } = require("socket.io");
const crypto = require("crypto");

const app = express();
const server = http.createServer(app);
const io = new Server(server);
const PORT = process.env.PORT || 3000;
const WEB_DIR = path.join(__dirname, "..", "web");
const rooms = new Map();
const CODE_TTL_MS = 24 * 60 * 60 * 1000;
const ATTEMPT_WINDOW_MS = 60 * 1000;
const MAX_ATTEMPTS = 8;

app.use(express.static(WEB_DIR));
app.get("/health", (_req, res) => res.json({ ok: true, service: "NOVA Remote", version: "0.3.0" }));
app.get("/ice-config", (_req, res) => {
  const iceServers = [
    { urls: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"] }
  ];
  if (process.env.TURN_URL && process.env.TURN_SHARED_SECRET) {
    const expiresAt = Math.floor(Date.now() / 1000) + 3600;
    const username = `${expiresAt}:${crypto.randomBytes(8).toString("hex")}`;
    const credential = crypto.createHmac("sha1", process.env.TURN_SHARED_SECRET).update(username).digest("base64");
    iceServers.push({
      urls: process.env.TURN_URL.split(",").map((value) => value.trim()).filter(Boolean),
      username,
      credential
    });
  }
  res.set("Cache-Control", "no-store").json({ iceServers });
});

function makeCode() {
  return String(crypto.randomInt(100000, 1000000));
}
function getRoom(code) {
  const room = rooms.get(code);
  if (!room) return null;
  const host = room.hostId && io.sockets.sockets.get(room.hostId);
  // Keep the room alive while the Android host remains connected, even if browsers close.
  if (host && host.connected) return room;
  if (Date.now() - room.createdAt > CODE_TTL_MS) {
    io.to(code).emit("session:ended", { reason: "expired" });
    rooms.delete(code);
    return null;
  }
  return room;
}
function endRoom(code, reason = "ended") {
  if (!code) return;
  const room = rooms.get(code);
  if (!room) return;

  io.to(code).emit("session:ended", { reason });
  rooms.delete(code);

  // Release both sockets so either side can start a fresh session
  // after a disconnect, rejection, expiry, or explicit stop.
  for (const socketId of [room.hostId, room.viewerId]) {
    if (!socketId) continue;
    const participant = io.sockets.sockets.get(socketId);
    if (!participant) continue;
    participant.leave(code);
    delete participant.data.room;
    delete participant.data.role;
  }
}
function allowedAttempt(socket) {
  const now = Date.now();
  const attempts = (socket.data.attempts || []).filter((time) => now - time < ATTEMPT_WINDOW_MS);
  if (attempts.length >= MAX_ATTEMPTS) return false;
  attempts.push(now);
  socket.data.attempts = attempts;
  return true;
}

io.on("connection", (socket) => {
  socket.on("host:create", (ack = () => {}) => {
    if (socket.data.room) return ack({ ok: false, error: "この接続は既にセッション中です。" });
    let code;
    do { code = makeCode(); } while (rooms.has(code));
    rooms.set(code, { hostId: socket.id, viewerId: null, approved: false, createdAt: Date.now() });
    socket.join(code);
    socket.data.room = code;
    socket.data.role = "host";
    ack({ ok: true, code, expiresInSeconds: CODE_TTL_MS / 1000 });
  });

  socket.on("viewer:request", ({ code, viewerToken } = {}, ack = () => {}) => {
    if (!allowedAttempt(socket)) return ack({ ok: false, error: "試行回数が多すぎます。時間をおいてください。" });
    const normalizedCode = String(code || "");
    if (!/^\d{6}$/.test(normalizedCode) || socket.data.room) return ack({ ok: false, error: "コードが無効か、この接続は既に使用中です。" });
    const room = getRoom(normalizedCode);
    if (!room || room.viewerId) return ack({ ok: false, error: "ルームが見つからないか、接続中です。" });
    room.viewerId = socket.id;
    socket.join(normalizedCode);
    socket.data.room = normalizedCode;
    socket.data.role = "viewer";
    const suppliedToken = String(viewerToken || "");
    const tokenMatches = room.viewerTokenHash &&
      suppliedToken.length >= 40 &&
      crypto.timingSafeEqual(
        Buffer.from(room.viewerTokenHash, "hex"),
        crypto.createHash("sha256").update(suppliedToken).digest()
      );
    if (tokenMatches) {
      room.approved = true;
      io.to(socket.id).emit("session:approval", { approved: true });
      ack({ ok: true, waitingForApproval: false, trusted: true });
    } else {
      room.approved = false;
      io.to(room.hostId).emit("host:approval-request", { code: normalizedCode });
      ack({ ok: true, waitingForApproval: true });
    }
  });

  socket.on("host:approve", ({ approved } = {}) => {
    const code = socket.data.room;
    const room = code && getRoom(code);
    if (!room || socket.data.role !== "host" || room.hostId !== socket.id) return;
    room.approved = approved === true;
    if (room.approved && room.viewerId) {
      const viewerToken = crypto.randomBytes(32).toString("hex");
      room.viewerTokenHash = crypto.createHash("sha256").update(viewerToken).digest("hex");
      io.to(room.viewerId).emit("session:approval", { approved: true, viewerToken });
    } else if (room.viewerId) {
      io.to(room.viewerId).emit("session:approval", { approved: false });
    }
    if (!room.approved && room.viewerId) {
      const viewer = io.sockets.sockets.get(room.viewerId);
      io.to(room.viewerId).emit("session:ended", { reason: "denied" });
      if (viewer) {
        viewer.leave(code);
        delete viewer.data.room;
        delete viewer.data.role;
      }
      room.viewerId = null;
    }
  });

  socket.on("signal", (payload) => {
    const code = socket.data.room;
    const room = code && getRoom(code);
    if (!room || !room.approved) return;
    const isHost = socket.data.role === "host" && room.hostId === socket.id;
    const isViewer = socket.data.role === "viewer" && room.viewerId === socket.id;
    if (!isHost && !isViewer) return;
    const target = isHost ? room.viewerId : room.hostId;
    if (target && payload && typeof payload === "object") io.to(target).emit("signal", payload);
  });

  socket.on("session:stop", () => endRoom(socket.data.room));

  socket.on("disconnect", () => {
    const code = socket.data.room;
    const room = code && rooms.get(code);
    if (!room) return;
    if (room.viewerId === socket.id && socket.data.role === "viewer") {
      // A browser tab closing must not stop the Android capture service.
      room.viewerId = null;
      room.approved = Boolean(room.viewerTokenHash);
      io.to(room.hostId).emit("viewer:disconnected");
      return;
    }
    if (room.hostId === socket.id && socket.data.role === "host") {
      endRoom(code, "host_disconnected");
    }
  });
});

server.listen(PORT, "0.0.0.0", () => console.log(`NOVA Remote listening on ${PORT}`));