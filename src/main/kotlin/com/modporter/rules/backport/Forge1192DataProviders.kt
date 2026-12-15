package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path
import kotlin.io.path.writeText

/** Restore the native data-generator owner for a closed set of local providers. */
internal object Forge1192DataProviders : PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 native data providers"
    override val order = 33
    private const val ID = "forge1192-datagen-provider"
    override val registeredRuleIds = setOf(ID)
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val recipes = "net.minecraft.data.recipes.RecipeProvider"
    private const val models = "net.minecraftforge.client.model.generators.ItemModelProvider"
    private const val category = "net.minecraft.data.recipes.RecipeCategory"
    private const val builder = "net.minecraft.data.recipes.ShapedRecipeBuilder"

    // Other writers may legitimately keep a lookup future for a later consumer.
    // Removing the final PackOutput import is not proof that the Forge 1.20.1
    // event getter disappeared. Inspect the final Java, not prior change counts.
    private const val gather = "net.minecraftforge.data.event.GatherDataEvent"
    private val lookupOwners = setOf(gather,
        "net.minecraft.core.HolderLookup", "java.util.concurrent.CompletableFuture")

    private fun plainName(value: Expression?): String? {
        var node = value ?: return null
        while (node.isEnclosedExpr) node = node.asEnclosedExpr().inner
        return (node as? NameExpr)?.nameAsString
    }

    // Only direct event copies in preceding statements of enclosing
    // blocks are visible. A later declaration could hide a field, and
    // another branch can legitimately use a project getter of its own.
    private fun copiesEvent(path: List<Pair<BlockStmt, Node>>, event: String, receiver: String): Boolean {
        val names = mutableSetOf(event)
        for ((block, use) in path.asReversed()) {
            for (statement in block.statements) {
                if (statement === use) break
                val expr = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
                val local = expr.variables.singleOrNull() ?: continue
                if (!local.type.isVarType && local.typeAsString != "GatherDataEvent") continue
                val source = plainName(local.initializer.orElse(null)) ?: continue
                if (source in names) names.add(local.nameAsString)
            }
        }
        return receiver in names
    }

    private fun retainedLookup(root: Path, parser: JavaParser, source: String): String? {
        if ("getLookupProvider" !in source || "GatherDataEvent" !in source) return null
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return null
        val unit = parsed.result.orElse(null) ?: return null
        fun imports(owner: String) =
            unit.imports.singleOrNull { it.name.identifier == owner.substringAfterLast('.') }?.nameAsString == owner
        if (unit.imports.any { it.isStatic || it.isAsterisk } || !imports(gather)) return null
        val typedFuture = lookupOwners.all(::imports)
        val type = unit.types.singleOrNull()?.takeIf { it.isClassOrInterfaceDeclaration }?.asClassOrInterfaceDeclaration()
            ?: return null
        if (type.isInterface || type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 || unit.findAll(TypeParameter::class.java).isNotEmpty()) return null
        var residual: String? = null
        for (method in type.methods) {
            if (!method.isStatic) continue
            val event = method.parameters.singleOrNull()?.takeIf { !it.isVarArgs && it.type.asString() == "GatherDataEvent" }
                ?: continue
            val body = method.body.orElse(null) ?: continue
            // A lambda captures the same parameter or local. A method or field in an
            // anonymous body may bind an unrelated member with that spelling.
            // Constructor arguments still belong to the enclosing method.
            fun eventReceiver(expression: Expression, scope: Expression): Boolean {
                val path = mutableListOf<Pair<BlockStmt, Node>>()
                var child: Node = expression
                while (child !== body) {
                    val parent = child.parentNode.orElse(null) ?: return false
                    if (parent is MethodDeclaration || parent is TypeDeclaration<*> ||
                        (parent is ObjectCreationExpr && parent.anonymousClassBody.orElse(null)?.any { it === child } == true))
                        return false
                    if (parent is BlockStmt) path.add(parent to child)
                    child = parent
                }
                // JavaParser may represent a bare reference receiver as
                // a TypeExpr. For expressions, only a proven explicit API is
                // enough; a project helper could return an unrelated value.
                val name = if (expression is MethodReferenceExpr && scope is TypeExpr)
                    (scope.type as? ClassOrInterfaceType)?.takeIf {
                        !it.scope.isPresent && !it.typeArguments.isPresent && it.annotations.isEmpty()
                    }?.nameAsString else plainName(scope)
                if (name != null) return name == event.nameAsString || copiesEvent(path, event.nameAsString, name)
                return Forge1192DatagenOutputBinding.explicitEventReceiver(root, method, scope)
            }
            for (use in body.findAll(Expression::class.java)) {
                val scope = when (use) {
                    is MethodCallExpr -> {
                        if (use.nameAsString != "getLookupProvider" || use.arguments.isNotEmpty() ||
                            use.typeArguments.isPresent) continue
                        use.scope.orElse(null) ?: continue
                    }
                    is MethodReferenceExpr -> {
                        if (use.identifier != "getLookupProvider" || use.typeArguments.isPresent) continue
                        use.scope
                    }
                    else -> continue
                }
                if (!eventReceiver(use, scope)) continue
                val local = use.parentNode.orElse(null) as? VariableDeclarator
                val expr = local?.parentNode?.orElse(null) as? VariableDeclarationExpr
                val statement = expr?.parentNode?.orElse(null) as? ExpressionStmt
                if (local != null && local.initializer.orElse(null) === use && expr?.variables?.singleOrNull() === local &&
                    statement?.parentNode?.orElse(null) === body) {
                    if (use is MethodReferenceExpr) return "retained lookup method reference"
                    if (local.type.isVarType ||
                        (typedFuture && local.type.asString() == "CompletableFuture<HolderLookup.Provider>"))
                        return "retained lookup future"
                }
                // Keep the prior direct-local reason if one is also present.
                // A symbol used in a deferred expression need never run.
                if (residual == null) residual = if (use is MethodReferenceExpr)
                    "retained lookup method reference" else "retained lookup invocation"
            }
        }
        return residual
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>) =
        run(projectDir, false, precedingResults)

    private fun run(projectDir: Path, write: Boolean, prior: List<PassResult> = emptyList()): PassResult {
        val java = projectDir.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val pending = linkedMapOf<Path,String>()
        val providers = linkedSetOf<Pair<String, String>>()
        val launchers = linkedSetOf<Pair<String, String>>()
        fun reject(path: Path, why: String) =
            PassResult(name, emptyList(), errors = listOf("Unproved native datagen source ($why): $path"))
        fun noPackOutput(sources: Map<Path, String>): PassResult {
            val retained = sources.entries.firstNotNullOfOrNull { (path, source) ->
                retainedLookup(projectDir, parser, source)?.let { path to it }
            }
            if (retained != null && Forge1192DatagenOutputBinding.defaultLauncher(projectDir) &&
                Forge1192NativeOwnerCensus.conflict(projectDir, lookupOwners, closedJavaTree = true) == null)
                return reject(retained.first, "GatherDataEvent.getLookupProvider() is unavailable on Forge 1.19.2; ${retained.second}")
            return PassResult(name, emptyList())
        }
        val raw = Forge1192DatagenSourcePass.readSources(projectDir)
        if (raw.values.none { "import $pack;" in it }) return noPackOutput(raw)
        if (!write && Forge1192CategorizedDatagen.consumedPair(projectDir, raw, prior))
            return PassResult(name, emptyList())
        val sources = Forge1192DatagenSourcePass.project(projectDir, raw, prior)
            ?: return reject(java, "stale or overlapping native datagen plans")
        if (sources.values.none { "import $pack;" in it }) return noPackOutput(sources)
        // Special recipes have no source RecipeCategory argument. The native result
        // still writes the MISC property; never route other builders through this edge.
        if (raw == sources) {
            val special = Forge1192SpecialRecipeData.plan(java, sources)
            if (special != null) {
                if (!Forge1192SpecialRecipeData.closedRoot(projectDir) ||
                    Forge1192DatagenSourcePass.readSources(projectDir) != raw)
                    return reject(java, "changed or linked special recipe graph")
                val edits = special.map { (path, text) ->
                    val before = raw.getValue(path)
                    val reason = if ("SpecialRecipeBuilder" in before)
                        "Keep the native special serializer and its source recipe-book category"
                    else "Preserve the native server gate, constructor timing and recipe root"
                    Change(path, 1, reason, before, text, Confidence.HIGH, ID)
                }
                if (write) special.forEach { (path, text) -> path.writeText(text) }
                return PassResult(name, edits)
            }
        }
        // Classify the actual provider before a launcher which sorts earlier by filename.
        for ((file, before) in sources.entries.sortedBy { "import $recipes;" !in it.value }) {
            if (!before.contains("import $pack;")) continue
            val parsed = parser.parse(before)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return reject(file, "Java parse")
            val unit = parsed.result.get()
            val packageName = unit.packageDeclaration.orElse(null)?.nameAsString ?: return reject(file, "source package")
            fun imports(owner: String) = unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == owner }
            if (imports(pack) != 1) return reject(file, "PackOutput owner")
            val type = unit.types.singleOrNull()?.takeIf { it.isClassOrInterfaceDeclaration }?.asClassOrInterfaceDeclaration()
                ?: return reject(file, "one local class")
            val providerOwner = listOf(recipes, models).filter {
                imports(it) == 1 && type.extendedTypes.singleOrNull()?.nameAsString == it.substringAfterLast('.')
            }.singleOrNull()
            var after = before
            fun one(a: String, b: String): Boolean {
                if (after.indexOf(a) < 0 || after.indexOf(a) != after.lastIndexOf(a)) return false
                after = after.replace(a,b)
                return true
            }
            if (providerOwner != null) {
                if (imports(generator) != 0) return reject(file, "unambiguous DataGenerator owner")
                val ctor = type.constructors.singleOrNull() ?: return reject(file,"one constructor")
                val arg = ctor.parameters.firstOrNull()?.takeIf { it.type.asString() == "PackOutput" }?.nameAsString
                    ?: return reject(file, "PackOutput constructor argument")
                val sr = ctor.body.statements.singleOrNull()?.takeIf { it.isExplicitConstructorInvocationStmt }
                    ?.asExplicitConstructorInvocationStmt() ?: return reject(file,"single native super call")
                if (sr.isThis || sr.arguments.firstOrNull()?.toString() != arg ||
                    type.findAll(NameExpr::class.java).count { it.nameAsString == arg } != 1)
                    return reject(file,"PackOutput solely forwarded")
                if (!one("import $pack;","import $generator;") || !one("PackOutput $arg","DataGenerator $arg"))
                    return reject(file, "exact owner and constructor edits")
                if (providerOwner == recipes) {
                    if (imports(category) != 1 || imports(builder) != 1 ||
                        type.getMethodsByName("buildRecipes").singleOrNull()?.let { it.parameters.size == 1 && it.annotations.any { n -> n.nameAsString == "Override" } } != true)
                        return reject(file, "native recipe generator ownership")
                    val qualified = type.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "shaped" && it.scope.orElse(null)?.toString() == "ShapedRecipeBuilder"
                    }
                    if (qualified.isEmpty() || qualified.any { it.arguments.size !in 2..3 ||
                        !it.arguments[0].isFieldAccessExpr ||
                        it.arguments[0].asFieldAccessExpr().scope.toString() != "RecipeCategory" } ||
                        Regex("""\bRecipeCategory\.""").findAll(before).count() != qualified.size)
                        return reject(file, "closed native shaped factory uses")
                    // The stock 1.19.2 writer chooses the advancement folder from the result
                    // item's creative tab, not the source category. An earlier refusal or an
                    // absent adapter must never be converted into a bare shaped(result).
                    return PassResult(name, emptyList(), refusals = qualified.map { call ->
                        val key = call.arguments[0]
                        RuleRefusal(ID, file, key.begin.orElseThrow().line,
                            "Cannot erase $key: 1.19.2 derives the advancement folder from the result item " +
                                "and omits recipe-book category and notification metadata. " +
                                "A verified category-preserving datagen binding is required.")
                    })
                }
                if (Regex("""\bPackOutput\b""").containsMatchIn(after)) return reject(file,"remaining PackOutput")
                if (!providers.add(packageName to type.nameAsString)) return reject(file, "duplicate local provider")
            } else {
                if (imports(generator) != 1 || imports("net.minecraftforge.data.event.GatherDataEvent") != 1)
                    return reject(file,"native gather event owners")
                val methods = type.methods.filter { it.parameters.singleOrNull()?.type?.asString() == "GatherDataEvent" }
                val method = methods.singleOrNull() ?: return reject(file,"one GatherDataEvent callback")
                val declarations = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                val output = declarations.singleOrNull { it.type.asString() == "PackOutput" }
                    ?: return reject(file,"one PackOutput local")
                val getter = output.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr()
                    ?: return reject(file,"getPackOutput initializer")
                val gen = getter.scope.orElse(null)?.takeIf { it.isNameExpr }?.asNameExpr()?.nameAsString
                    ?: return reject(file,"local DataGenerator receiver")
                if (getter.nameAsString != "getPackOutput" || getter.arguments.isNotEmpty() ||
                    declarations.count { it.nameAsString == gen && it.type.asString() == "DataGenerator" } != 1)
                    return reject(file,"one getPackOutput on native local")
                val calls = method.findAll(ObjectCreationExpr::class.java).filter {
                    it.arguments.firstOrNull()?.toString() == output.nameAsString
                }
                if (calls.isEmpty() || calls.size != method.findAll(NameExpr::class.java).count { it.nameAsString == output.nameAsString } ||
                    calls.any { call ->
                        val parent = call.parentNode.orElse(null) as? MethodCallExpr
                        parent?.nameAsString != "addProvider" || parent.scope.orElse(null)?.toString() != gen ||
                            parent.arguments.size != 2 || parent.arguments[0].toString() != "true" ||
                            parent.arguments[1] !== call || call.type.scope.isPresent
                    }) return reject(file,"all PackOutput uses are local provider constructions")
                if (!one("import $pack;\n","") ||
                    !one("        PackOutput ${output.nameAsString} = $gen.getPackOutput();\n",""))
                    return reject(file,"exact local declaration")
                for (call in calls) if (!one("new ${call.type.nameAsString}(${output.nameAsString}",
                        "new ${call.type.nameAsString}($gen")) return reject(file,"exact provider construction")
                calls.forEach { launchers.add(packageName to it.type.nameAsString) }
            }
            pending[file] = after
        }
        if (pending.isNotEmpty()) {
            if (launchers.isEmpty() || launchers != providers) return reject(java,"same-package closed provider graph")
        }
        if (pending.isEmpty()) return PassResult(name, emptyList())
        // Every remaining candidate is a model. An open provider or a custom output
        // hook rejected by the dedicated pass must not re-enter via this older graph.
        // A dry run sees the unmodified inputs; do not count prior model edits twice.
        val owner = Forge1192ModelProvidersDatagen
        val earlier = prior.singleOrNull { it.passName == owner.name }
        // Both the residual dry-run graph and an incomplete direct proof lack
        // the same complete model certificate. Neither permits fallback edits.
        val uncertified = "dedicated model provider has not certified this complete graph"
        if (earlier != null) return reject(java, uncertified)
        val proof = owner.analyze(projectDir)
        if (proof.errorCount != 0 || proof.changes.map { it.file }.toSet() != pending.keys)
            return reject(java, uncertified)
        val result = if (write) owner.apply(projectDir) else proof
        return result.copy(passName = name)
    }
}
