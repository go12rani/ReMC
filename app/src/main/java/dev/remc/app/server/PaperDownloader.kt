package dev.remc.app.server

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads the latest stable Paper build via the PaperMC "Fill" v3 API.
 * NOTE: endpoint shapes are written from the public docs and NOT yet verified against the live API
 * (api host is blocked in the dev sandbox) — first on-device run is the test. See CLAUDE.md.
 */
object PaperDownloader {
    private const val API = "https://fill.papermc.io/v3/projects/paper"
    private const val UA = "ReMC/0.1 (https://github.com/go12rani/ReMC)"

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", UA); c.connectTimeout = 15000; c.readTimeout = 30000
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    /** Returns (version, build, downloadUrl, sha256) of the newest version that has a STABLE build. */
    fun latest(): Quad {
        val versions = JSONObject(get(API)).getJSONObject("versions")
        // versions: { "1.21": ["1.21.4", ...], ... } newest group first
        val flat = buildList { versions.keys().forEach { k -> val a = versions.getJSONArray(k); for (i in 0 until a.length()) add(a.getString(i)) } }
        for (v in flat) {
            val builds = org.json.JSONArray(get("$API/versions/$v/builds"))
            for (i in 0 until builds.length()) {
                val b = builds.getJSONObject(i)
                if (b.optString("channel") != "STABLE") continue
                val d = b.getJSONObject("downloads").getJSONObject("server:default")
                return Quad(v, b.getInt("id"), d.getString("url"), d.getJSONObject("checksums").getString("sha256"))
            }
        }
        error("no stable Paper build found")
    }

    fun download(dest: File, onProgress: (String) -> Unit) {
        onProgress("Paper 최신 버전 조회 중…")
        val q = latest()
        onProgress("Paper ${q.version} build ${q.build} 다운로드 중…")
        val tmp = File(dest.parentFile, dest.name + ".part")
        val c = URL(q.url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", UA); c.connectTimeout = 15000; c.readTimeout = 60000
        val md = java.security.MessageDigest.getInstance("SHA-256")
        c.inputStream.use { ins -> tmp.outputStream().use { o ->
            val buf = ByteArray(64 * 1024); var n: Int
            while (ins.read(buf).also { n = it } > 0) { o.write(buf, 0, n); md.update(buf, 0, n) }
        } }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(q.sha256, true)) { tmp.delete(); error("SHA-256 mismatch ($got)") }
        if (!tmp.renameTo(dest)) error("rename failed")
        File(dest.parentFile, "paper.version").writeText("${q.version}-${q.build}")
        onProgress("Paper ${q.version} (build ${q.build}) 준비 완료")
    }

    data class Quad(val version: String, val build: Int, val url: String, val sha256: String)
}
