package dev.remc.app.server

import android.content.Context
import dev.remc.app.playit.PlayitManager
import org.json.JSONArray
import org.json.JSONObject

/** One read of everything the dashboards show (native screen and LAN web panel use the same data). */
data class Snapshot(
    val state: State,
    val instance: Instance?,
    val uptimeSec: Long?,
    val players: Slp.Status?,
    val tps: Double?,
    val cpu: Float,
    val rssMb: Int,
    val heapMb: Int,
    val cores: Int,
    val phone: Metrics.Phone,
    val lan: List<String>,
    val external: String?,
    val history: List<Metrics.Sample>,
    val folderBytes: Long?,
    val eula: Boolean,
) {
    fun toJson(ctx: Context): JSONObject = JSONObject().apply {
        put("state", state.name)
        put("eula", eula)
        put("server", instance?.let {
            JSONObject().put("name", it.name).put("label", it.label).put("type", it.type?.label ?: JSONObject.NULL)
                .put("tpsSupported", it.type == ServerType.PAPER || it.type == ServerType.PURPUR)
        } ?: JSONObject.NULL)
        put("servers", JSONArray(Instances.list(ctx).map { JSONObject().put("name", it.name).put("label", it.label) }))
        put("uptimeSec", uptimeSec ?: JSONObject.NULL)
        put("players", players?.let { JSONObject().put("online", it.online).put("max", it.max).put("names", JSONArray(it.names)).put("version", it.version) } ?: JSONObject.NULL)
        put("tps", tps ?: JSONObject.NULL)
        put("cpu", cpu.toDouble()); put("rssMb", rssMb); put("heapMb", heapMb); put("cores", cores)
        put("folderMb", folderBytes?.let { it / 1048576 } ?: JSONObject.NULL)
        put("phone", JSONObject().apply {
            put("ramTotalMb", phone.ramTotalMb); put("ramAvailMb", phone.ramAvailMb)
            put("battery", phone.battery); put("charging", phone.charging)
            put("tempC", phone.tempC?.toDouble() ?: JSONObject.NULL)
            put("thermal", phone.thermal); put("thermalLabel", Metrics.thermalLabel(phone.thermal))
            put("storageFreeMb", phone.storageFreeMb)
        })
        put("lan", JSONArray(lan)); put("external", external ?: JSONObject.NULL)
        put("history", JSONArray(history.map { JSONArray().put(it.t).put(it.cpu.toDouble()).put(it.rssMb).put(it.players) }))
        put("periodSec", Metrics.PERIOD_MS / 1000)
    }

    companion object {
        fun take(ctx: Context): Snapshot {
            val mgr = ServerManager.get(ctx)
            val m = mgr.metrics
            val inst = mgr.current ?: Instances.active(ctx)
            val running = mgr.state == State.RUNNING
            // only while a server process exists — after a stop the sampler may still hold the last values for a moment
            val live = mgr.state == State.STARTING || running || mgr.state == State.STOPPING
            val port = inst?.let { Props.port(it.dir) } ?: 25565
            return Snapshot(
                mgr.state, inst,
                if (running && m.runningSince > 0) (System.currentTimeMillis() - m.runningSince) / 1000 else null,
                if (running) m.status else null,
                if (running) m.tps else null,
                if (live) m.cpu else 0f, if (live) m.rssMb else 0, Tuning.plan(Tuning.totalRamMb(ctx)).xmxMb, m.cores, m.phone(),
                Net.lanAddresses().map { "$it:$port" },
                PlayitManager.get(ctx).address,
                if (live) m.history() else emptyList(),
                inst?.let { m.folderSize(it.dir) },
                Settings.eula(ctx),
            )
        }
    }
}
