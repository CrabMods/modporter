package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.StagedProject
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.Path

/** A deliberately small set of direct, literal declarations. Never evaluate a build. */
internal class Fabric262BuildScript(
    private val info: Fabric262ProjectLayout.ProjectInfo,
    private val coordinates: Map<String, Pair<String, String>>,
) {
    data class Binding(val owner: String, val artifact: String?, val version: String,
                       val key: String?, val range: IntRange)

    private val source = info.buildGradleText.orEmpty()
    private val code = SourceMask.mask(source)
    private val statements = SourceMask.mask(source, literals = false)
    private val consumed = StringBuilder(statements)
    val bindings = mutableListOf<Binding>()
    val owners = mutableMapOf<String, String>()

    private val dependency = Regex(
        """(?:minecraft|(?:mod)?(?:[Ii]mplementation|[Aa]pi|[Cc]ompileOnly|[Rr]untimeOnly)|include)\s*(\(?)\s*(['"])(.+)\2\s*(\)?)"""
    )
    private val loom = Regex(
        """id\s*\(?\s*(['"])net\.fabricmc\.fabric-loom\1\s*\)?\s+version\s+(['"])([^'"]+)\2"""
    )
    private val property = Regex(
        """\$(?:\{(?:project\.)?([\w]+)}|(?:project\.)?(\w+)|\{project\.property\("(\w+)"\)})"""
    )

    init {
        val stack = mutableListOf<String>()
        var start = 0
        for (i in 0..code.length) {
            val ch = code.getOrNull(i) ?: '\n'
            if (ch !in "{};\r\n") continue
            val raw = statements.substring(start, i)
            val stmt = raw.trim()
            val offset = start + raw.takeWhile { it.isWhitespace() }.length
            // A line inside a multiline string cannot open a block or a statement.
            val active = stmt.isNotEmpty() && !code[offset].isWhitespace()
            if ("dependencies" in stack && coordinates.keys.any { it in stmt }) {
                require(active && stack.size == 1) { "Nested or split Gradle dependency statement" }
            }
            if (active && stack.size == 1) {
                when (stack.single()) {
                    "plugins" -> {
                        val plugin = loom.matchEntire(stmt)
                        if (plugin != null) {
                            val version = plugin.groups[3]!!
                            require('$' !in version.value || plugin.groupValues[2] == "\"") {
                                "Non-interpolating Loom property"
                            }
                            add("loom", null, version.value, offset + version.range.first, version.value)
                        } else require(!stmt.contains("net.fabricmc.fabric-loom")) { "Opaque Loom plugin declaration" }
                    }
                    "dependencies" -> {
                        val match = dependency.matchEntire(stmt)
                        val known = coordinates.keys.any { it in stmt }
                        if (known) {
                            require(match != null && match.groupValues[1].isEmpty() == match.groupValues[4].isEmpty()) {
                                "Opaque Gradle dependency statement"
                            }
                            val arg = match.groups[3]!!
                            val prefix = coordinates.keys.singleOrNull { arg.value.startsWith(it) }
                            require(prefix != null) { "Ambiguous dependency coordinate" }
                            val (owner, artifact) = coordinates.getValue(prefix)
                            val version = arg.value.removePrefix(prefix)
                            require(!version.contains('$') || match.groupValues[2] == "\"") { "Non-interpolating dependency" }
                            add(owner, artifact, version, offset + arg.range.first, arg.value)
                        }
                    }
                }
            }
            when (ch) {
                '{' -> stack.add(if (active) stmt else "")
                '}' -> {
                    require(stack.isNotEmpty()) { "Unbalanced Gradle build" }
                    stack.removeAt(stack.lastIndex)
                }
            }
            start = i + 1
        }
        require(stack.isEmpty()) { "Unbalanced Gradle build" }
        // No first-owner decision. Each property must have one proven producer and no other uses.
        for ((key, uses) in bindings.filter { it.key != null }.groupBy { it.key!! }) {
            val owner = uses.map { it.owner }.distinct().singleOrNull()
            require(owner != null && key in info.properties) { "Conflicting or missing Gradle property '$key'" }
            val definition = Regex("""(?m)^[ \t]*${Regex.escape(key)}[ \t]*=[ \t]*[\w.+-]+[ \t]*$""")
            require(definition.containsMatchIn(Files.readString(info.root.resolve("gradle.properties")))) {
                "Opaque Gradle property definition"
            }
            owners[key] = owner
        }
        verifyConsumers()
    }

    private fun add(owner: String, artifact: String?, version: String, start: Int, value: String) {
        val key = if ('$' in version) {
            val match = requireNotNull(property.matchEntire(version)) { "Opaque Gradle version expression" }
            match.groupValues.drop(1).single { it.isNotEmpty() }
        } else {
            require(version.matches(Regex("""[\w.+-]+"""))) { "Opaque dependency version" }
            null
        }
        val range = start until start + value.length
        bindings.add(Binding(owner, artifact, version, key, range))
        for (index in range) consumed.setCharAt(index, ' ')
    }

    private fun verifyConsumers() {
        val keys = owners.keys + info.properties.keys.filter { it == "minecraft_range" || it == "minecraft_dependency" }
        if (keys.isEmpty()) return
        val usages = Regex("""(?<![\w])(?:${keys.joinToString("|") { Regex.escape(it) }})(?![\w])""")
        fun verify(text: String) {
            require(!usages.containsMatchIn(text) &&
                !Regex("""\b(?:findProperty|property|gradleProperty|hasProperty)\s*\((?!\s*(['"])[\w.-]+\1\s*\))|\b(?:project\.)?(?:properties\b|getProperties\s*\()|\bproject\s*\[|\bapply\s*(?:\(\s*)?from\b""")
                    .containsMatchIn(text)) { "Unproven Gradle property consumer" }
        }
        verify(consumed.toString())
        fun visit(dir: Path) {
            Files.list(dir).use { paths ->
                paths.forEach { path ->
                    if (path == info.buildGradleFile || path.fileName.toString() in
                        setOf(".git", ".gradle", "build", "out", "run", "runs", ".modporter")) return@forEach
                    StagedProject.checkEntry(path)
                    if (Files.isDirectory(path)) visit(path)
                    else if (path.toString().endsWith(".gradle") || path.toString().endsWith(".gradle.kts")) {
                        verify(SourceMask.mask(Files.readString(path), literals = false))
                    }
                }
            }
        }
        visit(info.root)
    }
}
