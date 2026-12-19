package dev.remc.app.testing

import dev.remc.app.server.Distros
import dev.remc.app.server.PaperFill
import dev.remc.app.server.ServerType

/** Trimmed real API responses from src/test/resources/fixtures, served by a fake HTTP getter. */
object Fixtures {
    fun text(name: String) = Fixtures::class.java.classLoader!!.getResource("fixtures/$name")!!.readText()

    fun routes(vararg r: Pair<String, String>): (String) -> String = { url ->
        r.firstOrNull { it.first == url }?.second?.let(::text) ?: error("unexpected request: $url")
    }

    /** Paper distro backed by fixtures (what the version picker shows by default). */
    fun installPaper() {
        val api = "https://fill.papermc.io/v3/projects/paper"
        Distros.overrideForTests(ServerType.PAPER, PaperFill("paper", routes(
            "$api/versions" to "paper-versions.json",
            "$api/versions/26.4.1/builds" to "paper-builds-26.4.1.json",
            "$api/versions/26.4/builds" to "paper-builds-26.4.json",
            "$api/versions/26.3/builds" to "paper-builds-26.3.json",
        )))
    }
}
