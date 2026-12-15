package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.readText

/** Non-executing recognizer shared by data-run and dependency edits.
 * Only a single declarative project is eligible. Unknown plugins, extra
 * sources and unrecognized executable statements are not interpreted. */
internal object Forge1192GroovyLayout {
    private val template = Regex("""\$\{(?:(?:project\.)?[A-Za-z][A-Za-z0-9_]*|System\.getProperty '[a-z.]+')}""")
    private val forge = Regex("""id\s+(['"])net\.minecraftforge\.gradle\1\s+version\s+(['"])(?:6\.0\.54|\[6\.0,6\.2\))\2""")
    private val builtin = Regex("""id\s+(['"])(?:java|eclipse|idea|maven-publish)\1""")
    internal data class Line(val text: String, val shape: String, val start: Int)
    internal class Block(val head: String, val start: Int = 0) {
        val lines = mutableListOf<Line>()
        val children = mutableListOf<Block>()
        fun one(key: String) = requireNotNull(children.singleOrNull { it.head == key }) { "Missing or repeated $key block" }
        fun only(vararg keys: String) {
            require(children.all { it.head in keys } && children.map { it.head }.distinct().size == children.size)
        }
    }

    // Braces in text, URLs, comments and simple GStrings are not closure boundaries.
    // No script methods, continuation escapes, slashy strings or interpolated calls.
    private fun code(line: String, start: Int): Line? {
        val shape = StringBuilder()
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (line.startsWith("//", i)) break
            if (c == '\'' || c == '"') {
                val end = line.indexOf(c, i + 1)
                require(end >= 0 && !line.startsWith("$c$c$c", i))
                if (c == '"') {
                    val value = line.substring(i + 1, end)
                    if ("System.getProperty" in value) require(line.trim().startsWith("println "))
                    require('$' !in template.replace(value, ""))
                }
                shape.append('@')
                i = end + 1
            } else {
                require(c !in "/\\;@$" && (c == '\t' || c.code >= 32))
                shape.append(c)
                i++
            }
        }
        val value = line.take(i).trimEnd(' ', '\t')
        if (value.isEmpty()) return null
        val text = value.trimStart(' ', '\t')
        return Line(text, shape.toString().trim(' ', '\t'), start + value.length - text.length)
    }

    fun validated(script: String, offset: Int): Block {
        require(script.length <= 1_000_000 && '\\' !in script && '\u0000' !in script)
        val root = Block("")
        val stack = mutableListOf(root)
        var start = offset
        while (start < script.length) {
            val end = script.indexOf('\n', start).let { if (it < 0) script.length else it }
            val row = code(script.substring(start, end).removeSuffix("\r"), start)
            start = end + 1
            if (row == null) continue
            when {
                row.text == "}" -> { require(stack.size > 1); stack.removeAt(stack.lastIndex) }
                row.text.endsWith(" {") -> {
                    val child = Block(row.text.removeSuffix(" {"), row.start)
                    stack.last().children += child
                    stack += child
                    require(stack.size < 12)
                }
                else -> {
                    require('{' !in row.shape && '}' !in row.shape)
                    stack.last().lines += row
                }
            }
        }
        require(stack.size == 1)
        verifyBuild(root)
        return root
    }

    fun singleProject(root: Path): Boolean {
        if (listOf("settings.gradle.kts", "buildSrc", "build-logic").any { Files.exists(root.resolve(it), NOFOLLOW_LINKS) }) return false
        val settings = root.resolve("settings.gradle")
        if (Files.exists(settings, NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(settings, NOFOLLOW_LINKS)) return false
            val text = settings.readText().trim()
            val repositories = Regex("""pluginManagement\s*\{\s*repositories\s*\{\s*(?:(?:gradlePluginPortal|mavenCentral)\(\)\s*|maven\s*\{\s*url\s*=\s*(['"])https://[A-Za-z0-9./_-]+\1\s*}\s*)+}\s*}""")
            if (text.isNotEmpty() && !repositories.matches(text) && !text.matches(Regex("""rootProject\.name\s*=\s*['"][A-Za-z0-9_.-]+['"]"""))) return false
        }
        return true
    }

    fun runSetting(line: Line, key: String) =
        line.shape.matches(Regex("""workingDirectory project\.file\(@\)(?:\.canonicalPath)?""")) ||
            line.text.matches(Regex("""property ['"]forge\.logging\.(?:markers|console\.level)['"], ['"][A-Za-z_,]+['"]""")) ||
            line.text == "property 'forge.enabledGameTestNamespaces', $key"

    // A nested closure still has Gradle project access. In particular,
    // project.dependencies.add(...) inside a run or source set changes
    // the active graph without appearing in the dependencies block.
    private fun verifyRunScopes(tree: Block, directMappings: Boolean = false) {
        tree.children.singleOrNull { it.head == "sourceSets.main.resources" }?.let { resources ->
            resources.only()
            require(resources.lines.all { it.shape == "srcDir @" })
        }
        val mc = tree.children.singleOrNull { it.head == "minecraft" } ?: return
        mc.only("runs")
        require(mc.lines.all { it.shape == "copyIdeResources = true" ||
            (directMappings && it.text == "mappings channel: mapping_channel, version: mapping_version") ||
            it.shape.matches(Regex("""mappings channel: project\.[a-zA-Z_]+, version: project\.[a-zA-Z_]+""")) })
        val runs = mc.children.singleOrNull() ?: return
        runs.only("client", "server", "gameTestServer", "data")
        require(runs.lines.isEmpty())
        val owner = """(?:archivesBaseName|(?:project\.)?mod_?id|@)"""
        val args = Regex("""(?:args @, $owner, @,|@, $owner,|@, (?:@ \+ )?(?:project\.)?file\(@\)(?: \+ @)?,?)""")
        for (run in runs.children) {
            run.only("mods")
            require(run.lines.all { line ->
                runSetting(line, "modid") || runSetting(line, "mod_id") ||
                    run.head == "data" && args.matches(line.shape)
            })
            val mods = run.children.singleOrNull() ?: continue
            require(mods.lines.isEmpty())
            for (source in mods.children) {
                require(source.head.matches(Regex("[a-z][a-z0-9_]{1,63}")))
                require(source.children.isEmpty() && source.lines.map { it.text } == listOf("source sourceSets.main"))
            }
        }
    }

    /** Dispatch evidence must cover all declared Java roots. A resource
     * folder is not a Java source set, and a run configuration is not a
     * license to evaluate arbitrary statements in that context. */
    internal fun standardJavaRoots(script: String): Boolean = try {
        val tree = validated(script, 0)
        verifyRunScopes(tree, directMappings = true)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    /** Only active, direct calls; no arbitrary task closures or apply-from scripts. */
    internal fun dependencyLines(script: String, offset: Int): List<Pair<Int, String>> {
        val tree = validated(script, offset)
        verifyRunScopes(tree)
        val owner = tree.one("dependencies")
        fun check(block: Block) {
            if (block !== owner) require(block.lines.none { line ->
                listOf("mezz.jei:", "jei_version", "mezz_config", "net.mezzdev.config").any { it in line.text }
            })
            block.children.forEach(::check)
        }
        check(tree)
        return owner.lines.map { it.start to it.text }
    }

    private fun verifyBuild(b: Block) {
        b.only("plugins", "minecraft", "sourceSets.main.resources", "dependencies", "repositories",
            "jar", "publishing", "tasks.withType(JavaCompile).configureEach")
        val plugins = b.one("plugins")
        plugins.only()
        require(plugins.lines.count { forge.matches(it.text) } == 1 && plugins.lines.all { forge.matches(it.text) || builtin.matches(it.text) })
        val simple = setOf("version = @", "group = @", "archivesBaseName = @",
            "java.toolchain.languageVersion = JavaLanguageVersion.of(17)", "println @", "jar.finalizedBy(@)")
        require(b.lines.all { it.shape in simple || it.text.matches(Regex("""archivesBaseName = (?:project\.)?mod_?id""")) })
        for (block in b.children) when (block.head) {
            "repositories" -> repositories(block)
            "dependencies" -> {
                block.only()
                val dep = Regex("""(?:minecraft|compileOnly|implementation|runtimeOnly|api)(?: fg\.deobf)?(?: @|\(@\)|\(\[)""")
                val entry = Regex("""(?:group|name|version|classifier) *: *@,?""")
                val paired = Regex("""(?:runtimeOnly )?compileOnly\(fg\.deobf\(@\)\)""")
                require(block.lines.all { dep.matches(it.shape) || paired.matches(it.shape) || entry.matches(it.shape) || it.shape == "])" })
            }
            "jar" -> {
                require(block.lines.isEmpty())
                block.only("manifest")
                val manifest = block.one("manifest")
                manifest.only()
                require(manifest.lines.all { it.shape in setOf("attributes([", "])") ||
                    it.shape.matches(Regex("""@ *: *(?:@|archivesBaseName|new Date\(\)\.format\(@\)),?""")) })
            }
            "publishing" -> {
                block.only("publications", "repositories")
                require(block.lines.isEmpty())
                block.children.filter { it.head == "repositories" }.forEach(::repositories)
                for (pub in block.children.filter { it.head == "publications" }) {
                    require(pub.lines.isEmpty() && pub.children.all { child ->
                        child.head.matches(Regex("""\w+\(MavenPublication\)""")) && child.children.isEmpty() &&
                            child.lines.map { it.text } == listOf("artifact jar")
                    })
                }
            }
            "tasks.withType(JavaCompile).configureEach" -> {
                block.only()
                require(block.lines.all { it.shape == "options.encoding = @" })
            }
        }
    }

    private fun repositories(b: Block) {
        require(b.lines.all { it.text in setOf("mavenCentral()", "mavenLocal()") })
        require(b.children.all { repo ->
            repo.head == "maven" && repo.children.isEmpty() && repo.lines.singleOrNull()?.shape in setOf("url = @", "url @")
        })
    }


}
