package dev.remc.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.remc.app.playit.PlayitManager
import dev.remc.app.playit.PlayitState
import dev.remc.app.server.Backup
import dev.remc.app.server.Instances
import dev.remc.app.server.ServerType
import dev.remc.app.server.Distros
import dev.remc.app.server.Metrics
import dev.remc.app.server.Net
import dev.remc.app.server.Props
import dev.remc.app.server.ServerDocumentsProvider
import dev.remc.app.server.ServerManager
import dev.remc.app.server.ServerService
import dev.remc.app.server.Settings
import dev.remc.app.server.Snapshot
import dev.remc.app.server.State
import dev.remc.app.server.Tuning
import dev.remc.app.ui.Dot
import dev.remc.app.ui.Fmt
import dev.remc.app.ui.Meter
import dev.remc.app.ui.Palette
import dev.remc.app.ui.Sparkline
import dev.remc.app.ui.StatTile
import dev.remc.app.ui.card
import dev.remc.app.ui.dp
import dev.remc.app.ui.gap
import dev.remc.app.ui.grid
import dev.remc.app.ui.label
import dev.remc.app.web.WebPanel
import kotlin.concurrent.thread

/** Main screen: 상태(dashboard) / 콘솔 / 관리 tabs. Native views, polls ServerManager once a second. */
class DashboardActivity : Activity() {
    private lateinit var mgr: ServerManager
    private lateinit var playit: PlayitManager
    private lateinit var p: Palette
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { refresh(); ui.postDelayed(this, 1000) } }
    private var n = 0
    private var since = 0L
    private var tab = 0

    // header
    private lateinit var serverName: TextView
    private lateinit var serverLabel: TextView
    private lateinit var stateDot: Dot
    private lateinit var stateText: TextView
    private lateinit var tabViews: List<TextView>
    private lateinit var pages: List<View>
    // 상태
    private lateinit var warnBox: LinearLayout
    private lateinit var warnText: TextView
    private lateinit var eulaBox: LinearLayout
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var restartBtn: Button
    private lateinit var lanText: TextView
    private lateinit var extText: TextView
    private lateinit var tPlayers: StatTile
    private lateinit var tTps: StatTile
    private lateinit var tCpu: StatTile
    private lateinit var tMem: StatTile
    private lateinit var tUptime: StatTile
    private lateinit var tTemp: StatTile
    private lateinit var tBattery: StatTile
    private lateinit var tRam: StatTile
    private lateinit var tDisk: StatTile
    private lateinit var sPlayers: Sparkline
    private lateinit var sCpu: Sparkline
    private lateinit var sMem: Sparkline
    private lateinit var mRam: Meter
    private lateinit var mDisk: Meter
    private lateinit var tempDot: Dot
    private lateinit var planText: TextView
    // 콘솔
    private lateinit var console: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    // 관리
    private lateinit var playitInfo: TextView
    private lateinit var playitBtn: Button
    private lateinit var playitCopy: Button
    private lateinit var webSwitch: Switch
    private lateinit var webInfo: TextView
    private lateinit var rconSwitch: Switch
    private lateinit var rconInfo: TextView
    private lateinit var backupBtn: Button
    private lateinit var firstBox: View
    private lateinit var settingsBtn: Button
    private lateinit var webButtons: View
    private lateinit var rconButtons: View
    @Volatile private var creatingFirst = false
    @Volatile private var backingUp = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mgr = ServerManager.get(this)
        playit = PlayitManager.get(this)
        p = Palette.of(this)
        tab = savedInstanceState?.getInt("tab") ?: 0
        if (!GuideActivity.done(this)) startActivity(Intent(this, GuideActivity::class.java))
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        // the web panel needs the service; bring it back if it was enabled (e.g. after the app was updated)
        if (Settings.webEnabled(this)) ServerService.sync(this)

        pages = listOf(buildStatusPage(), buildConsolePage(), buildManagePage())
        val content = FrameLayout(this).apply { pages.forEach { addView(it, FrameLayout.LayoutParams(-1, -1)) } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.page)
            addView(buildHeader())
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(buildTabs())
        })
        selectTab(tab)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("tab", tab) }
    override fun onStart() { super.onStart(); n = 0; ui.post(tick) }
    override fun onStop() { ui.removeCallbacks(tick); super.onStop() }

    // ------------------------------------------------------------------ layout

    private fun buildHeader(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(18), dp(16), dp(10))
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            serverName = label("", 20f, p.ink, bold = true)
            serverLabel = label("", 13f, p.ink2)
            addView(serverName); addView(serverLabel)
        }
        addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        stateDot = Dot(context)
        stateText = label("", 14f, p.ink)
        addView(stateDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(6) })
        addView(stateText)
        setOnClickListener { startActivity(Intent(context, ServersActivity::class.java)) }
    }

    private fun buildTabs(): View = LinearLayout(this).apply {
        setBackgroundColor(p.surface)
        tabViews = listOf("상태", "콘솔", "관리").mapIndexed { i, t ->
            label(t, 15f, p.ink2).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14))
                setOnClickListener { selectTab(i) }
            }
        }
        tabViews.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
    }

    private fun selectTab(i: Int) {
        tab = i
        pages.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        tabViews.forEachIndexed { k, v ->
            v.setTextColor(if (k == i) p.accent else p.ink2)
            v.typeface = Typeface.create(Typeface.DEFAULT, if (k == i) Typeface.BOLD else Typeface.NORMAL)
        }
        if (i == 1) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun page(build: LinearLayout.() -> Unit): View = ScrollView(this).apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
            build()
        })
    }

    private fun LinearLayout.section(title: String?, body: LinearLayout.() -> Unit) {
        val c = context.card(p)
        if (title != null) c.addView(context.label(title, 15f, p.ink, bold = true).apply { setPadding(0, 0, 0, dp(6)) })
        c.body()
        addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun buttons(vararg b: Pair<String, () -> Unit>): LinearLayout = LinearLayout(this).apply {
        b.forEach { (t, f) -> addView(Button(context).apply { text = t; setOnClickListener { f() } }, LinearLayout.LayoutParams(0, -2, 1f)) }
    }

    private fun buildStatusPage() = page {
        warnText = label("", 14f, p.ink)
        warnBox = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Dot(context).apply { color = p.critical }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(8) })
            addView(warnText, LinearLayout.LayoutParams(0, -2, 1f))
            setPadding(0, dp(6), 0, 0)
            setOnClickListener { startActivity(Intent(context, GuideActivity::class.java)) }
        }
        addView(warnBox)
        eulaBox = context.card(p).apply {
            addView(label("서버를 시작하려면 Minecraft EULA(https://aka.ms/MinecraftEULA)에 동의해야 합니다.", 14f, p.ink))
            addView(Button(context).apply { text = "EULA에 동의합니다"; setOnClickListener { Settings.acceptEula(context); refresh() } })
        }
        addView(eulaBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        firstBox = context.card(p).apply {
            addView(label("아직 서버가 없습니다", 16f, p.ink, bold = true))
            addView(label("아래 [시작]을 누르면 Paper 최신 안정 버전으로 '기본 서버'를 만들어 바로 켭니다. 다른 종류(모드 서버 등)를 원하면 직접 만드세요.", 14f, p.ink))
            addView(Button(context).apply { text = "종류·버전 직접 고르기"; setOnClickListener { startActivity(Intent(context, ServerEditActivity::class.java)) } })
        }
        addView(firstBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val ctl = LinearLayout(context)
        startBtn = Button(context).apply { text = "시작"; setOnClickListener { startServer() } }
        stopBtn = Button(context).apply { text = "정지"; setOnClickListener { mgr.stop() } }
        restartBtn = Button(context).apply { text = "재시작"; setOnClickListener { mgr.restart()?.let { toast(it) } } }
        listOf(startBtn, stopBtn, restartBtn).forEach { ctl.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        addView(ctl, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        settingsBtn = Button(context).apply { text = "게임 설정 · 플레이어"; setOnClickListener { openGameSettings() } }
        addView(settingsBtn, LinearLayout.LayoutParams(-1, -2))

        section("접속 주소") {
            lanText = label("", 15f, p.ink).apply { setTextIsSelectable(true) }
            extText = label("", 15f, p.ink).apply { setTextIsSelectable(true) }
            addView(lanText); gap(4); addView(extText)
            addView(buttons("주소 복사" to { copyAddress() }, "외부 주소 복사" to { copyExternal() }))
        }

        sPlayers = Sparkline(context, p).apply { format = { "${it.toInt()}명" } }
        sCpu = Sparkline(context, p).apply { fixedMax = 100f; format = { "${it.toInt()}%" } }
        sMem = Sparkline(context, p).apply { format = { Fmt.mb(it.toLong()) } }
        mRam = Meter(context, p); mDisk = Meter(context, p)
        tPlayers = StatTile(context, p, "접속자").apply { figure(sPlayers, 40) }
        tTps = StatTile(context, p, "TPS (초당 틱)")
        tCpu = StatTile(context, p, "CPU 사용률").apply { figure(sCpu, 40) }
        tMem = StatTile(context, p, "서버 메모리").apply { figure(sMem, 40) }
        tUptime = StatTile(context, p, "가동 시간")
        tempDot = Dot(context)
        tTemp = StatTile(context, p, "폰 온도").apply {
            // status = dot (icon) + label text, never the color alone
            removeView(sub)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(tempDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(6) })
                addView(sub)
            })
        }
        tBattery = StatTile(context, p, "배터리")
        tRam = StatTile(context, p, "폰 RAM").apply { figure(mRam, 8) }
        tDisk = StatTile(context, p, "저장공간").apply { figure(mDisk, 8) }
        addView(context.grid(listOf(tPlayers, tTps, tCpu, tMem, tUptime, tTemp, tBattery, tRam, tDisk)),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        planText = label("", 12f, p.ink2).apply { setPadding(dp(4), dp(10), dp(4), 0) }
        addView(planText)
    }

    private fun buildConsolePage(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(4), dp(12), dp(8))
        console = label("", 11f, p.ink).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
        scroll = ScrollView(context).apply { addView(console) }
        val box = context.card(p, pad = 8).apply { addView(scroll, LinearLayout.LayoutParams(-1, -1)) }
        addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        input = EditText(context).apply {
            hint = "명령 (예: list, op 닉네임)"; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> send(); true }
        }
        addView(LinearLayout(context).apply {
            addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(context).apply { text = "전송"; setOnClickListener { send() } })
        })
    }

    private fun buildManagePage() = page {
        section("서버") {
            addView(label("서버를 여러 개 만들 수 있고(각자 폴더·월드), 종류(Paper·Purpur·Folia·Fabric·Forge·NeoForge·바닐라)와 버전을 고를 수 있습니다.", 13f, p.ink2))
            addView(buttons(
                "서버 목록 · 새 서버" to { startActivity(Intent(this@DashboardActivity, ServersActivity::class.java)) },
                "게임 설정" to { openGameSettings() },
            ))
            backupBtn = Button(context).apply { text = "지금 백업"; setOnClickListener { backupNow() } }
            addView(LinearLayout(context).apply {
                addView(backupBtn, LinearLayout.LayoutParams(0, -2, 1f))
                addView(Button(context).apply { text = "파일 열기"; setOnClickListener { openFiles() } }, LinearLayout.LayoutParams(0, -2, 1f))
            })
            addView(label("파일 앱 왼쪽 메뉴의 'ReMC 서버 파일' → servers(서버 폴더) / backups(백업 zip)", 12f, p.ink2))
        }
        section("외부 접속 (playit.gg)") {
            playitInfo = label("", 14f, p.ink).apply { setTextIsSelectable(true) }
            playitBtn = Button(context).apply { setOnClickListener { onPlayitButton() } }
            playitCopy = Button(context).apply { text = "외부 주소 복사"; setOnClickListener { copyExternal() } }
            addView(playitInfo)
            addView(LinearLayout(context).apply {
                addView(playitBtn, LinearLayout.LayoutParams(0, -2, 1f)); addView(playitCopy, LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        section("원격 제어") {
            webSwitch = Switch(context).apply {
                text = "웹 제어판 (같은 Wi-Fi의 PC·폰 브라우저)"; textSize = 15f
                setOnCheckedChangeListener { _, on ->
                    if (on == Settings.webEnabled(context)) return@setOnCheckedChangeListener
                    Settings.setWebEnabled(context, on)
                    if (on) ServerService.sync(context) else { WebPanel.get(context).stop(); ServerService.sync(context) }
                    refresh()
                }
            }
            webInfo = label("", 14f, p.ink).apply { setTextIsSelectable(true) }
            addView(webSwitch); addView(webInfo)
            webButtons = buttons(
                "주소 복사" to { Net.lanAddresses().firstOrNull()?.let { copy("http://$it:${Settings.WEB_PORT}") } ?: toast("Wi-Fi에 연결되어 있지 않습니다") },
                "비밀번호 복사" to { copy(Settings.webPassword(this@DashboardActivity)) },
                "새 비밀번호" to { Settings.newWebPassword(this@DashboardActivity); WebPanel.get(this@DashboardActivity).logoutAll(); refresh(); toast("바꿨습니다. 브라우저에서 다시 로그인하세요") },
            )
            addView(webButtons)
            addView(label("켜 두면 서버가 꺼져 있어도 앱이 대기하며(알림 표시) 브라우저에서 서버를 켤 수 있습니다. 암호화되지 않은 연결이라 공용 Wi-Fi에선 끄세요.", 12f, p.ink2))
            gap(14)
            rconSwitch = Switch(context).apply {
                text = "RCON (원격 콘솔 프로그램용)"; textSize = 15f
                setOnCheckedChangeListener { _, on -> Settings.setRconEnabled(context, on); refresh() }
            }
            rconInfo = label("", 14f, p.ink).apply { setTextIsSelectable(true) }
            addView(rconSwitch); addView(rconInfo)
            rconButtons = buttons(
                "비밀번호 복사" to { copy(rconPassword()) },
                "새 비밀번호" to { Settings.newRconPassword(this@DashboardActivity); refresh(); toast("다음 서버 시작부터 적용됩니다") },
            )
            addView(rconButtons)
            addView(label("mcrcon 같은 RCON 프로그램으로 같은 Wi-Fi에서 명령을 보낼 수 있습니다. 서버를 (다시) 시작해야 적용됩니다.", 12f, p.ink2))
        }
        section("기타") {
            addView(buttons(
                "안내" to { startActivity(Intent(this@DashboardActivity, GuideActivity::class.java)) },
                "진단(JVM 테스트)" to { startActivity(Intent(this@DashboardActivity, MainActivity::class.java)) },
            ))
        }
    }

    // ------------------------------------------------------------------ actions

    private fun startServer() {
        if (Instances.list(this).isEmpty()) return createFirstServer()
        // The service keeps the process + CPU/Wi-Fi locks alive; it stops itself when nothing needs it.
        ServerService.sync(this)
        mgr.start()?.let { toast(it) }   // on failure the service sees STOPPED and stops itself
    }

    /** Fresh install: one tap makes "기본 서버" on Paper's newest stable version and starts it. */
    private fun createFirstServer() {
        if (creatingFirst) return
        creatingFirst = true; refresh()
        toast("Paper 최신 안정 버전을 확인하는 중…")
        thread {
            val r = runCatching {
                Instances.active(this)?.let { return@runCatching it }   // made meanwhile (e.g. the screen was rotated)
                val d = Distros.of(ServerType.PAPER)
                val v = d.recommended(d.versions()) ?: error("받을 수 있는 버전이 없습니다")
                Instances.create(this, "기본 서버", ServerType.PAPER, v, null).also { Instances.setActive(this, it) }
            }
            runOnUiThread {
                creatingFirst = false
                r.fold({ startServer() }, { toast("서버를 만들지 못했습니다: ${it.message} (인터넷 연결을 확인하세요)") })
                refresh()
            }
        }
    }

    private fun openGameSettings() {
        val inst = mgr.current ?: Instances.active(this) ?: return toast("서버를 먼저 만드세요")
        startActivity(Intent(this, GameSettingsActivity::class.java).putExtra("name", inst.name))
    }

    private fun send() {
        val c = input.text.toString().trim()
        if (c.isNotEmpty()) { if (!mgr.sendCommand(c)) toast("서버가 실행 중이 아닙니다") else mgr.log("> $c") }
        input.setText("")
    }

    private fun backupNow() {
        val inst = mgr.current ?: Instances.active(this) ?: return toast("서버가 없습니다")
        if (backingUp) return
        backingUp = true; backupBtn.isEnabled = false
        toast("백업 시작 — 콘솔 탭에서 진행 상황을 볼 수 있습니다")
        thread {
            val msg = runCatching { Backup.create(this, inst, "manual", mgr) { mgr.log(it) }.name }
                .fold({ "백업 완료: $it" }, { "백업 실패: ${it.message}" })
            runOnUiThread { backingUp = false; backupBtn.isEnabled = true; toast(msg) }
        }
    }

    private fun rconPassword(): String {
        val dir = (mgr.current ?: Instances.active(this))?.dir ?: return Settings.rconPassword(this)
        val props = Props.read(dir)
        return props["rcon.password"]?.takeIf { props["enable-rcon"] == "true" && it.isNotEmpty() } ?: Settings.rconPassword(this)
    }

    // ------------------------------------------------------------------ refresh

    private fun refresh() {
        val s = Snapshot.take(this)
        val inst = s.instance
        serverName.text = inst?.name ?: "서버 없음"
        serverLabel.text = (inst?.label ?: "눌러서 서버를 만드세요") + "  ›"
        val (st, col) = when (s.state) {
            State.STOPPED -> "꺼짐" to p.ink2
            State.PREPARING -> "준비 중" to p.warning
            State.STARTING -> "켜는 중" to p.warning
            State.RUNNING -> "실행 중" to p.good
            State.STOPPING -> "끄는 중" to p.warning
        }
        stateText.text = st; stateDot.color = col

        val warns = buildList {
            if (!GuideActivity.batteryOk(this@DashboardActivity)) add("배터리 최적화가 켜져 있어 서버가 꺼질 수 있습니다 (눌러서 해결)")
            if (s.phone.thermal >= 3) add("폰이 뜨겁습니다 (${Metrics.thermalLabel(s.phone.thermal)}). 케이스를 벗기고 그늘에 두세요")
        }
        warnText.text = warns.joinToString("\n"); warnBox.visibility = if (warns.isEmpty()) View.GONE else View.VISIBLE
        eulaBox.visibility = if (s.eula) View.GONE else View.VISIBLE
        firstBox.visibility = if (inst == null) View.VISIBLE else View.GONE
        startBtn.isEnabled = s.state == State.STOPPED && s.eula && !creatingFirst && (inst == null || inst.configured)
        settingsBtn.isEnabled = inst != null
        stopBtn.isEnabled = s.state == State.PREPARING || s.state == State.STARTING || s.state == State.RUNNING
        restartBtn.isEnabled = s.state == State.RUNNING

        lanText.text = if (s.lan.isEmpty()) "같은 Wi-Fi: Wi-Fi에 연결되어 있지 않습니다" else mono("같은 Wi-Fi: ", s.lan.joinToString("\n"))
        extText.text = s.external?.let { mono("외부: ", it) } ?: ("외부: " + if (playit.isLinked()) "서버가 켜지면 표시" else "설정 안 됨 (관리 탭)")

        val hist = s.history
        val pl = s.players
        tPlayers.value.text = pl?.let { "${it.online} / ${it.max}" } ?: "—"
        tPlayers.sub.text = pl?.let { if (it.names.isEmpty()) "아무도 없음" else it.names.joinToString(", ") } ?: "서버가 켜지면 표시"
        val times = hist.map { it.t }
        sPlayers.set(times, hist.map { it.players.toFloat() })
        tTps.value.text = s.tps?.let { "%.1f".format(it) } ?: "—"
        tTps.sub.text = s.tps?.let { if (it >= 18) "정상 (20이 최대)" else "렉 있음 (20이 정상)" } ?: when {
            inst?.type != ServerType.PAPER && inst?.type != ServerType.PURPUR -> "Paper·Purpur 에서만 표시"
            s.state == State.RUNNING -> "측정 중…"
            else -> "서버가 켜지면 표시"
        }
        val on = s.state != State.STOPPED
        tCpu.value.text = if (on) "${s.cpu.toInt()}%" else "—"
        tCpu.sub.text = "폰 전체 ${s.cores}코어 기준"
        sCpu.set(times, hist.map { it.cpu })
        tMem.value.text = if (s.rssMb > 0) Fmt.mb(s.rssMb.toLong()) else "—"
        tMem.sub.text = "자바 힙 최대 ${Fmt.mb(s.heapMb.toLong())}"
        sMem.set(times, hist.map { it.rssMb.toFloat() })
        tUptime.value.text = s.uptimeSec?.let { Fmt.duration(it) } ?: "—"
        tUptime.sub.text = inst?.type?.label ?: ""
        val ph = s.phone
        tTemp.value.text = ph.tempC?.let { "%.1f°C".format(it) } ?: "—"
        tTemp.sub.text = "발열: ${Metrics.thermalLabel(ph.thermal)}"
        tempDot.color = when { ph.thermal <= 1 -> p.good; ph.thermal == 2 -> p.warning; ph.thermal == 3 -> p.serious; else -> p.critical }
        tBattery.value.text = if (ph.battery >= 0) "${ph.battery}%" else "—"
        tBattery.sub.text = if (ph.charging) "충전 중" else "충전기 연결 안 됨"
        val ramKnown = ph.ramTotalMb > 0
        tRam.value.text = if (ramKnown) "여유 ${Fmt.mb(ph.ramAvailMb.toLong())}" else "—"
        tRam.sub.text = if (ramKnown) "전체 ${Fmt.mb(ph.ramTotalMb.toLong())}" else ""
        mRam.fraction = if (ramKnown) 1f - ph.ramAvailMb.toFloat() / ph.ramTotalMb else 0f
        tDisk.value.text = if (ph.storageFreeMb >= 0) "여유 ${Fmt.mb(ph.storageFreeMb)}" else "—"
        val folderMb = s.folderBytes?.let { it / 1048576 }
        tDisk.sub.text = folderMb?.let { "이 서버 폴더 ${Fmt.mb(it)}" } ?: ""
        mDisk.fraction = if (folderMb != null && ph.storageFreeMb > 0) folderMb.toFloat() / (folderMb + ph.storageFreeMb) else 0f
        if (n % 10 == 0) planText.text = Tuning.plan(Tuning.totalRamMb(this)).label
        n++

        val (next, lines) = mgr.console.read(since)
        since = next
        if (lines.isNotEmpty()) {
            val atBottom = scroll.scrollY + scroll.height >= console.height - 40
            console.append(lines.joinToString("\n", postfix = "\n"))
            if (console.length() > 200_000) console.text = console.text.takeLast(150_000)
            if (atBottom || tab != 1) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        updatePlayit()
        val web = WebPanel.get(this)
        if (webSwitch.isChecked != Settings.webEnabled(this)) webSwitch.isChecked = Settings.webEnabled(this)
        webInfo.text = when {
            !Settings.webEnabled(this) -> "꺼짐"
            web.error != null -> web.error
            !web.running -> "시작 중…"
            s.lan.isEmpty() -> "Wi-Fi에 연결되면 주소가 표시됩니다\n비밀번호: ${Settings.webPassword(this)}"
            else -> Net.lanAddresses().joinToString("\n") { "http://$it:${Settings.WEB_PORT}" } + "\n비밀번호: ${Settings.webPassword(this)}"
        }
        webButtons.visibility = if (Settings.webEnabled(this)) View.VISIBLE else View.GONE
        rconButtons.visibility = if (Settings.rconEnabled(this)) View.VISIBLE else View.GONE
        if (rconSwitch.isChecked != Settings.rconEnabled(this)) rconSwitch.isChecked = Settings.rconEnabled(this)
        rconInfo.text = if (Settings.rconEnabled(this))
            "포트 ${Settings.RCON_PORT} · 비밀번호: ${rconPassword()}" + (Net.lanAddresses().firstOrNull()?.let { "\n주소: $it:${Settings.RCON_PORT}" } ?: "")
        else "꺼짐"
    }

    private fun updatePlayit() {
        val st = playit.state
        val head = when (st) {
            PlayitState.NOT_LINKED -> "설정 안 됨 — 공유기 설정 없이 다른 네트워크의 친구도 접속할 수 있습니다."
            PlayitState.WAITING_APPROVAL -> "승인 대기 중…"
            PlayitState.LINKED -> "playit 연결됨 (서버를 시작하면 주소가 나타납니다)"
            PlayitState.STARTING -> "시작 중…"
            PlayitState.ONLINE -> "외부 접속 주소:"
            PlayitState.ERROR -> "문제 발생"
        }
        playitInfo.text = listOfNotNull(head, playit.address, playit.message.takeIf { it.isNotEmpty() }).joinToString("\n")
        playitBtn.text = when (st) {
            PlayitState.NOT_LINKED -> "외부 접속 설정"
            PlayitState.WAITING_APPROVAL -> "승인 링크 열기"
            else -> "playit 연결 해제"
        }
        playitCopy.visibility = if (playit.address != null) View.VISIBLE else View.GONE
    }

    private fun onPlayitButton() {
        when (playit.state) {
            PlayitState.NOT_LINKED -> { playit.startLink(); ui.postDelayed({ openClaimLink() }, 600) }
            PlayitState.WAITING_APPROVAL -> openClaimLink()
            else -> AlertDialog.Builder(this)
                .setMessage("playit 계정 연결을 해제할까요? (playit.gg 계정의 터널은 그대로 남습니다)")
                .setPositiveButton("해제") { _, _ -> playit.unlink() }
                .setNegativeButton("취소", null).show()
        }
    }

    private fun openClaimLink() {
        val url = playit.claimUrl ?: return
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { toast("브라우저를 열 수 없습니다: $url") }
    }

    private fun copy(s: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ReMC", s))
        toast("복사됨: $s")
    }

    private fun copyExternal() = playit.address?.let { copy(it) } ?: toast("외부 주소가 아직 없습니다")

    private fun copyAddress() {
        val inst = mgr.current ?: Instances.active(this)
        val port = inst?.let { Props.port(it.dir) } ?: 25565
        val a = Net.lanAddresses().firstOrNull() ?: return toast("Wi-Fi에 연결되어 있지 않습니다")
        copy("$a:$port")
    }

    /** Opens the system file app on the provider root. Falls back to a hint if no app handles it. */
    private fun openFiles() {
        val uri = DocumentsContract.buildRootUri(ServerDocumentsProvider.AUTHORITY, ServerDocumentsProvider.ROOT_ID)
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "vnd.android.document/root")) }
        catch (_: Exception) { toast("파일 앱을 열고 왼쪽 메뉴의 'ReMC 서버 파일'을 선택하세요") }
    }

    /** "label: value" with only the address in monospace (Korean text in a monospace font looks broken). */
    private fun mono(prefix: String, value: String): CharSequence = android.text.SpannableString(prefix + value).apply {
        setSpan(android.text.style.TypefaceSpan("monospace"), prefix.length, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
