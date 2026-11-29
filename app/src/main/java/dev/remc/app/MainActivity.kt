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
            text = "JVM 테스트"
            setOnClickListener { runProbe() }
        }
        val copy = Button(this).apply { text = "리포트 복사"; setOnClickListener { copyReport() } }
        val share = Button(this).apply { text = "공유"; setOnClickListener { shareReport() } }
        val docTest = Button(this).apply { text = "파일 공유 테스트"; setOnClickListener { runProviderTest() } }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            text = "버튼을 눌러 번들된 JVM이 이 폰에서 부팅되는지 확인하세요."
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
            addView(TextView(this@MainActivity).apply { text = "ReMC — JVM PoC"; textSize = 20f })
            addView(buttons)
            addView(docTest)
            addView(ScrollView(this@MainActivity).apply { addView(logView) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
    }

    /** Same queries the Files app makes against ServerDocumentsProvider; same-uid callers skip MANAGE_DOCUMENTS. */
    private fun runProviderTest() {
        thread(name = "provider-test") {
            val auth = dev.remc.app.server.ServerDocumentsProvider.AUTHORITY
            val sb = StringBuilder("== ReMC 파일 공유 테스트 ==\n")
            fun dump(label: String, uri: android.net.Uri): String? {
                sb.append("-- $label\n   $uri\n")
                var firstDocId: String? = null
                try {
                    contentResolver.query(uri, null, null, null, null).use { c ->
                        if (c == null) { sb.append("   cursor = null\n"); return null }
                        sb.append("   rows=${c.count} cols=${c.columnNames.joinToString()}\n")
                        while (c.moveToNext()) {
                            val row = (0 until c.columnCount).joinToString(" | ") { "${c.getColumnName(it)}=${runCatching { c.getString(it) }.getOrNull()}" }
                            sb.append("   $row\n")
                            val i = c.getColumnIndex(android.provider.DocumentsContract.Root.COLUMN_DOCUMENT_ID)
                            if (firstDocId == null && i >= 0) firstDocId = c.getString(i)
                        }
                    }
                } catch (e: Exception) { sb.append("   EXCEPTION: $e\n") }
                return firstDocId
            }
            val rootDoc = dump("roots", android.provider.DocumentsContract.buildRootsUri(auth)) ?: "root"
            dump("root document '$rootDoc'", android.provider.DocumentsContract.buildDocumentUri(auth, rootDoc))
            dump("children of '$rootDoc'", android.provider.DocumentsContract.buildChildDocumentsUri(auth, rootDoc))
            sb.append("-- provider error log\n")
            sb.append(File(filesDir, dev.remc.app.server.ServerDocumentsProvider.ERROR_LOG).takeIf { it.exists() }?.readText()?.takeLast(3000) ?: "   (none)\n")
            report = sb.toString()
            runOnUiThread { logView.text = report }
        }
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
