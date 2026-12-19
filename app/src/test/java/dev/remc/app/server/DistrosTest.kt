package dev.remc.app.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parses trimmed copies of the real API responses (fetched 2026-12-19) through a fake HTTP getter. */
class DistrosTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("fixtures/$name")!!.readText()

    private fun fake(vararg routes: Pair<String, String>): (String) -> String = { url ->
        routes.firstOrNull { url == it.first }?.second?.let { res(it) } ?: error("unexpected request: $url")
    }

    @Test fun versionCompare() {
        assertTrue(Versions.compare("26.4.1", "26.4") > 0)
        assertTrue(Versions.compare("26.1", "1.21.11") > 0)
        assertTrue(Versions.compare("1.21.11", "1.21.9") > 0)
        assertTrue(Versions.compare("26.4.1.3-beta", "26.4.1.3") < 0)
        assertEquals(0, Versions.compare("1.20", "1.20.0"))
        assertTrue(Versions.isRelease("26.4.1")); assertFalse(Versions.isRelease("26.4-rc-1")); assertFalse(Versions.isRelease("1.21.11-pre5"))
        assertTrue(Versions.isLegacy("1.16.5")); assertTrue(Versions.isLegacy("1.12.2"))
        assertFalse(Versions.isLegacy("1.17")); assertFalse(Versions.isLegacy("26.1"))
    }

    @Test fun paper() {
        val api = "https://fill.papermc.io/v3/projects/paper"
        val d = PaperFill("paper", fake(
            "$api/versions" to "paper-versions.json",
            "$api/versions/26.4.1/builds" to "paper-builds-26.4.1.json",
            "$api/versions/26.4/builds" to "paper-builds-26.4.json",
            "$api/versions/26.3/builds" to "paper-builds-26.3.json",
        ))
        val vs = d.versions()
        assertEquals("26.4.1", vs.first().id)
        assertTrue(vs.none { it.id.contains("rc") || it.id.contains("pre") })
        assertEquals(25, vs.first().javaMin)
        // 26.4.1 only has ALPHA builds -> the default is the newest version with a STABLE build
        assertEquals("26.3", d.recommended(vs))
        val a = d.resolve("26.3", null)
        assertEquals("SHA-256", a.algo); assertEquals(64, a.hash!!.length)
        assertTrue(a.url.startsWith("https://fill-data.papermc.io/"))
        assertTrue(a.note.contains("안정"))
        // an ALPHA-only version still resolves, flagged as experimental
        assertTrue(d.resolve("26.4.1", null).note.contains("ALPHA"))
    }

    @Test fun purpur() {
        val api = "https://api.purpurmc.org/v2/purpur"
        val d = Purpur(fake(api to "purpur.json", "$api/26.3" to "purpur-26.3.json", "$api/26.3/2662" to "purpur-26.3-2662.json"))
        val vs = d.versions()
        assertEquals("26.4.1", vs.first().id)
        assertEquals("26.3", d.recommended(vs))
        val a = d.resolve("26.3", null)
        assertEquals("$api/26.3/2662/download", a.url)
        assertEquals("MD5", a.algo); assertEquals("ac6615584dee8a92947ae2e5c927c2d1", a.hash)
    }

    @Test fun fabric() {
        val api = "https://meta.fabricmc.net/v2/versions"
        val d = Fabric(fake("$api/game" to "fabric-game.json", "$api/installer" to "fabric-installer.json", "$api/loader/26.4.1" to "fabric-loader-26.4.1.json"))
        val vs = d.versions()
        assertEquals("26.4.1", vs.first().id)
        assertTrue(vs.none { it.id.contains("rc") })
        val ls = d.loaders("26.4.1")
        assertEquals("0.20.1", d.recommendedLoader("26.4.1", ls))
        // installer 2.0.0 is not stable -> 1.1.2
        assertEquals("$api/loader/26.4.1/0.20.1/1.1.2/server/jar", d.resolve("26.4.1", "0.20.1").url)
    }

    @Test fun vanilla() {
        val d = Vanilla(fake(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json" to "mojang-manifest.json",
            "https://piston-meta.mojang.com/v1/packages/2e78ccd27d8b41f8450ba452a9d47689ee544578/26.4.1.json" to "mojang-26.4.1.json",
        ))
        val vs = d.versions()
        assertEquals("26.4.1", d.recommended(vs))
        assertTrue(vs.any { it.id == "1.12.2" })
        val a = d.resolve("26.4.1", null)
        assertEquals("SHA-1", a.algo); assertEquals("20079a472e74225dc17f924ae69eb7710b372f58", a.hash)
        assertTrue(a.note.contains("25"))
    }

    @Test fun forge() {
        val maven = "https://maven.minecraftforge.net/net/minecraftforge/forge"
        val d = Forge(fake(
            "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json" to "forge-promos.json",
            "$maven/maven-metadata.xml" to "forge-maven-metadata.xml",
        ))
        val vs = d.versions().map { it.id }
        assertEquals("26.4.1", vs.first())
        assertTrue("1.20.1" in vs)
        assertFalse("1.16.5" in vs)   // pre-1.17 Forge can't run on Java 25
        val ls = d.loaders("26.3")
        assertEquals("66.1.13", d.recommendedLoader("26.3", ls))
        assertTrue(ls.first { it.id == "66.1.13" }.note.isNotEmpty())
        assertEquals(ls.map { it.id }, ls.map { it.id }.sortedWith(Versions.desc))
    }

    @Test fun neoforgeVersionMapping() {
        assertEquals("1.21.1", NeoForge.mcOf("21.1.77"))
        assertEquals("1.21", NeoForge.mcOf("21.0.167"))
        assertEquals("1.20.2", NeoForge.mcOf("20.2.3-beta"))
        assertEquals("26.1", NeoForge.mcOf("26.1.0.19-beta"))
        assertEquals("26.4.1", NeoForge.mcOf("26.4.1.3-beta"))
        assertEquals("26.3", NeoForge.mcOf("26.3.0.119"))
        assertNull(NeoForge.mcOf("26.1.0.0-alpha.1+snapshot-1"))
        assertNull(NeoForge.mcOf("0.25w14craftmine.3-beta"))

        val d = NeoForge(fake("https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml" to "neoforge-maven-metadata.xml"))
        val vs = d.versions().map { it.id }
        assertEquals("26.4.1", vs.first())
        assertTrue("26.3" in vs && "1.21.1" in vs && "1.20.2" in vs)
        val ls = d.loaders("26.3")
        assertEquals("26.3.0.119", d.recommendedLoader("26.3", ls))
        assertTrue(ls.all { NeoForge.mcOf(it.id) == "26.3" })
    }
}
