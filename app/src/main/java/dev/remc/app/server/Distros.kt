package dev.remc.app.server

import org.json.JSONArray
import org.json.JSONObject

/** A Minecraft version offered for a server type. [javaMin] is known for Paper/Folia only. */
data class GameVersion(val id: String, val note: String = "", val javaMin: Int? = null)
data class LoaderVersion(val id: String, val note: String = "")
/** A concrete download. [algo]/[hash] null = HTTPS only (Fabric's generated launcher jar has no published hash). */
data class Artifact(val url: String, val algo: String?, val hash: String?, val build: String, val note: String = "")

/**
 * Version listing + download resolution per server type. All calls block (network) — call off the main thread.
 * Response shapes were checked against the live APIs on 2026-12-19 (see CLAUDE.md "서버 종류").
 */
interface Distro {
    /** Newest first. */
    fun versions(): List<GameVersion>
    /** Suggested default among [versions]. May do extra requests. */
    fun recommended(versions: List<GameVersion>): String? = versions.firstOrNull()?.id
    /** Loader versions for [game], newest first; empty for types without a loader. */
    fun loaders(game: String): List<LoaderVersion> = emptyList()
    fun recommendedLoader(game: String, loaders: List<LoaderVersion>): String? = loaders.firstOrNull()?.id
    fun resolve(game: String, loader: String?): Artifact
}

object Distros {
    private val cache = HashMap<ServerType, Distro>()
    @Synchronized fun of(t: ServerType): Distro = cache.getOrPut(t) {
        when (t) {
            ServerType.PAPER -> PaperFill("paper")
            ServerType.FOLIA -> PaperFill("folia")
            ServerType.PURPUR -> Purpur()
            ServerType.FABRIC -> Fabric()
            ServerType.VANILLA -> Vanilla()
            ServerType.FORGE -> Forge()
            ServerType.NEOFORGE -> NeoForge()
        }
    }

    /** Tests only: serve a fixture-backed distro instead of the network one (null restores the default). */
    @Synchronized internal fun overrideForTests(t: ServerType, d: Distro?) { if (d == null) cache.remove(t) else cache[t] = d }

    /** Small time-based memo so the version screen doesn't refetch on every spinner change. */
    class Memo<T>(private val ttlMs: Long = 10 * 60_000, private val load: () -> T) {
        private var v: T? = null; private var at = 0L
        @Synchronized fun get(): T {
            val now = System.currentTimeMillis()
            if (v == null || now - at > ttlMs) { v = load(); at = now }
            return v!!
        }
    }
}

/** PaperMC "Fill" v3 (paper, folia). */
class PaperFill(private val project: String, private val get: (String) -> String = Http::text) : Distro {
    private val api = "https://fill.papermc.io/v3/projects/$project"
    private val all = Distros.Memo { parseVersions(get("$api/versions")) }

    override fun versions() = all.get()

    override fun recommended(versions: List<GameVersion>): String? {
        // newest version that runs on our Java and already has a STABLE build (brand-new versions are ALPHA-only)
        for (v in versions.filter { (it.javaMin ?: 0) <= BUNDLED_JAVA }.take(5)) {
            if (parseBuilds(get("$api/versions/${v.id}/builds")).any { it.optString("channel") == "STABLE" }) return v.id
        }
        return (versions.firstOrNull { (it.javaMin ?: 0) <= BUNDLED_JAVA } ?: versions.firstOrNull())?.id
    }

    override fun resolve(game: String, loader: String?): Artifact {
        val builds = parseBuilds(get("$api/versions/$game/builds"))
        if (builds.isEmpty()) error("$project $game 빌드가 없습니다")
        val b = builds.firstOrNull { it.optString("channel") == "STABLE" } ?: builds.first()
        val ch = b.optString("channel")
        val d = b.getJSONObject("downloads").getJSONObject("server:default")
        return Artifact(
            d.getString("url"), "SHA-256", d.getJSONObject("checksums").getString("sha256"), b.getInt("id").toString(),
            if (ch == "STABLE") "빌드 #${b.getInt("id")} (안정)" else "빌드 #${b.getInt("id")} ($ch — 실험 단계, 버그가 있을 수 있음)",
        )
    }

    companion object {
        fun parseVersions(json: String): List<GameVersion> {
            val arr = JSONObject(json).getJSONArray("versions")
            return (0 until arr.length()).map { arr.getJSONObject(it).getJSONObject("version") }
                .filter { Versions.isRelease(it.getString("id")) }
                .map { v ->
                    val java = v.optJSONObject("java")?.optJSONObject("version")?.optInt("minimum")
                    val supported = v.optJSONObject("support")?.optString("status") == "SUPPORTED"
                    GameVersion(v.getString("id"), if (supported) "지원 중" else "", java)
                }
        }
        fun parseBuilds(json: String): List<JSONObject> = JSONArray(json).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    }
}

class Purpur(private val get: (String) -> String = Http::text) : Distro {
    private val api = "https://api.purpurmc.org/v2/purpur"
    private val root = Distros.Memo { JSONObject(get(api)) }

    override fun versions(): List<GameVersion> {
        val r = root.get()
        val cur = r.optJSONObject("metadata")?.optString("current")
        val a = r.getJSONArray("versions")
        return (0 until a.length()).map { a.getString(it) }.filter { Versions.isRelease(it) }
            .sortedWith(Versions.desc).map { GameVersion(it, if (it == cur) "최신" else "") }
    }

    override fun recommended(versions: List<GameVersion>) =
        root.get().optJSONObject("metadata")?.optString("current")?.takeIf { c -> versions.any { it.id == c } } ?: super.recommended(versions)

    override fun resolve(game: String, loader: String?): Artifact {
        val build = JSONObject(get("$api/$game")).getJSONObject("builds").getString("latest")
        val info = JSONObject(get("$api/$game/$build"))
        return Artifact("$api/$game/$build/download", "MD5", info.getString("md5"), build,
            "빌드 #$build" + if (info.optString("result") == "SUCCESS") "" else " (${info.optString("result")})")
    }
}

class Fabric(private val get: (String) -> String = Http::text) : Distro {
    private val api = "https://meta.fabricmc.net/v2/versions"
    private val games = Distros.Memo { JSONArray(get("$api/game")) }
    private val installers = Distros.Memo { JSONArray(get("$api/installer")) }

    override fun versions(): List<GameVersion> {
        val a = games.get()
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optBoolean("stable") }.map { GameVersion(it.getString("version")) }
    }

    override fun loaders(game: String): List<LoaderVersion> {
        val a = JSONArray(get("$api/loader/$game"))
        return (0 until a.length()).map { a.getJSONObject(it).getJSONObject("loader") }
            .map { LoaderVersion(it.getString("version"), if (it.optBoolean("stable")) "안정" else "베타") }
    }

    override fun recommendedLoader(game: String, loaders: List<LoaderVersion>) =
        loaders.firstOrNull { it.note == "안정" }?.id ?: super.recommendedLoader(game, loaders)

    override fun resolve(game: String, loader: String?): Artifact {
        val l = loader ?: recommendedLoader(game, loaders(game)) ?: error("Fabric 로더 버전이 없습니다 ($game)")
        val ia = installers.get()
        val inst = (0 until ia.length()).map { ia.getJSONObject(it) }.let { list -> list.firstOrNull { it.optBoolean("stable") } ?: list.first() }
            .getString("version")
        // The generated server launcher downloads the vanilla jar + loader libraries itself on first start.
        return Artifact("$api/loader/$game/$l/$inst/server/jar", null, null, "loader $l", "Fabric Loader $l (첫 실행 때 추가 파일을 내려받습니다)")
    }
}

class Vanilla(private val get: (String) -> String = Http::text) : Distro {
    private val manifest = Distros.Memo { JSONObject(get("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")) }

    private fun releases(): List<JSONObject> {
        val a = manifest.get().getJSONArray("versions")
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("type") == "release" }
    }

    override fun versions() = releases().map { GameVersion(it.getString("id")) }

    override fun recommended(versions: List<GameVersion>) =
        manifest.get().optJSONObject("latest")?.optString("release") ?: super.recommended(versions)

    override fun resolve(game: String, loader: String?): Artifact {
        val v = releases().firstOrNull { it.getString("id") == game } ?: error("바닐라 $game 을 찾을 수 없습니다")
        val meta = JSONObject(get(v.getString("url")))
        val server = meta.optJSONObject("downloads")?.optJSONObject("server") ?: error("$game 에는 서버 jar 가 없습니다")
        val java = meta.optJSONObject("javaVersion")?.optInt("majorVersion")
        if ((java ?: 0) > BUNDLED_JAVA) error("$game 은 Java $java 이 필요해 실행할 수 없습니다 (ReMC 는 Java $BUNDLED_JAVA)")
        return Artifact(server.getString("url"), "SHA-1", server.getString("sha1"), game, java?.let { "Java $it 용" } ?: "")
    }
}

/** Forge: MC list from promotions_slim.json, loader versions from maven-metadata.xml. Only MC 1.17+ (Java 25 can't run older Forge). */
class Forge(private val get: (String) -> String = Http::text) : Distro {
    private val maven = "https://maven.minecraftforge.net/net/minecraftforge/forge"
    private val promos = Distros.Memo { JSONObject(get("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json")).getJSONObject("promos") }
    private val all = Distros.Memo { mavenVersions(get("$maven/maven-metadata.xml")) }

    override fun versions(): List<GameVersion> {
        val p = promos.get()
        return p.keys().asSequence().map { it.substringBeforeLast('-') }.distinct()
            .filter { Versions.isRelease(it) && Versions.compare(it, "1.17") >= 0 }
            .sortedWith(Versions.desc).map { GameVersion(it, if (p.has("$it-recommended")) "권장 빌드 있음" else "") }.toList()
    }

    override fun loaders(game: String): List<LoaderVersion> {
        val p = promos.get()
        val rec = p.optString("$game-recommended"); val latest = p.optString("$game-latest")
        return all.get().filter { it.startsWith("$game-") }.map { it.removePrefix("$game-") }
            .filter { Regex("^[\\d.]+$").matches(it) }.sortedWith(Versions.desc)
            .map { LoaderVersion(it, when (it) { rec -> "권장"; latest -> "최신"; else -> "" }) }
    }

    override fun recommendedLoader(game: String, loaders: List<LoaderVersion>): String? {
        val p = promos.get()
        return p.optString("$game-recommended").ifEmpty { null } ?: p.optString("$game-latest").ifEmpty { null } ?: super.recommendedLoader(game, loaders)
    }

    override fun resolve(game: String, loader: String?): Artifact {
        val l = loader ?: recommendedLoader(game, loaders(game)) ?: error("Forge 버전이 없습니다 ($game)")
        val url = "$maven/$game-$l/forge-$game-$l-installer.jar"
        return Artifact(url, "SHA-1", get("$url.sha1").trim(), l, "Forge $l (설치에 몇 분 걸립니다)")
    }

    companion object {
        fun mavenVersions(xml: String) = Regex("<version>([^<]+)</version>").findAll(xml).map { it.groupValues[1] }.toList()
    }
}

/** NeoForge: version X.Y.Z (1.X.Y) or year-based A.B.C.D (MC A.B[.C]); see [mcOf]. */
class NeoForge(private val get: (String) -> String = Http::text) : Distro {
    private val maven = "https://maven.neoforged.net/releases/net/neoforged/neoforge"
    private val all = Distros.Memo { Forge.mavenVersions(get("$maven/maven-metadata.xml")) }

    override fun versions(): List<GameVersion> =
        all.get().mapNotNull { mcOf(it) }.distinct().sortedWith(Versions.desc).map { GameVersion(it) }

    override fun loaders(game: String) =
        all.get().filter { mcOf(it) == game }.sortedWith(Versions.desc)
            .map { LoaderVersion(it, if (it.contains("-beta")) "베타" else "안정") }

    override fun recommendedLoader(game: String, loaders: List<LoaderVersion>) =
        loaders.firstOrNull { it.note == "안정" }?.id ?: super.recommendedLoader(game, loaders)

    override fun resolve(game: String, loader: String?): Artifact {
        val l = loader ?: recommendedLoader(game, loaders(game)) ?: error("NeoForge 버전이 없습니다 ($game)")
        val url = "$maven/$l/neoforge-$l-installer.jar"
        return Artifact(url, "SHA-1", get("$url.sha1").trim(), l, "NeoForge $l (설치에 몇 분 걸립니다)")
    }

    companion object {
        /** "21.1.77" -> "1.21.1", "21.0.5" -> "1.21", "26.1.0.19-beta" -> "26.1", "26.4.1.3-beta" -> "26.4.1". Snapshots/alpha -> null. */
        fun mcOf(v: String): String? {
            if (v.contains('+') || v.contains("alpha")) return null
            val core = v.substringBefore('-')
            if (!Regex("^\\d+\\.\\d+\\.\\d+(\\.\\d+)?$").matches(core)) return null
            val p = core.split('.')
            return if (p.size == 4) {
                if (p[2] == "0") "${p[0]}.${p[1]}" else "${p[0]}.${p[1]}.${p[2]}"
            } else {
                if ((p[0].toIntOrNull() ?: 0) >= 26) return null
                if (p[1] == "0") "1.${p[0]}" else "1.${p[0]}.${p[1]}"
            }
        }
    }
}

const val BUNDLED_JAVA = 25
