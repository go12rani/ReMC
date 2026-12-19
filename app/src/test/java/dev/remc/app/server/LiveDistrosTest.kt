package dev.remc.app.server

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Against the real download APIs (network): `gradle :app:testDebugUnitTest -Premc.live=true --tests '*LiveDistrosTest*'`.
 * For every server type: list versions, pick the default the app would pick, resolve it and download the file with the
 * same hash check the phone uses, then check it is a jar with the expected entry point. Skipped unless remc.live=true.
 */
class LiveDistrosTest {
    private val out = File("build/live").apply { mkdirs() }
    private val report = StringBuilder()

    @Before fun live() = assumeTrue("set -Premc.live=true", System.getProperty("remc.live") == "true")

    private fun check(t: ServerType, mainClass: String?) {
        val d = Distros.of(t)
        val vs = d.versions()
        assertTrue("$t: no versions", vs.isNotEmpty())
        val game = d.recommended(vs)
        assertNotNull("$t: no default version", game)
        val gv = vs.first { it.id == game }
        assertTrue("$t $game needs Java ${gv.javaMin}", (gv.javaMin ?: 0) <= 25)
        val loader = if (t.loaderLabel != null) d.recommendedLoader(game!!, d.loaders(game)).also { assertNotNull("$t: no loader for $game", it) } else null
        val art = d.resolve(game!!, loader)
        assertTrue(art.url.startsWith("https://"))
        val f = File(out, "${t.name.lowercase()}-$game.jar")
        val t0 = System.currentTimeMillis()
        Http.download(art.url, f, art.algo, art.hash) {}
        val secs = (System.currentTimeMillis() - t0) / 1000
        val main = ZipFile(f).use { z -> z.getInputStream(z.getEntry("META-INF/MANIFEST.MF")).bufferedReader().readText() }
            .lines().firstOrNull { it.startsWith("Main-Class:") }?.substringAfter(":")?.trim()
        if (mainClass != null) assertTrue("$t main class $main", main == mainClass)
        report.appendLine("$t  newest=${vs.first().id}  default=$game${loader?.let { " loader=$it" } ?: ""}  build=${art.build}  " +
            "${art.algo ?: "no hash"}  ${f.length() / 1024}KB in ${secs}s  Main-Class=$main ${art.note}")
        println(report.lines().last { it.isNotBlank() })
        File(out, "report.txt").appendText(report.toString()); report.clear()
    }

    @Test fun paper() = check(ServerType.PAPER, "io.papermc.paperclip.Main")
    @Test fun folia() = check(ServerType.FOLIA, "io.papermc.paperclip.Main")
    @Test fun purpur() = check(ServerType.PURPUR, "io.papermc.paperclip.Main")
    @Test fun vanilla() = check(ServerType.VANILLA, "net.minecraft.bundler.Main")
    @Test fun fabric() = check(ServerType.FABRIC, "net.fabricmc.installer.ServerLauncher")
    @Test fun forge() = check(ServerType.FORGE, "net.minecraftforge.installer.SimpleInstaller")
    @Test fun neoforge() = check(ServerType.NEOFORGE, "net.minecraftforge.installer.SimpleInstaller")   // NeoForge kept the package of its installer fork
}
