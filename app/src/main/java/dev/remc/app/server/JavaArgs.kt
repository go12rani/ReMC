package dev.remc.app.server

import java.io.File
import java.util.jar.JarFile

/**
 * Turns a `java ...` command line (as written by Forge/NeoForge run.sh + @argfiles, or `-jar x.jar`) into what our JNI
 * launcher needs: JavaVMOption strings + main class + program args. This is the part of libjli we skip:
 *  - `-cp X` / `-classpath X`          -> `-Djava.class.path=X`
 *  - `-p X` / `--add-opens X` / ...    -> `--module-path=X` / `--add-opens=X` (HotSpot accepts only the `=` forms)
 *  - `-jar X`                          -> class path X + manifest Main-Class (+ Enable-Native-Access / Add-Opens / Add-Exports)
 *  - `@file`                           -> expanded with the JDK argfile rules (whitespace, quotes, # comments)
 */
object JavaArgs {
    data class Launch(val jvm: List<String>, val main: String, val args: List<String>, val warnings: List<String> = emptyList())

    private val MODULE_OPTS = setOf(
        "--module-path", "--upgrade-module-path", "--add-modules", "--add-opens", "--add-exports", "--add-reads",
        "--patch-module", "--limit-modules", "--enable-native-access",
    )
    private val IGNORED = setOf("-server", "-client", "-d64", "-showversion", "--show-version", "-version", "--version")

    /** JDK @argfile syntax: whitespace-separated, '…' and "…" quoting (with \ escapes inside), # starts a comment. */
    fun parseArgFile(text: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inToken = false; var quote: Char? = null
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quote != null -> when {
                    c == quote -> quote = null
                    c == '\\' && i + 1 < text.length -> {
                        i++
                        cur.append(when (val e = text[i]) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; 'f' -> '\u000c'; else -> e })
                    }
                    else -> cur.append(c)
                }
                c == '"' || c == '\'' -> { quote = c; inToken = true }
                c == '#' && !inToken -> { while (i < text.length && text[i] != '\n') i++ }
                c.isWhitespace() -> { if (inToken) { out.add(cur.toString()); cur.clear(); inToken = false } }
                else -> { cur.append(c); inToken = true }
            }
            i++
        }
        if (inToken) out.add(cur.toString())
        return out
    }

    /** Expands `@file` tokens (relative to [base]); `@@x` is a literal "@x" as in the JDK. */
    fun expand(tokens: List<String>, base: File): List<String> = tokens.flatMap { t ->
        when {
            t.startsWith("@@") -> listOf(t.substring(1))
            t.startsWith("@") && t.length > 1 -> {
                val f = File(t.substring(1)).let { if (it.isAbsolute) it else File(base, it.path) }
                if (!f.exists()) error("인자 파일이 없습니다: ${f.path}")
                parseArgFile(f.readText())
            }
            else -> listOf(t)
        }
    }

    /**
     * The tokens of the last `java …` line in Forge/NeoForge's run.sh (without "java"/"exec", without "$@").
     * Lines that only check the Java version (`--onlyCheckJava`) are skipped.
     */
    fun fromRunScript(script: String): List<String> {
        val line = script.lines().map { it.trim() }
            .filter { !it.startsWith("#") && Regex("^(exec\\s+)?(\"?\\S*java\"?)\\s").containsMatchIn(it) && !it.contains("--onlyCheckJava") }
            .lastOrNull() ?: error("run.sh 에서 java 실행 줄을 찾지 못했습니다")
        val toks = parseArgFile(line.substringBefore("||")).toMutableList()
        if (toks.firstOrNull() == "exec") toks.removeAt(0)
        toks.removeAt(0) // java
        toks.removeAll { it == "\$@" || it == "\"\$@\"" }
        return toks
    }

    /** Main-Class plus the JVM options `java -jar` would derive from the manifest. */
    fun manifestLaunch(jar: File): Pair<String, List<String>> = JarFile(jar).use { jf ->
        val a = jf.manifest?.mainAttributes ?: error("${jar.name} 에 manifest 가 없습니다")
        val main = a.getValue("Main-Class") ?: error("${jar.name} 에 Main-Class 가 없습니다")
        val opts = ArrayList<String>()
        a.getValue("Enable-Native-Access")?.trim()?.takeIf { it.isNotEmpty() }?.let { opts.add("--enable-native-access=ALL-UNNAMED") }
        a.getValue("Add-Opens")?.split(' ')?.filter { it.isNotBlank() }?.forEach { opts.add("--add-opens=$it=ALL-UNNAMED") }
        a.getValue("Add-Exports")?.split(' ')?.filter { it.isNotBlank() }?.forEach { opts.add("--add-exports=$it=ALL-UNNAMED") }
        main to opts
    }

    /** [tokens] = java launcher arguments (already @-expanded). Relative paths resolve against [base] (the working dir). */
    fun translate(tokens: List<String>, base: File): Launch {
        val jvm = ArrayList<String>(); val warn = ArrayList<String>()
        var cp: String? = null
        var i = 0
        fun next(opt: String): String = tokens.getOrNull(++i) ?: error("$opt 뒤에 값이 없습니다")
        while (i < tokens.size) {
            val t = tokens[i]
            when {
                t == "-cp" || t == "-classpath" || t == "--class-path" -> cp = next(t)
                t.startsWith("--class-path=") -> cp = t.substringAfter('=')
                t == "-p" -> jvm.add("--module-path=" + next(t))
                t in MODULE_OPTS -> jvm.add("$t=" + next(t))
                MODULE_OPTS.any { t.startsWith("$it=") } -> jvm.add(t)
                t == "-jar" -> {
                    val jar = File(next(t)).let { if (it.isAbsolute) it else File(base, it.path) }
                    val (main, extra) = manifestLaunch(jar)
                    jvm.addAll(extra)
                    // Class-Path entries in the manifest are resolved by the JDK's class loader itself.
                    jvm.add(0, "-Djava.class.path=${jar.path}")
                    return Launch(jvm, main, tokens.drop(i + 1), warn)
                }
                t == "-m" || t == "--module" || t.startsWith("--module=") -> error("모듈 메인(-m)은 아직 지원하지 않습니다")
                t.startsWith("-javaagent:") || t.startsWith("-agentlib:") || t.startsWith("-agentpath:") ->
                    warn.add("에이전트 옵션은 지원하지 않아 건너뜁니다: $t")
                t in IGNORED || t.startsWith("-splash:") -> {}
                t.startsWith("-") -> jvm.add(t)
                else -> {
                    cp?.let { jvm.add(0, "-Djava.class.path=$it") }
                    return Launch(jvm, t, tokens.drop(i + 1), warn)
                }
            }
            i++
        }
        error("실행할 메인 클래스를 찾지 못했습니다")
    }
}
