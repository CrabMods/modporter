package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Require a strictly positive Java int literal; retain the original draw expression. */
@JvmSynthetic
internal fun positiveJavaIntBound(expr: Expression): Boolean {
    var value = expr
    while (value is EnclosedExpr) value = value.inner
    val literal = value as? IntegerLiteralExpr ?: return false
    val number = runCatching { literal.asNumber() }.getOrNull()
    return number is Int && number > 0
}

/** Migrates specific vanilla Random producers without adapting arbitrary Random instances. */
internal class BlockTickRandomSource : Pass {
    private var output: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput): BlockTickRandomSource {
        output = files
        return this
    }

    override val name = "Forge native API RandomSource"
    override val order = 11

    private val nativeProducers = mapOf(
        "Level" to "net.minecraft.world.level.Level",
        "LootContext" to "net.minecraft.world.level.storage.loot.LootContext",
    )
    private val entity = "net.minecraft.world.entity"
    private val goal = "$entity.ai.goal"
    private val entityOwners = setOf("$entity.LivingEntity", "$entity.Mob", "$entity.PathfinderMob", "$entity.animal.Animal")
    private val target = "net.minecraft.util.RandomSource"
    private val signature = mapOf(
        "BlockState" to "net.minecraft.world.level.block.state.BlockState",
        "Level" to "net.minecraft.world.level.Level",
        "BlockPos" to "net.minecraft.core.BlockPos",
        "Random" to "java.util.Random",
    )
    private val ruleTestPackage = "net.minecraft.world.level.levelgen.structure.templatesystem"
    private val noDrawRuleTests = setOf("TagMatchTest", "BlockMatchTest", "BlockStateMatchTest")
    private val placement = "net.minecraft.world.level.levelgen.placement"
    private val placementTypes = mapOf(
        "PlacementContext" to "$placement.PlacementContext",
        "Random" to "java.util.Random",
        "BlockPos" to "net.minecraft.core.BlockPos",
    )
    // Each class below inherits vanilla Block.animateTick with this descriptor.
    private val allowedBases = setOf("Block", "BaseEntityBlock", "FlowerBlock")
    // Forge 43.5.0 LegacyRandomSource and JDK Random can diverge bitwise for nextGaussian.
    private val supportedCalls = mapOf(
        "nextInt" to setOf(0, 1), "nextLong" to setOf(0), "nextBoolean" to setOf(0),
        "nextDouble" to setOf(0), "nextFloat" to setOf(0),
    )


    /** Project-local evidence only: a native Builder source tells us its supplied RNG is not proved vanilla. */
    private fun injectedLootEntropy(unit: CompilationUnit): List<Int> {
        val context = nativeProducers.getValue("LootContext")
        val builder = "$context.Builder"
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
        val declarations = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        fun imported(simple: String, qualified: String) =
            simple !in declarations && imports[simple]?.singleOrNull()?.nameAsString == qualified
        fun exactBuilder(type: String) = when (type) {
            builder -> "net" !in declarations
            "LootContext.Builder" -> imported("LootContext", context)
            "Builder" -> imported("Builder", builder)
            else -> false
        }
        val locals = unit.findAll(VariableDeclarator::class.java)
        val parameters = unit.findAll(Parameter::class.java)
        val chained = setOf("withParameter", "withOptionalParameter", "withLuck",
            "withOptionalRandomSeed", "withDynamicDrop", "withRandom", "withQueriedLootTableId")
        fun boundBuilder(scope: Expression, depth: Int = 0): Boolean {
            if (depth > 24) return false
            return when (scope) {
                is ObjectCreationExpr -> exactBuilder(scope.type.nameWithScope)
                is EnclosedExpr -> boundBuilder(scope.inner, depth + 1)
                is CastExpr -> exactBuilder(scope.type.asString())
                is TypeExpr -> exactBuilder(scope.type.asString())
                is MethodCallExpr -> scope.nameAsString in chained &&
                    scope.scope.orElse(null)?.let { boundBuilder(it, depth + 1) } == true
                is NameExpr -> {
                    val callable = scope.findAncestor(CallableDeclaration::class.java).orElse(null)
                        ?: return false
                    val local = locals.filter {
                        it.nameAsString == scope.nameAsString &&
                            it.findAncestor(CallableDeclaration::class.java).orElse(null) === callable
                    }
                    val param = parameters.filter {
                        it.nameAsString == scope.nameAsString &&
                            it.findAncestor(CallableDeclaration::class.java).orElse(null) === callable
                    }
                    if (local.size + param.size != 1) false
                    else if (param.isNotEmpty()) exactBuilder(param[0].typeAsString)
                    else exactBuilder(local[0].typeAsString) || (local[0].type.isVarType &&
                        local[0].initializer.orElse(null)?.let { boundBuilder(it, depth + 1) } == true)
                }
                else -> false
            }
        }
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            (it.nameAsString == "withRandom" && it.arguments.size == 1 ||
             it.nameAsString == "withOptionalRandomSeed" && it.arguments.size == 2) &&
                it.scope.orElse(null)?.let { scope -> boundBuilder(scope) } == true
        }
        val references = unit.findAll(MethodReferenceExpr::class.java).filter {
            it.identifier == "withRandom" && boundBuilder(it.scope)
        }
        return (calls + references).map { it.begin.orElseThrow().line }.distinct().sorted()
    }


    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun withoutGrouping(expr: Expression?): Expression? {
        var value = expr
        while (value is EnclosedExpr) value = value.inner
        return value
    }

    private fun canGroupLevel(
        unit: CompilationUnit, source: String, owners: Set<String>, call: MethodCallExpr
    ): Boolean {
        if (hasUnprovedInheritedQualifier(call) || !unambiguousRoot(unit, source, owners, "net", true)) return false
        if (sourceOwnsQualifiedType(owners, "java.util.Random") || sourceOwnsQualifiedType(owners, target)) return false
        for (imported in unit.imports) {
            if (imported.isStatic && (imported.name.identifier == "Level" || imported.name.identifier == "Random")) return false
        }
        for (simple in unit.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)) {
            if (simple.identifier != simple.identifier.javaLookupKey()) return false
        }
        return true
    }

    // A direct superclass can supply its own member type before a single-type
    // import. Require an unambiguous same-package parent and its actual declaration.
    private fun inheritsPeerLevel(
        unit: CompilationUnit, method: MethodDeclaration, file: Path, parser: JavaParser, counts: Map<String, Int>
    ): Boolean {
        val child = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (child.parentNode.orElse(null) !== unit || child.isInterface || child.implementedTypes.isNotEmpty()) return false
        val parent = child.extendedTypes.singleOrNull() ?: return false
        if (parent.scope.isPresent || parent.typeArguments.isPresent) return false
        val simple = parent.nameAsString
        val namespace = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val qualified = "$namespace.$simple"
        if (qualified.javaLookupKey() != qualified || counts[qualified] != 1) return false
        for (imported in unit.imports) {
            if (imported.isAsterisk || imported.name.identifier.javaLookupKey() == simple) return false
        }
        for (type in unit.types) if (type.nameAsString.javaLookupKey() == simple) return false
        for (parameter in child.typeParameters) if (parameter.nameAsString.javaLookupKey() == simple) return false

        val sibling = file.resolveSibling("$simple.java")
        if (sibling.parent != file.parent || !Files.isRegularFile(sibling, NOFOLLOW_LINKS)) return false
        val parsed = parser.parse(Files.readString(sibling))
        if (!parsed.isSuccessful) return false
        val peer = parsed.result.orElseThrow()
        if (peer.packageDeclaration.orElse(null)?.nameAsString != namespace) return false
        val direct = peer.getClassByName(simple).orElse(null) ?: return false
        for (member in direct.members) {
            if (member is ClassOrInterfaceDeclaration && member.isPublic && member.nameAsString == "Level") return true
        }
        return false
    }

    // Changing just the declaration strands callers passing a legacy Random.
    // The caller of this helper already checked imports and the full callback
    // signature. Require the corresponding direct parent and typed arguments too.
    private fun directLegacyRandomCaller(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, callback: MethodDeclaration
    ): MethodCallExpr? {
        if (owner.parentNode.orElse(null) !== unit || owner.isInterface || owner.implementedTypes.isNotEmpty()) return null
        val parent = owner.extendedTypes.singleOrNull() ?: return null
        val directBase = when (callback.nameAsString) {
            "animateTick" -> parent.nameWithScope in allowedBases
            "shouldPlace" -> parent.nameWithScope == "PlacementFilter"
            "test" -> parent.nameWithScope in noDrawRuleTests
            else -> false
        }
        if (!directBase || parent.typeArguments.isPresent) return null
        val animation = callback.nameAsString == "animateTick"
        val randomIndex = if (animation) 3 else 1
        var marked = false
        for (annotation in callback.annotations) {
            if (annotation.nameAsString == "Override" || annotation.nameAsString == "java.lang.Override") marked = true
        }
        if (!marked) return null
        for (caller in owner.methods) {
            if (caller.isStatic || caller === callback) continue
            if (!animation && caller.typeAsString != "boolean") continue
            val body = caller.body.orElse(null) ?: continue
            sites@ for (statement in body.statements) {
                val expression = if (animation) (statement as? ExpressionStmt)?.expression
                    else (statement as? ReturnStmt)?.expression?.orElse(null)
                val call = expression as? MethodCallExpr ?: continue
                val self = call.scope.orElse(null) as? ThisExpr ?: continue
                if (self.typeName.isPresent || call.typeArguments.isPresent ||
                    call.nameAsString != callback.nameAsString || call.arguments.size != callback.parameters.size) continue
                val generator = call.arguments[randomIndex] as? ObjectCreationExpr ?: continue
                if (generator.scope.isPresent || generator.typeArguments.isPresent ||
                    generator.anonymousClassBody.isPresent || generator.type.typeArguments.isPresent ||
                    generator.type.nameWithScope != "Random" || generator.arguments.size > 1) continue
                for (i in callback.parameters.indices) {
                    if (i == randomIndex) continue
                    val argument = call.arguments[i] as? NameExpr ?: continue@sites
                    var binding: Parameter? = null
                    for (parameter in caller.parameters) {
                        if (parameter.nameAsString != argument.nameAsString) continue
                        if (binding != null) continue@sites
                        binding = parameter
                    }
                    if (binding == null || binding.isVarArgs || binding.typeAsString != callback.parameters[i].typeAsString)
                        continue@sites
                }
                return call
            }
        }
        return null
    }

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val ancestors = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = ancestors.last()
        if (ancestors.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        // Treat independently authored producer and consumer units as one source cohort.
        val injectionSites = Files.walk(java).use { files ->
            files.filter { it.fileName.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .sorted().toList().flatMap { file ->
                    val source = Files.readString(file)
                    if ("withRandom" !in source && "withOptionalRandomSeed" !in source) emptyList()
                    else {
                        val parsed = parser.parse(source)
                        if (!parsed.isSuccessful) emptyList() else injectedLootEntropy(parsed.result.orElseThrow()).map {
                            "${project.relativize(file)}:$it: native LootContext builder accepts a caller RNG; its " +
                                "producer/consumer migration requires explicit target RandomSource and behavior verification"
                        }
                    }
                }
        }
        skipped += injectionSites
        val ownerCounts = mutableMapOf<String, Int>()
        var ownersRead = false
        var sourceOwners: Set<String>? = null
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val source = Files.readString(file)
                if ("java.util.Random" !in source || ("animateTick" !in source && "getRandom" !in source &&
                        "shouldPlace" !in source && "this.random" !in source && ruleTestPackage !in source)) continue
                val parsed = parser.parse(source)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(source)) {
                    skipped += "${project.relativize(file)}: cannot resolve callback in invalid or unsupported Java"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
                val declaredNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                fun exactImport(simple: String, qualified: String) =
                    simple !in declaredNames && imports[simple]?.singleOrNull()?.nameAsString == qualified
                if ("net" in declaredNames || !exactImport("Random", "java.util.Random")) continue
                val edits = mutableListOf<Pair<Int, Int>>()
                fun record(type: Type, rule: String, label: String) {
                    val range = type.range.orElseThrow()
                    var lineStart = 0
                    repeat(range.begin.line - 1) { lineStart = source.indexOf('\n', lineStart) + 1 }
                    val start = lineStart + range.begin.column - 1
                    if (!source.startsWith("Random", start)) return
                    edits += start to start + "Random".length
                    changes += Change(file, range.begin.line, label,
                        "Random", target, Confidence.MEDIUM, rule)
                }
                fun unsupportedPositiveBound(call: MethodCallExpr) =
                    call.nameAsString == "nextInt" && call.arguments.size == 1 &&
                        !positiveJavaIntBound(call.arguments.single())
                fun hasUnprovedBound(body: BlockStmt, rnd: String) =
                    body.findAll(NameExpr::class.java).any { use ->
                        if (use.nameAsString != rnd) false
                        else (use.parentNode.orElse(null) as? MethodCallExpr)?.let {
                            it.scope.orElse(null) === use && unsupportedPositiveBound(it)
                        } == true
                    }
                fun reportBound(line: Int) {
                    val reason = "${project.relativize(file)}:$line: " +
                        "native nextInt bound not proved positive; preserve historical exception behavior"
                    if (reason !in skipped) skipped += reason
                }
                fun stableDraws(body: BlockStmt, rnd: String) =
                    body.findAll(Parameter::class.java).none { it.nameAsString == rnd } &&
                        body.findAll(NameExpr::class.java).filter { it.nameAsString == rnd }.all { use ->
                            val call = use.parentNode.orElse(null) as? MethodCallExpr
                            call != null && call.scope.orElse(null) === use &&
                                call.arguments.size in supportedCalls[call.nameAsString].orEmpty() && !unsupportedPositiveBound(call)
                        }
                val wildcardPackages = unit.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
                val noGetRandomShadows = unit.findAll(MethodDeclaration::class.java).none { it.nameAsString == "getRandom" } &&
                    unit.imports.none { it.isStatic && (it.isAsterisk || it.name.identifier == "getRandom") }
                fun exactNativeAncestor(spelling: String, qualified: String): Boolean {
                    val simple = qualified.substringAfterLast('.')
                    if (simple in declaredNames) return false
                    if (spelling == qualified || spelling == simple && exactImport(simple, qualified)) return true
                    if (spelling != simple || imports[simple].orEmpty().isNotEmpty()) return false
                    if (qualified.substringBeforeLast('.') !in wildcardPackages ||
                        wildcardPackages.any { it !in setOf(entity, goal) }) return false
                    // A same-package type takes priority over a wildcard import. Refuse it
                    // even when the potential owner has an additional top-level declaration.
                    return Files.list(file.parent).use { paths ->
                        paths.filter { it.fileName.toString().endsWith(".java") }.allMatch { peer ->
                            if (!Files.isRegularFile(peer, NOFOLLOW_LINKS)) return@allMatch false
                            val other = parser.parse(Files.readString(peer))
                            other.isSuccessful && other.result.orElseThrow().let {
                                it.packageDeclaration.orElse(null)?.nameAsString ==
                                    unit.packageDeclaration.orElse(null)?.nameAsString &&
                                    it.types.none { type -> type.nameAsString == simple }
                            }
                        }
                    }
                }
                fun nativeEntityGetter(method: MethodDeclaration, init: MethodCallExpr): Boolean {
                    if (!noGetRandomShadows || method.isStatic) return false
                    val inner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
                    val outer = inner.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
                    if (outer.parentNode.orElse(null) !== unit || inner.isInterface || outer.isInterface ||
                        inner.implementedTypes.isNotEmpty() || outer.implementedTypes.isNotEmpty()) return false
                    val current = inner.extendedTypes.singleOrNull()?.nameWithScope ?: return false
                    val owner = outer.extendedTypes.singleOrNull()?.nameWithScope ?: return false
                    if (!exactNativeAncestor(current, "$goal.Goal") || entityOwners.none { exactNativeAncestor(owner, it) }) return false
                    val scope = init.scope.orElse(null)
                    // A nonstatic Goal inner class can borrow the native entity's existing stream
                    // lexically; Goal declares no getRandom in either native ABI.
                    if (scope == null) return !inner.isStatic
                    val fieldAccess = scope as? FieldAccessExpr ?: return false
                    if ((fieldAccess.scope as? ThisExpr)?.typeName?.isPresent != false) return false
                    val fields = inner.fields.flatMap { field ->
                        if (field.isFinal && !field.isStatic) field.variables else emptyList()
                    }
                    val receiver = fields.singleOrNull { it.nameAsString == fieldAccess.nameAsString } ?: return false
                    return receiver.typeAsString == outer.nameAsString &&
                        inner.typeParameters.none { it.nameAsString == outer.nameAsString }
                }
                val unitMethods = unit.findAll(MethodDeclaration::class.java)
                fun privateEntityRandomHelper(method: MethodDeclaration, body: BlockStmt): Parameter? {
                    if (!method.isPrivate || !method.isStatic || !method.type.isPrimitiveType ||
                        method.typeParameters.isNotEmpty() || method.annotations.isNotEmpty()) return null
                    val parameter = method.parameters.singleOrNull() ?: return null
                    if (parameter.typeAsString != "Random" || parameter.isVarArgs || parameter.annotations.isNotEmpty()) return null
                    val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
                    if (owner.parentNode.orElse(null) !== unit || owner.isInterface ||
                        owner.implementedTypes.any { !exactNativeAncestor(it.nameWithScope, "$entity.animal.FlyingAnimal") })
                        return null
                    val superclass = owner.extendedTypes.singleOrNull()?.nameWithScope ?: return null
                    if ((entityOwners + "$entity.TamableAnimal").none { exactNativeAncestor(superclass, it) } ||
                        owner.fields.any { field -> field.variables.any { it.nameAsString == "random" } }) return null
                    val methodName = method.nameAsString
                    if (unitMethods.count { it.nameAsString == methodName } != 1 ||
                        unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == methodName } ||
                        unit.findAll(StringLiteralExpr::class.java).any { it.asString() == methodName } ||
                        unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == methodName) }) return null
                    val sites = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == methodName }
                    if (sites.isEmpty() || sites.any { call ->
                            val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val arg = call.arguments.singleOrNull() as? FieldAccessExpr
                            val self = arg?.scope as? ThisExpr
                            caller == null || caller.isStatic || caller.parentNode.orElse(null) !== owner ||
                                call.scope.isPresent || call.typeArguments.isPresent ||
                                arg?.nameAsString != "random" || self == null || self.typeName.isPresent
                        }) return null
                    if (hasUnprovedBound(body, parameter.nameAsString)) {
                        reportBound(parameter.begin.orElseThrow().line)
                        return null
                    }
                    if (!stableDraws(body, parameter.nameAsString) ||
                        body.findAll(VariableDeclarator::class.java).any { it.nameAsString == parameter.nameAsString }) return null
                    return parameter
                }
                for (method in unitMethods) {
                    val body = method.body.orElse(null) ?: continue
                    privateEntityRandomHelper(method, body)?.let { provided ->
                        record(provided.type, "forge-native-entity-random-private-helper",
                            "Accept the same exclusively native RNG in the private helper")
                    }
                    val locals = body.findAll(VariableDeclarator::class.java)
                    val producers = method.parameters.filter { p ->
                        !p.isVarArgs && nativeProducers[p.typeAsString]?.let { exactImport(p.typeAsString, it) } == true
                    }.associateBy { it.nameAsString }
                    for (local in locals) {
                        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
                        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: continue
                        if (local.typeAsString != "Random" || declaration.variables.size != 1 ||
                            declaration.annotations.isNotEmpty() || statement.parentNode.orElse(null) !== body) continue
                        val initializer = local.initializer.orElse(null)
                        val init = withoutGrouping(initializer) as? MethodCallExpr ?: continue
                        if (init.nameAsString != "getRandom" || init.arguments.isNotEmpty() || init.typeArguments.isPresent) continue
                        val scope = init.scope.orElse(null)
                        val receiver = withoutGrouping(scope) as? NameExpr
                        val suppliedProducer = receiver != null && receiver.nameAsString in producers &&
                            locals.none { it.nameAsString == receiver.nameAsString } &&
                            body.findAll(Parameter::class.java).none { it.nameAsString == receiver.nameAsString }
                        val grouped = initializer is EnclosedExpr || scope is EnclosedExpr
                        val level = suppliedProducer && receiver != null &&
                            producers[receiver.nameAsString]?.typeAsString == "Level"
                        // Do not infer new loot or implicit entity forms from Level's ABI.
                        if (grouped && !level) continue
                        if (level) {
                            // An exact import can name an authored type in either source root.
                            if (!ownersRead) {
                                val declared = sourceDeclaredOwnersWithCounts(project, java, ownerCounts)
                                if (declared != null) {
                                    val normalized = mutableSetOf<String>()
                                    for (owner in declared) normalized.add(owner.javaLookupKey())
                                    sourceOwners = normalized
                                }
                                ownersRead = true
                            }
                            val owners = sourceOwners
                            if (owners != null && sourceOwnsQualifiedType(owners, nativeProducers.getValue("Level"))) continue
                            if (!grouped && owners != null && inheritsPeerLevel(unit, method, file, parser, ownerCounts)) continue
                            // Retain the original direct form when unrelated inputs make the
                            // inventory unavailable, but never admit a new grouped form on it.
                            if (grouped && (owners == null || !canGroupLevel(unit, source, owners, init))) continue
                        }
                        val entityProducer = !suppliedProducer && nativeEntityGetter(method, init)
                        if (!suppliedProducer && !entityProducer) continue
                        if (suppliedProducer && receiver != null && producers[receiver.nameAsString]?.typeAsString == "LootContext" &&
                            injectionSites.isNotEmpty()) {
                            skipped += "${project.relativize(file)}:${local.begin.orElseThrow().line}: " +
                                "LootContext draw withheld because an authored caller RNG may reach this consumer"
                            continue
                        }
                        val rnd = local.nameAsString
                        if (hasUnprovedBound(body, rnd)) {
                            reportBound(local.begin.orElseThrow().line)
                            continue
                        }
                        if (locals.count { it.nameAsString == rnd } != 1 ||
                            method.parameters.any { it.nameAsString == rnd } || !stableDraws(body, rnd)) {
                            skipped += "${project.relativize(file)}: unsupported native getRandom result usage"
                            continue
                        }
                        record(local.type, if (entityProducer) "forge-native-entity-get-random-source" else "forge-native-get-random-source",
                            "Use target type of the native getRandom result")
                    }
                    val declaration = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                    val base = declaration.extendedTypes.singleOrNull()?.nameWithScope ?: continue
                    val types = method.parameters.map { it.typeAsString }
                    val animation = method.nameAsString == "animateTick" && types == signature.keys.toList() &&
                        signature.all { (simple, qualified) -> exactImport(simple, qualified) } &&
                        base in allowedBases && exactImport(base, "net.minecraft.world.level.block.$base") &&
                        method.isPublic && method.type.isVoidType
                    val filter = method.nameAsString == "shouldPlace" && types == placementTypes.keys.toList() &&
                        placementTypes.all { (simple, qualified) -> exactImport(simple, qualified) } &&
                        base == "PlacementFilter" && exactImport(base, "$placement.PlacementFilter") &&
                        (method.isProtected || method.isPublic) && method.typeAsString == "boolean" &&
                        method.annotations.any { it.nameAsString == "Override" }
                    val ruleTest = method.nameAsString == "test" && types == listOf("BlockState", "Random") &&
                        exactImport("BlockState", signature.getValue("BlockState")) && base in noDrawRuleTests &&
                        exactImport(base, "$ruleTestPackage.$base") && method.isPublic && method.typeAsString == "boolean" &&
                        method.annotations.any { it.nameAsString == "Override" }
                    if (!animation && !filter && !ruleTest) continue
                    val parameter = method.parameters[if (filter || ruleTest) 1 else 3]
                    val rnd = parameter.nameAsString
                    if (!ruleTest && hasUnprovedBound(body, rnd)) {
                        reportBound(parameter.begin.orElseThrow().line)
                        continue
                    }
                    val forwarding = if (ruleTest) {
                        val returned = (body.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
                        val receiver = returned?.scope?.orElse(null) as? SuperExpr
                        receiver != null && receiver.typeName.isEmpty && returned.nameAsString == "test" &&
                            returned.typeArguments.isEmpty && returned.arguments.size == 2 &&
                            returned.arguments.zip(method.parameters).all { (arg, bound) ->
                                (arg as? NameExpr)?.nameAsString == bound.nameAsString
                            }
                    } else false
                    val usesOnlyProvenOperations = if (ruleTest) forwarding else stableDraws(body, rnd)
                    val compatible = !method.isStatic &&
                        parameter.annotations.isEmpty() && !parameter.isVarArgs &&
                        declaration.methods.none { it !== method && it.nameAsString == method.nameAsString } &&
                        locals.none { it.nameAsString == rnd } && usesOnlyProvenOperations
                    if (!compatible) {
                        skipped += "${project.relativize(file)}: ambiguous or unsupported native callback random usage"
                        continue
                    }
                    val caller = directLegacyRandomCaller(unit, declaration, method)
                    if (caller != null) {
                        skipped += "${project.relativize(file)}:${caller.begin.orElseThrow().line}: " +
                            "explicit this.${method.nameAsString} passes java.util.Random; keep caller and callback together"
                        continue
                    }
                    val rule = when {
                        ruleTest -> "forge-native-no-draw-rule-test"
                        filter -> "forge-placement-filter-random-source"
                        else -> "forge-block-animate-tick-random-source"
                    }
                    record(parameter.type, rule, "Use target native ${method.nameAsString} random type")
                }
                if (apply && edits.isNotEmpty()) {
                    val updated = edits.sortedByDescending { it.first }.fold(source) { content, (start, end) ->
                        content.replaceRange(start, end, target)
                    }
                    val sink = output
                    if (sink == null) Files.writeString(file, updated) else sink.writeString(file, updated)
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }
}
