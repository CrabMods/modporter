package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Migrates 1.21.1 -> 26.1.2 loot serialization contracts, `FeatureUtils` patch helpers, `Toast` rendering,
 * `RuleBasedBlockStateProvider`, `HugeMushroomFeatureConfiguration`, `forceDirt()`, and `WorldGenLevel` narrowing.
 */
internal class Neo2612LootAndWorldgenContracts {
    private var usedFeatureUtils = false
    private var usedToast = false

    private fun featureUtilsFqn(project: Path) =
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.worldgen.LegacyFeatureUtils"

    private fun toastFqn(project: Path) =
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.LegacyToast"

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val skipped: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
        val typeEdits = mutableListOf<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>()

        planFeatureUtils(project, unit, types, actions)
        planToasts(project, unit, types, actions)
        planLootTypes(unit, types, skipped, typeEdits, actions)
        planRuleBasedProviders(unit, types, skipped, typeEdits, actions)
        planSnowyAndLootContextContracts(unit, types, skipped, typeEdits, actions)
        actions += Neo2612SafeTypeRewriter.planTypeReplacements(unit, typeEdits)
        planValueProviders(unit, types, actions)
        planTreeAndMushroomConfigs(unit, types, actions)
        planWorldGenLevelNarrowing(unit, types, actions)

        return actions
    }

    private fun planFeatureUtils(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val helperFqn = featureUtilsFqn(project)
        val staticImports = unit.imports.filter {
            it.isStatic && (it.nameAsString.startsWith("$FEATURE_UTILS.") || it.nameAsString == FEATURE_UTILS)
        }
        for (imp in staticImports) {
            if (imp.nameAsString.endsWith(".simplePatchConfiguration") ||
                imp.nameAsString.endsWith(".simpleRandomPatchConfiguration") ||
                imp.isAsterisk
            ) {
                actions += imp to { imp.remove() }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val validArity = when (name) {
                "simplePatchConfiguration" -> call.arguments.size in 2..4
                "simpleRandomPatchConfiguration" -> call.arguments.size == 2
                else -> false
            }
            if (!validArity) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != FEATURE_UTILS || !resolved.isStatic) continue
            require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                "LegacyFeatureUtils package `com` is shadowed near: $call"
            }
            usedFeatureUtils = true
            actions += call to { call.setScope(StaticJavaParser.parseExpression(helperFqn)) }
        }
    }

    private fun planToasts(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val helperFqn = toastFqn(project)
        val candidates = unit.findAll(ClassOrInterfaceDeclaration::class.java)
            .filter { !it.isInterface && !it.isAbstract }
            .map { it as TypeDeclaration<*> to it.implementedTypes } +
            unit.findAll(RecordDeclaration::class.java)
                .map { it as TypeDeclaration<*> to it.implementedTypes }

        for ((type, implemented) in candidates) {
            val toastImpl = implemented.firstOrNull { cit ->
                cit.nameAsString == "Toast" &&
                    runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() == TOAST
            } ?: continue
            val hasRender = type.getMethodsByName("render").any { m ->
                !m.isStatic && m.parameters.size == 3 &&
                    runCatching { m.getParameter(0).type.resolve().describe() }.getOrNull() == GUI_GRAPHICS &&
                    runCatching { m.getParameter(1).type.resolve().describe() }.getOrNull() == TOAST_COMPONENT &&
                    m.getParameter(2).typeAsString == "long"
            }
            if (!hasRender) continue
            require(!JavaParserFactory.getContext(type, types).solveSymbol("com").isSolved) {
                "LegacyToast package `com` is shadowed near: ${type.nameAsString}"
            }
            usedToast = true
            val useSimple = Neo2612SafeTypeRewriter.canImportSimpleName(unit, "LegacyToast", helperFqn)
            val targetName = if (useSimple) "LegacyToast" else helperFqn
            actions += Neo2612SafeTypeRewriter.planTypeReplacements(
                unit,
                listOf(toastImpl to { _ -> StaticJavaParser.parseClassOrInterfaceType(targetName) })
            )
            if (useSimple) {
                actions += unit to {
                    if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == helperFqn }) {
                        unit.addImport(helperFqn)
                    }
                }
            }
        }
    }

    private fun planLootTypes(
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        typeEdits: MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        for (imp in unit.imports) {
            if (imp.nameAsString == LOOT_CONDITION_TYPE || imp.nameAsString == LOOT_FUNCTION_TYPE) {
                actions += imp to { imp.remove() }
            }
        }

        // new LootItemConditionType(codec) / new LootItemFunctionType<>(codec) -> codec
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 1 || creation.anonymousClassBody.isPresent) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn != LOOT_CONDITION_TYPE && createdFqn != LOOT_FUNCTION_TYPE) continue
            val codecArg = creation.getArgument(0)
            skipped += creation.type
            creation.type.findAll(Node::class.java).forEach { skipped += it }
            actions += creation to { creation.replace(codecArg.clone()) }
        }

        // Class/record LootItemCondition#getType() and LootItemFunction#getType() -> codec()
        val typeDecls = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface }
            .map { it as TypeDeclaration<*> } + unit.findAll(RecordDeclaration::class.java)
        for (decl in typeDecls) {
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            val isCond = isSubtype(resolved, LOOT_CONDITION)
            val isFunc = isSubtype(resolved, LOOT_FUNCTION)
            val isCondFunc = isSubtype(resolved, LOOT_CONDITIONAL_FUNCTION)
            if (!isCond && !isFunc) continue

            for (method in decl.getMethodsByName("getType")) {
                if (method.isStatic || method.parameters.isNotEmpty()) continue
                val retType = method.type
                val retFqn = runCatching { retType.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
                if (isCond && retFqn == LOOT_CONDITION_TYPE) {
                    skipped += retType
                    retType.findAll(Node::class.java).forEach { skipped += it }
                    actions += method to {
                        method.setName("codec")
                        method.setType(StaticJavaParser.parseType("$MAP_CODEC<? extends $LOOT_CONDITION>"))
                    }
                } else if (isFunc && retFqn == LOOT_FUNCTION_TYPE) {
                    val targetRet = functionMapCodecType(retType as? ClassOrInterfaceType, isCondFunc)
                    skipped += retType
                    retType.findAll(Node::class.java).forEach { skipped += it }
                    actions += method to {
                        method.setName("codec")
                        method.setType(StaticJavaParser.parseType(targetRet))
                    }
                }
            }
        }

        // Caller sites: condOrFunc.getType() -> .codec()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getType" || call.arguments.isNotEmpty()) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            if (owner == LOOT_CONDITION || owner == LOOT_FUNCTION || owner == LOOT_CONDITIONAL_FUNCTION) {
                actions += call to { call.setName("codec") }
            }
        }

        // DeferredRegister<LootItemConditionType>, DeferredHolder<LootItemConditionType, LootItemConditionType>, etc.
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            when (fqn) {
                LOOT_CONDITION_TYPE -> {
                    cit.findAll(Node::class.java).forEach { skipped += it }
                    typeEdits += cit to { _ -> StaticJavaParser.parseType("$MAP_CODEC<? extends $LOOT_CONDITION>") }
                }
                LOOT_FUNCTION_TYPE -> {
                    cit.findAll(Node::class.java).forEach { skipped += it }
                    typeEdits += cit to { cloned ->
                        StaticJavaParser.parseType(functionMapCodecType(cloned, isConditionalBase = false))
                    }
                }
            }
        }
    }

    private fun functionMapCodecType(typeNode: ClassOrInterfaceType?, isConditionalBase: Boolean): String {
        val typeArg = typeNode?.typeArguments?.orElse(null)?.singleOrNull()
        val defaultBound = if (isConditionalBase) LOOT_CONDITIONAL_FUNCTION else LOOT_FUNCTION
        return if (typeArg != null && typeArg !is WildcardType) {
            "$MAP_CODEC<$typeArg>"
        } else {
            "$MAP_CODEC<? extends $defaultBound>"
        }
    }

    private fun planRuleBasedProviders(
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        typeEdits: MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        for (imp in unit.imports) {
            if (imp.nameAsString == RULE_BASED_OLD || imp.nameAsString.startsWith("$RULE_BASED_OLD.")) {
                actions += imp to { imp.setName(imp.nameAsString.replace(RULE_BASED_OLD, RULE_BASED_NEW)) }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "simple" || call.arguments.size != 1) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != RULE_BASED_OLD || !resolved.isStatic) continue
            val arg = call.getArgument(0)
            val argType = runCatching { Neo2612Resolution.type(arg, types) }.getOrNull()
            val isProvider = argType != null && argType.isReferenceType && argType.asReferenceType().let {
                it.qualifiedName == BLOCK_STATE_PROVIDER || it.allAncestors.any { anc -> anc.qualifiedName == BLOCK_STATE_PROVIDER }
            }
            call.scope.ifPresent { it.findAll(Node::class.java).forEach { n -> skipped += n } }
            actions += call to {
                val fallbackExpr = if (isProvider) {
                    arg.clone()
                } else {
                    MethodCallExpr(StaticJavaParser.parseExpression(BLOCK_STATE_PROVIDER), "simple", NodeList(arg.clone()))
                }
                val emptyList = StaticJavaParser.parseExpression<Expression>("java.util.List.of()")
                val replacement = ObjectCreationExpr(
                    null,
                    StaticJavaParser.parseClassOrInterfaceType(RULE_BASED_NEW),
                    NodeList(fallbackExpr, emptyList)
                )
                call.replace(replacement)
            }
        }

        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn == RULE_BASED_OLD) {
                typeEdits += cit to { _ -> StaticJavaParser.parseClassOrInterfaceType(RULE_BASED_NEW) }
            }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access in skipped) continue
            val solved = runCatching { JavaParserFactory.getContext(access, types).solveType(access.toString()) }.getOrNull()
            if (solved != null && solved.isSolved && solved.correspondingDeclaration.qualifiedName == RULE_BASED_OLD) {
                actions += access to { access.replace(StaticJavaParser.parseExpression(RULE_BASED_NEW)) }
            }
        }
        for (nameExpr in unit.findAll(NameExpr::class.java)) {
            if (nameExpr in skipped) continue
            val parent = nameExpr.parentNode.orElse(null)
            if (parent !is FieldAccessExpr && parent !is MethodCallExpr) continue
            val solved = runCatching { JavaParserFactory.getContext(nameExpr, types).solveType(nameExpr.nameAsString) }.getOrNull()
            if (solved != null && solved.isSolved && solved.correspondingDeclaration.qualifiedName == RULE_BASED_OLD) {
                actions += nameExpr to { nameExpr.replace(StaticJavaParser.parseExpression(RULE_BASED_NEW)) }
            }
        }
    }

    private fun planValueProviders(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val codecOwners = mapOf(INT_PROVIDER to INT_PROVIDERS, FLOAT_PROVIDER to FLOAT_PROVIDERS)
        fun isCodec(owner: String, name: String) = name == "CODEC" ||
            owner == INT_PROVIDER && name in setOf("NON_NEGATIVE_CODEC", "POSITIVE_CODEC")
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (!field.nameAsString.endsWith("CODEC")) continue
            val source = runCatching { field.resolve().asField() }.getOrNull() ?: continue
            val owner = source.declaringType().qualifiedName
            val destination = codecOwners[owner] ?: continue
            if (!source.isStatic || !isCodec(owner, field.nameAsString)) continue
            // Do not discard an expression which might itself have observable effects.
            if (field.scope.toString() !in setOf(owner, owner.substringAfterLast('.'))) continue
            actions += field to { field.setScope(StaticJavaParser.parseExpression(destination)) }
        }
        for (imp in unit.imports.filter { it.isStatic && !it.isAsterisk }) {
            val owner = imp.nameAsString.substringBeforeLast('.')
            val name = imp.nameAsString.substringAfterLast('.')
            val destination = codecOwners[owner] ?: continue
            if (isCodec(owner, name)) actions += imp to { imp.setName("$destination.$name") }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            when (name) {
                "codec" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic) continue
                    val target = when (resolved.declaringType().qualifiedName) {
                        INT_PROVIDER -> INT_PROVIDERS
                        FLOAT_PROVIDER -> FLOAT_PROVIDERS
                        else -> null
                    } ?: continue
                    actions += call to { call.setScope(StaticJavaParser.parseExpression(target)) }
                }
                "getMinValue", "getMaxValue" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val decl = resolved.declaringType()
                    val isFloat = isSubtype(decl, FLOAT_PROVIDER)
                    val isInt = !isFloat && isSubtype(decl, INT_PROVIDER)
                    if (!isFloat && !isInt) continue
                    val replacement = when {
                        isFloat && name == "getMinValue" -> "min"
                        isFloat -> "max"
                        name == "getMinValue" -> "minInclusive"
                        else -> "maxInclusive"
                    }
                    actions += call to { call.setName(replacement) }
                }
            }
        }
    }

    private fun planSnowyAndLootContextContracts(
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        typeEdits: MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val renamedTypes = mapOf(
            SNOWY_DIRT_BLOCK to SNOWY_BLOCK,
            SPREADING_SNOWY_DIRT_BLOCK to SPREADING_SNOWY_BLOCK,
            LOOT_CONTEXT_PARAM to CONTEXT_KEY
        )
        for (imp in unit.imports) {
            renamedTypes[imp.nameAsString]?.let { replacement ->
                actions += imp to { imp.setName(replacement) }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            val replacement = renamedTypes[fqn] ?: continue
            typeEdits += cit to { cloned ->
                val next = StaticJavaParser.parseClassOrInterfaceType(replacement)
                cloned.typeArguments.ifPresent { args -> next.setTypeArguments(args) }
                next
            }
        }
        // Static references such as SnowyDirtBlock.SNOWY or DataComponentPredicate.Builder
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access in skipped) continue
            val solved = runCatching { JavaParserFactory.getContext(access, types).solveType(access.toString()) }.getOrNull()
            val target = solved?.takeIf { it.isSolved }?.correspondingDeclaration?.qualifiedName?.let { renamedTypes[it] } ?: continue
            actions += access to { access.replace(StaticJavaParser.parseExpression(target)) }
        }
        for (nameExpr in unit.findAll(NameExpr::class.java)) {
            if (nameExpr in skipped) continue
            val parent = nameExpr.parentNode.orElse(null)
            if (parent !is FieldAccessExpr && parent !is MethodCallExpr) continue
            val solved = runCatching { JavaParserFactory.getContext(nameExpr, types).solveType(nameExpr.nameAsString) }.getOrNull()
            val target = solved?.takeIf { it.isSolved }?.correspondingDeclaration?.qualifiedName?.let { renamedTypes[it] } ?: continue
            val isImported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in renamedTypes }
            actions += nameExpr to {
                nameExpr.replace(StaticJavaParser.parseExpression(if (isImported) target.substringAfterLast('.') else target))
            }
        }
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val isSpreading = decl.extendedTypes.any {
                runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == SPREADING_SNOWY_DIRT_BLOCK
            }
            if (!isSpreading) continue
            for (ctor in decl.constructors) {
                val inv = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                if (!inv.isThis && inv.arguments.size == 1) {
                    actions += inv to {
                        inv.addArgument(StaticJavaParser.parseExpression("net.minecraft.world.level.block.Blocks.DIRT.builtInRegistryHolder().key()"))
                    }
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "getParam", "getParamOrNull", "hasParam" -> {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val owner = resolved.declaringType().qualifiedName
                    if (owner == LOOT_CONTEXT) {
                        val renamed = when (call.nameAsString) {
                            "getParam" -> "getParameter"
                            "getParamOrNull" -> "getOptionalParameter"
                            else -> "hasParameter"
                        }
                        actions += call to { call.setName(renamed) }
                    } else if (call.nameAsString == "getParam" && call.arguments.isEmpty() && owner == LOOT_ENTITY_TARGET) {
                        actions += call to { call.setName("contextParam") }
                    }
                }
                "copyComponents" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != COPY_COMPONENTS_FUNCTION || !resolved.isStatic) continue
                    val argText = call.getArgument(0).toString()
                    if (argText.endsWith("BLOCK_ENTITY")) {
                        actions += call to {
                            call.setName("copyComponentsFromBlockEntity")
                            call.setArgument(0, StaticJavaParser.parseExpression("$LOOT_CONTEXT_PARAMS.BLOCK_ENTITY"))
                        }
                    } else if (argText.endsWith("THIS") || argText.endsWith("ENTITY")) {
                        actions += call to {
                            call.setName("copyComponentsFromEntity")
                            call.setArgument(0, StaticJavaParser.parseExpression("$LOOT_CONTEXT_PARAMS.THIS_ENTITY"))
                        }
                    }
                }
                "createShearsOnlyDrop" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (scope is ThisExpr || scope is SuperExpr) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != BLOCK_LOOT_SUB_PROVIDER) continue
                    val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val encType = runCatching { enclosing.resolve() }.getOrNull() ?: continue
                    if (!isSubtype(encType, BLOCK_LOOT_SUB_PROVIDER)) continue
                    actions += call to { call.setScope(ThisExpr()) }
                }
                "lootTableReference" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != NESTED_LOOT_TABLE || !resolved.isStatic) continue
                    val arg = call.getArgument(0)
                    val isEmptyTable = (arg is FieldAccessExpr && arg.nameAsString == "EMPTY" &&
                        runCatching { Neo2612Resolution.type(arg.scope, types) }.getOrNull()?.let { false } == false) &&
                        runCatching {
                            val f = if (arg is FieldAccessExpr) arg.resolve() else (arg as? NameExpr)?.resolve()
                            f != null && f.isField && f.asField().declaringType().qualifiedName == BUILT_IN_LOOT_TABLES
                        }.getOrDefault(false) ||
                        (arg is NameExpr && arg.nameAsString == "EMPTY" && runCatching {
                            arg.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName == BUILT_IN_LOOT_TABLES
                        }.getOrDefault(false))
                    if (isEmptyTable) {
                        actions += call to { call.replace(StaticJavaParser.parseExpression("$EMPTY_LOOT_ITEM.emptyItem()")) }
                    }
                }
            }
        }
        // Any remaining direct reads of BuiltInLootTables.EMPTY
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "EMPTY") continue
            val f = runCatching { access.resolve() }.getOrNull() ?: continue
            if (!f.isField || f.asField().declaringType().qualifiedName != BUILT_IN_LOOT_TABLES) continue
            val parentCall = access.parentNode.orElse(null) as? MethodCallExpr
            if (parentCall != null && parentCall.nameAsString == "lootTableReference" && parentCall.arguments.size == 1 && parentCall.getArgument(0) === access) continue
            actions += access to {
                access.replace(StaticJavaParser.parseExpression(
                    "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LOOT_TABLE, net.minecraft.resources.Identifier.withDefaultNamespace(\"empty\"))"
                ))
            }
        }
    }

    private fun planTreeAndMushroomConfigs(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        // TreeConfiguration.TreeConfigurationBuilder#forceDirt() -> belowTrunkProvider(BlockStateProvider.simple(Blocks.DIRT))
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "forceDirt" || call.arguments.isNotEmpty()) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != TREE_CONFIG_BUILDER) continue
            actions += call to {
                call.setName("belowTrunkProvider")
                call.addArgument(StaticJavaParser.parseExpression("$BLOCK_STATE_PROVIDER.simple(net.minecraft.world.level.block.Blocks.DIRT)"))
            }
        }

        // TreeConfiguration 10-arg subclass super(...) -> 9-arg (dirtProvider moves to index 8 as belowTrunkProvider)
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val resolved = runCatching { cls.resolve() }.getOrNull() ?: continue
            if (!isSubtype(resolved, "net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration")) continue
            for (ctor in cls.constructors) {
                val inv = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                if (inv.isThis || inv.arguments.size != 10) continue
                val dirtExpr = inv.getArgument(5)
                val forceDirtExpr = inv.getArgument(9)
                val simpleDirt = dirtExpr is NameExpr
                val belowTrunkText = when {
                    forceDirtExpr.isBooleanLiteralExpr && forceDirtExpr.asBooleanLiteralExpr().value -> dirtExpr.toString()
                    forceDirtExpr.isBooleanLiteralExpr -> "net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedStateProvider.ifTrueThenProvide(" +
                        "net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration.CAN_PLACE_BELOW_OVERWORLD_TRUNKS, $dirtExpr)"
                    simpleDirt -> "(($forceDirtExpr) ? $dirtExpr : net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedStateProvider.ifTrueThenProvide(" +
                        "net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration.CAN_PLACE_BELOW_OVERWORLD_TRUNKS, $dirtExpr))"
                    else -> continue
                }
                actions += inv to {
                    val belowTrunk = StaticJavaParser.parseExpression<Expression>(belowTrunkText)
                    val newArgs = NodeList<Expression>(
                        inv.getArgument(0).clone(),
                        inv.getArgument(1).clone(),
                        inv.getArgument(2).clone(),
                        inv.getArgument(3).clone(),
                        inv.getArgument(4).clone(),
                        inv.getArgument(6).clone(),
                        inv.getArgument(7).clone(),
                        inv.getArgument(8).clone(),
                        belowTrunk
                    )
                    inv.setArguments(newArgs)
                }
            }
        }

        // 3-arg new HugeMushroomFeatureConfiguration(cap, stem, radius) -> add default canPlaceOn predicate
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 3) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn != HUGE_MUSHROOM_CONFIG) continue
            actions += creation to {
                creation.addArgument(
                    StaticJavaParser.parseExpression(
                        "$BLOCK_PREDICATE.anyOf($BLOCK_PREDICATE.matchesTag($BLOCK_TAGS.DIRT), $BLOCK_PREDICATE.matchesTag($BLOCK_TAGS.HUGE_BROWN_MUSHROOM_CAN_PLACE_ON))"
                    )
                )
            }
        }
    }

    private fun planWorldGenLevelNarrowing(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val narrowedParams: MutableSet<Parameter> = Collections.newSetFromMap(IdentityHashMap())
        val narrowedVars: MutableSet<VariableDeclarator> = Collections.newSetFromMap(IdentityHashMap())
        val narrowedClasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { decl ->
            if (decl.isInterface) return@filter false
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: return@filter false
            isSubtype(resolved, TRUNK_PLACER) ||
                isSubtype(resolved, FOLIAGE_PLACER) ||
                isSubtype(resolved, ABSTRACT_HUGE_MUSHROOM) ||
                isSubtype(resolved, FEATURE) ||
                isSubtype(resolved, TREE_DECORATOR) ||
                isSubtype(resolved, BLOCK_STATE_PROVIDER)
        }

        for (decl in narrowedClasses) {
            val resolved = decl.resolve()
            val isTrunk = isSubtype(resolved, TRUNK_PLACER)
            val isFoliage = isSubtype(resolved, FOLIAGE_PLACER)
            val isMushroom = isSubtype(resolved, ABSTRACT_HUGE_MUSHROOM)
            val isProvider = isSubtype(resolved, BLOCK_STATE_PROVIDER)

            for (method in decl.methods) {
                if (method.isStatic) continue
                val param0 = method.parameters.firstOrNull()
                val param0Type = param0?.let { runCatching { it.type.resolve().describe() }.getOrNull() }
                if (isTrunk && method.nameAsString == "placeTrunk" && method.parameters.size == 6 && param0Type == LEVEL_SIMULATED_READER) {
                    narrowedParams += param0!!
                    actions += param0 to { param0.setType(StaticJavaParser.parseType(WORLD_GEN_LEVEL)) }
                } else if (isFoliage && method.nameAsString == "createFoliage" && method.parameters.size in 8..9 && param0Type == LEVEL_SIMULATED_READER) {
                    narrowedParams += param0!!
                    actions += param0 to { param0.setType(StaticJavaParser.parseType(WORLD_GEN_LEVEL)) }
                } else if (isMushroom && param0Type == LEVEL_ACCESSOR && (
                        (method.nameAsString == "placeTrunk" && method.parameters.size == 6) ||
                            (method.nameAsString == "isValidPosition" && method.parameters.size == 5) ||
                            (method.nameAsString == "makeCap" && method.parameters.size == 6)
                        )
                ) {
                    narrowedParams += param0!!
                    actions += param0 to { param0.setType(StaticJavaParser.parseType(WORLD_GEN_LEVEL)) }
                } else if (isProvider && method.nameAsString == "getState" && method.parameters.size == 2 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == RANDOM_SOURCE &&
                    runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull() == BLOCK_POS
                ) {
                    val levelParamName = uniqueName(usedNames(method), "modporterLevel")
                    actions += method to {
                        val levelParam = Parameter(StaticJavaParser.parseType(WORLD_GEN_LEVEL), levelParamName)
                        method.parameters.addFirst(levelParam)
                        method.body.ifPresent { body ->
                            for (superCall in body.findAll(MethodCallExpr::class.java)) {
                                if (superCall.nameAsString == "getState" && superCall.arguments.size == 2 && superCall.scope.orElse(null) is SuperExpr) {
                                    superCall.arguments.addFirst(NameExpr(levelParamName))
                                }
                            }
                        }
                    }
                }
            }

            // Local LevelSimulatedReader / LevelAccessor variables initialized from WorldGenLevel-producing contexts
            // (e.g., TreeDecorator.Context#level() or FeaturePlaceContext#level()) become WorldGenLevel.
            for (varDecl in decl.findAll(VariableDeclarator::class.java)) {
                val varType = runCatching { varDecl.type.resolve().describe() }.getOrNull()
                if (varType != LEVEL_SIMULATED_READER && varType != LEVEL_ACCESSOR) continue
                val init = varDecl.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "level" || init.arguments.isNotEmpty() || init.scope.isEmpty) continue
                val scopeOwner = runCatching { Neo2612Resolution.type(init.scope.get(), types)?.describe() }.getOrNull() ?: continue
                if (scopeOwner == FEATURE_PLACE_CONTEXT || scopeOwner == TREE_DECORATOR_CONTEXT) {
                    narrowedVars += varDecl
                    actions += varDecl to { varDecl.setType(StaticJavaParser.parseType(WORLD_GEN_LEVEL)) }
                }
            }

            // Fixed-point propagation for helper methods inside this class whose body passes LevelSimulatedReader/LevelAccessor
            // to APIs that now require WorldGenLevel (placeLog, isFree, placeTrunk, createFoliage, placeLeavesRow, makeCap, isValidPosition, getState).
            var changed = true
            while (changed) {
                changed = false
                for (method in decl.methods) {
                    if (method.isStatic) continue
                    val body = method.body.orElse(null) ?: continue
                    val canNarrowMethod = method.isPrivate || allCallsInUnitPassWorldGen(unit, decl, method, narrowedParams, narrowedVars, types)
                    if (!canNarrowMethod) continue
                    for (param in method.parameters) {
                        if (param in narrowedParams) continue
                        val pType = runCatching { param.type.resolve().describe() }.getOrNull()
                        if (pType != LEVEL_SIMULATED_READER && pType != LEVEL_ACCESSOR) continue
                        if (paramNeedsWorldGenLevel(method, body, param, narrowedParams, narrowedVars, types)) {
                            narrowedParams += param
                            actions += param to { param.setType(StaticJavaParser.parseType(WORLD_GEN_LEVEL)) }
                            changed = true
                        }
                    }
                }
            }
        }

        // Fixed-point threading for private/same-unit helper methods that call 2-arg BlockStateProvider#getState(RandomSource, BlockPos)
        // or call another threaded private helper, when they lack a WorldGenLevel parameter and every call in the unit supplies one.
        val threadedPrivateMethods = linkedMapOf<MethodDeclaration, String>()
        var threadChanged = true
        while (threadChanged) {
            threadChanged = false
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (!method.isPrivate || method in threadedPrivateMethods) continue
                val body = method.body.orElse(null) ?: continue
                if (hasOwnWorldGenLevel(method, narrowedParams)) continue
                val needsThreading = body.findAll(MethodCallExpr::class.java).any { c ->
                    (c.nameAsString == "getState" && c.arguments.size == 2 && c.scope.orElse(null) !is SuperExpr &&
                        runCatching { Neo2612Resolution.method(c, types) }.getOrNull()?.declaringType()?.let { isSubtype(it, BLOCK_STATE_PROVIDER) } == true &&
                        findWorldGenLevelExpression(c, narrowedParams, narrowedVars, types, allowFallback = false) == null) ||
                        threadedPrivateMethods.keys.any { target ->
                            c.nameAsString == target.nameAsString && c.arguments.size == target.parameters.size &&
                                runCatching { Neo2612Resolution.method(c, types).toAst().orElse(null) === target }.getOrDefault(false) &&
                                findWorldGenLevelExpression(c, narrowedParams, narrowedVars, types, allowFallback = false) == null
                        }
                }
                if (!needsThreading) continue
                val enclosing = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val ownerFqn = runCatching { enclosing.resolve().qualifiedName }.getOrNull() ?: continue
                val calls = unit.findAll(MethodCallExpr::class.java).filter { c ->
                    c.nameAsString == method.nameAsString && c.arguments.size == method.parameters.size &&
                        runCatching {
                            val r = Neo2612Resolution.method(c, types)
                            r.declaringType().qualifiedName == ownerFqn && r.toAst().orElse(null) === method
                        }.getOrDefault(false)
                }
                if (calls.isEmpty()) continue
                val resolvedCalls = mutableListOf<Pair<MethodCallExpr, Expression>>()
                var allOk = true
                for (c in calls) {
                    val callerMethod = c.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val callerParamName = callerMethod?.let { threadedPrivateMethods[it] }
                    val expr = if (callerParamName != null) {
                        NameExpr(callerParamName)
                    } else {
                        findWorldGenLevelExpression(c, narrowedParams, narrowedVars, types, allowFallback = true)
                    }
                    if (expr == null) {
                        allOk = false
                        break
                    }
                    resolvedCalls += c to expr
                }
                if (!allOk) continue
                val pname = uniqueName(usedNames(method), "modporterWgl")
                threadedPrivateMethods[method] = pname
                val wglParam = Parameter(StaticJavaParser.parseType(WORLD_GEN_LEVEL), pname)
                narrowedParams += wglParam
                actions += method to {
                    method.parameters.addFirst(Parameter(StaticJavaParser.parseType(WORLD_GEN_LEVEL), pname))
                }
                for ((c, expr) in resolvedCalls) {
                    actions += c to { c.arguments.addFirst(expr.clone()) }
                }
                threadChanged = true
            }
        }

        // Rewrite 2-arg BlockStateProvider#getState(RandomSource, BlockPos) -> getState(worldGenLevel, random, pos)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getState" || call.arguments.size != 2) continue
            if (call.scope.orElse(null) is SuperExpr) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!isSubtype(resolved.declaringType(), BLOCK_STATE_PROVIDER)) continue
            val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val threadedParamName = enclosingMethod?.let { threadedPrivateMethods[it] }
            val levelExpr = if (threadedParamName != null) {
                NameExpr(threadedParamName)
            } else {
                findWorldGenLevelExpression(call, narrowedParams, narrowedVars, types, allowFallback = true)
            } ?: continue
            actions += call to { call.arguments.addFirst(levelExpr) }
        }
    }

    private fun hasOwnWorldGenLevel(method: MethodDeclaration, narrowedParams: Set<Parameter>): Boolean {
        for (p in method.parameters) {
            if (p in narrowedParams) return true
            val pType = runCatching { p.type.resolve() }.getOrNull() ?: continue
            if (pType.isReferenceType && pType.asReferenceType().let {
                    it.qualifiedName == WORLD_GEN_LEVEL || it.allAncestors.any { anc -> anc.qualifiedName == WORLD_GEN_LEVEL }
                }
            ) return true
        }
        return false
    }

    private fun allCallsInUnitPassWorldGen(
        unit: CompilationUnit,
        owner: ClassOrInterfaceDeclaration,
        method: MethodDeclaration,
        narrowedParams: Set<Parameter>,
        narrowedVars: Set<VariableDeclarator>,
        types: TypeSolver
    ): Boolean {
        val targetDecl = runCatching { method.resolve() }.getOrNull() ?: return false
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != method.nameAsString || call.arguments.size != method.parameters.size) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != owner.resolve().qualifiedName) continue
            if (resolved.name != targetDecl.name) continue
            for (idx in method.parameters.indices) {
                val p = method.getParameter(idx)
                val pType = runCatching { p.type.resolve().describe() }.getOrNull()
                if (pType != LEVEL_SIMULATED_READER && pType != LEVEL_ACCESSOR) continue
                val arg = call.getArgument(idx)
                if (!isWorldGenExpr(arg, narrowedParams, narrowedVars, types)) return false
            }
        }
        return true
    }

    private fun isWorldGenExpr(
        expr: Expression,
        narrowedParams: Set<Parameter>,
        narrowedVars: Set<VariableDeclarator>,
        types: TypeSolver
    ): Boolean {
        if (expr is NameExpr) {
            val decl = runCatching { expr.resolve().toAst().orElse(null) }.getOrNull()
            if ((decl is Parameter && decl in narrowedParams) || (decl is VariableDeclarator && decl in narrowedVars)) return true
        }
        val t = runCatching { Neo2612Resolution.type(expr, types) }.getOrNull() ?: return false
        return t.isReferenceType && t.asReferenceType().let {
            it.qualifiedName == WORLD_GEN_LEVEL || it.allAncestors.any { anc -> anc.qualifiedName == WORLD_GEN_LEVEL }
        }
    }

    private fun paramNeedsWorldGenLevel(
        method: MethodDeclaration,
        body: BlockStmt,
        param: Parameter,
        narrowedParams: Set<Parameter>,
        narrowedVars: Set<VariableDeclarator>,
        types: TypeSolver
    ): Boolean {
        val callsNeedingWorldGen = setOf(
            "placeLog", "isFree", "placeTrunk", "createFoliage",
            "placeLeavesRow", "placeLeavesRowWithHangingLeavesBelow", "makeCap", "isValidPosition"
        )
        for (call in body.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name == "getState" && call.arguments.size == 2) {
                val m = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (m != null && isSubtype(m.declaringType(), BLOCK_STATE_PROVIDER) &&
                    findWorldGenLevelExpression(call, narrowedParams + param, narrowedVars, types, allowFallback = false) != null) {
                    return true
                }
            }
            if (name in callsNeedingWorldGen && call.arguments.isNotEmpty()) {
                val arg0 = call.getArgument(0)
                if (arg0 is NameExpr && arg0.nameAsString == param.nameAsString) {
                    val m = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val owner = m.declaringType().qualifiedName
                    if (owner == TRUNK_PLACER || owner == FOLIAGE_PLACER || owner == ABSTRACT_HUGE_MUSHROOM ||
                        isSubtype(m.declaringType(), TRUNK_PLACER) ||
                        isSubtype(m.declaringType(), FOLIAGE_PLACER) ||
                        isSubtype(m.declaringType(), ABSTRACT_HUGE_MUSHROOM)
                    ) {
                        return true
                    }
                }
            }
            for ((idx, arg) in call.arguments.withIndex()) {
                if (arg is NameExpr && arg.nameAsString == param.nameAsString) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val targetNode = resolved.toAst().orElse(null) as? MethodDeclaration ?: continue
                    if (idx < targetNode.parameters.size && targetNode.getParameter(idx) in narrowedParams && targetNode !== method) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun findWorldGenLevelExpression(
        call: MethodCallExpr,
        narrowedParams: Set<Parameter>,
        narrowedVars: Set<VariableDeclarator>,
        types: TypeSolver,
        allowFallback: Boolean = false
    ): Expression? {
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        for (param in enclosing.parameters) {
            if (param in narrowedParams) return NameExpr(param.nameAsString)
            val pType = runCatching { param.type.resolve() }.getOrNull() ?: continue
            if (pType.isReferenceType && pType.asReferenceType().let {
                    it.qualifiedName == WORLD_GEN_LEVEL || it.allAncestors.any { anc -> anc.qualifiedName == WORLD_GEN_LEVEL }
                }
            ) {
                return NameExpr(param.nameAsString)
            }
        }
        for (param in enclosing.parameters) {
            val fqn = runCatching { param.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn == FEATURE_PLACE_CONTEXT || fqn == TREE_DECORATOR_CONTEXT) {
                return MethodCallExpr(NameExpr(param.nameAsString), "level")
            }
        }
        val line = call.begin.map { it.line }.orElse(Int.MAX_VALUE)
        for (varDecl in enclosing.findAll(VariableDeclarator::class.java)) {
            if (varDecl.begin.map { it.line }.orElse(Int.MAX_VALUE) >= line) continue
            if (varDecl in narrowedVars) return NameExpr(varDecl.nameAsString)
            val t = runCatching { varDecl.type.resolve() }.getOrNull() ?: continue
            if (t.isReferenceType && t.asReferenceType().let {
                    it.qualifiedName == WORLD_GEN_LEVEL || it.allAncestors.any { anc -> anc.qualifiedName == WORLD_GEN_LEVEL }
                }
            ) {
                return NameExpr(varDecl.nameAsString)
            }
        }
        if (allowFallback) {
            for (param in enclosing.parameters) {
                val pType = runCatching { param.type.resolve().describe() }.getOrNull() ?: continue
                if (pType == LEVEL_SIMULATED_READER || pType == LEVEL_ACCESSOR) {
                    return StaticJavaParser.parseExpression("(${param.nameAsString} instanceof $WORLD_GEN_LEVEL ? ($WORLD_GEN_LEVEL) ${param.nameAsString} : null)")
                }
            }
        }
        return null
    }

    private fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targetFqn: String): Boolean =
        decl.qualifiedName == targetFqn ||
            runCatching { decl.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false)

    private fun usedNames(node: Node): Set<String> =
        node.findAll(Parameter::class.java).map { it.nameAsString }.toSet() +
            node.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
            node.findAll(NameExpr::class.java).map { it.nameAsString }

    private fun uniqueName(used: Set<String>, base: String): String {
        if (base !in used) return base
        var idx = 2
        while ("$base$idx" in used) idx++
        return "$base$idx"
    }

    fun generated(project: Path): Map<Path, String> {
        val out = linkedMapOf<Path, String>()
        if (usedFeatureUtils) {
            val fqn = featureUtilsFqn(project)
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFeatureUtils.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", fqn.substringBeforeLast('.'))
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] = template
            out.putAll(Neo2612RandomPatches.support(project))
        }
        if (usedToast) {
            val fqn = toastFqn(project)
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyToast.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", fqn.substringBeforeLast('.'))
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] = template
        }
        return out
    }

    companion object {
        private const val FEATURE_UTILS = "net.minecraft.data.worldgen.features.FeatureUtils"
        private const val TOAST = "net.minecraft.client.gui.components.toasts.Toast"
        private const val TOAST_COMPONENT = "net.minecraft.client.gui.components.toasts.ToastComponent"
        private const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
        private const val LOOT_CONDITION_TYPE = "net.minecraft.world.level.storage.loot.predicates.LootItemConditionType"
        private const val LOOT_FUNCTION_TYPE = "net.minecraft.world.level.storage.loot.functions.LootItemFunctionType"
        private const val LOOT_CONDITION = "net.minecraft.world.level.storage.loot.predicates.LootItemCondition"
        private const val LOOT_FUNCTION = "net.minecraft.world.level.storage.loot.functions.LootItemFunction"
        private const val LOOT_CONDITIONAL_FUNCTION = "net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction"
        private const val MAP_CODEC = "com.mojang.serialization.MapCodec"
        private const val RULE_BASED_OLD = "net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedBlockStateProvider"
        private const val RULE_BASED_NEW = "net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedStateProvider"
        private const val BLOCK_STATE_PROVIDER = "net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider"
        private const val TREE_CONFIG_BUILDER = "net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration.TreeConfigurationBuilder"
        private const val HUGE_MUSHROOM_CONFIG = "net.minecraft.world.level.levelgen.feature.configurations.HugeMushroomFeatureConfiguration"
        private const val BLOCK_PREDICATE = "net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate"
        private const val BLOCK_TAGS = "net.minecraft.tags.BlockTags"
        private const val TRUNK_PLACER = "net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer"
        private const val FOLIAGE_PLACER = "net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer"
        private const val ABSTRACT_HUGE_MUSHROOM = "net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature"
        private const val FEATURE = "net.minecraft.world.level.levelgen.feature.Feature"
        private const val TREE_DECORATOR = "net.minecraft.world.level.levelgen.feature.treedecorators.TreeDecorator"
        private const val LEVEL_SIMULATED_READER = "net.minecraft.world.level.LevelSimulatedReader"
        private const val LEVEL_ACCESSOR = "net.minecraft.world.level.LevelAccessor"
        private const val WORLD_GEN_LEVEL = "net.minecraft.world.level.WorldGenLevel"
        private const val RANDOM_SOURCE = "net.minecraft.util.RandomSource"
        private const val BLOCK_POS = "net.minecraft.core.BlockPos"
        private const val FEATURE_PLACE_CONTEXT = "net.minecraft.world.level.levelgen.feature.FeaturePlaceContext"
        private const val TREE_DECORATOR_CONTEXT = "net.minecraft.world.level.levelgen.feature.treedecorators.TreeDecorator.Context"
        private const val INT_PROVIDER = "net.minecraft.util.valueproviders.IntProvider"
        private const val INT_PROVIDERS = "net.minecraft.util.valueproviders.IntProviders"
        private const val FLOAT_PROVIDER = "net.minecraft.util.valueproviders.FloatProvider"
        private const val FLOAT_PROVIDERS = "net.minecraft.util.valueproviders.FloatProviders"
        private const val SNOWY_DIRT_BLOCK = "net.minecraft.world.level.block.SnowyDirtBlock"
        private const val SNOWY_BLOCK = "net.minecraft.world.level.block.SnowyBlock"
        private const val SPREADING_SNOWY_DIRT_BLOCK = "net.minecraft.world.level.block.SpreadingSnowyDirtBlock"
        private const val SPREADING_SNOWY_BLOCK = "net.minecraft.world.level.block.SpreadingSnowyBlock"
        private const val LOOT_CONTEXT = "net.minecraft.world.level.storage.loot.LootContext"
        private const val LOOT_CONTEXT_PARAM = "net.minecraft.world.level.storage.loot.parameters.LootContextParam"
        private const val CONTEXT_KEY = "net.minecraft.util.context.ContextKey"
        private const val LOOT_ENTITY_TARGET = "net.minecraft.world.level.storage.loot.LootContext.EntityTarget"
        private const val COPY_COMPONENTS_FUNCTION = "net.minecraft.world.level.storage.loot.functions.CopyComponentsFunction"
        private const val LOOT_CONTEXT_PARAMS = "net.minecraft.world.level.storage.loot.parameters.LootContextParams"
        private const val BLOCK_LOOT_SUB_PROVIDER = "net.minecraft.data.loot.BlockLootSubProvider"
        private const val NESTED_LOOT_TABLE = "net.minecraft.world.level.storage.loot.entries.NestedLootTable"
        private const val BUILT_IN_LOOT_TABLES = "net.minecraft.world.level.storage.loot.BuiltInLootTables"
        private const val EMPTY_LOOT_ITEM = "net.minecraft.world.level.storage.loot.entries.EmptyLootItem"

        val names: List<String> = listOf(
            "FeatureUtils",
            "simplePatchConfiguration",
            "simpleRandomPatchConfiguration",
            "Toast",
            "LootItemConditionType",
            "LootItemFunctionType",
            "RuleBasedBlockStateProvider",
            "forceDirt",
            "HugeMushroomFeatureConfiguration",
            "TrunkPlacer",
            "FoliagePlacer",
            "AbstractHugeMushroomFeature",
            "getState",
            "IntProvider",
            "FloatProvider",
            "getMinValue",
            "getMaxValue",
            "SnowyDirtBlock",
            "SpreadingSnowyDirtBlock",
            "LootContextParam",
            "getParam",
            "getParamOrNull",
            "hasParam",
            "CopyComponentsFunction",
            "createShearsOnlyDrop",
            "BuiltInLootTables"
        )
    }
}
