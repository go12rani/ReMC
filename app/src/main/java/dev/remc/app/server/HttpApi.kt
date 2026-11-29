package dev.remc.app.server

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject

/** Local dashboard + JSON API on :8080 (bound to all interfaces so a PC on the same Wi-Fi can open it). */
class HttpApi(private val ctx: Context, private val mgr: ServerManager) : NanoHTTPD(8080) {

    override fun serve(s: IHTTPSession): Response {
        val uri = s.uri
        return try {
            when {
                uri == "/api/status" -> json(JSONObject()
                    .put("state", mgr.state.name).put("eula", mgr.eulaAccepted()).put("paper", mgr.paperVersion() ?: JSONObject.NULL))
                uri == "/api/start" && s.method == Method.POST -> json(JSONObject().put("error", mgr.start() ?: JSONObject.NULL))
                uri == "/api/stop" && s.method == Method.POST -> { mgr.stop(); json(JSONObject().put("ok", true)) }
                uri == "/api/eula" && s.method == Method.POST -> { mgr.acceptEula(); json(JSONObject().put("ok", true)) }
                uri == "/api/command" && s.method == Method.POST -> {
                    val body = HashMap<String, String>().also { s.parseBody(it) }["postData"].orEmpty().trim()
                    json(JSONObject().put("ok", body.isNotEmpty() && mgr.sendCommand(body)))
                }
                uri == "/api/console" -> {
                    val since = s.parms["since"]?.toLongOrNull() ?: 0L
                    val (next, lines) = mgr.console.read(since)
                    json(JSONObject().put("next", next).put("lines", JSONArray(lines)))
                }
                else -> asset(if (uri == "/") "index.html" else uri.trimStart('/'))
            }
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", e.toString())
        }
    }

    private fun json(o: JSONObject) = newFixedLengthResponse(Response.Status.OK, "application/json", o.toString())

    private fun asset(path: String): Response = try {
        val clean = path.replace("..", "")
        val mime = when (clean.substringAfterLast('.', "")) {
            "html" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"; "svg" -> "image/svg+xml"; else -> "application/octet-stream"
        }
        newChunkedResponse(Response.Status.OK, mime, ctx.assets.open("web/$clean"))
    } catch (_: Exception) {
        newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found")
    }
}
