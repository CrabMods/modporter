package com.modporter.rules.neoforge1211to2612

import com.modporter.platforms.neoforge.neoForgeGradleProcess
import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.io.path.*

/**
 * The `refmap` declaration of the project's own mixin configurations, removed only when the migrated build provably
 * emits no reference map of that name.
 *
 * sponge-mixin reads a declared refmap by resource name; when no such resource exists it logs "Reference map '…' for …
 * could not be read" and uses ReferenceMapper.DEFAULT_MAPPER, which returns every reference unchanged. A configuration
 * without the declaration and without a plugin reads the default `mixin.refmap.json` instead and logs nothing
 * (sponge-mixin 0.15.2+mixin.0.8.7 of NeoForge 21.1.230: MixinConfig.java:800-816, ReferenceMapper.java:255-277;
 * 0.17.4+mixin.0.8.7 of NeoForge 26.1.2.126: the same instructions in MixinConfig#onSelect). Every refmap lookup passes
 * the mixin's own class name (InvokerInfo, AnnotatedMethodInfo#remap, MixinInfo#remapClassName) and a map answers only
 * for the mixin classes it was generated from (ReferenceMapper#remap), so whichever map such a configuration reads
 * returns its references unchanged, as DEFAULT_MAPPER did. Neither NeoForge sets `mixin.env.remapRefMap`, the only
 * option under which a loaded map changes matching (BeforeInvoke permissive matching).
 *
 * "Provably emits none" is read from the migrated build itself (mixin-refmap-build.init.gradle): no Java compilation
 * of any project runs the Mixin annotation processor (classes under `org/spongepowered/tools/obfuscation/`, which
 * writes refmaps) or passes a refmap output or Mixin processor argument, every compilation has an explicit processor
 * path, no project configures an extension that generates refmaps (MixinGradle and ModDevGradle legacy `mixin`, Loom
 * `loom`, Kotlin `kapt`), and no file of that name exists in any source set's resources or the build tree. A
 * configuration with a plugin keeps the declaration unless the plugin's own source proves getRefMapperConfig()
 * returns null without doing any work. Whatever is not proven keeps the declaration, with a note.
 */
object Neo2612MixinRefmaps {
    const val SECTION = "Mixin reference maps"
    private const val PROCESSOR_CLASSES = "org/spongepowered/tools/obfuscation/"
    private const val PROCESSOR_SERVICES = "META-INF/services/javax.annotation.processing.Processor"
    private val refmapExtensions = setOf("mixin", "loom", "kapt")
    private val skippedTreeDirs = setOf("build", ".gradle", ".git", ".modporter", ".kotlin", "run", "runs")

    data class SourceSet(val name: String, val resources: List<Path>, val compileTask: String, val processorPath: List<Path>?, val compilerArgs: List<String>)
    data class Project(val path: String, val dir: Path, val extensions: List<String>, val sourceSets: List<SourceSet>)
    data class Build(val root: Path, val projects: List<Project>)

    /** The configurations a mods.toml text declares in its `[[mixins]]` tables, with optional `${key}` template expansion. */
    fun declared(toml: String, properties: Map<String, String> = emptyMap()): List<String> {
        var inMixins = false
        val configs = mutableListOf<String>()
        for (line in toml.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#")) continue
            if (trimmed.startsWith("[")) { inMixins = trimmed.replace(" ", "") == "[[mixins]]"; continue }
            if (inMixins) Regex("""^config\s*=\s*["']([^"']+)["']""").find(trimmed)?.let { match ->
                val raw = match.groupValues[1]
                configs += expandTemplate(raw, properties) ?: raw
            }
        }
        return configs.distinct()
    }

    private fun expandTemplate(value: String, properties: Map<String, String>): String? {
        if (!value.contains("\${")) return value
        val placeholder = Regex("""\$\{([A-Za-z0-9_.-]+)\}""")
        var allResolved = true
        val expanded = placeholder.replace(value) { m ->
            properties[m.groupValues[1]] ?: run {
                allResolved = false
                m.value
            }
        }
        return if (allResolved && !expanded.contains("\${")) expanded else null
    }

    internal fun loadGradleProperties(module: Path): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val candidates = listOfNotNull(module.parent?.resolve("gradle.properties"), module.resolve("gradle.properties")).distinct()
        for (file in candidates) {
            if (!file.isRegularFile()) continue
            val props = java.util.Properties()
            runCatching { file.inputStream().use(props::load) }
            for (name in props.stringPropertyNames()) {
                result[name] = props.getProperty(name)
            }
        }
        return result
    }

    /**
     * Removes the refmap declaration of each configuration declared by [tomls] (found in [roots]) whose map the
     * migrated [build] of [module] provably does not emit; [build] is null when the build is not resolvable here.
     */
    fun migrate(module: Path, roots: List<Path>, tomls: List<String>, build: (() -> Build)?, read: (Path) -> String,
                update: (Path, String) -> Unit): List<ReportNote> {
        val notes = mutableListOf<ReportNote>()
        var resolved: Build? = null
        val properties = loadGradleProperties(module)
        for (config in tomls.flatMap { declared(it, properties) }.distinct()) {
            val files = roots.map { it.resolve(config) }.filter { it.isRegularFile() }
            require(files.size <= 1) { "Mixin configuration $config exists in several resource roots: ${files.joinToString()}" }
            val file = files.singleOrNull() ?: continue
            val text = read(file)
            // Configurations without the member stay untouched, whatever lenient syntax sponge-mixin's Gson accepts.
            if (!Regex(""""refmap"\s*:""").containsMatchIn(text)) continue
            val document = Json.parseToJsonElement(text).jsonObject
            val declaration = document["refmap"] ?: continue
            val refmap = (declaration as? JsonPrimitive)?.takeIf { it.isString }?.content
            require(refmap != null) { "Mixin configuration $file declares a refmap that is not a string: $declaration" }
            val plugin = document["plugin"]?.takeUnless { it is JsonNull }
            val reason = when {
                plugin != null && !usesDefaultRefmap(plugin, roots) ->
                    "its plugin $plugin may name a map when the configuration declares none (MixinConfig#onSelect)"
                build == null -> "the migrated build is resolved only in a port output project"
                else -> generation(resolved ?: build().also { resolved = it }, module, refmap)
            }
            if (reason != null) {
                notes += ReportNote(SECTION, "`$config` keeps its refmap declaration `$refmap`: $reason")
                continue
            }
            update(file, withoutRefmap(text))
            val facts = requireNotNull(resolved)
            notes += ReportNote(SECTION, "`$config` no longer declares refmap `$refmap`, which the migrated build does not emit: no compilation of " +
                "${facts.projects.joinToString { it.path }} runs the Mixin annotation processor or passes a refmap argument, none configures " +
                "${refmapExtensions.sorted().joinToString("/") { "`$it`" }}, and no file `${Path.of(refmap).fileName}` exists in the build tree; " +
                "sponge-mixin reads no declared map and logs no missing-map warning, and every reference stays unchanged as with the 1.21.1 missing map")
        }
        return notes
    }

    private fun usesDefaultRefmap(plugin: JsonElement, resourceRoots: List<Path>): Boolean {
        val name = (plugin as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
        if (!name.matches(Regex("""[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+"""))) return false
        val source = resourceRoots.map { it.resolveSibling("java").resolve(name.replace('.', '/') + ".java") }
            .distinct().filter { it.isRegularFile() }.singleOrNull() ?: return false
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val result = parser.parse(source)
        val unit = result.result.orElse(null)?.takeIf { result.isSuccessful } ?: return false
        val owner = unit.getClassByName(name.substringAfterLast('.')).orElse(null) ?: return false
        if (owner.fullyQualifiedName.orElse(null) != name) return false
        val contract = "org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin"
        val imported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == contract }
        if (owner.implementedTypes.none { it.nameWithScope == contract || imported && it.nameWithScope == "IMixinConfigPlugin" }) {
            return false
        }
        val getter = owner.getMethodsByName("getRefMapperConfig").singleOrNull { it.parameters.isEmpty() } ?: return false
        if (!getter.isPublic || getter.isStatic || getter.typeAsString !in setOf("String", "java.lang.String")) return false
        val returned = getter.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        return returned.expression.orElse(null)?.isNullLiteralExpr == true
    }

    /** Why the [build] may emit [refmap] into [module]'s jar, or null when it provably emits none. */
    fun generation(build: Build, module: Path, refmap: String): String? {
        val dir = module.toAbsolutePath().normalize()
        if (build.projects.none { it.dir.toAbsolutePath().normalize() == dir }) return "the resolved build has no Java project at $dir"
        for (project in build.projects) {
            project.extensions.filter { it in refmapExtensions }.takeIf { it.isNotEmpty() }?.let { found ->
                return "${project.path} configures ${found.joinToString { "`$it`" }}, which generates refmaps"
            }
            for (set in project.sourceSets) {
                val processors = set.processorPath ?: return "${set.compileTask} has no annotation processor path, so javac discovers processors on its compile classpath"
                for (entry in processors) mixinProcessor(entry)?.let { return "${set.compileTask} runs $it" }
                set.compilerArgs.firstOrNull { it.startsWith("-AoutRefMap") || it.contains("org.spongepowered") }?.let {
                    return "${set.compileTask} passes `$it`"
                }
                set.resources.map { it.resolve(refmap) }.firstOrNull { it.exists() }?.let { return "source set resources hold $it" }
            }
        }
        val name = Path.of(refmap).fileName.toString()
        return treeFile(build.root, name)?.let { "the build tree holds $it" }
    }

    /** The Mixin annotation processor [entry] provides, or why it cannot be read; null when it provides none. */
    private fun mixinProcessor(entry: Path): String? {
        fun services(lines: List<String>) = lines.map { it.substringBefore('#').trim() }.firstOrNull { it.startsWith("org.spongepowered.") }
        if (entry.isDirectory()) {
            if (entry.resolve(PROCESSOR_CLASSES).exists()) return "the Mixin annotation processor from $entry"
            val file = entry.resolve(PROCESSOR_SERVICES)
            return if (file.isRegularFile()) services(file.readLines())?.let { "the processor $it from $entry" } else null
        }
        if (!entry.isRegularFile()) return "annotation processor path entry $entry, which does not exist"
        return try {
            ZipFile(entry.toFile()).use { zip ->
                if (zip.entries().asSequence().any { it.name.startsWith(PROCESSOR_CLASSES) }) return "the Mixin annotation processor from $entry"
                zip.getEntry(PROCESSOR_SERVICES)?.let { service -> services(zip.getInputStream(service).bufferedReader().readLines()) }
                    ?.let { "the processor $it from $entry" }
            }
        } catch (failure: java.io.IOException) {
            "annotation processor path entry $entry, which cannot be read (${failure.message})"
        }
    }

    private fun treeFile(root: Path, name: String): Path? {
        var found: Path? = null
        Files.walkFileTree(root, object : java.nio.file.SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
                if (dir != root && dir.fileName.toString() in skippedTreeDirs) java.nio.file.FileVisitResult.SKIP_SUBTREE else java.nio.file.FileVisitResult.CONTINUE
            override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                if (file.fileName.toString() != name) return java.nio.file.FileVisitResult.CONTINUE
                found = file
                return java.nio.file.FileVisitResult.TERMINATE
            }
        })
        return found
    }

    /** [text] without its top-level `refmap` member; every other byte stays, and the result must parse to the same members. */
    fun withoutRefmap(text: String): String {
        val document = Json.parseToJsonElement(text).jsonObject
        val expected = JsonObject(document - "refmap")
        val value = """"refmap"\s*:\s*"(?:[^"\\]|\\.)*""""
        val candidates = Regex("""\s*,\s*$value""").findAll(text).map { it.range } + Regex("""$value\s*,\s*""").findAll(text).map { it.range }
        for (range in candidates) {
            val result = text.removeRange(range)
            val parsed = runCatching { Json.parseToJsonElement(result).jsonObject }.getOrNull()
            if (parsed != null && parsed == expected && parsed.keys.toList() == expected.keys.toList()) return result
        }
        throw IllegalArgumentException("Cannot remove the refmap member of the mixin configuration without rewriting it")
    }

    internal fun scopedTask(root: Path, module: Path): List<String> {
        val probed = Neo2612TargetRuntime.probeTask(root, module, "modporterMixinRefmapBuild")
        return if (probed == listOf("modporterMixinRefmapBuild")) listOf(":modporterMixinRefmapBuild") else probed
    }

    /** The migrated build of [module] (the build whose settings file is nearest at or above it), resolved by Gradle. */
    fun resolve(module: Path, offline: Boolean): Build {
        val dir = module.toAbsolutePath().normalize()
        val root = generateSequence(dir) { it.parent }.take(3).firstOrNull { candidate ->
            listOf("settings.gradle", "settings.gradle.kts").any { candidate.resolve(it).isRegularFile() }
        } ?: throw IllegalArgumentException("No Gradle settings file at or up to two levels above $dir")
        val javaHome = Neo2612TargetRuntime.javaHome(25)
        val stage = root.resolve(".modporter/mixin-refmaps")
        stage.resolve("projects").toFile().deleteRecursively()
        stage.createDirectories()
        val init = stage.resolve("refmap-build.init.gradle")
        init.writeBytes(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/mixin-refmap-build.init.gradle")).use { it.readBytes() })
        val output = stage.resolve("refmap-build.json")
        if (output.exists()) output.deleteExisting()
        val taskArgs = scopedTask(root, dir)
        val arguments = mutableListOf("--init-script", init.toAbsolutePath().toString())
        arguments += taskArgs
        arguments += listOf(
            "-Dmodporter.refmapOutput=${output.toAbsolutePath()}",
            "-Dorg.gradle.java.home=$javaHome",
            "--console=plain",
            "--no-daemon"
        )
        if (taskArgs.size > 1) arguments += "-Dmodporter.refmapTargetProject=$dir"
        if (offline) arguments += "--offline"
        val log = stage.resolve("refmap-build.log")
        val builder = neoForgeGradleProcess(root, arguments, javaHome)
            .redirectErrorStream(true).redirectOutput(log.toFile())
        val process = builder.start()
        if (!process.waitFor(1200, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroy() }
            process.destroy()
            error("Mixin refmap build resolution timed out; see $log")
        }
        require(process.exitValue() == 0 && output.exists()) { "Mixin refmap build resolution failed; see $log" }
        return parse(output.readText())
    }

    fun parse(text: String): Build {
        val document = Json.parseToJsonElement(text).jsonObject
        require(document.getValue("schema").jsonPrimitive.content == "modporter.mixin-refmap-build.v1")
        fun paths(element: JsonElement) = element.jsonArray.map { Path.of(it.jsonPrimitive.content) }
        return Build(Path.of(document.getValue("rootDir").jsonPrimitive.content), document.getValue("projects").jsonArray.map { node ->
            val project = node.jsonObject
            Project(project.getValue("path").jsonPrimitive.content, Path.of(project.getValue("projectDir").jsonPrimitive.content),
                project.getValue("extensions").jsonArray.map { it.jsonPrimitive.content },
                project.getValue("sourceSets").jsonArray.map { item ->
                    val set = item.jsonObject
                    SourceSet(set.getValue("name").jsonPrimitive.content, paths(set.getValue("resources")), set.getValue("compileTask").jsonPrimitive.content,
                        set.getValue("annotationProcessorPath").takeUnless { it is JsonNull }?.let { paths(it) },
                        set.getValue("compilerArgs").jsonArray.map { it.jsonPrimitive.content })
                })
        })
    }
}
