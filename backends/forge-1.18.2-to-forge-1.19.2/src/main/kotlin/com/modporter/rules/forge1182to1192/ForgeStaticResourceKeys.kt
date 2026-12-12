package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The narrow key-only profile does not require or admit JEI as a compiler input. */
internal class ForgeStaticResourceKeys(
    private val evidence: String,
    private val conflict: Boolean = false,
    private val models: Boolean = false
) : ProjectScopedPass {
    override val name = if (models) "Forge model resource arguments" else "Forge static resource key construction"
    override val order = -3
    private val rule = if (models) "forge-typed-model-resource-arguments" else "forge-typed-static-resource-key-factory"
    override val registeredRuleIds = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun operands(): Pair<List<Path>,List<Path>> {
        val fields = evidence.split('\t')
        require(fields.size == 4) { "Two exact compiler manifest digests and absolute paths are required" }
        fun side(i: Int) = if (models) HistoricRegistryAndTickClasspath.admitModelResources(
            Path.of(fields[i+1]), fields[i], i == 0
        ) else HistoricRegistryAndTickClasspath.admitStaticResourceKeys(
            Path.of(fields[i+1]), fields[i], i == 0
        )
        return side(0) to side(2)
    }

    private fun inspect(units: List<HistoricJavaAttribution.Unit>): TypedStaticResourceKey.Plan {
        require(units.none { unit ->
            val ns = unit.tree().packageName?.toString().orEmpty() + "."
            listOf("net.minecraft.", "net.minecraftforge.", "com.mojang.").any { ns.startsWith(it) }
        }) { "Authored platform declarations invalidate the resource-key proof" }
        if (models) return TypedModelResourceArguments.inspect(units)
        return TypedStaticResourceKey.inspect(units, mutableSetOf(), true)
    }

    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (Files.notExists(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        return try {
            require(!conflict) { "Model, static-key and JEI compiler profiles are mutually exclusive" }
            val cp = operands()
            val graph = freezeOriginalJavaGraph(root)
            val old = HistoricJavaAttribution.compile(
                root, cp.first, graph, true, "Resource key source does not bind to the old platform", ::inspect
            )
            if (old.edits().isEmpty()) return PassResult(name, emptyList())
            val grouped = old.edits().groupBy { it.binding().path() }.toSortedMap()
            val post = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes = grouped.map { (relative, edits) ->
                val file = root.resolve(relative).normalize()
                require(file.startsWith(root) && root.relativize(file).toString() == relative)
                val first = edits.first()
                val bytes = first.original()
                var cursor = 0
                val after = buildString {
                    for (e in edits.sortedBy { it.start() }) {
                        require(e.original() == bytes && first.sha() == e.sha() &&
                            e.start() >= cursor && e.end() in e.start()..bytes.length)
                        append(bytes, cursor, e.start())
                        append(e.replacement())
                        cursor = e.end()
                    }
                    append(bytes, cursor, bytes.length)
                }
                post[relative] = HistoricJavaAttribution.Postimage(first.sha(), after)
                val description = if (models) "Use stock resource factories in typed parent and texture slots"
                    else "Keep static resource keys on the stock namespace and path factory"
                Change(file, first.line(), description,
                    bytes, after, Confidence.HIGH, rule)
            }
            val target = HistoricJavaAttribution.compilePostimage(
                root, cp.second, graph, post, "Target resource key graph did not bind", ::inspect
            )
            require(target.edits().isEmpty() && target.bindings() == old.bindings()) {
                "The target static factory, namespace, path or original binding changed"
            }
            require(operands() == cp && freezeOriginalJavaGraph(root) == graph) {
                "Compiler roles or resource key source changed"
            }
            fun accepted(installed: List<Change>) = installed.flatMap {
                List(grouped.getValue(root.relativize(it.file).toString()).size) { rule }
            }
            if (!write) return PassResult(name, changes, acceptedMatches = accepted(changes))
            val result = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val installed = changes.filter { root.relativize(it.file) in result.installed() }
            PassResult(name, installed, errors = result.failures(), acceptedMatches = accepted(installed))
        } catch (ex: Exception) {
            PassResult(name, emptyList(), refusals = listOf(
                RuleRefusal(rule, root, 1, ex.message?.takeIf { it.isNotBlank() } ?: "Unproven resource key")
            ))
        }
    }
}

/** Both compiler profiles require the same complete, ungenerated Java source graph. */
internal fun freezeOriginalJavaGraph(root: Path): String {
    val other = listOf(root.parent.parent.resolve("generated"), root.parent.resolve("kotlin"),
        root.parent.resolve("scala"), root.parent.resolve("groovy"))
    require(other.all { Files.notExists(it, NOFOLLOW_LINKS) }) { "Unaccounted generated or mixed-language sources" }
    Files.walk(root).use { paths ->
        require(paths.noneMatch { it.fileName.toString().substringAfterLast('.', "") in
            setOf("class", "kt", "scala", "groovy") }) { "Precompiled or mixed Java source tree" }
    }
    return HistoricJavaAttribution.freezeAnchored(root)
}

