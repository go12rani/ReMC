package dev.remc.app.server

import android.content.Context
import dev.remc.app.jre.JavaRuntime
import dev.remc.app.jre.JreManager
import dev.remc.app.playit.PlayitManager
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class State { STOPPED, PREPARING, STARTING, RUNNING, STOPPING }

/**
 * Single owner of the Minecraft server child process (one server at a time). UI-agnostic: the native dashboard and
 * the LAN web panel both call this.
 */
class ServerManager(private val context: Context) {
    val console = ConsoleBuffer()
    val metrics = Metrics(context)
    @Volatile var state = State.STOPPED; private set
    /** Instance being prepared / run; null when stopped. */
    @Volatile var current: Instance? = null; private set
    @Volatile private var process: Process? = null
    @Volatile private var stopRequested = false
    @Volatile private var restartPending = false
    @Volatile private var tpsAskedAt = 0L
    private val jre: JavaRuntime = runtimeFactory(context)

    /** Set by ServerService: called when a server starts or stops (notification text, stop when nothing needs it). */
    @Volatile var onChange: (() -> Unit)? = null

    fun log(s: String) = console.add(s)

    @Synchronized fun start(inst: Instance? = Instances.active(context)): String? {
        if (state != State.STOPPED) return if (state == State.STOPPING) "서버를 끄는 중입니다. 잠시 뒤에 다시 누르세요" else "이미 실행 중입니다"
        if (inst == null) return "서버가 없습니다. 먼저 서버를 만드세요"
        if (!inst.configured) return "'${inst.name}' 의 서버 종류와 버전을 먼저 정하세요"
        if (!Settings.eula(context)) return "EULA 동의가 필요합니다"
        if (!jre.isBundled()) return "JRE가 APK에 없습니다"
        current = inst; state = State.PREPARING; stopRequested = false
        metrics.reset()
        thread(name = "server-launch") { launch(inst) }
        onChange?.invoke()
        return null
    }

    /** Runs [cmd] in [dir] as the tracked child process (so stop() can cancel it); streams output to [onLine]. */
    private fun runProcess(cmd: List<String>, dir: File, onStart: (Process) -> Unit = {}, onLine: (String) -> Unit = { log(it) }): Int {
        if (stopRequested) error("취소됨")
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        pb.environment().putAll(jre.environment())
        val p = pb.start(); process = p
        // stop() may have run between the check above and `process = p`, when there was nothing to stop yet
        if (stopRequested || restartPending) if (state == State.PREPARING) p.destroyForcibly() else gracefulStop(p)
        onStart(p)
        // destroyForcibly() closes the pipe under us ("Stream closed"): not an error, just the end of the output
        try { p.inputStream.bufferedReader().forEachLine { onLine(ANSI.replace(it, "")) } }
        catch (e: IOException) { if (p.isAlive && !stopRequested && !restartPending) throw e }
        return p.waitFor().also { process = null }
    }

    private fun launch(first: Instance) {
        var inst = first
        try {
            log("[remc] ===== ${inst.name}: ${inst.label} =====")
            log("[remc] ${jre.prepare()}")
            val plan = Tuning.plan(Tuning.totalRamMb(context))
            log("[remc] ${plan.label}")
            if (inst.needsInstall) {
                inst = Installer.install(context, inst, jre, plan.xmxMb, ::log, cancelled = { stopRequested }) { cmd, dir -> runProcess(cmd, dir) }
                current = inst
            }
            if (stopRequested) error("취소됨")
            File(inst.dir, "eula.txt").writeText("# Accepted https://aka.ms/MinecraftEULA in ReMC\neula=true\n")
            GameSettings.applyPending(inst.dir)   // edits saved while it was running (the old server may have overwritten them)
            // the RCON switch is an explicit choice: it beats an enable-rcon=false the server (or an imported folder) wrote
            Props.applyManaged(inst.dir, plan.properties + rconProperties(), force = if (Settings.rconEnabled(context)) setOf("enable-rcon") else emptySet())
            val l = Installer.launchSpec(inst)
            l.warnings.forEach { log("[remc] 주의: $it") }
            val mem = plan.xmxMb
            val cmd = jre.command(listOf("-Xms${minOf(mem, 1024)}M", "-Xmx${mem}M", "-XX:+UseSerialGC") + l.jvm, l.main, l.args)
            log("[remc] " + cmd.joinToString(" ") { if (it.length > 160) it.take(100) + "…(${it.length}자)" else it })
            val port = Props.port(inst.dir)
            PlayitManager.get(context).startDaemon(port)
            state = State.STARTING
            val type = inst.type
            val code = runProcess(cmd, inst.dir, onStart = { p ->
                metrics.startSampler(p, alive = { process === p }, port = { port }, running = { state == State.RUNNING }) { n ->
                    // Paper/Purpur answer `tps` with one line; the reply is filtered out of the console in onServerLine.
                    if (n % 3 == 0 && state == State.RUNNING && (type == ServerType.PAPER || type == ServerType.PURPUR)) {
                        tpsAskedAt = System.currentTimeMillis(); sendCommand("tps")
                    }
                }
            }, onLine = ::onServerLine)
            log(when {
                stopRequested || restartPending -> "[remc] 서버가 꺼졌습니다"
                code == 0 -> "[remc] 서버가 스스로 종료했습니다 (stop 명령 등)"
                else -> "[remc] 서버가 비정상 종료했습니다 (exit=$code). 바로 위 로그의 오류(ERROR, Exception)를 확인하세요"
            })
        } catch (e: Throwable) {
            log(if (stopRequested) "[remc] 시작을 취소했습니다" else "[remc] 오류: ${e.message ?: e}")
        } finally {
            PlayitManager.get(context).stopDaemon()
            process = null
            val again: Boolean
            synchronized(this) {   // start() from another thread must not see STOPPED and then lose its `current`
                again = restartPending && !stopRequested
                restartPending = false
                current = null; state = State.STOPPED
            }
            if (again) {
                log("[remc] 다시 시작합니다…")
                val err = start(Instances.find(context, inst.name))
                if (err == null) return
                log("[remc] 재시작 실패: $err")
            }
            onChange?.invoke()
        }
    }

    private fun onServerLine(line: String) {
        if (System.currentTimeMillis() - tpsAskedAt < 5000) {
            TPS.find(line)?.let { m -> metrics.tps = m.groupValues[1].toDoubleOrNull(); tpsAskedAt = 0; return }
        }
        console.add(line)
        if (state == State.STARTING && line.contains("Done (")) { state = State.RUNNING; metrics.runningSince = System.currentTimeMillis() }
    }

    private fun rconProperties(): Map<String, String> =
        if (Settings.rconEnabled(context)) mapOf(
            "enable-rcon" to "true", "rcon.port" to Settings.RCON_PORT.toString(), "rcon.password" to Settings.rconPassword(context),
        ) else mapOf("enable-rcon" to "false")

    /** Graceful: send "stop", wait, then kill. While installing, cancels the installer. */
    fun stop() {
        stopRequested = true; restartPending = false
        val p = process
        when (state) {
            State.PREPARING -> { log("[remc] 준비 취소 중…"); p?.destroyForcibly() }
            State.STARTING, State.RUNNING -> gracefulStop(p)
            else -> {}
        }
    }

    fun restart(): String? {
        if (state != State.STARTING && state != State.RUNNING) return start()
        restartPending = true
        gracefulStop(process)
        return null
    }

    private fun gracefulStop(p: Process?) {
        p ?: return
        state = State.STOPPING
        log("[remc] 서버를 끄는 중… (월드 저장)")
        thread(name = "server-stop") {
            runCatching { sendCommand("stop") }
            if (!p.waitFor(STOP_TIMEOUT_SEC, TimeUnit.SECONDS)) { log("[remc] ${STOP_TIMEOUT_SEC}초 안에 종료되지 않아 강제 종료합니다"); p.destroyForcibly() }
        }
    }

    fun sendCommand(cmd: String): Boolean {
        if (state == State.PREPARING) return false
        val p = process ?: return false
        return runCatching { p.outputStream.apply { write((cmd + "\n").toByteArray()); flush() }; true }.getOrDefault(false)
    }

    /** Runs [action] and waits until a console line containing one of [patterns] appears. */
    fun waitForLine(patterns: List<String>, timeoutMs: Long, action: () -> Unit): Boolean {
        var since = console.nextSeq()
        action()
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end && process != null) {
            val (n, lines) = console.read(since); since = n
            if (lines.any { l -> patterns.any { l.contains(it) } }) return true
            Thread.sleep(250)
        }
        return false
    }

    companion object {
        /** Saving a big world on a slow phone takes a while; killing the server mid-save can corrupt it. */
        private const val STOP_TIMEOUT_SEC = 120L
        private val ANSI = Regex("\u001B\\[[;\\d]*[A-Za-z]")
        private val TPS = Regex("TPS from last 1m, 5m, 15m: \\D*([\\d.]+)")

        /** Replaced by host tests (plain `java` instead of the bundled JRE). */
        @Volatile var runtimeFactory: (Context) -> JavaRuntime = { JreManager(it) }

        @Volatile private var inst: ServerManager? = null
        fun get(ctx: Context): ServerManager =
            inst ?: synchronized(this) { inst ?: ServerManager(ctx.applicationContext).also { inst = it } }

        /** Tests only: forget the singleton (each Robolectric test has a fresh Application). */
        internal fun resetForTests() { inst?.let { it.stopRequested = true; it.process?.destroyForcibly() }; inst = null }
    }
}
