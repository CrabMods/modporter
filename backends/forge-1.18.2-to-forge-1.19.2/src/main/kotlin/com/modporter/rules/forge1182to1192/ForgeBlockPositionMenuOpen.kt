package com.modporter.rules.forge1182to1192

import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.MemberReferenceTree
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

/** Optional closed source scope. No default replacement and no menu type guess. */
internal class ForgeBlockPositionMenuOpen(private val evidence: String) : ProjectScopedPass {
    override val name = "Forge stock BlockPos menu open"
    override val order = 0
    private val rule = "forge-typed-stock-blockpos-menu-open"
    override val registeredRuleIds = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Site(val path: String, val sha: String, val plan: TypedBlockPositionMenuOpen.Site)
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
                val roles = setOf("net/minecraftforge/network/NetworkHooks.class",
                    "net/minecraft/world/SimpleMenuProvider.class", "net/minecraft/world/inventory/ChestMenu.class",
                    "net/minecraft/world/inventory/MenuConstructor.class", "net/minecraft/world/MenuProvider.class",
                    "net/minecraft/network/FriendlyByteBuf.class", "net/minecraft/core/BlockPos.class",
                    "net/minecraft/server/level/ServerPlayer.class")
                for ((index,path) in cp.withIndex()) JarFile(path.toFile(),false).use { jar ->
                    val set = mutableSetOf<String>()
                    for (e in jar.entries().asSequence()) {
                        require(roles.none { e.name.endsWith("/" + it) }) { "Shaded or versioned menu authority" }
                        if (e.name in roles) require(set.add(e.name)) { "Duplicate menu authority" }
                    }
                    require(set == (if (index == 0) roles else emptySet())) { "Missing or foreign stock menu SDK role" }
                }
                return cp
            }
            val old = operands(true)
            val target = operands(false)
            val graph = HistoricJavaAttribution.freezeAnchored(root)
            val (claims, refusal) = HistoricJavaAttribution.compile(root, old, graph, true, "Closed original menu open source did not attribute") { units ->
                val sites = mutableListOf<Site>()
                val holds = mutableListOf<RuleRefusal>()
                for (unit in units) {
                    val text = unit.tree().sourceFile.getCharContent(false).toString()
                    object : TreePathScanner<Void, Void>() {
                        override fun visitMemberReference(node: MemberReferenceTree, p: Void?): Void? {
                            if (TypedBlockPositionMenuOpen.isNativeOld(unit.trees(),currentPath)) {
                                val start=unit.trees().sourcePositions.getStartPosition(unit.tree(),node)
                                val line=if (start<0) 1 else unit.tree().lineMap.getLineNumber(start).toInt()
                                holds.add(RuleRefusal(rule,root.resolve(unit.relativePath()),line,"Legacy native menu method reference requires real caller custody"))
                            }
                            return super.visitMemberReference(node,p)
                        }
                        override fun visitMethodInvocation(node: MethodInvocationTree, p: Void?): Void? {
                            if (TypedBlockPositionMenuOpen.isNativeOld(unit.trees(),currentPath)) {
                                val found = TypedBlockPositionMenuOpen.inspect(unit.trees(),unit.types(),currentPath,text,false)
                                if (found.isPresent) sites.add(Site(unit.relativePath(),TypedDictionaryProof.textSha(text),found.get()))
                                else {
                                    val start = unit.trees().sourcePositions.getStartPosition(unit.tree(),node)
                                    val line = if (start < 0) 1 else unit.tree().lineMap.getLineNumber(start).toInt()
                                    holds.add(RuleRefusal(rule,root.resolve(unit.relativePath()),line,
                                        "Unproved external, nonstock or eager menu factory"))
                                }
                            }
                            return super.visitMethodInvocation(node,p)
                        }
                    }.scan(unit.tree(),null)
                }
                sites.toList() to holds.toList()
            }
            if (refusal.isNotEmpty()) return PassResult(name, emptyList(), refusals = refusal)
            if (claims.isEmpty()) return PassResult(name, emptyList())
            require(claims.map { it.path }.toSet().size == claims.size) { "Multiple verified menu open callsites in one Java file are outside this layout" }
            val images = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes = claims.sortedBy { it.path }.map { site ->
                val path = root.resolve(site.path).normalize()
                require(path.startsWith(root) && root.relativize(path).toString() == site.path) { "Noncanonical source claim" }
                val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(4_000_001) }
                val before = String(bytes, UTF_8)
                require(bytes.size <= 4_000_000 && bytes.contentEquals(before.toByteArray(UTF_8)) &&
                    TypedDictionaryProof.textSha(before) == site.sha) { "Changed original menu open source" }
                val off = site.plan.start()
                val end = site.plan.end()
                require(off in before.indices && end in (off+1)..before.length &&
                    before.substring(off, end) == site.plan.before()) { "Changed original stock super call" }
                val after = before.replaceRange(off, end, site.plan.after())
                images[site.path] = HistoricJavaAttribution.Postimage(site.sha, after)
                Change(path, before.take(off).count { it == '\n' } + 1,
                    "Rename the proven stock BlockPos menu-opening call without changing its lazy factory", before, after, Confidence.HIGH, rule)
            }
            val byPath = claims.associateBy { it.path }
            HistoricJavaAttribution.compilePostimage(root, target, graph, images, "Complete target menu open source did not attribute") { units ->
                val reached = mutableSetOf<String>()
                for (u in units) byPath[u.relativePath()]?.let { claim ->
                    var verified = 0
                    val exactText = u.tree().sourceFile.getCharContent(false).toString()
                    object : TreePathScanner<Void, Void>() {
                        override fun visitMethodInvocation(node: MethodInvocationTree, p: Void?): Void? {
                            if (TypedBlockPositionMenuOpen.inspect(u.trees(),u.types(),currentPath,exactText,true)
                                .filter { it.start() == claim.plan.start() }.isPresent) ++verified
                            return super.visitMethodInvocation(node,p)
                        }
                    }.scan(u.tree(),null)
                    require(verified == 1 && reached.add(claim.path)) { "Target static BlockPos overload and lazy factory did not bind exactly once" }
                }
                require(reached == byPath.keys) { "Missing emitted menu open unit in full target attribution" }
            }
            require(operands(true) == old && operands(false) == target && HistoricJavaAttribution.freezeAnchored(root) == graph) {
                "Menu open inputs changed before atomic commit"
            }
            if (!write) return PassResult(name, changes, acceptedMatches = changes.map { rule })
            val result = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val installed = changes.filter { root.relativize(it.file) in result.installed() }
            return PassResult(name, installed, errors = result.failures(), acceptedMatches = installed.map { rule })
        } catch (ex: Exception) {
            return PassResult(name, emptyList(), errors = listOf(ex.message ?: "Closed BlockPos menu open not proved"))
        }
    }
}
