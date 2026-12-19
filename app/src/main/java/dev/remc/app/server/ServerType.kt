package dev.remc.app.server

/** Server software ReMC can download and run. Stored in remc.properties by [name]. */
enum class ServerType(
    val label: String,
    val desc: String,
    /** Name of the extra "loader version" choice, null when the type has none. */
    val loaderLabel: String?,
    /** Where add-ons go (shown to the user), null for vanilla. */
    val addonDir: String?,
) {
    PAPER("Paper", "플러그인 서버. 가장 무난하고 가볍습니다.", null, "plugins"),
    PURPUR("Purpur", "Paper 플러그인이 그대로 돌고 설정이 더 많습니다.", null, "plugins"),
    FOLIA("Folia", "여러 코어를 쓰는 Paper. 대부분의 플러그인이 동작하지 않습니다.", null, "plugins"),
    FABRIC("Fabric", "가벼운 모드 로더.", "Fabric Loader", "mods"),
    FORGE("Forge", "큰 모드팩용. RAM 을 많이 씁니다.", "Forge", "mods"),
    NEOFORGE("NeoForge", "큰 모드팩용. RAM 을 많이 씁니다.", "NeoForge", "mods"),
    VANILLA("바닐라", "모장 공식 서버.", null, null);

    /** Paper-family servers keep nether/end in separate world folders and have a `tps` command. */
    val paperFamily get() = this == PAPER || this == PURPUR || this == FOLIA
    /** Installed by running an installer jar (writes run.sh + libraries/) instead of downloading one server jar. */
    val usesInstaller get() = this == FORGE || this == NEOFORGE
    val modded get() = this == FABRIC || this == FORGE || this == NEOFORGE

    companion object {
        fun parse(s: String?): ServerType? = entries.firstOrNull { it.name == s }
    }
}

object Versions {
    private val num = Regex("\\d+")

    /** Numeric compare of version ids ("26.4.1" > "26.4" > "1.21.11"); non-numeric parts are ignored. */
    fun compare(a: String, b: String): Int {
        val x = num.findAll(a.substringBefore('-')).map { it.value.toLong() }.toList()
        val y = num.findAll(b.substringBefore('-')).map { it.value.toLong() }.toList()
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        // same numbers: a pre-release ("-beta") sorts below the release
        return (b.contains('-')).compareTo(a.contains('-'))
    }

    val desc = Comparator<String> { a, b -> compare(b, a) }

    /** Plain release ids only (no snapshots / pre / rc). */
    fun isRelease(id: String) = Regex("^\\d+(\\.\\d+)+$").matches(id)

    /** Minecraft 1.16.5 and older were built for Java 8; we only bundle Java 25. */
    fun isLegacy(mc: String): Boolean {
        val p = mc.split('.')
        return p.size >= 2 && p[0] == "1" && (p[1].toIntOrNull() ?: 99) < 17
    }
}
