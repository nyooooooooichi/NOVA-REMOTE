package com.novalink.remote

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var serverInput: EditText
    private lateinit var stateText: TextView
    private lateinit var codeText: TextView
    private var receiverRegistered = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                RemoteSessionService.ACTION_STATE -> {
                    stateText.text = intent.getStringExtra("message") ?: "状態を更新しました"
                    intent.getStringExtra("code")?.let { codeText.text = "接続コード: $it" }
                }
                RemoteSessionService.ACTION_APPROVAL_REQUEST -> showApprovalDialog()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 36, 28, 28)
        }
        val title = TextView(this).apply {
            text = "NOVA Remote"
            textSize = 28f
        }
        val description = TextView(this).apply {
            text = "このAndroid端末を、許可したブラウザから遠隔表示・操作します。"
            textSize = 14f
            setPadding(0, 12, 0, 20)
        }
        serverInput = EditText(this).apply {
            hint = "サーバーURL (https://...)"
            setSingleLine(true)
            textSize = 14f
        }
        val startButton = Button(this).apply {
            text = "画面共有を開始"
            setOnClickListener { requestScreenCapture() }
        }
        val accessibilityButton = Button(this).apply {
            text = "遠隔タッチ操作を許可"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val stopButton = Button(this).apply {
            text = "接続・画面共有を停止"
            setOnClickListener {
                startService(Intent(this@MainActivity, RemoteSessionService::class.java).setAction(RemoteSessionService.ACTION_STOP))
                stateText.text = "停止しました"
                codeText.text = ""
            }
        }
        stateText = TextView(this).apply {
            text = "未接続"
            textSize = 14f
            setPadding(0, 18, 0, 8)
        }
        codeText = TextView(this).apply {
            text = ""
            textSize = 24f
            setPadding(0, 8, 0, 8)
        }
        listOf(title, description, serverInput, startButton, accessibilityButton, stopButton, stateText, codeText).forEach {
            layout.addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(layout)
    }

    private fun requestScreenCapture() {
        val url = serverInput.text.toString().trim().trimEnd('/')
        if (!url.startsWith("https://")) {
            stateText.text = "安全のためHTTPSのサーバーURLを入力してください。"
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    @Deprecated("Uses the platform MediaProjection consent result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            stateText.text = "画面共有は許可されませんでした。"
            return
        }
        val serviceIntent = Intent(this, RemoteSessionService::class.java).apply {
            action = RemoteSessionService.ACTION_START
            putExtra(RemoteSessionService.EXTRA_SERVER_URL, serverInput.text.toString().trim().trimEnd('/'))
            putExtra(RemoteSessionService.EXTRA_RESULT_CODE, resultCode)
            putExtra(RemoteSessionService.EXTRA_RESULT_DATA, data)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        stateText.text = "画面共有を準備しています…"
    }

    private fun showApprovalDialog() {
        if (isFinishing) return
        android.app.AlertDialog.Builder(this)
            .setTitle("接続リクエスト")
            .setMessage("ブラウザから接続要求があります。接続を許可しますか？")
            .setPositiveButton("許可") { _, _ -> sendApproval(true) }
            .setNegativeButton("拒否") { _, _ -> sendApproval(false) }
            .setOnCancelListener { sendApproval(false) }
            .show()
    }

    private fun sendApproval(approved: Boolean) {
        startService(Intent(this, RemoteSessionService::class.java).apply {
            action = RemoteSessionService.ACTION_APPROVE
            putExtra(RemoteSessionService.EXTRA_APPROVED, approved)
        })
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(RemoteSessionService.ACTION_STATE)
            addAction(RemoteSessionService.ACTION_APPROVAL_REQUEST)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(stateReceiver, filter)
        }
        receiverRegistered = true
        if (intent.getBooleanExtra("openApproval", false)) {
            intent.removeExtra("openApproval")
            startService(Intent(this, RemoteSessionService::class.java).setAction(RemoteSessionService.ACTION_CHECK_PENDING))
        }
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(stateReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    companion object { private const val REQUEST_CAPTURE = 4102 }
}
