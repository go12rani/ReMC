package dev.remc.app.jre

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.system.Os
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Step-2 PoC: does `java -version` actually run from nativeLibraryDir on this phone?
 * Produces one text report meant to be pasted back to the developer.
 */
class JavaProbe(private val context: Context, private val jre: JreManager) {

    fun run(log: (String) -> Unit): String {
        val sb = StringBuilder()
        fun out(s: String = "") { sb.appendLine(s); log(sb.toString()) }

        out("== remc JRE PoC ==")
        out("device : ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        out("android: ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        out("abis   : ${Build.SUPPORTED_ABIS.joinToString()}")
        out("uname  : ${runCatching { Os.uname().let { "${it.sysname} ${it.release} ${it.machine}" } }.getOrDefault("?")}")
        out("selinux: ${readFile("/proc/self/attr/current")}")
        val mi = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        out("ram    : total ${mi.totalMem / 1024 / 1024} MB, avail ${mi.availMem / 1024 / 1024} MB")
        out("target : ${context.applicationInfo.targetSdkVersion}")
        out("nativeLibraryDir: ${jre.nativeDir}")
        out()

        val files = jre.nativeDir.listFiles()?.sortedBy { it.name }.orEmpty()
        out("-- nativeLibraryDir (${files.size} files) --")
        files.take(60).forEach { out("  %-40s %10d  exec=%s".format(it.name, it.length(), it.canExecute())) }
        if (files.size > 60) out("  ... ${files.size - 60} more")
        out()

        out("-- prepare --")
        out(jre.prepare())
        if (!jre.isBundled() || !jre.launcher().exists()) {
            out("중단: 번들된 JRE 또는 ${JreManager.LAUNCHER_LIB} 가 없습니다.")
            return sb.toString()
        }
        out()

        // Attempt 1: plain `java -version` through the launcher with JAVA_HOME trick + explicit flags.
        val a1 = attempt(
            "A1 launcher + JAVA_HOME trick",
            listOf(jre.launcher().absolutePath) + jre.baseJvmFlags() + "-version",
            jre.environment(),
            ::out,
        )
        if (!a1) {
            // Attempt 2: same, with launcher tracing so we can see where home detection goes wrong.
            attempt(
                "A2 same + _JAVA_LAUNCHER_DEBUG=1",
                listOf(jre.launcher().absolutePath) + jre.baseJvmFlags() + "-version",
                jre.environment(debugLauncher = true),
                ::out,
            )
            // Attempt 3: without our -D overrides, in case they confuse a patched launcher.
            attempt(
                "A3 bare (no -D flags)",
                listOf(jre.launcher().absolutePath, "-version"),
                jre.environment(),
                ::out,
            )
        }
        out()
        out(if (a1) "RESULT: OK — java -version 동작" else "RESULT: FAIL — 위 로그를 그대로 복사해서 가져오세요")
        return sb.toString()
    }

    private fun attempt(name: String, cmd: List<String>, env: Map<String, String>, out: (String) -> Unit): Boolean {
        out("-- $name --")
        out("cmd: ${cmd.joinToString(" ")}")
        env.forEach { (k, v) -> out("env: $k=$v") }
        val t0 = System.nanoTime()
        return try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true).directory(context.filesDir)
            pb.environment().putAll(env)
            val p = pb.start()
            val text = StringBuilder()
            val reader = Thread { text.append(p.inputStream.bufferedReader().readText()) }.apply { start() }
            val done = p.waitFor(30, TimeUnit.SECONDS)
            if (!done) p.destroyForcibly()
            reader.join(2000)
            val ms = (System.nanoTime() - t0) / 1_000_000
            out(if (done) "exit=${p.exitValue()} (${ms}ms)" else "TIMEOUT after 30s (killed)")
            text.toString().trim().lines().take(80).forEach { out("  | $it") }
            done && p.exitValue() == 0
        } catch (e: Exception) {
            out("EXCEPTION: ${e::class.java.simpleName}: ${e.message}")
            false
        }
    }

    private fun readFile(path: String): String =
        runCatching { File(path).readText().trim().replace("\u0000", "") }.getOrDefault("?")
}
