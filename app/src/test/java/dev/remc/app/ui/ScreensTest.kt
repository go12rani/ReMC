package dev.remc.app.ui

import android.content.Context
import android.content.Intent
import dev.remc.app.DashboardActivity
import dev.remc.app.GameSettingsActivity
import dev.remc.app.GuideActivity
import dev.remc.app.ServerEditActivity
import dev.remc.app.ServersActivity
import dev.remc.app.server.Instances
import dev.remc.app.server.ServerManager
import dev.remc.app.server.ServerType
import dev.remc.app.server.Settings
import dev.remc.app.server.State
import dev.remc.app.testing.FakeMc
import dev.remc.app.testing.Fixtures
import dev.remc.app.testing.HostJava
import dev.remc.app.testing.Shots
import dev.remc.app.testing.Shots.allText
import dev.remc.app.testing.Shots.byText
import dev.remc.app.testing.Shots.click
import dev.remc.app.testing.waitUntil
import dev.remc.app.web.WebPanel
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders every native screen (phone-sized, 2x) to build/shots so layouts can be reviewed without a device, and checks
 * the text a user would read in each state. Tall variants ("-full") show the whole scrolling page at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    private lateinit var ctx: Context
    private val port = 25603

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ServerManager.resetForTests(); WebPanel.resetForTests()
        ServerManager.runtimeFactory = { HostJava() }
        Fixtures.installPaper()
        ctx.getSharedPreferences("remc", Context.MODE_PRIVATE).edit().putBoolean("guide_done", true).apply()
    }

    @After fun tearDown() {
        val mgr = ServerManager.get(ctx)
        if (mgr.state != State.STOPPED) { mgr.stop(); runCatching { waitUntil(20_000, "stop") { mgr.state == State.STOPPED } } }
        ServerManager.resetForTests(); WebPanel.resetForTests()
    }

    private fun tall() = RuntimeEnvironment.setQualifiers("w393dp-h1900dp-port-xhdpi")
    private fun night() = RuntimeEnvironment.setQualifiers("+night")

    private fun fakeServer(name: String): dev.remc.app.server.Instance {
        var i = Instances.create(ctx, name, ServerType.PAPER, "26.3", null)
        FakeMc.jar.copyTo(File(i.dir, "paper.jar"), overwrite = true)
        File(i.dir, "server.properties").writeText("server-port=$port\n")
        i = Instances.markInstalled(i, "41")
        Instances.setActive(ctx, i)
        return i
    }

    private fun dashboardController() = Robolectric.buildActivity(DashboardActivity::class.java).setup().also { Shots.idle(1) }
    private fun dashboard() = dashboardController().get()

    @Test fun freshInstall() {
        val a = dashboard()
        Shots.take(a, "01-fresh-install")
        val text = a.window.decorView.allText()
        assertTrue(text, text.contains("아직 서버가 없습니다"))
    }

    /** One tap on a fresh install: EULA, then 시작 creates "기본 서버" on the recommended Paper version. */
    @Test fun freshInstallOneTap() {
        Settings.acceptEula(ctx)
        val a = dashboard()
        a.click("시작")
        waitUntil(10_000, "default server created") { Shots.idle(); Instances.list(ctx).isNotEmpty() }
        val i = Instances.list(ctx).single()
        assertTrue(i.name == "기본 서버" && i.type == ServerType.PAPER && i.version == "26.3")
        // it then tries to install (download) — no network in tests, so just make sure it got that far
        val mgr = ServerManager.get(ctx)
        waitUntil(15_000, "launch attempted") { Shots.idle(); mgr.console.read(0).second.any { it.contains("Paper 26.3 정보 조회 중") } }
    }

    @Test fun firstRunNeedsEula() {
        fakeServer("기본 서버")
        val a = dashboard()
        Shots.take(a, "02-eula")
        assertTrue(a.window.decorView.allText().contains("EULA"))
    }

    private fun startRunning() {
        fakeServer("친구들 서버")
        Instances.create(ctx, "모드 서버", ServerType.NEOFORGE, "26.3", "26.3.0.119")
        Settings.acceptEula(ctx)
        val mgr = ServerManager.get(ctx)
        mgr.start()
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        mgr.sendCommand("fake-join Steve"); mgr.sendCommand("fake-join Alex")
        waitUntil(30_000, "3 samples with players") { mgr.metrics.history().size >= 3 && (mgr.metrics.status?.online ?: 0) == 2 }
    }

    @Test fun runningLight() {
        tall()
        startRunning()
        val c = dashboardController(); val a = c.get()
        Shots.take(a, "03-running-status-full")
        assertTrue(a.window.decorView.allText().contains("측정 중") || a.window.decorView.allText().contains("19.7"))
        a.click("콘솔"); Shots.take(a, "04-running-console-full")
        a.click("관리"); Shots.take(a, "05-manage-full")
        assertTrue("remote buttons hidden while off", !a.window.decorView.allText().contains("비밀번호 복사"))
        Settings.setWebEnabled(ctx, true); Settings.setRconEnabled(ctx, true)
        Shots.idle(1)
        Shots.take(a, "06-manage-remote-on-full")
        assertTrue(a.window.decorView.allText().contains("비밀번호 복사"))
    }

    @Test fun runningDark() {
        night()
        startRunning()
        Shots.take(dashboard(), "07-running-status-dark")
    }

    @Test fun stoppedShowsNoStaleNumbers() {
        startRunning()
        val mgr = ServerManager.get(ctx)
        mgr.stop()
        waitUntil(20_000, "stopped") { mgr.state == State.STOPPED }
        val a = dashboard()
        Shots.take(a, "07b-after-stop")
        val text = a.window.decorView.allText()
        assertTrue(text, !text.contains("MB\n자바 힙") && text.contains("서버가 켜지면 표시"))
    }

    @Test fun gameSettingsStopped() {
        tall()
        val i = fakeServer("친구들 서버")
        dev.remc.app.server.Props.applyManaged(i.dir, mapOf("view-distance" to "6", "simulation-distance" to "5", "max-players" to "4"))
        File(i.dir, "ops.json").writeText("[{\"uuid\":\"x\",\"name\":\"jun\",\"level\":4}]")
        val a = Robolectric.buildActivity(GameSettingsActivity::class.java, Intent().putExtra("name", i.name)).setup().get()
        Shots.take(a, "12-game-settings-full")
        val text = a.window.decorView.allText()
        assertTrue(text.contains("난이도") && text.contains("jun") && text.contains("서버가 켜져 있을 때 바꿀 수 있습니다"))
        // world tuning is folded until asked for; a validation error inside it unfolds it
        assertFalse(text.contains("시야 거리"))
        a.click("펼치기 ▾")
        assertTrue(a.window.decorView.allText().contains("시야 거리"))
        a.click("접기 ▴")
        assertFalse(a.window.decorView.allText().contains("시야 거리"))
        (a.window.decorView.byText("6") as android.widget.EditText).setText("99")
        a.click("저장")
        assertTrue(a.window.decorView.allText().contains("시야 거리"))
        Shots.take(a, "12b-game-settings-error")
    }

    @Test fun gameSettingsRunningDark() {
        tall(); night()
        startRunning()
        val i = Instances.find(ctx, "친구들 서버")!!
        val a = Robolectric.buildActivity(GameSettingsActivity::class.java, Intent().putExtra("name", i.name)).setup().get()
        Shots.take(a, "13-game-settings-running-dark-full")
        val text = a.window.decorView.allText()
        assertTrue(text, text.contains("Alex") && text.contains("Steve") && text.contains("바로 적용"))
    }

    @Test fun serverList() {
        tall()
        fakeServer("친구들 서버")
        Instances.create(ctx, "모드 서버", ServerType.NEOFORGE, "26.3", "26.3.0.119")
        Instances.create(ctx, "평지 크리에이티브", ServerType.FABRIC, "26.3", "0.19.2")
        val a = Robolectric.buildActivity(ServersActivity::class.java).setup().get()
        Shots.take(a, "08-servers-full")
    }

    @Test fun newServerForm() {
        tall()
        val a = Robolectric.buildActivity(ServerEditActivity::class.java).setup().get()
        waitUntil(10_000, "versions loaded") { Shots.idle(); a.window.decorView.allText().contains("26.3") }
        Shots.take(a, "09-new-server-full")
    }

    @Test fun editServerFormDark() {
        tall(); night()
        val i = fakeServer("친구들 서버")
        File(i.dir, "world").mkdirs()
        val a = Robolectric.buildActivity(ServerEditActivity::class.java, Intent().putExtra("name", i.name)).setup().get()
        waitUntil(10_000, "versions loaded") { Shots.idle(); a.window.decorView.allText().contains("26.3") }
        Shots.take(a, "10-edit-server-dark-full")
    }

    @Test fun guide() {
        tall()
        val a = Robolectric.buildActivity(GuideActivity::class.java).setup().get()
        Shots.take(a, "11-guide-full")
    }

    /** The last (odd) tile used to collapse to 1px because of its filler. */
    @Test fun everyTileIsVisible() {
        tall()
        val a = dashboard()
        val tile = a.window.decorView.byText("저장공간")!!
        assertTrue("height ${(tile.parent as android.view.View).height}", (tile.parent as android.view.View).height > 100)
    }

    /** Values the lists don't know must not show up as edits the user never made. */
    @Test fun foreignLevelTypeIsNotAnEdit() {
        val i = fakeServer("옛날 서버")
        File(i.dir, "server.properties").appendText("level-type=default\nmax-players=500\n")
        val a = Robolectric.buildActivity(GameSettingsActivity::class.java, Intent().putExtra("name", i.name)).setup().get()
        Shots.idle(3)
        val text = a.window.decorView.allText()
        assertTrue(text, text.contains("바꾸고 싶은 항목을 고친 뒤 저장하세요"))
    }

    /** The screen follows the server and keeps a half-typed player name. */
    @Test fun gameSettingsFollowTheServer() {
        val i = fakeServer("친구들 서버")
        Settings.acceptEula(ctx)
        val a = Robolectric.buildActivity(GameSettingsActivity::class.java, Intent().putExtra("name", i.name)).setup().get()
        assertTrue(a.window.decorView.allText().contains("서버가 켜져 있을 때 바꿀 수 있습니다"))
        val mgr = ServerManager.get(ctx)
        mgr.start()
        waitUntil(30_000, "RUNNING") { mgr.state == State.RUNNING }
        Shots.idle(3)
        assertTrue(a.window.decorView.allText().contains("이름을 누르면 할 일을 고를 수 있습니다"))
        a.window.decorView.byHint("플레이어 이름 (영문·숫자·_)")!!.setText("Ste")
        mgr.sendCommand("op Alex")
        waitUntil(5_000, "ops.json") { File(i.dir, "ops.json").exists() }
        Shots.idle(3)
        val text = a.window.decorView.allText()
        assertTrue(text, text.contains("Alex  ›") && text.contains("Ste\n"))
    }

    private fun android.view.View.byHint(h: String): android.widget.EditText? = when {
        this is android.widget.EditText && hint?.toString() == h -> this
        this is android.view.ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).byHint(h) }
        else -> null
    }

    /** No network: the current version stays selected and renaming still works. */
    @Test fun renameOffline() {
        val i = fakeServer("친구들 서버")
        dev.remc.app.server.Distros.overrideForTests(ServerType.PAPER, dev.remc.app.server.PaperFill("paper") { throw java.io.IOException("offline") })
        val a = Robolectric.buildActivity(ServerEditActivity::class.java, Intent().putExtra("name", i.name)).setup().get()
        waitUntil(10_000, "failure shown") { Shots.idle(); a.window.decorView.allText().contains("목록을 불러오지 못했습니다") }
        (a.window.decorView.byText("친구들 서버") as android.widget.EditText).setText("새 이름")
        a.click("저장")
        waitUntil(10_000, "renamed") { Shots.idle(); Instances.list(ctx).map { it.name } == listOf("새 이름") }
        assertTrue(Instances.list(ctx).single().let { it.version == "26.3" && !it.needsInstall })
    }
}
