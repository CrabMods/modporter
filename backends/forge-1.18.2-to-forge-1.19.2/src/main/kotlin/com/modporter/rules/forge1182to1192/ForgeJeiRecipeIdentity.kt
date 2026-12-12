package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Verify recipe identity and opt-in ingredient aliases in one immutable original graph. */
internal class ForgeJeiRecipeIdentity(
    private val evidence: String,
    private val includeTokens: Boolean = false,
    private val conflict: Boolean = false,
    private val includeRecipes: Boolean = false
) : ProjectScopedPass {
    override val name = if (includeRecipes) "Forge closed JEI plugin recipe registration"
        else if (includeTokens) "Forge closed JEI category and ingredient contracts"
        else "Forge closed JEI category identity bridge"
    override val order = if (includeTokens) -2 else 0
    private val rule = "forge-typed-jei-closed-recipe-identity"
    private val tokenRule = "forge-typed-jei-ingredient-base-token"
    private val recipeRule = "forge-typed-jei-closed-recipe-registration"
    private val keyRule = "forge-typed-static-resource-key-factory"
    override val registeredRuleIds = buildSet {
        add(rule)
        if (includeTokens) add(tokenRule)
        if (includeRecipes) { add(recipeRule); add(keyRule) }
    }
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun operands(): Pair<List<Path>, List<Path>> {
        val f = evidence.split('\t')
        require(f.size == 4 && listOf(0, 2).all { f[it].matches(Regex("[a-f0-9]{64}")) }) {
            "Expected the two ordered original and target JEI compiler manifests"
        }
        fun side(index: Int): List<Path> = if (includeTokens)
            HistoricRegistryAndTickClasspath.admitJeiIngredients(Path.of(f[index+1]), f[index], index == 0)
            else HistoricRegistryAndTickClasspath.admitJeiRecipeIdentity(Path.of(f[index+1]), f[index], index == 0)
        return side(0) to side(2)
    }

    private data class Site(val start: Int, val end: Int, val text: String, val kind: TypedJeiIngredientAlias.Kind?)
    private data class Plans(
        val identity: TypedJeiRecipeIdentity.Plan,
        val aliases: TypedJeiIngredientAlias.Plan?,
        val recipes: TypedJeiRecipeRegistration.Plan?,
        val keys: TypedStaticResourceKey.Plan?
    )
    private fun inspect(units: List<HistoricJavaAttribution.Unit>, target: Boolean): Plans {
        val registered = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<com.sun.source.tree.Tree, Boolean>()
        )
        val keys = if (includeRecipes) TypedStaticResourceKey.inspect(units, registered) else null
        val identity = TypedJeiRecipeIdentity.inspect(units, target, registered)
        val bridges = identity.claims().map { it.identity().owner() }.toSet()
        val recipes = if (includeRecipes && identity.refusals().isEmpty())
            TypedJeiRecipeRegistration.inspect(units, target, identity.claims(), registered) else null
        val aliases = if (includeTokens) TypedJeiIngredientAlias.inspect(units, target, bridges, registered) else null
        return Plans(identity, aliases, recipes, keys)
    }

    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (Files.notExists(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        var failureRule = if (includeRecipes) recipeRule else if (includeTokens) tokenRule else rule
        return try {
            require(!includeRecipes || includeTokens) { "The complete registration profile requires the split API roles" }
            require(!conflict) { "Select a single JEI compiler profile before any edits" }
            val graph = freezeOriginalJavaGraph(root)
            val cp = operands()
            val original = HistoricJavaAttribution.compile(root, cp.first, graph, true,
                "Original JEI graph does not bind against the verified API") { inspect(it, false) }
            val holds = original.identity.refusals().map {
                RuleRefusal(rule, root.resolve(it.path()), it.line(), it.reason())
            } + original.aliases?.holds().orEmpty().map {
                RuleRefusal(tokenRule, root.resolve(it.file()), it.line(), it.reason())
            }
            if (holds.isNotEmpty()) return PassResult(name, emptyList(), refusals = holds)
            val categories = original.identity.claims().associateBy { it.identity().path() }
            val aliases = original.aliases?.edits().orEmpty().groupBy { it.file() }
            val keys = original.keys?.edits().orEmpty().groupBy { it.binding().path() }
            val registrations = original.recipes?.sites().orEmpty().groupBy { it.binding().path() }
            if (includeRecipes) require(registrations.isNotEmpty()) { "Unproved JEI recipe callback cohort" }
            if (categories.isEmpty() && aliases.isEmpty() && registrations.isEmpty()) return PassResult(name, emptyList())
            if (aliases.isEmpty() && registrations.isEmpty()) failureRule = rule
            require(categories.size == original.identity.claims().size)
            val expected = mutableSetOf<TypedJeiIngredientAlias.Position>()
            val post = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
            val changes = (categories.keys + aliases.keys + registrations.keys + keys.keys).sorted().map { path ->
                val file = root.resolve(path).normalize()
                require(file.startsWith(root) && root.relativize(file).toString() == path)
                val category = categories[path]
                val fields = aliases[path].orEmpty()
                val calls = registrations[path].orEmpty()
                val ids = keys[path].orEmpty()
                val sha = category?.sha() ?: fields.firstOrNull()?.sha() ?: calls.firstOrNull()?.sha() ?: ids.first().sha()
                val before = category?.before() ?: fields.firstOrNull()?.original() ?:
                    calls.firstOrNull()?.original() ?: ids.first().original()
                require(ids.all { it.sha() == sha && it.original() == before })
                require(calls.all { it.sha() == sha && it.original() == before })
                require(fields.all { it.sha() == sha && it.original() == before })
                val all = category?.spans().orEmpty().map {
                    Site(it.a(), it.b(), it.text(), null)
                } + fields.map {
                    Site(it.from(), it.to(), it.replacement(), it.kind())
                } + ids.map {
                    Site(it.start(), it.end(), it.replacement(), null)
                } + calls.map {
                    Site(it.start(), it.end(), it.replacement(), null)
                }
                val after = buildString {
                    var cursor = 0
                    for (site in all.sortedBy { it.start }) {
                        require(site.start >= cursor && site.end in site.start..before.length) {
                            "Overlapping JEI identity and ingredient edits"
                        }
                        append(before, cursor, site.start)
                        append(site.text)
                        if (site.kind != null) {
                            // Each generated cast ends with exactly one outer closing parenthesis.
                            require(expected.add(TypedJeiIngredientAlias.Position(path, length - 1, site.kind)))
                        }
                        cursor = site.end
                    }
                    append(before, cursor, before.length)
                }
                if (fields.isEmpty() && calls.isEmpty() && ids.isEmpty()) require(after == category?.after()) {
                    "A pure JEI identity edit differs from its attributed plan"
                }
                post[path] = HistoricJavaAttribution.Postimage(sha, after)
                val description = when {
                    calls.isNotEmpty() -> "Register exact JEI category payloads after evaluating the immutable recipe list once"
                    ids.isNotEmpty() -> "Keep static resource keys on the stock namespace and path construction"
                    category == null -> "Preserve JEI ingredient identity, type inference and overload selection"
                    fields.isEmpty() -> "Preserve both public getters, evaluation order and fresh JEI recipe identity"
                    else -> "Preserve JEI recipe identity and ingredient base types in the same category"
                }
                val id = when {
                    calls.isNotEmpty() -> recipeRule
                    category != null -> rule
                    fields.isNotEmpty() -> tokenRule
                    else -> keyRule
                }
                val line = calls.firstOrNull()?.line() ?: category?.line() ?: fields.firstOrNull()?.line() ?: ids.first().line()
                Change(file, line, description, before, after, Confidence.HIGH, id)
            }
            val target = HistoricJavaAttribution.compilePostimage(root, cp.second, graph, post,
                "Target graph still needs a separate JEI, layout or caller migration") { inspect(it, true) }
            require(target.identity.refusals().isEmpty() &&
                original.identity.claims().map { it.identity() } == target.identity.claims().map { it.identity() } &&
                target.identity.claims().all { post.getValue(it.identity().path()).source() == it.before() }) {
                "Target identity method no longer binds to the retained getters and callback graph"
            }
            if (includeRecipes) {
                val resolved = requireNotNull(target.keys)
                require(resolved.edits().isEmpty() && resolved.bindings() == requireNotNull(original.keys).bindings()) {
                    "A static recipe key did not bind to the same external two-string resource factory"
                }
                val prior = requireNotNull(original.recipes).sites().map { it.binding() }
                val checked = requireNotNull(target.recipes).sites()
                require(checked.map { it.binding() } == prior &&
                    checked.all { post.getValue(it.binding().path()).source() == it.original() }) {
                    "The JEI category, key, dimensions, supplier or recipe order changed"
                }
            }
            if (includeTokens) {
                val checked = requireNotNull(target.aliases)
                require(checked.holds().isEmpty() && checked.verified().containsAll(expected) &&
                    expected.size == aliases.values.sumOf { it.size } &&
                    checked.bindings() == requireNotNull(original.aliases).bindings()) {
                    "Target ingredient identity, variable type or executable binding changed"
                }
            }
            require(operands() == cp && freezeOriginalJavaGraph(root) == graph) { "Source graph or JEI compiler evidence changed" }
            fun matches(installed: List<Change>) = installed.flatMap {
                val key = root.relativize(it.file).toString()
                List(keys[key].orEmpty().size) { keyRule } +
                    List(registrations[key].orEmpty().size) { recipeRule } +
                    List(aliases[key].orEmpty().size) { tokenRule } +
                    if (key in categories) listOf(rule) else emptyList()
            }
            if (!write) return PassResult(name, changes, acceptedMatches = matches(changes))
            val result = AtomicOldSourceWrites.commit(root, changes.map {
                AtomicOldSourceWrites.Pending(root.relativize(it.file), it.before, it.after)
            }, graph, true)
            val installed = changes.filter { root.relativize(it.file) in result.installed() }
            PassResult(name, installed, errors = result.failures(), acceptedMatches = matches(installed))
        } catch (ex: Exception) {
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(failureRule, root, 1,
                ex.message?.takeIf { it.isNotBlank() } ?: "JEI contracts are not independently provable")))
        }
    }
}

