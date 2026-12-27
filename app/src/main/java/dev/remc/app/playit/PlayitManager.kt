package dev.remc.app.playit

import android.content.Context
import dev.remc.app.server.Props
import dev.remc.app.server.ServerManager
import dev.remc.app.server.State
import org.json.JSONObject
import java.io.File
import java.io.IOException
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
                // The user is in the browser meanwhile and the phone may switch networks: a failed poll is retried.
                var misses = 0
                fun poll(path: String, body: JSONObject): PlayitApi.Result? = try {
                    PlayitApi.call(path, body).also { misses = 0 }
                } catch (e: IOException) {
                    if (++misses >= MAX_MISSES) throw e
                    Thread.sleep(RETRY_MS); null
                }
                // 1) wait until the user opens the link and accepts
                while (gen == generation) {
                    val r = poll("/claim/setup", JSONObject()
                        .put("code", code).put("agent_type", "self-managed").put("version", "ReMC 0.2.0")) ?: continue
                    if (!r.ok) throw IllegalStateException("claim setup: ${r.failName}")
                    when (r.data as String) {
                        "UserAccepted" -> break
                        "UserRejected" -> throw IllegalStateException("승인이 거부되었습니다")
                        else -> Thread.sleep(2000)
                    }
                }
                // 2) exchange the accepted claim for the agent secret
                while (gen == generation) {
                    val r = poll("/claim/exchange", JSONObject().put("code", code)) ?: continue
                    if (gen != generation) return@thread
                    if (r.ok) {
                        secretFile.writeText(r.obj().getString("secret_key"))
                        secretFile.setReadable(false, false); secretFile.setReadable(true, true)
                        claimUrl = null; message = "연결되었습니다. 서버를 시작하면 외부 주소가 나타납니다"
                        state = PlayitState.LINKED
                        log("linked to playit account")
                        // the usual order is "server already running, now invite friends": don't ask for a restart
                        val mgr = ServerManager.get(ctx)
                        if (mgr.state == State.STARTING || mgr.state == State.RUNNING) mgr.current?.let { startDaemon(Props.port(it.dir)) }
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

    @Synchronized fun startDaemon(serverPort: Int) {
        if (!isLinked() || process?.isAlive == true) return
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libplayitd.so")
        if (!bin.exists()) { message = "이 APK에는 playit 에이전트가 포함되어 있지 않습니다"; state = PlayitState.ERROR; return }
        val gen = ++generation
        val key = secret()
        state = PlayitState.STARTING; message = "playit 에이전트 시작 중…"; address = null
        thread(name = "playit-agent") {
            // the agent should live as long as the server: bring it back if it dies on its own
            var wait = RESPAWN_MS
            while (gen == generation) {
                val t0 = System.currentTimeMillis()
                runAgent(gen, bin, key, serverPort)
                if (gen != generation) return@thread
                if (state != PlayitState.ERROR) { state = PlayitState.STARTING; message = "playit 에이전트가 꺼져서 다시 켜는 중…" }
                address = null
                if (System.currentTimeMillis() - t0 > 60_000) wait = RESPAWN_MS
                log("agent stopped; restarting in ${wait / 1000}s")
                val end = System.currentTimeMillis() + wait
                while (gen == generation && System.currentTimeMillis() < end) Thread.sleep(200)
                wait = minOf(wait * 2, 60_000)
            }
        }
    }

    /** One agent process from start to exit. Shared fields are touched only while [gen] is current: a restarted server has its own agent. */
    private fun runAgent(gen: Int, bin: File, key: String, serverPort: Int) {
        var p: Process? = null
        try {
            File(dir, "certs").mkdirs()
            val pb = ProcessBuilder(
                bin.absolutePath, "--secret=$key", "--platform-docker",
                "--socket-path=${File(dir, "ipc.sock").absolutePath}",
                "--cert-dir=${File(dir, "certs").absolutePath}",
            ).redirectErrorStream(true).directory(dir)
            pb.environment()["HOME"] = ctx.filesDir.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
            val started = pb.start(); p = started
            synchronized(this) {
                if (gen != generation) { started.destroy(); return }   // stopped while we were starting
                process = started
            }
            thread(name = "playit-log") {
                // destroy() closes the pipe while we read; an uncaught exception here would take the whole app down
                runCatching {
                    started.inputStream.bufferedReader().forEachLine { line ->
                        // never echo the secret if upstream ever logs it
                        log(line.replace(key, "***").take(300))
                    }
                }
            }
            pollAddress(gen, started, key, serverPort)
            log("agent exited (exit=${started.waitFor()})")
        } catch (e: Exception) {
            log("start failed: $e")
            if (gen == generation) { message = "에이전트 실행 실패: ${e.message}"; state = PlayitState.ERROR }
        } finally {
            synchronized(this) { if (process === p) process = null }
        }
    }

    @Synchronized fun stopDaemon() {
        generation++
        process?.let { it.destroy(); Thread { Thread.sleep(2000); if (it.isAlive) it.destroyForcibly() }.start() }
        process = null
        if (isLinked()) { state = PlayitState.LINKED; address = null }
    }

    /** Polls /agents/rundata; creates the minecraft-java tunnel once if the account has none for this server. */
    private fun pollAddress(gen: Int, p: Process, key: String, serverPort: Int) {
        var triedCreate = false
        while (gen == generation && p.isAlive) {
            try {
                val r = PlayitApi.call("/agents/rundata", JSONObject(), key)
                if (gen != generation) return
                if (!r.ok) { message = "주소 조회 실패: ${r.failName}"; state = PlayitState.ERROR; pause(gen, p, 15000); continue }
                val d = r.obj()
                val tunnels = d.optJSONArray("tunnels")
                var found: JSONObject? = null
                if (tunnels != null) for (i in 0 until tunnels.length()) {
                    val t = tunnels.getJSONObject(i)
                    if (t.optString("tunnel_type") == "minecraft-java" && t.optInt("local_port") == serverPort) { found = t; break }
                }
                if (found == null) {
                    if (!triedCreate) { triedCreate = true; createTunnel(d.getString("agent_id"), key, serverPort) }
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
                if (gen == generation) message = "네트워크 오류: ${e.message}"
            }
            pause(gen, p, if (address == null) 3000 else 20000)
        }
    }

    private fun pause(gen: Int, p: Process, ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (gen == generation && p.isAlive && System.currentTimeMillis() < end) Thread.sleep(200)
    }

    private fun createTunnel(agentId: String, key: String, serverPort: Int) {
        log("no minecraft-java tunnel for port $serverPort; creating one")
        val body = JSONObject()
            .put("name", "ReMC").put("tunnel_type", "minecraft-java").put("port_type", "tcp").put("port_count", 1)
            .put("origin", JSONObject().put("type", "agent").put("data", JSONObject()
                .put("agent_id", agentId).put("local_ip", "127.0.0.1").put("local_port", serverPort)))
            .put("enabled", true).put("alloc", JSONObject.NULL).put("firewall_id", JSONObject.NULL).put("proxy_protocol", JSONObject.NULL)
        val r = PlayitApi.call("/tunnels/create", body, key)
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
        private const val RETRY_MS = 3000L
        private const val MAX_MISSES = 20   // about a minute without network
        /** First delay before a dead agent is started again (doubles up to 60 s). Changed only by tests. */
        @Volatile internal var RESPAWN_MS = 5000L

        /** Tests only (each Robolectric test has a fresh Application). */
        internal fun resetForTests() { inst?.stopDaemon(); inst?.cancelLink(); inst = null }
        @Volatile private var inst: PlayitManager? = null
        fun get(ctx: Context): PlayitManager = inst ?: synchronized(this) { inst ?: PlayitManager(ctx.applicationContext).also { inst = it } }
        private fun dir(ctx: Context) = File(ctx.filesDir, "playit").apply { mkdirs() }
    }
}
