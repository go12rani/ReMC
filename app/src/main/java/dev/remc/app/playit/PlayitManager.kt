package dev.remc.app.playit

import android.content.Context
import dev.remc.app.server.ServerManager
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import kotlin.concurrent.thread

enum class PlayitState { NOT_LINKED, WAITING_APPROVAL, LINKED, STARTING, ONLINE, ERROR }

/**
 * External access through playit.gg: links this phone to a playit account (browser approval, no password in the app),
 * runs the bundled headless agent (libplayitd.so, built from upstream source) next to the Minecraft server, makes sure a
 * minecraft-java tunnel to 127.0.0.1:<server port> exists, and reports the public address.
 */
class PlayitManager private constructor(private val ctx: Context) {
    @Volatile var state = if (File(dir(ctx), "secret").exists()) PlayitState.LINKED else PlayitState.NOT_LINKED; private set
    @Volatile var claimUrl: String? = null; private set
    @Volatile var address: String? = null; private set
    @Volatile var message: String = ""; private set

    private val dir = dir(ctx)
    private val secretFile = File(dir, "secret")
    @Volatile private var process: Process? = null
    @Volatile private var linkThread: Thread? = null
    @Volatile private var generation = 0   // bumps on stop/unlink so stale threads exit

    private fun log(s: String) = ServerManager.get(ctx).log("[playit] $s")
    fun isLinked() = secretFile.exists()
    private fun secret() = secretFile.readText().trim()

    // ---------------------------------------------------------------- linking (claim flow)

    fun startLink() {
        if (state == PlayitState.WAITING_APPROVAL || isLinked()) return
        val gen = ++generation
        val code = ByteArray(5).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        claimUrl = "https://playit.gg/claim/$code"
        message = "링크를 열어 playit 계정(없으면 무료 가입)으로 승인해 주세요"
        state = PlayitState.WAITING_APPROVAL
        linkThread = thread(name = "playit-link") {
            try {
                // 1) wait until the user opens the link and accepts
                while (gen == generation) {
                    val r = PlayitApi.call("/claim/setup", JSONObject()
                        .put("code", code).put("agent_type", "self-managed").put("version", "ReMC 0.1.0"))
                    if (!r.ok) throw IllegalStateException("claim setup: ${r.failName}")
                    when (r.data as String) {
                        "UserAccepted" -> break
                        "UserRejected" -> throw IllegalStateException("승인이 거부되었습니다")
                        else -> Thread.sleep(2000)
                    }
                }
                // 2) exchange the accepted claim for the agent secret
                while (gen == generation) {
                    val r = PlayitApi.call("/claim/exchange", JSONObject().put("code", code))
                    if (r.ok) {
                        secretFile.writeText(r.obj().getString("secret_key"))
                        secretFile.setReadable(false, false); secretFile.setReadable(true, true)
                        claimUrl = null; message = "연결되었습니다. 서버를 시작하면 외부 주소가 나타납니다"
                        state = PlayitState.LINKED
                        log("linked to playit account")
                        return@thread
                    }
                    if (r.failName != "NotAccepted" && r.failName != "NotSetup") throw IllegalStateException("claim exchange: ${r.failName}")
                    Thread.sleep(2000)
                }
            } catch (e: Exception) {
                if (gen == generation) { state = PlayitState.NOT_LINKED; claimUrl = null; message = "연결 실패: ${e.message}" }
            }
        }
    }

    fun cancelLink() { generation++; claimUrl = null; if (!isLinked()) state = PlayitState.NOT_LINKED }

    /** Forget the account link (stops the agent too). The tunnel stays on the playit.gg account. */
    fun unlink() {
        stopDaemon()
        generation++
        secretFile.delete()
        address = null; claimUrl = null; message = ""
        state = PlayitState.NOT_LINKED
    }

    // ---------------------------------------------------------------- agent process + tunnel address

    fun startDaemon(serverPort: Int) {
        if (!isLinked() || process?.isAlive == true) return
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libplayitd.so")
        if (!bin.exists()) { message = "이 APK에는 playit 에이전트가 포함되어 있지 않습니다"; state = PlayitState.ERROR; return }
        val gen = ++generation
        state = PlayitState.STARTING; message = "playit 에이전트 시작 중…"; address = null
        thread(name = "playit-agent") {
            try {
                File(dir, "certs").mkdirs()
                val pb = ProcessBuilder(
                    bin.absolutePath, "--secret=${secret()}", "--platform-docker",
                    "--socket-path=${File(dir, "ipc.sock").absolutePath}",
                    "--cert-dir=${File(dir, "certs").absolutePath}",
                ).redirectErrorStream(true).directory(dir)
                pb.environment()["HOME"] = ctx.filesDir.absolutePath
                pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
                val p = pb.start(); process = p
                thread(name = "playit-log") {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        // never echo the secret if upstream ever logs it
                        log(line.replace(secret(), "***").take(300))
                    }
                }
                pollAddress(gen, p, serverPort)
                p.waitFor()
                log("agent exited (exit=${p.exitValue()})")
            } catch (e: Exception) {
                message = "에이전트 실행 실패: ${e.message}"; state = PlayitState.ERROR
                log("start failed: $e")
            } finally {
                process = null
                if (gen == generation && state != PlayitState.ERROR) { state = PlayitState.LINKED; address = null }
            }
        }
    }

    fun stopDaemon() {
        generation++
        process?.let { it.destroy(); Thread { Thread.sleep(2000); if (it.isAlive) it.destroyForcibly() }.start() }
        process = null
        if (isLinked()) { state = PlayitState.LINKED; address = null }
    }

    /** Polls /agents/rundata; creates the minecraft-java tunnel once if the account has none for this server. */
    private fun pollAddress(gen: Int, p: Process, serverPort: Int) {
        var triedCreate = false
        while (gen == generation && p.isAlive) {
            try {
                val r = PlayitApi.call("/agents/rundata", JSONObject(), secret())
                if (!r.ok) { message = "주소 조회 실패: ${r.failName}"; state = PlayitState.ERROR; Thread.sleep(15000); continue }
                val d = r.obj()
                val tunnels = d.optJSONArray("tunnels")
                var found: JSONObject? = null
                if (tunnels != null) for (i in 0 until tunnels.length()) {
                    val t = tunnels.getJSONObject(i)
                    if (t.optString("tunnel_type") == "minecraft-java" && t.optInt("local_port") == serverPort) { found = t; break }
                }
                if (found == null) {
                    if (!triedCreate) { triedCreate = true; createTunnel(d.getString("agent_id"), serverPort) }
                    else if (state != PlayitState.ERROR) message = "터널 생성을 기다리는 중…"
                } else {
                    val disabled = found.opt("disabled")
                    val domain = found.optString("custom_domain").takeIf { it.isNotEmpty() && it != "null" } ?: found.optString("assigned_domain")
                    val port = found.optJSONObject("port")?.optInt("from") ?: 25565
                    address = if (port == 25565) domain else "$domain:$port"
                    if (disabled != null && disabled != JSONObject.NULL) {
                        message = "터널이 비활성화되어 있습니다 (playit.gg 대시보드 확인)"; state = PlayitState.ERROR
                    } else {
                        message = "외부 접속 가능 (같은 와이파이가 아니어도 됩니다)"; state = PlayitState.ONLINE
                    }
                }
            } catch (e: Exception) {
                message = "네트워크 오류: ${e.message}"
            }
            Thread.sleep(if (address == null) 3000 else 20000)
        }
    }

    private fun createTunnel(agentId: String, serverPort: Int) {
        log("no minecraft-java tunnel for port $serverPort; creating one")
        val body = JSONObject()
            .put("name", "ReMC").put("tunnel_type", "minecraft-java").put("port_type", "tcp").put("port_count", 1)
            .put("origin", JSONObject().put("type", "agent").put("data", JSONObject()
                .put("agent_id", agentId).put("local_ip", "127.0.0.1").put("local_port", serverPort)))
            .put("enabled", true).put("alloc", JSONObject.NULL).put("firewall_id", JSONObject.NULL).put("proxy_protocol", JSONObject.NULL)
        val r = PlayitApi.call("/tunnels/create", body, secret())
        if (r.ok) { log("tunnel created"); return }
        val why = when (r.failName) {
            "RequiresVerifiedAccount" -> "playit.gg 계정의 이메일 인증이 필요합니다"
            "RequiresPlayitPremium" -> "이 터널은 playit 프리미엄이 필요합니다"
            else -> "자동 생성 실패(${r.failName})"
        }
        message = "$why — playit.gg 대시보드에서 Minecraft Java 터널을 직접 만들어도 됩니다 (로컬 127.0.0.1:$serverPort)"
        state = PlayitState.ERROR
        log("create tunnel failed: ${r.failName} data=${r.data}")
    }

    companion object {
        @Volatile private var inst: PlayitManager? = null
        fun get(ctx: Context): PlayitManager = inst ?: synchronized(this) { inst ?: PlayitManager(ctx.applicationContext).also { inst = it } }
        private fun dir(ctx: Context) = File(ctx.filesDir, "playit").apply { mkdirs() }
    }
}
