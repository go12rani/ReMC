package dev.remc.app

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.remc.app.server.ServerManager
import dev.remc.app.server.State

/** Plain native control screen: start/stop, EULA consent, live console, command input. Polls ServerManager once a second. */
class DashboardActivity : Activity() {
    private lateinit var mgr: ServerManager
    private lateinit var status: TextView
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
        val pad = (12 * resources.displayMetrics.density).toInt()

        status = TextView(this).apply { textSize = 16f }
        eulaBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply { text = "서버를 시작하려면 Minecraft EULA(https://aka.ms/MinecraftEULA)에 동의해야 합니다." })
            addView(Button(context).apply {
                text = "EULA에 동의합니다"
                setOnClickListener { mgr.acceptEula(); refresh() }
            })
        }
        startBtn = Button(this).apply { text = "시작"; setOnClickListener { mgr.start()?.let { toast(it) } } }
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
            addView(status); addView(eulaBox); addView(row)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(cmdRow)
        })
    }

    override fun onStart() { super.onStart(); ui.post(tick) }
    override fun onStop() { ui.removeCallbacks(tick); super.onStop() }

    private fun send() {
        val c = input.text.toString().trim()
        if (c.isNotEmpty() && !mgr.sendCommand(c)) toast("서버가 실행 중이 아닙니다")
        input.setText("")
    }

    private fun refresh() {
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
}
