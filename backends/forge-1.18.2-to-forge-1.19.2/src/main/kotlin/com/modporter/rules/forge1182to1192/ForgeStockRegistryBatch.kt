package com.modporter.rules.forge1182to1192

import com.sun.source.tree.MemberSelectTree
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Explicit sound/menu/entity trio. Existing individual profile semantics remain separate. */
internal class ForgeStockRegistryBatch(
    private val evidence: String,
    private val conflictingProfiles: Boolean,
) : ProjectScopedPass {
    override val name = "Forge atomic stock registry cohort"
    override val order = 0
    private val menu = "forge-stock-registry-batch-menu"
    private val entity = "forge-stock-registry-batch-entity"
    private val sound = "forge-stock-deferred-sound-resource-key"
    override val registeredRuleIds = setOf(menu, entity, sound)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Span(val relative: String, val sha: String, val start: Int, val end: Int,
                            val old: String, val after: String, val rule: String)
    private data class TargetSelector(val path: String, val end: Int, val owner: String, val name: String)
    private data class Draft(val relative: Path, val change: Change, val spans: List<Span>)

    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        try {
            require(!conflictingProfiles) { "Select the atomic stock registry cohort or independent registry profiles, not both" }
            val input = evidence.split('\t')
            require(input.size == 7 && listOf(1, 4, 6).all { input[it].matches(Regex("[0-9a-f]{64}")) }) {
                "Expected seven exact atomic stock registry operands"
            }
            val legacyManifest = Path.of(input[0])
            val registryTargetArtifact = Path.of(input[2])
            val stockOld = Path.of(input[3])
            val stockTarget = Path.of(input[5])
            require(listOf(legacyManifest, registryTargetArtifact, stockOld, stockTarget).all { it.isAbsolute }) {
                "Expected operator-pinned absolute registry operands"
            }
            val (legacyDigest, stockOldDigest, stockTargetDigest) = listOf(input[1], input[4], input[6])
            require(root == root.toRealPath()) { "Unverified source root" }
            val beforeGraph = HistoricJavaAttribution.freezeAnchored(root)
            val menuProfile = TypedMenuRegistryProfile(legacyManifest, legacyDigest, registryTargetArtifact)
            val legacy = menuProfile.admit()
            val (mp, ep) = HistoricJavaAttribution.compile(root, legacy, beforeGraph, true,
                "Historic menu and entity cohort did not attribute") { units ->
                fun plan(scope: TypedMenuRegistryField.Scope): TypedMenuRegistryField.Plan {
                    val options = units.map { TypedMenuRegistryField.inspect(it, scope) }
                    return TypedMenuRegistryField.Plan(options.flatMap { it.edits() }, options.flatMap { it.holds() })
                }
                plan(TypedMenuRegistryField.Scope.MENU) to plan(TypedMenuRegistryField.Scope.ENTITY_REGISTRIES)
            }
            fun oldCp() = StockDeferredSoundClasspath.admit(stockOld, stockOldDigest, true)
            fun targetCp() = StockDeferredSoundClasspath.admit(stockTarget, stockTargetDigest, false)
            val old = oldCp()
            val target = targetCp()
            val (sp, oldKeys) = HistoricJavaAttribution.compile(root, old, beforeGraph, true,
                "Historic deferred registry cohort did not attribute") { units ->
                TypedStockDeferredSoundRegistry.inspect(units, false) to
                    TypedStockDeferredSoundRegistry.inspect(units, true)
            }
            fun holds(p: TypedMenuRegistryField.Plan, rule: String) = p.holds().map {
                RuleRefusal(rule, root.resolve(it.file()), it.line(), it.reason())
            }
            val refused = holds(mp, menu) + holds(ep, entity) +
                sp.filter { it.refusal() != null }.map { RuleRefusal(sound, root.resolve(it.file()), it.line(), it.refusal()) }
            if (refused.isNotEmpty()) return PassResult(name, emptyList(), refusals = refused)
            fun spans(p: TypedMenuRegistryField.Plan, rule: String) = p.edits().map {
                Span(it.file(), it.sha(), it.start(), it.end(), it.before(), it.after(), rule)
            }
            val soundEdits = sp.filter { it.edit() != null }
            val spans = spans(mp, menu) + spans(ep, entity) + soundEdits.map {
                Span(it.file(), it.sha(), it.edit().start(), it.edit().end(), it.edit().before(),
                    it.edit().replacement(), sound)
            }
            if (spans.isEmpty()) return PassResult(name, emptyList())
            val postimages = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
            val drafts = spans.groupBy { it.relative }.toSortedMap().map { (name, bits) ->
                val file = root.resolve(name).normalize()
                require(file.startsWith(root) && root.relativize(file).toString() == name) { "Noncanonical source span" }
                val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(4_000_001) }
                val text = String(bytes, UTF_8)
                require(bytes.size <= 4_000_000 && bytes.contentEquals(text.toByteArray(UTF_8)) &&
                    bits.all { it.sha == TypedDictionaryProof.textSha(text) }) { "Source span digest changed" }
                var after = text
                var right = text.length
                for (e in bits.sortedByDescending { it.start }) {
                    require(e.start >= 0 && e.end in (e.start + 1)..right &&
                        text.substring(e.start, e.end) == e.old) { "Changed or overlapping registry claim" }
                    right = e.start
                    after = after.replaceRange(e.start, e.end, e.after)
                }
                postimages[name] = HistoricJavaAttribution.Postimage(bits.first().sha, after)
                Draft(Path.of(name), Change(file, 1, "Reconcile verified stock registry sites as one cohort",
                    text, after, Confidence.HIGH, bits.first().rule), bits)
            }
            // One target compilation sees the complete combined source graph, never a half-converted one.
            val soundKeys = (oldKeys + soundEdits).groupingBy { it.file() }.eachCount()
            val targetSelectors = drafts.flatMap { draft ->
                var offset = 0
                draft.spans.sortedBy { it.start }.mapNotNull { e ->
                    val end = offset + e.start + e.after.length
                    offset += e.after.length - (e.end - e.start)
                    if (e.rule == sound) null else TargetSelector(e.relative, end,
                        if (e.old == "CONTAINER_TYPES") "net.minecraftforge.registries.ForgeRegistries.Keys"
                        else "net.minecraftforge.registries.ForgeRegistries", e.after)
                }
            }.toSet()
            HistoricJavaAttribution.compilePostimage(root, target, beforeGraph, postimages,
                "Combined target registry cohort did not attribute") { units ->
                val exact = mutableSetOf<TargetSelector>()
                for (unit in units) {
                    object : TreePathScanner<Void, Void>() {
                        override fun visitMemberSelect(node: MemberSelectTree, p: Void?): Void? {
                            val item = unit.trees().getElement(currentPath)
                            val type = item?.enclosingElement
                            if (item is VariableElement && type is TypeElement && unit.trees().getPath(type) == null) {
                                val pos = unit.trees().sourcePositions.getEndPosition(unit.tree(), node)
                                val matching = TargetSelector(unit.relativePath(), pos.toInt(),
                                    type.qualifiedName.toString(), item.simpleName.toString())
                                if (matching in targetSelectors) exact.add(matching)
                            }
                            return super.visitMemberSelect(node, p)
                        }
                    }.scan(unit.tree(), null)
                }
                require(exact == targetSelectors) { "Combined target registry selectors did not bind to native owners" }
                require(TypedStockDeferredSoundRegistry.inspect(units, true).groupingBy{ it.file() }.eachCount() == soundKeys) {
                    "Combined sound key no longer binds to exact authority"
                }
            }
            require(beforeGraph == HistoricJavaAttribution.freezeAnchored(root) &&
                old == oldCp() && target == targetCp() &&
                legacy == menuProfile.admit()) {
                "Registry authority changed before the unified commit"
            }
            if (!write) return PassResult(name, drafts.map { it.change }, acceptedMatches = spans.map { it.rule })
            val result = AtomicOldSourceWrites.commit(root, drafts.map {
                AtomicOldSourceWrites.Pending(it.relative, it.change.before, it.change.after)
            }, beforeGraph, true)
            val applied = drafts.filter { it.relative in result.installed() }
            return PassResult(name, applied.map { it.change }, errors = result.failures(),
                acceptedMatches = applied.flatMap { d -> d.spans.map { it.rule } })
        } catch (ex: Exception) {
            return PassResult(name, emptyList(), errors = listOf(ex.message ?: "Stock registry cohort not proved"))
        }
    }
}
