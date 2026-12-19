package dev.remc.app.testing

import dev.remc.app.jre.JavaRuntime
import java.io.File
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/** Runs servers with the host's `java` instead of the bundled aarch64 JRE + remc_launcher. */
class HostJava : JavaRuntime {
    val java = File(System.getProperty("java.home"), "bin/java").absolutePath
    override fun isBundled() = true
    override fun prepare() = "host java ${System.getProperty("java.version")}"
    override fun environment() = emptyMap<String, String>()
    // `env -u`: the sandbox's JAVA_TOOL_OPTIONS/_JAVA_OPTIONS would make every child JVM print "Picked up …"
    override fun command(extraJvmFlags: List<String>, mainClass: String, args: List<String>): List<String> =
        listOf("env", "-u", "JAVA_TOOL_OPTIONS", "-u", "_JAVA_OPTIONS", java) + extraJvmFlags.flatMap {
            if (it.startsWith("-Djava.class.path=")) listOf("-cp", it.substringAfter('=')) else listOf(it)
        } + mainClass + args
}

/** Compiles test resource fakemc/FakeMc.java.txt (AGP drops *.java from resources) into a runnable jar once per test JVM. */
object FakeMc {
    val jar: File by lazy {
        val dir = File(System.getProperty("java.io.tmpdir"), "remc-fakemc-${System.nanoTime()}").apply { mkdirs(); deleteOnExit() }
        val src = File(dir, "FakeMc.java")
        src.writeBytes(FakeMc::class.java.classLoader!!.getResourceAsStream("fakemc/FakeMc.java.txt")!!.readBytes())
        val javac = File(System.getProperty("java.home"), "bin/javac").path
        val p = ProcessBuilder(javac, "--release", "17", "-d", dir.path, src.path).redirectErrorStream(true)
            .apply { environment()["JAVA_TOOL_OPTIONS"] = ""; environment()["_JAVA_OPTIONS"] = "" }.start()
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "FakeMc did not compile:\n$log" }
        val jar = File(dir, "fakemc.jar")
        val mf = Manifest().apply { mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"; mainAttributes[Attributes.Name.MAIN_CLASS] = "FakeMc" }
        JarOutputStream(jar.outputStream(), mf).use { out ->
            dir.listFiles { f -> f.name.endsWith(".class") }!!.forEach { c ->
                out.putNextEntry(JarEntry(c.name)); out.write(c.readBytes()); out.closeEntry()
            }
        }
        jar
    }
}

fun waitUntil(timeoutMs: Long, what: String, cond: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(100) }
    throw AssertionError("timed out after ${timeoutMs}ms waiting for: $what")
}
