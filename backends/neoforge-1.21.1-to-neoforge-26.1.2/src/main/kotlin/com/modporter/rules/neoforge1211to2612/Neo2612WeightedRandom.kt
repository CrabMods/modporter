package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Migrates 1.21.1 weighted collections and spawn entries onto 26.1.2 `WeightedList` or legacy utility adapters.
 *
 * - `net.minecraft.util.random.SimpleWeightedRandomList` maps directly to `net.minecraft.util.random.WeightedList`.
 * - Vanilla boundaries (`MobSpawnSettings.Builder#addSpawn`, `StructureSpawnOverride`, and `ChunkGenerator#getMobsAt`)
 *   adapt cleanly to `int weight, MobSpawnSettings.SpawnerData` and `WeightedList<MobSpawnSettings.SpawnerData>`.
 * - Remaining uses of `Weight`, `WeightedEntry`, `WeightedRandomList`, `MobSpawnSettings.SpawnerData`, and
 *   `LazyLoadedValue` bind to generated `Legacy*` classes in `com.modporter.generated.<modId>.v2612.util`.
 */
internal class Neo2612WeightedRandom {
    private var usedWeight = false
    private var usedWeightedEntry = false
    private var usedWeightedRandomList = false
    private var usedSpawnerData = false
    private var usedLazyLoadedValue = false

    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.util"

    private fun utilName(project: Path, simple: String) = "${pkg(project)}.$simple"

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val skipped: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
        val basePkg = pkg(project)

        planSimpleWeightedRandomList(unit, types, skipped, actions)
        planVanillaSpawnBoundaries(project, basePkg, unit, types, skipped, actions)
        planLegacyWeightedTypes(basePkg, unit, types, skipped, actions)

        return actions
    }

    private fun planSimpleWeightedRandomList(
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val staticImports = mutableSetOf<String>()
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == SIMPLE_LIST) {
                actions += imp to { imp.setName(TARGET_LIST) }
            } else if (imp.isStatic && !imp.isAsterisk && imp.nameAsString.startsWith("$SIMPLE_LIST.")) {
                val member = imp.nameAsString.substringAfterLast('.')
                staticImports += member
                when (member) {
                    "empty", "single" -> actions += imp to { imp.remove() }
                    else -> actions += imp to { imp.setName("$TARGET_LIST.$member") }
                }
            } else if (imp.isStatic && imp.isAsterisk && imp.nameAsString == SIMPLE_LIST) {
                staticImports += "*"
                actions += imp to { imp.setName(TARGET_LIST) }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in skipped) continue
            val name = call.nameAsString
            if (name == "getRandomValue" && call.arguments.size == 1) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (resolved.declaringType().qualifiedName == SIMPLE_LIST) {
                    actions += call to { call.setName("getRandom") }
                }
                continue
            }
            if (name !in setOf("empty", "single", "builder")) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != SIMPLE_LIST || !resolved.isStatic) continue
            val scope = call.scope.orElse(null)
            when (name) {
                "empty", "single" -> {
                    actions += call to {
                        call.setName("of")
                        if (scope != null) {
                            call.setScope(qualifyWeightedList(scope))
                        } else if (name in staticImports || "*" in staticImports) {
                            call.setScope(StaticJavaParser.parseExpression(TARGET_LIST))
                        }
                    }
                    if (scope != null) markSubtreeSkipped(scope, skipped)
                }
                "builder" -> {
                    if (scope != null) {
                        actions += scope to { scope.replace(qualifyWeightedList(scope)) }
                        markSubtreeSkipped(scope, skipped)
                    } else {
                        actions += call to { call.setScope(StaticJavaParser.parseExpression(TARGET_LIST)) }
                    }
                }
            }
        }

        val typeEdits = mutableListOf<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> Type>>()
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            val resolved = runCatching { ref.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != SIMPLE_LIST) continue
            val id = ref.identifier
            val newId = when (id) {
                "empty", "single" -> "of"
                "getRandomValue" -> "getRandom"
                else -> id
            }
            val scope = ref.scope
            if (newId != id) {
                actions += ref to { ref.setIdentifier(newId) }
            }
            if (scope is TypeExpr && scope.type is ClassOrInterfaceType) {
                val cit = scope.type.asClassOrInterfaceType()
                markSubtreeSkipped(cit, skipped)
                typeEdits += cit to { cloned -> cloned.apply { setName("WeightedList") } }
            } else {
                markSubtreeSkipped(scope, skipped)
                actions += scope to { scope.replace(qualifyWeightedList(scope)) }
            }
        }

        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type in skipped) continue
            val resolved = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (resolved == SIMPLE_LIST) {
                typeEdits += type to { cloned -> cloned.apply { setName("WeightedList") } }
            }
        }
        actions += Neo2612SafeTypeRewriter.planTypeReplacements(unit, typeEdits)
    }

    private fun qualifyWeightedList(scope: Expression): Expression = when {
        scope.toString().startsWith("net.minecraft.util.random.") -> StaticJavaParser.parseExpression(TARGET_LIST)
        else -> StaticJavaParser.parseExpression("WeightedList")
    }

    private fun planVanillaSpawnBoundaries(
        project: Path,
        basePkg: String,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val spawnerHelper = "$basePkg.LegacySpawnerData"

        // 1. MobSpawnSettings.Builder#addSpawn(MobCategory, SpawnerData)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "addSpawn" || call.arguments.size != 2) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != MOB_SPAWN_BUILDER) continue
            val categoryArg = call.getArgument(0)
            val spawnerArg = call.getArgument(1)
            val spawnerType = runCatching { Neo2612Resolution.type(spawnerArg, types).describe() }.getOrNull() ?: continue
            if (spawnerType != SPAWNER_DATA) continue

            if (spawnerArg is ObjectCreationExpr && spawnerArg.arguments.size == 4) {
                val createdType = runCatching { spawnerArg.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (createdType == SPAWNER_DATA) {
                    markSkipped(spawnerArg, skipped)
                    markSubtreeSkipped(spawnerArg.type, skipped)
                    val entityArg = spawnerArg.getArgument(0)
                    val weightArg = spawnerArg.getArgument(1)
                    val minArg = spawnerArg.getArgument(2)
                    val maxArg = spawnerArg.getArgument(3)
                    val weightType = runCatching { Neo2612Resolution.type(weightArg, types).describe() }.getOrNull()
                    actions += call to {
                        val cat = categoryArg.clone()
                        val wExpr = if (weightType == WEIGHT) {
                            MethodCallExpr(weightArg.clone(), "asInt")
                        } else {
                            weightArg.clone()
                        }
                        val vanillaSpawner = ObjectCreationExpr(
                            null,
                            StaticJavaParser.parseClassOrInterfaceType(SPAWNER_DATA),
                            com.github.javaparser.ast.NodeList(entityArg.clone(), minArg.clone(), maxArg.clone())
                        )
                        call.setArguments(com.github.javaparser.ast.NodeList(cat, wExpr, vanillaSpawner))
                    }
                    continue
                }
            }

            require(spawnerArg is NameExpr || spawnerArg is FieldAccessExpr) {
                "MobSpawnSettings.Builder#addSpawn(MobCategory, SpawnerData) requires a simple expression or constructor call to split weight in 26.1.2: $call"
            }
            requireComSafe(call, types)
            usedSpawnerData = true
            actions += call to {
                val cat = categoryArg.clone()
                val weightCall = MethodCallExpr(MethodCallExpr(spawnerArg.clone(), "getWeight"), "asInt")
                val toVanillaCall = MethodCallExpr(spawnerArg.clone(), "toVanilla")
                call.setArguments(com.github.javaparser.ast.NodeList(cat, weightCall, toVanillaCall))
            }
        }

        // 1a. StructureSettingsBuilder.StructureSpawnOverrideBuilder#addSpawn(SpawnerData) -> addSpawn(SpawnerData, int) or addSpawn(Weighted)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "addSpawn" || call.arguments.size != 1 || call in skipped) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != STRUCTURE_SPAWN_OVERRIDE_BUILDER) continue
            val spawnerArg = call.getArgument(0)
            val spawnerType = runCatching { Neo2612Resolution.type(spawnerArg, types).describe() }.getOrNull() ?: continue
            if (spawnerType != SPAWNER_DATA) continue

            if (spawnerArg is ObjectCreationExpr && spawnerArg.arguments.size == 4) {
                val createdType = runCatching { spawnerArg.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (createdType == SPAWNER_DATA) {
                    markSkipped(spawnerArg, skipped)
                    markSubtreeSkipped(spawnerArg.type, skipped)
                    val entityArg = spawnerArg.getArgument(0)
                    val weightArg = spawnerArg.getArgument(1)
                    val minArg = spawnerArg.getArgument(2)
                    val maxArg = spawnerArg.getArgument(3)
                    val weightType = runCatching { Neo2612Resolution.type(weightArg, types).describe() }.getOrNull()
                    actions += call to {
                        val wExpr = if (weightType == WEIGHT) {
                            MethodCallExpr(weightArg.clone(), "asInt")
                        } else {
                            weightArg.clone()
                        }
                        val vanillaSpawner = ObjectCreationExpr(
                            null,
                            StaticJavaParser.parseClassOrInterfaceType(SPAWNER_DATA),
                            com.github.javaparser.ast.NodeList(entityArg.clone(), minArg.clone(), maxArg.clone())
                        )
                        call.setArguments(com.github.javaparser.ast.NodeList(vanillaSpawner, wExpr))
                    }
                    continue
                }
            }

            requireComSafe(call, types)
            usedSpawnerData = true
            actions += call to {
                val liveArg = call.getArgument(0)
                val weighted = MethodCallExpr(null, "toWeighted")
                call.setArgument(0, weighted)
                weighted.setScope(liveArg)
            }
        }

        // 1b. MobSpawnSettingsBuilder#getSpawner(MobCategory) -> LegacySpawnerData.spawnerList(call)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getSpawner" || call.arguments.size != 1 || call in skipped) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != NEO_MOB_SPAWN_BUILDER) continue
            usedSpawnerData = true
            actions += call to {
                call.replace(
                    MethodCallExpr(
                        StaticJavaParser.parseExpression(spawnerHelper),
                        "spawnerList",
                        com.github.javaparser.ast.NodeList(call.clone())
                    )
                )
            }
        }

        // 1c. MobSpawnSettings#getMobs(MobCategory) -> LegacySpawnerData.fromVanillaWeightedList(call)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getMobs" || call.arguments.size != 1 || call in skipped) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != "net.minecraft.world.level.biome.MobSpawnSettings") continue
            usedSpawnerData = true
            usedWeightedRandomList = true
            markSkipped(call, skipped)
            actions += call to {
                call.replace(
                    MethodCallExpr(
                        StaticJavaParser.parseExpression(spawnerHelper),
                        "fromVanillaWeightedList",
                        com.github.javaparser.ast.NodeList(call.clone())
                    )
                )
            }
        }

        // 3b. @Mixin(ChunkGenerator.class) @Inject targeting getMobsAt(...)Lnet/minecraft/util/random/WeightedRandomList;
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isChunkGenMixin = cls.annotations.any { ann ->
                ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                    ann.findAll(ClassExpr::class.java).any { ce ->
                        runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull() == CHUNK_GENERATOR ||
                            ce.type.asString().substringAfterLast('.') == "ChunkGenerator"
                    }
            }
            if (!isChunkGenMixin) continue
            for (method in cls.methods) {
                val inject = method.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                val descLiterals = inject.findAll(com.github.javaparser.ast.expr.StringLiteralExpr::class.java)
                    .filter { "getMobsAt" in it.asString() && "Lnet/minecraft/util/random/WeightedRandomList;" in it.asString() }
                if (descLiterals.isEmpty()) continue
                val cirParam = method.parameters.lastOrNull { p ->
                    p.type.asString().substringBefore('<').substringAfterLast('.') == "CallbackInfoReturnable"
                } ?: continue
                val cirType = cirParam.type as? ClassOrInterfaceType ?: continue
                val cirArg = cirType.typeArguments.orElse(null)?.singleOrNull() ?: continue
                markSubtreeSkipped(cirArg, skipped)
                usedSpawnerData = true
                usedWeightedRandomList = true
                val cirName = cirParam.nameAsString
                val body = method.body.orElse(null)
                actions += method to {
                    descLiterals.forEach { lit ->
                        lit.setString(lit.asString().replace("Lnet/minecraft/util/random/WeightedRandomList;", "Lnet/minecraft/util/random/WeightedList;"))
                    }
                    cirType.setTypeArguments(StaticJavaParser.parseType("$TARGET_LIST<$SPAWNER_DATA>"))
                }
                if (body != null) {
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != cirName) continue
                        when {
                            call.nameAsString == "getReturnValue" && call.arguments.isEmpty() -> {
                                markSkipped(call, skipped)
                                actions += call to {
                                    call.replace(
                                        MethodCallExpr(
                                            StaticJavaParser.parseExpression(spawnerHelper),
                                            "fromVanillaWeightedList",
                                            com.github.javaparser.ast.NodeList(call.clone())
                                        )
                                    )
                                }
                            }
                            call.nameAsString == "setReturnValue" && call.arguments.size == 1 -> {
                                val arg = call.getArgument(0)
                                actions += call to {
                                    call.setArgument(
                                        0,
                                        MethodCallExpr(
                                            StaticJavaParser.parseExpression(spawnerHelper),
                                            "toVanillaWeightedList",
                                            com.github.javaparser.ast.NodeList(arg.clone())
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. new StructureSpawnOverride(BoundingBoxType, WeightedRandomList<SpawnerData>)
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 2) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn != STRUCTURE_SPAWN_OVERRIDE) continue
            val spawnsArg = creation.getArgument(1)
            val spawnsType = runCatching { Neo2612Resolution.type(spawnsArg, types) }.getOrNull() ?: continue
            if (!spawnsType.isReferenceType || spawnsType.asReferenceType().qualifiedName != WEIGHTED_RANDOM_LIST) continue
            rewriteSpawnerWeightedListExpr(spawnsArg, spawnerHelper, types, skipped, actions)
        }

        // 3. ChunkGenerator#getMobsAt override
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.isStatic || method.nameAsString != "getMobsAt" || method.parameters.size != 4) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            val isChunkGen = owner.qualifiedName == CHUNK_GENERATOR || owner.allAncestors.any { it.qualifiedName == CHUNK_GENERATOR }
            if (!isChunkGen) continue
            val retType = method.type
            val retFqn = runCatching { retType.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (retFqn != WEIGHTED_RANDOM_LIST) continue

            markSubtreeSkipped(retType, skipped)
            actions += method to {
                method.setType(StaticJavaParser.parseType("$TARGET_LIST<$SPAWNER_DATA>"))
            }

            val body = method.body.orElse(null) ?: continue
            for (retStmt in body.findAll(ReturnStmt::class.java)) {
                if (enclosingCallableOrLambda(retStmt) !== method) continue
                val expr = retStmt.expression.orElse(null) ?: continue
                if (expr is MethodCallExpr && expr.nameAsString == "getMobsAt" && expr.scope.orElse(null) is SuperExpr) {
                    continue
                }
                val exprFqn = runCatching { Neo2612Resolution.type(expr, types).asReferenceType().qualifiedName }.getOrNull()
                if (exprFqn == WEIGHTED_RANDOM_LIST) {
                    rewriteSpawnerWeightedListExpr(expr, spawnerHelper, types, skipped, actions)
                }
            }
        }
        if (project.fileName == null) return
    }

    private fun rewriteSpawnerWeightedListExpr(
        expr: Expression,
        spawnerHelper: String,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        if (expr is MethodCallExpr && expr.nameAsString == "create") {
            val resolved = runCatching { Neo2612Resolution.method(expr, types) }.getOrNull()
            if (resolved?.declaringType()?.qualifiedName == WEIGHTED_RANDOM_LIST && resolved.isStatic) {
                if (expr.arguments.isEmpty()) {
                    markSubtreeSkipped(expr, skipped)
                    actions += expr to {
                        expr.replace(StaticJavaParser.parseExpression("$TARGET_LIST.of()"))
                    }
                    return
                }
                if (expr.arguments.size == 1) {
                    val arg = expr.getArgument(0)
                    val argFqn = runCatching { Neo2612Resolution.type(arg, types).asReferenceType().qualifiedName }.getOrNull()
                    if (argFqn == "java.util.List" || isListSubType(arg, types)) {
                        requireComSafe(expr, types)
                        usedSpawnerData = true
                        markSkipped(expr, skipped)
                        expr.scope.ifPresent { markSubtreeSkipped(it, skipped) }
                        actions += expr to {
                            expr.replace(MethodCallExpr(StaticJavaParser.parseExpression(spawnerHelper), "toVanillaWeightedList", com.github.javaparser.ast.NodeList(arg.clone())))
                        }
                        return
                    }
                }
            }
        }
        requireComSafe(expr, types)
        usedSpawnerData = true
        markSkipped(expr, skipped)
        actions += expr to {
            val wrapped = MethodCallExpr(
                StaticJavaParser.parseExpression(spawnerHelper),
                "toVanillaWeightedList",
                com.github.javaparser.ast.NodeList(expr.clone())
            )
            expr.replace(wrapped)
        }
    }

    private fun isListSubType(expr: Expression, types: TypeSolver): Boolean {
        val type = runCatching { Neo2612Resolution.type(expr, types) }.getOrNull() ?: return false
        return type.isReferenceType && type.asReferenceType().let { ref ->
            ref.qualifiedName == "java.util.List" || ref.allAncestors.any { it.qualifiedName == "java.util.List" }
        }
    }

    private fun planLegacyWeightedTypes(
        basePkg: String,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val targetsFqn = mapOf(
            WEIGHT to "$basePkg.LegacyWeight",
            WEIGHTED_ENTRY to "$basePkg.LegacyWeightedEntry",
            WEIGHTED_RANDOM_LIST to "$basePkg.LegacyWeightedRandomList",
            SPAWNER_DATA to "$basePkg.LegacySpawnerData",
            LAZY_LOADED_VALUE to "$basePkg.LegacyLazyLoadedValue"
        )
        val unitImportsNeeded = linkedSetOf<String>()
        fun targetRef(fqn: String): String {
            val fullFqn = targetsFqn.getValue(fqn)
            val simple = fullFqn.substringAfterLast('.')
            return if (Neo2612SafeTypeRewriter.canImportSimpleName(unit, simple, fullFqn)) {
                unitImportsNeeded += fullFqn
                simple
            } else {
                fullFqn
            }
        }

        for (imp in unit.imports) {
            val fqn = imp.nameAsString
            val matchesDirect = fqn in targetsFqn.keys
            val matchesNested = targetsFqn.keys.any { fqn.startsWith("$it.") }
            if (matchesDirect || matchesNested) {
                actions += imp to { imp.remove() }
            }
        }

        val targetSimpleNames = setOf("Weight", "WeightedEntry", "WeightedRandomList", "SpawnerData", "LazyLoadedValue")
        val canReachUnqualifiedStatic = unit.imports.any { it.isStatic } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in targetSimpleNames }

        // Rewrite static method calls whose scope may be absent (static imports) or qualified/short type expressions.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in skipped) continue
            val preScope = call.scope.orElse(null)
            when (preScope) {
                null -> if (!canReachUnqualifiedStatic) continue
                is NameExpr -> if (preScope.nameAsString !in targetSimpleNames) continue
                is FieldAccessExpr -> if (preScope.nameAsString !in targetSimpleNames) continue
                else -> continue
            }
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            if (owner !in targetsFqn || !resolved.isStatic) continue
            requireComSafe(call, types)
            markUsed(owner)
            val replacement = targetRef(owner)
            val scope = call.scope.orElse(null)
            if (scope == null) {
                actions += call to { call.setScope(StaticJavaParser.parseExpression(replacement)) }
            } else {
                markSubtreeSkipped(scope, skipped)
                actions += scope to { scope.replace(StaticJavaParser.parseExpression(replacement)) }
            }
        }

        // Rewrite FieldAccessExpr references to static constants or nested classes (e.g. MobSpawnSettings.SpawnerData).
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access in skipped || access.nameAsString !in targetSimpleNames) continue
            val resolvedType = runCatching {
                val solved = JavaParserFactory.getContext(access, types).solveType(access.toString())
                if (solved.isSolved) solved.correspondingDeclaration.qualifiedName else null
            }.getOrNull()
            if (resolvedType != null && resolvedType in targetsFqn) {
                requireComSafe(access, types)
                markUsed(resolvedType)
                val replacement = targetRef(resolvedType)
                markSubtreeSkipped(access, skipped)
                actions += access to { access.replace(StaticJavaParser.parseExpression(replacement)) }
            }
        }

        // Rewrite bare NameExpr references to type qualifiers (e.g. `WeightedEntry` in `WeightedEntry.wrap(...)`).
        for (nameExpr in unit.findAll(NameExpr::class.java)) {
            if (nameExpr in skipped || nameExpr.nameAsString !in targetSimpleNames) continue
            val parent = nameExpr.parentNode.orElse(null)
            if (parent !is FieldAccessExpr && parent !is MethodCallExpr) continue
            val solved = runCatching { JavaParserFactory.getContext(nameExpr, types).solveType(nameExpr.nameAsString) }.getOrNull()
            if (solved != null && solved.isSolved) {
                val fqn = solved.correspondingDeclaration.qualifiedName
                if (fqn !in targetsFqn) continue
                requireComSafe(nameExpr, types)
                markUsed(fqn)
                val replacement = targetRef(fqn)
                markSkipped(nameExpr, skipped)
                actions += nameExpr to { nameExpr.replace(StaticJavaParser.parseExpression(replacement)) }
            }
        }

        val typeEdits = mutableListOf<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> Type>>()
        fun enqueueType(cit: ClassOrInterfaceType, fqn: String) {
            markUsed(fqn)
            val replacement = targetRef(fqn)
            cit.scope.ifPresent { markSubtreeSkipped(it, skipped) }
            typeEdits += cit to { cloned -> Neo2612SafeTypeRewriter.replacePreservingTypeArgs(cloned, replacement) }
        }

        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (ref in skipped) continue
            val typeExpr = ref.scope as? TypeExpr ?: continue
            val cit = typeExpr.type as? ClassOrInterfaceType ?: continue
            if (cit in skipped || cit.nameAsString !in targetSimpleNames) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn !in targetsFqn) continue
            requireComSafe(ref, types)
            markSubtreeSkipped(cit, skipped)
            enqueueType(cit, fqn)
        }

        for (cls in unit.findAll(ClassExpr::class.java)) {
            val cit = cls.type as? ClassOrInterfaceType ?: continue
            if (cit in skipped || cit.nameAsString !in targetSimpleNames) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn !in targetsFqn) continue
            requireComSafe(cls, types)
            markSubtreeSkipped(cit, skipped)
            enqueueType(cit, fqn)
        }

        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped || cit.nameAsString !in targetSimpleNames) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn !in targetsFqn) continue
            requireComSafe(cit, types)
            enqueueType(cit, fqn)
        }

        actions += Neo2612SafeTypeRewriter.planTypeReplacements(unit, typeEdits)

        for (importFqn in unitImportsNeeded) {
            actions += unit to {
                if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == importFqn }) {
                    unit.addImport(importFqn)
                }
            }
        }
    }

    private fun markUsed(fqn: String) {
        when (fqn) {
            WEIGHT -> usedWeight = true
            WEIGHTED_ENTRY -> usedWeightedEntry = true
            WEIGHTED_RANDOM_LIST -> usedWeightedRandomList = true
            SPAWNER_DATA -> usedSpawnerData = true
            LAZY_LOADED_VALUE -> usedLazyLoadedValue = true
        }
    }

    private fun markSkipped(node: Node, skipped: MutableSet<Node>) {
        skipped += node
    }

    private fun markSubtreeSkipped(node: Node, skipped: MutableSet<Node>) {
        skipped += node
        node.findAll(Node::class.java).forEach { skipped += it }
    }

    private fun requireComSafe(node: Node, types: TypeSolver) {
        require(!JavaParserFactory.getContext(node, types).solveSymbol("com").isSolved) {
            "Legacy weighted helper package `com` is shadowed by a source declaration near: $node"
        }
    }

    private fun enclosingCallableOrLambda(node: Node): Node? {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is MethodDeclaration || cur is LambdaExpr || cur is ClassOrInterfaceDeclaration || cur is ObjectCreationExpr) {
                return cur
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    fun generated(project: Path): Map<Path, String> {
        val emitSpawnerData = usedSpawnerData
        val emitWeightedRandomList = usedWeightedRandomList || emitSpawnerData
        val emitWeightedEntry = usedWeightedEntry || emitWeightedRandomList
        val emitWeight = usedWeight || emitWeightedEntry
        val emitLazyLoadedValue = usedLazyLoadedValue

        if (!emitWeight && !emitLazyLoadedValue) return emptyMap()
        val basePkg = pkg(project)
        val out = linkedMapOf<Path, String>()

        fun emit(simple: String) {
            val fqn = utilName(project, simple)
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$simple.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", basePkg)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] = template
        }

        if (emitWeight) emit("LegacyWeight")
        if (emitWeightedEntry) emit("LegacyWeightedEntry")
        if (emitWeightedRandomList) emit("LegacyWeightedRandomList")
        if (emitSpawnerData) emit("LegacySpawnerData")
        if (emitLazyLoadedValue) emit("LegacyLazyLoadedValue")

        return out
    }

    companion object {
        private const val SIMPLE_LIST = "net.minecraft.util.random.SimpleWeightedRandomList"
        private const val TARGET_LIST = "net.minecraft.util.random.WeightedList"
        private const val WEIGHT = "net.minecraft.util.random.Weight"
        private const val WEIGHTED_ENTRY = "net.minecraft.util.random.WeightedEntry"
        private const val WEIGHTED_RANDOM_LIST = "net.minecraft.util.random.WeightedRandomList"
        private const val SPAWNER_DATA = "net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData"
        private const val MOB_SPAWN_BUILDER = "net.minecraft.world.level.biome.MobSpawnSettings.Builder"
        private const val NEO_MOB_SPAWN_BUILDER = "net.neoforged.neoforge.common.world.MobSpawnSettingsBuilder"
        private const val STRUCTURE_SPAWN_OVERRIDE = "net.minecraft.world.level.levelgen.structure.StructureSpawnOverride"
        private const val STRUCTURE_SPAWN_OVERRIDE_BUILDER = "net.neoforged.neoforge.common.world.StructureSettingsBuilder.StructureSpawnOverrideBuilder"
        private const val CHUNK_GENERATOR = "net.minecraft.world.level.chunk.ChunkGenerator"
        private const val LAZY_LOADED_VALUE = "net.minecraft.util.LazyLoadedValue"

        val names: List<String> = listOf(
            "SimpleWeightedRandomList",
            "WeightedRandomList",
            "WeightedEntry",
            "Weight",
            "SpawnerData",
            "LazyLoadedValue",
            "getSpawner"
        )
    }
}
