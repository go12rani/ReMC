package dev.remc.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import dev.remc.app.server.BUNDLED_JAVA
import dev.remc.app.server.Backup
import dev.remc.app.server.Distros
import dev.remc.app.server.GameVersion
import dev.remc.app.server.Instance
import dev.remc.app.server.Instances
import dev.remc.app.server.LoaderVersion
import dev.remc.app.server.ServerManager
import dev.remc.app.server.ServerType
import dev.remc.app.server.State
import dev.remc.app.server.Versions
import dev.remc.app.ui.Palette
import dev.remc.app.ui.card
import dev.remc.app.ui.dp
import dev.remc.app.ui.label
import kotlin.concurrent.thread

/** Create a server, or change an existing one's type / version / name (with an automatic world backup before changes). */
class ServerEditActivity : Activity() {
    private var orig: Instance? = null
    private lateinit var p: Palette
    private lateinit var nameEdit: EditText
    private lateinit var versionSpinner: Spinner
    private lateinit var versionStatus: TextView
    private lateinit var loaderBox: LinearLayout
    private lateinit var loaderTitle: TextView
    private lateinit var loaderSpinner: Spinner
    private lateinit var info: TextView
    private lateinit var saveBtn: Button
    private var type = ServerType.PAPER
    private var versions: List<GameVersion> = emptyList()
    private var loaders: List<LoaderVersion> = emptyList()
    private var artifactNote = ""
    private var gen = 0
    private val mgr by lazy { ServerManager.get(this) }

    private val version get() = versions.getOrNull(versionSpinner.selectedItemPosition)
    private val loader get() = if (type.loaderLabel == null) null else loaders.getOrNull(loaderSpinner.selectedItemPosition)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Palette.of(this)
        orig = intent.getStringExtra("name")?.let { Instances.find(this, it) }
        type = orig?.type ?: ServerType.PAPER
        val o = orig

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), dp(24)) }
        root.addView(label(if (o == null) "새 서버" else "종류·버전", 22f, p.ink, bold = true))
        if (o != null && running(o)) root.addView(label("이 서버는 실행 중입니다. 정지한 뒤에 바꿀 수 있습니다.", 14f, p.ink).apply { setPadding(0, dp(6), 0, 0) })

        root.addView(section("이름 (폴더 이름)") {
            nameEdit = EditText(context).apply { setSingleLine(); setText(o?.name ?: ""); hint = "예: 친구들 서버" }
            addView(nameEdit)
        })
        root.addView(section("서버 종류") {
            val group = RadioGroup(context)
            ServerType.entries.forEach { t ->
                group.addView(RadioButton(context).apply {
                    id = View.generateViewId(); text = "${t.label} — ${t.desc}"; tag = t; isChecked = t == type
                    setPadding(paddingLeft, dp(6), paddingRight, dp(6))
                })
            }
            group.setOnCheckedChangeListener { g, id -> (g.findViewById<RadioButton>(id)?.tag as? ServerType)?.let { if (it != type) selectType(it) } }
            addView(group)
        })
        root.addView(section("버전") {
            versionSpinner = Spinner(context)
            versionStatus = label("", 13f, p.ink2)
            addView(versionSpinner); addView(versionStatus)
            loaderTitle = label("", 15f, p.ink, bold = true).apply { setPadding(0, dp(12), 0, dp(4)) }
            loaderSpinner = Spinner(context)
            loaderBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(loaderTitle); addView(loaderSpinner) }
            addView(loaderBox)
        })
        info = label("", 14f, p.ink)
        root.addView(section("확인할 점") { addView(info) })
        saveBtn = Button(this).apply { text = if (o == null) "만들기" else "저장"; setOnClickListener { save() } }
        root.addView(saveBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        if (o != null) root.addView(section("관리") {
            addView(label("현재 설치: ${o.label}", 13f, p.ink2))
            addView(Button(context).apply {
                text = "다시 설치 (최신 빌드 받기)"
                setOnClickListener {
                    if (running(o)) return@setOnClickListener toast("서버를 먼저 정지하세요")
                    Instances.clearInstalled(o); toast("다음에 시작할 때 새로 내려받습니다")
                }
            })
            addView(Button(context).apply { text = "지금 백업"; setOnClickListener { backup(o) } })
            addView(Button(context).apply { text = "서버 삭제"; setOnClickListener { delete(o) } })
        })

        setContentView(ScrollView(this).apply { setBackgroundColor(p.page); addView(root) })

        versionSpinner.onItemSelectedListener = listener { onVersionSelected() }
        loaderSpinner.onItemSelectedListener = listener { resolveInfo() }
        selectType(type)
    }

    private fun running(i: Instance) = mgr.state != State.STOPPED && mgr.current?.dir == i.dir

    private fun section(title: String, body: LinearLayout.() -> Unit) = card(p).apply {
        addView(label(title, 15f, p.ink, bold = true).apply { setPadding(0, 0, 0, dp(4)) })
        body()
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }

    private fun listener(f: () -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) = f()
        override fun onNothingSelected(a: AdapterView<*>?) {}
    }

    private fun adapter(items: List<String>) = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)

    /** Runs [work] off the main thread and delivers the result only if nothing newer was requested meanwhile. */
    private fun <T> async(work: () -> T, done: (Result<T>) -> Unit) {
        val g = ++gen
        thread { val r = runCatching(work); runOnUiThread { if (g == gen && !isDestroyed) done(r) } }
    }

    private fun selectType(t: ServerType) {
        type = t
        versions = emptyList(); loaders = emptyList(); artifactNote = ""
        versionSpinner.adapter = adapter(emptyList())
        versionStatus.text = "${t.label} 버전 목록 불러오는 중…"
        loaderBox.visibility = if (t.loaderLabel != null) View.VISIBLE else View.GONE
        loaderTitle.text = "${t.loaderLabel ?: ""} 버전"
        updateInfo()
        async({ val d = Distros.of(t); val vs = d.versions(); vs to d.recommended(vs) }) { r ->
            val cur = orig?.takeIf { it.type == t }?.version
            r.onFailure {
                // offline: still allow renaming (and keep the version that is already set)
                if (cur != null) { versions = listOf(GameVersion(cur, "현재")); versionSpinner.adapter = adapter(listOf("$cur · 현재")); onVersionSelected() }
                versionStatus.text = "목록을 불러오지 못했습니다 (인터넷 연결 확인): ${it.message}"
            }
            r.onSuccess { (list, rec) ->
                // a version that left the list must not silently turn into the newest one
                val vs = if (cur == null || list.any { it.id == cur }) list else listOf(GameVersion(cur, "현재")) + list
                versions = vs
                versionSpinner.adapter = adapter(vs.map { v ->
                    listOfNotNull(v.id, v.note.ifEmpty { null }, if (v.id == rec) "권장" else null,
                        (v.javaMin ?: 0).takeIf { it > BUNDLED_JAVA }?.let { "실행 불가" }).joinToString(" · ")
                })
                val want = cur ?: rec
                versionSpinner.setSelection(vs.indexOfFirst { it.id == want }.coerceAtLeast(0))
                versionStatus.text = "${vs.size}개 버전" + (rec?.let { " · 권장 $it" } ?: "")
                onVersionSelected()
            }
        }
    }

    private fun onVersionSelected() {
        val v = version ?: return
        artifactNote = ""
        if (type.loaderLabel == null) { resolveInfo(); return }
        loaders = emptyList(); loaderSpinner.adapter = adapter(listOf("불러오는 중…"))
        updateInfo()
        val t = type
        async({ val d = Distros.of(t); val ls = d.loaders(v.id); ls to d.recommendedLoader(v.id, ls) }) { r ->
            val cur = orig?.takeIf { it.type == t && it.version == v.id }?.loader
            r.onFailure {
                if (cur != null) { loaders = listOf(LoaderVersion(cur, "현재")); loaderSpinner.adapter = adapter(listOf("$cur · 현재")); updateInfo() }
                else loaderSpinner.adapter = adapter(listOf("불러오지 못함: ${it.message}"))
            }
            r.onSuccess { (list, rec) ->
                val ls = if (cur == null || list.any { it.id == cur }) list else listOf(LoaderVersion(cur, "현재")) + list
                loaders = ls
                if (ls.isEmpty()) { loaderSpinner.adapter = adapter(listOf("이 버전용 ${t.loaderLabel} 이 없습니다")); updateInfo(); return@onSuccess }
                loaderSpinner.adapter = adapter(ls.map { l -> listOfNotNull(l.id, l.note.ifEmpty { null }, if (l.id == rec) "기본" else null).joinToString(" · ") })
                val want = cur ?: rec
                loaderSpinner.setSelection(ls.indexOfFirst { it.id == want }.coerceAtLeast(0))
                resolveInfo()
            }
        }
    }

    /** Looks up the concrete build (e.g. Paper's newest stable build) so the user sees what will be downloaded. */
    private fun resolveInfo() {
        val v = version ?: return
        if (type.loaderLabel != null && loader == null) return
        val t = type; val l = loader?.id
        artifactNote = "확인 중…"; updateInfo()
        async({ Distros.of(t).resolve(v.id, l) }) { r ->
            artifactNote = r.fold({ it.note.ifEmpty { "다운로드 준비됨" } }, { "다운로드 정보를 가져오지 못했습니다: ${it.message}" })
            updateInfo()
        }
    }

    private fun changes(o: Instance): Boolean = o.type != type || o.version != version?.id || o.loader != loader?.id

    private fun warnings(): List<String> {
        val v = version
        val w = ArrayList<String>()
        if (v != null) {
            v.javaMin?.takeIf { it > BUNDLED_JAVA }?.let { w += "이 버전은 Java $it 이상이 필요합니다. ReMC 에는 Java $BUNDLED_JAVA 만 있어 실행할 수 없습니다." }
            if (Versions.isLegacy(v.id)) w += "1.16.5 이하(Java 8 시절) 버전은 ReMC 의 Java $BUNDLED_JAVA 로는 실행되지 않을 수 있습니다."
        }
        when (type) {
            ServerType.FORGE, ServerType.NEOFORGE -> w += "첫 시작 때 설치기를 실행합니다(폰에서 수 분). 모드팩은 RAM 을 많이 써서 4GB 이하 폰에선 버거울 수 있습니다. 모드는 mods 폴더에 넣으세요."
            ServerType.FABRIC -> w += "첫 시작 때 Fabric 이 마인크래프트 서버와 라이브러리를 추가로 내려받습니다. 모드는 mods 폴더에 넣으세요."
            ServerType.FOLIA -> w += "Folia 는 대부분의 Paper 플러그인이 동작하지 않습니다."
            else -> {}
        }
        val o = orig
        if (o != null && o.configured && changes(o) && Backup.hasWorld(o.dir)) {
            val ov = o.version; val nv = v?.id
            if (ov != null && nv != null && Versions.compare(nv, ov) < 0) w += "버전을 낮추면($ov → $nv) 월드가 열리지 않거나 손상될 수 있습니다."
            if (o.type?.paperFamily == true && !type.paperFamily) w += "Paper 계열은 네더·엔드를 world_nether·world_the_end 에 따로 저장합니다. 이 종류로 바꾸면 네더·엔드가 새로 생성됩니다(백업에는 남아 있음)."
            if (o.type?.modded == true && o.type != type) w += "모드로 추가된 블록·아이템은 사라집니다."
            w += "바꾸기 전에 월드를 자동으로 백업합니다 (backups 폴더)."
        }
        return w
    }

    private fun updateInfo() {
        val lines = ArrayList<String>()
        if (artifactNote.isNotEmpty()) lines += "• $artifactNote"
        warnings().forEach { lines += "• $it" }
        info.text = lines.joinToString("\n").ifEmpty { "• 버전을 고르세요" }
        val o = orig
        saveBtn.isEnabled = version != null && (type.loaderLabel == null || loader != null) &&
            (version?.javaMin ?: 0) <= BUNDLED_JAVA && (o == null || !running(o))
    }

    private fun save() {
        val v = version ?: return
        val l = loader?.id
        val wanted = nameEdit.text.toString().trim()
        val o = orig
        if (o == null) {
            val i = Instances.create(this, wanted.ifEmpty { "${type.label} ${v.id}" }, type, v.id, l)
            Instances.setActive(this, i)
            toast("'${i.name}' 을 만들었습니다. 시작하면 내려받습니다")
            finish(); return
        }
        if (running(o)) return toast("서버를 먼저 정지하세요")
        val changed = changes(o)
        val doIt = {
            val dlg = AlertDialog.Builder(this).setMessage(if (changed && Backup.hasWorld(o.dir)) "월드 백업 중…" else "저장 중…").setCancelable(false).show()
            thread {
                val r = runCatching {
                    var i: Instance = o
                    if (changed && Backup.hasWorld(i.dir)) Backup.create(this, i, "auto", null) { mgr.log(it) }
                    if (changed) i = Instances.configure(i, type, v.id, l)
                    if (wanted.isNotEmpty() && wanted != i.name) i = Instances.rename(this, i, wanted)
                    i
                }
                runOnUiThread {
                    dlg.dismiss()
                    r.fold({ toast(if (changed) "저장했습니다. 다음 시작 때 ${it.label} 을 설치합니다" else "저장했습니다"); finish() }, { toast("실패: ${it.message}") })
                }
            }
        }
        val w = warnings().filter { !it.startsWith("바꾸기 전에") }
        if (changed && Backup.hasWorld(o.dir) && w.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("월드에 영향이 있을 수 있습니다")
                .setMessage(w.joinToString("\n\n") + "\n\n바꾸기 전에 월드를 자동으로 백업합니다.")
                .setPositiveButton("백업하고 바꾸기") { _, _ -> doIt() }.setNegativeButton("취소", null).show()
        } else doIt()
    }

    private fun backup(o: Instance) {
        toast("백업 시작")
        thread {
            val msg = runCatching { Backup.create(this, o, "manual", mgr) { mgr.log(it) }.name }.fold({ "백업 완료: $it" }, { "백업 실패: ${it.message}" })
            runOnUiThread { toast(msg) }
        }
    }

    private fun delete(o: Instance) {
        if (running(o)) return toast("서버를 먼저 정지하세요")
        AlertDialog.Builder(this).setTitle("'${o.name}' 삭제")
            .setMessage("서버 폴더(월드·플러그인·모드 포함)를 지웁니다. 되돌릴 수 없습니다.\n이미 만든 백업은 backups 폴더에 남습니다.")
            .setPositiveButton("삭제") { _, _ ->
                runCatching { Instances.delete(this, o) }.onFailure { toast("삭제 실패: ${it.message}") }
                finish()
            }.setNegativeButton("취소", null).show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
