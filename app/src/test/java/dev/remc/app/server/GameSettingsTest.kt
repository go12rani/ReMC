package dev.remc.app.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameSettingsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A file as a 26.x server writes it (escaped colons, \u escapes, comments). */
    private fun serverWritten(dir: File) = File(dir, "server.properties").writeText(
        "#Minecraft server properties\n#Fri Dec 19 04:00:00 KST 2026\nlevel-type=minecraft\\:normal\nmotd=\\uC548\\uB155 \\uC11C\\uBC84\nmax-players=20\nview-distance=6\nserver-port=25565\n"
    )

    @Test fun readsWhatTheServerWrote() {
        val d = tmp.newFolder(); serverWritten(d)
        val p = Props.read(d)
        assertEquals("minecraft:normal", p["level-type"])
        assertEquals("안녕 서버", p["motd"])
    }

    @Test fun updateKeepsCommentsOrderAndEscapes() {
        val d = tmp.newFolder(); serverWritten(d)
        Props.update(d, mapOf("motd" to "친구들 서버: 어서와!", "pvp" to "false", "server-port" to null))
        val text = File(d, "server.properties").readText()
        assertTrue(text.startsWith("#Minecraft server properties\n#Fri"))
        assertTrue("ASCII only", text.all { it.code < 128 })
        assertTrue(text.contains("level-type=minecraft\\:normal"))
        assertFalse(text.contains("server-port"))
        assertTrue(text.lines().indexOfFirst { it.startsWith("motd=") } == 3)   // edited in place
        assertEquals("친구들 서버: 어서와!", Props.read(d)["motd"])
        assertEquals("false", Props.read(d)["pvp"])
        Props.update(d, mapOf("level-seed" to " leading space\\back"))
        assertEquals(" leading space\\back", Props.read(d)["level-seed"])
    }

    @Test fun currentPrefersPendingThenFileThenTunedThenDefault() {
        val d = tmp.newFolder(); serverWritten(d)
        val tuned = mapOf("view-distance" to "8", "simulation-distance" to "5", "max-players" to "4")
        val c = GameSettings.current(d, tuned)
        assertEquals("6", c["view-distance"])          // file
        assertEquals("5", c["simulation-distance"])     // tuned (not in file yet)
        assertEquals("easy", c["difficulty"])           // Minecraft default
        assertEquals("안녕 서버", c["motd"])
    }

    @Test fun automaticKeysAreThoseStillManagedByReMC() {
        val d = tmp.newFolder()
        val tuned = mapOf("view-distance" to "6", "simulation-distance" to "5", "max-players" to "4")
        Props.applyManaged(d, tuned)
        assertEquals(tuned.keys, GameSettings.automatic(d, tuned))
        GameSettings.save(d, mapOf("max-players" to "10"), running = false, tuned = tuned)
        assertEquals(setOf("view-distance", "simulation-distance"), GameSettings.automatic(d, tuned))
        // ReMC must not undo the user's choice on the next launch, even with a different phone tier
        Props.applyManaged(d, tuned + ("max-players" to "6"))
        assertEquals("10", Props.read(d)["max-players"])
        // ...and a value the user picked that happens to equal the old automatic one stays theirs too
        GameSettings.save(d, mapOf("view-distance" to "7"), running = false, tuned = tuned)
        GameSettings.save(d, mapOf("view-distance" to "6"), running = false, tuned = tuned)
        Props.applyManaged(d, tuned + ("view-distance" to "9"))
        assertEquals("6", Props.read(d)["view-distance"])
    }

    @Test fun saveWhileStoppedWritesOnlyChanges() {
        val d = tmp.newFolder(); serverWritten(d)
        val before = File(d, "server.properties").readText()
        val r0 = GameSettings.save(d, GameSettings.current(d), running = false)
        assertEquals(0, r0.saved)
        assertEquals(before, File(d, "server.properties").readText())
        val r = GameSettings.save(d, mapOf("difficulty" to "hard", "white-list" to "true", "max-players" to " 8 "), running = false)
        assertEquals(4, r.saved)                      // + enforce-whitelist
        assertFalse(r.needsRestart)
        val p = Props.read(d)
        assertEquals("hard", p["difficulty"]); assertEquals("true", p["enforce-whitelist"]); assertEquals("8", p["max-players"])
        assertTrue(GameSettings.pending(d).isEmpty())
    }

    @Test fun saveWhileRunningSurvivesTheServerRewritingItsFile() {
        val d = tmp.newFolder(); serverWritten(d)
        val sent = ArrayList<String>()
        val r = GameSettings.save(d, mapOf("difficulty" to "hard", "white-list" to "true", "gamemode" to "creative", "max-players" to "8", "pvp" to "false"),
            running = true) { sent += it; true }
        assertEquals(listOf("difficulty hard", "whitelist on", "defaultgamemode creative"), sent)
        assertEquals(listOf("난이도", "화이트리스트", "게임 모드"), r.appliedLive)
        assertTrue(r.needsRestart)
        // the running server rewrites server.properties from memory (e.g. on /whitelist on) -> our edits vanish from the file
        serverWritten(d)
        assertEquals("8", GameSettings.current(d)["max-players"])   // the screen still shows the user's values
        GameSettings.applyPending(d)                                   // what ServerManager does right before the next launch
        val p = Props.read(d)
        assertEquals("8", p["max-players"]); assertEquals("false", p["pvp"]); assertEquals("hard", p["difficulty"]); assertEquals("creative", p["gamemode"])
        assertTrue(GameSettings.pending(d).isEmpty())
    }

    @Test fun validation() {
        assertNull(GameSettings.validate("max-players", "12"))
        assertNotNull(GameSettings.validate("max-players", "0"))
        assertNotNull(GameSettings.validate("max-players", "많이"))
        assertNotNull(GameSettings.validate("server-port", "8080"))     // the web panel's port
        assertNotNull(GameSettings.validate("server-port", "25575"))    // RCON
        assertNotNull(GameSettings.validate("difficulty", "nightmare"))
        assertNotNull(GameSettings.validate("motd", "두 줄\n안 됨"))
        assertNotNull(GameSettings.validate("rcon.password", "x"))     // not something this screen edits
        assertNull(GameSettings.validate("level-seed", ""))
        assertTrue(GameSettings.NAME.matches("Steve_99")); assertFalse(GameSettings.NAME.matches("스티브")); assertFalse(GameSettings.NAME.matches("a b"))
    }

    /** Imported / hand-edited files may hold values outside our lists and limits. */
    @Test fun foreignValuesDoNotBlockSavingOthers() {
        val d = tmp.newFolder()
        File(d, "server.properties").writeText("max-players=500\nserver-port=80\nlevel-type=default\npvp=TRUE\n")
        val cur = GameSettings.current(d)
        assertEquals("true", cur["pvp"])
        val type = GameSettings.field("level-type")!!
        assertTrue(GameSettings.choices(type, "default").any { it.first == "default" })
        assertEquals(type.choices, GameSettings.choices(type, "minecraft:flat"))
        assertEquals(1, GameSettings.save(d, cur + ("difficulty" to "hard"), running = false).saved)
        assertEquals("500", Props.read(d)["max-players"]); assertEquals("default", Props.read(d)["level-type"])
        assertEquals("max-players", GameSettings.invalid(d, cur + ("max-players" to "501"))?.first)
    }

    @Test fun onlyRealRestartEditsAskForARestart() {
        val d = tmp.newFolder(); serverWritten(d)
        GameSettings.save(d, mapOf("difficulty" to "hard", "white-list" to "true"), running = true) { true }
        assertFalse(GameSettings.waitsForRestart(d))
        GameSettings.save(d, mapOf("pvp" to "false"), running = true) { true }
        assertTrue(GameSettings.waitsForRestart(d))
    }
}
