package dev.remc.app.playit

import android.content.Context
import dev.remc.app.server.ServerManager
import dev.remc.app.testing.HostJava
import dev.remc.app.testing.waitUntil
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** PlayitManager against a fake api.playit.gg and a shell script standing in for libplayitd.so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayitManagerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var ctx: Context
    private lateinit var api: ServerSocket
    private lateinit var starts: File
    private val requests = CopyOnWriteArrayList<String>()
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private var oldHandler: Thread.UncaughtExceptionHandler? = null
    @Volatile private var tunnels = JSONArray()
    /** Next N API calls are dropped without an answer. */
    @Volatile private var drop = 0

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ServerManager.resetForTests(); PlayitManager.resetForTests()
        ServerManager.runtimeFactory = { HostJava() }
        oldHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }   // on a phone each of these kills the app
        starts = File(tmp.root, "starts.txt")
        val native = tmp.newFolder("native")
        File(native, "libplayitd.so").apply {
            writeText("#!/bin/sh\necho \$\$ >> '${starts.path}'\necho \"started with \$1\"\nwhile :; do echo tick; sleep 0.05; done\n"); setExecutable(true)
        }
        ctx.applicationInfo.nativeLibraryDir = native.path
        api = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        PlayitApi.base = "http://127.0.0.1:${api.localPort}"
        PlayitManager.RESPAWN_MS = 300
        thread(isDaemon = true) { while (!api.isClosed) { val s = runCatching { api.accept() }.getOrNull() ?: break; s.use { runCatching { answer(it) } } } }
    }

    @After fun tearDown() {
        PlayitManager.resetForTests(); ServerManager.resetForTests()
        api.close()
        PlayitApi.base = "https://api.playit.gg"; PlayitManager.RESPAWN_MS = 5000
        Thread.setDefaultUncaughtExceptionHandler(oldHandler)
        assertEquals(emptyList<Throwable>(), crashes.toList())
    }

    private fun answer(s: java.net.Socket) {
        val ins = s.getInputStream().bufferedReader()
        val path = ins.readLine().split(' ')[1]
        var len = 0
        while (true) { val l = ins.readLine(); if (l.isEmpty()) break; if (l.startsWith("Content-Length:", true)) len = l.substringAfter(':').trim().toInt() }
        val body = CharArray(len).also { var o = 0; while (o < len) o += ins.read(it, o, len - o) }
        if (drop > 0) { drop--; return }
        requests += "$path ${String(body)}"
        val data: Any = when (path) {
            "/claim/setup" -> "UserAccepted"
            "/claim/exchange" -> JSONObject().put("secret_key", "s3cr3t")
            "/tunnels/create" -> { tunnels = JSONArray().put(tunnel(25565, "fresh.joinmc.link")); JSONObject().put("id", "t") }
            else -> JSONObject().put("agent_id", "a1").put("tunnels", tunnels)
        }
        val b = JSONObject().put("status", "success").put("data", data).toString().toByteArray()
        s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
    }

    private fun tunnel(port: Int, domain: String, public: Int = 25565) = JSONObject().put("tunnel_type", "minecraft-java").put("local_port", port)
        .put("assigned_domain", domain).put("custom_domain", JSONObject.NULL).put("disabled", JSONObject.NULL).put("port", JSONObject().put("from", public))

    private fun link() { File(ctx.filesDir, "playit").mkdirs(); File(ctx.filesDir, "playit/secret").writeText("s3cr3t\n") }
    private fun pids() = if (starts.exists()) starts.readLines().map { it.toLong() } else emptyList()
    // (android.jar has no ProcessHandle)
    private fun kill(sig: String, pid: Long) = ProcessBuilder("kill", sig, "$pid").redirectErrorStream(true).start().waitFor() == 0
    private fun alive(pid: Long) = kill("-0", pid)

    @Test fun linksEvenIfTheNetworkBlinks() {
        drop = 1
        val m = PlayitManager.get(ctx)
        m.startLink()
        assertEquals(PlayitState.WAITING_APPROVAL, m.state)
        waitUntil(15_000, "linked (${m.message})") { m.state == PlayitState.LINKED }
        assertTrue(m.isLinked()); assertNull(m.claimUrl)
        m.unlink()
        assertFalse(m.isLinked()); assertEquals(PlayitState.NOT_LINKED, m.state)
    }

    @Test fun showsAddressAndHidesTheSecret() {
        link(); tunnels.put(tunnel(19132, "other.example")).put(tunnel(25570, "abc.joinmc.link", 4321))
        val m = PlayitManager.get(ctx)
        m.startDaemon(25570)
        waitUntil(10_000, "address") { m.state == PlayitState.ONLINE }
        assertEquals("abc.joinmc.link:4321", m.address)
        waitUntil(5_000, "agent log") { ServerManager.get(ctx).console.read(0).second.any { it.contains("started with --secret=***") } }
        m.stopDaemon()
        assertEquals(PlayitState.LINKED, m.state); assertNull(m.address)
        waitUntil(5_000, "agent gone") { pids().none(::alive) }
    }

    @Test fun createsTheTunnelOnce() {
        link()
        val m = PlayitManager.get(ctx)
        m.startDaemon(25565)
        waitUntil(15_000, "address") { m.address == "fresh.joinmc.link" }
        assertEquals(1, requests.count { it.startsWith("/tunnels/create") && it.contains("\"local_port\":25565") })
    }

    /** What a server restart does. The old agent's thread must not forget or hide the new agent. */
    @Test fun restartKeepsExactlyOneAgent() {
        link(); tunnels.put(tunnel(25565, "abc.joinmc.link"))
        val m = PlayitManager.get(ctx)
        m.startDaemon(25565)
        waitUntil(10_000, "online") { m.state == PlayitState.ONLINE }
        m.stopDaemon(); m.startDaemon(25565)
        waitUntil(10_000, "online again") { m.state == PlayitState.ONLINE && pids().size == 2 && !alive(pids()[0]) }
        Thread.sleep(1500)   // the old thread has finished by now
        assertEquals(PlayitState.ONLINE, m.state); assertEquals("abc.joinmc.link", m.address)
        assertTrue(alive(pids()[1])); assertEquals(2, pids().size)
        m.stopDaemon()
        waitUntil(5_000, "no orphan agent") { pids().none(::alive) }
    }

    @Test fun deadAgentComesBack() {
        link(); tunnels.put(tunnel(25565, "abc.joinmc.link"))
        val m = PlayitManager.get(ctx)
        m.startDaemon(25565)
        waitUntil(10_000, "online") { m.state == PlayitState.ONLINE }
        kill("-9", pids()[0])
        waitUntil(10_000, "second agent") { pids().size == 2 && m.state == PlayitState.ONLINE }
    }
}
