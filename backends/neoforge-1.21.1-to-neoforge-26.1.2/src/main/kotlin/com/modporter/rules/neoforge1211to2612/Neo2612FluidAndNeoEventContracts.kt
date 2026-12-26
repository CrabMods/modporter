package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Rewrites NeoForge 1.21.1 RecipesUpdatedEvent listeners (non-RecipeCollection units) and
 * FluidIngredient / SingleFluidIngredient / TagFluidIngredient / SizedFluidIngredient /
 * CompoundFluidIngredient contracts to NeoForge 26.1.2 equivalents without reflection.
 */
internal class Neo2612FluidAndNeoEventContracts {
    private val fluidUsers = mutableSetOf<Path>()
    private val eventUsers = mutableSetOf<Path>()
    private val neoEventUsers = mutableSetOf<Path>()
    private val capUsers = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val fluidHelper = fluidHelper(project)
        val eventHelper = eventHelper(project)
        val neoEventHelper = neoEventHelper(project)
        val capHelper = capHelper(project)

        fun isSubtype(decl: ResolvedReferenceTypeDeclaration, targets: Set<String>): Boolean =
            decl.qualifiedName in targets ||
                runCatching { decl.allAncestors.any { it.qualifiedName in targets } }.getOrDefault(false)

        fun resolvedTypeFqn(expr: Expression): String? = runCatching {
            Neo2612Resolution.erased(expr, types)?.qualifiedName
                ?: Neo2612Resolution.type(expr, types).takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
        }.getOrNull()

        fun replaceWithFluidHelper(node: Node, method: String, args: List<Expression>) {
            fluidUsers.add(project)
            actions += node to {
                val call = MethodCallExpr(StaticJavaParser.parseExpression(fluidHelper), method)
                args.forEach { call.addArgument(it.clone()) }
                check(node.replace(call))
            }
        }

        // 1. RecipesUpdatedEvent (non-generated, non-RecipeCollection units)
        val isGenerated = pkg.startsWith("com.modporter.generated.")
        val hasRecipeCollection = unit.imports.any { it.nameAsString == OLD_RECIPE_COLLECTION }
        if (!isGenerated && !hasRecipeCollection) {
            val importedUpdated = unit.imports.singleOrNull { it.nameAsString == RECIPES_UPDATED_EVENT }
            val updatedTypeNodes = unit.findAll(ClassOrInterfaceType::class.java).filter { typeNode ->
                typeNode.nameAsString == "RecipesUpdatedEvent" &&
                    (importedUpdated != null && typeNode.scope.isEmpty ||
                        runCatching { typeNode.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName == RECIPES_UPDATED_EVENT }.getOrDefault(false))
            }
            if (importedUpdated != null || updatedTypeNodes.isNotEmpty()) {
                if (importedUpdated != null) {
                    actions += importedUpdated to { importedUpdated.setName(RECIPES_RECEIVED_EVENT) }
                }
                for (typeNode in updatedTypeNodes) {
                    actions += typeNode to {
                        if (typeNode.scope.isPresent) {
                            check(typeNode.replace(StaticJavaParser.parseClassOrInterfaceType(RECIPES_RECEIVED_EVENT)))
                        } else {
                            typeNode.setName("RecipesReceivedEvent")
                        }
                    }
                }
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "getRecipeManager" || call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeFqn = resolvedTypeFqn(scope)
                    if (scopeFqn == RECIPES_UPDATED_EVENT) {
                        eventUsers.add(project)
                        actions += call to {
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(eventHelper), "getRecipeManager")
                                .addArgument(scope.clone())
                            check(call.replace(replacement))
                        }
                    }
                }
                for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                    if (ref.identifier != "getRecipeManager") continue
                    val scope = ref.scope
                    val classification = runCatching {
                        Neo2612Resolution.referenceScopeClassification(scope, types)
                    }.getOrNull() ?: continue
                    if (!classification.type.isReferenceType ||
                        classification.type.asReferenceType().qualifiedName != RECIPES_UPDATED_EVENT
                    ) continue
                    eventUsers.add(project)
                    actions += ref to {
                        val replacement = if (classification.isTypeReference) {
                            StaticJavaParser.parseExpression<Expression>("$eventHelper::getRecipeManager")
                        } else {
                            StaticJavaParser.parseExpression<Expression>("() -> $eventHelper.getRecipeManager($scope)")
                        }
                        check(ref.replace(replacement))
                    }
                }
            }
        }

        fun replaceWithNeoEventHelper(node: Node, method: String, args: List<Expression>) {
            neoEventUsers.add(project)
            actions += node to {
                val call = MethodCallExpr(StaticJavaParser.parseExpression(neoEventHelper), method)
                args.forEach { call.addArgument(it.clone()) }
                check(node.replace(call))
            }
        }

        fun expectsPatchedComponentMap(call: MethodCallExpr): Boolean {
            return when (val parent = call.parentNode.orElse(null)) {
                is ReturnStmt -> {
                    val retType = call.findAncestor(MethodDeclaration::class.java).orElse(null)?.type ?: return false
                    runCatching { retType.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName == PATCHED_DATA_COMPONENT_MAP }.getOrDefault(false)
                }
                is VariableDeclarator -> parent.initializer.orElse(null) === call &&
                    runCatching { parent.type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName == PATCHED_DATA_COMPONENT_MAP }.getOrDefault(false)
                is AssignExpr -> parent.value === call &&
                    runCatching { parent.target.calculateResolvedType().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName == PATCHED_DATA_COMPONENT_MAP }.getOrDefault(false)
                else -> false
            }
        }

        fun expectsPrimitiveFloat(call: MethodCallExpr): Boolean {
            return when (val parent = call.parentNode.orElse(null)) {
                is ReturnStmt -> call.findAncestor(MethodDeclaration::class.java).orElse(null)?.typeAsString == "float"
                is VariableDeclarator -> parent.initializer.orElse(null) === call && parent.typeAsString == "float"
                is AssignExpr -> parent.value === call &&
                    runCatching { parent.target.calculateResolvedType().describe() == "float" }.getOrDefault(false)
                else -> false
            }
        }

        fun claimedBurnTimeCall(call: MethodCallExpr): Boolean {
            val receiver = call.scope.orElse(null)
            val body = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            val arg0 = call.getArgument(0)
            if (arg0.isNullLiteralExpr) {
                if (body.nameAsString == "burnFuel" && body.parameters.isEmpty()) return true
                if (body.parameters.any { it.typeAsString == "Level" }) return true
                val classOwner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (classOwner != null && classOwner.findAll(NameExpr::class.java).any { it.nameAsString == "level" }) return true
            } else if (receiver is NameExpr) {
                val local = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == receiver.nameAsString }
                val hand = local?.initializer?.orElse(null) as? MethodCallExpr
                val player = hand?.scope?.orElse(null) as? NameExpr
                if (hand?.nameAsString == "getItemInHand" && hand.arguments.size == 1 && player != null &&
                    body.parameters.any { it.nameAsString == player.nameAsString && it.typeAsString.substringAfterLast('.') == "Player" }
                ) return true
            }
            return false
        }

        // 2. FluidIngredient / SizedFluidIngredient / SizedIngredient / FluidStack / Events MethodCallExpr
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in CANDIDATE_METHOD_NAMES) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            val declaring = resolved?.declaringType()
            val callScope = call.scope.orElse(null)
            var staticTypeOwner: String? = null
            if (resolved == null && (callScope is NameExpr || callScope is FieldAccessExpr)) {
                val text = callScope.toString()
                val ctx = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(callScope, types)
                val isSymbol = runCatching { ctx.solveSymbol(text.substringBefore('.')).isSolved }.getOrDefault(false)
                if (!isSymbol) {
                    val solvedType = runCatching { ctx.solveType(text) }.getOrNull()
                    if (solvedType != null && solvedType.isSolved) {
                        staticTypeOwner = solvedType.correspondingDeclaration.qualifiedName
                    }
                }
            }
            val owner = declaring?.qualifiedName
                ?: staticTypeOwner
                ?: callScope?.let { scope ->
                    runCatching {
                        Neo2612Resolution.referenceScopeClassification(scope, types).type
                            .takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                    }.getOrNull() ?: resolvedTypeFqn(scope)
                }
            if (owner == null) continue
            val isStaticReceiver = resolved?.isStatic
                ?: (staticTypeOwner != null || callScope is TypeExpr)

            when (call.nameAsString) {
                "empty" -> {
                    if (call.arguments.isEmpty() && owner == FLUID_INGREDIENT && isStaticReceiver) {
                        replaceWithFluidHelper(call, "empty", emptyList())
                    }
                }
                "of" -> {
                    if (isStaticReceiver) {
                        when (owner) {
                            FLUID_INGREDIENT -> {
                                if (call.arguments.isEmpty()) {
                                    replaceWithFluidHelper(call, "empty", emptyList())
                                }
                            }
                            COMPOUND_FLUID_INGREDIENT -> {
                                if (call.arguments.size == 1 && resolvedTypeFqn(call.getArgument(0)) == "java.util.stream.Stream") {
                                    replaceWithFluidHelper(call, "compoundOf", listOf(call.getArgument(0)))
                                }
                            }
                            SIZED_FLUID_INGREDIENT -> {
                                when (call.arguments.size) {
                                    1 -> replaceWithFluidHelper(call, "sizedOf", listOf(call.getArgument(0)))
                                    2 -> {
                                        val param0 = resolved?.let { runCatching { it.getParam(0).type.describe() }.getOrNull() }
                                        val arg0 = resolvedTypeFqn(call.getArgument(0))
                                        if (param0 != FLUID && arg0 != FLUID) {
                                            replaceWithFluidHelper(call, "sizedOfTag", listOf(call.getArgument(0), call.getArgument(1)))
                                        }
                                    }
                                }
                            }
                            SIZED_INGREDIENT -> {
                                if (call.arguments.size == 2) {
                                    val param0 = resolved?.let { runCatching { it.getParam(0).type.describe() }.getOrNull() }
                                    val arg0Decl = runCatching {
                                        Neo2612Resolution.type(call.getArgument(0), types)
                                            .takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                                    }.getOrNull()
                                    val isItemLike = param0 == ITEM_LIKE || (arg0Decl != null && isSubtype(arg0Decl, setOf(ITEM_LIKE)))
                                    if (!isItemLike) {
                                        replaceWithFluidHelper(call, "sizedItemOfTag", listOf(call.getArgument(0), call.getArgument(1)))
                                    }
                                }
                            }
                        }
                    }
                }
                "single" -> {
                    if (call.arguments.size == 1 && owner == FLUID_INGREDIENT && isStaticReceiver) {
                        replaceWithFluidHelper(call, "single", listOf(call.getArgument(0)))
                    }
                }
                "tag" -> {
                    if (call.arguments.size == 1 && owner == FLUID_INGREDIENT && isStaticReceiver) {
                        replaceWithFluidHelper(call, "tag", listOf(call.getArgument(0)))
                    }
                }
                "isEmpty", "hasNoFluids", "getStacks" -> {
                    val isFluidSubtype = if (declaring != null) isSubtype(declaring, setOf(FLUID_INGREDIENT)) else owner == FLUID_INGREDIENT
                    if (call.arguments.isEmpty() && isFluidSubtype && !isStaticReceiver) {
                        val scope = call.scope.orElse(null) ?: continue
                        replaceWithFluidHelper(call, call.nameAsString, listOf(scope))
                    }
                }
                "getFluids" -> {
                    if (call.arguments.isEmpty() && owner == SIZED_FLUID_INGREDIENT && !isStaticReceiver) {
                        val scope = call.scope.orElse(null) ?: continue
                        replaceWithFluidHelper(call, "getFluids", listOf(scope))
                    }
                }
                "getItems" -> {
                    if (call.arguments.isEmpty() && owner == SIZED_INGREDIENT && !isStaticReceiver) {
                        val scope = call.scope.orElse(null) ?: continue
                        replaceWithFluidHelper(call, "getSizedItems", listOf(scope))
                    }
                }
                "getComponents" -> {
                    if (call.arguments.isEmpty() && owner == FLUID_STACK && !isStaticReceiver && expectsPatchedComponentMap(call)) {
                        val scope = call.scope.orElse(null) ?: continue
                        replaceWithFluidHelper(call, "getPatchedComponents", listOf(scope))
                    }
                }
                "extractHook" -> {
                    if (call.arguments.size == 2 && owner == "net.neoforged.neoforge.items.VanillaInventoryCodeHooks" && isStaticReceiver) {
                        replaceWithNeoEventHelper(call, "extractHook", listOf(call.getArgument(0), call.getArgument(1)))
                    }
                }
                "getBurnTime" -> {
                    if (call.arguments.size == 1 && !isStaticReceiver &&
                        owner == I_ITEM_STACK_EXTENSION && !claimedBurnTimeCall(call)
                    ) {
                        val scope = call.scope.orElse(null) ?: continue
                        replaceWithNeoEventHelper(call, "getBurnTime", listOf(scope, call.getArgument(0)))
                    }
                }
                "getFallDistance" -> {
                    if (call.arguments.isEmpty() && !isStaticReceiver && owner == FARMLAND_TRAMPLE_EVENT && expectsPrimitiveFloat(call)) {
                        actions += call to {
                            val clone = call.clone()
                            check(call.replace(StaticJavaParser.parseExpression<Expression>("((float) ($clone))")))
                        }
                    }
                }
                "setShieldDamage" -> {
                    if (call.arguments.size == 1 && !isStaticReceiver && owner == LIVING_SHIELD_BLOCK_EVENT) {
                        val arg0 = call.getArgument(0)
                        val argDesc = runCatching { Neo2612Resolution.type(arg0, types).describe() }.getOrNull()
                        if (argDesc in setOf("float", "double", "java.lang.Float", "java.lang.Double")) {
                            actions += call to {
                                val floored = MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.util.Mth"), "floor")
                                    .addArgument(arg0.clone())
                                check(arg0.replace(floored))
                            }
                        }
                    }
                }
                "getResult", "getObject" -> {
                    if (call.arguments.isEmpty() && !isStaticReceiver) {
                        val actionCall = call.scope.orElse(null) as? MethodCallExpr
                        if (actionCall != null && actionCall.nameAsString == "getAction" && actionCall.arguments.isEmpty()) {
                            val eventScope = actionCall.scope.orElse(null)
                            if (eventScope != null && resolvedTypeFqn(eventScope) == ARROW_NOCK_EVENT) {
                                val targetMethod = if (call.nameAsString == "getResult") "getArrowNockResult" else "getArrowNockObject"
                                replaceWithNeoEventHelper(call, targetMethod, listOf(eventScope))
                            }
                        }
                    }
                }
                "setAction" -> {
                    if (call.arguments.size == 1 && !isStaticReceiver && owner == ARROW_NOCK_EVENT) {
                        val arg0 = call.getArgument(0) as? ObjectCreationExpr
                        if (arg0 != null && arg0.arguments.size == 2 &&
                            arg0.type.nameAsString in setOf("InteractionResultHolder", "LegacyInteractionResultHolder")
                        ) {
                            replaceWithNeoEventHelper(arg0, "toArrowNockResult", listOf(arg0.getArgument(0), arg0.getArgument(1)))
                        }
                    }
                }
            }
        }

        // 3. MethodReferenceExpr: SizedFluidIngredient::of & CompoundFluidIngredient::of
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (ref.identifier != "of") continue
            val classification = runCatching {
                Neo2612Resolution.referenceScopeClassification(ref.scope, types)
            }.getOrNull() ?: continue
            if (!classification.isTypeReference || !classification.type.isReferenceType) continue
            val targetOwner = classification.type.asReferenceType().qualifiedName
            when (targetOwner) {
                SIZED_FLUID_INGREDIENT -> {
                    val tagParam = runCatching {
                        Neo2612Resolution.functionalParamType(ref, 2, 0, types, allowTypeVarArguments = true)
                    }.getOrNull()
                    if (tagParam == TAG_KEY) {
                        fluidUsers.add(project)
                        actions += ref to {
                            check(ref.replace(StaticJavaParser.parseExpression<Expression>("$fluidHelper::sizedOfTag")))
                        }
                    } else {
                        val singleParam = runCatching {
                            Neo2612Resolution.functionalParamType(ref, 1, 0, types, allowTypeVarArguments = true)
                        }.getOrNull()
                        if (singleParam == FLUID_STACK) {
                            fluidUsers.add(project)
                            actions += ref to {
                                check(ref.replace(StaticJavaParser.parseExpression<Expression>("$fluidHelper::sizedOf")))
                            }
                        }
                    }
                }
                COMPOUND_FLUID_INGREDIENT -> {
                    val streamParam = runCatching {
                        Neo2612Resolution.functionalParamType(ref, 1, 0, types, allowTypeVarArguments = true)
                    }.getOrNull()
                    if (streamParam == "java.util.stream.Stream") {
                        fluidUsers.add(project)
                        actions += ref to {
                            check(ref.replace(StaticJavaParser.parseExpression<Expression>("$fluidHelper::compoundOf")))
                        }
                    }
                }
            }
        }

        // 4. ObjectCreationExpr: new SingleFluidIngredient(...) & new TagFluidIngredient(...)
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation.arguments.size != 1) continue
            if (creation.type.nameAsString !in setOf("SingleFluidIngredient", "TagFluidIngredient")) continue
            val fqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            when (fqn) {
                SINGLE_FLUID_INGREDIENT -> replaceWithFluidHelper(creation, "single", listOf(creation.getArgument(0)))
                TAG_FLUID_INGREDIENT -> replaceWithFluidHelper(creation, "tag", listOf(creation.getArgument(0)))
            }
        }

        // 5. SwitchEntry pattern matching on TagFluidIngredient / SingleFluidIngredient
        val handledEntries = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<SwitchEntry, Boolean>())
        val tagImport = unit.imports.singleOrNull { it.nameAsString == TAG_FLUID_INGREDIENT }
        val singleImport = unit.imports.singleOrNull { it.nameAsString == SINGLE_FLUID_INGREDIENT }
        var hasRemainingTagRef = false
        var hasRemainingSingleRef = false

        for (typeNode in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (typeNode.nameAsString !in setOf("TagFluidIngredient", "SingleFluidIngredient")) continue
            val isSwitchPatternType = (typeNode.parentNode.orElse(null) as? TypePatternExpr)
                ?.parentNode?.orElse(null) is SwitchEntry
            if (isSwitchPatternType) continue
            val fqn = runCatching { typeNode.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull()
            if (fqn == TAG_FLUID_INGREDIENT || (fqn == null && tagImport != null && typeNode.nameAsString == "TagFluidIngredient")) {
                val parentCreation = typeNode.parentNode.orElse(null) as? ObjectCreationExpr
                if (parentCreation?.type !== typeNode) hasRemainingTagRef = true
            }
            if (fqn == SINGLE_FLUID_INGREDIENT || (fqn == null && singleImport != null && typeNode.nameAsString == "SingleFluidIngredient")) {
                val parentCreation = typeNode.parentNode.orElse(null) as? ObjectCreationExpr
                if (parentCreation?.type !== typeNode) hasRemainingSingleRef = true
            }
        }

        for (entry in unit.findAll(SwitchEntry::class.java)) {
            val pattern = entry.labels.singleOrNull() as? TypePatternExpr ?: continue
            val patternTypeFqn = runCatching {
                pattern.type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
            }.getOrNull()
            val kind = when {
                patternTypeFqn == TAG_FLUID_INGREDIENT ||
                    (patternTypeFqn == null && tagImport != null && pattern.type.asString() == "TagFluidIngredient") -> TAG_FLUID_INGREDIENT
                patternTypeFqn == SINGLE_FLUID_INGREDIENT ||
                    (patternTypeFqn == null && singleImport != null && pattern.type.asString() == "SingleFluidIngredient") -> SINGLE_FLUID_INGREDIENT
                else -> null
            } ?: continue
            handledEntries.add(entry)
            val varName = pattern.nameAsString
            val existingGuard = entry.guard.map { "($it)" }.orElse(null)
            val baseGuardStr = if (kind == TAG_FLUID_INGREDIENT) {
                "$varName.fluidSet().unwrapKey().isPresent()"
            } else {
                "$varName.fluidSet().unwrapKey().isEmpty() && $varName.fluidSet().size() == 1"
            }
            val fullGuardStr = if (existingGuard != null) "$baseGuardStr && $existingGuard" else baseGuardStr

            // Rewrite body calls BEFORE replacing the SwitchEntry (inner-before-outer or inside replacement)
            for (call in entry.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null) as? NameExpr ?: continue
                if (scope.nameAsString != varName) continue
                if (kind == TAG_FLUID_INGREDIENT && call.nameAsString == "tag") {
                    actions += call to {
                        check(call.replace(StaticJavaParser.parseExpression<Expression>("$varName.fluidSet().unwrapKey().orElseThrow()")))
                    }
                } else if (kind == SINGLE_FLUID_INGREDIENT && call.nameAsString == "fluid") {
                    actions += call to {
                        check(call.replace(StaticJavaParser.parseExpression<Expression>("$varName.fluidSet().get(0)")))
                    }
                }
            }

            actions += entry to {
                val simplePattern = TypePatternExpr(
                    NodeList(pattern.modifiers.map { it.clone() }),
                    StaticJavaParser.parseClassOrInterfaceType(SIMPLE_FLUID_INGREDIENT),
                    pattern.name.clone()
                )
                val guardExpr = if (fullGuardStr.contains("&&")) {
                    StaticJavaParser.parseExpression<BinaryExpr>(fullGuardStr)
                } else {
                    StaticJavaParser.parseExpression<Expression>(fullGuardStr)
                }
                val newStmts = NodeList(entry.statements.map { it.clone() })
                val newEntry = SwitchEntry(
                    NodeList<Expression>(simplePattern),
                    entry.type,
                    newStmts,
                    entry.isDefault,
                    guardExpr
                )
                check(entry.replace(newEntry))
            }
        }

        if (tagImport != null && !hasRemainingTagRef) {
            actions += tagImport to { tagImport.remove(); Unit }
        }
        if (singleImport != null && !hasRemainingSingleRef) {
            actions += singleImport to { singleImport.remove(); Unit }
        }

        // 6. Standalone Capabilities.{EnergyStorage,FluidHandler,ItemHandler}.* handles (excluding getCapability / register* calls)
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val fieldName = access.nameAsString
            if (fieldName !in setOf("BLOCK", "ENTITY", "ENTITY_AUTOMATION", "ITEM")) continue
            val groupScope = access.scope as? FieldAccessExpr ?: continue
            val groupName = groupScope.nameAsString
            if (groupName !in setOf("EnergyStorage", "FluidHandler", "ItemHandler")) continue
            val parentCall = access.parentNode.orElse(null) as? MethodCallExpr
            if (parentCall != null && parentCall.arguments.any { it === access } &&
                (parentCall.nameAsString == "getCapability" || parentCall.nameAsString.startsWith("register"))
            ) continue
            if (parentCall != null && parentCall.scope.orElse(null) === access && parentCall.nameAsString == "getCapability") continue
            if (groupName == "ItemHandler" && parentCall != null && parentCall.nameAsString == "create" &&
                parentCall.arguments.firstOrNull() === access &&
                runCatching { Neo2612Resolution.method(parentCall, types).declaringType().qualifiedName }.getOrNull() ==
                "net.neoforged.neoforge.capabilities.BlockCapabilityCache"
            ) continue
            val resolvedDeclOwner = runCatching {
                Neo2612Resolution.field(access, types).takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName
            }.getOrNull()
            val outerScope = groupScope.scope
            val outerOwner = runCatching {
                Neo2612Resolution.referenceScopeClassification(outerScope, types).type
                    .takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
            }.getOrNull()
            if (resolvedDeclOwner != "$CAPABILITIES.$groupName" && outerOwner != CAPABILITIES) continue
            capUsers.add(project)
            actions += access to {
                check(access.replace(StaticJavaParser.parseExpression<Expression>("$capHelper.$groupName.$fieldName")))
            }
        }

        return actions
    }

    private fun fluidHelper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Fluid ingredient adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.fluids.LegacyFluidIngredientAdapters"
    }

    private fun eventHelper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "RecipesUpdatedEvent adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.client.LegacyRecipesUpdatedAdapters"
    }

    private fun neoEventHelper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "NeoForge event adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.events.LegacyNeoForgeEventAdapters"
    }

    private fun capHelper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Capability handle adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.transfer.LegacyCapabilityHandles"
    }

    fun generated(project: Path): Map<Path, String> {
        val out = linkedMapOf<Path, String>()
        if (project in fluidUsers) {
            val qualified = fluidHelper(project)
            val template = requireNotNull(
                javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFluidIngredientAdapters.java.template")
            ).bufferedReader().use { it.readText() }
            out[project.resolve("src/main/java/${qualified.replace('.', '/')}.java")] =
                template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        }
        if (project in eventUsers) {
            val qualified = eventHelper(project)
            val template = requireNotNull(
                javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipesUpdatedAdapters.java.template")
            ).bufferedReader().use { it.readText() }
            out[project.resolve("src/main/java/${qualified.replace('.', '/')}.java")] =
                template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        }
        if (project in neoEventUsers) {
            val qualified = neoEventHelper(project)
            val template = requireNotNull(
                javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyNeoForgeEventAdapters.java.template")
            ).bufferedReader().use { it.readText() }
            out[project.resolve("src/main/java/${qualified.replace('.', '/')}.java")] =
                template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        }
        if (project in capUsers) {
            val qualified = capHelper(project)
            val template = requireNotNull(
                javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCapabilityHandles.java.template")
            ).bufferedReader().use { it.readText() }
            out[project.resolve("src/main/java/${qualified.replace('.', '/')}.java")] =
                template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        }
        return out
    }

    companion object {
        private const val OLD_RECIPE_COLLECTION = "net.minecraft.client.gui.screens.recipebook.RecipeCollection"
        private const val RECIPES_UPDATED_EVENT = "net.neoforged.neoforge.client.event.RecipesUpdatedEvent"
        private const val RECIPES_RECEIVED_EVENT = "net.neoforged.neoforge.client.event.RecipesReceivedEvent"
        private const val FLUID = "net.minecraft.world.level.material.Fluid"
        private const val TAG_KEY = "net.minecraft.tags.TagKey"
        private const val FLUID_STACK = "net.neoforged.neoforge.fluids.FluidStack"
        private const val FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.FluidIngredient"
        private const val SIMPLE_FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.SimpleFluidIngredient"
        private const val SINGLE_FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.SingleFluidIngredient"
        private const val TAG_FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.TagFluidIngredient"
        private const val COMPOUND_FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.CompoundFluidIngredient"
        private const val SIZED_FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient"
        private const val SIZED_INGREDIENT = "net.neoforged.neoforge.common.crafting.SizedIngredient"
        private const val ITEM_LIKE = "net.minecraft.world.level.ItemLike"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val I_ITEM_STACK_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemStackExtension"
        private const val PATCHED_DATA_COMPONENT_MAP = "net.minecraft.core.component.PatchedDataComponentMap"
        private const val FARMLAND_TRAMPLE_EVENT = "net.neoforged.neoforge.event.level.BlockEvent.FarmlandTrampleEvent"
        private const val LIVING_SHIELD_BLOCK_EVENT = "net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent"
        private const val ARROW_NOCK_EVENT = "net.neoforged.neoforge.event.entity.player.ArrowNockEvent"
        private const val CAPABILITIES = "net.neoforged.neoforge.capabilities.Capabilities"
        private val CANDIDATE_METHOD_NAMES = setOf(
            "empty", "of", "single", "tag", "isEmpty", "hasNoFluids", "getStacks", "getFluids",
            "getItems", "getComponents", "extractHook", "getBurnTime", "getFallDistance", "setShieldDamage",
            "getResult", "getObject", "setAction"
        )

        val names = listOf(
            "FluidIngredient",
            "SingleFluidIngredient",
            "TagFluidIngredient",
            "SizedFluidIngredient",
            "CompoundFluidIngredient",
            "SizedIngredient",
            "FluidStack",
            "RecipesUpdatedEvent",
            "VanillaInventoryCodeHooks",
            "extractHook",
            "getBurnTime",
            "FarmlandTrampleEvent",
            "LivingShieldBlockEvent",
            "ArrowNockEvent",
            "EnergyStorage",
            "FluidHandler",
            "ItemHandler"
        )
    }
}
