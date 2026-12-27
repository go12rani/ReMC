package dev.remc.app.server

import android.content.Context
import java.io.File
import java.util.Properties

/**
 * One server = one folder under filesDir/remc/servers/<name>. The folder name IS the display name, and the folder holds
 * remc.properties (type / version / loader / what is installed), so a folder copied in through the Files app shows up too.
 */
class Instance(val dir: File, private val meta: Map<String, String>) {
    val name: String get() = dir.name
    val type: ServerType? get() = ServerType.parse(meta["type"])
    val version: String? get() = meta["version"]?.ifEmpty { null }
    val loader: String? get() = meta["loader"]?.ifEmpty { null }
    /** "<TYPE>|<version>|<loader>|<build>" of what is on disk, null if nothing was installed by ReMC. */
    val installed: String? get() = meta["installed"]?.ifEmpty { null }

    val wantedKey get() = "${type?.name}|${version.orEmpty()}|${loader.orEmpty()}"
    val build: String? get() = installed?.substringAfterLast('|')?.ifEmpty { null }
    val configured get() = type != null && version != null
    val needsInstall get() = installed?.substringBeforeLast('|') != wantedKey

    /** e.g. "Paper 1.21.4 · 빌드 #123" */
    val label: String get() {
        val t = type ?: return "종류 미설정"
        val l = if (t.loaderLabel != null && loader != null) " (${t.loaderLabel} $loader)" else ""
        val b = if (!needsInstall && build != null && t.paperFamily) " · 빌드 #$build" else ""
        return "${t.label} ${version ?: "?"}$l$b" + if (needsInstall) " · 설치 필요" else ""
    }
}

object Instances {
    private const val META = "remc.properties"

    fun root(ctx: Context) = File(ctx.filesDir, "remc")
    fun serversDir(ctx: Context) = File(root(ctx), "servers").apply { mkdirs() }
    fun backupsDir(ctx: Context) = File(root(ctx), "backups").apply { mkdirs() }

    fun load(dir: File): Instance {
        val f = File(dir, META)
        val p = Properties()
        if (f.exists()) runCatching { f.reader(Charsets.UTF_8).use { p.load(it) } }
        return Instance(dir, p.stringPropertyNames().associateWith { p.getProperty(it) })
    }

    private fun save(dir: File, meta: Map<String, String?>) {
        val p = Properties()
        meta.forEach { (k, v) -> if (v != null) p.setProperty(k, v) }
        File(dir, META).writer(Charsets.UTF_8).use { p.store(it, "ReMC server settings (type, version)") }
    }

    private fun metaOf(i: Instance) = mapOf("type" to i.type?.name, "version" to i.version, "loader" to i.loader, "installed" to i.installed)

    fun list(ctx: Context): List<Instance> {
        migrateLegacy(ctx)
        return serversDir(ctx).listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }?.map { load(it) }.orEmpty()
    }

    fun find(ctx: Context, name: String): Instance? =
        File(serversDir(ctx), name).takeIf { name.isNotEmpty() && !name.startsWith(".") && '/' !in name && it.isDirectory }?.let { load(it) }

    /** The selected server (falls back to the first one). Null only when there are no servers yet. */
    fun active(ctx: Context): Instance? {
        val all = list(ctx)
        return Settings.active(ctx)?.let { n -> all.firstOrNull { it.name == n } } ?: all.firstOrNull()
    }

    fun setActive(ctx: Context, i: Instance) = Settings.setActive(ctx, i.name)

    /** Folder-safe, unique name. */
    fun uniqueName(ctx: Context, wanted: String, except: File? = null): String {
        var base = wanted.trim().replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_").trimStart('.').take(40).trim()
        if (base.isEmpty()) base = "서버"
        var n = base; var k = 2
        while (File(serversDir(ctx), n).let { it.exists() && it != except }) n = "$base (${k++})"
        return n
    }

    fun create(ctx: Context, name: String, type: ServerType, version: String, loader: String?): Instance {
        val dir = File(serversDir(ctx), uniqueName(ctx, name))
        dir.mkdirs()
        save(dir, mapOf("type" to type.name, "version" to version, "loader" to loader))
        return load(dir)
    }

    /** Changes what should run in this folder; the actual (re)install happens on the next start. */
    fun configure(i: Instance, type: ServerType, version: String, loader: String?): Instance {
        save(i.dir, metaOf(i) + mapOf("type" to type.name, "version" to version, "loader" to loader))
        return load(i.dir)
    }

    fun markInstalled(i: Instance, build: String): Instance {
        save(i.dir, metaOf(i) + ("installed" to "${i.wantedKey}|$build"))
        return load(i.dir)
    }

    /** Forces a fresh download (latest build) on the next start. */
    fun clearInstalled(i: Instance): Instance {
        save(i.dir, metaOf(i) + ("installed" to null))
        return load(i.dir)
    }

    fun rename(ctx: Context, i: Instance, newName: String): Instance {
        val wasActive = Settings.active(ctx) == i.name
        val dst = File(serversDir(ctx), uniqueName(ctx, newName, except = i.dir))
        if (dst == i.dir) return i
        if (!i.dir.renameTo(dst)) error("이름 변경 실패")
        if (wasActive) Settings.setActive(ctx, dst.name)
        return load(dst)
    }

    fun delete(ctx: Context, i: Instance) {
        if (!i.dir.deleteRecursively()) error("일부 파일을 지우지 못했습니다")
    }

    /**
     * Before multi-server support the only server lived in filesDir/server (Paper, version in paper.version as
     * "<version>-<build>"). Move it to servers/기본 서버 once, keeping the installed jar so it doesn't re-download.
     */
    @Synchronized fun migrateLegacy(ctx: Context) {
        val old = File(ctx.filesDir, "server")
        if (!old.isDirectory) return
        val dst = File(serversDir(ctx), uniqueName(ctx, "기본 서버"))
        if (!old.renameTo(dst)) return
        val pv = File(dst, "paper.version").takeIf { it.exists() }?.readText()?.trim()
        val version = pv?.substringBeforeLast('-')
        val build = pv?.substringAfterLast('-')
        save(dst, mapOf(
            "type" to ServerType.PAPER.name, "version" to version,
            "installed" to if (version != null && build != null && File(dst, "paper.jar").exists()) "PAPER|$version||$build" else null,
        ))
        File(dst, "paper.version").delete()
        if (File(dst, "eula.txt").takeIf { it.exists() }?.readLines()?.any { it.trim() == "eula=true" } == true) Settings.acceptEula(ctx)
        Settings.setActive(ctx, dst.name)
    }
}
