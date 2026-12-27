package dev.remc.app.server

import java.io.File
import java.util.Properties

/**
 * server.properties helpers. Reading uses java.util.Properties semantics (escapes, \uXXXX, `:` separators) so values the
 * server itself wrote (e.g. `level-type=minecraft\:normal`, a Korean MOTD as \uXXXX) come back exactly. Writing edits
 * lines in place, keeping comments, order and unrelated keys.
 */
object Props {
    fun file(dir: File) = File(dir, "server.properties")

    fun read(dir: File): Map<String, String> = readFile(file(dir))

    fun readFile(f: File): Map<String, String> {
        if (!f.exists()) return emptyMap()
        val p = Properties()
        runCatching { f.reader(Charsets.UTF_8).use { p.load(it) } }
        return p.stringPropertyNames().associateWith { p.getProperty(it) }
    }

    fun get(dir: File, key: String): String? = read(dir)[key]

    /** server-port, default 25565. */
    fun port(dir: File) = get(dir, "server-port")?.toIntOrNull() ?: 25565

    /** Escapes a value the way Properties.store would, but keeps the file ASCII (\uXXXX) so any server version reads it. */
    fun escape(v: String): String = buildString {
        v.forEachIndexed { i, c ->
            when {
                c == '\\' -> append("\\\\")
                c == ' ' && i == 0 -> append("\\ ")
                c == '\n' -> append("\\n"); c == '\r' -> append("\\r"); c == '\t' -> append("\\t")
                c == '=' || c == ':' || c == '#' || c == '!' -> append('\\').append(c)
                c.code < 0x20 || c.code > 0x7e -> append("\\u%04X".format(c.code))
                else -> append(c)
            }
        }
    }

    private val KEY = Regex("^\\s*([^=:\\s#!][^=:\\s]*)\\s*[=:\\s]")
    private fun keyOf(line: String): String? = if (line.trimStart().startsWith("#") || line.trimStart().startsWith("!")) null
        else KEY.find(line + " ")?.groupValues?.get(1)

    /** Sets (or with null removes) keys, editing matching lines in place and appending new keys at the end. */
    fun update(dir: File, changes: Map<String, String?>) {
        val f = file(dir)
        val lines = if (f.exists()) f.readLines(Charsets.UTF_8).toMutableList() else mutableListOf()
        for ((k, v) in changes) {
            val i = lines.indexOfFirst { keyOf(it) == k }
            when {
                v == null -> if (i >= 0) lines.removeAt(i)
                i >= 0 -> lines[i] = "$k=${escape(v)}"
                else -> lines.add("$k=${escape(v)}")
            }
        }
        f.writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }

    private fun marker(dir: File) = File(dir, ".remc-tune")
    private fun recorded(dir: File): Map<String, String> = marker(dir).takeIf { it.exists() }?.readLines()
        ?.mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap().orEmpty()
    private fun record(dir: File, m: Map<String, String>) =
        marker(dir).writeText(m.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n")

    /** Keys whose current value is still the one ReMC wrote (i.e. "automatic"), with that value. */
    fun managed(dir: File): Map<String, String> {
        val now = read(dir)
        return recorded(dir).filter { (k, v) -> now[k] == v }
    }

    /** The user took these keys over (e.g. in the game settings screen): ReMC stops adjusting them. */
    fun release(dir: File, keys: Collection<String>) {
        val r = recorded(dir)
        if (keys.any { it in r }) record(dir, r - keys.toSet())
    }

    /**
     * Writes [wanted] into server.properties without overriding values the user changed: a key is (re)written only if
     * missing, empty (the server writes `rcon.password=` itself on its first start) or still equal to what we wrote last
     * time (recorded in .remc-tune). Keys in [force] are always written. Unrelated keys are untouched.
     */
    fun applyManaged(dir: File, wanted: Map<String, String>, force: Set<String> = emptySet()) {
        val last = recorded(dir)
        val now = read(dir)
        val rec = LinkedHashMap(last)
        val changes = LinkedHashMap<String, String?>()
        for ((k, v) in wanted) {
            val cur = now[k]
            if (cur.isNullOrEmpty() || cur == last[k] || k in force) { changes[k] = v; rec[k] = v }
            // else: the user edited this key — leave it (and keep the old record so it stays "user-owned")
        }
        if (changes.isNotEmpty() || !file(dir).exists()) update(dir, changes)
        record(dir, rec)
    }
}
