package dev.remc.app.server

import android.content.Context
import dev.remc.app.jre.JavaRuntime
import java.io.File

/** Puts the selected server software into an instance folder and builds its launch command. */
object Installer {
    private val JARS = mapOf(
        ServerType.PAPER to "paper.jar", ServerType.FOLIA to "folia.jar", ServerType.PURPUR to "purpur.jar",
        ServerType.FABRIC to "fabric-server-launch.jar", ServerType.VANILLA to "minecraft_server.jar",
    )

    /**
     * Downloads (and for Forge/NeoForge runs the installer). [runProcess] executes a command in the instance folder,
     * streams its output and returns the exit code — ServerManager provides it so "정지" can cancel an install.
     */
    fun install(
        ctx: Context, inst: Instance, jre: JavaRuntime, heapMb: Int, log: (String) -> Unit,
        cancelled: () -> Boolean = { false },
        runProcess: (List<String>, File) -> Int,
    ): Instance {
        val type = inst.type ?: error("서버 종류가 설정되지 않았습니다")
        val version = inst.version ?: error("버전이 설정되지 않았습니다")
        log("[remc] ${type.label} $version 정보 조회 중…")
        val art = Distros.of(type).resolve(version, inst.loader)
        if (art.note.isNotEmpty()) log("[remc] ${art.note}")

        if (!type.usesInstaller) {
            val jar = File(inst.dir, JARS.getValue(type))
            log("[remc] 다운로드: ${art.url}")
            Http.download(art.url, jar, art.algo, art.hash, cancelled) { log("[remc] $it") }
            // a type switch leaves the previous jar behind; it would only confuse people browsing the folder
            JARS.filterKeys { it != type }.values.forEach { File(inst.dir, it).delete() }
            log("[remc] ${type.label} $version 준비 완료")
            return Instances.markInstalled(inst, art.build)
        }

        // Forge / NeoForge: run their installer (`--installServer <dir>`); it writes run.sh, user_jvm_args.txt and libraries/.
        val installer = File(ctx.cacheDir, "remc-installer.jar")
        log("[remc] 설치기 다운로드: ${art.url}")
        Http.download(art.url, installer, art.algo, art.hash, cancelled) { log("[remc] $it") }
        File(inst.dir, "run.sh").delete()
        try {
            val l = JavaArgs.translate(
                listOf("-Xmx${heapMb}M", "-Djava.awt.headless=true", "-jar", installer.absolutePath, "--installServer", inst.dir.absolutePath),
                inst.dir,
            )
            log("[remc] ${type.label} 설치 중… (폰에서는 몇 분 걸립니다)")
            val code = runProcess(jre.command(l.jvm, l.main, l.args), inst.dir)
            if (code != 0 || !File(inst.dir, "run.sh").exists()) error("${type.label} 설치 실패 (exit=$code). 위 로그를 확인하세요")
        } finally {
            installer.delete()
            File(ctx.cacheDir, "remc-installer.jar.log").delete()
        }
        JARS.values.forEach { File(inst.dir, it).delete() }
        log("[remc] ${type.label} ${art.build} 설치 완료")
        return Instances.markInstalled(inst, art.build)
    }

    /** JVM options (beyond heap/base flags), main class and args for an installed instance. */
    fun launchSpec(inst: Instance): JavaArgs.Launch {
        val type = inst.type ?: error("서버 종류가 설정되지 않았습니다")
        if (type.usesInstaller) {
            val script = File(inst.dir, "run.sh").takeIf { it.exists() } ?: error("run.sh 가 없습니다 — 다시 설치가 필요합니다")
            val tokens = JavaArgs.expand(JavaArgs.fromRunScript(script.readText()), inst.dir)
            val l = JavaArgs.translate(tokens, inst.dir)
            return l.copy(args = l.args + "nogui")
        }
        val jar = File(inst.dir, JARS.getValue(type))
        if (!jar.exists()) error("${jar.name} 이 없습니다 — 다시 설치가 필요합니다")
        val (main, extra) = JavaArgs.manifestLaunch(jar)
        return JavaArgs.Launch(listOf("-Djava.class.path=${jar.absolutePath}") + extra, main, listOf("nogui"))
    }
}
