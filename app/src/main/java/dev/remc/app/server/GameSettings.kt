package dev.remc.app.server

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Properties

/**
 * The server.properties keys people actually change, with Korean labels, so they never have to edit the file. Shared by
 * the native screen and the LAN web panel.
 *
 * Saving while the server runs: the running server keeps its own copy of the properties and rewrites the whole file on
 * some commands (e.g. `/whitelist on`), which would wipe our edit. So edits made while it runs are also kept in
 * remc-pending.properties and applied again right before the next start ([applyPending]).
 */
object GameSettings {
    enum class Kind { TEXT, BOOL, INT, CHOICE }

    data class Field(
        val key: String, val label: String, val kind: Kind, val default: String,
        val group: String, val help: String = "",
        val choices: List<Pair<String, String>> = emptyList(),   // value to label
        val min: Int = 0, val max: Int = 0, val maxLen: Int = 0,
        /** Applied immediately with this console command while running (value substituted for %s). */
        val live: String? = null,
    )

    const val G_BASIC = "기본"; const val G_ACCESS = "접속"; const val G_WORLD = "월드"; const val G_NEW = "새 월드를 만들 때만"

    val FIELDS = listOf(
        Field("motd", "서버 설명", Kind.TEXT, "A Minecraft Server", G_BASIC, "멀티플레이 목록에서 서버 이름 아래에 보이는 글", maxLen = 120),
        Field("gamemode", "게임 모드", Kind.CHOICE, "survival", G_BASIC, "처음 들어오는 사람에게 적용됩니다",
            listOf("survival" to "서바이벌", "creative" to "크리에이티브", "adventure" to "모험", "spectator" to "관전"), live = "defaultgamemode %s"),
        Field("force-gamemode", "들어올 때마다 위 게임 모드로", Kind.BOOL, "false", G_BASIC, "켜면 이미 플레이했던 사람도 접속할 때 바뀝니다"),
        Field("difficulty", "난이도", Kind.CHOICE, "easy", G_BASIC, "",
            listOf("peaceful" to "평화로움", "easy" to "쉬움", "normal" to "보통", "hard" to "어려움"), live = "difficulty %s"),
        Field("pvp", "PvP (플레이어끼리 공격)", Kind.BOOL, "true", G_BASIC),
        Field("max-players", "최대 인원", Kind.INT, "20", G_BASIC, "폰이 버틸 수 있는 인원은 상태 탭의 권장 인원을 참고하세요", min = 1, max = 100),
        Field("white-list", "화이트리스트", Kind.BOOL, "false", G_ACCESS, "켜면 명단에 있는 사람만 들어올 수 있습니다 (명단은 아래 '플레이어')", live = "whitelist %s"),
        Field("online-mode", "정품 인증", Kind.BOOL, "true", G_ACCESS, "끄면 정품이 아닌 계정도 들어오지만, 누구나 다른 사람 이름으로 들어올 수 있습니다"),
        Field("server-port", "포트", Kind.INT, "25565", G_ACCESS, "보통은 바꿀 필요 없습니다. 바꾸면 접속 주소도 바뀝니다", min = 1024, max = 65535),
        Field("view-distance", "시야 거리 (청크)", Kind.INT, "10", G_WORLD, "클수록 멀리 보이지만 폰이 힘듭니다", min = 3, max = 32),
        Field("simulation-distance", "시뮬레이션 거리 (청크)", Kind.INT, "10", G_WORLD, "이 거리 안에서만 작물이 자라고 몹이 움직입니다", min = 3, max = 32),
        Field("spawn-protection", "스폰 보호 반경 (블록)", Kind.INT, "16", G_WORLD, "관리자(OP)가 아니면 스폰 근처를 부수지 못합니다. 0 = 끔", min = 0, max = 256),
        Field("allow-nether", "네더 허용", Kind.BOOL, "true", G_WORLD),
        Field("allow-flight", "비행 허용", Kind.BOOL, "false", G_WORLD, "비행 모드·플러그인을 쓸 때 켜세요 (끄면 공중에 떠 있으면 강퇴)"),
        Field("enable-command-block", "명령 블록", Kind.BOOL, "false", G_WORLD),
        Field("hardcore", "하드코어", Kind.BOOL, "false", G_NEW, "죽으면 관전 모드가 됩니다"),
        Field("level-seed", "시드", Kind.TEXT, "", G_NEW, "비우면 무작위", maxLen = 64),
        Field("level-type", "월드 종류", Kind.CHOICE, "minecraft:normal", G_NEW, "",
            listOf("minecraft:normal" to "기본", "minecraft:flat" to "평지", "minecraft:large_biomes" to "큰 생물 군계", "minecraft:amplified" to "증폭")),
    )
    val GROUPS = listOf(G_BASIC, G_ACCESS, G_WORLD, G_NEW)
    private val byKey = FIELDS.associateBy { it.key }
    fun field(key: String) = byKey[key]

    private fun pendingFile(dir: File) = File(dir, "remc-pending.properties")
    fun pending(dir: File): Map<String, String> = Props.readFile(pendingFile(dir))

    /** What the screen shows: pending edit > file > value ReMC will write at launch > Minecraft default. */
    fun current(dir: File, tuned: Map<String, String> = emptyMap()): Map<String, String> {
        val file = Props.read(dir)
        val pend = pending(dir)
        return FIELDS.associate { f ->
            val v = pend[f.key] ?: file[f.key] ?: tuned[f.key] ?: f.default
            f.key to if (f.kind == Kind.BOOL) (v.trim().lowercase() == "true").toString() else v
        }
    }

    /** Choices for a list, plus the file's own value when it isn't one of ours (older `level-type=default`, mod world types). */
    fun choices(f: Field, value: String): List<Pair<String, String>> =
        if (f.kind != Kind.CHOICE || f.choices.any { it.first == value }) f.choices else f.choices + (value to value.ifEmpty { "(비어 있음)" })

    /** True while a saved edit still waits for a restart (edits a console command already applied don't count). */
    fun waitsForRestart(dir: File): Boolean = pending(dir).keys.any(::needsRestart)
    private fun needsRestart(key: String) = byKey[key]?.live == null && key != "enforce-whitelist"

    /** Keys whose value is chosen by ReMC from the phone's RAM and not changed by the user yet. */
    fun automatic(dir: File, tuned: Map<String, String>): Set<String> {
        val file = Props.read(dir)
        val managed = Props.managed(dir)
        return tuned.keys.filter { k -> k !in pending(dir) && (file[k] == null || managed[k] == file[k]) }.toSet()
    }

    /** Null if OK, else a message for the user. */
    fun validate(key: String, value: String): String? {
        val f = byKey[key] ?: return "알 수 없는 설정: $key"
        return when (f.kind) {
            Kind.BOOL -> if (value != "true" && value != "false") "${f.label}: 켜기/끄기 값이 아닙니다" else null
            Kind.INT -> {
                val n = value.trim().toIntOrNull()
                when {
                    n == null -> "${f.label}: 숫자를 입력하세요"
                    n < f.min || n > f.max -> "${f.label}: ${f.min}~${f.max} 사이로 입력하세요"
                    key == "server-port" && (n == Settings.RCON_PORT || n == Settings.WEB_PORT) -> "포트 $n 은 ReMC 원격 제어가 씁니다. 다른 번호를 고르세요"
                    else -> null
                }
            }
            Kind.CHOICE -> if (f.choices.none { it.first == value }) "${f.label}: 고를 수 없는 값입니다" else null
            Kind.TEXT -> when {
                value.length > f.maxLen -> "${f.label}: ${f.maxLen}자 이하로 입력하세요"
                value.any { it == '\n' || it == '\r' } -> "${f.label}: 한 줄로 입력하세요"
                else -> null
            }
        }
    }

    /**
     * First problem in [values] as (key, message). Unchanged values are never a problem: a hand-edited or imported
     * server.properties may hold something outside our limits, and that must not block saving the other settings.
     */
    fun invalid(dir: File, values: Map<String, String>, tuned: Map<String, String> = emptyMap()): Pair<String, String>? {
        val cur = current(dir, tuned)
        return values.entries.firstNotNullOfOrNull { (k, v) -> if (cur[k] == v) null else validate(k, v)?.let { k to it } }
    }

    data class Result(val saved: Int, val appliedLive: List<String>, val needsRestart: Boolean)

    /**
     * Saves [values] (only keys that differ from [current]). Running: kept as pending + written to the file, and the
     * keys that have a console command are applied right away through [send]. Stopped: written to the file.
     */
    fun save(dir: File, values: Map<String, String>, running: Boolean, tuned: Map<String, String> = emptyMap(), send: (String) -> Boolean = { false }): Result {
        val cur = current(dir, tuned)
        val changed = LinkedHashMap<String, String>()
        invalid(dir, values, tuned)?.let { error(it.second) }
        values.forEach { (k, v) -> val t = if (byKey.getValue(k).kind == Kind.INT) v.trim() else v; if (cur[k] != t) changed[k] = t }
        if (changed["white-list"] == "true") changed["enforce-whitelist"] = "true"   // also kick people not on the list
        if (changed.isEmpty()) return Result(0, emptyList(), false)
        Props.release(dir, changed.keys)
        val live = ArrayList<String>()
        if (running) {
            val p = Properties().apply { putAll(pending(dir)); changed.forEach { (k, v) -> setProperty(k, v) } }
            pendingFile(dir).writer(Charsets.UTF_8).use { p.store(it, "ReMC: applied to server.properties before the next start") }
            changed.forEach { (k, v) ->
                byKey[k]?.live?.let { cmd -> if (send(cmd.format(if (k == "white-list") (if (v == "true") "on" else "off") else v))) live += byKey.getValue(k).label }
            }
        }
        Props.update(dir, changed)
        val needsRestart = running && changed.keys.any(::needsRestart)
        return Result(changed.size, live, needsRestart)
    }

    /** Called right before launch: re-applies edits made while the server was running. */
    fun applyPending(dir: File) {
        val p = pending(dir)
        if (p.isNotEmpty()) Props.update(dir, p)
        pendingFile(dir).delete()
    }

    fun toJson(dir: File, tuned: Map<String, String>): JSONObject {
        val cur = current(dir, tuned)
        val auto = automatic(dir, tuned)
        return JSONObject().put("groups", JSONArray(GROUPS)).put("pending", waitsForRestart(dir)).put("fields", JSONArray(FIELDS.map { f ->
            JSONObject().put("key", f.key).put("label", f.label).put("kind", f.kind.name).put("group", f.group).put("help", f.help)
                .put("value", cur[f.key]).put("auto", f.key in auto).put("min", f.min).put("max", f.max).put("maxLen", f.maxLen)
                .put("choices", JSONArray(choices(f, cur.getValue(f.key)).map { JSONArray().put(it.first).put(it.second) }))
        }))
    }

    // ---- players (ops.json / whitelist.json / banned-players.json, changed through console commands) ----
    val NAME = Regex("^[A-Za-z0-9_]{1,16}$")

    fun names(dir: File, file: String): List<String> = runCatching {
        val a = JSONArray(File(dir, file).readText())
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.ifEmpty { null } }.sortedBy { it.lowercase() }
    }.getOrDefault(emptyList())

    enum class PlayerAction(val label: String, val cmd: String) {
        OP("관리자(OP) 주기", "op %s"), DEOP("관리자 빼기", "deop %s"),
        WL_ADD("화이트리스트에 추가", "whitelist add %s"), WL_REMOVE("화이트리스트에서 빼기", "whitelist remove %s"),
        KICK("내보내기", "kick %s"), BAN("차단", "ban %s"), PARDON("차단 풀기", "pardon %s"),
    }
}
