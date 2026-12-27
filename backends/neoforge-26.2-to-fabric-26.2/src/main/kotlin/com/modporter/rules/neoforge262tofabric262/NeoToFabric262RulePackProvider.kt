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
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.invariantSeparatorsPathString

class NeoToFabric262RulePackProvider : RulePackProvider {
    override val id = "neoforge262-fabric262"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "neoforge-26.2-to-fabric-26.2" &&
            context.source.platform == "neoforge@26.2" && context.target.platform == "fabric@26.2" &&
            listOf(context.source, context.target).all { it.javaRelease == 25 && it.mappingMode == "unobfuscated" })
        val pair = requireNotNull(options.sdkPair) { "$id requires a verified --sdk-lock" }
        return listOf(AtomicMigration(SdkSymbols(pair)))
    }
}

internal enum class Rule(val suffix: String) {
    LAYOUT("layout"), SDK("sdk"), BUILD("build.loom"), PROPERTIES("build.properties"),
    WRAPPER("build.wrapper"), METADATA("metadata.fabric-mod-json"), ENTRY("entrypoint"),
    EVENT("event.lifecycle"), CLIENT("event.client"), COMMAND("event.commands"),
    REGISTRY("registry.items"), SCOPE("java.scope"), REFLECTION("java.reflection"), VALIDATE("validate");

    val id get() = "neo262-fabric262.$suffix"
}

// One engine pass owns the entire transaction. No earlier PassResult can report
// a successful change when a later planner rejects the same source tree.
internal class AtomicMigration(private val sdk: Symbols) : Pass {
    override val name = "NeoForge 26.2 to Fabric 26.2"
    override val order = 10
    override val migratesBuildRoot = true
    override val registeredRuleIds = Rule.entries.map { it.id }.toSet()
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(dir: Path, apply: Boolean): PassResult {
        val plan = Plan(dir.toAbsolutePath().normalize(), sdk)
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
            val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds,
                refusals = listOf(RuleRefusal(plan.rule.id, plan.file, plan.line, reason)))
        }
        // I/O failure is a transaction failure, never a successful rule or a semantic refusal.
        if (apply) plan.commit()
        return PassResult(name, plan.changes, acceptedMatches = plan.changes.map { it.ruleId },
            registeredRuleIds = registeredRuleIds)
    }
}

internal const val RES = "src/main/resources/"
internal const val TOML = "${RES}META-INF/neoforge.mods.toml"
internal const val JAVA = "src/main/java/"

internal class Plan(val root: Path, val sdk: Symbols) {
    var rule = Rule.LAYOUT
    var file = root
    var line = 1
    val files = sortedSetOf<String>()
    val changes = mutableListOf<Change>()
    private val originals = linkedMapOf<Path, String?>()
    private val outputs = linkedMapOf<Path, String?>()

    fun at(rule: Rule, path: String, line: Int = 1) {
        this.rule = rule
        this.file = root.resolve(path)
        this.line = line
    }

    fun inspect() {
        require(root.toRealPath() == root) { "Aliased project root" }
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
                if (Files.isDirectory(path)) return@forEach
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
        require(p.normalize() == p && p.startsWith(root) && Files.isRegularFile(p, NOFOLLOW_LINKS) &&
            p.toRealPath() == p) { "Missing or aliased input $path" }
        return requireNotNull(originals.getOrPut(p) { Files.readString(p) })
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
            originals[p] = null
        } else read(path)
        if (originals[p] == text) return
        outputs[p] = text
        change(rule, path, 1, description, if (create) "(absent)" else path, if (text == null) "(removed)" else path)
    }

    fun change(rule: Rule, path: String, line: Int, description: String, before: String, after: String) {
        changes.add(Change(root.resolve(path), line, description, before, after, Confidence.HIGH, rule.id))
    }

    fun verify() {
        for ((path, old) in originals) {
            at(Rule.VALIDATE, root.relativize(path).toString())
            require(if (old == null) Files.notExists(path, NOFOLLOW_LINKS)
                else path.toRealPath() == path && Files.readString(path) == old) { "Input changed during migration: $path" }
        }
    }

    fun commit() {
        // All paths have existing parents. Publish new files without replacing
        // a competing creator, replace existing files atomically, retire TOML last.
        fun replace(path: Path, text: String) {
            val temp = Files.createTempFile(path.parent, ".modporter-", ".tmp")
            try {
                Files.writeString(temp, text)
                Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        val applied = mutableListOf<Path>()
        try {
            for ((path, text) in outputs.entries.sortedBy { it.value == null }) {
                when {
                    text == null -> Files.delete(path)
                    originals[path] == null -> {
                        Files.createFile(path)
                        applied.add(path)
                        Files.writeString(path, text)
                        continue
                    }
                    else -> replace(path, text)
                }
                applied.add(path)
            }
        } catch (failure: Exception) {
            for (path in applied.asReversed()) {
                try {
                    val old = originals[path]
                    if (old == null) Files.delete(path) else replace(path, old)
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
            }
            throw failure
        }
    }
}
