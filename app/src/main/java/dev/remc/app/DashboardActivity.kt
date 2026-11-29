package dev.remc.app

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import android.app.AlertDialog
import android.net.Uri
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.remc.app.playit.PlayitManager
import dev.remc.app.playit.PlayitState
import dev.remc.app.server.Net
import dev.remc.app.server.ServerDocumentsProvider
import dev.remc.app.server.ServerManager
import dev.remc.app.server.Tuning
import dev.remc.app.server.State

/** Plain native control screen: start/stop, EULA consent, live console, command input. Polls ServerManager once a second. */
class DashboardActivity : Activity() {
    private lateinit var mgr: ServerManager
    private lateinit var status: TextView
    private lateinit var address: TextView
    private lateinit var warn: TextView
    private lateinit var playitInfo: TextView
    private lateinit var playitBtn: Button
    private lateinit var playitCopy: Button
    private lateinit var playit: PlayitManager
    private var tickCount = 0
    private lateinit var eulaBox: LinearLayout
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var console: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private var since = 0L
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mgr = ServerManager.get(this)
        playit = PlayitManager.get(this)
        if (!GuideActivity.done(this)) startActivity(Intent(this, GuideActivity::class.java))
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        val pad = (12 * resources.displayMetrics.density).toInt()

        status = TextView(this).apply { textSize = 16f }
        address = TextView(this).apply { setTextIsSelectable(true); textSize = 15f }
        warn = TextView(this).apply {
            setTextColor(0xFFB00020.toInt())
            setOnClickListener { startActivity(Intent(this@DashboardActivity, GuideActivity::class.java)) }
        }
        playitInfo = TextView(this).apply { setTextIsSelectable(true); textSize = 14f }
        playitBtn = Button(this).apply { setOnClickListener { onPlayitButton() } }
        playitCopy = Button(this).apply { text = "외부 주소 복사"; setOnClickListener { copyExternal() } }
        val playitRow = LinearLayout(this).apply {
            addView(playitBtn, LinearLayout.LayoutParams(0, -2, 1f))
            addView(playitCopy, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val toolRow2 = LinearLayout(this).apply {
            addView(Button(context).apply { text = "안내"; setOnClickListener { startActivity(Intent(context, GuideActivity::class.java)) } }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context).apply { text = "진단(JVM 테스트)"; setOnClickListener { startActivity(Intent(context, MainActivity::class.java)) } }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val toolRow = LinearLayout(this).apply {
            addView(Button(context).apply { text = "주소 복사"; setOnClickListener { copyAddress() } }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context).apply { text = "서버 폴더 열기"; setOnClickListener { openFiles() } }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        eulaBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply { text = "서버를 시작하려면 Minecraft EULA(https://aka.ms/MinecraftEULA)에 동의해야 합니다." })
            addView(Button(context).apply {
                text = "EULA에 동의합니다"
                setOnClickListener { mgr.acceptEula(); refresh() }
            })
        }
        startBtn = Button(this).apply { text = "시작"; setOnClickListener { startServer() } }
        stopBtn = Button(this).apply { text = "정지"; setOnClickListener { mgr.stop() } }
        console = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(console) }
        input = EditText(this).apply {
            hint = "명령 (예: list)"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> send(); true }
        }
        val row = LinearLayout(this).apply {
            addView(startBtn, LinearLayout.LayoutParams(0, -2, 1f))
            addView(stopBtn, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val cmdRow = LinearLayout(this).apply {
            addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context).apply { text = "전송"; setOnClickListener { send() } })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            addView(status); addView(warn); addView(address); addView(toolRow); addView(toolRow2); addView(playitInfo); addView(playitRow); addView(eulaBox); addView(row)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(cmdRow)
        })
    }

    override fun onStart() { super.onStart(); ui.post(tick) }
    override fun onStop() { ui.removeCallbacks(tick); super.onStop() }

    private fun startServer() {
        // The service keeps the process + CPU/Wi-Fi locks alive; it stops itself when the server process ends.
        startForegroundService(Intent(this, dev.remc.app.server.ServerService::class.java))
        mgr.start()?.let { toast(it); stopService(Intent(this, dev.remc.app.server.ServerService::class.java)) }
    }

    private fun send() {
        val c = input.text.toString().trim()
        if (c.isNotEmpty() && !mgr.sendCommand(c)) toast("서버가 실행 중이 아닙니다")
        input.setText("")
    }

    private fun refresh() {
        if (tickCount++ % 5 == 0) updateAddress()
        updatePlayit()
        val s = mgr.state
        status.text = "상태: $s" + (mgr.paperVersion()?.let { " · Paper $it" } ?: "")
        eulaBox.visibility = if (mgr.eulaAccepted()) android.view.View.GONE else android.view.View.VISIBLE
        startBtn.isEnabled = s == State.STOPPED && mgr.eulaAccepted()
        stopBtn.isEnabled = s == State.STARTING || s == State.RUNNING
        val (next, lines) = mgr.console.read(since)
        since = next
        if (lines.isNotEmpty()) {
            val atBottom = scroll.scrollY + scroll.height >= console.height - 40
            console.append(lines.joinToString("\n", postfix = "\n"))
            if (atBottom) scroll.post { scroll.fullScroll(android.view.View.FOCUS_DOWN) }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    private fun updatePlayit() {
        val st = playit.state
        val head = when (st) {
            PlayitState.NOT_LINKED -> "외부 접속(playit.gg): 설정 안 됨\n공유기 설정 없이 다른 네트워크의 친구도 접속할 수 있습니다."
            PlayitState.WAITING_APPROVAL -> "외부 접속: 승인 대기 중…"
            PlayitState.LINKED -> "외부 접속: playit 연결됨 (서버를 시작하면 주소가 나타납니다)"
            PlayitState.STARTING -> "외부 접속: 시작 중…"
            PlayitState.ONLINE -> "외부 접속 주소:"
            PlayitState.ERROR -> "외부 접속: 문제 발생"
        }
        playitInfo.text = listOfNotNull(head, playit.address, playit.message.takeIf { it.isNotEmpty() }).joinToString("\n")
        playitBtn.text = when (st) {
            PlayitState.NOT_LINKED -> "외부 접속 설정"
            PlayitState.WAITING_APPROVAL -> "승인 링크 열기"
            else -> "playit 연결 해제"
        }
        playitCopy.visibility = if (playit.address != null) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun onPlayitButton() {
        when (playit.state) {
            PlayitState.NOT_LINKED -> {
                playit.startLink()
                // give the claim thread a moment to produce the URL, then open it
                ui.postDelayed({ openClaimLink() }, 600)
            }
            PlayitState.WAITING_APPROVAL -> openClaimLink()
            else -> AlertDialog.Builder(this)
                .setMessage("playit 계정 연결을 해제할까요? (playit.gg 계정의 터널은 그대로 남습니다)")
                .setPositiveButton("해제") { _, _ -> playit.unlink() }
                .setNegativeButton("취소", null).show()
        }
    }

    private fun openClaimLink() {
        val url = playit.claimUrl ?: return
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { toast("브라우저를 열 수 없습니다: $url") }
    }

    private fun copyExternal() {
        val a = playit.address ?: return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ReMC", a))
        toast("복사됨: $a")
    }

    private fun addresses(): List<String> {
        val port = Net.serverPort(mgr.serverDir)
        return Net.lanAddresses().map { "$it:$port" }
    }

    private fun updateAddress() {
        val a = addresses()
        address.text = if (a.isEmpty()) "접속 주소: Wi-Fi에 연결되어 있지 않습니다"
        else "접속 주소 (같은 Wi-Fi에서):\n" + a.joinToString("\n")
        address.text = address.text.toString() + "\n" + Tuning.plan(Tuning.totalRamMb(this)).label
        warn.text = if (GuideActivity.batteryOk(this)) "" else "⚠ 배터리 최적화가 켜져 있어 서버가 꺼질 수 있습니다 (눌러서 해결)"
    }

    private fun copyAddress() {
        val a = addresses().firstOrNull() ?: return toast("Wi-Fi에 연결되어 있지 않습니다")
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ReMC", a))
        toast("복사됨: $a")
    }

    /** Opens the system file app on the server folder (provider root). Falls back to a hint if no app handles it. */
    private fun openFiles() {
        val uri = DocumentsContract.buildRootUri(ServerDocumentsProvider.AUTHORITY, ServerDocumentsProvider.ROOT_ID)
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "vnd.android.document/root"))
        } catch (_: Exception) {
            toast("파일 앱을 열고 왼쪽 메뉴의 'ReMC 서버 파일'을 선택하세요")
        }
    }
}
