package dev.remc.app.server

import java.io.File

/** server.properties helpers. */
object Props {
    fun file(dir: File) = File(dir, "server.properties")

    private fun unescape(v: String) = v.replace("\\:", ":").replace("\\=", "=").replace("\\\\", "\\")

    fun read(dir: File): Map<String, String> {
        val f = file(dir)
        if (!f.exists()) return emptyMap()
        return f.readLines().filter { it.isNotBlank() && !it.startsWith("#") && it.contains('=') }
            .associate { it.substringBefore('=').trim() to unescape(it.substringAfter('=').trim()) }
    }

    fun get(dir: File, key: String): String? = read(dir)[key]

    /** server-port, default 25565. */
    fun port(dir: File) = get(dir, "server-port")?.toIntOrNull() ?: 25565

    /**
     * Writes [wanted] into server.properties without overriding values the user changed: a key is (re)written only if
     * missing or still equal to what we wrote last time (recorded in .remc-tune). Unrelated keys are untouched.
     */
    fun applyManaged(dir: File, wanted: Map<String, String>) {
        val props = file(dir)
        val marker = File(dir, ".remc-tune")
        val last = marker.takeIf { it.exists() }?.readLines()
            ?.mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap().orEmpty()
        val lines = if (props.exists()) props.readLines().toMutableList() else mutableListOf()
        val recorded = LinkedHashMap(last)
        for ((k, v) in wanted) {
            val i = lines.indexOfFirst { it.startsWith("$k=") }
            when {
                i < 0 -> { lines.add("$k=$v"); recorded[k] = v }
                lines[i].substringAfter('=').trim() == last[k] -> { lines[i] = "$k=$v"; recorded[k] = v }
                // else: the user edited this key — leave it (and keep the old record so it stays "user-owned")
            }
        }
        props.writeText(lines.joinToString("\n", postfix = "\n"))
        marker.writeText(recorded.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n")
    }
}
