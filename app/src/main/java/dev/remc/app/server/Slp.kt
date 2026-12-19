package dev.remc.app.server

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Minecraft Java "Server List Ping" (handshake state 1 + status request) — the same thing the multiplayer screen does.
 * Works for every server type and never touches the console. Returns null if the server doesn't answer.
 */
object Slp {
    data class Status(val online: Int, val max: Int, val names: List<String>, val version: String)

    private fun ByteArrayOutputStream.varInt(v: Int) {
        var x = v
        while (true) {
            if (x and 0x7F.inv() == 0) { write(x); return }
            write((x and 0x7F) or 0x80); x = x ushr 7
        }
    }

    private fun DataInputStream.varInt(): Int {
        var r = 0; var shift = 0
        while (true) {
            val b = readUnsignedByte()
            r = r or ((b and 0x7F) shl shift)
            if (b and 0x80 == 0) return r
            shift += 7; if (shift > 35) error("VarInt too big")
        }
    }

    private fun packet(body: ByteArrayOutputStream.() -> Unit): ByteArray {
        val b = ByteArrayOutputStream().apply(body).toByteArray()
        return ByteArrayOutputStream().apply { varInt(b.size); write(b) }.toByteArray()
    }

    fun ping(port: Int, host: String = "127.0.0.1", timeoutMs: Int = 2000): Status? = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeoutMs); s.soTimeout = timeoutMs
            val out = DataOutputStream(s.getOutputStream())
            out.write(packet {
                varInt(0x00); varInt(-1)                     // handshake, protocol -1 = "just asking"
                val h = host.toByteArray(); varInt(h.size); write(h)
                write(port shr 8 and 0xFF); write(port and 0xFF)
                varInt(1)                                    // next state: status
            })
            out.write(packet { varInt(0x00) })               // status request
            out.flush()
            val ins = DataInputStream(s.getInputStream())
            ins.varInt()                                     // packet length
            if (ins.varInt() != 0x00) return null
            val len = ins.varInt()
            if (len <= 0 || len > 1 shl 21) return null
            val json = JSONObject(String(ByteArray(len).also { ins.readFully(it) }, Charsets.UTF_8))
            val pl = json.optJSONObject("players")
            val sample = pl?.optJSONArray("sample")
            val names = (0 until (sample?.length() ?: 0)).mapNotNull { sample!!.optJSONObject(it)?.optString("name") }
            Status(pl?.optInt("online") ?: 0, pl?.optInt("max") ?: 0, names, json.optJSONObject("version")?.optString("name").orEmpty())
        }
    }.getOrNull()
}
