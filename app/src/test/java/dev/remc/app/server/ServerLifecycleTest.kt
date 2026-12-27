package dev.remc.app.server

import android.content.Context
import dev.remc.app.testing.FakeMc
import dev.remc.app.testing.HostJava
import dev.remc.app.testing.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

/**
 * The real ServerManager / Installer.launchSpec / Props / Metrics / Backup code against a fake Minecraft server run
 * by the host `java` (instead of the bundled aarch64 JRE).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerLifecycleTest {
    private lateinit var ctx: Context
    private lateinit var mgr: ServerManager
    private val port = 25601

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ServerManager.resetForTests()
        ServerManager.runtimeFactory = { HostJava() }
        mgr = ServerManager.get(ctx)
    }

    @get:org.junit.Rule val name = org.junit.rules.TestName()

    @After fun tearDown() {
        // keep what a user would have seen, for eyeballing (build/test-console/<test>.txt)
        File("build/test-console").apply { mkdirs() }.resolve("${name.methodName}.txt").writeText(consoleText())
        if (mgr.state != State.STOPPED) { mgr.stop(); runCatching { waitUntil(20_000, "stop") { mgr.state == State.STOPPED } } }
        ServerManager.resetForTests()
    }

    private fun fakeServer(name: String = "테스트 서버", type: ServerType = ServerType.PAPER): Instance {
        var i = Instances.create(ctx, name, type, "26.3", null)
        FakeMc.jar.copyTo(File(i.dir, "paper.jar"), overwrite = true)
        File(i.dir, "server.properties").writeText("server-port=$port\nmotd=test\n")
        i = Instances.markInstalled(i, "41")
        Instances.setActive(ctx, i)
        return i
    }

    private fun consoleText() = mgr.console.read(0).second.joinToString("\n")

    @Test fun refusesWithoutEula() {
        fakeServer()
        assertEquals("EULA 동의가 필요합니다", mgr.start())
        assertEquals(State.STOPPED, mgr.state)
    }

    @Test fun fullLifecycle() {
        val inst = fakeServer()
        Settings.acceptEula(ctx)
        Settings.setRconEnabled(ctx, true)
        assertNull(mgr.start())
        waitUntil(30_000, "RUNNING\n" + consoleText()) { mgr.state == State.RUNNING }

        // files written before launch
        assertTrue(File(inst.dir, "eula.txt").readText().contains("eula=true"))
        val props = Props.read(inst.dir)
        assertEquals("true", props["enable-rcon"])
        assertEquals(Settings.rconPassword(ctx), props["rcon.password"])
        assertEquals("$port", props["server-port"])           // the user's value is kept
        assertTrue(props.containsKey("view-distance"))

        // metrics: pid / RSS from /proc, players via Server List Ping
        waitUntil(15_000, "metrics sample") { mgr.metrics.pid > 0 && mgr.metrics.rssMb > 0 && mgr.metrics.history().isNotEmpty() }
        assertTrue(mgr.sendCommand("fake-join Steve"))
        waitUntil(15_000, "SLP sees the player") { mgr.metrics.status?.names == listOf("Steve") }
        assertEquals(1, mgr.metrics.status!!.online)

        // TPS is asked every 3rd sample on Paper; the reply must not reach the console
        waitUntil(25_000, "tps") { mgr.metrics.tps != null }
        assertEquals(19.7, mgr.metrics.tps!!, 0.001)
        assertFalse(consoleText().contains("TPS from last"))

        // snapshot (what both dashboards render)
        val snap = Snapshot.take(ctx)
        assertEquals(State.RUNNING, snap.state)
        assertEquals(inst.name, snap.instance?.name)
        assertTrue(snap.toJson(ctx).toString().contains("\"online\":1"))

        // backup while running: save-off / flush / save-on around the zip
        val zip = Backup.create(ctx, inst, "manual", mgr) { mgr.log(it) }
        ZipFile(zip).use { z ->
            val names = z.entries().toList().map { it.name }
            assertTrue(names.toString(), names.any { it.endsWith("world/level.dat") })
            assertTrue(names.toString(), names.contains("world_nether/DIM-1/region/r.0.0.mca") && names.contains("world_the_end/DIM1/region/r.0.0.mca"))
            assertFalse(names.any { it.endsWith("session.lock") })
            assertTrue(names.any { it.endsWith("server.properties") })
        }
        // save-on is sent after the zip is written; its echo arrives a moment later
        waitUntil(5_000, "save-off / flush / save-on\n" + consoleText()) {
            consoleText().let { it.contains("Automatic saving is now disabled") && it.contains("Saved the game") && it.contains("Automatic saving is now enabled") }
        }

        // restart -> comes back RUNNING with a new process
        val pid1 = mgr.metrics.pid
        assertNull(mgr.restart())
        waitUntil(30_000, "restart\n" + consoleText()) { mgr.state == State.RUNNING && mgr.metrics.pid > 0 && mgr.metrics.pid != pid1 }

        mgr.stop()
        waitUntil(30_000, "STOPPED") { mgr.state == State.STOPPED }
        assertTrue(consoleText().contains("[remc] 서버를 끄는 중") && consoleText().contains("[remc] 서버가 꺼졌습니다"))
        assertNull(mgr.current)
    }

    @Test fun gameSettingsAndPlayers() {
        val inst = fakeServer()
        Settings.acceptEula(ctx)
        assertNull(mgr.start())
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        val tuned = Tuning.plan(Tuning.totalRamMb(ctx)).properties
        val r = GameSettings.save(inst.dir, mapOf("difficulty" to "hard", "white-list" to "true", "max-players" to "7", "motd" to "우리 서버"), true, tuned) { mgr.sendCommand(it) }
        assertTrue(r.needsRestart)
        waitUntil(5_000, "live commands") { consoleText().contains("The difficulty has been set to hard") && consoleText().contains("Whitelist is now turned on") }
        // the fake (like vanilla) rewrote server.properties from memory on "whitelist on": max-players/motd are gone from the file…
        waitUntil(5_000, "server rewrote its file") { Props.read(inst.dir)["white-list"] == "true" }
        // …but come back at the restart
        assertNull(mgr.restart())
        waitUntil(30_000, "restarted") { mgr.state == State.RUNNING && consoleText().contains("max-players=7 difficulty=hard motd=우리 서버") }
        assertTrue(GameSettings.pending(inst.dir).isEmpty())

        // player management goes through console commands; the lists come from the server's json files
        mgr.sendCommand("op Steve"); mgr.sendCommand("whitelist add Alex"); mgr.sendCommand("ban Griefer")
        waitUntil(5_000, "lists written") { GameSettings.names(inst.dir, "banned-players.json") == listOf("Griefer") }
        assertEquals(listOf("Steve"), GameSettings.names(inst.dir, "ops.json"))
        assertEquals(listOf("Alex"), GameSettings.names(inst.dir, "whitelist.json"))
    }

    @Test fun crashReturnsToStopped() {
        fakeServer()
        Settings.acceptEula(ctx)
        assertNull(mgr.start())
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        mgr.sendCommand("fake-crash")
        waitUntil(15_000, "STOPPED after crash") { mgr.state == State.STOPPED }
        assertTrue(consoleText().contains("비정상 종료했습니다 (exit=3)"))
        // and it can start again
        assertNull(mgr.start())
        waitUntil(30_000, "RUNNING again") { mgr.state == State.RUNNING }
    }

    @Test fun missingJarAsksForReinstall() {
        val inst = fakeServer()
        File(inst.dir, "paper.jar").delete()
        Settings.acceptEula(ctx)
        assertNull(mgr.start())
        waitUntil(15_000, "STOPPED") { mgr.state == State.STOPPED }
        assertTrue(consoleText(), consoleText().contains("paper.jar 이 없습니다"))
    }

    @Test fun migratesLegacyServerFolder() {
        val old = File(ctx.filesDir, "server").apply { mkdirs() }
        File(old, "paper.version").writeText("1.21.4-232")
        File(old, "paper.jar").writeText("jar")
        File(old, "eula.txt").writeText("eula=true\n")
        File(old, "world").mkdirs()
        val list = Instances.list(ctx)
        assertEquals(1, list.size)
        val i = list[0]
        assertEquals("기본 서버", i.name)
        assertEquals(ServerType.PAPER, i.type)
        assertEquals("1.21.4", i.version)
        assertFalse(i.needsInstall)
        assertEquals("232", i.build)
        assertTrue(Settings.eula(ctx))
        assertEquals("기본 서버", Instances.active(ctx)?.name)
        assertFalse(old.exists())
        assertFalse(File(i.dir, "paper.version").exists())
    }

    /** RCON switched on after the server already wrote its default properties file. */
    @Test fun rconSwitchWorksOnAnExistingServer() {
        val inst = fakeServer()
        File(inst.dir, "server.properties").appendText("enable-rcon=false\nrcon.password=\n")
        Settings.acceptEula(ctx); Settings.setRconEnabled(ctx, true)
        assertNull(mgr.start())
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        assertTrue(consoleText(), consoleText().contains("rcon=true"))
        assertEquals(Settings.rconPassword(ctx), Props.get(inst.dir, "rcon.password"))
    }

    /** Stop at any moment of a start must end in STOPPED, never in a server nobody can stop. */
    @Test fun stopRightAfterStart() {
        fakeServer(); Settings.acceptEula(ctx)
        for (delay in listOf(0L, 1, 3, 10, 30, 60, 100, 200, 400)) {
            assertNull(mgr.start())
            Thread.sleep(delay)
            mgr.stop()
            waitUntil(20_000, "STOPPED after ${delay}ms\n" + consoleText()) { mgr.state == State.STOPPED }
            assertNull(mgr.current)
        }
    }

    @Test fun cancelDuringDownload() {
        val inst = Instances.create(ctx, "받는 중", ServerType.VANILLA, "26.3", null)
        Settings.acceptEula(ctx); Instances.setActive(ctx, inst)
        val sock = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) {
            runCatching { sock.accept().use { s ->   // a 1 GB file at a trickle
                s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 1073741824\r\n\r\n".toByteArray())
                while (true) { s.getOutputStream().write(ByteArray(1024)); Thread.sleep(20) }
            } }
        }
        Distros.overrideForTests(ServerType.VANILLA, object : Distro {
            override fun versions() = listOf(GameVersion("26.3"))
            override fun resolve(game: String, loader: String?) = Artifact("http://127.0.0.1:${sock.localPort}/server.jar", null, null, "1")
        })
        try {
            assertNull(mgr.start())
            waitUntil(10_000, "download started") { File(inst.dir, "minecraft_server.jar.part").exists() }
            mgr.stop()
            waitUntil(5_000, "cancelled\n" + consoleText()) { mgr.state == State.STOPPED }
            assertTrue(consoleText(), consoleText().contains("시작을 취소했습니다"))
            assertFalse(File(inst.dir, "minecraft_server.jar.part").exists())
            assertTrue(Instances.find(ctx, inst.name)!!.needsInstall)
        } finally { Distros.overrideForTests(ServerType.VANILLA, null); sock.close() }
    }

    @Test fun findStaysInsideTheServersFolder() {
        fakeServer("a")
        listOf("..", ".", "", "../backups", "a/..", "/").forEach { assertNull(it, Instances.find(ctx, it)) }
        assertEquals("a", Instances.find(ctx, "a")?.name)
    }

    @Test fun failedBackupLeavesNothingBehind() {
        val inst = fakeServer()
        File(inst.dir, "world").mkdirs()
        File(inst.dir, "world/level.dat").writeText("x")
        val zip = Backup.create(ctx, inst, "manual", null) {}
        assertTrue(zip.exists())
        assertEquals(listOf(zip.name), Instances.backupsDir(ctx).list()!!.toList())
    }

    @Test fun consoleNumberingRestart() {
        val b = ConsoleBuffer(3)
        repeat(5) { b.add("l$it") }
        assertEquals(5L to listOf("l2", "l3", "l4"), b.read(0))
        assertEquals(listOf("l4"), b.read(4).second)
        assertEquals(emptyList<String>(), b.read(5).second)
        assertEquals(3, b.read(900).second.size)   // a browser tab from before the app was restarted
    }

    /** World files come and go while the server runs; the backup must still finish and the server must save again. */
    @Test fun backupWhileFilesAreChanging() {
        val inst = fakeServer(); Settings.acceptEula(ctx)
        assertNull(mgr.start())
        val early = runCatching { Backup.create(ctx, inst, "manual", mgr) {} }   // PREPARING/STARTING: no half-written world
        assertTrue(early.isSuccess || early.exceptionOrNull()!!.message!!.contains("켜지거나 꺼지는 중"))
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        val dir = File(inst.dir, "world/playerdata").apply { mkdirs() }
        var go = true
        val t = kotlin.concurrent.thread { var n = 0; while (go) { val f = File(dir, "p${n++ % 200}.dat"); if (!f.delete()) f.writeText("x".repeat(500)) } }
        try { repeat(5) { Backup.create(ctx, inst, "manual$it", mgr) {}.let { z -> ZipFile(z).use { f -> assertTrue(f.size() > 3) } } } }
        finally { go = false; t.join() }
        assertTrue(Instances.backupsDir(ctx).list()!!.none { it.endsWith(".part") })
        waitUntil(5_000, "saving is on again") { consoleText().substringAfterLast("Automatic saving is now").startsWith(" enabled") }
    }

    /** Impatient tapping: any order of start/stop/restart ends in a state the user can control. */
    @Test fun randomButtonMashing() {
        fakeServer(); Settings.acceptEula(ctx)
        val r = java.util.Random(7)
        repeat(60) {
            when (r.nextInt(3)) { 0 -> mgr.start(); 1 -> mgr.stop(); else -> mgr.restart() }
            Thread.sleep(r.nextInt(250).toLong())
        }
        mgr.stop()
        waitUntil(30_000, "STOPPED (${mgr.state})\n" + consoleText().takeLast(1500)) { mgr.state == State.STOPPED }
        Thread.sleep(500)
        assertEquals(State.STOPPED, mgr.state)
        assertFalse(consoleText(), consoleText().contains("Exception"))
        assertNull(mgr.start())
        waitUntil(30_000, "still works") { mgr.state == State.RUNNING }
    }
}
