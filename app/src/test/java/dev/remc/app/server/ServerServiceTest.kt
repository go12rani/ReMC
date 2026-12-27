package dev.remc.app.server

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import dev.remc.app.testing.FakeMc
import dev.remc.app.testing.HostJava
import dev.remc.app.testing.Shots
import dev.remc.app.testing.waitUntil
import dev.remc.app.web.WebPanel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.File

/** When the foreground service lives, what its notification says and that it lets go of the wake lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerServiceTest {
    private lateinit var ctx: Context
    private lateinit var mgr: ServerManager

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ServerManager.resetForTests(); WebPanel.resetForTests(); ShadowPowerManager.reset()
        ServerManager.runtimeFactory = { HostJava() }
        mgr = ServerManager.get(ctx)
        var i = Instances.create(ctx, "서비스 테스트", ServerType.PAPER, "26.3", null)
        FakeMc.jar.copyTo(File(i.dir, "paper.jar"), overwrite = true)
        File(i.dir, "server.properties").writeText("server-port=25604\n")
        i = Instances.markInstalled(i, "41"); Instances.setActive(ctx, i)
        Settings.acceptEula(ctx)
    }

    @After fun tearDown() {
        mgr.stop(); runCatching { waitUntil(20_000, "stop") { mgr.state == State.STOPPED } }
        WebPanel.resetForTests(); ServerManager.resetForTests()
    }

    private fun text() = shadowOf(ctx.getSystemService(NotificationManager::class.java)).getNotification(1)?.extras?.getString("android.text")

    @Test fun livesAsLongAsTheServer() {
        assertNull(mgr.start())
        val c = Robolectric.buildService(ServerService::class.java, Intent()).create().startCommand(0, 1)
        val s = shadowOf(c.get())
        assertTrue(text()!!, text()!!.contains("서비스 테스트"))
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        assertNull(mgr.restart())
        waitUntil(5_000, "stopping") { mgr.state != State.RUNNING }
        waitUntil(30_000, "RUNNING again") { mgr.state == State.RUNNING }
        assertFalse("a restart must not end the service", s.isStoppedBySelf)
        mgr.stop()
        waitUntil(20_000, "service stopped") { Shots.idle(); s.isStoppedBySelf }
        c.destroy()
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun staysForTheWebPanel() {
        Settings.setWebEnabled(ctx, true)
        val c = Robolectric.buildService(ServerService::class.java, Intent()).create().startCommand(0, 1)
        val s = shadowOf(c.get())
        assertTrue(WebPanel.get(ctx).error ?: "", WebPanel.get(ctx).running)
        assertTrue(text()!!, text()!!.contains("서버는 꺼져 있음"))
        assertNull(mgr.start())
        assertTrue(text()!!, text()!!.contains("서비스 테스트"))
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        mgr.stop()
        waitUntil(20_000, "notification back to idle") { text()!!.contains("서버는 꺼져 있음") }
        assertFalse(s.isStoppedBySelf)
        Settings.setWebEnabled(ctx, false)
        c.startCommand(0, 2)
        assertFalse(WebPanel.get(ctx).running); assertTrue(s.isStoppedBySelf)
        assertEquals(State.STOPPED, mgr.state)
        c.destroy()
    }
}
