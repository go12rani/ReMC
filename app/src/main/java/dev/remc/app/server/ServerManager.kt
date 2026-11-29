package dev.remc.app.server

import android.app.ActivityManager
import android.content.Context
import dev.remc.app.jre.JreManager
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

enum class State { STOPPED, PREPARING, STARTING, RUNNING, STOPPING }

/** Single owner of the Minecraft server child process. UI-agnostic: the HTTP API and the service call this. */
class ServerManager(private val context: Context) {
    val console = ConsoleBuffer()
    @Volatile var state = State.STOPPED; private set
    @Volatile private var process: Process? = null

    val serverDir = File(context.filesDir, "server").apply { mkdirs() }
    private val paperJar get() = File(serverDir, "paper.jar")
    private val jre = JreManager(context)

    fun log(s: String) = console.add(s)

    /** Set by ServerService so it can stop itself (and release wake locks) when the server process is gone. */
    @Volatile var onStopped: (() -> Unit)? = null

    // ---- EULA: only ever written after an explicit user action (POST /api/eula) ----
    fun eulaAccepted(): Boolean =
        File(serverDir, "eula.txt").takeIf { it.exists() }?.readLines()?.any { it.trim() == "eula=true" } == true

    fun acceptEula() {
        File(serverDir, "eula.txt").writeText(
            "# User accepted https://aka.ms/MinecraftEULA via remc\neula=true\n")
    }

    fun paperVersion(): String? = File(serverDir, "paper.version").takeIf { it.exists() }?.readText()

    @Synchronized fun start(): String? {
        if (state != State.STOPPED) return "이미 실행 중 (${state})"
        if (!eulaAccepted()) return "EULA 동의가 필요합니다"
        if (!jre.isBundled()) return "JRE가 APK에 없습니다"
        state = State.PREPARING
        thread(name = "server-launch") { launch() }
        return null
    }

    private fun launch() {
        try {
            if (!paperJar.exists()) PaperDownloader.download(paperJar) { log("[remc] $it") }
            log("[remc] ${jre.prepare()}")
            val plan = Tuning.plan(Tuning.totalRamMb(context))
            Tuning.applyProperties(serverDir, plan)
            log("[remc] ${plan.label}")
            val mem = plan.xmxMb
            val main = java.util.jar.JarFile(paperJar).use { it.manifest.mainAttributes.getValue("Main-Class") }
                ?: error("paper.jar 에 Main-Class 가 없습니다")
            val cmd = jre.command(
                listOf("-Xms${minOf(mem, 1024)}M", "-Xmx${mem}M", "-XX:+UseSerialGC", "-Djava.class.path=${paperJar.absolutePath}"),
                main, listOf("nogui"),
            )
            log("[remc] ${cmd.joinToString(" ")}")
            state = State.STARTING
            val pb = ProcessBuilder(cmd).directory(serverDir).redirectErrorStream(true)
            pb.environment().putAll(jre.environment())
            val p = pb.start(); process = p
            p.inputStream.bufferedReader().forEachLine { line ->
                console.add(line)
                if (state == State.STARTING && line.contains("Done (")) state = State.RUNNING
            }
            val code = p.waitFor()
            log("[remc] 서버 프로세스 종료 (exit=$code)")
        } catch (e: Throwable) {
            log("[remc] 오류: ${e.message}")
        } finally {
            process = null; state = State.STOPPED
            onStopped?.invoke()
        }
    }

    /** Graceful: send "stop", wait, then kill. */
    fun stop() {
        val p = process ?: return
        state = State.STOPPING
        thread(name = "server-stop") {
            runCatching { sendCommand("stop") }
            if (!p.waitFor(45, TimeUnit.SECONDS)) { log("[remc] 45초 내 종료 안 됨 — 강제 종료"); p.destroyForcibly() }
        }
    }

    fun sendCommand(cmd: String): Boolean {
        val p = process ?: return false
        return runCatching { p.outputStream.apply { write((cmd + "\n").toByteArray()); flush() }; true }.getOrDefault(false)
    }

    companion object {
        @Volatile private var inst: ServerManager? = null
        fun get(ctx: Context): ServerManager =
            inst ?: synchronized(this) { inst ?: ServerManager(ctx.applicationContext).also { inst = it } }
    }
}
