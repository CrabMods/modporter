package com.modporter.rules.neoforge262tofabric262

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

class NeoToFabric262RulePackProvider : RulePackProvider {
    override val id = "neoforge262-fabric262"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "neoforge-26.2-to-fabric-26.2" &&
            context.source.platform == "neoforge@26.2" && context.target.platform == "fabric@26.2" &&
            listOf(context.source, context.target).all { it.javaRelease == 25 && it.mappingMode == "unobfuscated" })
        return listOf(AtomicMigration(options.sdkPair?.let(::SdkSymbols)))
    }
}

internal enum class Rule(val suffix: String) {
    LAYOUT("layout"), SDK("sdk"), BUILD("build.loom"), PROPERTIES("build.properties"),
    WRAPPER("build.wrapper"), METADATA("metadata.fabric-mod-json"), ENTRY("entrypoint"),
    EVENT("event.lifecycle"), CLIENT("event.client"), COMMAND("event.commands"),
    REGISTRY("registry.items"), SCOPE("java.scope"), REFLECTION("java.reflection"), VALIDATE("validate");

    val id get() = "neo262-fabric262.$suffix"

    // Parser, filesystem and SDK exceptions can contain arbitrary source or
    // machine paths. Only publish diagnostics from this closed vocabulary.
    fun reason(failure: Exception): String = when (failure) {
        is java.nio.file.NoSuchFileException -> "Required project input is missing"
        is java.nio.file.AccessDeniedException -> "Access to required input was denied"
        is java.io.IOException -> "Unable to read or verify the required input"
        else -> when (this) {
            LAYOUT -> "Expected a single project with unaliased source paths"
            SDK -> "Required SDK owner or exact member signature could not be verified"
            BUILD -> "Expected a supported, unambiguous ModDevGradle build and settings pair"
            PROPERTIES -> "Check property names, duplicates, escaping and pinned versions"
            WRAPPER -> "Check wrapper distribution, checksum and property syntax"
            METADATA -> "Unsupported or conflicting loader metadata, dependency or resource"
            ENTRY -> "Check entrypoint identity, constructor and initializer ownership"
            EVENT, CLIENT, COMMAND -> "Unsupported callback signature, distribution or event use"
            REGISTRY -> "Cannot prove item factory ownership, binding order or post-registration reads"
            SCOPE -> "Cannot prove Java syntax or unique lexical ownership"
            REFLECTION -> "Unproven reflective lookup or method reference"
            VALIDATE -> "Input changed or an unconsumed loader reference remains"
        }
    }
}

// The shared report writers call Path.toString(), including on Windows.
// This value is for display only. All I/O uses the original filesystem Path.
private data class ReportPath(val relative: Path) : Path by relative {
    override fun toString() = relative.invariantSeparatorsPathString
}

// One engine pass owns the entire transaction. No earlier PassResult can report
// a successful change when a later planner rejects the same source tree.
internal class AtomicMigration(
    private val sdk: Symbols?,
    private val beforeCleanup: (Path) -> Unit = {}
) : Pass {
    override val name = "NeoForge 26.2 to Fabric 26.2"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = Rule.entries.map { it.id }.toSet()
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(dir: Path, apply: Boolean): PassResult {
        val verifiedSdk = sdk ?: return PassResult(
            name, emptyList(), registeredRuleIds = registeredRuleIds,
            refusals = listOf(RuleRefusal(Rule.SDK.id, Path.of("."), 1,
                Rule.SDK.reason(IllegalArgumentException("neoforge262-fabric262 requires a verified --sdk-lock"))))
        )
        val plan = Plan(dir.toAbsolutePath().normalize(), verifiedSdk)
        try {
            plan.inspect()
            val build = GradlePass(plan)
            val metadata = MetadataPass(plan, build.properties())
            val mod = metadata.read()
            build.retarget(mod)
            val entries = JavaPass(plan, mod).migrate()
            metadata.emit(mod, entries)
            plan.verify()
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds,
                refusals = listOf(RuleRefusal(plan.rule.id, plan.reportFile(), plan.line, plan.rule.reason(failure))))
        }
        // I/O failure is a transaction failure, never a successful rule or a semantic refusal.
        val notes = if (apply) plan.commit(beforeCleanup = beforeCleanup) else emptyList()
        return PassResult(name, plan.changes, notes = notes, acceptedMatches = plan.changes.map { it.ruleId },
            registeredRuleIds = registeredRuleIds)
    }
}

internal const val RES = "src/main/resources/"
internal const val TOML = "${RES}META-INF/neoforge.mods.toml"
internal const val JAVA = "src/main/java/"

internal class Plan(val root: Path, val sdk: Symbols) {
    var rule = Rule.LAYOUT
    private var file = root
    var line = 1
    val files = sortedSetOf<String>()
    val changes = mutableListOf<Change>()
    private val inputs = OwnedFiles(root)
    private val outputs = linkedMapOf<Path, String?>()

    fun at(rule: Rule, path: String, line: Int = 1) {
        this.rule = rule
        require(!Path.of(path).isAbsolute && path.split('/').none { it == ".." || it == "." || it.isEmpty() } &&
            path.none { it == '\\' || it == ':' || it.isISOControl() }) { "Invalid project path" }
        this.file = root.resolve(path)
        this.line = line
    }

    fun reportFile(path: Path = file): Path {
        if (path == root || !path.startsWith(root) || path.normalize() != path) return Path.of(".")
        val relative = root.relativize(path)
        if (relative.any { part -> part.toString().any { it == '\\' || it == ':' || it.isISOControl() } }) {
            return Path.of(".")
        }
        return ReportPath(relative)
    }

    fun inspect() {
        require(root.toRealPath() == root) { "Aliased project root" }
        inputs.observeDirectory(root)
        inputs.capture()
        val tree = root.resolve("src")
        require(Files.isDirectory(tree, NOFOLLOW_LINKS)) { "Expected a single src/main project" }
        for (name in listOf("buildSrc", "build-logic", "gradle/libs.versions.toml", "gradle/verification-metadata.xml",
            "gradle.lockfile", "gradle/dependency-locks")) {
            require(Files.notExists(root.resolve(name), NOFOLLOW_LINKS)) { "Unreviewed build input $name" }
        }
        Files.walk(tree).use { paths ->
            paths.forEach { path ->
                val rel = root.relativize(path).invariantSeparatorsPathString
                at(Rule.LAYOUT, rel)
                require(!Files.isSymbolicLink(path) && path.toRealPath() == path) { "Aliased source path $rel" }
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                    inputs.observeDirectory(path)
                    return@forEach
                }
                require(Files.isRegularFile(path) && (rel.startsWith(JAVA) && rel.endsWith(".java") ||
                    rel.startsWith(RES) && !rel.endsWith(".java"))) { "Unsupported source layout $rel" }
                if (rel.startsWith(RES) && rel != TOML) {
                    at(Rule.METADATA, rel)
                    val resource = rel.removePrefix(RES).lowercase()
                    require(resource != "fabric.mod.json" && !resource.startsWith("meta-inf/") &&
                        !resource.contains("mixin") && !resource.contains("coremod") &&
                        !resource.replace("_", "").contains("accesstransformer") && !resource.endsWith("_at.cfg") &&
                        !resource.endsWith(".accesswidener") && !resource.endsWith(".classtweaker") &&
                        !resource.endsWith(".jar") && !resource.endsWith(".class") &&
                        !resource.contains("/neoforge/") && !resource.startsWith("data/neoforge/")) {
                        "Unsupported loader resource or occupied output $rel"
                    }
                    if (resource.endsWith(".json")) {
                        val text = read(rel)
                        val json = kotlinx.serialization.json.Json.parseToJsonElement(text)
                        if (json is kotlinx.serialization.json.JsonObject) {
                            require(json.keys.none { it in setOf("mixins", "refmap", "injectors", "compatibilityLevel",
                                "minVersion", "fabric:load_conditions", "neoforge:conditions") })
                        }
                        require(!Regex("""["'](?:required|optional)["']\s*:\s*\[|net[./]neoforged|neoforge:|"(?:mixins|refmap|injectors)"\s*:""")
                            .containsMatchIn(text)) { "Unproven loader-specific JSON $rel" }
                    }
                }
                files.add(rel)
            }
        }
    }

    fun read(path: String): String {
        val p = root.resolve(path)
        require(!Path.of(path).isAbsolute && p.normalize() == p && p.startsWith(root) && Files.isRegularFile(p, NOFOLLOW_LINKS) &&
            p.toRealPath() == p) { "Missing or aliased input $path" }
        return inputs.read(p)
    }

    fun stage(path: String, text: String?, rule: Rule, description: String, create: Boolean = false) {
        at(rule, path)
        val p = file
        require(p !in outputs && p.startsWith(root) && p.normalize() == p && p.parent.toRealPath() == p.parent) {
            "Conflicting or unsafe output $path"
        }
        if (create) {
            require(Files.notExists(p, NOFOLLOW_LINKS) && (files + outputs.keys.map {
                root.relativize(it).invariantSeparatorsPathString
            }).none { it.equals(path, ignoreCase = true) }) { "Output already exists: $path" }
            inputs.expectAbsent(p)
        } else if (read(path) == text) return
        outputs[p] = text
        change(rule, path, 1, description, if (create) "(absent)" else path, if (text == null) "(removed)" else path)
    }

    fun change(rule: Rule, path: String, line: Int, description: String, before: String, after: String) {
        changes.add(Change(reportFile(root.resolve(path)), line, description, before, after, Confidence.HIGH, rule.id))
    }

    fun verify() {
        inputs.verify { at(Rule.VALIDATE, root.relativize(it).invariantSeparatorsPathString) }
    }

    fun commit(beforeCleanup: (Path) -> Unit = {}, beforeInstall: (Path) -> Unit = {}) =
        inputs.publish(outputs, beforeInstall, beforeCleanup)
}
