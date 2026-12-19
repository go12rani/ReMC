package dev.remc.app.server

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import java.io.File
import kotlin.concurrent.thread

/**
 * Rough server health for the dashboards: CPU/RSS of the server process (/proc), players via Server List Ping,
 * TPS on Paper-family servers, and phone state (RAM, battery, heat, storage). Samples every [PERIOD_MS] while a
 * server process exists; keeps ~15 minutes of history for the sparklines.
 */
class Metrics(private val ctx: Context) {
    data class Sample(val t: Long, val cpu: Float, val rssMb: Int, val players: Int)
    data class Phone(
        val ramTotalMb: Int, val ramAvailMb: Int, val battery: Int, val charging: Boolean,
        val tempC: Float?, val thermal: Int, val storageFreeMb: Long,
    )

    @Volatile var pid = -1; private set
    @Volatile var cpu = 0f; private set          // % of the whole phone (all cores)
    @Volatile var rssMb = 0; private set
    @Volatile var status: Slp.Status? = null; private set
    @Volatile var tps: Double? = null
    @Volatile var runningSince = 0L               // set when the server prints "Done (…)"
    private val hist = ArrayDeque<Sample>()
    private var lastTicks = -1L; private var lastAt = 0L
    private val clk = Os.sysconf(OsConstants._SC_CLK_TCK).takeIf { it > 0 } ?: 100L
    val cores = Os.sysconf(OsConstants._SC_NPROCESSORS_CONF).toInt().coerceAtLeast(1)

    @Synchronized fun history(): List<Sample> = hist.toList()

    @Synchronized fun reset() {
        hist.clear(); pid = -1; cpu = 0f; rssMb = 0; status = null; tps = null; runningSince = 0; lastTicks = -1
    }

    /** Runs until [alive] turns false. [onTick] lets the owner do periodic work (e.g. the TPS query) on the same thread. */
    fun startSampler(proc: Process, alive: () -> Boolean, port: () -> Int, running: () -> Boolean, onTick: (Int) -> Unit) {
        pid = findPid(proc)
        thread(name = "remc-metrics", isDaemon = true) {
            var n = 0
            while (alive()) {
                sampleProc()
                status = if (running()) Slp.ping(port()) else null
                runCatching { onTick(n++) }
                synchronized(this) {
                    hist.addLast(Sample(System.currentTimeMillis(), cpu, rssMb, status?.online ?: 0))
                    while (hist.size > HISTORY) hist.removeFirst()
                }
                Thread.sleep(PERIOD_MS)
            }
            cpu = 0f; rssMb = 0; status = null
        }
    }

    private fun sampleProc() {
        if (pid <= 0) return
        runCatching {
            val stat = File("/proc/$pid/stat").readText()
            val f = stat.substringAfterLast(')').trim().split(' ')
            val ticks = f[11].toLong() + f[12].toLong()   // utime + stime (fields 14, 15)
            val now = System.nanoTime()
            if (lastTicks >= 0) {
                val sec = (now - lastAt) / 1e9
                cpu = (((ticks - lastTicks).toDouble() / clk) / (sec * cores) * 100).toFloat().coerceIn(0f, 100f)
            }
            lastTicks = ticks; lastAt = now
            rssMb = File("/proc/$pid/status").readLines().firstOrNull { it.startsWith("VmRSS:") }
                ?.filter { it.isDigit() }?.toLongOrNull()?.let { (it / 1024).toInt() } ?: rssMb
        }
    }

    /** java.lang.Process on Android prints "Process[pid=123, …]"; fall back to scanning our children in /proc. */
    private fun findPid(p: Process): Int {
        Regex("pid=(\\d+)").find(p.toString())?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        val me = android.os.Process.myPid()
        return File("/proc").listFiles()?.mapNotNull { it.name.toIntOrNull() }?.firstOrNull { pid ->
            runCatching {
                val f = File("/proc/$pid/stat").readText().substringAfterLast(')').trim().split(' ')
                f[1].toInt() == me && File("/proc/$pid/cmdline").readText().contains("remc_launcher")
            }.getOrDefault(false)
        } ?: -1
    }

    fun phone(): Phone {
        val mi = android.app.ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }
        val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val thermal = runCatching { ctx.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(0)
        val free = runCatching { StatFs(ctx.filesDir.path).availableBytes / 1048576 }.getOrDefault(-1L)
        return Phone(
            (mi.totalMem / 1048576).toInt(), (mi.availMem / 1048576).toInt(),
            if (level >= 0) level * 100 / scale else -1, plugged, temp, thermal, free,
        )
    }

    private val sizes = HashMap<String, Pair<Long, Long>>()   // path -> (computedAt, bytes)
    private val sizing = HashSet<String>()

    /** Folder size from a background walk; returns the last known value (null until the first walk finishes). */
    fun folderSize(dir: File): Long? {
        val key = dir.path
        synchronized(sizes) {
            val c = sizes[key]
            if ((c == null || System.currentTimeMillis() - c.first > 60_000) && sizing.add(key)) {
                thread(name = "remc-size", isDaemon = true) {
                    val s = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                    synchronized(sizes) { sizes[key] = System.currentTimeMillis() to s; sizing.remove(key) }
                }
            }
            return c?.second
        }
    }

    companion object {
        const val PERIOD_MS = 5000L
        const val HISTORY = 180   // 15 min

        fun thermalLabel(s: Int) = when (s) {
            0 -> "정상"; 1 -> "약간 따뜻함"; 2 -> "따뜻함"; 3 -> "뜨거움 (성능 제한)"
            4 -> "매우 뜨거움"; 5 -> "위험"; 6 -> "곧 꺼짐"; else -> "알 수 없음"
        }
    }
}
