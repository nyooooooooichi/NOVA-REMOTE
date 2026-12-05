const socket = io();
const $ = (id) => document.getElementById(id);
let role = null;
let peer = null;

function status(id, message) { $(id).textContent = message; }
function setLive(on) { $("liveState").textContent = on ? "CONNECTED" : "OFFLINE"; }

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
  status("hostStatus", "接続を承認しました。映像転送はAndroidアプリ実装後に有効になります。");
});
$("deny").addEventListener("click", () => {
  socket.emit("host:approve", { approved: false });
  $("approval").classList.add("hidden");
  status("hostStatus", "接続を拒否しました。");
});

socket.on("host:approval-request", () => $("approval").classList.remove("hidden"));
socket.on("session:approval", ({ approved }) => {
  status("viewerStatus", approved ? "接続が承認されました。Androidアプリの映像機能を待っています。" : "接続は拒否されました。");
});
socket.on("signal", (payload) => {
  window.dispatchEvent(new CustomEvent("nova-signal", { detail: payload }));
});
socket.on("session:ended", () => {
  setLive(false);
  status(role === "host" ? "hostStatus" : "viewerStatus", "セッションが終了しました。");
  $("approval").classList.add("hidden");
  $("create").disabled = false;
  $("hostCode").classList.add("hidden");
  if (peer) { peer.close(); peer = null; }
});
window.addEventListener("beforeunload", () => socket.emit("session:stop"));