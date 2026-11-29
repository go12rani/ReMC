package dev.remc.app.jre

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.system.Os
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Step-2 PoC: does the bundled JVM actually boot from nativeLibraryDir on this phone?
 * Produces one text report meant to be pasted back to the developer.
 */
class JavaProbe(private val context: Context, private val jre: JreManager) {

    fun run(log: (String) -> Unit): String {
        val sb = StringBuilder()
        fun out(s: String = "") { sb.appendLine(s); log(sb.toString()) }

        out("== ReMC JVM PoC ==")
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
        if (!jre.isBundled() || !jre.launcher().exists() || !jre.libjvm().exists()) {
            out("중단: 번들된 JRE, ${JreManager.LAUNCHER_LIB} 또는 libjvm.so 가 없습니다.")
            return sb.toString()
        }
        out()

        val probeDir = File(context.filesDir, "probe").apply { mkdirs() }
        context.assets.open("probe/Probe.class").use { i -> File(probeDir, "Probe.class").outputStream().use { i.copyTo(it) } }
        val cp = "-Djava.class.path=${probeDir.absolutePath}"
        val hsErr = File(context.cacheDir, "hs_err_probe.log").apply { delete() }
        val errFlag = "-XX:ErrorFile=${hsErr.absolutePath}"

        var ok = false
        val a1 = attempt("P1 native launcher -> Probe", jre.command(listOf(cp, errFlag, "-Xmx256M"), "Probe"), jre.environment(), ::out)
        ok = a1
        if (a1) {
            attempt("P1b HTTPS check (needs internet)", jre.command(listOf(cp, "-Xmx256M"), "Probe", listOf("tls")), jre.environment(), ::out)
        } else {
            val dbgEnv = jre.environment() + ("REMC_DEBUG" to "1")
            attempt("P2 debug trace (realpath/stat diagnostics)", jre.command(listOf(cp, errFlag, "-Xmx256M"), "Probe"), dbgEnv, ::out)
            // P3: libjvm copied into the JRE tree (JDK derives java.home from the real path of libjvm.so)
            val copy = runCatching { jre.localJvmCopy() }
            out("-- P3 prep: libjvm copy -> ${copy.getOrNull()} ${copy.exceptionOrNull() ?: ""}")
            if (copy.isSuccess) {
                ok = attempt("P3 libjvm copied into data dir", jre.command(listOf(cp, errFlag, "-Xmx256M"), "Probe", jvm = copy.getOrThrow()), dbgEnv, ::out)
            }
            if (hsErr.exists()) { out("-- hs_err (first 60 lines) --"); hsErr.readLines().take(60).forEach { out("  $it") } }
        }
        out()
        out(if (ok) "RESULT: OK${if (a1) "" else " (P3 방식만 성공)"} — JVM 부팅 및 Probe 실행 성공" else "RESULT: FAIL — 위 로그를 그대로 복사해서 가져오세요")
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
