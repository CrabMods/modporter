package com.modporter.rules.forge1182to1192

import com.sun.source.tree.MethodTree
import com.sun.source.tree.MethodInvocationTree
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

/** Optional closed source scope. No default replacement and no menu type guess. */
internal class ForgeJeiRecipeSetup(private val evidence: String) : ProjectScopedPass {
    override val name = "Forge closed JEI stock recipe setup bridge"
    override val order = 0
    private val rule = "forge-typed-jei-closed-recipe-setup"
    override val registeredRuleIds = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Site(val path: String, val sha: String, val plan: TypedJeiClosedRecipeSetup.Claim)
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
                val apiRole = "mezz/jei/api/recipe/category/IRecipeCategory.class"
                val requiredSha = if (isOld) "d3242c25c4536ed545e03492b5c924cc552f64bbecf33c8d3fe6e793cee83acf"
                    else "4ca677c4d7b8234da2071b3e93424a2e1eedd06906c20f55ff22a078cfd6e3b2"
                var count = 0
                for (path in cp) JarFile(path.toFile(), false).use { jar ->
                    val observed = jar.entries().asSequence().filter { it.name == apiRole ||
                        it.name.endsWith("/" + apiRole) }.count()
                    if (observed != 0) {
                        require(observed == 1 && jar.getEntry(apiRole) != null && TypedDictionaryProof.sha(path) == requiredSha) {
                            "Wrong target or historic JEI declaration authority"
                        }
                        ++count
                    }
                }
                require(count == 1) { "Missing exact ordered JEI API input" }
                return cp
            }
            val old = operands(true)
            val target = operands(false)
            val graph = HistoricJavaAttribution.freezeAnchored(root)
            val (claims, refusal) = HistoricJavaAttribution.compile(root, old, graph, true, "Closed original JEI source did not attribute") { units ->
                val sites = mutableListOf<Site>()
                val holds = mutableListOf<RuleRefusal>()
                for (unit in units) {
                    val text = unit.tree().sourceFile.getCharContent(false).toString()
                    val proven = mutableSetOf<Int>()
                    val uses = sortedMapOf<Int, Int>()
                    object : TreePathScanner<Void, Void>() {
                        override fun visitMethod(node: MethodTree, p: Void?): Void? {
                            val member = unit.trees().getElement(currentPath)
                            if (member is ExecutableElement)
                                TypedJeiClosedRecipeSetup.inspect(unit.trees(), unit.elements(), unit.types(), member, text)
                                    .ifPresent { plan ->
                                        require(proven.add(plan.from())) { "Duplicate closed JEI callsite" }
                                        sites.add(Site(unit.relativePath(), TypedDictionaryProof.textSha(text), plan))
                                    }
                            return super.visitMethod(node, p)
                        }

                        override fun visitMethodInvocation(node: MethodInvocationTree, p: Void?): Void? {
                            if (TypedJeiClosedRecipeSetup.isStockDefaultCall(unit.trees(), unit.types(), currentPath)) {
                                val start = unit.trees().sourcePositions.getStartPosition(unit.tree(), node)
                                val line = if (start < 0) 1 else unit.tree().lineMap.getLineNumber(start).toInt()
                                uses[start.toInt()] = line
                            }
                            return super.visitMethodInvocation(node, p)
                        }
                    }.scan(unit.tree(), null)
                    require(uses.keys.containsAll(proven)) { "Uncorroborated claimed stock default call" }
                    for ((offset,line) in uses) if (offset !in proven) holds.add(RuleRefusal(rule,
                        root.resolve(unit.relativePath()), line, "Stock JEI super call has unproved virtual or null-handling semantics"))
                }
                sites.toList() to holds.toList()
            }
            if (refusal.isNotEmpty()) return PassResult(name, emptyList(), refusals = refusal)
            if (claims.isEmpty()) return PassResult(name, emptyList())
            require(claims.map { it.path }.toSet().size == claims.size) { "Multiple stock recipe setup callsites in one Java file are outside this layout" }
            val images = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes = claims.sortedBy { it.path }.map { site ->
                val path = root.resolve(site.path).normalize()
                require(path.startsWith(root) && root.relativize(path).toString() == site.path) { "Noncanonical source claim" }
                val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(4_000_001) }
                val before = String(bytes, UTF_8)
                require(bytes.size <= 4_000_000 && bytes.contentEquals(before.toByteArray(UTF_8)) &&
                    TypedDictionaryProof.textSha(before) == site.sha) { "Changed original JEI source" }
                val off = site.plan.from()
                val end = site.plan.end()
                require(off in before.indices && end in (off+1)..before.length &&
                    before.substring(off, end) == site.plan.before()) { "Changed original stock super call" }
                val after = before.replaceRange(off, end, site.plan.replacement())
                images[site.path] = HistoricJavaAttribution.Postimage(site.sha, after)
                Change(path, before.take(off).count { it == '\n' } + 1,
                    "Preserve the stock default's focus read with no user-overridable List dispatch", before, after, Confidence.HIGH, rule)
            }
            val byPath = claims.associateBy { it.path }
            HistoricJavaAttribution.compilePostimage(root, target, graph, images, "Complete target JEI source did not attribute") { units ->
                val reached = mutableSetOf<String>()
                for (u in units) byPath[u.relativePath()]?.let { claim ->
                    var verified = 0
                    val exactText = u.tree().sourceFile.getCharContent(false).toString()
                    object : TreePathScanner<Void, Void>() {
                        override fun visitMethod(node: MethodTree, p: Void?): Void? {
                            val candidate = u.trees().getElement(currentPath)
                            if (candidate is ExecutableElement && TypedJeiClosedRecipeSetup.verifyTarget(
                                u.trees(), u.elements(), u.types(), candidate, claim.plan, exactText)) ++verified
                            return super.visitMethod(node, p)
                        }
                    }.scan(u.tree(), null)
                    require(verified == 1 && reached.add(claim.path)) { "Target focus getter did not bind exactly once" }
                }
                require(reached == byPath.keys) { "Missing emitted JEI unit in full target attribution" }
            }
            require(operands(true) == old && operands(false) == target && HistoricJavaAttribution.freezeAnchored(root) == graph) {
                "Recipe transfer inputs changed before atomic commit"
            }
            if (!write) return PassResult(name, changes, acceptedMatches = changes.map { rule })
            val result = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val installed = changes.filter { root.relativize(it.file) in result.installed() }
            return PassResult(name, installed, errors = result.failures(), acceptedMatches = installed.map { rule })
        } catch (ex: Exception) {
            return PassResult(name, emptyList(), errors = listOf(ex.message ?: "Closed JEI transfer not proved"))
        }
    }
}
