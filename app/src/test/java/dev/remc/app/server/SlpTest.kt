package dev.remc.app.server

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Fake status responder that parses our packets the way a vanilla server does (VarInt-framed handshake + request). */
class SlpTest {
    private fun DataInputStream.varInt(): Int {
        var r = 0; var s = 0
        while (true) { val b = readUnsignedByte(); r = r or ((b and 0x7F) shl s); if (b and 0x80 == 0) return r; s += 7 }
    }
    private fun ByteArrayOutputStream.varInt(v: Int) { var x = v; while (true) { if (x and 0x7F.inv() == 0) { write(x); return }; write((x and 0x7F) or 0x80); x = x ushr 7 } }

    @Test fun pingParsesStatus() {
        val ss = ServerSocket(0)
        val port = ss.localPort
        var seen = ""
        val t = thread {
            ss.accept().use { s ->
                val ins = DataInputStream(s.getInputStream())
                ins.varInt(); val id = ins.varInt(); val proto = ins.varInt()
                val host = String(ByteArray(ins.varInt()).also { ins.readFully(it) })
                val p = ins.readUnsignedShort(); val next = ins.varInt()
                ins.varInt(); val req = ins.varInt()
                seen = "$id $proto $host $p $next $req"
                val json = """{"version":{"name":"Paper 26.3","protocol":775},"players":{"max":12,"online":2,"sample":[{"name":"Alex","id":"0"},{"name":"스티브","id":"1"}]},"description":"hi"}"""
                val body = ByteArrayOutputStream().apply { varInt(0); val b = json.toByteArray(); varInt(b.size); write(b) }.toByteArray()
                s.getOutputStream().write(ByteArrayOutputStream().apply { varInt(body.size); write(body) }.toByteArray())
            }
        }
        val st = Slp.ping(port)!!
        t.join(); ss.close()
        assertEquals("0 -1 127.0.0.1 $port 1 0", seen)
        assertEquals(2, st.online); assertEquals(12, st.max)
        assertEquals(listOf("Alex", "스티브"), st.names)
        assertEquals("Paper 26.3", st.version)
    }
}
