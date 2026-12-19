package dev.remc.app.jre

/**
 * How ServerManager/Installer start a JVM. On the phone this is [JreManager] (bundled JRE + remc_launcher); host tests
 * swap in a plain `java` so the real server lifecycle can be exercised off-device.
 */
interface JavaRuntime {
    /** True when a runtime is available at all. */
    fun isBundled(): Boolean
    /** One-time setup before the first launch; returns a log line. */
    fun prepare(): String
    /** Extra environment variables for the child process. */
    fun environment(): Map<String, String>
    /** Full command line for [mainClass]; [extraJvmFlags] are JNI-style options (`-Djava.class.path=`, `--add-opens=`…). */
    fun command(extraJvmFlags: List<String>, mainClass: String, args: List<String> = emptyList()): List<String>
}
