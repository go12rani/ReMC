package dev.remc.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.remc.app.server.GameSettings
import dev.remc.app.server.GameSettings.Kind
import dev.remc.app.server.GameSettings.PlayerAction
import dev.remc.app.server.Instance
import dev.remc.app.server.Instances
import dev.remc.app.server.ServerManager
import dev.remc.app.server.State
import dev.remc.app.server.Tuning
import dev.remc.app.ui.Palette
import dev.remc.app.ui.card
import dev.remc.app.ui.dp
import dev.remc.app.ui.label

/**
 * "게임 설정": the server.properties keys people change (difficulty, game mode, max players, whitelist, …) as switches
 * and lists, plus player management (OP / whitelist / kick / ban) through console commands while the server runs.
 */
class GameSettingsActivity : Activity() {
    private lateinit var p: Palette
    private lateinit var inst: Instance
    private val mgr by lazy { ServerManager.get(this) }
    private val tuned by lazy { Tuning.plan(Tuning.totalRamMb(this)).properties }
    private val ui = Handler(Looper.getMainLooper())

    private val getters = LinkedHashMap<String, () -> String>()
    private val inputs = HashMap<String, EditText>()
    private val fieldSection = HashMap<String, LinearLayout>()
    private var initial: Map<String, String> = emptyMap()
    private lateinit var banner: TextView
    private lateinit var saveBtn: Button
    private lateinit var restartBtn: Button
    private lateinit var changesText: TextView
    private lateinit var players: LinearLayout

    private val running get() = mgr.state != State.STOPPED && mgr.current?.dir == inst.dir

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Palette.of(this)
        inst = intent.getStringExtra("name")?.let { Instances.find(this, it) } ?: Instances.active(this) ?: return finish()
        initial = GameSettings.current(inst.dir, tuned)
        val auto = GameSettings.automatic(inst.dir, tuned)

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), dp(24)) }
        body.addView(label("게임 설정", 22f, p.ink, bold = true))
        body.addView(label("${inst.name} · ${inst.label}", 13f, p.ink2))
        banner = label("", 14f, p.ink).apply { setPadding(0, dp(8), 0, 0) }
        body.addView(banner)

        // Most-used first: 기본 · 접속 · 플레이어 open; the world tuning and new-world-only keys folded.
        fun group(g: String, folded: Boolean) = section(g, folded) {
            if (g == GameSettings.G_NEW) addView(label("이미 만들어진 월드에는 적용되지 않습니다. 새 월드가 필요하면 서버를 새로 만드세요.", 13f, p.ink2).apply { setPadding(0, 0, 0, dp(4)) })
            GameSettings.FIELDS.filter { it.group == g }.forEach { f -> addView(row(f, f.key in auto)); fieldSection[f.key] = this }
        }
        body.addView(group(GameSettings.G_BASIC, false))
        body.addView(group(GameSettings.G_ACCESS, false))
        players = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(section("플레이어", false) { addView(players) })
        body.addView(group(GameSettings.G_WORLD, true))
        body.addView(group(GameSettings.G_NEW, true))

        saveBtn = Button(this).apply { text = "저장"; setOnClickListener { save() } }
        restartBtn = Button(this).apply { text = "다시 시작해서 적용"; setOnClickListener { restartNow() } }
        changesText = label("", 13f, p.ink2)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.surface)
            setPadding(dp(16), dp(8), dp(16), dp(10))
            addView(changesText)
            addView(LinearLayout(context).apply {
                addView(saveBtn, LinearLayout.LayoutParams(0, -2, 1f))
                addView(restartBtn, LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.page)
            addView(ScrollView(context).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(View(context).apply { setBackgroundColor(p.grid) }, LinearLayout.LayoutParams(-1, dp(1)))
            addView(bar)
        })
        updateState()
    }

    /** The server can start, stop or gain players while this screen is open (also from the web panel). */
    private val tick = object : Runnable {
        override fun run() {
            updateState()
            if (playersKey != playersKey()) renderPlayers()
            ui.postDelayed(this, 2000)
        }
    }
    private var playersKey: Any? = null
    private var typedName = ""
    private fun playersKey(): Any {
        val on = running && mgr.state == State.RUNNING
        return listOf(on, if (on) mgr.metrics.status?.names.orEmpty() else null) + PLAYER_FILES.map { GameSettings.names(inst.dir, it) }
    }

    override fun onResume() { super.onResume(); if (::inst.isInitialized) { renderPlayers(); ui.post(tick) } }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }

    /** A card; [folded] ones show only a tappable header ("펼치기") until opened. */
    private fun section(title: String, folded: Boolean, content: LinearLayout.() -> Unit) = card(p).apply {
        val inner = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; content() }
        if (!folded) {
            addView(label(title, 16f, p.ink, bold = true).apply { setPadding(0, 0, 0, dp(2)) })
        } else {
            val hint = label("", 14f, p.accent)
            val head = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(40)
                addView(label(title, 16f, p.ink, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                addView(hint)
            }
            fun show(open: Boolean) { inner.visibility = if (open) View.VISIBLE else View.GONE; hint.text = if (open) "접기 ▴" else "펼치기 ▾" }
            show(false)
            head.setOnClickListener { show(inner.visibility != View.VISIBLE) }
            inner.tag = { show(true) }
            addView(head)
        }
        addView(inner)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }

    /** Opens the folded card that holds [key] (so a validation error is visible). */
    @Suppress("UNCHECKED_CAST")
    private fun reveal(key: String) { (fieldSection[key]?.tag as? () -> Unit)?.invoke() }

    private fun row(f: GameSettings.Field, auto: Boolean): View {
        val v = initial.getValue(f.key)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        val title = label(f.label, 15f, p.ink)
        val help = (if (auto) "폰 RAM에 맞춘 자동값입니다. " else "") + f.help
        when (f.kind) {
            Kind.BOOL -> {
                val sw = Switch(this).apply { isChecked = v == "true"; setOnCheckedChangeListener { _, _ -> updateState() } }
                box.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(sw)
                })
                getters[f.key] = { sw.isChecked.toString() }
            }
            Kind.INT -> {
                val e = EditText(this).apply {
                    setText(v); inputType = InputType.TYPE_CLASS_NUMBER; gravity = Gravity.END; setSingleLine()
                    addTextChangedListener(watcher)
                }
                box.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(e, LinearLayout.LayoutParams(dp(96), -2))
                })
                getters[f.key] = { e.text.toString().trim() }; inputs[f.key] = e
            }
            Kind.CHOICE -> {
                val choices = GameSettings.choices(f, v)
                val sp = Spinner(this).apply {
                    adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, choices.map { it.second })
                    setSelection(choices.indexOfFirst { it.first == v }.coerceAtLeast(0))
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(a: AdapterView<*>?, view: View?, pos: Int, id: Long) = updateState()
                        override fun onNothingSelected(a: AdapterView<*>?) {}
                    }
                }
                box.addView(LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(sp)
                })
                getters[f.key] = { choices[sp.selectedItemPosition].first }
            }
            Kind.TEXT -> {
                val e = EditText(this).apply { setText(v); setSingleLine(); hint = f.default.ifEmpty { "비워 두기" }; addTextChangedListener(watcher) }
                box.addView(title); box.addView(e)
                getters[f.key] = { e.text.toString() }; inputs[f.key] = e
            }
        }
        if (help.isNotBlank()) box.addView(label(help, 13f, p.ink2))
        return box
    }

    private val watcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable?) = updateState()
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    }

    private fun values() = getters.mapValues { it.value() }
    private fun changed() = values().filter { (k, v) -> initial[k] != v }

    private fun updateState() {
        if (!::saveBtn.isInitialized) return
        val n = changed().size
        saveBtn.isEnabled = n > 0
        val pending = GameSettings.waitsForRestart(inst.dir)
        restartBtn.visibility = if (running && pending) View.VISIBLE else View.GONE
        changesText.text = when {
            n > 0 -> "바뀐 설정 ${n}개 — 저장을 누르세요"
            running && pending -> "저장한 설정이 다시 시작하면 적용됩니다"
            else -> "바꾸고 싶은 항목을 고친 뒤 저장하세요"
        }
        banner.text = when {
            running -> "서버가 실행 중입니다. 난이도·화이트리스트·게임 모드는 바로 적용되고, 나머지는 다시 시작하면 적용됩니다."
            else -> "저장하면 다음에 서버를 켤 때 적용됩니다."
        }
    }

    private fun save() {
        val vals = changed()
        GameSettings.invalid(inst.dir, vals, tuned)?.let { (k, msg) ->
            reveal(k)
            inputs[k]?.let { it.error = msg; it.requestFocus() }
            return toast(msg)
        }
        val r = try {
            GameSettings.save(inst.dir, vals, running, tuned) { mgr.sendCommand(it) }
        } catch (e: Exception) { return toast(e.message ?: "저장 실패") }
        initial = GameSettings.current(inst.dir, tuned)
        updateState()
        val live = if (r.appliedLive.isNotEmpty()) " (${r.appliedLive.joinToString()} 바로 적용)" else ""
        if (r.needsRestart) {
            AlertDialog.Builder(this)
                .setTitle("저장했습니다$live")
                .setMessage("나머지 설정은 서버를 다시 시작해야 적용됩니다. 지금 다시 시작할까요? 접속 중인 사람은 잠깐 끊깁니다.")
                .setPositiveButton("지금 다시 시작") { _, _ -> restartNow() }
                .setNegativeButton("나중에", null)
                .show()
        } else toast("저장했습니다$live")
    }

    private fun restartNow() {
        mgr.restart()?.let { toast(it) } ?: toast("다시 시작합니다")
        updateState()
    }

    // ---- players ----

    private fun renderPlayers() {
        playersKey = playersKey()
        players.removeAllViews()
        val on = running && mgr.state == State.RUNNING
        val online = if (on) mgr.metrics.status?.names.orEmpty() else emptyList()
        players.addView(label(if (on) "이름을 누르면 할 일을 고를 수 있습니다." else "서버가 켜져 있을 때 바꿀 수 있습니다. 지금은 목록만 보여 줍니다.", 13f, p.ink2))
        list("지금 접속 중", if (on) online else null, listOf(PlayerAction.OP, PlayerAction.WL_ADD, PlayerAction.KICK, PlayerAction.BAN), on)
        list("관리자 (OP)", GameSettings.names(inst.dir, "ops.json"), listOf(PlayerAction.DEOP), on)
        list("화이트리스트", GameSettings.names(inst.dir, "whitelist.json"), listOf(PlayerAction.WL_REMOVE, PlayerAction.OP), on)
        list("차단됨", GameSettings.names(inst.dir, "banned-players.json"), listOf(PlayerAction.PARDON), on)

        val name = EditText(this).apply { setSingleLine(); hint = "플레이어 이름 (영문·숫자·_)"; isEnabled = on
            setText(typedName)   // a re-render must not eat a half-typed name
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { typedName = s.toString() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val go = Button(this).apply {
            text = "할 일 고르기"; isEnabled = on
            setOnClickListener {
                val n = name.text.toString().trim()
                if (!GameSettings.NAME.matches(n)) return@setOnClickListener toast("마인크래프트 이름은 영문·숫자·_ 16자까지입니다")
                pick(n, PlayerAction.entries)
            }
        }
        players.addView(label("이름으로 추가", 14f, p.ink, bold = true).apply { setPadding(0, dp(12), 0, 0) })
        players.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(name, LinearLayout.LayoutParams(0, -2, 1f)); addView(go)
        })
    }

    private fun list(title: String, names: List<String>?, actions: List<PlayerAction>, on: Boolean) {
        players.addView(label(title, 14f, p.ink, bold = true).apply { setPadding(0, dp(12), 0, dp(2)) })
        if (names == null) { players.addView(label("서버가 꺼져 있습니다", 14f, p.ink2)); return }
        if (names.isEmpty()) { players.addView(label("없음", 14f, p.ink2)); return }
        names.forEach { n ->
            players.addView(label("$n  ›", 16f, if (on) p.accent else p.ink).apply {
                setPadding(0, dp(6), 0, dp(6))
                if (on) setOnClickListener { pick(n, actions) }
            })
        }
    }

    private fun pick(name: String, actions: List<PlayerAction>) {
        AlertDialog.Builder(this).setTitle(name)
            .setItems(actions.map { it.label }.toTypedArray()) { _, i ->
                val a = actions[i]
                val run = {
                    val cmd = a.cmd.format(name)
                    if (mgr.sendCommand(cmd)) { toast("보냈습니다: $cmd"); ui.postDelayed({ renderPlayers() }, 1500) } else toast("서버가 실행 중이 아닙니다")
                }
                if (a == PlayerAction.BAN || a == PlayerAction.OP) AlertDialog.Builder(this)
                    .setMessage(if (a == PlayerAction.BAN) "$name 을(를) 차단할까요?" else "$name 에게 관리자 권한(모든 명령)을 줄까요?")
                    .setPositiveButton("예") { _, _ -> run() }.setNegativeButton("아니요", null).show()
                else run()
            }.setNegativeButton("닫기", null).show()
    }

    private companion object { val PLAYER_FILES = listOf("ops.json", "whitelist.json", "banned-players.json") }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
