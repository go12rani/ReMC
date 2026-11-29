package dev.remc.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.remc.app.jre.JavaProbe
import dev.remc.app.jre.JreManager
import java.io.File
import kotlin.concurrent.thread

/** Step-2 PoC screen: one button that runs `java -version` and shows a copyable report. */
class MainActivity : Activity() {

    private lateinit var logView: TextView
    private lateinit var runButton: Button
    private var report = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        runButton = Button(this).apply {
            text = "Java 테스트 (java -version)"
            setOnClickListener { runProbe() }
        }
        val copy = Button(this).apply { text = "리포트 복사"; setOnClickListener { copyReport() } }
        val share = Button(this).apply { text = "공유"; setOnClickListener { shareReport() } }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            text = "버튼을 눌러 번들된 JRE가 이 폰에서 실행되는지 확인하세요."
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(runButton, LinearLayout.LayoutParams(0, -2, 2f))
            addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            addView(share, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
            addView(TextView(this@MainActivity).apply { text = "remc — JRE PoC"; textSize = 20f })
            addView(buttons)
            addView(Button(this@MainActivity).apply {
                text = "서버 대시보드 열기"
                setOnClickListener { openDashboard() }
            })
            addView(ScrollView(this@MainActivity).apply { addView(logView) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
    }

    private fun openDashboard() {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        startForegroundService(Intent(this, dev.remc.app.server.ServerService::class.java))
        startActivity(Intent(this, DashboardActivity::class.java))
    }

    private fun runProbe() {
        runButton.isEnabled = false
        thread(name = "jre-probe") {
            val jre = JreManager(this)
            val text = try {
                JavaProbe(this, jre).run { partial -> runOnUiThread { logView.text = partial } }
            } catch (e: Throwable) {
                "PoC crashed: $e\n${e.stackTraceToString()}"
            }
            report = text
            runCatching { File(filesDir, "poc-report.txt").writeText(text) }
            runOnUiThread { logView.text = text; runButton.isEnabled = true }
        }
    }

    private fun copyReport() {
        val text = report.ifEmpty { logView.text.toString() }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("remc report", text))
        Toast.makeText(this, "복사됨", Toast.LENGTH_SHORT).show()
    }

    private fun shareReport() {
        val text = report.ifEmpty { logView.text.toString() }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
        }, "리포트 공유"))
    }
}
