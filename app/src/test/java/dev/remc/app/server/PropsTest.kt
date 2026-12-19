package dev.remc.app.server

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PropsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun managedKeysRespectUserEdits() {
        val dir = tmp.newFolder()
        Props.applyManaged(dir, mapOf("view-distance" to "10", "enable-rcon" to "false"))
        assertEquals("10", Props.get(dir, "view-distance"))
        // the server rewrites the file with its own keys; the user changes view-distance by hand
        val f = File(dir, "server.properties")
        f.writeText(f.readText().replace("view-distance=10", "view-distance=4") + "motd=hello\\: world\n")
        // RCON turned on in the app + a different plan
        Props.applyManaged(dir, mapOf("view-distance" to "8", "enable-rcon" to "true", "rcon.password" to "pw"))
        assertEquals("4", Props.get(dir, "view-distance"))   // user edit wins
        assertEquals("true", Props.get(dir, "enable-rcon"))  // still ours -> updated
        assertEquals("pw", Props.get(dir, "rcon.password"))
        assertEquals("hello: world", Props.get(dir, "motd"))
        // and the user edit keeps winning on later runs
        Props.applyManaged(dir, mapOf("view-distance" to "6", "enable-rcon" to "false"))
        assertEquals("4", Props.get(dir, "view-distance"))
        assertEquals("false", Props.get(dir, "enable-rcon"))
        assertEquals(25565, Props.port(dir))
    }
}
