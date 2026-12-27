package dev.remc.app.playit

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal client for the playit.gg agent API (wire format read from playit-agent v2.0.2 sources):
 * POST JSON to https://api.playit.gg<path>, optional header `Authorization: Agent-Key <secret>`,
 * reply is {"status":"success"|"fail"|"error","data":...}.
 */
object PlayitApi {
    /** Changed only by tests. */
    @Volatile internal var base = "https://api.playit.gg"

    class Result(val status: String, val data: Any?) {
        val ok get() = status == "success"
        fun obj(): JSONObject = data as JSONObject
        /** For status=="fail" the data is a short error name, e.g. "NotAccepted". */
        val failName get() = (data as? String) ?: data.toString()
    }

    fun call(path: String, body: JSONObject, secret: String? = null): Result {
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            if (secret != null) c.setRequestProperty("Authorization", "Agent-Key ${secret.trim()}")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val stream = if (c.responseCode in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)
            val text = stream.bufferedReader().use { it.readText() }
            val j = JSONObject(text)
            return Result(j.optString("status"), j.opt("data"))
        } finally {
            c.disconnect()
        }
    }
}
