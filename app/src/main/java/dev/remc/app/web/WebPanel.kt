package dev.remc.app.web

import android.content.Context
import dev.remc.app.server.GameSettings
import dev.remc.app.server.Instances
import dev.remc.app.server.ServerManager
import dev.remc.app.server.Settings
import dev.remc.app.server.Snapshot
import dev.remc.app.server.State
import dev.remc.app.server.Tuning
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * LAN-only remote control panel: a tiny dependency-free HTTP/1.1 server on port 8080 serving assets/web and a JSON API
 * over ServerManager. Security model (LAN, plain HTTP):
 *  - only clients from private / link-local / loopback addresses; Host must be an IP literal or localhost (DNS rebinding)
 *  - password login (generated, shown on the phone) -> random session token in an HttpOnly SameSite=Strict cookie
 *  - 5 wrong passwords from one address -> 60 s lockout
 *  - state-changing requests must be POST with the custom header X-ReMC: 1 (blocks cross-site form/fetch CSRF)
 */
class WebPanel private constructor(private val ctx: Context) {
    @Volatile private var server: ServerSocket? = null
    @Volatile var error: String? = null; private set
    private val sessions = ConcurrentHashMap<String, Long>()          // token -> expiry
    private val fails = ConcurrentHashMap<String, Pair<Int, Long>>()  // ip -> (count, lockedUntil)
    private val pool = ThreadPoolExecutor(0, 32, 30, TimeUnit.SECONDS, SynchronousQueue())
        // browsers keep idle "preconnect" sockets open; with a few threads those alone would stall the panel
    private val rnd = SecureRandom()

    val running get() = server != null

    /** Starts or stops according to the setting. */
    @Synchronized fun sync() { if (Settings.webEnabled(ctx)) start() else stop() }

    @Synchronized private fun start() {
        if (server != null) return
        try {
            val s = ServerSocket(); s.reuseAddress = true
            s.bind(InetSocketAddress(Settings.WEB_PORT))
            server = s; error = null
            thread(name = "remc-web", isDaemon = true) { acceptLoop(s) }
        } catch (e: Exception) {
            error = "포트 ${Settings.WEB_PORT} 을 열 수 없습니다: ${e.message}"
        }
    }

    @Synchronized fun stop() {
        runCatching { server?.close() }
        server = null; sessions.clear()
    }

    /** After a password change every browser has to log in again. */
    fun logoutAll() = sessions.clear()

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (_: Exception) { break }
            try { pool.execute { runCatching { handle(c) }; runCatching { c.close() } } }
            catch (_: RejectedExecutionException) { runCatching { c.close() } }
        }
    }

    private class Req(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String) {
        fun cookie(name: String) = headers["cookie"]?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
        fun json() = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
    }

    private fun readLine(ins: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = ins.read()
            if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
            if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
            b.write(c)
            if (b.size() > 8192) error("line too long")
        }
    }

    private fun parse(ins: InputStream): Req? {
        val first = readLine(ins) ?: return null
        val parts = first.split(' ')
        if (parts.size < 3) return null
        val headers = HashMap<String, String>()
        repeat(100) {
            val l = readLine(ins) ?: return null
            if (l.isEmpty()) {
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                if (len > 65536) return null
                val body = ByteArray(len); var off = 0
                while (off < len) { val n = ins.read(body, off, len - off); if (n < 0) break; off += n }
                val target = parts[1]
                val query = target.substringAfter('?', "").split('&').filter { it.contains('=') }
                    .associate { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                return Req(parts[0], target.substringBefore('?'), query, headers, String(body, 0, off, Charsets.UTF_8))
            }
            headers[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim()
        }
        return null
    }

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, extra: Map<String, String> = emptyMap()) {
        val reason = mapOf(200 to "OK", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed", 429 to "Too Many Requests")[code] ?: "Error"
        val h = StringBuilder("HTTP/1.1 $code $reason\r\n")
        val headers = linkedMapOf(
            "Content-Type" to type, "Content-Length" to body.size.toString(), "Connection" to "close",
            "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff", "X-Frame-Options" to "DENY",
            "Referrer-Policy" to "no-referrer",
            "Content-Security-Policy" to "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'",
        ) + extra
        headers.forEach { (k, v) -> h.append(k).append(": ").append(v).append("\r\n") }
        h.append("\r\n")
        out.write(h.toString().toByteArray()); out.write(body); out.flush()
    }

    private fun json(out: OutputStream, code: Int, o: Any, extra: Map<String, String> = emptyMap()) =
        send(out, code, "application/json; charset=utf-8", o.toString().toByteArray(), extra)

    private fun err(out: OutputStream, code: Int, msg: String) = json(out, code, JSONObject().put("error", msg))

    private val assets = mapOf("/" to "index.html", "/index.html" to "index.html", "/app.js" to "app.js", "/app.css" to "app.css")
    private val types = mapOf("html" to "text/html; charset=utf-8", "js" to "text/javascript; charset=utf-8", "css" to "text/css; charset=utf-8")

    private fun handle(sock: Socket) {
        sock.soTimeout = 15000
        val ip = sock.inetAddress
        if (!allowedClient(ip)) return
        val ins = BufferedInputStream(sock.getInputStream())
        val out = sock.getOutputStream()
        val r = try { parse(ins) ?: return } catch (e: IllegalArgumentException) { return err(out, 400, "잘못된 요청") }   // e.g. ?a=%zz
        if (!hostOk(r.headers["host"])) return err(out, 403, "IP 주소로 접속하세요")

        assets[r.path]?.let { name ->
            if (r.method != "GET") return err(out, 405, "GET only")
            return send(out, 200, types.getValue(name.substringAfterLast('.')), ctx.assets.open("web/$name").use { it.readBytes() })
        }
        if (!r.path.startsWith("/api/")) return err(out, 404, "없는 주소")
        if (r.method == "POST" && r.headers["x-remc"] != "1") return err(out, 403, "잘못된 요청")

        val token = r.cookie("remc")
        val authed = token != null && (sessions[token] ?: 0) > System.currentTimeMillis()
        when (r.path) {
            "/api/session" -> return json(out, 200, JSONObject().put("authed", authed))
            "/api/login" -> return login(out, r, ip.hostAddress ?: "?")
            "/api/logout" -> { token?.let { sessions.remove(it) }; return json(out, 200, JSONObject().put("ok", true), mapOf("Set-Cookie" to "remc=; Max-Age=0; Path=/; HttpOnly; SameSite=Strict")) }
        }
        if (!authed) return err(out, 401, "로그인이 필요합니다")

        val mgr = ServerManager.get(ctx)
        when ("${r.method} ${r.path}") {
            "GET /api/status" -> json(out, 200, Snapshot.take(ctx).toJson(ctx))
            "GET /api/console" -> {
                val (next, lines) = mgr.console.read(r.query["since"]?.toLongOrNull() ?: 0)
                json(out, 200, JSONObject().put("next", next).put("lines", JSONArray(lines.takeLast(500))))
            }
            "POST /api/command" -> {
                val c = r.json().optString("cmd").trim()
                if (c.isEmpty() || c.length > 1000 || c.any { it == '\n' || it == '\r' }) return err(out, 400, "명령이 비어 있거나 너무 깁니다")
                mgr.log("> $c   (웹 제어판)")
                if (!mgr.sendCommand(c)) return err(out, 400, "서버가 실행 중이 아닙니다")
                json(out, 200, JSONObject().put("ok", true))
            }
            "POST /api/start" -> {
                val name = r.json().optString("server").ifEmpty { null }
                val inst = if (name != null) Instances.find(ctx, name) ?: return err(out, 400, "그런 서버가 없습니다") else Instances.active(ctx)
                if (mgr.state == State.STOPPED && inst != null) Instances.setActive(ctx, inst)
                val e = mgr.start(inst)
                if (e != null) err(out, 400, e) else json(out, 200, JSONObject().put("ok", true))
            }
            "GET /api/settings" -> {
                val inst = target(r.query["server"]) ?: return err(out, 400, "서버가 없습니다")
                json(out, 200, GameSettings.toJson(inst.dir, tuned()).put("server", inst.name).put("running", runs(inst)))
            }
            "POST /api/settings" -> {
                val b = r.json()
                val inst = target(b.optString("server").ifEmpty { null }) ?: return err(out, 400, "서버가 없습니다")
                val v = b.optJSONObject("values") ?: return err(out, 400, "values 가 없습니다")
                val values = v.keys().asSequence().associateWith { v.get(it).toString() }
                if (values.keys.any { GameSettings.field(it) == null }) return err(out, 400, "알 수 없는 설정이 있습니다")
                GameSettings.invalid(inst.dir, values, tuned())?.let { (k, msg) -> return json(out, 400, JSONObject().put("error", msg).put("key", k)) }
                val res = try { GameSettings.save(inst.dir, values, runs(inst), tuned()) { mgr.sendCommand(it) } }
                    catch (e: Exception) { return err(out, 400, e.message ?: "저장 실패") }
                if (res.saved > 0) mgr.log("[remc] 웹 제어판에서 게임 설정 ${res.saved}개를 바꿨습니다")
                json(out, 200, JSONObject().put("ok", true).put("saved", res.saved).put("live", JSONArray(res.appliedLive)).put("needsRestart", res.needsRestart))
            }
            "GET /api/players" -> {
                val inst = target(null) ?: return err(out, 400, "서버가 없습니다")
                val on = runs(inst) && mgr.state == State.RUNNING
                json(out, 200, JSONObject().put("running", on)
                    .put("online", JSONArray(if (on) mgr.metrics.status?.names.orEmpty() else emptyList<String>()))
                    .put("ops", JSONArray(GameSettings.names(inst.dir, "ops.json")))
                    .put("whitelist", JSONArray(GameSettings.names(inst.dir, "whitelist.json")))
                    .put("banned", JSONArray(GameSettings.names(inst.dir, "banned-players.json")))
                    .put("actions", JSONArray(GameSettings.PlayerAction.entries.map { JSONArray().put(it.name).put(it.label) })))
            }
            "POST /api/player" -> {
                val b = r.json()
                val name = b.optString("name").trim()
                val action = GameSettings.PlayerAction.entries.firstOrNull { it.name == b.optString("action") } ?: return err(out, 400, "할 일을 고르세요")
                if (!GameSettings.NAME.matches(name)) return err(out, 400, "마인크래프트 이름은 영문·숫자·_ 16자까지입니다")
                val cmd = action.cmd.format(name)
                mgr.log("> $cmd   (웹 제어판)")
                if (!mgr.sendCommand(cmd)) return err(out, 400, "서버가 실행 중이 아닙니다")
                json(out, 200, JSONObject().put("ok", true).put("command", cmd))
            }
            "POST /api/stop" -> { mgr.stop(); json(out, 200, JSONObject().put("ok", true)) }
            "POST /api/restart" -> { val e = mgr.restart(); if (e != null) err(out, 400, e) else json(out, 200, JSONObject().put("ok", true)) }
            else -> err(out, 404, "없는 API")
        }
    }

    /** The named server (null if it is gone — never silently another one); without a name the running or selected one. */
    private fun target(name: String?) = if (name != null) Instances.find(ctx, name) else ServerManager.get(ctx).current ?: Instances.active(ctx)
    private fun runs(i: dev.remc.app.server.Instance) = ServerManager.get(ctx).let { it.state != State.STOPPED && it.current?.dir == i.dir }
    private fun tuned() = Tuning.plan(Tuning.totalRamMb(ctx)).properties

    private fun login(out: OutputStream, r: Req, ip: String) {
        if (r.method != "POST") return err(out, 405, "POST only")
        val now = System.currentTimeMillis()
        val f = fails[ip]
        if (f != null && f.second > now) return err(out, 429, "비밀번호를 여러 번 틀렸습니다. ${(f.second - now) / 1000 + 1}초 뒤에 다시 시도하세요")
        val given = r.json().optString("password").trim().toByteArray()
        if (!MessageDigest.isEqual(given, Settings.webPassword(ctx).toByteArray())) {
            val n = (f?.first ?: 0) + 1
            fails[ip] = if (n >= 5) 0 to now + 60_000 else n to 0L
            return err(out, 401, "비밀번호가 틀렸습니다")
        }
        fails.remove(ip)
        val t = ByteArray(32).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        sessions.entries.removeIf { it.value < now }
        sessions[t] = now + SESSION_MS
        json(out, 200, JSONObject().put("ok", true), mapOf("Set-Cookie" to "remc=$t; Max-Age=${SESSION_MS / 1000}; Path=/; HttpOnly; SameSite=Strict"))
    }

    companion object {
        private const val SESSION_MS = 7L * 24 * 3600 * 1000

        /** Loopback, RFC1918/link-local IPv4, link-local/ULA IPv6 (fc00::/7). Everything else is dropped silently. */
        internal fun allowedClient(a: InetAddress): Boolean =
            a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
                (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)

        /** Host header must be an IP literal or localhost: a DNS name could be an attacker's domain rebound to the phone. */
        internal fun hostOk(host: String?): Boolean {
            val h = host?.trim()?.lowercase() ?: return false
            val name = if (h.startsWith("[")) h.substringAfter('[').substringBefore(']') else h.substringBefore(':')
            return name == "localhost" || Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(name) || (h.startsWith("[") && name.contains(':'))
        }
        @Volatile private var inst: WebPanel? = null
        fun get(ctx: Context): WebPanel = inst ?: synchronized(this) { inst ?: WebPanel(ctx.applicationContext).also { inst = it } }

        /** Tests only (each Robolectric test has a fresh Application). */
        internal fun resetForTests() { inst?.stop(); inst = null }
    }
}
