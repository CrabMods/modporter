package com.modporter.rules.forge1165tofabric1165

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

class ForgeToFabric1165RulePackProvider : RulePackProvider {
    override val id = "forge1165-fabric1165"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "forge-1.16.5-to-fabric-1.16.5" &&
            context.source.platform == "forge@1.16.5" && context.target.platform == "fabric@1.16.5")
        return listOf(ForgeToFabricPass(context, options.sdkPair))
    }
}

internal const val TOML = "src/main/resources/META-INF/mods.toml"
internal const val JSON = "src/main/resources/fabric.mod.json"
internal const val WRAPPER = "gradle/wrapper/gradle-wrapper.properties"
internal const val GRADLE = "forge1165.fabric1165.gradle"
internal const val METADATA = "forge1165.fabric1165.metadata"
internal const val LAYOUT = "forge1165.fabric1165.layout"
internal const val SDK = "forge1165.fabric1165.sdk"

/** One invocation owns the entire plan. No shared preview state or independently flushing subpass. */
internal class ForgeToFabricPass(private val context: MigrationContext, private val sdk: SdkPair?) : Pass {
    override val name = "Forge 1.16.5 to Fabric 1.16.5 (PROTOCOL_V1)"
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
            val build = ForgeGradlePass.plan(before, context)
            build.files.forEach { (path, text) -> edits[path] = GRADLE to text }
            rule = METADATA
            file = root.resolve(TOML)
            val metadata = ForgeMetadataPass.parse(before.getValue(TOML), build)
            rule = SDK
            val pair = requireNotNull(sdk) { "Missing locked MCP Forge and Yarn Fabric SDK pair" }
            rule = JavaMigration.SCOPE
            file = root.resolve("src/main/java")
            val sources = before.filterKeys { it.endsWith(".java") }
            val result = JavaMigration.migrate(sources, build.id,
                listOf(pair.source) + pair.sourceClasspath, listOf(pair.target) + pair.targetClasspath)
            matches = result.matches()
            result.sources().forEach { (path, text) ->
                if (text != before[path]) edits[path] = JavaMigration.API to text
            }
            rule = METADATA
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
        // All refusal paths end above. An I/O failure during publication is a pipeline error.
        if (write) publish(root, before, edits.mapValues { it.value.second })
        return PassResult(name, changes, acceptedMatches = matches.toList(), registeredRuleIds = registeredRuleIds)
    }

    private fun inspect(root: Path): Map<String, String> {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Indirect project root" }
        val read = linkedMapOf<String, String>()
        val seen = mutableSetOf<String>()
        val required = setOf("settings.gradle", "build.gradle", "gradle.properties", TOML, WRAPPER)
        Files.walk(root).use { stream ->
            stream.sorted().forEach { path ->
                val key = root.relativize(path).joinToString("/")
                if (key.substringBefore('/') in setOf(".git", ".gradle", "build", "out", "run")) return@forEach
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Indirect path $key" }
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                require(seen.add(key.lowercase())) { "Case-ambiguous project path $key" }
                require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected file $key" }
                val lower = key.lowercase()
                require(key.none { it == '\\' || it == '%' || it == '?' || it == '#' }) { "Ambiguous path $key" }
                val java = key.startsWith("src/main/java/") && key.endsWith(".java")
                when {
                    key in required || java -> read[key] = Files.readString(path)
                    key == "gradle/wrapper/gradle-wrapper.jar" -> Unit
                    lower.endsWith(".mixins.json") || lower.endsWith(".mixin.json") ||
                        lower.endsWith("accesstransformer.cfg") || lower.endsWith("_at.cfg") ||
                        lower.endsWith("coremods.json") || lower.endsWith(".accesswidener") ||
                        lower.endsWith("mods.toml") || lower.endsWith("fabric.mod.json") ||
                        lower.endsWith("quilt.mod.json") || lower.contains("meta-inf/") ||
                        lower.startsWith("buildsrc/") || lower.startsWith("gradle/") ||
                        lower.endsWith(".gradle") || lower.endsWith(".gradle.kts") ||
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

    /** Same-directory atomic file replacements with rollback. Never retry a non-atomic move. */
    private fun publish(root: Path, before: Map<String, String>, edits: Map<String, String?>) {
        val applied = mutableListOf<String>()
        fun replace(key: String, value: String?) {
            val path = root.resolve(key)
            if (value == null) {
                Files.delete(path)
                return
            }
            val temp = Files.createTempFile(path.parent, ".modporter-", ".tmp")
            try {
                Files.writeString(temp, value)
                Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        try {
            edits.forEach { (key, value) ->
                replace(key, value)
                applied.add(key)
            }
        } catch (failure: Exception) {
            applied.asReversed().forEach { key ->
                try {
                    replace(key, before[key])
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
            }
            throw IOException("Could not publish Forge to Fabric plan", failure)
        }
    }
}
