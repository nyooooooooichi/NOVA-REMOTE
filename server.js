const express = require("express");
const http = require("http");
const { Server } = require("socket.io");
const crypto = require("crypto");

const app = express();
const server = http.createServer(app);
const io = new Server(server, { cors: { origin: false } });
const PORT = process.env.PORT || 3000;
const rooms = new Map();

app.use(express.static("public"));
app.get("/health", (_req, res) => res.json({ ok: true, service: "NOVA Remote", version: "0.1.0" }));

function makeCode() {
  return String(crypto.randomInt(100000, 1000000));
}

io.on("connection", (socket) => {
  socket.on("host:create", (ack = () => {}) => {
    let code;
    do { code = makeCode(); } while (rooms.has(code));
    rooms.set(code, { hostId: socket.id, viewerId: null, approved: false, createdAt: Date.now() });
    socket.join(code);
    socket.data.room = code;
    socket.data.role = "host";
    ack({ ok: true, code });
  });

  socket.on("viewer:request", ({ code } = {}, ack = () => {}) => {
    const room = rooms.get(String(code || ""));
    if (!room || room.viewerId) return ack({ ok: false, error: "Room unavailable" });
    room.viewerId = socket.id;
    socket.join(String(code));
    socket.data.room = String(code);
    socket.data.role = "viewer";
    io.to(room.hostId).emit("host:approval-request", { code });
    ack({ ok: true, waitingForApproval: true });
  });

  socket.on("host:approve", ({ approved } = {}) => {
    const code = socket.data.room;
    const room = rooms.get(code);
    if (!room || socket.data.role !== "host" || room.hostId !== socket.id) return;
    room.approved = approved === true;
    if (room.viewerId) io.to(room.viewerId).emit("session:approval", { approved: room.approved });
  });

  socket.on("signal", (payload) => {
    const code = socket.data.room;
    const room = rooms.get(code);
    if (!room || !room.approved) return;
    const target = socket.data.role === "host" ? room.viewerId : room.hostId;
    if (target) io.to(target).emit("signal", payload);
  });

  socket.on("session:stop", () => {
    const code = socket.data.room;
    const room = rooms.get(code);
    if (!room) return;
    io.to(code).emit("session:ended");
    rooms.delete(code);
  });

  socket.on("disconnect", () => {
    const code = socket.data.room;
    const room = rooms.get(code);
    if (!room) return;
    io.to(code).emit("session:ended");
    rooms.delete(code);
  });
});

server.listen(PORT, "0.0.0.0", () => console.log(`NOVA Remote listening on ${PORT}`));
