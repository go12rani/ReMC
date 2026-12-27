package dev.remc.app.server

import android.content.Context
import dev.remc.app.ui.Fmt
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** World backups as zip files in filesDir/remc/backups (visible in the Files app next to the servers). */
object Backup {
    private const val KEEP = 10
    private val SMALL_FILES = listOf("server.properties", "ops.json", "whitelist.json", "banned-players.json", "banned-ips.json", "remc.properties")

    /** World folders: level-name (+ Paper-style _nether/_the_end siblings). */
    fun worldDirs(dir: File): List<File> {
        val level = Props.get(dir, "level-name")?.ifBlank { null } ?: "world"
        return listOf(level, "${level}_nether", "${level}_the_end").map { File(dir, it) }.filter { it.isDirectory }
    }

    fun hasWorld(dir: File) = worldDirs(dir).isNotEmpty()

    fun list(ctx: Context, inst: Instance): List<File> {
        val re = Regex("^" + Regex.escape(inst.name) + "_\\d{8}-\\d{6}_[a-z]+\\.zip$")
        return Instances.backupsDir(ctx).listFiles()?.filter { re.matches(it.name) }?.sortedByDescending { it.lastModified() }.orEmpty()
    }

    /** Null if [f] is gone. One that exists but can't be opened was being swapped just now — or is a real error (thrown). */
    private fun open(f: File): FileInputStream? {
        repeat(20) {
            try { return f.inputStream() } catch (_: FileNotFoundException) { if (!f.exists()) return null }
            Thread.sleep(5)
        }
        return f.inputStream()
    }

    /**
     * Zips worlds + small config files. If [mgr] is running this very instance, saving is paused around the copy
     * (save-off / save-all flush / save-on) so region files aren't caught half-written. Blocking.
     */
    @Synchronized fun create(ctx: Context, inst: Instance, reason: String, mgr: ServerManager?, log: (String) -> Unit): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val out = File(Instances.backupsDir(ctx), "${inst.name}_${stamp}_$reason.zip")
        val mine = mgr != null && mgr.state != State.STOPPED && mgr.current?.dir == inst.dir
        if (mine && (mgr!!.state == State.STARTING || mgr.state == State.STOPPING)) error("서버가 켜지거나 꺼지는 중입니다. 끝난 뒤에 다시 백업하세요")
        val live = mine && mgr!!.state == State.RUNNING
        if (live) {
            mgr!!.sendCommand("save-off")
            log("[remc] 백업 준비: 월드 저장 중…")
            if (!mgr.waitForLine(listOf("Saved the game", "saved the game"), 60_000) { mgr.sendCommand("save-all flush") })
                log("[remc] 저장 완료 메시지를 못 봤지만 백업을 계속합니다")
        }
        val tmp = File(out.parentFile, out.name + ".part")
        try {
            val worlds = worldDirs(inst.dir)
            log("[remc] 백업 중: ${worlds.joinToString { it.name }.ifEmpty { "(월드 없음)" }} → ${out.name}")
            ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
                fun add(f: File) {
                    val rel = f.relativeTo(inst.dir).path
                    if (f.isDirectory) { f.listFiles()?.forEach { add(it) }; return }
                    if (f.name == "session.lock") return
                    // a running server replaces small files (playerdata, *_old) at any time: one that is gone is not a failure
                    val ins = open(f) ?: return
                    ins.use {
                        zip.putNextEntry(ZipEntry(rel).apply { time = f.lastModified() })
                        it.copyTo(zip)
                        zip.closeEntry()
                    }
                }
                worlds.forEach { add(it) }
                SMALL_FILES.map { File(inst.dir, it) }.filter { it.isFile }.forEach { add(it) }
            }
            if (!tmp.renameTo(out)) error("백업 파일 이동 실패")
        } finally {
            tmp.delete()   // only still there if something failed (e.g. storage full)
            if (live) mgr!!.sendCommand("save-on")
        }
        list(ctx, inst).drop(KEEP).forEach { it.delete() }
        log("[remc] 백업 완료: ${out.name} (${Fmt.bytes(out.length())}, 최근 ${KEEP}개 보관)")
        return out
    }
}
