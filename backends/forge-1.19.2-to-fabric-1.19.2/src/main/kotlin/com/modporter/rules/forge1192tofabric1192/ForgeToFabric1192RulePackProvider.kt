package com.modporter.rules.forge1192tofabric1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

class ForgeToFabric1192RulePackProvider : RulePackProvider {
    override val id = "forge1192-fabric1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.allowExperimental && context.route.id == "forge-1.19.2-to-fabric-1.19.2" &&
            context.source.platform == "forge@1.19.2" && context.target.platform == "fabric@1.19.2")
        return listOf(ForgeToFabricPass(context, options.sdkPair))
    }
}

internal const val TOML = "src/main/resources/META-INF/mods.toml"
internal const val JSON = "src/main/resources/fabric.mod.json"
internal const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
internal const val GRADLE = "forge2fabric.gradle"
internal const val METADATA = "forge2fabric.metadata"
internal const val LAYOUT = "forge2fabric.layout"
internal const val SDK = "forge2fabric.sdk"

/** One invocation owns the entire plan. No shared preview state or independently flushing subpass. */
internal class ForgeToFabricPass(private val context: MigrationContext, private val sdk: SdkPair?) : Pass {
    override val name = "Forge 1.19.2 to Fabric 1.19.2 (PROTOCOL_V1)"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(LAYOUT, SDK, GRADLE, METADATA) + JavaMigration.RULES

    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun execute(dir: Path, write: Boolean): PassResult {
        val root = dir.toAbsolutePath().normalize()
        var rule = LAYOUT
        var file = root
        fun refused(reason: String, line: Int = 1) = PassResult(name, emptyList(),
            refusals = listOf(RuleRefusal(rule, file, line, reason)), registeredRuleIds = registeredRuleIds)

        val before: Map<String, String>
        val edits = linkedMapOf<String, Pair<String, String?>>()
        val matches: Set<String>
        try {
            before = inspect(root)
            rule = GRADLE
            file = root.resolve("build.gradle")
            val build = ForgeGradlePass.plan(before, context) { file = root.resolve(it) }
            build.files.forEach { (path, text) -> edits[path] = GRADLE to text }
            rule = METADATA
            file = root.resolve(TOML)
            val metadata = ForgeMetadataPass.parse(before.getValue(TOML), build)
            rule = SDK
            file = root
            val pair = requireNotNull(sdk) { "Missing locked Forge and Yarn Fabric SDK pair" }
            file = root.resolve("src/main/java")
            rule = JavaMigration.SCOPE
            val sources = before.filterKeys { it.endsWith(".java") }
            val result = JavaMigration.migrate(sources, build.id,
                listOf(pair.source) + pair.sourceClasspath, listOf(pair.target) + pair.targetClasspath)
            matches = result.matches() + setOf(GRADLE, METADATA)
            result.sources().forEach { (path, text) ->
                if (text != before[path]) edits[path] = JavaMigration.API to text
            }
            rule = METADATA
            file = root.resolve(JSON)
            edits[JSON] = METADATA to ForgeMetadataPass.render(metadata, result.main(), result.client())
            edits[TOML] = METADATA to null
            rule = LAYOUT
            file = root
            require(inspect(root) == before) { "Project changed while planning migration" }
        } catch (e: JavaMigration.Refusal) {
            rule = e.rule
            file = root.resolve(e.path)
            return refused(e.message!!, e.line)
        } catch (e: Exception) {
            return refused(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.name)
        }
        val changes = edits.map { (path, edit) ->
            Change(root.resolve(path), 1, "Convert $path", before[path].orEmpty(), edit.second.orEmpty(),
                Confidence.MEDIUM, edit.first)
        }
        val accepted = PassResult(name, changes, acceptedMatches = matches.toList(), registeredRuleIds = registeredRuleIds)
        // All refusal paths end above. An I/O failure during publication is a pipeline error.
        if (write) publish(root, before, edits.mapValues { it.value.second })
        return accepted
    }

    private fun inspect(root: Path): Map<String, String> {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Indirect project root" }
        val read = mutableMapOf<String, String>()
        val required = setOf("settings.gradle", "build.gradle", "gradle.properties", TOML, WRAPPER)
        val sourcePath = Regex("""src/main/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)+[A-Za-z_$][A-Za-z0-9_$]*\.java""")
        Files.walk(root).use { stream ->
            stream.sorted().forEach { path ->
                val key = root.relativize(path).joinToString("/")
                if (key.substringBefore('/') in setOf(".git", ".gradle", "build", "out", "run")) return@forEach
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Indirect path $key" }
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected file $key" }
                val lower = key.lowercase()
                val java = key.startsWith("src/main/java/") && key.endsWith(".java")
                require(!java || key.matches(sourcePath)) {
                    "Unproven source path $key"
                }
                when {
                    key in required || java -> read[key] = Files.readString(path)
                    key == "gradle/wrapper/gradle-wrapper.jar" -> Unit
                    lower.contains("mixin") || lower.contains("accesstransformer") ||
                        lower.contains("coremod") || lower.endsWith(".accesswidener") ||
                        lower.endsWith("mods.toml") || lower.endsWith("fabric.mod.json") ||
                        lower.endsWith("quilt.mod.json") || lower.contains("meta-inf/") ||
                        lower.startsWith("buildsrc/") || lower.startsWith("gradle/") ||
                        lower.endsWith(".gradle.dcl") || lower.endsWith(".kts") ||
                        lower.endsWith(".gradle") ||
                        lower.endsWith("/gradle.properties") || lower.endsWith(".jar") ||
                        lower.endsWith(".class") || lower.endsWith(".java") || lower.endsWith(".kt") ||
                        lower.endsWith(".groovy") || lower.endsWith(".scala") ->
                        error("Unsupported module, build logic or loader resource $key")
                    key.startsWith("src/") -> require(key == "src/main/resources/pack.mcmeta" ||
                        key.startsWith("src/main/resources/assets/") || key.startsWith("src/main/resources/data/")) {
                        "Unclassified source or resource $key"
                    }
                }
            }
        }
        require(read.keys.containsAll(required)) { "Missing ${required - read.keys}" }
        require(read.keys.any { it.endsWith(".java") }) { "No Java sources" }
        require(Files.notExists(root.resolve(JSON), NOFOLLOW_LINKS)) { "Fabric descriptor already exists" }
        return read
    }

    /**
     * Publish only a fully admitted project. Stage all new bytes beside their destinations first.
     * Link the new descriptor without clobbering an intervening writer. Retire the parsed TOML last.
     * An I/O error propagates after reverse-order restoration, never as a successful partial port.
     */
    private fun publish(root: Path, before: Map<String, String>, edits: Map<String, String?>) {
        val staged = linkedMapOf<String, Path>()
        val applied = mutableListOf<String>()
        fun stage(key: String, text: String): Path {
            val temp = Files.createTempFile(root.resolve(key).parent, ".modporter-", ".tmp")
            staged[key] = temp
            return Files.writeString(temp, text)
        }
        fun unchanged(key: String): Boolean {
            val file = root.resolve(key)
            return Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file &&
                Files.readString(file) == before.getValue(key)
        }
        try {
            for ((key, text) in edits) {
                if (text != null) stage(key, text)
            }
            for ((key, temp) in staged) {
                val file = root.resolve(key)
                if (key == JSON) {
                    Files.createLink(file, temp)
                } else {
                    check(unchanged(key)) { "Input changed during publication: $key" }
                    Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
                }
                applied.add(key)
            }
            check(unchanged(TOML)) { "Descriptor changed during publication" }
            Files.delete(root.resolve(TOML))
        } catch (failure: Exception) {
            applied.asReversed().forEach { key ->
                try {
                    val file = root.resolve(key)
                    check(Files.readString(file) == edits.getValue(key)) { "Concurrent change during rollback: $key" }
                    if (key == JSON) {
                        check(Files.isSameFile(file, staged.getValue(key)))
                        Files.delete(file)
                    } else {
                        Files.move(stage(key, before.getValue(key)), file, ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
            }
            throw IOException("Could not publish Forge to Fabric plan", failure)
        } finally {
            staged.values.forEach { Files.deleteIfExists(it) }
        }
    }
}
