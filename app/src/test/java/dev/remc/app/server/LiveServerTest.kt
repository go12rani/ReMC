package dev.remc.app.server

import android.content.Context
import dev.remc.app.testing.HostJava
import dev.remc.app.testing.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.io.File
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * A real Paper server (downloaded through the app's own Distros/Installer path, run by the host `java`) driven by the
 * real ServerManager: start, Server List Ping, `tps` parsing, live game settings, RCON, backup while running, restart
 * with pending settings, stop. The host has Java 21, so the version is one that still runs on 21 (override with
 * -Dremc.live.paper=…). Skipped unless -Premc.live=true. Console: build/test-console/live-realPaper.txt
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveServerTest {
    private lateinit var ctx: Context
    private lateinit var mgr: ServerManager
    private val port = 25611

    @Before fun setUp() {
        assumeTrue("set -Premc.live=true", System.getProperty("remc.live") == "true")
        ctx = RuntimeEnvironment.getApplication()
        ServerManager.resetForTests()
        ServerManager.runtimeFactory = { HostJava() }
        mgr = ServerManager.get(ctx)
    }

    @After fun tearDown() {
        if (!::mgr.isInitialized) return
        File("build/test-console").apply { mkdirs() }.resolve("live-realPaper.txt").writeText(console())
        if (mgr.state != State.STOPPED) { mgr.stop(); runCatching { waitUntil(60_000, "stop") { mgr.state == State.STOPPED } } }
        ServerManager.resetForTests()
    }

    private fun console() = mgr.console.read(0).second.joinToString("\n")

    @Test fun realPaper() {
        val version = System.getProperty("remc.live.paper") ?: "1.21.11"
        var inst = Instances.create(ctx, "실제 Paper", ServerType.PAPER, version, null)
        Instances.setActive(ctx, inst)
        File(inst.dir, "server.properties").writeText("server-port=$port\n")
        Settings.acceptEula(ctx)
        Settings.setRconEnabled(ctx, true)

        val t0 = System.currentTimeMillis()
        assertNull(mgr.start())
        waitUntil(900_000, "RUNNING\n" + console().takeLast(4000)) { mgr.state == State.RUNNING || (mgr.state == State.STOPPED && System.currentTimeMillis() - t0 > 5000) }
        assertEquals(console().takeLast(4000), State.RUNNING, mgr.state)
        println("[live] Paper $version RUNNING after ${(System.currentTimeMillis() - t0) / 1000}s")
        inst = Instances.find(ctx, inst.name)!!
        assertTrue("installed recorded", inst.configured)

        // Server List Ping (what the 접속자 tile shows)
        waitUntil(30_000, "SLP") { mgr.metrics.status != null }
        val st = mgr.metrics.status!!
        assertEquals(0, st.online)
        assertEquals(Props.read(inst.dir)["max-players"], "${st.max}")

        // TPS: the real reply ("§6TPS from last 1m, 5m, 15m: §a20.0, …") is parsed and hidden from the console
        waitUntil(60_000, "tps") { mgr.metrics.tps != null }
        assertTrue("tps ${mgr.metrics.tps}", mgr.metrics.tps!! in 1.0..20.0)
        assertFalse(console().contains("TPS from last"))
        // pid / RSS / CPU from /proc
        assertTrue(mgr.metrics.pid > 0 && mgr.metrics.rssMb > 100)

        // live game settings: difficulty is a command, max-players waits for the restart
        val tuned = Tuning.plan(Tuning.totalRamMb(ctx)).properties
        val r = GameSettings.save(inst.dir, mapOf("difficulty" to "hard", "max-players" to "7"), true, tuned) { mgr.sendCommand(it) }
        assertTrue(r.appliedLive.toString(), r.appliedLive.isNotEmpty() && r.needsRestart)
        waitUntil(10_000, "difficulty reply\n" + console().takeLast(2000)) { console().contains("difficulty has been set to Hard", ignoreCase = true) }

        // RCON with the password the app wrote
        val pw = Props.read(inst.dir)["rcon.password"]!!
        assertEquals(Settings.rconPassword(ctx), pw)
        val list = rcon(Settings.RCON_PORT, pw, "list")
        assertTrue(list, list.contains("players online", ignoreCase = true))

        // backup while running
        val zip = Backup.create(ctx, inst, "manual", mgr) { mgr.log(it) }
        ZipFile(zip).use { z ->
            val names = z.entries().toList().map { it.name }
            assertTrue(names.take(30).toString(), names.any { it.endsWith("world/level.dat") })
            assertTrue(names.any { it.contains("world_nether/") })
            assertFalse(names.any { it.endsWith("session.lock") })
        }
        waitUntil(10_000, "save-on\n" + console().takeLast(2000)) { console().contains("Automatic saving is now enabled") }

        // restart applies the pending max-players even though the server rewrote its file on the way down
        assertNull(mgr.restart())
        waitUntil(300_000, "restart\n" + console().takeLast(3000)) { mgr.state == State.RUNNING && mgr.metrics.status?.max == 7 }
        assertEquals("7", Props.read(inst.dir)["max-players"])
        assertEquals("hard", Props.read(inst.dir)["difficulty"])
        assertTrue(GameSettings.pending(inst.dir).isEmpty())

        mgr.stop()
        waitUntil(120_000, "STOPPED") { mgr.state == State.STOPPED }
        assertTrue(console().contains("[remc] 서버가 꺼졌습니다"))
        assertFalse(console().contains("비정상 종료"))
    }

    /** Minimal RCON client (Source RCON protocol: little-endian length, id, type, body, two NULs). */
    private fun rcon(port: Int, password: String, command: String): String = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 10_000
        val o = s.getOutputStream(); val i = DataInputStream(s.getInputStream())
        fun send(id: Int, type: Int, body: String) {
            val b = body.toByteArray()
            o.write(ByteBuffer.allocate(14 + b.size).order(ByteOrder.LITTLE_ENDIAN).putInt(10 + b.size).putInt(id).putInt(type).put(b).put(0).put(0).array())
            o.flush()
        }
        fun recv(): Pair<Int, String> {
            val hdr = ByteArray(4).also { i.readFully(it) }
            val len = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN).int
            val rest = ByteArray(len).also { i.readFully(it) }
            val bb = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN)
            return bb.int to String(rest, 8, len - 10)
        }
        send(1, 3, password)
        assertEquals("RCON login", 1, recv().first)
        send(2, 2, command)
        recv().second
    }
}
