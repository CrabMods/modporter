package com.modporter.rules.forge1182to1192

import com.sun.source.tree.MethodTree
import com.sun.source.util.TreePathScanner
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.jar.JarFile
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.TypeElement

/** Optional closed source scope. No default replacement or client execution claim. */
internal class ForgeHudPostCallback(private val evidence: String) : ProjectScopedPass {
    override val name = "Forge scoped final HUD post callback"
    override val order = 0
    private val rule = "forge-typed-hud-exact-final-post"
    override val registeredRuleIds = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Site(val path: String, val sha: String, val handlerOwner: String, val methodName: String,
                            val spans: List<TypedHudPostCallback.Span>)
    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        try {
            require(root == root.toRealPath()) { "Unverified original Java root" }
            val fields = evidence.split('\t')
            require(fields.size == 4 && listOf(1, 3).all { fields[it].matches(Regex("[0-9a-f]{64}")) }) {
                "Expected exact original and target ordered SDK manifests"
            }
            fun operands(isOld: Boolean): List<Path> {
                val at = if (isOld) 0 else 2
                val descriptor = Path.of(fields[at])
                require(descriptor.isAbsolute) { "Expected physical absolute compiler manifest" }
                val cp = CommittedBlockRoundTripClasspath.admit(descriptor, fields[at + 1], isOld)
                val body = if (isOld) "RenderGameOverlayEvent" else "RenderGuiEvent"
                val owner = "net/minecraftforge/client/event/" + body
                val hud = setOf(owner + ".class", owner + "$" + "Post.class",
                    "net/minecraftforge/common/MinecraftForge.class") +
                    (if (isOld) setOf(owner + "$" + "ElementType.class") else emptySet())
                val bus = "net/minecraftforge/eventbus/api/IEventBus.class"
                val busSha = if (isOld) "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9"
                    else "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897"
                var exactBus = 0
                for ((index,path) in cp.withIndex()) JarFile(path.toFile(), false).use { jar ->
                    val seen = mutableSetOf<String>()
                    for (entry in jar.entries().asSequence()) {
                        val name = entry.name
                        if (name in hud || name == bus) require(seen.add(name)) { "Duplicate HUD event role" }
                        require((hud + bus).none { name.endsWith("/" + it) }) { "Versioned or shaded HUD role" }
                    }
                    require((seen - bus) == (if (index == 0) hud else emptySet())) { "Missing or foreign HUD SDK role" }
                    if (bus in seen) {
                        require(TypedDictionaryProof.sha(path) == busSha) { "Unexpected native EventBus API" }
                        ++exactBus
                    }
                }
                require(exactBus == 1) { "Missing unique exact native EventBus API" }
                return cp
            }
            val old = operands(true)
            val target = operands(false)
            val graph = HistoricJavaAttribution.freezeAnchored(root)
            val (claims, refusal) = HistoricJavaAttribution.compile(root, old, graph, true, "Closed original HUD source did not attribute") { units ->
                val sites = mutableListOf<Site>()
                val holds = mutableListOf<RuleRefusal>()
                val allTrees = units.map { it.tree() }
                for (unit in units) {
                    val text = unit.tree().sourceFile.getCharContent(false).toString()
                    object : TreePathScanner<Void, Void>() {
                        override fun visitMethod(node: MethodTree, p: Void?): Void? {
                            val member = unit.trees().getElement(currentPath)
                            if (member is ExecutableElement && member.parameters.any {
                                    val t = unit.types().asElement(it.asType())
                                    t is TypeElement && t.qualifiedName.contentEquals(
                                        "net.minecraftforge.client.event.RenderGameOverlayEvent.Post") &&
                                        unit.trees().getPath(t) == null
                                }) {
                                val plan = TypedHudPostCallback.plan(unit.trees(), unit.elements(), unit.types(),
                                    member, text, allTrees)
                                val o = member.enclosingElement as? TypeElement
                                if (plan.isEmpty() || o == null || o.qualifiedName.isEmpty()) {
                                    val begin = unit.trees().sourcePositions.getStartPosition(unit.tree(), node)
                                    holds.add(RuleRefusal(rule, root.resolve(unit.relativePath()),
                                        if (begin < 0) 1 else unit.tree().lineMap.getLineNumber(begin).toInt(),
                                        "HUD Post callback lacks a sole native subscription and initial exact-class/ALL guards"))
                                } else sites.add(Site(unit.relativePath(), TypedDictionaryProof.textSha(text),
                                    o.qualifiedName.toString(), member.simpleName.toString(), plan))
                            }
                            return super.visitMethod(node, p)
                        }
                    }.scan(unit.tree(), null)
                }
                sites.toList() to holds.toList()
            }
            if (refusal.isNotEmpty()) return PassResult(name, emptyList(), refusals = refusal)
            if (claims.isEmpty()) return PassResult(name, emptyList())
            require(claims.map { it.path }.toSet().size == claims.size) { "Multiple HUD post callbacks in one Java file are outside this layout" }
            val images = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes = claims.sortedBy { it.path }.map { site ->
                val path = root.resolve(site.path).normalize()
                require(path.startsWith(root) && root.relativize(path).toString() == site.path) { "Noncanonical source claim" }
                val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(4_000_001) }
                val before = String(bytes, UTF_8)
                require(bytes.size <= 4_000_000 && bytes.contentEquals(before.toByteArray(UTF_8)) &&
                    TypedDictionaryProof.textSha(before) == site.sha) { "Changed original HUD source" }
                var after = before
                var right = before.length
                for (span in site.spans.sortedByDescending { it.start() }) {
                    require(span.start() >= 0 && span.end() in (span.start() + 1)..right &&
                        before.substring(span.start(),span.end()) == span.oldText()) { "Changed or overlapping HUD source span" }
                    right = span.start()
                    after = after.replaceRange(span.start(),span.end(),span.newText())
                }
                images[site.path] = HistoricJavaAttribution.Postimage(site.sha, after)
                Change(path, before.take(right).count { it == '\n' } + 1,
                    "Preserve closed ALL-only post frame and observed native pose/tick", before, after, Confidence.HIGH, rule)
            }
            val byPath = claims.associateBy { it.path }
            HistoricJavaAttribution.compilePostimage(root, target, graph, images, "Complete target HUD source did not attribute") { units ->
                val reached = mutableSetOf<String>()
                val allTrees = units.map { it.tree() }
                for (u in units) byPath[u.relativePath()]?.let { claim ->
                    val declaredOwner = u.elements().getTypeElement(claim.handlerOwner)
                    val verified = declaredOwner?.enclosedElements.orEmpty().filterIsInstance<ExecutableElement>().count {
                        it.simpleName.contentEquals(claim.methodName) &&
                            TypedHudPostCallback.verifyTarget(u.trees(),u.types(),it,allTrees,claim.spans.size-3)
                    }
                    require(verified == 1 && reached.add(claim.path)) { "Target HUD callback bindings changed" }
                }
                require(reached == byPath.keys) { "Missing emitted HUD unit in full target attribution" }
            }
            require(operands(true) == old && operands(false) == target && HistoricJavaAttribution.freezeAnchored(root) == graph) {
                "HUD inputs changed before atomic commit"
            }
            if (!write) return PassResult(name, changes, acceptedMatches = changes.map { rule })
            val result = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val installed = changes.filter { root.relativize(it.file) in result.installed() }
            return PassResult(name, installed, errors = result.failures(), acceptedMatches = installed.map { rule })
        } catch (ex: Exception) {
            return PassResult(name, emptyList(), errors = listOf(ex.message ?: "Closed HUD transfer not proved"))
        }
    }
}
