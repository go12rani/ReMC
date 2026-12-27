package dev.remc.app.web

import android.content.Context
import dev.remc.app.server.Instances
import dev.remc.app.server.ServerManager
import dev.remc.app.server.ServerType
import dev.remc.app.server.Settings
import dev.remc.app.server.State
import dev.remc.app.testing.FakeMc
import dev.remc.app.testing.HostJava
import dev.remc.app.testing.waitUntil
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.Socket

/** The real WebPanel HTTP server on 127.0.0.1:8080, driven over raw sockets (and by a real browser if available). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebPanelTest {
    private lateinit var ctx: Context
    private val port = 25602

    class Resp(val code: Int, val headers: Map<String, String>, val body: String) {
        fun json() = JSONObject(body)
    }

    /** Minimal HTTP/1.1 client so we control every header (HttpURLConnection won't let us forge Host). */
    private fun http(method: String, path: String, body: String? = null, cookie: String? = null, host: String = "127.0.0.1:8080", csrf: Boolean = true): Resp {
        Socket("127.0.0.1", Settings.WEB_PORT).use { s ->
            s.soTimeout = 10_000
            val b = body?.toByteArray() ?: ByteArray(0)
            val req = StringBuilder("$method $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n")
            if (cookie != null) req.append("Cookie: remc=$cookie\r\n")
            if (method == "POST") { req.append("Content-Type: application/json\r\nContent-Length: ${b.size}\r\n"); if (csrf) req.append("X-ReMC: 1\r\n") }
            req.append("\r\n")
            s.getOutputStream().apply { write(req.toString().toByteArray()); write(b); flush() }
            val raw = s.getInputStream().readBytes().toString(Charsets.UTF_8)
            if (raw.isEmpty()) return Resp(-1, emptyMap(), "")
            val head = raw.substringBefore("\r\n\r\n").split("\r\n")
            val headers = head.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            return Resp(head[0].split(' ')[1].toInt(), headers, raw.substringAfter("\r\n\r\n"))
        }
    }

    private fun login(): String {
        val r = http("POST", "/api/login", JSONObject().put("password", Settings.webPassword(ctx)).toString())
        assertEquals(r.body, 200, r.code)
        return Regex("remc=([0-9a-f]{64})").find(r.headers["set-cookie"]!!)!!.groupValues[1]
    }

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ServerManager.resetForTests(); WebPanel.resetForTests()
        ServerManager.runtimeFactory = { HostJava() }
        var i = Instances.create(ctx, "웹 테스트", ServerType.PAPER, "26.3", null)
        FakeMc.jar.copyTo(File(i.dir, "paper.jar"), overwrite = true)
        File(i.dir, "server.properties").writeText("server-port=$port\n")
        i = Instances.markInstalled(i, "41")
        Instances.create(ctx, "두번째 서버", ServerType.FABRIC, "26.3", "0.19.2")
        Instances.setActive(ctx, i)
        Settings.acceptEula(ctx)
        Settings.setWebEnabled(ctx, true)
        WebPanel.get(ctx).sync()
        assertTrue(WebPanel.get(ctx).error ?: "", WebPanel.get(ctx).running)
    }

    @After fun tearDown() {
        val mgr = ServerManager.get(ctx)
        if (mgr.state != State.STOPPED) { mgr.stop(); runCatching { waitUntil(20_000, "stop") { mgr.state == State.STOPPED } } }
        WebPanel.resetForTests(); ServerManager.resetForTests()
    }

    @Test fun staticFilesAndHeaders() {
        val r = http("GET", "/")
        assertEquals(200, r.code)
        assertTrue(r.body.contains("<html"))
        assertTrue(r.headers["content-security-policy"]!!.contains("default-src 'self'"))
        assertEquals("DENY", r.headers["x-frame-options"])
        assertEquals(200, http("GET", "/app.js").code)
        assertEquals(405, http("POST", "/app.js", "{}").code)
        assertEquals(404, http("GET", "/../secret").code)
    }

    @Test fun securityChecks() {
        assertEquals(401, http("GET", "/api/status").code)
        assertEquals(403, http("GET", "/", host = "evil.example:8080").code)            // DNS rebinding
        assertEquals(403, http("POST", "/api/login", "{\"password\":\"x\"}", csrf = false).code)
        assertFalse(http("GET", "/api/session").json().getBoolean("authed"))
        // 5 wrong passwords -> locked out, even for the right one
        repeat(5) { assertEquals(401, http("POST", "/api/login", "{\"password\":\"wrong\"}").code) }
        val locked = http("POST", "/api/login", JSONObject().put("password", Settings.webPassword(ctx)).toString())
        assertEquals(429, locked.code)
        assertTrue(locked.json().getString("error").contains("초 뒤에"))
        // forged / random cookies don't work
        assertEquals(401, http("GET", "/api/status", cookie = "0".repeat(64)).code)
        // oversized body is refused (connection closed without a response)
        Socket("127.0.0.1", Settings.WEB_PORT).use { s ->
            s.getOutputStream().write("POST /api/login HTTP/1.1\r\nHost: 127.0.0.1\r\nX-ReMC: 1\r\nContent-Length: 999999\r\n\r\n".toByteArray())
            assertEquals(-1, s.getInputStream().read())
        }
    }

    @Test fun clientAndHostRules() {
        fun a(s: String) = InetAddress.getByName(s)
        listOf("127.0.0.1", "10.1.2.3", "172.16.0.9", "192.168.0.23", "169.254.1.1", "::1", "fe80::1", "fd12::1").forEach { assertTrue(it, WebPanel.allowedClient(a(it))) }
        listOf("8.8.8.8", "100.64.0.1", "2001:4860::8888", "1.1.1.1").forEach { assertFalse(it, WebPanel.allowedClient(a(it))) }
        listOf("192.168.0.23:8080", "localhost:8080", "LOCALHOST", "[fe80::1]:8080", "10.0.0.2").forEach { assertTrue(it, WebPanel.hostOk(it)) }
        listOf(null, "", "evil.com", "192.168.0.23.nip.io:8080", "phone.local:8080").forEach { assertFalse("$it", WebPanel.hostOk(it)) }
    }

    @Test fun controlTheServer() {
        val c = login()
        assertTrue(http("GET", "/api/session", cookie = c).json().getBoolean("authed"))
        val st = http("GET", "/api/status", cookie = c).json()
        assertEquals("STOPPED", st.getString("state"))
        assertEquals(2, st.getJSONArray("servers").length())
        assertEquals("웹 테스트", st.getJSONObject("server").getString("name"))

        assertEquals(400, http("POST", "/api/start", "{\"server\":\"없는 서버\"}", c).code)
        assertEquals(400, http("POST", "/api/command", "{\"cmd\":\"say hi\"}", c).code)       // not running yet
        assertEquals(200, http("POST", "/api/start", "{\"server\":\"웹 테스트\"}", c).code)
        val mgr = ServerManager.get(ctx)
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        assertEquals(400, http("POST", "/api/start", "{}", c).code)                              // already running

        assertEquals(400, http("POST", "/api/command", JSONObject().put("cmd", "x".repeat(1001)).toString(), c).code)
        assertEquals(200, http("POST", "/api/command", "{\"cmd\":\"say 안녕\"}", c).code)
        waitUntil(5_000, "say echoed") { mgr.console.read(0).second.any { it.contains("[Server] 안녕") } }
        val con = http("GET", "/api/console?since=0", cookie = c).json()
        val lines = (0 until con.getJSONArray("lines").length()).map { con.getJSONArray("lines").getString(it) }
        assertTrue(lines.any { it.startsWith("> say 안녕") && it.contains("웹 제어판") })
        val next = con.getLong("next")
        assertEquals(0, http("GET", "/api/console?since=$next", cookie = c).json().getJSONArray("lines").length())

        assertEquals(200, http("POST", "/api/stop", "{}", c).code)
        waitUntil(20_000, "STOPPED") { mgr.state == State.STOPPED }
        assertEquals(200, http("POST", "/api/logout", "{}", c).code)
        assertEquals(401, http("GET", "/api/status", cookie = c).code)
    }

    @Test fun settingsAndPlayersApi() {
        val c = login()
        val s = http("GET", "/api/settings", cookie = c).json()
        assertEquals("웹 테스트", s.getString("server"))
        assertFalse(s.getBoolean("running"))
        val fields = s.getJSONArray("fields")
        val diff = (0 until fields.length()).map { fields.getJSONObject(it) }.first { it.getString("key") == "difficulty" }
        assertEquals("easy", diff.getString("value"))

        val bad = http("POST", "/api/settings", "{\"values\":{\"difficulty\":\"hard\",\"max-players\":\"0\"}}", c)
        assertEquals(400, bad.code); assertTrue(bad.json().getString("error").contains("최대 인원"))
        assertEquals(400, http("POST", "/api/settings", "{\"values\":{\"rcon.password\":\"x\"}}", c).code)
        val ok = http("POST", "/api/settings", "{\"values\":{\"difficulty\":\"hard\",\"max-players\":9,\"pvp\":false}}", c).json()
        assertEquals(3, ok.getInt("saved")); assertFalse(ok.getBoolean("needsRestart"))
        val dir = Instances.find(ctx, "웹 테스트")!!.dir
        val p = dev.remc.app.server.Props.read(dir)
        assertEquals("hard", p["difficulty"]); assertEquals("9", p["max-players"]); assertEquals("false", p["pvp"])

        assertFalse(http("GET", "/api/players", cookie = c).json().getBoolean("running"))
        assertEquals(400, http("POST", "/api/player", "{\"name\":\"Steve\",\"action\":\"OP\"}", c).code)
        assertEquals(200, http("POST", "/api/start", "{}", c).code)
        val mgr = ServerManager.get(ctx)
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        assertEquals(400, http("POST", "/api/player", "{\"name\":\"스티브\",\"action\":\"OP\"}", c).code)
        assertEquals(400, http("POST", "/api/player", "{\"name\":\"Steve\",\"action\":\"rm -rf\"}", c).code)
        assertEquals("op Steve", http("POST", "/api/player", "{\"name\":\"Steve\",\"action\":\"OP\"}", c).json().getString("command"))
        waitUntil(5_000, "ops.json") { http("GET", "/api/players", cookie = c).json().getJSONArray("ops").toString() == "[\"Steve\"]" }
        // while running, a settings change that needs a restart says so
        assertTrue(http("POST", "/api/settings", "{\"values\":{\"max-players\":12}}", c).json().getBoolean("needsRestart"))
    }

    /** The real page in a real browser against the real server: login, start, command, stop, plus screenshots. */
    @Test fun browserEndToEnd() {
        val node = listOf("/usr/bin/node", "/usr/local/bin/node").map(::File).firstOrNull { it.canExecute() }
        assumeTrue("node not installed", node != null)
        val shots = File(System.getProperty("remc.shots")?.ifEmpty { null } ?: "build/shots").apply { mkdirs() }
        val script = File.createTempFile("remc-e2e", ".js").apply {
            writeBytes(WebPanelTest::class.java.classLoader!!.getResourceAsStream("e2e/web-panel.js")!!.readBytes())
        }
        val p = ProcessBuilder(node!!.path, script.path, "http://127.0.0.1:${Settings.WEB_PORT}/", Settings.webPassword(ctx), shots.absolutePath)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        val code = p.waitFor()
        assumeTrue("playwright not available: $out", !out.contains("Cannot find module 'playwright'"))
        File(shots, "web-e2e.log").writeText(out)
        assertEquals(out, 0, code)
    }

    /** Browsers open spare connections and send nothing; the panel must keep answering. */
    @Test fun idleConnectionsDoNotStallThePanel() {
        val idle = List(20) { Socket("127.0.0.1", Settings.WEB_PORT) }
        try {
            val t0 = System.currentTimeMillis()
            assertEquals(200, http("GET", "/").code)
            assertTrue("${System.currentTimeMillis() - t0}ms", System.currentTimeMillis() - t0 < 3000)
        } finally { idle.forEach { it.close() } }
    }

    @Test fun malformedRequestsGetAnswers() {
        val c = login()
        assertEquals(400, http("GET", "/api/settings?server=%zz", cookie = c).code)
        assertEquals(400, http("GET", "/api/settings?server=..", cookie = c).code)
        assertEquals(400, http("POST", "/api/settings", "{\"server\":\"지워진 서버\",\"values\":{\"pvp\":false}}", c).code)   // must not land in another server
        assertEquals(400, http("POST", "/api/settings", "not json", c).code)
        assertEquals(400, http("POST", "/api/command", JSONObject().put("cmd", "say a\rstop").toString(), c).code)
        assertEquals(200, http("GET", "/api/console?since=99999999", cookie = c).code)
        assertEquals(404, http("GET", "/api/nope", cookie = c).code)
    }
}
