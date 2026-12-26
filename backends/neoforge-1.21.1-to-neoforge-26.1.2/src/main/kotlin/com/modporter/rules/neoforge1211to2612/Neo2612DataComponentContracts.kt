package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * Rewrites 1.21.1 DataComponent constructors, tooltip toggles, template-backed collections,
 * LockCode, CustomData, WrittenBookContent, ResolvableProfile, CustomModelData (non-static fallback),
 * DataComponentPatch#get, and generic type-variable-driven DataComponents.{ENTITY_DATA,BLOCK_ENTITY_DATA,
 * INSTRUMENT,OMINOUS_BOTTLE_AMPLIFIER,RECIPES,BEES,HIDE_TOOLTIP,HIDE_ADDITIONAL_TOOLTIP} usages.
 */
internal class Neo2612DataComponentContracts {
    private val users = mutableSetOf<Path>()

    fun plan(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        claimedCustomModelData: Set<Node> = emptySet()
    ): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val helper = helper(project)

        fun resolvedTypeFqn(expr: Expression): String? = runCatching {
            val resolved = Neo2612Resolution.type(expr, types)
            if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else resolved.describe()
        }.getOrNull() ?: runCatching {
            val resolved = expr.calculateResolvedType()
            if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else resolved.describe()
        }.getOrNull()

        fun wrapNode(node: Node, oldExpr: Expression, wrapperFactory: (Expression) -> Expression) {
            actions += node to {
                val placeholder = NullLiteralExpr()
                check(oldExpr.replace(placeholder)) { "Failed to detach node for component wrapping: $oldExpr" }
                val wrapped = wrapperFactory(oldExpr)
                check(placeholder.replace(wrapped)) { "Failed to reattach component wrapper: $wrapped" }
            }
        }

        fun replaceWithHelper(call: MethodCallExpr, helperMethod: String, args: List<Expression>) {
            users.add(project)
            actions += call to {
                val movedArgs = args.map { arg ->
                    val placeholder = NullLiteralExpr()
                    if (arg.parentNode.isPresent) {
                        arg.replace(placeholder)
                    }
                    arg
                }
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), helperMethod)
                movedArgs.forEach { replacement.addArgument(it) }
                check(call.replace(replacement)) { "Failed to replace call with $helperMethod: $call" }
            }
        }

        // 1. ObjectCreationExpr contracts
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation in claimedCustomModelData) continue
            val ctor = runCatching { creation.resolve() }.getOrNull()
            val owner = ctor?.declaringType()?.qualifiedName
                ?: runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                ?: continue
            when (owner) {
                TOOL -> if (creation.arguments.size == 3 && (ctor == null || ctor.numberOfParams == 3)) {
                    actions += creation to {
                        creation.addArgument(BooleanLiteralExpr(true))
                    }
                }
                POTION_CONTENTS -> {
                    val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                    val isLegacyPotionUtils = pkg.startsWith("com.modporter.generated.") && pkg.endsWith(".compat") &&
                        unit.getClassByName("LegacyPotionUtils").isPresent
                    if (!isLegacyPotionUtils && creation.arguments.size == 3 && (ctor == null || ctor.numberOfParams == 3)) {
                        actions += creation to {
                            creation.addArgument(StaticJavaParser.parseExpression("java.util.Optional.empty()"))
                        }
                    }
                }
                ADVENTURE_MODE_PREDICATE, ITEM_ATTRIBUTE_MODIFIERS -> if (creation.arguments.size == 2 && (ctor == null || ctor.numberOfParams == 2)) {
                    actions += creation to {
                        creation.getArgument(1).remove()
                    }
                }
                LOCK_CODE -> if (creation.arguments.size == 1 && ctor != null && ctor.numberOfParams == 1 &&
                    ctor.getParam(0).type.describe() == "java.lang.String"
                ) {
                    users.add(project)
                    val arg0 = creation.getArgument(0)
                    actions += creation to {
                        val placeholder = NullLiteralExpr()
                        arg0.replace(placeholder)
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "lockCode", NodeList(arg0))
                        check(creation.replace(replacement))
                    }
                }
                BUNDLE_CONTENTS -> if (creation.arguments.size == 1 && ctor != null && ctor.numberOfParams == 1) {
                    val param0 = ctor.getParam(0).type
                    val isList = param0.isReferenceType && param0.asReferenceType().qualifiedName == "java.util.List"
                    if (isList) {
                        users.add(project)
                        val arg0 = creation.getArgument(0)
                        actions += creation to {
                            val placeholder = NullLiteralExpr()
                            arg0.replace(placeholder)
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "bundleContentsOf", NodeList(arg0))
                            check(creation.replace(replacement))
                        }
                    }
                }
                CUSTOM_MODEL_DATA -> if (creation.arguments.size == 1 && ctor != null && ctor.numberOfParams == 1 &&
                    ctor.getParam(0).type.describe() == "int"
                ) {
                    val arg0 = creation.getArgument(0)
                    if (Neo2612ExactCustomModelData.isStaticOutOfRange(arg0)) continue
                    val context = JavaParserFactory.getContext(creation, types)
                    if (listOf("java", "net", "com").any { context.solveSymbol(it).isSolved || context.solveType(it).isSolved }) continue
                    users.add(project)
                    actions += creation to {
                        val placeholder = NullLiteralExpr()
                        arg0.replace(placeholder)
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "customModelData", NodeList(arg0))
                        check(creation.replace(replacement))
                    }
                }
            }
        }

        // 2. MethodCallExpr contracts
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in claimedCustomModelData) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            if (resolved != null) {
                val owner = resolved.declaringType().qualifiedName
                when (call.nameAsString) {
                    "showInTooltip" -> if (call.arguments.isEmpty() && owner in TOOLTIP_COMPONENT_WITH_READER) {
                        actions += call to {
                            check(call.replace(BooleanLiteralExpr(true)))
                        }
                        continue
                    }
                    "withTooltip" -> if (call.arguments.size == 1 && owner in TOOLTIP_COMPONENTS &&
                        !(owner == ITEM_ATTRIBUTE_MODIFIERS && isToolAttributeVisibility(call, types))
                    ) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "withTooltip", listOf(receiver, call.getArgument(0)))
                            continue
                        }
                    }
                    "getUnsafe" -> if (call.arguments.isEmpty() && owner == CUSTOM_DATA) {
                        actions += call to { call.setName("copyTag") }
                        continue
                    }
                    "size" -> if (call.arguments.isEmpty() && owner == CUSTOM_DATA) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            actions += call to {
                                val placeholder = NullLiteralExpr()
                                receiver.replace(placeholder)
                                val copyTag = MethodCallExpr(receiver, "copyTag")
                                val sizeCall = MethodCallExpr(copyTag, "size")
                                check(call.replace(sizeCall))
                            }
                            continue
                        }
                    }
                    "tryCraftCopy" -> if (call.arguments.isEmpty() && owner == WRITTEN_BOOK_CONTENT) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "tryCraftCopy", listOf(receiver))
                            continue
                        }
                    }
                    "id" -> if (call.arguments.isEmpty() && owner == RESOLVABLE_PROFILE) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "profileId", listOf(receiver))
                            continue
                        }
                    }
                    "value" -> if (call.arguments.isEmpty() && owner == CUSTOM_MODEL_DATA) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "customModelDataValue", listOf(receiver))
                            continue
                        }
                    }
                    "get" -> if (call.arguments.size == 1 && owner == DATA_COMPONENT_PATCH) {
                        actions += call to { call.setName("getPatch") }
                        continue
                    }
                    "of" -> if (call.arguments.size == 1 && owner == CHARGED_PROJECTILES && resolved.isStatic) {
                        val arg0 = call.getArgument(0)
                        val argType = resolvedTypeFqn(arg0)
                        if (argType == ITEM_STACK) {
                            replaceWithHelper(call, "chargedProjectileOf", listOf(arg0))
                            continue
                        } else if (argType == "java.util.List") {
                            replaceWithHelper(call, "chargedProjectilesOf", listOf(arg0))
                            continue
                        }
                    }
                    "itemsCopy" -> if (call.arguments.isEmpty() && owner == BUNDLE_CONTENTS) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "bundleItemsCopy", listOf(receiver))
                            continue
                        }
                    }
                    "nonEmptyItemsCopy" -> if (call.arguments.isEmpty() && owner == ITEM_CONTAINER_CONTENTS) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "containerNonEmptyItemsCopy", listOf(receiver))
                            continue
                        }
                    }
                    "key" -> if (call.arguments.isEmpty() && owner == LOCK_CODE) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "lockCodeKey", listOf(receiver))
                            continue
                        }
                    }
                    "entityData" -> if (call.arguments.isEmpty() && owner == BEEHIVE_OCCUPANT) {
                        users.add(project)
                        wrapNode(call, call) { moved ->
                            MethodCallExpr(StaticJavaParser.parseExpression(helper), "fromTypedEntityData", NodeList(moved))
                        }
                        continue
                    }
                }
            }

            // Generic DataComponents argument checks (HIDE_TOOLTIP, HIDE_ADDITIONAL_TOOLTIP, and value-changed components)
            val dataComponentArgIndex = call.arguments.indexOfFirst { resolveDataComponentField(it, types) != null }
            if (dataComponentArgIndex >= 0) {
                val fieldExpr = call.getArgument(dataComponentArgIndex)
                val fieldName = resolveDataComponentField(fieldExpr, types)!!
                if (fieldName == "HIDE_TOOLTIP" || fieldName == "HIDE_ADDITIONAL_TOOLTIP") {
                    if (handledByServerDatagenHideAdditional(call, fieldName, resolved)) continue
                    val valueArgIndex = findPairedValueArgIndex(call, dataComponentArgIndex, resolved)
                    if (valueArgIndex != null) {
                        users.add(project)
                        val displayHelper = if (fieldName == "HIDE_TOOLTIP") "hideTooltipDisplay" else "hideAdditionalTooltipDisplay"
                        val targetArg = call.getArgument(valueArgIndex)
                        actions += fieldExpr to {
                            check(fieldExpr.replace(StaticJavaParser.parseExpression("net.minecraft.core.component.DataComponents.TOOLTIP_DISPLAY")))
                        }
                        actions += targetArg to {
                            check(targetArg.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), displayHelper)))
                        }
                    } else if (fieldName == "HIDE_TOOLTIP" && call.nameAsString == "has" && call.arguments.size == 1) {
                        val receiver = call.scope.orElse(null)
                        val owner = resolved?.declaringType()?.qualifiedName
                        if (receiver != null && owner in setOf(ITEM_STACK, DATA_COMPONENT_GETTER)) {
                            replaceWithHelper(call, "hasHideTooltip", listOf(receiver))
                        } else {
                            actions += fieldExpr to {
                                check(fieldExpr.replace(StaticJavaParser.parseExpression("net.minecraft.core.component.DataComponents.TOOLTIP_DISPLAY")))
                            }
                        }
                    } else {
                        actions += fieldExpr to {
                            check(fieldExpr.replace(StaticJavaParser.parseExpression("net.minecraft.core.component.DataComponents.TOOLTIP_DISPLAY")))
                        }
                    }
                    continue
                }

                val adapter = CHANGED_VALUE_COMPONENTS[fieldName] ?: continue
                if (handledByServerDatagenBlockEntityData(call, fieldName, resolved, types) ||
                    handledByNbtBlockEntityData(call, fieldName, types)
                ) continue
                if (resolved != null) {
                    val tvName = extractDataComponentTypeVar(resolved, dataComponentArgIndex) ?: continue
                    val valueArgIndex = findTypeVariableArgIndex(call, dataComponentArgIndex, resolved, tvName)
                    if (valueArgIndex != null) {
                        val valueArg = call.getArgument(valueArgIndex)
                        users.add(project)
                        wrapNode(valueArg, valueArg) { moved ->
                            MethodCallExpr(StaticJavaParser.parseExpression(helper), adapter.toHelper, NodeList(moved))
                        }
                    }
                    val returnsTv = resolved.returnType.let { rt ->
                        rt.isTypeVariable && rt.asTypeVariable().asTypeParameter().name == tvName
                    }
                    if (returnsTv) {
                        users.add(project)
                        wrapNode(call, call) { moved ->
                            MethodCallExpr(StaticJavaParser.parseExpression(helper), adapter.fromHelper, NodeList(moved))
                        }
                    }
                }
            }
        }

        return actions
    }

    private fun handledByServerDatagenHideAdditional(
        call: MethodCallExpr,
        fieldName: String,
        resolved: ResolvedMethodDeclaration?
    ): Boolean {
        if (fieldName != "HIDE_ADDITIONAL_TOOLTIP" || call.arguments.size != 2) return false
        if (call.nameAsString !in setOf("set", "component")) return false
        val owner = resolved?.declaringType()?.qualifiedName ?: return false
        return owner == ITEM_STACK || owner == ITEM_PROPERTIES
    }

    private fun handledByServerDatagenBlockEntityData(
        call: MethodCallExpr,
        fieldName: String,
        resolved: ResolvedMethodDeclaration?,
        types: TypeSolver
    ): Boolean {
        if (fieldName != "BLOCK_ENTITY_DATA" || call.nameAsString != "set" || call.arguments.size != 2) return false
        if (call.getArgument(0) !is FieldAccessExpr) return false
        val owner = resolved?.declaringType()?.qualifiedName ?: return false
        if (owner != ITEM_STACK) return false
        val scopeExpr = call.scope.orElse(null) ?: return false
        val scopeType = runCatching {
            val t = Neo2612Resolution.type(scopeExpr, types)
            if (t.isReferenceType) t.asReferenceType().qualifiedName else null
        }.getOrNull()
        if (scopeType != ITEM_STACK) return false
        val arg1 = call.getArgument(1)
        val customOf = (arg1 as? MethodCallExpr)?.takeIf {
            it.nameAsString == "of" && it.arguments.size == 1 &&
                runCatching { Neo2612Resolution.method(it, types).declaringType().qualifiedName }.getOrNull() == CUSTOM_DATA
        }
        if (customOf != null) return true
        val arg1Type = runCatching {
            val t = Neo2612Resolution.type(arg1, types)
            if (t.isReferenceType) t.asReferenceType().qualifiedName else null
        }.getOrNull()
        return arg1Type == CUSTOM_DATA
    }

    private fun handledByNbtBlockEntityData(
        call: MethodCallExpr,
        fieldName: String,
        types: TypeSolver
    ): Boolean {
        if (fieldName != "BLOCK_ENTITY_DATA" || call.scope.isEmpty) return false
        return when {
            call.nameAsString == "getOrDefault" && call.arguments.size == 2 && isCustomDataEmpty(call.getArgument(1), types) -> {
                val parent = call.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === call &&
                    parent.nameAsString == "copyTag" && parent.arguments.isEmpty()
                ) return true
                if (parent !is VariableDeclarator || parent.initializer.orElse(null) !== call) return false
                val declType = runCatching { parent.type.resolve() }.getOrNull()
                    ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                if (declType != CUSTOM_DATA) return false
                val scopeExpr = call.scope.orElse(null) ?: return false
                val stackType = runCatching { Neo2612Resolution.type(scopeExpr, types) }.getOrNull()
                    ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                if (stackType != ITEM_STACK) return false
                val block = parent.findAncestor(BlockStmt::class.java).orElse(null) ?: return false
                val varName = parent.nameAsString
                val reassigned = block.findAll(AssignExpr::class.java).any { assign ->
                    (assign.target as? NameExpr)?.nameAsString == varName
                }
                if (reassigned) return false
                val reads = block.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
                reads.isNotEmpty() && reads.all { read ->
                    val readParent = read.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                    readParent.scope.orElse(null) === read && readParent.nameAsString == "copyTag" && readParent.arguments.isEmpty()
                }
            }
            call.nameAsString == "get" && call.arguments.size == 1 -> {
                val copyCall = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
                if (copyCall.scope.orElse(null) !== call || copyCall.nameAsString != "copyTag" || copyCall.arguments.isNotEmpty()) {
                    return false
                }
                val conditional = copyCall.parentNode.orElse(null) as? ConditionalExpr ?: return false
                val receiver = call.scope.orElse(null) as? NameExpr ?: return false
                val check = conditional.condition as? MethodCallExpr ?: return false
                conditional.thenExpr === copyCall &&
                    conditional.elseExpr.isNullLiteralExpr &&
                    check.nameAsString == "has" &&
                    check.scope.orElse(null) == receiver &&
                    check.arguments.singleOrNull()?.let { resolveDataComponentField(it, types) == "BLOCK_ENTITY_DATA" } == true
            }
            else -> false
        }
    }

    private fun isCustomDataEmpty(expr: Expression, types: TypeSolver): Boolean {
        val field = expr as? FieldAccessExpr ?: return false
        if (field.nameAsString != "EMPTY") return false
        val resolved = runCatching { Neo2612Resolution.field(field, types) }.getOrNull()
        return if (resolved != null) {
            resolved.isField && resolved.asField().declaringType().qualifiedName == CUSTOM_DATA
        } else {
            field.scope.toString() in setOf("CustomData", CUSTOM_DATA)
        }
    }

    private fun resolveDataComponentField(expr: Expression, types: TypeSolver): String? {
        val name = when (expr) {
            is FieldAccessExpr -> {
                val scopeStr = expr.scope.toString()
                if (scopeStr != "DataComponents" && scopeStr != DATA_COMPONENTS) {
                    val resolved = runCatching { Neo2612Resolution.field(expr, types) }.getOrNull()
                    if (resolved == null || !resolved.isField || resolved.asField().declaringType().qualifiedName != DATA_COMPONENTS) {
                        return null
                    }
                } else {
                    val resolved = runCatching { Neo2612Resolution.field(expr, types) }.getOrNull()
                    if (resolved != null && (!resolved.isField || resolved.asField().declaringType().qualifiedName != DATA_COMPONENTS)) {
                        return null
                    }
                }
                expr.nameAsString
            }
            is NameExpr -> {
                val resolved = runCatching { expr.resolve() }.getOrNull() ?: return null
                if (!resolved.isField || resolved.asField().declaringType().qualifiedName != DATA_COMPONENTS) return null
                expr.nameAsString
            }
            else -> return null
        }
        return if (name == "HIDE_TOOLTIP" || name == "HIDE_ADDITIONAL_TOOLTIP" || name in CHANGED_VALUE_COMPONENTS) name else null
    }

    private fun extractDataComponentTypeVar(resolved: ResolvedMethodDeclaration, paramIndex: Int): String? {
        if (paramIndex >= resolved.numberOfParams) return null
        val paramType = resolved.getParam(paramIndex).type
        if (!paramType.isReferenceType) return null
        val ref = paramType.asReferenceType()
        if (ref.qualifiedName != DATA_COMPONENT_TYPE) return null
        val arg = ref.typeParametersValues().singleOrNull() ?: return null
        return unwrapTypeVariableName(arg)
    }

    private fun unwrapTypeVariableName(type: ResolvedType): String? = when {
        type.isTypeVariable -> type.asTypeVariable().asTypeParameter().name
        type.isWildcard && type.asWildcard().isBounded -> unwrapTypeVariableName(type.asWildcard().boundedType)
        else -> null
    }

    private fun findTypeVariableArgIndex(
        call: MethodCallExpr,
        componentIndex: Int,
        resolved: ResolvedMethodDeclaration,
        tvName: String
    ): Int? {
        for (i in 0 until minOf(call.arguments.size, resolved.numberOfParams)) {
            if (i == componentIndex) continue
            val pt = resolved.getParam(i).type
            if (pt.isTypeVariable && pt.asTypeVariable().asTypeParameter().name == tvName) {
                return i
            }
        }
        return null
    }

    private fun findPairedValueArgIndex(
        call: MethodCallExpr,
        componentIndex: Int,
        resolved: ResolvedMethodDeclaration?
    ): Int? {
        if (resolved == null) {
            return if (call.arguments.size == componentIndex + 2 && call.getArgument(componentIndex + 1).toString().endsWith("Unit.INSTANCE")) {
                componentIndex + 1
            } else {
                null
            }
        }
        val tvName = extractDataComponentTypeVar(resolved, componentIndex)
        if (tvName != null) {
            findTypeVariableArgIndex(call, componentIndex, resolved, tvName)?.let { return it }
        }
        for (i in 0 until minOf(call.arguments.size, resolved.numberOfParams)) {
            if (i == componentIndex) continue
            val desc = runCatching { resolved.getParam(i).type.describe() }.getOrNull()
            if (desc == "net.minecraft.util.Unit") return i
        }
        return null
    }

    private fun isToolAttributeVisibility(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.arguments.singleOrNull() !is BooleanLiteralExpr) return false
        val link = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (link.nameAsString != "attributes" || link.arguments.singleOrNull() !== call) return false
        val linkOwner = runCatching { Neo2612Resolution.method(link, types).declaringType().qualifiedName }.getOrNull()
        if (linkOwner != ITEM_PROPERTIES) return false
        var expr: Expression? = call.scope.orElse(null)
        while (expr is EnclosedExpr) expr = expr.inner
        val factory = expr as? MethodCallExpr ?: return false
        if (factory.nameAsString != "createAttributes" || factory.arguments.size != 3) return false
        val factoryOwner = runCatching { Neo2612Resolution.method(factory, types).declaringType().qualifiedName }.getOrNull()
        return factoryOwner in setOf("net.minecraft.world.item.SwordItem", "net.minecraft.world.item.DiggerItem")
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "DataComponent adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.components.LegacyDataComponents"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val template = requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyDataComponents.java.template")
        ).bufferedReader().use { it.readText() }
        val source = template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    private data class ComponentValueAdapter(val toHelper: String, val fromHelper: String)

    companion object {
        private const val TOOL = "net.minecraft.world.item.component.Tool"
        private const val POTION_CONTENTS = "net.minecraft.world.item.alchemy.PotionContents"
        private const val ADVENTURE_MODE_PREDICATE = "net.minecraft.world.item.AdventureModePredicate"
        private const val ITEM_ATTRIBUTE_MODIFIERS = "net.minecraft.world.item.component.ItemAttributeModifiers"
        private const val DYED_ITEM_COLOR = "net.minecraft.world.item.component.DyedItemColor"
        private const val ITEM_ENCHANTMENTS = "net.minecraft.world.item.enchantment.ItemEnchantments"
        private const val CUSTOM_DATA = "net.minecraft.world.item.component.CustomData"
        private const val WRITTEN_BOOK_CONTENT = "net.minecraft.world.item.component.WrittenBookContent"
        private const val RESOLVABLE_PROFILE = "net.minecraft.world.item.component.ResolvableProfile"
        private const val CUSTOM_MODEL_DATA = "net.minecraft.world.item.component.CustomModelData"
        private const val DATA_COMPONENT_PATCH = "net.minecraft.core.component.DataComponentPatch"
        private const val CHARGED_PROJECTILES = "net.minecraft.world.item.component.ChargedProjectiles"
        private const val BUNDLE_CONTENTS = "net.minecraft.world.item.component.BundleContents"
        private const val ITEM_CONTAINER_CONTENTS = "net.minecraft.world.item.component.ItemContainerContents"
        private const val LOCK_CODE = "net.minecraft.world.LockCode"
        private const val BEEHIVE_OCCUPANT = "net.minecraft.world.level.block.entity.BeehiveBlockEntity.Occupant"
        private const val DATA_COMPONENTS = "net.minecraft.core.component.DataComponents"
        private const val DATA_COMPONENT_TYPE = "net.minecraft.core.component.DataComponentType"
        private const val DATA_COMPONENT_GETTER = "net.minecraft.core.component.DataComponentGetter"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"

        private val TOOLTIP_COMPONENT_WITH_READER = setOf(ADVENTURE_MODE_PREDICATE, ITEM_ATTRIBUTE_MODIFIERS)
        private val TOOLTIP_COMPONENTS = setOf(
            ADVENTURE_MODE_PREDICATE,
            ITEM_ATTRIBUTE_MODIFIERS,
            DYED_ITEM_COLOR,
            ITEM_ENCHANTMENTS
        )

        private val CHANGED_VALUE_COMPONENTS = mapOf(
            "ENTITY_DATA" to ComponentValueAdapter("toEntityData", "fromTypedEntityData"),
            "BLOCK_ENTITY_DATA" to ComponentValueAdapter("toBlockEntityData", "fromTypedBlockEntityData"),
            "INSTRUMENT" to ComponentValueAdapter("toInstrument", "fromInstrument"),
            "OMINOUS_BOTTLE_AMPLIFIER" to ComponentValueAdapter("toOminousBottleAmplifier", "fromOminousBottleAmplifier"),
            "RECIPES" to ComponentValueAdapter("toRecipeKeys", "fromRecipeKeys"),
            "BEES" to ComponentValueAdapter("toBees", "fromBees")
        )

        val names = listOf(
            "Tool", "PotionContents", "AdventureModePredicate", "ItemAttributeModifiers",
            "DyedItemColor", "ItemEnchantments", "CustomData", "WrittenBookContent",
            "ResolvableProfile", "CustomModelData", "DataComponentPatch", "ChargedProjectiles",
            "BundleContents", "ItemContainerContents", "LockCode",
            "HIDE_TOOLTIP", "HIDE_ADDITIONAL_TOOLTIP",
            "ENTITY_DATA", "BLOCK_ENTITY_DATA", "INSTRUMENT", "OMINOUS_BOTTLE_AMPLIFIER",
            "RECIPES", "BEES", "Occupant"
        )
    }
}
