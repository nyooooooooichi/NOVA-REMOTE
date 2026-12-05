package com.novalink.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import io.socket.client.Ack
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.ScreenCapturerAndroid
import java.nio.ByteBuffer
import java.net.HttpURLConnection
import java.net.URL

class RemoteSessionService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var socket: Socket? = null
    private var capturer: ScreenCapturerAndroid? = null
    private var peerFactory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var egl: EglBase? = null
    private var textureHelper: SurfaceTextureHelper? = null
    @Volatile private var approved = false
    @Volatile private var stopping = false
    private var pendingApproval = false
    private val pendingIce = mutableListOf<IceCandidate>()
    @Volatile private var configuredIceServers: List<PeerConnection.IceServer> = defaultIceServers()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startSession(intent)
            ACTION_APPROVE -> {
                val allow = intent.getBooleanExtra(EXTRA_APPROVED, false)
                socket?.emit("host:approve", JSONObject().put("approved", allow))
                approved = allow
                pendingApproval = false
                if (!allow) closePeer()
                broadcastState(if (allow) "接続を許可しました" else "接続を拒否しました")
            }
            ACTION_STOP -> stopSession()
            ACTION_CHECK_PENDING -> if (pendingApproval) sendBroadcast(Intent(ACTION_APPROVAL_REQUEST).setPackage(packageName))
        }
        return START_NOT_STICKY
    }

    private fun startSession(intent: Intent) {
        if (socket != null) return
        stopping = false
        createNotificationChannel()
        val notification = buildNotification("画面共有の準備中")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        } ?: run {
            stopSession()
            return
        }
        try {
            startCapture(resultData)
            connectSignaling(intent.getStringExtra(EXTRA_SERVER_URL).orEmpty())
        } catch (error: Exception) {
            broadcastState("画面共有を開始できません: ${error.message}")
            stopSession()
        }
    }

    private fun startCapture(permissionData: Intent) {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext).createInitializationOptions()
        )
        egl = EglBase.create()
        val encoder = DefaultVideoEncoderFactory(egl!!.eglBaseContext, false, false)
        val decoder = DefaultVideoDecoderFactory(egl!!.eglBaseContext)
        // Avoid WebRTC's Android NetworkMonitor callback registration. On some
        // Android devices repeated PeerConnectionFactory lifecycles can trigger
        // ConnectivityManager callback exhaustion inside WebRTC's network_thread,
        // which aborts the whole process through JNI.
        val factoryOptions = PeerConnectionFactory.Options().apply {
            disableNetworkMonitor = true
        }
        peerFactory = PeerConnectionFactory.builder()
            .setOptions(factoryOptions)
            .setVideoEncoderFactory(encoder)
            .setVideoDecoderFactory(decoder)
            .createPeerConnectionFactory()

        videoSource = peerFactory!!.createVideoSource(true)
        textureHelper = SurfaceTextureHelper.create("NOVA-Capture", egl!!.eglBaseContext)
        capturer = ScreenCapturerAndroid(permissionData, object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    if (!stopping) {
                        broadcastState("画面共有が終了しました")
                        stopSession()
                    }
                }
            }
        })
        capturer!!.initialize(textureHelper, applicationContext, videoSource!!.capturerObserver)

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val scale = minOf(1f, 1080f / maxOf(metrics.widthPixels, metrics.heightPixels).toFloat())
        val width = (metrics.widthPixels * scale).toInt().let { if (it % 2 == 0) it else it - 1 }
        val height = (metrics.heightPixels * scale).toInt().let { if (it % 2 == 0) it else it - 1 }
        capturer!!.startCapture(width.coerceAtLeast(2), height.coerceAtLeast(2), 30)
        videoTrack = peerFactory!!.createVideoTrack("nova-screen", videoSource)
        videoTrack!!.setEnabled(true)
    }

    private fun connectSignaling(url: String) {
        if (!url.startsWith("https://")) {
            broadcastState("HTTPSのサーバーURLが必要です")
            stopSession()
            return
        }
        Thread {
            loadIceServers(url)
            connectSocket(url)
        }.start()
    }

    private fun loadIceServers(baseUrl: String) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(baseUrl.trimEnd('/') + "/ice-config").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("Cache-Control", "no-cache")
            }
            val root = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val array = root.optJSONArray("iceServers") ?: return
            val loaded = mutableListOf<PeerConnection.IceServer>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val urls = item.opt("urls")
                val urlList = when (urls) {
                    is org.json.JSONArray -> (0 until urls.length()).mapNotNull { urls.optString(it).takeIf(String::isNotBlank) }
                    is String -> listOf(urls)
                    else -> emptyList()
                }
                for (iceUrl in urlList) {
                    val builder = PeerConnection.IceServer.builder(iceUrl)
                    val username = item.optString("username")
                    val credential = item.optString("credential")
                    if (username.isNotBlank()) builder.setUsername(username)
                    if (credential.isNotBlank()) builder.setPassword(credential)
                    loaded.add(builder.createIceServer())
                }
            }
            if (loaded.isNotEmpty()) configuredIceServers = loaded
        } catch (_: Exception) {
            // Keep the built-in STUN fallback when the optional ICE config endpoint is unavailable.
        } finally {
            connection?.disconnect()
        }
    }

    private fun connectSocket(url: String) {
        try {
            socket = IO.socket(url, IO.Options.builder().setReconnection(true).build())
            socket?.on(Socket.EVENT_CONNECT) {
                socket?.emit("host:create", Ack { args ->
                    val result = args.firstOrNull() as? JSONObject
                    if (result?.optBoolean("ok") == true) {
                        val code = result.optString("code")
                        broadcastState("接続コードを発行しました", code)
                        updateNotification("接続コード: $code")
                    } else {
                        broadcastState("接続コードを発行できませんでした")
                    }
                })
            }
            socket?.on("host:approval-request") {
                pendingApproval = true
                val request = Intent(ACTION_APPROVAL_REQUEST).setPackage(packageName)
                sendBroadcast(request)
                updateNotification("接続リクエストがあります。アプリで確認してください")
            }
            socket?.on("signal") { args ->
                val payload = args.firstOrNull() as? JSONObject ?: return@on
                // Serialize all app-initiated PeerConnection operations on the main thread.
                // Socket.IO callbacks arrive on its own background thread.
                mainHandler.post {
                    if (stopping) return@post
                    try {
                        handleSignal(payload)
                    } catch (error: Throwable) {
                        broadcastState("映像接続処理でエラー: ${error.javaClass.simpleName}: ${error.message ?: "unknown"}")
                        closePeer()
                    }
                }
            }
            socket?.on("viewer:disconnected") {
                mainHandler.post {
                    if (!stopping) {
                        closePeer()
                        broadcastState("ブラウザ未接続。Androidの共有は継続中です")
                        updateNotification("共有中・ブラウザ未接続")
                    }
                }
            }
            socket?.on("session:ended") {
                mainHandler.post {
                    if (!stopping) {
                        broadcastState("リモート側でセッションが終了しました")
                        stopSession()
                    }
                }
            }
            socket?.on(Socket.EVENT_CONNECT_ERROR) { args ->
                broadcastState("サーバー接続エラー: ${args.firstOrNull() ?: "unknown"}")
            }
            socket?.connect()
        } catch (error: Exception) {
            broadcastState("通信を開始できません: ${error.message}")
            stopSession()
        }
    }

    private fun createPeer() {
        if (peer != null) return
        val factory = peerFactory ?: throw IllegalStateException("WebRTC factory is not initialized")
        val config = PeerConnection.RTCConfiguration(configuredIceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        peer = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                broadcastState("映像接続: ${state.name}")
            }
            override fun onStandardizedIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
                broadcastState("接続状態: ${state.name}")
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(candidate: IceCandidate) {
                val json = JSONObject()
                    .put("type", "ice")
                    .put("candidate", JSONObject()
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                        .put("candidate", candidate.sdp))
                socket?.emit("signal", json)
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: org.webrtc.MediaStream) = Unit
            override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) {
                channel.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(previousAmount: Long) = Unit
                    override fun onStateChange() = Unit
                    override fun onMessage(buffer: DataChannel.Buffer) {
                        if (buffer.binary || buffer.data.remaining() > 32768) return
                        val bytes = ByteArray(buffer.data.remaining())
                        buffer.data.get(bytes)
                        try {
                            val packet = JSONObject(String(bytes, Charsets.UTF_8))
                            if (packet.optString("type").startsWith("gesture") && approved) {
                                RemoteAccessibilityService.dispatch(packet)
                            }
                        } catch (_: Exception) { }
                    }
                })
            }
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<org.webrtc.MediaStream>) = Unit
            override fun onTrack(transceiver: org.webrtc.RtpTransceiver) = Unit
            override fun onRemoveTrack(receiver: RtpReceiver) = Unit
        })
        val activePeer = peer ?: throw IllegalStateException("WebRTC peer creation failed")
        videoTrack?.let { track ->
            val sender = activePeer.addTrack(track, listOf("nova-screen-stream"))
                ?: throw IllegalStateException("Screen video track could not be added")
            // Screen sharing benefits from a higher bitrate and a 30 fps ceiling.
            // WebRTC still adapts below this ceiling when the network is constrained.
            try {
                val parameters = sender.parameters
                parameters.encodings.forEach { encoding ->
                    encoding.maxBitrateBps = 1_500_000
                    encoding.maxFramerate = 30
                }
                if (!sender.setParameters(parameters)) {
                    broadcastState("映像品質設定を適用できませんでした。自動設定で続行します")
                }
            } catch (error: Exception) {
                broadcastState("映像品質設定は自動調整です: ${error.message ?: "unknown"}")
            }
        }
    }

    private fun handleSignal(payload: JSONObject) {
        if (stopping) return
        when (payload.optString("type")) {
            "offer" -> {
                approved = true
                createPeer()
                val activePeer = peer ?: return
                val sdp = payload.optString("sdp")
                activePeer.setRemoteDescription(object : SdpObserver {
                    override fun onCreateSuccess(description: SessionDescription) = Unit
                    override fun onSetSuccess() {
                        // SDP callbacks run on WebRTC's signaling thread. Marshal every
                        // follow-up PeerConnection operation onto the service main thread,
                        // where peer creation and teardown are also serialized.
                        mainHandler.post {
                            if (stopping || peer !== activePeer) return@post
                            while (pendingIce.isNotEmpty()) {
                                activePeer.addIceCandidate(pendingIce.removeAt(0))
                            }
                            activePeer.createAnswer(object : SdpObserver {
                                override fun onCreateSuccess(answer: SessionDescription) {
                                    mainHandler.post {
                                        if (stopping || peer !== activePeer) return@post
                                        activePeer.setLocalDescription(object : SdpObserver {
                                            override fun onCreateSuccess(description: SessionDescription) = Unit
                                            override fun onSetSuccess() {
                                                if (!stopping && peer === activePeer) {
                                                    socket?.emit("signal", JSONObject()
                                                        .put("type", "answer")
                                                        .put("sdp", answer.description))
                                                }
                                            }
                                            override fun onCreateFailure(error: String) =
                                                broadcastState("SDP設定エラー: $error")
                                            override fun onSetFailure(error: String) =
                                                broadcastState("SDP設定エラー: $error")
                                        }, answer)
                                    }
                                }
                                override fun onSetSuccess() = Unit
                                override fun onCreateFailure(error: String) =
                                    broadcastState("応答作成エラー: $error")
                                override fun onSetFailure(error: String) =
                                    broadcastState("応答設定エラー: $error")
                            }, MediaConstraints())
                        }
                    }
                    override fun onCreateFailure(error: String) =
                        broadcastState("Offer設定エラー: $error")
                    override fun onSetFailure(error: String) =
                        broadcastState("Offer設定エラー: $error")
                }, SessionDescription(SessionDescription.Type.OFFER, sdp))
            }
            "ice" -> {
                val candidate = payload.optJSONObject("candidate") ?: return
                val ice = IceCandidate(
                    candidate.optString("sdpMid"),
                    candidate.optInt("sdpMLineIndex"),
                    candidate.optString("candidate")
                )
                val activePeer = peer
                if (activePeer != null && activePeer.remoteDescription != null) {
                    activePeer.addIceCandidate(ice)
                } else {
                    pendingIce.add(ice)
                }
            }
        }
    }

    private fun stopSession() {
        // Socket.IO and MediaProjection callbacks may arrive off the main thread.
        // Serialize teardown with all PeerConnection operations.
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            mainHandler.post { stopSession() }
            return
        }
        if (stopping) return
        stopping = true
        try { socket?.emit("session:stop") } catch (_: Exception) { }
        socket?.disconnect()
        socket?.off()
        socket = null
        closePeer()
        try { capturer?.stopCapture() } catch (_: Exception) { }
        capturer?.dispose()
        capturer = null
        videoTrack?.dispose()
        videoTrack = null
        videoSource?.dispose()
        videoSource = null
        textureHelper?.dispose()
        textureHelper = null
        peerFactory?.dispose()
        peerFactory = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        broadcastState("停止しました")
    }

    private fun closePeer() {
        RemoteAccessibilityService.cancelGesture()
        peer?.close()
        peer?.dispose()
        peer = null
    }

    private fun broadcastState(message: String, code: String? = null) {
        val intent = Intent(ACTION_STATE).setPackage(packageName).putExtra("message", message)
        if (code != null) intent.putExtra("code", code)
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "NOVA Remote", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("NOVA Remote")
            .setContentText(message)
            .setContentIntent(PendingIntent.getActivity(
                this, 7202, Intent(this, MainActivity::class.java).putExtra("openApproval", true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            ))
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "共有を停止",
                PendingIntent.getService(
                    this, 7203,
                    Intent(this, RemoteSessionService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    companion object {
        private fun defaultIceServers() = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )
        const val ACTION_START = "com.novalink.remote.START"
        const val ACTION_STOP = "com.novalink.remote.STOP"
        const val ACTION_APPROVE = "com.novalink.remote.APPROVE"
        const val ACTION_CHECK_PENDING = "com.novalink.remote.CHECK_PENDING"
        const val ACTION_STATE = "com.novalink.remote.STATE"
        const val ACTION_APPROVAL_REQUEST = "com.novalink.remote.APPROVAL_REQUEST"
        const val EXTRA_SERVER_URL = "server_url"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_APPROVED = "approved"
        private const val CHANNEL_ID = "nova_remote_session"
        private const val NOTIFICATION_ID = 7201
    }
}
