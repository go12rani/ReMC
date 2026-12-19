package dev.remc.app.server

import android.app.ActivityManager
import android.content.Context

/** RAM-based tuning. Tiers follow the project guidance: 3-4GB phones -> Paper -Xmx1.5G, ~3-5 friends. */
object Tuning {
    data class Plan(
        val totalMb: Int, val xmxMb: Int, val viewDistance: Int, val simDistance: Int,
        val maxPlayers: Int, val friends: String,
    ) {
        val label get() = "RAM ${"%.1f".format(totalMb / 1024.0)}GB → 서버 힙 ${xmxMb}MB, 시야 $viewDistance, 권장 인원 $friends"
        /** Written by Props.applyManaged (user edits in server.properties win). */
        val properties get() = mapOf(
            "view-distance" to viewDistance.toString(),
            "simulation-distance" to simDistance.toString(),
            "max-players" to maxPlayers.toString(),
        )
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
}
