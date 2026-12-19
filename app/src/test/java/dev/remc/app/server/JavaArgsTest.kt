package dev.remc.app.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/** Uses the real run.sh / argfiles written by the Forge 1.20.1, Forge 26.3 and NeoForge 26.3 installers (fixtures). */
class JavaArgsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fixture(name: String) = File(javaClass.classLoader!!.getResource("fixtures/$name")!!.toURI())

    /** Lays the fixture files out the way the installer does: run.sh + user_jvm_args.txt in root, unix_args in libraries/. */
    private fun install(fix: String, argsPath: String): File {
        val dir = tmp.newFolder()
        fixture("$fix/run.sh").copyTo(File(dir, "run.sh"))
        fixture("$fix/user_jvm_args.txt").copyTo(File(dir, "user_jvm_args.txt"))
        fixture("$fix/unix_args.txt").copyTo(File(dir, argsPath))
        return dir
    }

    private fun launch(dir: File) =
        JavaArgs.translate(JavaArgs.expand(JavaArgs.fromRunScript(File(dir, "run.sh").readText()), dir), dir)

    @Test fun argFileSyntax() {
        assertEquals(listOf("-a", "b c", "d\"e", "-Xmx1G"), JavaArgs.parseArgFile("# comment -x\n-a \"b c\" 'd\"e'\n  # another\n-Xmx1G # trailing\n"))
        assertEquals(emptyList<String>(), JavaArgs.parseArgFile("# A good default\n# -Xmx4G\n"))
    }

    @Test fun forge1201ModulePathLaunch() {
        val dir = install("forge-1.20.1-47.4.28", "libraries/net/minecraftforge/forge/1.20.1-47.4.28/unix_args.txt")
        val l = launch(dir)
        assertEquals("cpw.mods.bootstraplauncher.BootstrapLauncher", l.main)
        assertEquals(listOf("--launchTarget", "forgeserver", "--fml.forgeVersion", "47.4.28", "--fml.mcVersion", "1.20.1",
            "--fml.forgeGroup", "net.minecraftforge", "--fml.mcpVersion", "20230612.114412"), l.args)
        assertTrue(l.jvm.any { it.startsWith("--module-path=libraries/cpw/mods/bootstraplauncher/") })
        assertTrue("--add-modules=ALL-MODULE-PATH" in l.jvm)
        assertTrue("--add-opens=java.base/java.util.jar=cpw.mods.securejarhandler" in l.jvm)
        assertTrue("--add-exports=jdk.naming.dns/com.sun.jndi.dns=java.naming" in l.jvm)
        assertTrue("-DlibraryDirectory=libraries" in l.jvm)
        // every option must be a single JavaVMOption string the JVM accepts (no bare "-p"/"--add-opens" left over)
        assertFalse(l.jvm.any { it == "-p" || it == "--add-opens" || it == "--add-modules" || it == "--add-exports" })
    }

    @Test fun neoforge263ClasspathLaunch() {
        val dir = install("neoforge-26.3.0.119", "libraries/net/neoforged/neoforge/26.3.0.119/unix_args.txt")
        val l = launch(dir)
        assertEquals("net.neoforged.fml.startup.Server", l.main)
        assertEquals(listOf("--fml.neoForgeVersion", "26.3.0.119", "--fml.mcVersion", "26.3", "--fml.neoFormVersion", "1"), l.args)
        assertTrue(l.jvm[0].startsWith("-Djava.class.path=libraries/net/neoforged/fancymodloader/"))
        assertTrue("--add-opens=java.base/java.lang.invoke=ALL-UNNAMED" in l.jvm)
    }

    @Test fun forge263ShimJarLaunch() {
        val dir = install("forge-26.3-66.1.13", "libraries/net/minecraftforge/forge/26.3-66.1.13/unix_args.txt")
        // same manifest shape as the real forge-26.3-66.1.13-shim.jar
        val mf = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.MAIN_CLASS] = "net.minecraftforge.bootstrap.shim.Main"
            mainAttributes[Attributes.Name.CLASS_PATH] = "libraries/a.jar libraries/b.jar"
        }
        JarOutputStream(File(dir, "forge-26.3-66.1.13-shim.jar").outputStream(), mf).close()
        // run.sh has a `--onlyCheckJava` line first; we must take the real launch line
        assertTrue(File(dir, "run.sh").readText().contains("--onlyCheckJava"))
        val l = launch(dir)
        assertEquals("net.minecraftforge.bootstrap.shim.Main", l.main)
        assertEquals(emptyList<String>(), l.args)
        assertEquals("-Djava.class.path=" + File(dir, "forge-26.3-66.1.13-shim.jar").path, l.jvm[0])
        assertTrue("-XX:+UseCompactObjectHeaders" in l.jvm)
        assertTrue("-Djava.net.preferIPv6Addresses=system" in l.jvm)
    }

    @Test fun userJvmArgsAreKept() {
        val dir = install("forge-1.20.1-47.4.28", "libraries/net/minecraftforge/forge/1.20.1-47.4.28/unix_args.txt")
        File(dir, "user_jvm_args.txt").appendText("\n-Xmx2G\n")
        assertTrue("-Xmx2G" in launch(dir).jvm)
    }

    @Test fun manifestOptionsLikeJavaJar() {
        val jar = tmp.newFile("x.jar")
        val mf = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.MAIN_CLASS] = "net.fabricmc.installer.ServerLauncher"
            mainAttributes.putValue("Enable-Native-Access", "ALL-UNNAMED")
            mainAttributes.putValue("Add-Opens", "java.base/java.lang java.base/java.util")
        }
        JarOutputStream(jar.outputStream(), mf).close()
        val (main, opts) = JavaArgs.manifestLaunch(jar)
        assertEquals("net.fabricmc.installer.ServerLauncher", main)
        assertEquals(listOf("--enable-native-access=ALL-UNNAMED", "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.util=ALL-UNNAMED"), opts)
    }
}
