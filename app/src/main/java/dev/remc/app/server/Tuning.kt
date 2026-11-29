package dev.remc.app.server

import android.app.ActivityManager
import android.content.Context
import java.io.File

/** RAM-based tuning. Tiers follow the project guidance: 3-4GB phones -> Paper -Xmx1.5G, ~3-5 friends. */
object Tuning {
    data class Plan(
        val totalMb: Int, val xmxMb: Int, val viewDistance: Int, val simDistance: Int,
        val maxPlayers: Int, val friends: String,
    ) {
        val label get() = "RAM ${"%.1f".format(totalMb / 1024.0)}GB → 서버 힙 ${xmxMb}MB, 시야 $viewDistance, 권장 인원 $friends"
    }

    fun totalRamMb(ctx: Context): Int {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return (mi.totalMem / 1024 / 1024).toInt()
    }

    // totalMem is what Android reports (a "4GB" phone shows ~3.6GB), so thresholds sit below the marketing numbers.
    fun plan(totalMb: Int): Plan = when {
        totalMb < 3000 -> Plan(totalMb, 1024, 6, 5, 4, "2~3명")
        totalMb < 4500 -> Plan(totalMb, 1536, 6, 5, 5, "3~5명")
        totalMb < 6500 -> Plan(totalMb, 2048, 8, 6, 8, "5~8명")
        totalMb < 9500 -> Plan(totalMb, 3072, 10, 8, 12, "8~12명")
        else -> Plan(totalMb, 4096, 10, 8, 15, "10~15명")
    }

    /**
     * Writes view-distance / simulation-distance / max-players into server.properties, but never overrides a value
     * the user changed: a key is (re)written only if missing or still equal to what we wrote last time (.remc-tune).
     */
    fun applyProperties(serverDir: File, p: Plan) {
        val props = File(serverDir, "server.properties")
        val marker = File(serverDir, ".remc-tune")
        val last = marker.takeIf { it.exists() }?.readLines()
            ?.mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap().orEmpty()
        val wanted = linkedMapOf(
            "view-distance" to p.viewDistance.toString(),
            "simulation-distance" to p.simDistance.toString(),
            "max-players" to p.maxPlayers.toString(),
        )
        val lines = if (props.exists()) props.readLines().toMutableList() else mutableListOf()
        for ((k, v) in wanted) {
            val i = lines.indexOfFirst { it.startsWith("$k=") }
            if (i < 0) lines.add("$k=$v")
            else if (lines[i].substringAfter('=').trim() == last[k]) lines[i] = "$k=$v"
        }
        props.writeText(lines.joinToString("\n", postfix = "\n"))
        marker.writeText(wanted.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n")
    }
}
