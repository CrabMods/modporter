package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Rewrites 1.21.1 vanilla value, context, predicate, item, inventory, and BlockEntity method-reference
 * shapes whose 26.1.2 replacements differ in receiver/return/parameter representation.
 */
internal class Neo2612VanillaValueAndContextContracts {
    private val users = mutableSetOf<Path>()

    fun plan(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        reprints: MutableList<Expression>
    ): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val helper = helper(project)

        fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targets: Set<String>): Boolean =
            decl.qualifiedName in targets ||
                runCatching { decl.allAncestors.any { it.qualifiedName in targets } }.getOrDefault(false)

        fun resolvedTypeFqn(expr: Expression): String? = runCatching {
            val resolved = Neo2612Resolution.type(expr, types)
            if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else resolved.describe()
        }.getOrNull() ?: runCatching {
            val resolved = expr.calculateResolvedType()
            if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else resolved.describe()
        }.getOrNull()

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

        fun wrapExpr(node: Expression, wrapperFactory: (Expression) -> Expression) {
            actions += node to {
                val placeholder = NullLiteralExpr()
                check(node.replace(placeholder)) { "Failed to detach node for adapter wrap: $node" }
                val wrapped = wrapperFactory(node)
                check(placeholder.replace(wrapped)) { "Failed to attach adapter wrap: $wrapped" }
            }
        }

        fun isItemStackContextType(typeNode: Type): Boolean {
            val cit = typeNode as? ClassOrInterfaceType ?: return false
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
                ?: cit.nameAsString.takeIf { it == "ContextKey" || it == "LootContextParam" }
                ?: return false
            if (fqn !in setOf(CONTEXT_KEY, LOOT_CONTEXT_PARAM, "ContextKey", "LootContextParam")) return false
            val typeArg = cit.typeArguments.orElse(null)?.singleOrNull() ?: return false
            val argFqn = runCatching { typeArg.resolve().asReferenceType().qualifiedName }.getOrNull()
                ?: typeArg.asString().substringAfterLast('.')
            return argFqn == ITEM_STACK || argFqn == "ItemStack"
        }

        // 1. LootContextParams.TOOL when returned/assigned as ContextKey<ItemStack> / LootContextParam<ItemStack>
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString != "TOOL") continue
            val resolved = runCatching { Neo2612Resolution.field(fa, types) }.getOrNull()
            val declaring = resolved?.takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName
            if (declaring != LOOT_CONTEXT_PARAMS) continue
            val parent = fa.parentNode.orElse(null)
            val expectedItemStack = when (parent) {
                is ReturnStmt -> parent.expression.orElse(null) === fa &&
                    fa.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { isItemStackContextType(it.type) } == true
                is VariableDeclarator -> parent.initializer.orElse(null) === fa && isItemStackContextType(parent.type)
                is AssignExpr -> parent.value === fa &&
                    runCatching { parent.target.calculateResolvedType().describe() }.getOrNull()?.let {
                        it == "$CONTEXT_KEY<$ITEM_STACK>" || it == "$LOOT_CONTEXT_PARAM<$ITEM_STACK>"
                    } == true
                else -> false
            }
            if (expectedItemStack) {
                users.add(project)
                actions += fa to {
                    check(fa.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "toolContextKey")))
                }
            }
        }

        // 1b. Standalone CauldronInteraction.FILL_{WATER,LAVA,POWDER_SNOW} fields (not ::interact scope)
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val targetMethod = CAULDRON_FILL_TARGETS[fa.nameAsString] ?: continue
            val parentRef = fa.parentNode.orElse(null) as? MethodReferenceExpr
            if (parentRef != null && parentRef.scope === fa && parentRef.identifier == "interact") continue
            val declaring = runCatching {
                Neo2612Resolution.field(fa, types).takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName
            }.getOrNull()
            if (declaring !in CAULDRON_INTERACTIONS) continue
            actions += fa to {
                val castExpr = StaticJavaParser.parseExpression<Expression>(
                    "((net.minecraft.core.cauldron.CauldronInteraction) $CAULDRON_INTERACTIONS_CLASS::$targetMethod)"
                )
                check(fa.replace(castExpr))
            }
        }

        // 2. MethodCallExpr contracts
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            if (resolved == null) {
                if (call.nameAsString == "of" && call.arguments.isNotEmpty()) {
                    val receiver = call.scope.orElse(null) ?: continue
                    val receiverFqn = resolvedTypeFqn(receiver)
                    if (receiverFqn in BLOCK_PREDICATE_BUILDERS &&
                        resolvedTypeFqn(call.getArgument(0)) !in HOLDER_GETTERS
                    ) {
                        replaceWithHelper(call, "blockPredicateOf", listOf(receiver) + call.arguments)
                    } else if (call.arguments.size == 1 && receiverFqn in ENTITY_PREDICATE_BUILDERS) {
                        replaceWithHelper(call, "entityPredicateOf", listOf(receiver, call.getArgument(0)))
                    }
                } else if (call.nameAsString == "getHolderOrThrow" && call.arguments.size == 1) {
                    val receiver = call.scope.orElse(null) ?: continue
                    val receiverIsRegistry = runCatching {
                        Neo2612Resolution.erased(receiver, types)?.typeDeclaration?.orElse(null)?.let { isSubtype(it, setOf(REGISTRY)) }
                    }.getOrNull() == true || resolvedTypeFqn(receiver) == REGISTRY
                    val arg0 = call.getArgument(0)
                    val isUncheckedGeneric = arg0 is MethodCallExpr && (
                        runCatching { Neo2612Resolution.method(arg0, types).returnType.isTypeVariable }.getOrDefault(false) ||
                            runCatching { arg0.calculateResolvedType().isTypeVariable }.getOrDefault(false)
                        )
                    if (receiverIsRegistry && isUncheckedGeneric) {
                        replaceWithHelper(call, "getHolderOrThrow", listOf(receiver, arg0))
                    }
                }
                continue
            }
            val declaring = resolved.declaringType()
            val owner = declaring.qualifiedName
            when (call.nameAsString) {
                // LootParams -> contextMap()
                "hasParam", "getParameter", "getOptionalParameter", "getParamOrNull" -> {
                    if (call.arguments.size != 1 || owner != LOOT_PARAMS) continue
                    val targetName = when (call.nameAsString) {
                        "hasParam" -> "has"
                        "getParameter" -> "getOrThrow"
                        else -> "getOptional"
                    }
                    actions += call to {
                        val scope = call.scope.orElse(null)
                        if (scope != null) {
                            val placeholder = NullLiteralExpr()
                            scope.replace(placeholder)
                            call.setScope(MethodCallExpr(scope, "contextMap"))
                        } else {
                            call.setScope(MethodCallExpr("contextMap"))
                        }
                        call.setName(targetName)
                    }
                }
                // ScoreContents / SelectorContents / NbtContents / Component.selector
                "getName" -> {
                    if (call.arguments.isEmpty() && owner == SCORE_CONTENTS) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "scoreContentsName", listOf(receiver))
                    } else if (call.arguments.size == 2 && owner == POTION && resolved.isStatic) {
                        replaceWithHelper(call, "potionName", listOf(call.getArgument(0), call.getArgument(1)))
                    }
                }
                "getPattern" -> {
                    if (call.arguments.isEmpty() && owner == SELECTOR_CONTENTS) {
                        actions += call to {
                            val scope = call.scope.orElse(null)
                            if (scope != null) {
                                val placeholder = NullLiteralExpr()
                                scope.replace(placeholder)
                                call.setScope(MethodCallExpr(scope, "selector"))
                            } else {
                                call.setScope(MethodCallExpr("selector"))
                            }
                            call.setName("source")
                        }
                    }
                }
                "getNbtPath" -> {
                    if (call.arguments.isEmpty() && owner == NBT_CONTENTS) {
                        actions += call to {
                            val scope = call.scope.orElse(null)
                            if (scope != null) {
                                val placeholder = NullLiteralExpr()
                                scope.replace(placeholder)
                                call.setScope(MethodCallExpr(scope, "nbtPath"))
                            } else {
                                call.setScope(MethodCallExpr("nbtPath"))
                            }
                            call.setName("source")
                        }
                    }
                }
                "selector" -> {
                    if (call.arguments.size == 2 && owner == COMPONENT && resolved.isStatic &&
                        resolvedTypeFqn(call.getArgument(0)) == "java.lang.String"
                    ) {
                        replaceWithHelper(call, "selectorComponent", listOf(call.getArgument(0), call.getArgument(1)))
                    }
                }
                // BlockGetter#getMaxLightLevel
                "getMaxLightLevel" -> {
                    if (call.arguments.isEmpty() && isSubtype(declaring, setOf(BLOCK_GETTER))) {
                        val receiver = call.scope.orElse(null)
                        if (receiver != null) {
                            replaceWithHelper(call, "maxLightLevel", listOf(receiver))
                        } else {
                            actions += call to { check(call.replace(StaticJavaParser.parseExpression("15"))) }
                        }
                    }
                }
                // LightEngine#getLightBlockInto (7-arg -> 4-arg via LegacyVanillaAdapters)
                "getLightBlockInto" -> {
                    if (call.arguments.size == 7 && owner == "net.minecraft.world.level.lighting.LightEngine" && resolved.isStatic) {
                        replaceWithHelper(call, "getLightBlockInto", call.arguments.toList())
                    }
                }
                // AttributeMap#save() -> pack() when discarded, else LegacyVanillaAdapters.saveAttributes; AttributeModifier#save() -> saveAttributeModifier
                "save" -> {
                    if (call.arguments.isEmpty() && owner == "net.minecraft.world.entity.ai.attributes.AttributeMap") {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        if (call.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ExpressionStmt) {
                            actions += call to { call.setName("pack") }
                        } else {
                            replaceWithHelper(call, "saveAttributes", listOf(receiver))
                        }
                    } else if (call.arguments.isEmpty() && owner == ATTRIBUTE_MODIFIER) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "saveAttributeModifier", listOf(receiver))
                    }
                }
                // DecoratedPotBlockEntity#getPotAsItem
                "getPotAsItem" -> {
                    if (call.arguments.isEmpty() && isSubtype(declaring, setOf(DECORATED_POT_BE))) {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        actions += call to {
                            val declCopy = receiver.clone()
                            val getDecor = MethodCallExpr(declCopy, "getDecorations")
                            val replacement = MethodCallExpr(
                                StaticJavaParser.parseExpression(DECORATED_POT_BE),
                                "createDecoratedPotInstance",
                                NodeList(getDecor)
                            )
                            check(call.replace(replacement))
                        }
                    }
                }
                // OctahedralGroup#transformation -> Matrix3f
                "transformation" -> {
                    if (call.arguments.isEmpty() && owner == OCTAHEDRAL_GROUP) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "transformationMatrix", listOf(receiver))
                    }
                }
                // Instrument#useDuration (float seconds -> int ticks)
                "useDuration" -> {
                    if (call.arguments.isEmpty() && owner == INSTRUMENT) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "instrumentUseDurationTicks", listOf(receiver))
                    }
                }
                // VillagerProfession#name() -> String
                "name" -> {
                    if (call.arguments.isEmpty() && owner in VILLAGER_PROFESSIONS) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "villagerProfessionName", listOf(receiver))
                    }
                }
                // DisplayInfo#getBackground() -> Optional<Identifier>
                "getBackground" -> {
                    if (call.arguments.isEmpty() && owner == DISPLAY_INFO) {
                        wrapExpr(call) { moved ->
                            MethodCallExpr(
                                moved,
                                "map",
                                NodeList<Expression>(StaticJavaParser.parseExpression<Expression>("net.minecraft.core.ClientAsset::id"))
                            )
                        }
                    }
                }
                // Style#getFont() -> Identifier
                "getFont" -> {
                    if (call.arguments.isEmpty() && owner == STYLE) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "styleFontId", listOf(receiver))
                    }
                }
                // AdvancementRewards#recipes() -> List<Identifier>
                "recipes" -> {
                    if (call.arguments.isEmpty() && owner == ADVANCEMENT_REWARDS) {
                        users.add(project)
                        wrapExpr(call) { moved ->
                            MethodCallExpr(StaticJavaParser.parseExpression(helper), "recipeKeysToIds", NodeList(moved))
                        }
                    }
                }
                // PlayerPredicate.Builder#addRecipe(Identifier, boolean)
                "addRecipe" -> {
                    if (call.arguments.size == 2 && owner in PLAYER_PREDICATE_BUILDERS) {
                        val arg0 = call.getArgument(0)
                        if (resolvedTypeFqn(arg0) in RESOURCE_LOCATIONS) {
                            wrapExpr(arg0) { moved ->
                                StaticJavaParser.parseExpression<Expression>(
                                    "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, MODPORTER_ARG)"
                                ).also { wrapped ->
                                    wrapped.findAll(NameExpr::class.java).first { it.nameAsString == "MODPORTER_ARG" }.replace(moved)
                                }
                            }
                        }
                    }
                }
                // EntityTypePredicate#matches(EntityType<?>)
                "matches" -> {
                    if (call.arguments.size == 1 && owner in ENTITY_TYPE_PREDICATES) {
                        val arg0 = call.getArgument(0)
                        if (resolvedTypeFqn(arg0) == ENTITY_TYPE) {
                            wrapExpr(arg0) { moved ->
                                MethodCallExpr(moved, "builtInRegistryHolder")
                            }
                        }
                    }
                }
                // EntitySubPredicates.{PAINTING,CAT,FROG,WOLF}.createPredicate(variants)
                "createPredicate" -> {
                    if (call.arguments.size == 1) {
                        val fa = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                        val constName = fa.nameAsString
                        val componentField = VARIANT_SUB_PREDICATES[constName] ?: continue
                        val faOwner = runCatching {
                            Neo2612Resolution.field(fa, types).takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName
                        }.getOrNull()
                        if (faOwner !in ENTITY_SUB_PREDICATES) continue
                        users.add(project)
                        val variantsArg = call.getArgument(0)
                        actions += call to {
                            val placeholder = NullLiteralExpr()
                            variantsArg.replace(placeholder)
                            val compExpr = StaticJavaParser.parseExpression<Expression>(
                                "net.minecraft.core.component.DataComponents.$componentField"
                            )
                            val replacement = MethodCallExpr(
                                StaticJavaParser.parseExpression(helper),
                                "variantSubPredicate",
                                NodeList(compExpr, variantsArg)
                            )
                            check(call.replace(replacement))
                        }
                    }
                }
                // Item#getCraftingRemainingItem & Item#getDefaultAttributeModifiers
                "getCraftingRemainingItem" -> {
                    if (call.arguments.isEmpty() && isSubtype(declaring, setOf(ITEM))) {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        replaceWithHelper(call, "getCraftingRemainingItem", listOf(receiver))
                    }
                }
                "getDefaultAttributeModifiers" -> {
                    if (call.arguments.isEmpty() && isSubtype(declaring, setOf(ITEM, I_ITEM_EXTENSION))) {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        replaceWithHelper(call, "defaultAttributeModifiers", listOf(receiver))
                    }
                }
                // Inventory#getArmor, setPickedItem, findSlotMatchingUnusedItem
                "getArmor" -> {
                    if (call.arguments.size == 1 && isSubtype(declaring, setOf(INVENTORY))) {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        replaceWithHelper(call, "getArmor", listOf(receiver, call.getArgument(0)))
                    }
                }
                "setPickedItem" -> {
                    if (call.arguments.size == 1 && isSubtype(declaring, setOf(INVENTORY))) {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        replaceWithHelper(call, "setPickedItem", listOf(receiver, call.getArgument(0)))
                    }
                }
                "findSlotMatchingUnusedItem" -> {
                    if (call.arguments.size == 1 && isSubtype(declaring, setOf(INVENTORY))) {
                        val receiver = call.scope.orElse(null) ?: ThisExpr()
                        replaceWithHelper(call, "findSlotMatchingUnusedItem", listOf(receiver, call.getArgument(0)))
                    }
                }
                // TrimPattern#templateItem
                "templateItem" -> {
                    if (call.arguments.isEmpty() && owner in TRIM_PATTERNS) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "trimPatternTemplateItem", listOf(receiver))
                    }
                }
                // Biome#getWaterFogColor
                "getWaterFogColor" -> {
                    if (call.arguments.isEmpty() && owner == BIOME) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "waterFogColor", listOf(receiver))
                    }
                }
                // BlockPredicate.Builder#of and EntityPredicate.Builder#of (prepend BuiltInRegistries / tag lookup)
                "of" -> {
                    if (call.arguments.isNotEmpty() && owner in BLOCK_PREDICATE_BUILDERS &&
                        resolvedTypeFqn(call.getArgument(0)) !in HOLDER_GETTERS
                    ) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "blockPredicateOf", listOf(receiver) + call.arguments)
                    } else if (call.arguments.size == 1 && owner in ENTITY_PREDICATE_BUILDERS) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "entityPredicateOf", listOf(receiver, call.getArgument(0)))
                    }
                }
                // Tool.Rule.overrideSpeed / deniesDrops / minesAndDrops
                "overrideSpeed" -> {
                    if (call.arguments.size == 2 && owner == TOOL_RULE && resolved.isStatic &&
                        resolvedTypeFqn(call.getArgument(0)) !in HOLDER_SETS
                    ) {
                        replaceWithHelper(call, "toolRuleOverrideSpeed", listOf(call.getArgument(0), call.getArgument(1)))
                    }
                }
                "deniesDrops" -> {
                    if (call.arguments.size == 1 && owner == TOOL_RULE && resolved.isStatic &&
                        resolvedTypeFqn(call.getArgument(0)) !in HOLDER_SETS
                    ) {
                        replaceWithHelper(call, "toolRuleDeniesDrops", listOf(call.getArgument(0)))
                    }
                }
                "minesAndDrops" -> {
                    if (call.arguments.size == 2 && owner == TOOL_RULE && resolved.isStatic &&
                        resolvedTypeFqn(call.getArgument(0)) !in HOLDER_SETS
                    ) {
                        replaceWithHelper(call, "toolRuleMinesAndDrops", listOf(call.getArgument(0), call.getArgument(1)))
                    }
                }
                // EntityEquipmentPredicate.captainPredicate(HolderGetter<BannerPattern>) -> (BuiltInRegistries.ITEM, ...)
                "captainPredicate" -> {
                    if (call.arguments.size == 1 && owner in ENTITY_EQUIPMENT_PREDICATES && resolved.isStatic) {
                        replaceWithHelper(call, "captainPredicate", listOf(call.getArgument(0)))
                    }
                }
                // Registry#asTagAddingLookup, Registry#getTags, Registry#getHolderOrThrow(untyped/generic ResourceKey)
                "asTagAddingLookup" -> {
                    if (call.arguments.isEmpty() && isSubtype(declaring, setOf(REGISTRY))) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "asTagAddingLookup", listOf(receiver))
                    }
                }
                "getTags" -> {
                    if (call.arguments.isEmpty() && isSubtype(declaring, setOf(REGISTRY))) {
                        val receiver = call.scope.orElse(null) ?: continue
                        replaceWithHelper(call, "getTagsAsPairs", listOf(receiver))
                    }
                }
                "getHolderOrThrow" -> {
                    if (call.arguments.size == 1 && isSubtype(declaring, setOf(REGISTRY))) {
                        val receiver = call.scope.orElse(null) ?: continue
                        val arg0 = call.getArgument(0)
                        val isUncheckedGeneric = arg0 is MethodCallExpr && (
                            runCatching { Neo2612Resolution.method(arg0, types).returnType.isTypeVariable }.getOrDefault(false) ||
                                runCatching { arg0.calculateResolvedType().isTypeVariable }.getOrDefault(false)
                            )
                        if (isUncheckedGeneric) {
                            replaceWithHelper(call, "getHolderOrThrow", listOf(receiver, arg0))
                        }
                    }
                }
            }
        }

        // 3. MethodReferenceExpr contracts (BlockEntity::saveWithoutMetadata, Registry::asTagAddingLookup, CauldronInteraction.FILL_*::interact)
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (ref.identifier == "asTagAddingLookup") {
                val classification = runCatching {
                    Neo2612Resolution.referenceScopeClassification(ref.scope, types)
                }.getOrNull() ?: continue
                if (classification.isTypeReference && classification.type.isReferenceType &&
                    classification.type.asReferenceType().qualifiedName == REGISTRY
                ) {
                    users.add(project)
                    actions += ref to {
                        check(ref.replace(StaticJavaParser.parseExpression<Expression>("$helper::asTagAddingLookup")))
                    }
                }
                continue
            }
            if (ref.identifier == "interact") {
                val rawScope = ref.scope
                val fieldName = when (rawScope) {
                    is FieldAccessExpr -> rawScope.nameAsString
                    is TypeExpr -> (rawScope.type as? ClassOrInterfaceType)?.nameAsString
                    else -> null
                }
                val caulTarget = CAULDRON_FILL_TARGETS[fieldName]
                if (caulTarget != null) {
                    val isCauldronOwner = when (rawScope) {
                        is FieldAccessExpr -> runCatching {
                            Neo2612Resolution.field(rawScope, types).takeIf { it.isField }
                                ?.asField()?.declaringType()?.qualifiedName in CAULDRON_INTERACTIONS
                        }.getOrDefault(false)
                        is TypeExpr -> {
                            val parentType = (rawScope.type as? ClassOrInterfaceType)?.scope?.orElse(null)
                            val resolvedOwner = parentType?.let {
                                runCatching { it.resolve() }.getOrNull()
                            }
                            resolvedOwner?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName in CAULDRON_INTERACTIONS
                        }
                        else -> false
                    }
                    if (isCauldronOwner) {
                        actions += ref to {
                            check(ref.replace(StaticJavaParser.parseExpression<Expression>("$CAULDRON_INTERACTIONS_CLASS::$caulTarget")))
                        }
                        continue
                    }
                }
            }
            if (ref.identifier !in BLOCK_ENTITY_SAVE_METHODS) continue
            val scope = ref.scope
            // JavaParser parses an ambiguous `be::saveWithoutMetadata` as TypeExpr; reclassify via JLS 6.5.2.
            val simpleScope = scope is NameExpr || scope is ThisExpr || scope is TypeExpr
            if (!simpleScope) continue
            val classification = runCatching {
                Neo2612Resolution.referenceScopeClassification(scope, types)
            }.getOrNull() ?: continue
            if (classification.isTypeReference) continue
            val resolved = runCatching { ref.resolve() }.getOrNull()
            val matches = if (resolved != null) {
                isSubtype(resolved.declaringType(), setOf(BLOCK_ENTITY)) &&
                    resolved.numberOfParams == 1 &&
                    resolved.getParam(0).type.let { it.isReferenceType && it.asReferenceType().qualifiedName in HOLDER_LOOKUP_PROVIDERS }
            } else {
                val scopeDecl = classification.type.takeIf { it.isReferenceType }
                    ?.asReferenceType()?.typeDeclaration?.orElse(null)
                scopeDecl != null &&
                    isSubtype(scopeDecl, setOf(BLOCK_ENTITY)) &&
                    scopeDecl.allMethods.any { usage ->
                        val decl = usage.declaration
                        decl.name == ref.identifier &&
                            decl.numberOfParams == 1 &&
                            runCatching {
                                val p0 = decl.getParam(0).type
                                p0.isReferenceType && p0.asReferenceType().qualifiedName in HOLDER_LOOKUP_PROVIDERS
                            }.getOrDefault(false)
                    }
            }
            if (!matches) continue
            val methodName = ref.identifier
            val scopeStr = scope.toString()
            val paramType = runCatching {
                Neo2612Resolution.functionalParamType(ref, 1, 0, types)
            }.getOrNull()
            val paramDecl = if (paramType != null) "($paramType modporter\$registries)" else "modporter\$registries"
            val lambdaExpr = StaticJavaParser.parseExpression<Expression>(
                "$paramDecl -> $scopeStr.$methodName(modporter\$registries)"
            )
            actions += ref to {
                check(ref.replace(lambdaExpr))
            }
            if (reprints.none { it === lambdaExpr }) {
                reprints += lambdaExpr
            }
        }

        return actions
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Vanilla adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.compat.LegacyVanillaAdapters"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val template = requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyVanillaAdapters.java.template")
        ).bufferedReader().use { it.readText() }
        val source = template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val LOOT_PARAMS = "net.minecraft.world.level.storage.loot.LootParams"
        private const val LOOT_CONTEXT_PARAMS = "net.minecraft.world.level.storage.loot.parameters.LootContextParams"
        private const val LOOT_CONTEXT_PARAM = "net.minecraft.world.level.storage.loot.parameters.LootContextParam"
        private const val CONTEXT_KEY = "net.minecraft.util.context.ContextKey"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val SCORE_CONTENTS = "net.minecraft.network.chat.contents.ScoreContents"
        private const val SELECTOR_CONTENTS = "net.minecraft.network.chat.contents.SelectorContents"
        private const val NBT_CONTENTS = "net.minecraft.network.chat.contents.NbtContents"
        private const val COMPONENT = "net.minecraft.network.chat.Component"
        private const val BLOCK_GETTER = "net.minecraft.world.level.BlockGetter"
        private const val DECORATED_POT_BE = "net.minecraft.world.level.block.entity.DecoratedPotBlockEntity"
        private const val OCTAHEDRAL_GROUP = "com.mojang.math.OctahedralGroup"
        private const val INSTRUMENT = "net.minecraft.world.item.Instrument"
        private const val DISPLAY_INFO = "net.minecraft.advancements.DisplayInfo"
        private const val STYLE = "net.minecraft.network.chat.Style"
        private const val ADVANCEMENT_REWARDS = "net.minecraft.advancements.AdvancementRewards"
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val I_ITEM_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemExtension"
        private const val INVENTORY = "net.minecraft.world.entity.player.Inventory"
        private const val ATTRIBUTE_MODIFIER = "net.minecraft.world.entity.ai.attributes.AttributeModifier"
        private const val POTION = "net.minecraft.world.item.alchemy.Potion"
        private const val BIOME = "net.minecraft.world.level.biome.Biome"
        private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
        private const val TOOL_RULE = "net.minecraft.world.item.component.Tool.Rule"
        private const val REGISTRY = "net.minecraft.core.Registry"
        private const val CAULDRON_INTERACTIONS_CLASS = "net.minecraft.core.cauldron.CauldronInteractions"

        private val VILLAGER_PROFESSIONS = setOf(
            "net.minecraft.world.entity.npc.VillagerProfession",
            "net.minecraft.world.entity.npc.villager.VillagerProfession"
        )
        private val PLAYER_PREDICATE_BUILDERS = setOf(
            "net.minecraft.advancements.critereon.PlayerPredicate.Builder",
            "net.minecraft.advancements.criterion.PlayerPredicate.Builder"
        )
        private val BLOCK_PREDICATE_BUILDERS = setOf(
            "net.minecraft.advancements.critereon.BlockPredicate.Builder",
            "net.minecraft.advancements.criterion.BlockPredicate.Builder"
        )
        private val ENTITY_PREDICATE_BUILDERS = setOf(
            "net.minecraft.advancements.critereon.EntityPredicate.Builder",
            "net.minecraft.advancements.criterion.EntityPredicate.Builder"
        )
        private val ENTITY_EQUIPMENT_PREDICATES = setOf(
            "net.minecraft.advancements.critereon.EntityEquipmentPredicate",
            "net.minecraft.advancements.criterion.EntityEquipmentPredicate"
        )
        private val ENTITY_TYPE_PREDICATES = setOf(
            "net.minecraft.advancements.critereon.EntityTypePredicate",
            "net.minecraft.advancements.criterion.EntityTypePredicate"
        )
        private val ENTITY_SUB_PREDICATES = setOf(
            "net.minecraft.advancements.critereon.EntitySubPredicates",
            "net.minecraft.advancements.criterion.EntitySubPredicates"
        )
        private val TRIM_PATTERNS = setOf(
            "net.minecraft.world.item.armortrim.TrimPattern",
            "net.minecraft.world.item.equipment.trim.TrimPattern"
        )
        private val RESOURCE_LOCATIONS = setOf(
            "net.minecraft.resources.ResourceLocation",
            "net.minecraft.resources.Identifier"
        )
        private val HOLDER_LOOKUPS_FOR_PREFIX = setOf(
            "net.minecraft.core.HolderLookup",
            "net.minecraft.core.HolderGetter",
            "net.minecraft.core.HolderLookup.RegistryLookup",
            "net.minecraft.core.Registry"
        )
        private val HOLDER_GETTERS = HOLDER_LOOKUPS_FOR_PREFIX
        private val HOLDER_SETS = setOf(
            "net.minecraft.core.HolderSet",
            "net.minecraft.core.HolderSet.Named",
            "net.minecraft.core.HolderSet.Direct"
        )
        private val CAULDRON_INTERACTIONS = setOf(
            "net.minecraft.core.cauldron.CauldronInteraction"
        )
        private val CAULDRON_FILL_TARGETS = mapOf(
            "FILL_WATER" to "fillWaterInteraction",
            "FILL_LAVA" to "fillLavaInteraction",
            "FILL_POWDER_SNOW" to "fillPowderSnowInteraction"
        )
        private val HOLDER_LOOKUP_PROVIDERS = setOf(
            "net.minecraft.core.HolderLookup.Provider",
            "net.minecraft.core.RegistryAccess",
            "net.minecraft.core.RegistryAccess.Frozen"
        )
        private val BLOCK_ENTITY_SAVE_METHODS = setOf(
            "saveWithoutMetadata",
            "saveWithFullMetadata",
            "saveWithId",
            "saveCustomOnly"
        )
        private val VARIANT_SUB_PREDICATES = mapOf(
            "PAINTING" to "PAINTING_VARIANT",
            "CAT" to "CAT_VARIANT",
            "FROG" to "FROG_VARIANT",
            "WOLF" to "WOLF_VARIANT"
        )

        val names = listOf(
            "LootParams", "LootContextParams", "ScoreContents", "SelectorContents", "NbtContents",
            "BlockGetter", "DecoratedPotBlockEntity", "OctahedralGroup", "Instrument", "VillagerProfession",
            "DisplayInfo", "Style", "AdvancementRewards", "PlayerPredicate", "EntityTypePredicate",
            "EntitySubPredicates", "getCraftingRemainingItem", "getDefaultAttributeModifiers", "Inventory",
            "AttributeModifier", "Potion", "TrimPattern", "Biome", "saveWithoutMetadata",
            "BlockPredicate", "Tool", "EntityPredicate", "EntityEquipmentPredicate",
            "asTagAddingLookup", "getTags", "getHolderOrThrow", "CauldronInteraction",
            "LightEngine", "getLightBlockInto", "AttributeMap"
        )
    }
}
