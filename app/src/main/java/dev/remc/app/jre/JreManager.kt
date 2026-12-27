package dev.remc.app.jre

import android.content.Context
import android.system.Os
import java.io.File

/**
 * Bundled-JRE handling.
 *
 * Why this exists: Android 10+ forbids execve() of files in the app data dir, but allows executing
 * files in `nativeLibraryDir` (extracted from jniLibs because of extractNativeLibs=true).
 * nativeLibraryDir is FLAT and every file must be named `lib*.so`, while a JRE needs a tree
 * (bin/java, lib/server/libjvm.so, lib/modules, conf/...).
 *
 * Solution: `scripts/pack-jre.sh` flattens the JRE into jniLibs (any file -> lib*.so) and writes
 * `assets/jre-manifest.txt`. At runtime we rebuild the tree under filesDir/jre as SYMLINKS pointing
 * into nativeLibraryDir. Execution/mmap-exec follows the symlink to the real (app_lib_file) inode.
 *
 * Manifest format (tab separated, one entry per line, '#' = comment):
 *   F <relpath> <libname>      regular file stored as nativeLibraryDir/<libname>
 *   L <relpath> <target>       symlink inside the JRE (target is relative, kept verbatim)
 */
class JreManager(private val context: Context) : JavaRuntime {

    val nativeDir: File get() = File(context.applicationInfo.nativeLibraryDir)
    val jreHome: File get() = File(context.filesDir, "jre")

    private val manifestEntries: List<List<String>>? by lazy {
        try {
            context.assets.open(MANIFEST_ASSET).bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith("#") }
                    .map { it.split('\t') }
                    .toList()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** True when scripts/pack-jre.sh output is part of this APK. */
    override fun isBundled(): Boolean = manifestEntries?.isNotEmpty() == true

    /** Rebuilds the symlink tree if needed. Returns a human-readable summary line. */
    override fun prepare(): String {
        val entries = manifestEntries ?: return "JRE가 APK에 포함되어 있지 않습니다 (scripts/pack-jre.sh 필요)"
        // nativeLibraryDir contains a random suffix that changes on every (re)install, so key the marker on it.
        val marker = File(jreHome, ".farm")
        val stamp = nativeDir.absolutePath + "|" + entries.size
        if (marker.exists() && marker.readText() == stamp) {
            ensureLocalJvm()
            return "JRE 링크 트리 재사용 (${entries.size} 항목)"
        }

        jreHome.deleteRecursively()
        jreHome.mkdirs()
        var missing = 0
        for (e in entries) {
            val rel = e[1]
            val dest = File(jreHome, rel)
            dest.parentFile?.mkdirs()
            when (e[0]) {
                "F" -> {
                    val real = File(nativeDir, e[2])
                    if (!real.exists()) missing++
                    Os.symlink(real.absolutePath, dest.absolutePath)
                }
                "L" -> Os.symlink(e[2], dest.absolutePath)
            }
        }
        ensureLocalJvm()
        marker.writeText(stamp)
        return "JRE 링크 트리 생성 완료 (${entries.size} 항목, nativeDir에 없는 파일 $missing 개)"
    }

    /** Environment for the launcher child process. libjvm's deps (libjava, libandroid-*, libc++_shared) live in nativeDir. */
    override fun environment(): Map<String, String> = mapOf(
        "LD_LIBRARY_PATH" to nativeDir.absolutePath,
        "REMC_JAVA_HOME" to jreHome.absolutePath,   // only used by remc_launcher.c REMC_DEBUG diagnostics
        "HOME" to context.filesDir.absolutePath,
        "TMPDIR" to context.cacheDir.absolutePath,
    )

    /** JVM flags that replace the home auto-detection the stock launcher can't do from a flat lib dir. */
    fun baseJvmFlags(): List<String> = listOf(
        "-Djava.home=${jreHome.absolutePath}",
        "-Dsun.boot.library.path=${nativeDir.absolutePath}",
        "-Djava.library.path=${nativeDir.absolutePath}",
        "-Djava.io.tmpdir=${context.cacheDir.absolutePath}",
        "-Dfile.encoding=UTF-8",
        // the console is a pipe: without these the JVM picks the "native" charset and Korean chat can turn into ???
        "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Dstdin.encoding=UTF-8",
        "-Duser.timezone=${java.util.TimeZone.getDefault().id}",   // Android has no /etc/localtime -> JVM would say GMT
        "-Xshare:off",            // no CDS archive in the flat layout
        "-XX:-UsePerfData",       // no /tmp/hsperfdata on Android
    )

    /**
     * HotSpot derives java.home from the location of libjvm.so (dladdr; -Djava.home is ignored for this) and then
     * requires <home>/lib/modules. Verified on device: loading libjvm from nativeLibraryDir fails with
     * "Failed setting boot class path", so we keep a real COPY at <jre>/lib/server/libjvm.so and dlopen that.
     * dlopen (mmap-exec) from app data is allowed on targetSdk 34; only execve is banned. Costs ~20MB of storage.
     */
    private fun ensureLocalJvm(): File {
        val dst = localJvm()
        val src = File(nativeDir, "libjvm.so")
        if (!dst.exists() || java.nio.file.Files.isSymbolicLink(dst.toPath()) || dst.length() != src.length()) {
            dst.delete(); dst.parentFile?.mkdirs(); src.copyTo(dst, overwrite = true)
            dst.setReadOnly()
        }
        return dst
    }

    private fun localJvm(): File = File(jreHome, "lib/server/libjvm.so")

    fun launcher(): File = File(nativeDir, LAUNCHER_LIB)
    fun libjvm(): File = localJvm()

    /** Full command line: launcher <libjvm> <jvm flags...> --main <class> <args...> (see native/remc_launcher.c). */
    override fun command(extraJvmFlags: List<String>, mainClass: String, args: List<String>): List<String> =
        listOf(launcher().absolutePath, libjvm().absolutePath) + baseJvmFlags() + extraJvmFlags +
            listOf("--main", mainClass) + args

    companion object {
        const val MANIFEST_ASSET = "jre-manifest.txt"
        const val LAUNCHER_LIB = "libremc_launcher.so"
    }
}
