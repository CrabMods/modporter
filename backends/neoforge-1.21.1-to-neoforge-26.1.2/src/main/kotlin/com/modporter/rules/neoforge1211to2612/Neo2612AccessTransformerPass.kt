package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.*
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Access transformers name platform members, so each entry follows the 26.1.2 declared members
 * ([Neo2612AccessTransformers]). This runs after the typed Java migration: whether a vanished target is still
 * named by the project is decided on the migrated sources, so a reference the Java families rewrote away no
 * longer holds the entry, and one they left in place keeps the fail-closed error. Entries the Java families
 * require for members whose 26.1.2 access narrowed ([Neo2612AccessWidenings]) are appended to the module's first
 * access transformer file; a module without one fails closed.
 */
class Neo2612AccessTransformerPass(
    /** The resolved 1.21.1 compile classpath JARs, when the source classpath pass resolved them. */
    private val sourceArtifacts: () -> List<Path> = { emptyList() },
    private val widenings: Neo2612AccessWidenings = Neo2612AccessWidenings(),
    /** Source roots proven by the selected loader's actual compileJava inputs (includes admitted shared modules). */
    private val sourceJavaRoots: () -> List<Path> = { emptyList() }
) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 access transformers"
    override val order = 2
    override val migratesBuildRoot = true
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun process(root: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val edits = linkedMapOf<Path, String>()
        val errors = mutableListOf<String>()
        val base = root.toAbsolutePath().normalize()
        val loader = GradleModLayout.modModule(root).toAbsolutePath().normalize()
        val inferredModules = sourceJavaRoots().map { it.toAbsolutePath().normalize() }.distinct().mapNotNull { tree ->
            if (!tree.startsWith(base) || !tree.endsWith("src/main/java")) null
            else tree.parent.parent.parent.takeIf { it.startsWith(base) }
        }.distinct()
        val modules = (listOf(base, loader) + inferredModules).distinct()
        val files = modules.flatMap { Neo2612AccessTransformers.files(it) }.distinct().toMutableList()
        val required = modules.associateWith { widenings.entries(it) }.filterValues { it.isNotEmpty() }
        val provisionedAt = linkedMapOf<Path, List<Neo2612AccessWidenings.Entry>>()
        val tomlUpdates = linkedMapOf<Path, Pair<String, String>>()
        for ((module, entries) in required) {
            if (Neo2612AccessTransformers.files(module).isEmpty()) {
                val buildScript = listOf("build.gradle", "build.gradle.kts").map { module.resolve(it) }.firstOrNull { it.isRegularFile() }
                val modsToml = listOf(
                    module.resolve("src/main/resources/META-INF/neoforge.mods.toml"),
                    module.resolve("src/main/templates/META-INF/neoforge.mods.toml")
                ).firstOrNull { it.isRegularFile() }
                val isModDevModule = buildScript != null && "net.neoforged.moddev" in buildScript.readText() && modsToml != null
                if (isModDevModule) {
                    val defaultAt = module.resolve("src/main/resources/META-INF/accesstransformer.cfg")
                    provisionedAt[defaultAt] = entries
                    val tomlBefore = modsToml!!.readText()
                    val activeToml = tomlBefore.lineSequence().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
                    if (!Regex("""(?m)^\s*\[\[accessTransformers]]""").containsMatchIn(activeToml)) {
                        val tomlAfter = tomlBefore.trimEnd() + "\n\n[[accessTransformers]]\nfile=\"META-INF/accesstransformer.cfg\"\n"
                        tomlUpdates[modsToml] = tomlBefore to tomlAfter
                    }
                } else {
                    errors += "$module: migrated Java needs access transformer entries " +
                        "(${entries.joinToString { "${it.line} for ${it.reason}" }}) but the module declares no access transformer file"
                }
            }
        }
        if (files.isEmpty() && provisionedAt.isEmpty()) return PassResult(name, emptyList(), errors)
        val sourceMembers = sourceArtifacts().takeIf { it.isNotEmpty() }?.let { Neo2612AccessTransformers.SourceMembers(it) }
        val configuredRoots = sourceJavaRoots().map { it.toAbsolutePath().normalize() }.distinct().filter { it.startsWith(base) }
        val scanRoots = if (configuredRoots.isNotEmpty()) configuredRoots else listOf(base)
        val references by lazy { Neo2612AccessTransformers.ProjectReferences.scan(scanRoots) }
        val appendTo = required.mapNotNull { (module, entries) -> Neo2612AccessTransformers.files(module).firstOrNull()?.let { it to entries } }.toMap()
        files.forEach { file ->
            val before = file.readText()
            val result = Neo2612AccessTransformers.migrate(before, sourceMembers, references)
            errors += result.errors.map { "$file: $it" }
            val after = appendTo[file]?.let { Neo2612AccessWidenings.append(result.text, it) } ?: result.text
            if (after != before) {
                edits[file] = after
                changes += Change(file, 1, "Keep access transformer entries whose 26.1.2 targets exist", before, after,
                    Confidence.HIGH, "neo2612-access-transformers")
            }
        }
        provisionedAt.forEach { (file, entries) ->
            val generated = Neo2612AccessWidenings.append("", entries)
            val result = Neo2612AccessTransformers.migrate(generated, sourceMembers, references)
            errors += result.errors.map { "$file: $it" }
            edits[file] = result.text
            changes += Change(file, 1, "Provision default access transformer for narrowed 26.1.2 platform members", "", result.text,
                Confidence.HIGH, "neo2612-access-transformers")
        }
        tomlUpdates.forEach { (toml, pair) ->
            edits[toml] = pair.second
            changes += Change(toml, 1, "Declare provisioned access transformer in neoforge.mods.toml", pair.first, pair.second,
                Confidence.HIGH, "neo2612-access-transformers")
        }
        if (write && errors.isEmpty()) edits.forEach { (file, after) -> file.parent.createDirectories(); file.writeText(after) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors)
    }
}
