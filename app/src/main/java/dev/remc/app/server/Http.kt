package dev.remc.app.server

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Minimal HTTP helpers (HttpURLConnection, no dependencies). */
object Http {
    const val UA = "ReMC/0.2 (https://github.com/go12rani/ReMC)"

    private fun open(url: String, readTimeout: Int): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", UA)
        c.connectTimeout = 15000; c.readTimeout = readTimeout
        c.instanceFollowRedirects = true
        if (c.responseCode !in 200..299) {
            val code = c.responseCode
            c.disconnect()
            throw java.io.IOException("HTTP $code: $url")
        }
        return c
    }

    fun text(url: String): String = open(url, 30000).let { c -> c.inputStream.bufferedReader().use { it.readText() }.also { c.disconnect() } }

    /**
     * Downloads [url] to [dest] (via a .part file). If [algo]/[hash] are given ("SHA-256", "SHA-1", "MD5") the file is
     * verified and deleted on mismatch. [progress] gets a line roughly every 10%.
     * [cancelled] is polled while reading; a failed or cancelled download leaves [dest] as it was.
     */
    fun download(url: String, dest: File, algo: String?, hash: String?, cancelled: () -> Boolean = { false }, progress: (String) -> Unit) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        val c = open(url, 60000)
        val total = c.contentLengthLong
        val md = algo?.let { MessageDigest.getInstance(it) }
        var done = 0L; var nextReport = 0.1
        try {
            c.inputStream.use { ins -> tmp.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled()) error("취소됨")
                    val n = ins.read(buf); if (n < 0) break
                    o.write(buf, 0, n); md?.update(buf, 0, n); done += n
                    if (total > 0 && done.toDouble() / total >= nextReport) {
                        progress("  ${(done * 100 / total)}% (${done / 1048576}/${total / 1048576}MB)")
                        nextReport += 0.1
                    }
                }
            } }
            // Fabric's launcher has no published hash, so at least make sure nothing is missing
            if (total > 0 && done != total) error("다운로드가 중간에 끊겼습니다 ($done/$total 바이트)")
        } catch (e: Throwable) { tmp.delete(); throw e } finally { c.disconnect() }
        if (md != null && hash != null) {
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (!got.equals(hash.trim(), ignoreCase = true)) { tmp.delete(); error("$algo 불일치 (받은 값 $got)") }
        }
        if (!tmp.renameTo(dest)) error("파일 이동 실패: $dest")
    }
}
