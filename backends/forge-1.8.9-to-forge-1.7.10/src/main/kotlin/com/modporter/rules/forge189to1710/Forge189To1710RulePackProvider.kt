package com.modporter.rules.forge189to1710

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
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal const val ROUTE = "forge-1.8.9-to-forge-1.7.10"
internal const val PACK = "forge189-forge1710"

class Forge189To1710RulePackProvider : RulePackProvider {
    override val id = PACK

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == ROUTE && context.route.from == "forge@1.8.9" &&
            context.route.to == "forge@1.7.10")
        return listOf(BackportPass(requireNotNull(options.sdkPair) { "$ROUTE requires --sdk-lock" }))
    }
}

internal enum class Rule(val description: String) {
    SDK("Verify named Forge SDKs"),
    BUILD("Retarget ForgeGradle and its wrapper"),
    METADATA("Retarget mcmod.info"),
    ASSETS("Check flat legacy resources"),
    JAVA("Check Java ownership and supported uses"),
    MOD("Retarget FML mod declaration"),
    KEY_INPUT("Route an isolated key listener to the FML game event bus"),
    POSITION("Expand integer World coordinates"),
    STATE("Lower a proven block and metadata pair"),
    DIRECTION("Lower a shared direction and its offsets");

    val id = "$PACK-${name.lowercase()}"
}

internal data class Edit(val rule: Rule, val line: Int, val before: String, val after: String)
internal data class Rewrite(val text: String, val edits: List<Edit> = emptyList())
internal class Unsupported(val rule: Rule, val line: Int, val reason: String, cause: Throwable? = null) :
    IllegalArgumentException(reason, cause)

// Only explicit rule diagnostics can cross the report boundary. Never serialize a library exception.
internal class InvalidInput(val reason: String) : IllegalArgumentException(reason)

internal inline fun requireInput(valid: Boolean, reason: () -> String) {
    if (!valid) throw InvalidInput(reason())
}

/** All transformations share the same decision. The host may continue after a failed Pass. */
internal class BackportPass(private val sdk: SdkPair) : Pass {
    override val name = "Forge 1.8.9 to 1.7.10 backport"
    override val order = 100
    override val migratesBuildRoot = true
    override val registeredRuleIds = Rule.values().map { it.id }.toSet()
    override fun analyze(projectDir: Path) = plan(projectDir, false)
    override fun apply(projectDir: Path) = plan(projectDir, true)

    private data class Write(val file: Path, val rule: Rule, val original: String, val replacement: String)

    private fun plan(root: Path, apply: Boolean): PassResult {
        val writes = mutableListOf<Write>()
        val changes = mutableListOf<Change>()
        var relative = Path.of(".")
        var rule = Rule.SDK
        try {
            SdkSurface.verify(sdk)
            rule = Rule.BUILD
            requireInput(Files.isDirectory(root) && !Files.isSymbolicLink(root)) { "Expected a real project directory" }
            val files = Files.walk(root).use { paths ->
                paths.sorted().filter { file ->
                    requireInput(!Files.isSymbolicLink(file)) { "Symlink in project: ${root.relativize(file)}" }
                    !Files.isDirectory(file)
                }.toList()
            }
            requireInput(root.resolve("build.gradle") in files) { "Missing root build.gradle" }
            var expandsMetadata = false
            for (file in files) {
                relative = root.relativize(file)
                val path = relative.joinToString("/")
                val base = file.fileName.toString()
                requireInput(Files.isRegularFile(file)) { "Non-regular input" }
                fun transform(owner: Rule, rewrite: (String) -> Rewrite) {
                    rule = owner
                    val input = Files.readString(file)
                    val output = rewrite(input)
                    if (input == output.text) return
                    requireInput(output.edits.isNotEmpty()) { "Unreported edit" }
                    writes += Write(file, owner, input, output.text)
                    changes += output.edits.map {
                        Change(relative, it.line, it.rule.description, it.before, it.after, Confidence.HIGH, it.rule.id)
                    }
                }
                rule = Rule.BUILD
                when {
                    path == "build.gradle" -> transform(Rule.BUILD) {
                        val build = LegacyBuild.inspect(it)
                        expandsMetadata = build.expandsMetadata
                        build.rewrite
                    }
                    path == "settings.gradle" -> transform(Rule.BUILD, LegacyBuild::settings)
                    path == "gradle/wrapper/gradle-wrapper.properties" -> transform(Rule.BUILD, LegacyBuild::wrapper)
                    path == "gradle.properties" -> transform(Rule.BUILD, LegacyBuild::properties)
                    base.endsWith(".gradle") || base.endsWith(".gradle.kts") ||
                        base == "gradle-wrapper.properties" || base == "gradle.properties" ||
                        path.startsWith("buildSrc/") -> throw InvalidInput("Unsupported build script or multi-project layout")
                    path.startsWith("src/main/resources/") -> {
                        rule = Rule.ASSETS
                        LegacyResources.checkPath(path.removePrefix("src/main/resources/"))
                        if (base == "mcmod.info") transform(Rule.METADATA) {
                            LegacyResources.metadata(it, expandsMetadata)
                        }
                        if (base == "pack.mcmeta") transform(Rule.ASSETS, LegacyResources::pack)
                    }
                    path.startsWith("src/main/java/") && base.endsWith(".java") ->
                        transform(Rule.JAVA) { source ->
                            val result = JavaBackport.rewrite(source)
                            if (result.edits.any { it.rule == Rule.KEY_INPUT }) {
                                rule = Rule.SDK
                                SdkSurface.verifyKeyInput(sdk)
                                rule = Rule.JAVA
                            }
                            result
                        }
                    base == "mcmod.info" || path.startsWith("src/") || base.endsWith(".java") ||
                        base.endsWith(".scala") || base.endsWith(".kt") || base.endsWith(".groovy") ->
                        throw InvalidInput("Unsupported source or resource layout")
                }
            }
            // Do not let a stale plan overwrite a concurrent edit.
            for (write in writes) {
                relative = root.relativize(write.file)
                rule = write.rule
                requireInput(!Files.isSymbolicLink(write.file) && Files.readString(write.file) == write.original) {
                    "Input changed during planning"
                }
            }
        } catch (e: Exception) {
            val unsupported = e as? Unsupported
            val reason = when (e) {
                is Unsupported -> e.reason
                is IOException, is UncheckedIOException, is SecurityException -> "Cannot read project input"
                is InvalidInput -> e.reason
                else -> "Failed to validate ${rule.name.lowercase()} input"
            }
            val refusal = RuleRefusal((unsupported?.rule ?: rule).id, relative, unsupported?.line ?: 1, reason)
            return PassResult(name, emptyList(), refusals = listOf(refusal), registeredRuleIds = registeredRuleIds)
        }
        if (apply) publish(writes)
        return PassResult(name, changes, registeredRuleIds = registeredRuleIds)
    }

    // No file or temporary directory is created during planning. Publication faults are
    // I/O errors, never rule refusals. Restore previously replaced files on failure.
    private fun publish(writes: List<Write>) {
        fun replace(file: Path, text: String) {
            val temp = Files.createTempFile(file.parent, ".modporter-", ".tmp")
            try {
                Files.writeString(temp, text)
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        val published = mutableListOf<Write>()
        try {
            for (write in writes) {
                replace(write.file, write.replacement)
                published += write
            }
        } catch (failure: Exception) {
            for (write in published.asReversed()) {
                try {
                    replace(write.file, write.original)
                } catch (restore: Exception) {
                    failure.addSuppressed(restore)
                }
            }
            throw failure
        }
    }
}
