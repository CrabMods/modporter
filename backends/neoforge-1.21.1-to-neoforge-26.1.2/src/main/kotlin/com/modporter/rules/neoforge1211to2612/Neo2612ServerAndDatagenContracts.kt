package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * General 1.21.1 -> 26.1.2 server, biome, datagen, block-entity, entity, item, and recipe call compat contracts.
 */
internal class Neo2612ServerAndDatagenContracts {
    private var mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()
    private var hasModFilePackCandidates: () -> Boolean = { false }
    private val usedRecipeCompat = mutableSetOf<Path>()
    private val usedBiomeCompat = mutableSetOf<Path>()
    private val usedServerCompat = mutableSetOf<Path>()
    private val usedSkullCompat = mutableSetOf<Path>()
    private val usedVillagerTrades = mutableSetOf<Path>()
    private val usedNitrogenBossCompat = mutableSetOf<Path>()
    private val usedMilkBucket = mutableSetOf<Path>()
    private val usedClientInput = mutableSetOf<Path>()

    fun bindMixins(generatedMixins: Neo2612GeneratedMixins) {
        this.mixins = generatedMixins
    }

    fun bindModFilePacks(check: () -> Boolean) {
        this.hasModFilePackCandidates = check
    }

    fun usesRecipeCompat(project: Path): Boolean = project.toAbsolutePath().normalize() in usedRecipeCompat
    fun markRecipeCompatUsed(project: Path) {
        usedRecipeCompat.add(project.toAbsolutePath().normalize())
    }
    fun markVillagerTradesUsed(project: Path) {
        usedVillagerTrades.add(project.toAbsolutePath().normalize())
    }

    private fun pkgPrefix(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612"
    private fun recipeCompatFqn(project: Path) = "${pkgPrefix(project)}.recipes.LegacyRecipeCompat"
    private fun biomeCompatFqn(project: Path) = "${pkgPrefix(project)}.world.LegacyBiomeCompat"
    private fun serverCompatFqn(project: Path) = "${pkgPrefix(project)}.server.LegacyServerCompat"
    private fun skullCompatFqn(project: Path) = "${pkgPrefix(project)}.client.LegacySkullCompat"
    private fun villagerTradesFqn(project: Path) = "${pkgPrefix(project)}.server.LegacyVillagerTrades"
    private fun nitrogenBossCompatFqn(project: Path) = "${pkgPrefix(project)}.server.LegacyNitrogenBossCompat"
    private fun milkBucketFqn(project: Path) = "${pkgPrefix(project)}.items.LegacyMilkBucketItem"
    private fun clientInputFqn(project: Path) = "${pkgPrefix(project)}.client.LegacyClientInput"

    fun plan(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        reprints: MutableList<Expression> = mutableListOf(),
        replaced: (MethodCallExpr) -> Boolean = { false }
    ): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val skipped: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
        val typeEdits = mutableListOf<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>()

        planUnusedArmorItemImportCleanup(unit, actions)
        planRecipeAndBuilderCompat(project, unit, types, skipped, actions, replaced)
        planBiomes(project, unit, types, skipped, typeEdits, actions)
        planAdvancementsAndPredicates(project, unit, types, skipped, typeEdits, actions, reprints)
        planLootProviderStaticPredicates(unit, types, actions)
        planDatagenProviders(project, unit, types, skipped, typeEdits, actions)
        planFurnaces(project, unit, types, actions)
        planItemsBlocksAndEntities(project, unit, types, skipped, typeEdits, reprints, actions)
        planNitrogenContracts(project, unit, types, actions)
        planBatchA27ServerAndWorldgen(project, unit, types, skipped, actions)
        planHolderDyedSignAndFallContracts(unit, types, actions)
        planDebugValueSourceRegistrationShadowing(unit, types, actions)

        if (typeEdits.isNotEmpty()) {
            actions += Neo2612SafeTypeRewriter.planTypeReplacements(unit, typeEdits)
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        val out = linkedMapOf<Path, String>()
        val key = project.toAbsolutePath().normalize()
        if (key in usedRecipeCompat) {
            val fqn = recipeCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyRecipeCompat", fqn.substringBeforeLast('.'))
                    .replace("@DATAGEN_PACKAGE@", "${pkgPrefix(project)}.datagen")
        }
        if (key in usedBiomeCompat) {
            val fqn = biomeCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyBiomeCompat", fqn.substringBeforeLast('.'))
        }
        if (key in usedServerCompat) {
            val fqn = serverCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyServerCompat", fqn.substringBeforeLast('.'))
        }
        if (key in usedNitrogenBossCompat) {
            val fqn = nitrogenBossCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyNitrogenBossCompat", fqn.substringBeforeLast('.'))
        }
        if (key in usedSkullCompat) {
            val fqn = skullCompatFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacySkullCompat", fqn.substringBeforeLast('.'))
        }
        if (key in usedVillagerTrades) {
            val fqn = villagerTradesFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyVillagerTrades", fqn.substringBeforeLast('.'))
        }
        if (key in usedMilkBucket) {
            val fqn = milkBucketFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyMilkBucketItem", fqn.substringBeforeLast('.'))
        }
        if (key in usedClientInput) {
            val fqn = clientInputFqn(project)
            out[project.resolve("src/main/java/${fqn.replace('.', '/')}.java")] =
                loadTemplate("LegacyClientInput", fqn.substringBeforeLast('.'))
        }
        return out
    }

    private fun loadTemplate(name: String, pkg: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
            "Missing template $name"
        }.bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)

    private fun markRecipe(project: Path): String {
        usedRecipeCompat.add(project.toAbsolutePath().normalize())
        return recipeCompatFqn(project)
    }

    private fun markBiome(project: Path): String {
        usedBiomeCompat.add(project.toAbsolutePath().normalize())
        return biomeCompatFqn(project)
    }

    private fun markServer(project: Path): String {
        usedServerCompat.add(project.toAbsolutePath().normalize())
        return serverCompatFqn(project)
    }

    private fun markVillagerTrades(project: Path): String {
        usedVillagerTrades.add(project.toAbsolutePath().normalize())
        return villagerTradesFqn(project)
    }

    private fun markNitrogenBoss(project: Path): String {
        usedNitrogenBossCompat.add(project.toAbsolutePath().normalize())
        return nitrogenBossCompatFqn(project)
    }

    private fun markMilkBucket(project: Path): String {
        usedMilkBucket.add(project.toAbsolutePath().normalize())
        return milkBucketFqn(project)
    }

    private fun markClientInput(project: Path): String {
        usedClientInput.add(project.toAbsolutePath().normalize())
        return clientInputFqn(project)
    }

    private fun registerSkullMixin(project: Path): String = mixins.register(
        project,
        Neo2612GeneratedMixins.Mixin(
            "LegacySkullAccessorMixin",
            loadTemplate("LegacySkullAccessorMixin", mixins.packageName(project)),
            SKULL_BLOCK_ENTITY,
            "net/minecraft/world/level/block/entity/SkullBlockEntity.java",
            SKULL_BLOCK_ENTITY_SHA256,
            family = "Skull owner compatibility"
        )
    )

    private fun registerFurnaceMixin(project: Path): String = mixins.register(
        project,
        Neo2612GeneratedMixins.Mixin(
            "LegacyFurnaceAccessorMixin",
            loadTemplate("LegacyFurnaceAccessorMixin", mixins.packageName(project)),
            ABSTRACT_FURNACE_BLOCK_ENTITY,
            "net/minecraft/world/level/block/entity/AbstractFurnaceBlockEntity.java",
            ABSTRACT_FURNACE_SHA256,
            family = "AbstractFurnace field compatibility"
        )
    )

    private fun planUnusedArmorItemImportCleanup(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        val armorImport = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == ARMOR_ITEM } ?: return
        val hasTypeRef = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ArmorItem" }
        val hasNameRef = unit.findAll(NameExpr::class.java).any { it.nameAsString == "ArmorItem" }
        if (!hasTypeRef && !hasNameRef) {
            actions += armorImport to { armorImport.remove() }
        }
    }

    private fun isAbstractCookingFactoryType(type: ResolvedType): Boolean {
        if (!type.isReferenceType) return false
        val ref = type.asReferenceType()
        return ref.qualifiedName == ABSTRACT_COOKING_FACTORY ||
            runCatching { ref.allAncestors.any { it.qualifiedName == ABSTRACT_COOKING_FACTORY } }.getOrDefault(false)
    }

    private fun isAbstractCookingFactoryTarget(expr: Expression, types: TypeSolver): Boolean {
        val parent = expr.parentNode.orElse(null) ?: return false
        return when (parent) {
            is EnclosedExpr -> isAbstractCookingFactoryTarget(parent, types)
            is ConditionalExpr -> (parent.thenExpr === expr || parent.elseExpr === expr) &&
                isAbstractCookingFactoryTarget(parent, types)
            is VariableDeclarator -> parent.initializer.orElse(null) === expr &&
                runCatching { isAbstractCookingFactoryType(parent.type.resolve()) }.getOrDefault(false)
            is AssignExpr -> parent.value === expr &&
                runCatching { isAbstractCookingFactoryType(Neo2612Resolution.type(parent.target, types)) }.getOrDefault(false)
            is CastExpr -> parent.expression === expr &&
                runCatching { isAbstractCookingFactoryType(parent.type.resolve()) }.getOrDefault(false)
            is ReturnStmt -> {
                if (parent.expression.orElse(null) !== expr) return false
                var cursor = parent.parentNode.orElse(null)
                while (cursor != null) {
                    if (cursor is LambdaExpr) return false
                    if (cursor is CallableDeclaration<*>) {
                        return (cursor as? MethodDeclaration)?.let {
                            runCatching { isAbstractCookingFactoryType(it.type.resolve()) }.getOrDefault(false)
                        } ?: false
                    }
                    cursor = cursor.parentNode.orElse(null)
                }
                false
            }
            is MethodCallExpr -> {
                val idx = parent.arguments.indexOfFirst { it === expr }
                if (idx < 0) return false
                val resolved = runCatching { Neo2612Resolution.method(parent, types) }.getOrNull()
                if (resolved != null) {
                    val paramIdx = when {
                        idx < resolved.numberOfParams -> idx
                        resolved.hasVariadicParameter() && resolved.numberOfParams > 0 -> resolved.numberOfParams - 1
                        else -> return false
                    }
                    return runCatching { isAbstractCookingFactoryType(resolved.getParam(paramIdx).type) }.getOrDefault(false)
                }
                val receiverDecl: ResolvedReferenceTypeDeclaration = runCatching {
                    val scope = parent.scope.orElse(null)
                    val scopeType = if (scope != null) {
                        val classified = runCatching { Neo2612Resolution.referenceScopeClassification(scope, types) }.getOrNull()
                        classified?.type ?: Neo2612Resolution.type(scope, types)
                    } else {
                        val enclosing = parent.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            ?: return false
                        enclosing.resolve().let { com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl(it) }
                    }
                    if (!scopeType.isReferenceType) return false
                    scopeType.asReferenceType().typeDeclaration.orElse(null) ?: return false
                }.getOrNull() ?: return false
                val candidates = receiverDecl.allMethods.filter {
                    it.name == parent.nameAsString &&
                        it.declaration.numberOfParams == parent.arguments.size &&
                        !it.declaration.hasVariadicParameter()
                }
                if (candidates.size != 1) return false
                runCatching { isAbstractCookingFactoryType(candidates.single().declaration.getParam(idx).type) }.getOrDefault(false)
            }
            is ObjectCreationExpr -> {
                val idx = parent.arguments.indexOfFirst { it === expr }
                if (idx < 0) return false
                val resolved = runCatching { parent.resolve() }.getOrNull()
                if (resolved != null) {
                    val paramIdx = when {
                        idx < resolved.numberOfParams -> idx
                        resolved.hasVariadicParameter() && resolved.numberOfParams > 0 -> resolved.numberOfParams - 1
                        else -> return false
                    }
                    return runCatching { isAbstractCookingFactoryType(resolved.getParam(paramIdx).type) }.getOrDefault(false)
                }
                val typeDecl = runCatching {
                    parent.type.resolve().asReferenceType().typeDeclaration.orElse(null)
                }.getOrNull() ?: return false
                val candidates = typeDecl.constructors.filter {
                    it.numberOfParams == parent.arguments.size && !it.hasVariadicParameter()
                }
                if (candidates.size != 1) return false
                runCatching { isAbstractCookingFactoryType(candidates.single().getParam(idx).type) }.getOrDefault(false)
            }
            else -> false
        }
    }

    private fun planRecipeAndBuilderCompat(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        actions: MutableList<Pair<Node, () -> Unit>>,
        replaced: (MethodCallExpr) -> Boolean
    ) {
        // ShapedRecipePattern 4-arg ctor (int, int, NonNullList<Ingredient>, Optional<Data>)
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 4 || creation.anonymousClassBody.isPresent) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn != SHAPED_RECIPE_PATTERN) continue
            val arg2Type = runCatching { Neo2612Resolution.type(creation.getArgument(2), types) }.getOrNull() ?: continue
            val desc = arg2Type.describe()
            if ("Optional<net.minecraft.world.item.crafting.Ingredient>" in desc) continue
            val compat = markRecipe(project)
            actions += creation to {
                val args = creation.arguments.map { it.clone() }
                creation.replace(
                    MethodCallExpr(StaticJavaParser.parseExpression(compat), "createShapedPattern", NodeList(args))
                )
            }
        }

        // RecipeBuilder subclasses: defaultId() and save(RecipeOutput, ResourceKey<Recipe<?>>)
        // Only apply when RecipeBuilder has the 1.21.1 Item getResult() contract (skips minimal mock stubs).
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            val builderAncestor = runCatching { resolved.allAncestors.firstOrNull { it.qualifiedName == RECIPE_BUILDER } }.getOrNull() ?: continue
            val builderDecl = builderAncestor.typeDeclaration.orElse(null) ?: continue
            if (builderDecl.declaredMethods.none { it.name == "getResult" && it.numberOfParams == 0 }) continue
            val ownGetResult = decl.methods.firstOrNull { it.nameAsString == "getResult" && it.parameters.isEmpty() }
            val hasConcreteGetResult = ownGetResult != null && !ownGetResult.isAbstract ||
                resolved.allMethods.any { it.name == "getResult" && it.paramTypes.isEmpty() && !it.declaration.isAbstract }
            if (!hasConcreteGetResult) continue

            for (method in decl.methods) {
                if (method.nameAsString == "getResult" && method.parameters.isEmpty()) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (method.nameAsString == "save" && method.parameters.size == 2 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == RECIPE_OUTPUT &&
                    runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull() in setOf(RESOURCE_LOCATION, IDENTIFIER)
                ) {
                    val param = method.getParameter(1)
                    val outputParam = method.getParameter(0).nameAsString
                    val oldName = param.nameAsString
                    val body = method.body.orElse(null)
                    val keyName = uniqueName(usedNames(method), "modporterRecipeKey")
                    val rewrittenAcceptArgs: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
                    val acceptCalls = body?.findAll(MethodCallExpr::class.java)?.filter { accept ->
                        accept.nameAsString == "accept" && accept.arguments.size >= 2 &&
                            (accept.getArgument(0) as? NameExpr)?.nameAsString == oldName &&
                            runCatching { accept.scope.orElse(null)?.calculateResolvedType()?.describe() }.getOrNull()
                                ?.let { it == RECIPE_OUTPUT || it.endsWith(".ConditionalRecipeOutput") } != false &&
                            accept.scope.orElse(null)?.let { (it as? NameExpr)?.nameAsString == outputParam } != false
                    }.orEmpty()
                    acceptCalls.forEach { rewrittenAcceptArgs += it.getArgument(0) }
                    val keyCalls = body?.findAll(MethodCallExpr::class.java)?.filter { call ->
                        call.arguments.size == 1 && (call.getArgument(0) as? NameExpr)?.nameAsString == oldName &&
                            when (call.nameAsString) {
                                "unlocked" -> runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ==
                                    "net.minecraft.advancements.critereon.RecipeUnlockedTrigger"
                                "recipe", "addRecipe" -> runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ==
                                    "net.minecraft.advancements.AdvancementRewards.Builder"
                                else -> false
                            }
                    }.orEmpty()
                    keyCalls.forEach {
                        rewrittenAcceptArgs += it.getArgument(0)
                        skipped += it
                    }
                    val needsIdentifierAlias = body != null && body.findAll(NameExpr::class.java).any { n ->
                        n.nameAsString == oldName && n !in rewrittenAcceptArgs
                    }
                    actions += method to {
                        param.setName(keyName)
                        param.setType(StaticJavaParser.parseType("net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>>"))
                        for (accept in acceptCalls) {
                            accept.setArgument(0, NameExpr(keyName))
                        }
                        for (keyCall in keyCalls) {
                            keyCall.setArgument(0, NameExpr(keyName))
                        }
                        if (body != null && needsIdentifierAlias) {
                            body.statements.addFirst(
                                StaticJavaParser.parseStatement("final net.minecraft.resources.Identifier $oldName = $keyName.identifier();")
                            )
                        }
                    }
                }
            }
            val shouldAddDefaultId = decl.methods.none { it.nameAsString == "defaultId" && it.parameters.isEmpty() } &&
                resolved.allMethods.none { it.name == "defaultId" && it.paramTypes.isEmpty() && !it.declaration.isAbstract } &&
                ((ownGetResult != null && !ownGetResult.isAbstract) || !decl.isAbstract)
            if (shouldAddDefaultId) {
                val compat = markRecipe(project)
                actions += decl to {
                    decl.addMember(
                        StaticJavaParser.parseMethodDeclaration(
                            "@Override public net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> defaultId() { return $compat.defaultRecipeId(this.getResult()); }"
                        )
                    )
                }
            }
        }

        // ShapedRecipe subclasses (super ctor with 4 or 5 args, getSerializer, getIngredients)
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            if (!isSubtype(resolved, SHAPED_RECIPE) || resolved.qualifiedName == SHAPED_RECIPE) continue
            for (ctor in decl.constructors) {
                val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (inv.isThis || inv.arguments.size !in 4..5) continue
                val compat = markRecipe(project)
                val origResult = inv.getArgument(3)
                val unwrapItemStackCtor = origResult is ObjectCreationExpr &&
                    origResult.arguments.size in 1..2 &&
                    (runCatching { origResult.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_STACK ||
                        origResult.type.nameAsString == "ItemStack") &&
                    runCatching { Neo2612Resolution.type(origResult.getArgument(0), types).describe() }.getOrNull() != ITEM_STACK
                actions += inv to {
                    val groupExpr = inv.getArgument(0).clone()
                    val catExpr = inv.getArgument(1).clone()
                    val patExpr = inv.getArgument(2).clone()
                    val resultArg = inv.getArgument(3)
                    val resultTemplateExpr: Expression = if (unwrapItemStackCtor && resultArg is ObjectCreationExpr && resultArg.arguments.size in 1..2) {
                        val itemArg = resultArg.getArgument(0).clone()
                        val countArg = if (resultArg.arguments.size == 2) resultArg.getArgument(1).clone().toString() else "1"
                        StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder($itemArg, $countArg)")
                    } else {
                        StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder(${resultArg.clone()})")
                    }
                    val notifExpr: Expression = if (inv.arguments.size == 5) inv.getArgument(4).clone() else StaticJavaParser.parseExpression("true")
                    inv.setArguments(
                        NodeList(
                            StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.Recipe.CommonInfo($notifExpr)"),
                            StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.CraftingRecipe.CraftingBookInfo($catExpr, $groupExpr)"),
                            patExpr,
                            resultTemplateExpr
                        )
                    )
                }
            }
            for (method in decl.methods) {
                if (method.nameAsString == "getIngredients" && method.parameters.isEmpty()) {
                    val retDesc = runCatching { method.type.resolve().describe() }.getOrNull()
                    actions += method to {
                        method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        if (retDesc != null && retDesc.startsWith("net.minecraft.core.NonNullList")) {
                            method.setName("modporter\$legacyGetIngredients")
                        }
                    }
                }
                if (method.nameAsString == "getResultItem" && method.parameters.size == 1 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == HOLDER_LOOKUP_PROVIDER
                ) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == "net.minecraft.world.item.crafting.CraftingInput" &&
                    runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull() == HOLDER_LOOKUP_PROVIDER
                ) {
                    val regName = method.getParameter(1).nameAsString
                    val bodyUsed = method.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == regName } }.orElse(false)
                    actions += method to {
                        method.parameters.removeAt(1)
                        if (bodyUsed) {
                            method.body.ifPresent { b ->
                                b.statements.addFirst(StaticJavaParser.parseStatement("final $HOLDER_LOOKUP_PROVIDER $regName = net.minecraft.core.RegistryAccess.EMPTY;"))
                            }
                        }
                    }
                }
                if (method.nameAsString == "getType" && method.parameters.isEmpty()) {
                    val retDesc = runCatching { method.type.resolve().describe() }.getOrNull()
                    if (retDesc != null && retDesc.startsWith("net.minecraft.world.item.crafting.RecipeType<") &&
                        retDesc != "net.minecraft.world.item.crafting.RecipeType<net.minecraft.world.item.crafting.CraftingRecipe>"
                    ) {
                        val compat = markRecipe(project)
                        actions += method to {
                            method.setType(StaticJavaParser.parseType("net.minecraft.world.item.crafting.RecipeType<net.minecraft.world.item.crafting.CraftingRecipe>"))
                            method.body.ifPresent { body ->
                                body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).forEach { ret ->
                                    ret.expression.ifPresent { e ->
                                        ret.removeExpression()
                                        ret.setExpression(
                                            MethodCallExpr(StaticJavaParser.parseExpression(compat), "asCraftingRecipeType", NodeList(e))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (method.nameAsString == "getSerializer" && method.parameters.isEmpty()) {
                    val retDesc = runCatching { method.type.resolve().describe() }.getOrNull()
                    if (retDesc != null && retDesc != "net.minecraft.world.item.crafting.RecipeSerializer<$SHAPED_RECIPE>") {
                        val compat = markRecipe(project)
                        actions += method to {
                            method.setType(StaticJavaParser.parseType("net.minecraft.world.item.crafting.RecipeSerializer<$SHAPED_RECIPE>"))
                            method.body.ifPresent { body ->
                                body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).forEach { ret ->
                                    ret.expression.ifPresent { e ->
                                        ret.removeExpression()
                                        ret.setExpression(
                                            MethodCallExpr(StaticJavaParser.parseExpression(compat), "asShapedSerializer", NodeList(e))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ShapelessRecipe subclasses (4-arg super ctor, getSerializer, getIngredients, getResultItem, assemble)
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            if (!isSubtype(resolved, SHAPELESS_RECIPE) || resolved.qualifiedName == SHAPELESS_RECIPE) continue
            for (ctor in decl.constructors) {
                val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (inv.isThis || inv.arguments.size != 4) continue
                val firstDesc = runCatching { Neo2612Resolution.type(inv.getArgument(0), types).describe() }.getOrNull()
                if (firstDesc == RECIPE_COMMON_INFO) continue
                val compat = markRecipe(project)
                val origResult = inv.getArgument(2)
                val unwrapItemStackCtor = origResult is ObjectCreationExpr &&
                    origResult.arguments.size in 1..2 &&
                    (runCatching { origResult.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_STACK ||
                        origResult.type.nameAsString == "ItemStack") &&
                    runCatching { Neo2612Resolution.type(origResult.getArgument(0), types).describe() }.getOrNull() != ITEM_STACK
                actions += inv to {
                    val groupExpr = inv.getArgument(0).clone()
                    val catExpr = inv.getArgument(1).clone()
                    val resultArg = inv.getArgument(2)
                    val resultTemplateExpr: Expression = if (unwrapItemStackCtor && resultArg is ObjectCreationExpr && resultArg.arguments.size in 1..2) {
                        val itemArg = resultArg.getArgument(0).clone()
                        val countArg = if (resultArg.arguments.size == 2) resultArg.getArgument(1).clone().toString() else "1"
                        StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder($itemArg, $countArg)")
                    } else {
                        StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder(${resultArg.clone()})")
                    }
                    val ingExpr = inv.getArgument(3).clone()
                    inv.setArguments(
                        NodeList(
                            StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.Recipe.CommonInfo(true)"),
                            StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.CraftingRecipe.CraftingBookInfo($catExpr, $groupExpr)"),
                            resultTemplateExpr,
                            ingExpr
                        )
                    )
                }
            }
            for (method in decl.methods) {
                if (method.nameAsString == "getIngredients" && method.parameters.isEmpty()) {
                    val retDesc = runCatching { method.type.resolve().describe() }.getOrNull()
                    actions += method to {
                        method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        if (retDesc != null && retDesc.startsWith("net.minecraft.core.NonNullList")) {
                            method.setName("modporter\$legacyGetIngredients")
                        }
                    }
                }
                if (method.nameAsString == "getResultItem" && method.parameters.size == 1 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == HOLDER_LOOKUP_PROVIDER
                ) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == "net.minecraft.world.item.crafting.CraftingInput" &&
                    runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull() == HOLDER_LOOKUP_PROVIDER
                ) {
                    val regName = method.getParameter(1).nameAsString
                    val bodyUsed = method.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == regName } }.orElse(false)
                    actions += method to {
                        method.parameters.removeAt(1)
                        if (bodyUsed) {
                            method.body.ifPresent { b ->
                                b.statements.addFirst(StaticJavaParser.parseStatement("final $HOLDER_LOOKUP_PROVIDER $regName = net.minecraft.core.RegistryAccess.EMPTY;"))
                            }
                        }
                    }
                }
                if (method.nameAsString == "getSerializer" && method.parameters.isEmpty()) {
                    val retDesc = runCatching { method.type.resolve().describe() }.getOrNull()
                    if (retDesc != null && retDesc != "net.minecraft.world.item.crafting.RecipeSerializer<$SHAPELESS_RECIPE>") {
                        val compat = markRecipe(project)
                        actions += method to {
                            method.setType(StaticJavaParser.parseType("net.minecraft.world.item.crafting.RecipeSerializer<$SHAPELESS_RECIPE>"))
                            method.body.ifPresent { body ->
                                body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).forEach { ret ->
                                    ret.expression.ifPresent { e ->
                                        ret.removeExpression()
                                        ret.setExpression(
                                            MethodCallExpr(StaticJavaParser.parseExpression(compat), "asShapelessSerializer", NodeList(e))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Direct vanilla recipe constructor calls and cooking factory references (26.1.2 CommonInfo + BookInfo + ItemStackTemplate)
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            when (createdFqn) {
                BLASTING_RECIPE, CAMPFIRE_COOKING_RECIPE, SMELTING_RECIPE, SMOKING_RECIPE -> {
                    if (creation.arguments.size != 6) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                    if (arg0Desc == RECIPE_COMMON_INFO) continue
                    val compat = markRecipe(project)
                    actions += creation to {
                        val groupExpr = creation.getArgument(0).clone()
                        val catExpr = creation.getArgument(1).clone()
                        val ingExpr = creation.getArgument(2).clone()
                        val resExpr = creation.getArgument(3).clone()
                        val xpExpr = creation.getArgument(4).clone()
                        val timeExpr = creation.getArgument(5).clone()
                        creation.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.Recipe.CommonInfo(true)"),
                                StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.AbstractCookingRecipe.CookingBookInfo($catExpr, $groupExpr)"),
                                ingExpr,
                                StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder($resExpr)"),
                                xpExpr,
                                timeExpr
                            )
                        )
                    }
                }
                STONECUTTER_RECIPE -> {
                    if (creation.arguments.size != 3) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                    if (arg0Desc == RECIPE_COMMON_INFO) continue
                    val compat = markRecipe(project)
                    actions += creation to {
                        val ingExpr = creation.getArgument(1).clone()
                        val resExpr = creation.getArgument(2).clone()
                        creation.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.Recipe.CommonInfo(true)"),
                                ingExpr,
                                StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder($resExpr)")
                            )
                        )
                    }
                }
                SHAPED_RECIPE -> {
                    if (creation.arguments.size !in 4..5) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                    if (arg0Desc == RECIPE_COMMON_INFO) continue
                    val compat = markRecipe(project)
                    actions += creation to {
                        val groupExpr = creation.getArgument(0).clone()
                        val catExpr = creation.getArgument(1).clone()
                        val patExpr = creation.getArgument(2).clone()
                        val resExpr = creation.getArgument(3).clone()
                        val notifExpr: Expression = if (creation.arguments.size == 5) creation.getArgument(4).clone() else StaticJavaParser.parseExpression("true")
                        creation.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.Recipe.CommonInfo($notifExpr)"),
                                StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.CraftingRecipe.CraftingBookInfo($catExpr, $groupExpr)"),
                                patExpr,
                                StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder($resExpr)")
                            )
                        )
                    }
                }
                SHAPELESS_RECIPE -> {
                    if (creation.arguments.size != 4) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                    if (arg0Desc == RECIPE_COMMON_INFO) continue
                    val compat = markRecipe(project)
                    actions += creation to {
                        val groupExpr = creation.getArgument(0).clone()
                        val catExpr = creation.getArgument(1).clone()
                        val resExpr = creation.getArgument(2).clone()
                        val ingExpr = creation.getArgument(3).clone()
                        creation.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.Recipe.CommonInfo(true)"),
                                StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.CraftingRecipe.CraftingBookInfo($catExpr, $groupExpr)"),
                                StaticJavaParser.parseExpression("$compat.stackTemplateOrPlaceholder($resExpr)"),
                                ingExpr
                            )
                        )
                    }
                }
                SMITHING_TRANSFORM_RECIPE -> {
                    if (creation.arguments.size != 4) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                    if (arg0Desc == RECIPE_COMMON_INFO) continue
                    val compat = markRecipe(project)
                    actions += creation to {
                        val args = creation.arguments.map { it.clone() }
                        creation.replace(
                            MethodCallExpr(StaticJavaParser.parseExpression(compat), "createSmithingTransformRecipe", NodeList(args))
                        )
                    }
                }
            }
        }
        for (ref in unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
            if (ref.identifier != "new") continue
            val classification = runCatching {
                Neo2612Resolution.referenceScopeClassification(ref.scope, types)
            }.getOrNull() ?: continue
            if (!classification.isTypeReference || !classification.type.isReferenceType) continue
            val owner = classification.type.asReferenceType().qualifiedName
            val helperMethod = when (owner) {
                BLASTING_RECIPE -> "newBlastingRecipe"
                CAMPFIRE_COOKING_RECIPE -> "newCampfireCookingRecipe"
                SMELTING_RECIPE -> "newSmeltingRecipe"
                SMOKING_RECIPE -> "newSmokingRecipe"
                else -> null
            } ?: continue
            if (isAbstractCookingFactoryTarget(ref, types)) continue
            val compat = markRecipe(project)
            actions += ref to {
                val parsed = StaticJavaParser.parseExpression<Expression>("$compat::$helperMethod")
                check(ref.replace(parsed))
            }
        }

        // Method calls: Ingredient#getItems, Ingredient.of(ItemStack[]/Stream<ItemStack>), Recipe#canCraftInDimensions/isIncomplete/getIngredients/getToastSymbol, RecipeBuilder
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            when (name) {
                "getItems" -> {
                    if (replaced(call)) continue
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != INGREDIENT) continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "getItems", NodeList(scope.clone())))
                    }
                }
                "of" -> {
                    if (replaced(call)) continue
                    if (call.arguments.isEmpty()) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != INGREDIENT || !resolved.isStatic) continue
                    val argDesc = runCatching { Neo2612Resolution.type(call.getArgument(0), types).describe() }.getOrNull() ?: continue
                    if (argDesc == ITEM_STACK || argDesc == "$ITEM_STACK[]" || argDesc == "java.util.stream.Stream<$ITEM_STACK>") {
                        val compat = markRecipe(project)
                        actions += call to {
                            // Datagen still has to migrate stack allocations inside the original arguments.
                            call.setScope(StaticJavaParser.parseExpression(compat))
                            call.setName("ingredientOfStacks")
                        }
                    }
                }
                "setHelper" -> {
                    if (call.arguments.size != 2) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    val receiverMatch = owner == "com.aetherteam.nitrogen.recipe.BlockStateRecipeUtil" ||
                        (owner == null && (call.scope.orElse(null) as? NameExpr)?.nameAsString == "BlockStateRecipeUtil")
                    if (!receiverMatch) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(call.getArgument(0), types).describe() }.getOrNull()
                    if (arg0Desc != null && "Property.Value" in arg0Desc) continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "setPropertyHelper",
                                NodeList(call.getArgument(0).clone(), call.getArgument(1).clone())
                            )
                        )
                    }
                }
                "getIngredients" -> {
                    if (replaced(call)) continue
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (scope is SuperExpr) continue
                    val resolvedOwner = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull()
                    val owner = resolvedOwner ?: Neo2612Resolution.unwrapReferenceDecl(scope, types)
                        ?: continue
                    if (!isSubtype(owner, RECIPE)) continue
                    val singleOwners = setOf(
                        RECIPE,
                        SHAPED_RECIPE,
                        "net.minecraft.world.item.crafting.SingleItemRecipe",
                        "net.minecraft.world.item.crafting.AbstractCookingRecipe"
                    )
                    val skipProjectOverride = if (resolvedOwner != null) {
                        owner.qualifiedName !in singleOwners &&
                            !isSubtype(owner, "net.minecraft.world.item.crafting.CraftingRecipe")
                    } else {
                        owner.qualifiedName !in singleOwners &&
                            !isSubtype(owner, "net.minecraft.world.item.crafting.CraftingRecipe") &&
                            !runCatching { owner.declaredMethods.none { it.name == "getIngredients" && it.numberOfParams == 0 } }.getOrDefault(false)
                    }
                    if (skipProjectOverride) continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "getIngredients", NodeList(scope.clone())))
                    }
                }
                "canCraftInDimensions" -> {
                    if (call.arguments.size != 2) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (scope is SuperExpr) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull()
                        ?: runCatching { Neo2612Resolution.type(scope, types) }
                            .getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                        ?: continue
                    if (!isSubtype(owner, RECIPE)) continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "canCraftInDimensions",
                                NodeList(scope.clone(), call.getArgument(0).clone(), call.getArgument(1).clone())
                            )
                        )
                    }
                }
                "isIncomplete" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (scope is SuperExpr) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull()
                        ?: runCatching { Neo2612Resolution.type(scope, types) }
                            .getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                        ?: continue
                    if (!isSubtype(owner, RECIPE)) continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "isIncomplete", NodeList(scope.clone())))
                    }
                }
                "ingredients" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
                    if (owner != "net.minecraft.world.item.crafting.ShapedRecipePattern") continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "patternIngredients", NodeList(scope.clone())))
                    }
                }
                "getDefaultRecipeId" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic || resolved.declaringType().qualifiedName != RECIPE_BUILDER) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(call.getArgument(0), types).describe() }.getOrNull() ?: continue
                    if ("ItemInstance" in arg0Desc || arg0Desc == ITEM_STACK || arg0Desc == "net.minecraft.world.item.ItemStackTemplate") continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "defaultRecipeLocation", NodeList(call.getArgument(0).clone())))
                    }
                }
                "getToastSymbol" -> {
                    if (replaced(call)) continue
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (scope is SuperExpr) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull()
                        ?: runCatching { Neo2612Resolution.type(scope, types) }
                            .getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                        ?: continue
                    if (!isSubtype(owner, RECIPE)) continue
                    val compat = markRecipe(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "getToastSymbol", NodeList(scope.clone())))
                    }
                }
            }
        }
    }

    private fun planBiomes(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        typeEdits: MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        for (imp in unit.imports) {
            if (imp.nameAsString == AMBIENT_PARTICLE_OLD) {
                actions += imp to { imp.setName(AMBIENT_PARTICLE_NEW) }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn == AMBIENT_PARTICLE_OLD) {
                cit.findAll(Node::class.java).forEach { skipped += it }
                typeEdits += cit to { _ -> StaticJavaParser.parseClassOrInterfaceType(AMBIENT_PARTICLE_NEW) }
            }
        }

        val movedEffectsMethods = setOf(
            "fogColor", "waterFogColor", "skyColor", "ambientParticle",
            "ambientLoopSound", "ambientMoodSound", "ambientAdditionsSound", "backgroundMusic"
        )
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            when {
                name in movedEffectsMethods -> {
                    if (call.scope.isEmpty) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != BIOME_EFFECTS_BUILDER) continue
                    val compat = markBiome(project)
                    actions += call to {
                        val liveScope = call.scope.orElseThrow().clone()
                        val args = NodeList<Expression>(liveScope)
                        call.arguments.forEach { args.add(it.clone()) }
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), name, args))
                    }
                }
                name == "build" && call.arguments.isEmpty() -> {
                    if (call.scope.isEmpty) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != BIOME_EFFECTS_BUILDER) continue
                    val compat = markBiome(project)
                    actions += call to {
                        val liveScope = call.scope.orElseThrow().clone()
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "buildEffects", NodeList(liveScope)))
                    }
                }
                name == "specialEffects" && call.arguments.size == 1 -> {
                    if (call.scope.isEmpty) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != BIOME_BUILDER) continue
                    val compat = markBiome(project)
                    actions += call to {
                        val liveScope = call.scope.orElseThrow().clone()
                        val liveArg = call.getArgument(0).clone()
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "applySpecialEffects",
                                NodeList(liveScope, liveArg)
                            )
                        )
                    }
                }
                name == "getBackgroundMusic" && call.arguments.isEmpty() -> {
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != BIOME) continue
                    val compat = markBiome(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "getBackgroundMusic", NodeList(scope.clone())))
                    }
                }
                (name == "warmEnoughToRain" || name == "getPrecipitationAt") && call.arguments.size == 1 -> {
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != BIOME) continue
                    val levelExpr = findInScopeExpression(call, LEVEL_READER)
                    if (levelExpr != null) {
                        actions += call to {
                            call.addArgument(MethodCallExpr(levelExpr.clone(), "getSeaLevel"))
                        }
                    } else {
                        val compat = markBiome(project)
                        actions += call to {
                            call.replace(
                                MethodCallExpr(StaticJavaParser.parseExpression(compat), name, NodeList(scope.clone(), call.getArgument(0).clone()))
                            )
                        }
                    }
                }
                name == "addDefaultSeagrass" && call.arguments.size == 1 -> {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != BIOME_DEFAULT_FEATURES || !resolved.isStatic) continue
                    val compat = markBiome(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "addDefaultSeagrass",
                                NodeList(call.getArgument(0).clone())
                            )
                        )
                    }
                }
            }
        }
        val removedBiomeTags = setOf("WITHOUT_PATROL_SPAWNS", "SNOW_GOLEM_MELTS", "HAS_CLOSER_WATER_FOG")
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString !in removedBiomeTags) continue
            val scopeStr = fa.scope.toString()
            val resolvedOwner = runCatching { fa.resolve().asField().declaringType().qualifiedName }.getOrNull()
            if (resolvedOwner != "net.minecraft.tags.BiomeTags" &&
                !(scopeStr in setOf("BiomeTags", "net.minecraft.tags.BiomeTags") &&
                    (scopeStr == "net.minecraft.tags.BiomeTags" || unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.tags.BiomeTags" }))) continue
            val tagPath = fa.nameAsString.lowercase()
            actions += fa to {
                fa.replace(StaticJavaParser.parseExpression(
                    "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BIOME, net.minecraft.resources.Identifier.withDefaultNamespace(\"$tagPath\"))"
                ))
            }
        }
    }

    private fun planAdvancementsAndPredicates(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        typeEdits: MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>,
        actions: MutableList<Pair<Node, () -> Unit>>,
        reprints: MutableList<Expression>
    ) {
        for (imp in unit.imports) {
            if (imp.nameAsString == DATA_COMPONENT_PREDICATE_OLD) {
                actions += imp to { imp.setName(DATA_COMPONENT_EXACT_PREDICATE) }
            } else if (imp.isAsterisk && imp.nameAsString == "net.minecraft.advancements.critereon") {
                actions += imp to { imp.setName("net.minecraft.advancements.criterion") }
            } else if (!imp.isAsterisk && imp.nameAsString.startsWith("net.minecraft.advancements.critereon.")) {
                val sourceName = imp.nameAsString
                val next = "net.minecraft.advancements.criterion." + sourceName.removePrefix("net.minecraft.advancements.critereon.")
                actions += imp to {
                    // Exact type moves run first and may move this import to a different package.
                    if (imp.parentNode.orElse(null) === unit && imp.nameAsString == sourceName) imp.setName(next)
                }
            }
        }
        val importsOldDataComponentPredicate = unit.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == DATA_COMPONENT_PREDICATE_OLD
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn == DATA_COMPONENT_PREDICATE_OLD || fqn == "$DATA_COMPONENT_PREDICATE_OLD.Builder") {
                cit.findAll(Node::class.java).forEach { skipped += it }
                val target = fqn.replace(DATA_COMPONENT_PREDICATE_OLD, DATA_COMPONENT_EXACT_PREDICATE)
                typeEdits += cit to { _ -> StaticJavaParser.parseClassOrInterfaceType(target) }
            }
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if ((fa.parentNode.orElse(null) as? FieldAccessExpr)?.scope === fa) continue
            val scopeStr = fa.scope.toString()
            if (scopeStr != "DataComponentPredicate" && scopeStr != DATA_COMPONENT_PREDICATE_OLD) continue
            val declaring = runCatching { Neo2612Resolution.field(fa, types).asField().declaringType().qualifiedName }.getOrNull()
            if (declaring == DATA_COMPONENT_PREDICATE_OLD || (declaring == null && (importsOldDataComponentPredicate || scopeStr == DATA_COMPONENT_PREDICATE_OLD))) {
                actions += fa to {
                    fa.setScope(StaticJavaParser.parseExpression(DATA_COMPONENT_EXACT_PREDICATE))
                }
            }
        }
        val generateMethodByClass = mutableMapOf<ClassOrInterfaceDeclaration, MethodDeclaration>()
        val injectedClasses = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val gen = decl.methods.firstOrNull { m ->
                m.nameAsString == "generate" && m.parameters.isNotEmpty() && m.body.isPresent &&
                    runCatching { m.getParameter(0).type.resolve() }.getOrNull()?.let {
                        it.isReferenceType && it.asReferenceType().qualifiedName == HOLDER_LOOKUP_PROVIDER
                    } == true
            }
            if (gen != null) generateMethodByClass[decl] = gen
        }
        fun holderLookupFor(call: MethodCallExpr): Expression? {
            findInScopeExpression(call, HOLDER_LOOKUP_PROVIDER)?.let { return it }
            val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
            val gen = generateMethodByClass[cls] ?: return null
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
            if (enclosing.isStatic) return null
            if (injectedClasses.add(cls)) {
                val regParam = gen.getParameter(0).nameAsString
                actions += cls to {
                    cls.addField(HOLDER_LOOKUP_PROVIDER, "modporter\$registries", Modifier.Keyword.PRIVATE)
                    gen.body.ifPresent { body ->
                        body.statements.addFirst(StaticJavaParser.parseStatement("this.modporter\$registries = $regParam;"))
                    }
                }
            }
            return StaticJavaParser.parseExpression("this.modporter\$registries")
        }
        fun scopeIsBuilder(call: MethodCallExpr, vararg targets: String): Boolean {
            val resolved = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            if (resolved != null) return resolved in targets
            val scope = call.scope.orElse(null) ?: return false
            val erased = runCatching { Neo2612Resolution.erased(scope, types)?.qualifiedName }.getOrNull()
            if (erased != null) return erased in targets
            val s = scope.toString()
            return targets.any { t ->
                val shortPrefix = t.substringAfterLast('.', "")
                val rootSimple = t.removeSuffix(".Builder").substringAfterLast('.')
                s.contains("$rootSimple.Builder") || (shortPrefix == "TriggerInstance" && s.contains("ConsumeItemTrigger.TriggerInstance"))
            }
        }
        fun isHolderGetter(expr: Expression): Boolean {
            val desc = runCatching { Neo2612Resolution.type(expr, types)?.describe() }.getOrNull()
                ?: runCatching { expr.calculateResolvedType().describe() }.getOrNull()
                ?: return false
            return desc.startsWith("net.minecraft.core.HolderGetter") || desc.startsWith("net.minecraft.core.HolderLookup")
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "builder", "allOf", "expect", "someOf" -> {
                    val expectedArgs = when (call.nameAsString) {
                        "builder" -> call.arguments.isEmpty()
                        "allOf" -> call.arguments.size == 1
                        "expect" -> call.arguments.size == 2
                        "someOf" -> call.arguments.isNotEmpty()
                        else -> false
                    }
                    if (!expectedArgs) continue
                    val scopeStr = call.scope.orElse(null)?.toString()
                    val resolvedDeclaring = runCatching { Neo2612Resolution.method(call, types) }
                        .getOrNull()?.takeIf { it.isStatic }?.declaringType()?.qualifiedName
                    if (resolvedDeclaring == DATA_COMPONENT_PREDICATE_OLD ||
                        (resolvedDeclaring == null && (scopeStr == DATA_COMPONENT_PREDICATE_OLD || (importsOldDataComponentPredicate && scopeStr == "DataComponentPredicate")))) {
                        actions += call to { call.setScope(StaticJavaParser.parseExpression(DATA_COMPONENT_EXACT_PREDICATE)) }
                    }
                }
                "hasComponents" -> {
                    if (call.arguments.size != 1) continue
                    if (!scopeIsBuilder(call, ITEM_PREDICATE_BUILDER, ITEM_PREDICATE_BUILDER_OLD)) continue
                    actions += call to {
                        val exact = call.getArgument(0)
                        val wrapper = StaticJavaParser.parseExpression<MethodCallExpr>(
                            "net.minecraft.advancements.criterion.DataComponentMatchers.Builder.components().exact(MODPORTER_ARG).build()"
                        )
                        call.setName("withComponents")
                        call.setArgument(0, wrapper)
                        wrapper.findAll(MethodCallExpr::class.java).first { it.nameAsString == "exact" }.setArgument(0, exact)
                        reprints += call
                    }
                }
                "usedItem" -> {
                    if (call.arguments.size != 1) continue
                    if (!scopeIsBuilder(call, CONSUME_ITEM_INSTANCE, CONSUME_ITEM_INSTANCE_OLD)) continue
                    val arg0 = call.getArgument(0)
                    val argType = runCatching { Neo2612Resolution.type(arg0, types) }.getOrNull()
                        ?: runCatching { arg0.calculateResolvedType() }.getOrNull()
                    if (argType != null && argType.isReferenceType) {
                        val qname = argType.asReferenceType().qualifiedName
                        if (qname == ITEM_PREDICATE_BUILDER || qname == ITEM_PREDICATE_BUILDER_OLD ||
                            qname == "net.minecraft.advancements.criterion.ItemPredicate" ||
                            qname == "net.minecraft.advancements.critereon.ItemPredicate") continue
                    }
                    val reg = holderLookupFor(call) ?: continue
                    actions += call to {
                        call.arguments.addFirst(StaticJavaParser.parseExpression("$reg.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)"))
                    }
                }
                "of" -> {
                    if (call.arguments.isEmpty()) continue
                    if (isHolderGetter(call.getArgument(0))) continue
                    val registryField = when {
                        scopeIsBuilder(call, ENTITY_PREDICATE_BUILDER, ENTITY_PREDICATE_BUILDER_OLD) -> "ENTITY_TYPE"
                        scopeIsBuilder(call, BLOCK_PREDICATE_BUILDER, BLOCK_PREDICATE_BUILDER_OLD) -> "BLOCK"
                        else -> continue
                    }
                    val reg = holderLookupFor(call) ?: continue
                    actions += call to {
                        call.arguments.addFirst(StaticJavaParser.parseExpression("$reg.lookupOrThrow(net.minecraft.core.registries.Registries.$registryField)"))
                    }
                }
                "display" -> {
                    if (call.arguments.size != 8) continue
                    val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (cls == null || cls !in generateMethodByClass) continue
                    if (!scopeIsBuilder(call, ADVANCEMENT_BUILDER)) continue
                    val arg0Type = runCatching { Neo2612Resolution.type(call.getArgument(0), types)?.describe() }.getOrNull()
                        ?: runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                    if (arg0Type != ITEM_STACK) continue
                    actions += call to {
                        val icon = call.getArgument(0)
                        val wrapper = StaticJavaParser.parseExpression<MethodCallExpr>(
                            "net.minecraft.world.item.ItemStackTemplate.fromNonEmptyStack(MODPORTER_ARG)"
                        )
                        call.setArgument(0, wrapper)
                        wrapper.setArgument(0, icon)
                        reprints += call
                    }
                }
            }
        }
    }

    /**
     * Converts private static ItemPredicate.Builder#of helper fields inside BlockLootSubProvider /
     * EntityLootSubProvider subclasses into instance helper methods using this.registries so tag lookups
     * receive a bound HolderLookup.Provider even when called from local static helpers that become instance methods.
     */
    private fun planLootProviderStaticPredicates(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val lootBases = setOf("net.minecraft.data.loot.BlockLootSubProvider", "net.minecraft.data.loot.EntityLootSubProvider")
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            if (lootBases.none { base -> isSubtype(resolved, base) }) continue
            val staticMethodsByName = decl.methods.filter { it.isStatic }.associateBy { it.nameAsString }
            for (field in decl.fields) {
                if (!field.isPrivate || !field.isStatic || field.variables.size != 1) continue
                val variable = field.variables[0]
                val init = variable.initializer.orElse(null) ?: continue
                val ofCalls = init.findAll(MethodCallExpr::class.java).filter { ofCall ->
                    ofCall.nameAsString == "of" && ofCall.arguments.isNotEmpty() &&
                        runCatching { Neo2612Resolution.method(ofCall, types).declaringType().qualifiedName }.getOrNull() in setOf(
                            ITEM_PREDICATE_BUILDER, ITEM_PREDICATE_BUILDER_OLD
                        )
                }
                if (ofCalls.isEmpty()) continue
                val fieldName = variable.nameAsString
                val helperMethodName = "modporter\$${fieldName}"
                val enclosingMethods = linkedSetOf<MethodDeclaration>()
                var allInMethods = true
                for (expr in decl.findAll(NameExpr::class.java)) {
                    if (expr.nameAsString != fieldName) continue
                    val enc = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (enc == null) { allInMethods = false; break }
                    enclosingMethods += enc
                }
                if (!allInMethods || enclosingMethods.isEmpty()) continue
                val needUnstatic = enclosingMethods.filter { it.isStatic }
                // Unstatic private/protected static helper methods only if every caller inside the class is in instance context.
                var canUnstatic = true
                for (sm in needUnstatic) {
                    if (sm.isPublic) { canUnstatic = false; break }
                    val calls = decl.findAll(MethodCallExpr::class.java).filter { it.nameAsString == sm.nameAsString && it.arguments.size == sm.parameters.size }
                    if (calls.any { it.findAncestor(MethodDeclaration::class.java).map { m -> m.isStatic && m !in needUnstatic }.orElse(true) }) {
                        canUnstatic = false; break
                    }
                }
                if (!canUnstatic) continue
                for (sm in needUnstatic) {
                    actions += sm to { sm.setStatic(false) }
                }
                for (expr in decl.findAll(NameExpr::class.java)) {
                    if (expr.nameAsString != fieldName) continue
                    actions += expr to {
                        expr.replace(MethodCallExpr(ThisExpr(), helperMethodName))
                    }
                }
                for (fa in decl.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString != fieldName) continue
                    if (fa.scope.toString() == decl.nameAsString || fa.scope is ThisExpr) {
                        actions += fa to { fa.replace(MethodCallExpr(ThisExpr(), helperMethodName)) }
                    }
                }
                actions += field to {
                    val returnType = variable.type.clone()
                    val clonedInit = init.clone()
                    clonedInit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "of" && it.arguments.isNotEmpty() }.forEach { ofCall ->
                        ofCall.arguments.addFirst(StaticJavaParser.parseExpression("this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)"))
                    }
                    val helper = MethodDeclaration()
                        .setModifiers(Modifier.Keyword.PRIVATE)
                        .setType(returnType)
                        .setName(helperMethodName)
                        .setBody(BlockStmt().addStatement(com.github.javaparser.ast.stmt.ReturnStmt(clonedInit)))
                    field.replace(helper)
                }
            }
        }
    }

    private fun planDatagenProviders(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        typeEdits: MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val spriteAtlasRenames = mapOf(
            "ARMOR_TRIMS_ATLAS" to "ARMOR_TRIMS",
            "BANNER_PATTERNS_ATLAS" to "BANNER_PATTERNS",
            "BEDS_ATLAS" to "BEDS",
            "BLOCKS_ATLAS" to "BLOCKS",
            "ITEMS_ATLAS" to "ITEMS",
            "CHESTS_ATLAS" to "CHESTS",
            "DECORATED_POT_ATLAS" to "DECORATED_POT",
            "MAP_DECORATIONS_ATLAS" to "MAP_DECORATIONS",
            "PAINTINGS_ATLAS" to "PAINTINGS",
            "PARTICLES_ATLAS" to "PARTICLES",
            "SHIELD_PATTERNS_ATLAS" to "SHIELD_PATTERNS",
            "SHULKER_BOXES_ATLAS" to "SHULKER_BOXES",
            "SIGNS_ATLAS" to "SIGNS"
        )

        for (imp in unit.imports) {
            if (imp.nameAsString == SPRITE_PROVIDER_OLD_COMMON || imp.nameAsString == SPRITE_PROVIDER_OLD_MC) {
                actions += imp to { imp.setName(SPRITE_PROVIDER_NEW) }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn == SPRITE_PROVIDER_OLD_COMMON || fqn == SPRITE_PROVIDER_OLD_MC) {
                cit.findAll(Node::class.java).forEach { skipped += it }
                typeEdits += cit to { _ -> StaticJavaParser.parseClassOrInterfaceType(SPRITE_PROVIDER_NEW) }
            }
        }

        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            val isSoundDef = isSubtype(resolved, SOUND_DEFINITIONS_PROVIDER)
            val isStructTag = isSubtype(resolved, STRUCTURE_TAGS_PROVIDER)
            val isSprite = isSubtype(resolved, SPRITE_PROVIDER_OLD_COMMON) || isSubtype(resolved, SPRITE_PROVIDER_OLD_MC) || isSubtype(resolved, SPRITE_PROVIDER_NEW)
            if (isSoundDef) {
                for (ctor in decl.constructors) {
                    val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                    if (!inv.isThis && inv.arguments.size == 3) {
                        actions += inv to { inv.arguments.removeAt(2) }
                    }
                }
                for (call in decl.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "add" || call.arguments.size != 2) continue
                    val scope = call.scope.orElse(null)
                    if (scope != null && scope !is ThisExpr && scope !is SuperExpr) continue
                    val arg0Type = runCatching { Neo2612Resolution.type(call.getArgument(0), types) }.getOrNull() ?: continue
                    if (!arg0Type.isReferenceType) continue
                    val arg0Decl = arg0Type.asReferenceType().typeDeclaration.orElse(null) ?: continue
                    if (isSubtype(arg0Decl, SUPPLIER) && !isSubtype(arg0Decl, HOLDER)) {
                        actions += call to {
                            call.setArgument(0, MethodCallExpr(call.getArgument(0).clone(), "get"))
                        }
                    }
                }
            }
            if (isStructTag || isSprite) {
                for (ctor in decl.constructors) {
                    val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                    if (!inv.isThis && inv.arguments.size == 4) {
                        actions += inv to { inv.arguments.removeAt(3) }
                    }
                }
            }
        }

        // Atlas constants & PackMetadataSection / DetectedVersion
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            spriteAtlasRenames[access.nameAsString]?.let { targetField ->
                val scopeSolved = runCatching { access.scope.calculateResolvedType().describe() }.getOrNull()
                if (scopeSolved in setOf(SPRITE_PROVIDER_OLD_COMMON, SPRITE_PROVIDER_OLD_MC, SPRITE_PROVIDER_NEW)) {
                    actions += access to { access.replace(StaticJavaParser.parseExpression("net.minecraft.data.AtlasIds.$targetField")) }
                }
            }
            if (access.nameAsString == "TYPE") {
                val scopeSolved = runCatching { access.scope.calculateResolvedType().describe() }.getOrNull()
                if (scopeSolved == PACK_METADATA_SECTION) {
                    val encMethod = access.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val encClass = access.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val packTypeParam = encMethod?.parameters?.singleOrNull { it.typeAsString.substringAfterLast('.') == "PackType" }?.nameAsString
                    val packTypeField = encClass?.fields?.flatMap { it.variables }?.singleOrNull { it.typeAsString.substringAfterLast('.') == "PackType" }?.nameAsString
                    val packTypeExpr = packTypeParam ?: packTypeField
                    if (packTypeExpr != null) {
                        actions += access to {
                            access.replace(StaticJavaParser.parseExpression("${access.scope}.forPackType($packTypeExpr)"))
                        }
                    } else {
                        actions += access to { access.setName("SERVER_TYPE") }
                    }
                }
            }
        }
        for (name in unit.findAll(NameExpr::class.java)) {
            val targetField = spriteAtlasRenames[name.nameAsString] ?: continue
            if (name.parentNode.orElse(null) is FieldAccessExpr && (name.parentNode.get() as FieldAccessExpr).nameAsString == name.nameAsString) continue
            val owner = name.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val encType = runCatching { owner.resolve() }.getOrNull() ?: continue
            if (isSubtype(encType, SPRITE_PROVIDER_OLD_COMMON) || isSubtype(encType, SPRITE_PROVIDER_OLD_MC) || isSubtype(encType, SPRITE_PROVIDER_NEW)) {
                actions += name to { name.replace(StaticJavaParser.parseExpression("net.minecraft.data.AtlasIds.$targetField")) }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getPackVersion" && call.arguments.size == 1) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (resolved.declaringType().qualifiedName == DETECTED_VERSION || resolved.declaringType().qualifiedName == WORLD_VERSION) {
                    actions += call to { call.setName("packVersion") }
                }
            } else if (call.nameAsString == "packFormat" && call.arguments.isEmpty() && call.scope.isPresent) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (resolved.declaringType().qualifiedName != PACK_METADATA_SECTION) continue
                val inForVersionArg0 = unit.findAll(MethodCallExpr::class.java).any { outer ->
                    outer.nameAsString == "forVersion" && outer.arguments.size == 2 &&
                        outer.getArgument(0).findAll(MethodCallExpr::class.java).any { it === call }
                }
                actions += call to {
                    val recv = call.scope.get().clone()
                    val replacement = if (inForVersionArg0) {
                        "$recv.supportedFormats().minInclusive()"
                    } else {
                        "$recv.supportedFormats().minInclusive().major()"
                    }
                    call.replace(StaticJavaParser.parseExpression(replacement))
                }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation.arguments.size !in 2..3) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn != PACK_METADATA_SECTION) continue
            val arg1Type = runCatching { Neo2612Resolution.type(creation.getArgument(1), types).describe() }.getOrNull()
            if (arg1Type == "int" || (arg1Type != null && !arg1Type.contains("InclusiveRange"))) {
                val compat = markServer(project)
                val arg1 = creation.getArgument(1)
                val packTypeExpr: Expression = (arg1 as? MethodCallExpr)
                    ?.takeIf { it.nameAsString in setOf("getPackVersion", "packVersion") && it.arguments.size == 1 }
                    ?.getArgument(0)?.clone()
                    ?: StaticJavaParser.parseExpression("net.minecraft.server.packs.PackType.SERVER_DATA")
                actions += creation to {
                    creation.replace(
                        MethodCallExpr(
                            StaticJavaParser.parseExpression(compat),
                            "createPackMetadata",
                            NodeList(creation.getArgument(0).clone(), packTypeExpr)
                        )
                    )
                }
            }
        }
    }

    private fun planFurnaces(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val furnaceAccessorPairs = mapOf(
            "litTime" to "LitTimeRemaining",
            "litDuration" to "LitTotalTime",
            "cookingProgress" to "CookingTimer",
            "cookingTotalTime" to "CookingTotalTime"
        )
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            if (!isSubtype(resolved, ABSTRACT_FURNACE_BLOCK_ENTITY)) continue

            for (method in decl.methods) {
                if (method.nameAsString == "getBurnDuration" && method.parameters.size == 1) {
                    val p0 = method.getParameter(0)
                    val fuelName = uniqueName(usedNames(method), "modporterFuelValues")
                    actions += method to {
                        method.parameters.addFirst(Parameter(StaticJavaParser.parseType(FUEL_VALUES), fuelName))
                        for (c in method.findAll(MethodCallExpr::class.java)) {
                            if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "getBurnDuration" && c.arguments.size == 1) {
                                c.arguments.addFirst(NameExpr(fuelName))
                            }
                        }
                    }
                }
            }

            // Furnace private/renamed field accesses: route through LegacyFurnaceAccessorMixin
            val claimedNodes = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
            fun isFurnaceFieldNode(expr: Expression): String? {
                val fname = when (expr) {
                    is FieldAccessExpr -> expr.nameAsString
                    is NameExpr -> expr.nameAsString
                    else -> return null
                }
                val suffix = furnaceAccessorPairs[fname] ?: return null
                val resolvedField = runCatching {
                    when (expr) {
                        is FieldAccessExpr -> expr.resolve()
                        is NameExpr -> expr.resolve()
                        else -> null
                    }
                }.getOrNull() ?: return null
                if (!resolvedField.isField) return null
                val owner = resolvedField.asField().declaringType()
                return if (owner.qualifiedName == ABSTRACT_FURNACE_BLOCK_ENTITY) suffix else null
            }

            fun receiverOf(expr: Expression): Expression = when (expr) {
                is FieldAccessExpr -> expr.scope.clone()
                else -> ThisExpr()
            }

            for (assign in decl.findAll(AssignExpr::class.java)) {
                val suffix = isFurnaceFieldNode(assign.target) ?: continue
                if (assign.target in claimedNodes) continue
                claimedNodes += assign.target
                val mixinFqn = registerFurnaceMixin(project)
                actions += assign to {
                    val recv = receiverOf(assign.target)
                    val valExpr = assign.value.clone()
                    val castRecv = EnclosedExpr(CastExpr(StaticJavaParser.parseType(mixinFqn), recv))
                    val nextVal: Expression = when (assign.operator) {
                        AssignExpr.Operator.ASSIGN -> valExpr
                        AssignExpr.Operator.PLUS -> StaticJavaParser.parseExpression("$castRecv.modporter\$get$suffix() + ($valExpr)")
                        AssignExpr.Operator.MINUS -> StaticJavaParser.parseExpression("$castRecv.modporter\$get$suffix() - ($valExpr)")
                        else -> StaticJavaParser.parseExpression("$valExpr")
                    }
                    assign.replace(StaticJavaParser.parseExpression("$castRecv.modporter\$set$suffix($nextVal)"))
                }
            }
            for (unary in decl.findAll(UnaryExpr::class.java)) {
                if (unary.operator !in setOf(UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT, UnaryExpr.Operator.PREFIX_DECREMENT)) continue
                val suffix = isFurnaceFieldNode(unary.expression) ?: continue
                if (unary.expression in claimedNodes) continue
                claimedNodes += unary.expression
                val mixinFqn = registerFurnaceMixin(project)
                val op = if (unary.operator == UnaryExpr.Operator.POSTFIX_INCREMENT || unary.operator == UnaryExpr.Operator.PREFIX_INCREMENT) "+" else "-"
                actions += unary to {
                    val recv = receiverOf(unary.expression)
                    val castRecv = EnclosedExpr(CastExpr(StaticJavaParser.parseType(mixinFqn), recv))
                    unary.replace(StaticJavaParser.parseExpression("$castRecv.modporter\$set$suffix($castRecv.modporter\$get$suffix() $op 1)"))
                }
            }
            for (expr in decl.findAll(FieldAccessExpr::class.java) + decl.findAll(NameExpr::class.java)) {
                if (expr in claimedNodes) continue
                val p = expr.parentNode.orElse(null)
                if (p is AssignExpr && p.target === expr) continue
                if (p is UnaryExpr && p.expression === expr) continue
                if (p is FieldAccessExpr && p.name === (expr as? NameExpr)?.name) continue
                val suffix = isFurnaceFieldNode(expr) ?: continue
                claimedNodes += expr
                val mixinFqn = registerFurnaceMixin(project)
                actions += expr to {
                    val recv = receiverOf(expr)
                    expr.replace(StaticJavaParser.parseExpression("(($mixinFqn) $recv).modporter\$get$suffix()"))
                }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getCookingTime" && call.arguments.isEmpty()) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (isSubtype(resolved.declaringType(), ABSTRACT_COOKING_RECIPE)) {
                    actions += call to { call.setName("cookingTime") }
                }
            }
            if (call.nameAsString == "getBurnDuration" && call.arguments.size == 1) {
                val scope = call.scope.orElse(null)
                if (scope is SuperExpr) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                val ownedByFurnace = if (resolved != null) {
                    isSubtype(resolved.declaringType(), ABSTRACT_FURNACE_BLOCK_ENTITY)
                } else {
                    (scope == null || scope is ThisExpr) && call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let {
                        runCatching { isSubtype(it.resolve(), ABSTRACT_FURNACE_BLOCK_ENTITY) }.getOrDefault(false)
                    } == true
                }
                if (!ownedByFurnace) continue
                val lvlExpr = findInScopeExpression(call, LEVEL) ?: StaticJavaParser.parseExpression("this.level")
                actions += call to { call.arguments.addFirst(StaticJavaParser.parseExpression("$lvlExpr.fuelValues()")) }
            }
        }
        for (mref in unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
            if (mref.identifier != "getCookingTime") continue
            val resolved = runCatching { mref.resolve().declaringType() }.getOrNull()
            val scopeMatch = resolved?.let { isSubtype(it, ABSTRACT_COOKING_RECIPE) } ?: run {
                val st = mref.scope.toString()
                st == "AbstractCookingRecipe" || st == ABSTRACT_COOKING_RECIPE
            }
            if (scopeMatch) {
                actions += mref to { mref.setIdentifier("cookingTime") }
            }
        }
    }

    private fun planItemsBlocksAndEntities(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        typeEdits: MutableList<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>,
        reprintExpressions: MutableList<Expression>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        // ComplexItem -> Item and 1.21.1 -> 26.1.2 moved client/model classes
        val implementsLegacyMetadataSerializer = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
            cls.implementedTypes.any { t ->
                t.nameAsString == "MetadataSectionSerializer" ||
                    runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.server.packs.metadata.MetadataSectionSerializer"
            }
        }
        val usesLegacySignRenderer = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
            cls.extendedTypes.any { t ->
                t.nameAsString in setOf("SignRenderer", "HangingSignRenderer") ||
                    runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() in setOf(
                        "net.minecraft.client.renderer.blockentity.SignRenderer",
                        "net.minecraft.client.renderer.blockentity.HangingSignRenderer"
                    )
            }
        } || unit.findAll(ClassOrInterfaceType::class.java).any {
            it.nameAsString in setOf("SignModel", "HangingSignModel", "HangingSignRenderer")
        } || unit.findAll(MethodCallExpr::class.java).any {
            it.nameAsString in setOf("createSignModel", "createHangingSignModel", "getSignModelRenderScale", "getSignTextRenderScale")
        }
        val movedClasses = buildMap {
            put(COMPLEX_ITEM, ITEM)
            put("net.minecraft.client.model.SkullModelBase", "net.minecraft.client.model.object.skull.SkullModelBase")
            put("net.minecraft.client.model.SkullModel", "net.minecraft.client.model.object.skull.SkullModel")
            put("net.minecraft.client.model.PiglinHeadModel", "net.minecraft.client.model.object.skull.PiglinHeadModel")
            put("net.minecraft.client.model.dragon.DragonHeadModel", "net.minecraft.client.model.object.skull.DragonHeadModel")
            put("net.minecraft.client.model.BookModel", "net.minecraft.client.model.object.book.BookModel")
            put("net.minecraft.client.resources.PlayerSkin", "net.minecraft.world.entity.player.PlayerSkin")
            put("net.minecraft.client.gui.MapRenderer", "net.minecraft.client.renderer.MapRenderer")
            if (!usesLegacySignRenderer) {
                put("net.minecraft.client.renderer.blockentity.SignRenderer", "net.minecraft.client.renderer.blockentity.StandingSignRenderer")
            }
            put("net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection", "net.minecraft.client.resources.metadata.animation.VillagerMetadataSection")
            if (!implementsLegacyMetadataSerializer) {
                put("net.minecraft.server.packs.metadata.MetadataSectionSerializer", "net.minecraft.server.packs.metadata.MetadataSectionType")
            }
        }
        val suppressedMapRendererImports = mutableSetOf<String>()
        for (c in unit.findAll(MethodCallExpr::class.java)) {
            if (c.nameAsString != "getMapRenderer" || c.arguments.isNotEmpty()) continue
            val scope = c.scope.orElse(null) ?: continue
            val scopeOwner = runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull()
            if (scopeOwner != "net.minecraft.client.renderer.GameRenderer" && !scope.toString().endsWith(".gameRenderer")) continue
            val v = (c.parentNode.orElse(null) as? VariableDeclarator)?.takeIf { it.initializer.orElse(null) === c } ?: continue
            val varType = v.type as? ClassOrInterfaceType ?: continue
            val varTypeFqn = runCatching { varType.resolve().asReferenceType().qualifiedName }.getOrNull()
                ?: if (varType.nameAsString == "MapRenderer") "net.minecraft.client.gui.MapRenderer" else null
            if (varTypeFqn != "net.minecraft.client.gui.MapRenderer") continue
            val block = v.findAncestor(BlockStmt::class.java).orElse(null) ?: continue
            val uses = block.findAll(NameExpr::class.java).filter { it.nameAsString == v.nameAsString }
            if (uses.any { u ->
                    val mc = (u.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === u }
                    mc == null || mc.nameAsString != "update" || mc.arguments.size != 2
                }) continue
            val mcExpr: Expression = if (scope is FieldAccessExpr && scope.nameAsString == "gameRenderer") {
                scope.scope.clone()
            } else {
                StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance()")
            }
            varType.findAll(Node::class.java).forEach { skipped += it }
            typeEdits += varType to { _ -> StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.resources.MapTextureManager") }
            actions += c to { c.replace(MethodCallExpr(mcExpr, "getMapTextureManager")) }
            suppressedMapRendererImports += "net.minecraft.client.gui.MapRenderer"
        }
        for (imp in unit.imports) {
            if (imp.nameAsString in suppressedMapRendererImports) {
                val otherUses = unit.findAll(ClassOrInterfaceType::class.java).any { it !in skipped && it.nameAsString == "MapRenderer" }
                if (!otherUses) {
                    actions += imp to { imp.remove() }
                    continue
                }
            }
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString.startsWith("net.minecraft.data.models.blockstates.")) {
                val simple = imp.name.identifier
                val usedOutsideImports = unit.types.any { type ->
                    type.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier == simple }
                }
                if (!usedOutsideImports) {
                    actions += imp to { imp.remove() }
                    continue
                }
            }
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == COPY_NAME_SOURCE) {
                actions += imp to {
                    val stillUsed = unit.types.any { type ->
                        type.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any { it.identifier == "NameSource" }
                    }
                    if (!stillUsed) imp.remove()
                }
                continue
            }
            movedClasses[imp.nameAsString]?.let { target ->
                actions += imp to { imp.setName(target) }
            }
            if (imp.nameAsString == "net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection.Hat") {
                actions += imp to { imp.setName("net.minecraft.client.resources.metadata.animation.VillagerMetadataSection.Hat") }
            }
        }
        val hasVillagerTradeListener = unit.findAll(MethodDeclaration::class.java).any { m ->
            m.parameters.size == 1 &&
                m.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" } &&
                m.getParameter(0).type.asString().substringAfterLast('.') in setOf("VillagerTradesEvent", "WandererTradesEvent")
        }
        val rewriteVillagerListings = !hasVillagerTradeListener
        val removedVillagerTradesImports = mutableListOf<com.github.javaparser.ast.ImportDeclaration>()
        val rewrittenVillagerCits = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit in skipped) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn == BOSS_ROOM_TRACKER && cit.typeArguments.isPresent) {
                cit.findAll(Node::class.java).forEach { skipped += it }
                typeEdits += cit to { cloned -> cloned.clone().apply { removeTypeArguments() } }
                continue
            }
            if (rewriteVillagerListings && fqn.startsWith("$VILLAGER_TRADES.")) {
                val nested = fqn.removePrefix("$VILLAGER_TRADES.")
                if (nested in VILLAGER_TRADE_NESTED_TYPES) {
                    val targetNested = "${markVillagerTrades(project)}.$nested"
                    cit.findAll(Node::class.java).forEach { skipped += it }
                    rewrittenVillagerCits += cit
                    typeEdits += cit to { _ -> StaticJavaParser.parseClassOrInterfaceType(targetNested) }
                    continue
                }
            }
            val target = movedClasses[fqn] ?: if (fqn == "net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection.Hat") {
                "net.minecraft.client.resources.metadata.animation.VillagerMetadataSection.Hat"
            } else null
            if (target != null) {
                cit.findAll(Node::class.java).forEach { skipped += it }
                typeEdits += cit to { cloned -> Neo2612SafeTypeRewriter.replacePreservingTypeArgs(cloned, target) }
            }
        }
        if (rewriteVillagerListings) {
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString !in setOf("TRADES", "WANDERING_TRADER_TRADES")) continue
                val owner = runCatching { fa.resolve().asField().declaringType().qualifiedName }.getOrNull()
                    ?: runCatching { Neo2612Resolution.type(fa.scope, types)?.describe() }.getOrNull()
                if (owner != VILLAGER_TRADES) continue
                val target = "${markVillagerTrades(project)}.${fa.nameAsString}"
                actions += fa to { fa.replace(StaticJavaParser.parseExpression(target)) }
            }
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && (imp.nameAsString == VILLAGER_TRADES ||
                        (imp.nameAsString.startsWith("$VILLAGER_TRADES.") && imp.nameAsString.removePrefix("$VILLAGER_TRADES.") in VILLAGER_TRADE_NESTED_TYPES))) {
                    removedVillagerTradesImports += imp
                }
            }
            if (removedVillagerTradesImports.isNotEmpty()) {
                actions += unit to {
                    val remainingTrades = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "VillagerTrades" } ||
                        unit.findAll(NameExpr::class.java).any { it.nameAsString == "VillagerTrades" }
                    removedVillagerTradesImports.forEach { imp ->
                        if (imp.nameAsString == VILLAGER_TRADES) {
                            if (!remainingTrades) imp.remove()
                        } else {
                            val simple = imp.nameAsString.substringAfterLast('.')
                            val remainingNested = unit.findAll(ClassOrInterfaceType::class.java).any {
                                it.nameAsString == simple && !it.scope.isPresent && it !in rewrittenVillagerCits
                            }
                            if (!remainingNested) imp.remove()
                        }
                    }
                }
            }
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString == "SERIALIZER" && fa.scope.toString().endsWith("VillagerMetaDataSection")) {
                val resolvedScope = runCatching { Neo2612Resolution.type(fa.scope, types)?.describe() }.getOrNull()
                if (resolvedScope == null || resolvedScope == "net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection") {
                    actions += fa to {
                        fa.setName("TYPE")
                        val s = fa.scope
                        if (s is NameExpr && s.nameAsString == "VillagerMetaDataSection") s.setName("VillagerMetadataSection")
                        else if (s is FieldAccessExpr && s.nameAsString == "VillagerMetaDataSection") s.setName("VillagerMetadataSection")
                    }
                }
            } else if ((fa.scope is NameExpr && (fa.scope as NameExpr).nameAsString == "VillagerMetaDataSection") ||
                (fa.scope is FieldAccessExpr && (fa.scope as FieldAccessExpr).nameAsString == "VillagerMetaDataSection")
            ) {
                val resolvedScope = runCatching { Neo2612Resolution.type(fa.scope, types)?.describe() }.getOrNull()
                if (resolvedScope == null || resolvedScope == "net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection") {
                    actions += fa to {
                        val s = fa.scope
                        if (s is NameExpr && s.nameAsString == "VillagerMetaDataSection") s.setName("VillagerMetadataSection")
                        else if (s is FieldAccessExpr && s.nameAsString == "VillagerMetaDataSection") s.setName("VillagerMetadataSection")
                    }
                }
            } else if (fa.nameAsString in COPY_NAME_TARGETS) {
                val resolved = runCatching { fa.resolve() }.getOrNull()
                if (resolved != null && resolved.isEnumConstant && resolved.asEnumConstant().type.asReferenceType().qualifiedName == COPY_NAME_SOURCE) {
                    val replacement = COPY_NAME_TARGETS.getValue(fa.nameAsString)
                    actions += fa to { fa.replace(StaticJavaParser.parseExpression(replacement)) }
                }
            } else if (fa.nameAsString in CLIENT_INPUT_FIELDS) {
                val assign = fa.parentNode.orElse(null) as? AssignExpr
                val scopeType = runCatching { Neo2612Resolution.type(fa.scope, types)?.describe() }.getOrNull()
                if (scopeType in setOf("net.minecraft.client.player.Input", "net.minecraft.client.player.ClientInput")) {
                    val targetMethod = CLIENT_INPUT_FIELDS.getValue(fa.nameAsString)
                    if (assign != null && assign.target === fa) {
                        val prefix = when (assign.operator) {
                            AssignExpr.Operator.ASSIGN -> "set"
                            AssignExpr.Operator.BINARY_OR -> "or"
                            AssignExpr.Operator.BINARY_AND -> "and"
                            AssignExpr.Operator.XOR -> "xor"
                            else -> throw IllegalArgumentException(
                                "Unsupported assignment operator ${assign.operator} on ClientInput.${fa.nameAsString}: $assign"
                            )
                        }
                        val helper = markClientInput(project)
                        val methodName = "$prefix${targetMethod.replaceFirstChar { it.uppercase() }}"
                        actions += assign to {
                            assign.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(helper),
                                    methodName,
                                    NodeList(fa.scope.clone(), assign.value.clone())
                                )
                            )
                        }
                    } else {
                        actions += fa to {
                            fa.replace(
                                MethodCallExpr(
                                    FieldAccessExpr(fa.scope.clone(), "keyPresses"),
                                    targetMethod
                                )
                            )
                        }
                    }
                }
            } else if (fa.nameAsString == "CHECKED_MAIN_THREAD_EXECUTOR") {
                val resolvedScope = runCatching { Neo2612Resolution.type(fa.scope, types)?.describe() }.getOrNull()
                if (resolvedScope == SKULL_BLOCK_ENTITY || fa.scope.toString().substringAfterLast('.') == "SkullBlockEntity") {
                    val compat = markServer(project)
                    actions += fa to { fa.replace(StaticJavaParser.parseExpression("$compat.MAIN_THREAD_EXECUTOR")) }
                }
            }
        }
        for (mref in unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
            if (mref.identifier == "getHat" && mref.scope.toString().endsWith("VillagerMetaDataSection")) {
                actions += mref to {
                    mref.setIdentifier("hat")
                    val scopeType = (mref.scope as? TypeExpr)?.type as? ClassOrInterfaceType
                    if (scopeType != null && scopeType.nameAsString == "VillagerMetaDataSection") {
                        scopeType.setName("VillagerMetadataSection")
                    }
                }
            } else if (mref.identifier == "createShearsOnlyDrop" && mref.scope is TypeExpr) {
                val ownerDecl = mref.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val ownerResolved = runCatching { ownerDecl.resolve() }.getOrNull() ?: continue
                if (!isSubtype(ownerResolved, BLOCK_LOOT_SUB_PROVIDER)) continue
                val scopeTypeFqn = runCatching { (mref.scope as TypeExpr).type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (scopeTypeFqn == BLOCK_LOOT_SUB_PROVIDER) {
                    actions += mref to { mref.setScope(ThisExpr()) }
                }
            }
        }
        for (c in unit.findAll(MethodCallExpr::class.java)) {
            if (c.nameAsString == "getHat" && c.arguments.isEmpty()) {
                val resolved = runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull()
                if (resolved == "net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection") {
                    actions += c to { c.setName("hat") }
                }
            } else if (c.nameAsString == "createShearsOnlyDrop" && c.arguments.size == 1 && c.scope.isPresent && c.scope.get() !is ThisExpr && c.scope.get() !is SuperExpr) {
                val ownerDecl = c.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val ownerResolved = runCatching { ownerDecl.resolve() }.getOrNull() ?: continue
                if (!isSubtype(ownerResolved, BLOCK_LOOT_SUB_PROVIDER)) continue
                val resolved = runCatching { Neo2612Resolution.method(c, types) }.getOrNull() ?: continue
                if (resolved.declaringType().qualifiedName == BLOCK_LOOT_SUB_PROVIDER) {
                    actions += c to { c.setScope(ThisExpr()) }
                }
            } else if (!implementsLegacyMetadataSerializer && c.nameAsString == "getMetadataSectionName" && c.arguments.isEmpty()) {
                val resolved = runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull()
                if (resolved in setOf("net.minecraft.server.packs.metadata.MetadataSectionSerializer", "net.minecraft.server.packs.metadata.MetadataSectionType")) {
                    actions += c to { c.setName("name") }
                }
            } else if (c.nameAsString == "createSkullRenderers" && c.arguments.size == 1) {
                val resolved = runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull()
                if (resolved == "net.minecraft.client.renderer.blockentity.SkullBlockRenderer") {
                    usedSkullCompat.add(project.toAbsolutePath().normalize())
                    val helperFqn = skullCompatFqn(project)
                    actions += c to { c.setScope(StaticJavaParser.parseExpression(helperFqn)) }
                }
            } else if (c.nameAsString == "texture" && c.arguments.isEmpty() && c.scope.isPresent) {
                val scopeType = runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull()
                    ?: runCatching { Neo2612Resolution.type(c.scope.get(), types).describe() }.getOrNull()
                if (scopeType in setOf("net.minecraft.client.resources.PlayerSkin", "net.minecraft.world.entity.player.PlayerSkin")) {
                    actions += c to {
                        val scope = c.scope.get()
                        val replacement = MethodCallExpr(MethodCallExpr(scope.clone(), "body"), "texturePath")
                        c.replace(replacement)
                    }
                }
            } else if (c.nameAsString == "id" && c.arguments.isEmpty() && c.scope.isPresent) {
                val scopeExpr = c.scope.get()
                val scopeType = runCatching { Neo2612Resolution.method(c, types).declaringType().qualifiedName }.getOrNull()
                    ?: runCatching { Neo2612Resolution.type(scopeExpr, types).describe() }.getOrNull()
                val fromSkinModel = (scopeExpr as? MethodCallExpr)?.let {
                    it.nameAsString == "model" && it.arguments.isEmpty() && it.scope.isPresent &&
                        runCatching { Neo2612Resolution.type(it.scope.get(), types).describe() }.getOrNull() in setOf(
                            "net.minecraft.client.resources.PlayerSkin", "net.minecraft.world.entity.player.PlayerSkin"
                        )
                } == true
                if (fromSkinModel || scopeType in setOf(
                        "net.minecraft.client.resources.PlayerSkin.Model",
                        "net.minecraft.world.entity.player.PlayerModelType"
                    )
                ) {
                    actions += c to { c.setName("getSerializedName") }
                }
            }
        }

        // Method declarations: Item#verifyComponentsAfterLoad, BlockItem#removeFromBlockToItemMap, ComplexItem overrides, MobEffect#applyInstantenousEffect, LivingEntity#spawnItemParticles, PreparableReloadListener#reload
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val bodyMembers = creation.anonymousClassBody.orElse(null) ?: continue
            val baseType = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (!isSubtype(baseType, ITEM)) continue
            for (method in bodyMembers.filterIsInstance<MethodDeclaration>()) {
                if ((method.nameAsString == "verifyComponentsAfterLoad" && method.parameters.size == 1) ||
                    (method.nameAsString == "removeFromBlockToItemMap" && method.parameters.size == 2)) {
                    planLegacyItemMethodOverride(method, actions)
                }
                if (method.nameAsString == "canDisableShield" && method.parameters.size == 4) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
            }
        }
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            val isComplexItem = isSubtype(resolved, COMPLEX_ITEM)
            val isItem = isSubtype(resolved, ITEM)
            val isMobEffect = isSubtype(resolved, MOB_EFFECT)
            val isLiving = isSubtype(resolved, LIVING_ENTITY)
            val isEntity = isSubtype(resolved, ENTITY)
            val isMob = isSubtype(resolved, MOB)
            val isMultifaceBlock = isSubtype(resolved, MULTIFACE_BLOCK)
            val isBlockBehaviour = isSubtype(resolved, BLOCK_BEHAVIOUR)
            val isHangingEntity = isSubtype(resolved, HANGING_ENTITY)
            val isItemFrameOrPainting = isSubtype(resolved, ITEM_FRAME) || isSubtype(resolved, PAINTING)
            val isStructure = isSubtype(resolved, STRUCTURE)
            val isReloadListener = isSubtype(resolved, PREPARABLE_RELOAD_LISTENER)
            val isThrowable = isSubtype(resolved, THROWABLE_PROJECTILE)
            val isStandingAndWall = isSubtype(resolved, STANDING_AND_WALL_BLOCK_ITEM)
            val isStackedContentsCompatible = isSubtype(resolved, STACKED_CONTENTS_COMPATIBLE)
            val isTransientCrafting = isSubtype(resolved, TRANSIENT_CRAFTING_CONTAINER)
            val isMerchant = isSubtype(resolved, MERCHANT)
            val isAbstractVillager = isSubtype(resolved, ABSTRACT_VILLAGER)
            val isFallingBlock = isSubtype(resolved, "net.minecraft.world.level.block.FallingBlock")

            if (!decl.isAbstract && !decl.isInterface && isFallingBlock) {
                val hasOwnGetDustColor = decl.methods.any {
                    it.nameAsString == "getDustColor" && it.parameters.size == 3 && !it.isAbstract
                } || runCatching {
                    resolved.allAncestors.any { anc ->
                        anc.qualifiedName != "net.minecraft.world.level.block.FallingBlock" &&
                            anc.typeDeclaration.orElse(null)?.declaredMethods.orEmpty().any { m ->
                                m.name == "getDustColor" && m.numberOfParams == 3 && !m.isAbstract
                            }
                    }
                }.getOrDefault(false)
                if (!hasOwnGetDustColor) {
                    actions += decl to {
                        decl.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "@Override\npublic int getDustColor(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) {\n    return -16777216;\n}"
                            )
                        )
                    }
                }
            }

            if (isAbstractVillager) {
                val hasNewUpdateTrades = decl.methods.any { it.nameAsString == "updateTrades" && it.parameters.size == 1 }
                for (method in decl.methods) {
                    if (method.nameAsString == "updateTrades" && method.parameters.isEmpty() && !method.isStatic && !hasNewUpdateTrades) {
                        val levelParam = "modporter\$level"
                        actions += method to {
                            method.addParameter(StaticJavaParser.parseParameter("net.minecraft.server.level.ServerLevel $levelParam"))
                            method.body.ifPresent { body ->
                                body.findAll(MethodCallExpr::class.java).filter {
                                    it.scope.orElse(null) is SuperExpr && it.nameAsString == "updateTrades" && it.arguments.isEmpty()
                                }.forEach { it.addArgument(NameExpr(levelParam)) }
                            }
                        }
                    }
                    method.body.ifPresent { body ->
                        for (call in body.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString != "addOffersFromItemListings" || call.arguments.size != 3) continue
                            val resolvedCall = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                            val callOwner = resolvedCall?.declaringType()?.qualifiedName
                            val matches = callOwner == ABSTRACT_VILLAGER ||
                                (callOwner == null && (call.scope.isEmpty || call.scope.orElse(null) is ThisExpr || call.scope.orElse(null) is SuperExpr))
                            if (!matches) continue
                            val tradesHelper = villagerTradesFqn(project)
                            usedVillagerTrades.add(project.toAbsolutePath().normalize())
                            actions += call to {
                                val scopeExpr = call.scope.orElse(null)
                                val traderArg: Expression = if (scopeExpr == null || scopeExpr is SuperExpr) ThisExpr() else scopeExpr.clone()
                                call.setScope(StaticJavaParser.parseExpression(tradesHelper))
                                call.arguments.addFirst(traderArg)
                            }
                        }
                    }
                }
            }

            if (isStandingAndWall) {
                for (ctor in decl.constructors) {
                    val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                    if (inv.isThis || inv.arguments.size != 4) continue
                    val arg2Desc = runCatching { Neo2612Resolution.type(inv.getArgument(2), types).describe() }.getOrNull()
                    if (arg2Desc == "net.minecraft.world.item.Item.Properties") {
                        actions += inv to {
                            val props = inv.getArgument(2)
                            val dir = inv.getArgument(3)
                            props.replace(NullLiteralExpr())
                            dir.replace(NullLiteralExpr())
                            inv.setArgument(2, dir)
                            inv.setArgument(3, props)
                        }
                    }
                }
            }

            if (isThrowable) {
                for (ctor in decl.constructors) {
                    val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                    if (inv.isThis || inv.arguments.size != 3) continue
                    val arg1Type = runCatching { Neo2612Resolution.type(inv.getArgument(1), types) }.getOrNull() ?: continue
                    if (arg1Type.isReferenceType && isSubtype(arg1Type.asReferenceType().typeDeclaration.orElseThrow(), LIVING_ENTITY)) {
                        actions += inv to {
                            val shooter = inv.getArgument(1).clone()
                            val level = inv.getArgument(2).clone()
                            inv.setArguments(
                                NodeList(
                                    inv.getArgument(0).clone(),
                                    StaticJavaParser.parseExpression("$shooter.getX()"),
                                    StaticJavaParser.parseExpression("$shooter.getEyeY() - 0.10000000149011612D"),
                                    StaticJavaParser.parseExpression("$shooter.getZ()"),
                                    level
                                )
                            )
                            ctor.body.statements.add(1, StaticJavaParser.parseStatement("this.setOwner($shooter);"))
                            if (!decl.isFinal &&
                                listOf(ctor, decl).none { owner ->
                                    owner.annotations.any {
                                        it.nameAsString.endsWith("SuppressWarnings") &&
                                            (it.toString().contains("this-escape") || it.toString().contains("\"all\""))
                                    }
                                }
                            ) {
                                ctor.addSingleMemberAnnotation("SuppressWarnings", StringLiteralExpr("this-escape"))
                            }
                        }
                    }
                }
            }

            for (method in decl.methods) {
                if (method.nameAsString == "modporter\$runAsFancy" && method.parameters.size == 1 && method.body.isPresent) {
                    val p0Type = runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull()
                    val bodyText = method.body.get().toString()
                    if (p0Type == "java.lang.Runnable" && (bodyText.contains("GraphicsStatus") || bodyText.contains("useShaderTransparency"))) {
                        val pName = method.getParameter(0).nameAsString
                        actions += method to {
                            method.setBody(StaticJavaParser.parseBlock("{ $pName.run(); }"))
                            for (imp in unit.imports.filter {
                                !it.isAsterisk && it.nameAsString in setOf("net.minecraft.client.GraphicsStatus", "net.minecraft.client.OptionInstance")
                            }.toList()) {
                                val simple = imp.name.identifier
                                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple && !it.scope.isPresent } &&
                                    unit.findAll(NameExpr::class.java).none { it.nameAsString == simple } &&
                                    unit.findAll(FieldAccessExpr::class.java).none { it.scope.toString() == simple }) {
                                    imp.remove()
                                }
                            }
                        }
                    }
                }
                if (isComplexItem && (method.nameAsString == "isComplex" || method.nameAsString == "getUpdatePacket")) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (isItem && ((method.nameAsString == "verifyComponentsAfterLoad" && method.parameters.size == 1) ||
                        (method.nameAsString == "removeFromBlockToItemMap" && method.parameters.size == 2))) {
                    planLegacyItemMethodOverride(method, actions)
                }
                if (isItem && method.nameAsString == "canDisableShield" && method.parameters.size == 4) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (isEntity && ((method.nameAsString == "onlyOpCanSetNbt" && method.parameters.isEmpty()) ||
                        (method.nameAsString == "lerpTo" && method.parameters.size == 6))) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (isEntity && method.nameAsString == "makeBoundingBox" && method.parameters.isEmpty() && !method.isStatic) {
                    val hasVec3Overload = decl.methods.any { it.nameAsString == "makeBoundingBox" && it.parameters.size == 1 }
                    if (!hasVec3Overload) {
                        val singleStmt = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                        val retCall = singleStmt?.expression?.orElse(null) as? MethodCallExpr
                        val isTrivialSuper = retCall != null && retCall.scope.orElse(null) is SuperExpr &&
                            retCall.nameAsString == "makeBoundingBox" && retCall.arguments.isEmpty()
                        require(isTrivialSuper) {
                            "Non-trivial Entity#makeBoundingBox() override requires manual migration to makeBoundingBox(Vec3): ${decl.nameAsString}"
                        }
                        actions += method to {
                            method.addParameter(StaticJavaParser.parseParameter("net.minecraft.world.phys.Vec3 modporter\$pos"))
                            retCall!!.addArgument(NameExpr("modporter\$pos"))
                        }
                    }
                }
                if (isLiving && method.nameAsString == "getEatingSound" && method.parameters.size == 1) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (isLiving && method.nameAsString == "tickHeadTurn" && method.parameters.size == 2) {
                    actions += method to {
                        method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        method.body.ifPresent { body ->
                            for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                                val c = stmt.expression as? MethodCallExpr ?: continue
                                if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "tickHeadTurn" && c.arguments.size == 2) {
                                    stmt.replace(StaticJavaParser.parseStatement("super.tickHeadTurn(${c.getArgument(0)});"))
                                }
                            }
                            for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                                val c = ret.expression.orElse(null) as? MethodCallExpr ?: continue
                                if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "tickHeadTurn" && c.arguments.size == 2) {
                                    ret.replace(StaticJavaParser.parseBlock("{ super.tickHeadTurn(${c.getArgument(0)}); return 0.0F; }"))
                                }
                            }
                        }
                    }
                }
                if (isMob && method.nameAsString == "shouldDespawnInPeaceful" && method.parameters.isEmpty()) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (isMob && method.nameAsString == "canTakeItem" && method.parameters.size == 1) {
                    val hasHoldItem = decl.methods.any { it.nameAsString == "canHoldItem" && it.parameters.size == 1 }
                    actions += method to {
                        if (hasHoldItem) {
                            method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        } else {
                            method.setName("canHoldItem")
                        }
                        method.body.ifPresent { body ->
                            body.findAll(MethodCallExpr::class.java).filter {
                                it.scope.orElse(null) is SuperExpr && it.nameAsString == "canTakeItem" && it.arguments.size == 1
                            }.forEach { it.setName("canHoldItem") }
                        }
                    }
                }
                if (isMultifaceBlock && method.nameAsString == "getSpreader" && method.parameters.isEmpty()) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (isMultifaceBlock && method.nameAsString == "createBlockStateDefinition" && method.parameters.size == 1 && method.body.isPresent) {
                    val body = method.body.get()
                    val callsSuper = body.findAll(MethodCallExpr::class.java).any {
                        it.scope.orElse(null) is SuperExpr && it.nameAsString == "createBlockStateDefinition" && it.arguments.size == 1
                    }
                    if (callsSuper) {
                        val builderParam = method.getParameter(0).nameAsString
                        for (call in body.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString != "add" || call.arguments.isEmpty() || !call.scope.isPresent) continue
                            val scope = call.scope.get()
                            val scopeType = runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull()?.substringBefore('<')
                            val isBuilder = scopeType == "net.minecraft.world.level.block.state.StateDefinition.Builder" ||
                                (scope as? NameExpr)?.nameAsString == builderParam
                            if (!isBuilder) continue
                            val waterloggedArgs = call.arguments.filter { isWaterloggedPropertyExpr(it, decl, types) }
                            if (waterloggedArgs.isEmpty()) continue
                            if (waterloggedArgs.size == call.arguments.size) {
                                val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                                if (stmt != null) {
                                    actions += stmt to { if (stmt.parentNode.isPresent) stmt.remove() }
                                } else {
                                    actions += call to { if (call.parentNode.isPresent) call.replace(scope.clone()) }
                                }
                            } else {
                                actions += call to { waterloggedArgs.forEach { arg -> if (arg.parentNode.isPresent) arg.remove() } }
                            }
                        }
                    }
                }
                if (isBlockBehaviour && method.nameAsString == "getDescriptionId" && method.parameters.isEmpty()) {
                    actions += method to {
                        method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        method.setName("modporter\$legacyGetDescriptionId")
                    }
                }
                if (isHangingEntity && method.nameAsString == "playPlacementSound" && method.parameters.isEmpty() && !isItemFrameOrPainting) {
                    actions += method to { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (isHangingEntity && method.nameAsString == "dropItem" && method.parameters.size == 1 && !method.isAbstract) {
                    val hasNewDrop = decl.methods.any { it.nameAsString == "dropItem" && it.parameters.size == 2 }
                    actions += method to {
                        method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        if (!hasNewDrop &&
                            decl.methods.none { it.nameAsString == "dropItem" && it.parameters.size == 2 }
                        ) {
                            decl.addMember(
                                StaticJavaParser.parseBodyDeclaration(
                                    "@Override public void dropItem(net.minecraft.server.level.ServerLevel modporterLevel, " +
                                        "net.minecraft.world.entity.@org.jspecify.annotations.Nullable Entity modporterEntity) { " +
                                        "this.dropItem(modporterEntity); }"
                                )
                            )
                        }
                    }
                }
                if (isStructure && method.nameAsString == "generate" && method.parameters.size == 10 && !method.isAbstract) {
                    val hasNewGenerate = decl.methods.any { it.nameAsString == "generate" && it.parameters.size == 12 }
                    actions += method to {
                        method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        if (!hasNewGenerate &&
                            decl.methods.none { it.nameAsString == "generate" && it.parameters.size == 12 }
                        ) {
                            decl.addMember(
                                StaticJavaParser.parseBodyDeclaration(
                                    "@Override public net.minecraft.world.level.levelgen.structure.StructureStart generate(" +
                                        "net.minecraft.core.Holder<net.minecraft.world.level.levelgen.structure.Structure> modporterHolder, " +
                                        "net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> modporterDimension, " +
                                        "net.minecraft.core.RegistryAccess modporterRegistryAccess, " +
                                        "net.minecraft.world.level.chunk.ChunkGenerator modporterChunkGenerator, " +
                                        "net.minecraft.world.level.biome.BiomeSource modporterBiomeSource, " +
                                        "net.minecraft.world.level.levelgen.RandomState modporterRandomState, " +
                                        "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager modporterTemplateManager, " +
                                        "long modporterSeed, net.minecraft.world.level.ChunkPos modporterChunkPos, int modporterReferences, " +
                                        "net.minecraft.world.level.LevelHeightAccessor modporterHeightAccessor, " +
                                        "java.util.function.Predicate<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>> modporterValidBiome) { " +
                                        "return this.generate(modporterRegistryAccess, modporterChunkGenerator, modporterBiomeSource, modporterRandomState, " +
                                        "modporterTemplateManager, modporterSeed, modporterChunkPos, modporterReferences, modporterHeightAccessor, modporterValidBiome); }"
                                )
                            )
                        }
                    }
                }
                if (isLiving && method.nameAsString == "spawnItemParticles" && method.parameters.size == 2) {
                    if (!method.isPublic) {
                        actions += method to {
                            method.modifiers.removeIf {
                                it.keyword == Modifier.Keyword.PROTECTED || it.keyword == Modifier.Keyword.PRIVATE
                            }
                            method.addModifier(Modifier.Keyword.PUBLIC)
                        }
                    }
                }
                if (isLiving && method.nameAsString == "getScale" && method.parameters.isEmpty() && !method.isStatic) {
                    val scaleParam = uniqueName(usedNames(method), "modporterScale")
                    actions += method to {
                        for (c in method.findAll(MethodCallExpr::class.java)) {
                            if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "getScale" && c.arguments.isEmpty()) {
                                c.replace(NameExpr(scaleParam))
                            }
                        }
                        method.setName("sanitizeScale")
                        method.addParameter(Parameter(StaticJavaParser.parseType("float"), scaleParam))
                        method.modifiers.removeIf {
                            it.keyword == Modifier.Keyword.PUBLIC || it.keyword == Modifier.Keyword.PRIVATE
                        }
                        if (method.modifiers.none { it.keyword == Modifier.Keyword.PROTECTED }) {
                            method.addModifier(Modifier.Keyword.PROTECTED)
                        }
                    }
                }
                if (isLiving && method.nameAsString == "isAffectedByFluids" && method.parameters.isEmpty() && !method.isStatic && !method.isPublic) {
                    actions += method to {
                        method.modifiers.removeIf {
                            it.keyword == Modifier.Keyword.PROTECTED || it.keyword == Modifier.Keyword.PRIVATE
                        }
                        method.addModifier(Modifier.Keyword.PUBLIC)
                    }
                }
                if (isLiving && method.nameAsString == "dropEquipment" && method.parameters.isEmpty() && !method.isStatic) {
                    val slParam = uniqueName(usedNames(method), "modporterServerLevel")
                    actions += method to {
                        method.addParameter(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), slParam))
                        for (c in method.findAll(MethodCallExpr::class.java)) {
                            if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "dropEquipment" && c.arguments.isEmpty()) {
                                c.addArgument(NameExpr(slParam))
                            }
                        }
                    }
                }
                if (isEntity && method.nameAsString == "killedEntity" && method.parameters.size == 2) {
                    val p0 = runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull()
                    val p1 = runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull()
                    if (p0 == SERVER_LEVEL && p1 == LIVING_ENTITY) {
                        actions += method to {
                            val dsParam = uniqueName(usedNames(method), "modporterDamageSource")
                            method.addParameter(
                                Parameter(StaticJavaParser.parseType("net.minecraft.world.damagesource.DamageSource"), dsParam)
                            )
                            for (c in method.findAll(MethodCallExpr::class.java)) {
                                if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "killedEntity" && c.arguments.size == 2) {
                                    c.addArgument(NameExpr(dsParam))
                                }
                            }
                        }
                    }
                }
                if (isEntity && method.nameAsString == "startRiding" && method.parameters.size == 1) {
                    val p0 = runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull()
                    if (p0 == ENTITY) {
                        actions += method to {
                            val used = usedNames(method)
                            val forceParam = uniqueName(used, "modporterForce")
                            val eventParam = uniqueName(used + forceParam, "modporterSendEvent")
                            method.addParameter(Parameter(StaticJavaParser.parseType("boolean"), forceParam))
                            method.addParameter(Parameter(StaticJavaParser.parseType("boolean"), eventParam))
                            for (c in method.findAll(MethodCallExpr::class.java)) {
                                if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "startRiding" && c.arguments.size == 1) {
                                    c.addArgument(NameExpr(forceParam))
                                    c.addArgument(NameExpr(eventParam))
                                }
                            }
                        }
                    }
                }
                if (isStackedContentsCompatible && method.nameAsString == "fillStackedContents" && method.parameters.size == 1) {
                    val p0Desc = runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull()
                    if (p0Desc == STACKED_CONTENTS && !(isTransientCrafting && method.body.map { it.statements.isEmpty() }.orElse(false))) {
                        val paramType = method.getParameter(0).type as? ClassOrInterfaceType
                        if (paramType != null) {
                            paramType.findAll(Node::class.java).forEach { skipped += it }
                            actions += paramType to {
                                paramType.replace(StaticJavaParser.parseClassOrInterfaceType(STACKED_ITEM_CONTENTS))
                                val remaining = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "StackedContents" } ||
                                    unit.findAll(NameExpr::class.java).any { it.nameAsString == "StackedContents" }
                                if (!remaining) {
                                    unit.imports.removeIf { !it.isStatic && it.nameAsString == STACKED_CONTENTS }
                                }
                            }
                        }
                    }
                }
                if (isMobEffect && method.nameAsString == "applyEffectTick" && method.parameters.size == 2) {
                    actions += method to {
                        val slParam = uniqueName(usedNames(method), "modporterServerLevel")
                        method.parameters.addFirst(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), slParam))
                        for (c in method.findAll(MethodCallExpr::class.java)) {
                            if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "applyEffectTick" && c.arguments.size == 2) {
                                c.arguments.addFirst(NameExpr(slParam))
                            }
                        }
                    }
                }
                if (isMobEffect && method.nameAsString == "applyInstantenousEffect" && method.parameters.size == 5) {
                    actions += method to {
                        val slParam = uniqueName(usedNames(method), "modporterServerLevel")
                        method.parameters.addFirst(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), slParam))
                        for (c in method.findAll(MethodCallExpr::class.java)) {
                            if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "applyInstantenousEffect" && c.arguments.size == 5) {
                                c.arguments.addFirst(NameExpr(slParam))
                            }
                        }
                    }
                }
                if (isReloadListener && method.nameAsString == "reload" && method.parameters.size == 6) {
                    val rmParam = method.getParameter(1).nameAsString
                    val barrierParam = method.getParameter(0)
                    val bgExecParam = method.getParameter(4)
                    val gameExecParam = method.getParameter(5)
                    actions += method to {
                        val sharedName = uniqueName(usedNames(method), "modporterSharedState")
                        val p0 = barrierParam.clone()
                        val p1 = bgExecParam.clone()
                        val p2 = gameExecParam.clone()
                        method.setParameters(
                            NodeList(
                                Parameter(StaticJavaParser.parseType("$PREPARABLE_RELOAD_LISTENER.SharedState"), sharedName),
                                p1,
                                p0,
                                p2
                            )
                        )
                        method.body.ifPresent { body ->
                            body.statements.addFirst(
                                StaticJavaParser.parseStatement("final net.minecraft.server.packs.resources.ResourceManager $rmParam = $sharedName.resourceManager();")
                            )
                        }
                    }
                }
            }
            if (decl.methods.any { it.isStatic && it.nameAsString == "createShearsOnlyDrop" && it.parameters.size == 1 } &&
                isSubtype(resolved, BLOCK_LOOT_SUB_PROVIDER)
            ) {
                val staticShears = decl.methods.first { it.isStatic && it.nameAsString == "createShearsOnlyDrop" && it.parameters.size == 1 }
                val renamedShears = uniqueName(usedNames(decl) + resolved.allMethods.map { it.name }, "modporter\$createShearsOnlyDrop")
                actions += staticShears to { staticShears.setName(renamedShears) }
                for (c in unit.findAll(MethodCallExpr::class.java)) {
                    if (c.nameAsString == "createShearsOnlyDrop" && c.arguments.size == 1 &&
                        runCatching { Neo2612Resolution.method(c, types).toAst().orElse(null) }.getOrNull() === staticShears
                    ) {
                        actions += c to { c.setName(renamedShears) }
                    }
                }
                for (r in unit.findAll(MethodReferenceExpr::class.java)) {
                    if (r.identifier == "createShearsOnlyDrop" &&
                        runCatching { r.resolve().toAst().orElse(null) }.getOrNull() === staticShears
                    ) {
                        actions += r to { r.setIdentifier(renamedShears) }
                    }
                }
            }
            if (!decl.isAbstract && isMerchant && !isAbstractVillager &&
                decl.methods.none { it.nameAsString == "stillValid" && it.parameters.size == 1 } &&
                resolved.allMethods.none { it.name == "stillValid" && it.paramTypes.size == 1 && !it.declaration.isAbstract }
            ) {
                val guardExpr = if (isEntity) "this.getTradingPlayer() == player && this.isAlive()" else "this.getTradingPlayer() == player"
                actions += decl to {
                    decl.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override\npublic boolean stillValid($PLAYER player) {\n    return $guardExpr;\n}"
                        )
                    )
                }
            }
        }

        // Constructor rewrites: StandingAndWallBlockItem(standing, wall, properties, direction) & ResolvableProfile 3-arg
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn == STANDING_AND_WALL_BLOCK_ITEM && creation.arguments.size == 4) {
                val arg2Desc = runCatching { Neo2612Resolution.type(creation.getArgument(2), types).describe() }.getOrNull()
                if (arg2Desc == "net.minecraft.world.item.Item.Properties") {
                    actions += creation to {
                        val props = creation.getArgument(2)
                        val dir = creation.getArgument(3)
                        props.replace(NullLiteralExpr())
                        dir.replace(NullLiteralExpr())
                        creation.setArgument(2, dir)
                        creation.setArgument(3, props)
                    }
                }
            }
            if (createdFqn == SIGN_ITEM && creation.arguments.size == 3) {
                val arg0Desc = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                if (arg0Desc == "net.minecraft.world.item.Item.Properties") {
                    actions += creation to {
                        val props = creation.getArgument(0)
                        val standing = creation.getArgument(1)
                        val wall = creation.getArgument(2)
                        props.replace(NullLiteralExpr())
                        standing.replace(NullLiteralExpr())
                        wall.replace(NullLiteralExpr())
                        creation.setArgument(0, standing)
                        creation.setArgument(1, wall)
                        creation.setArgument(2, props)
                    }
                }
            }
            if (createdFqn == "net.minecraft.core.Holder.Direct" && creation.arguments.size == 1) {
                actions += creation to {
                    creation.addArgument(StaticJavaParser.parseExpression("net.minecraft.core.component.DataComponentMap.EMPTY"))
                }
            }
            if (createdFqn == "net.minecraft.world.item.component.DyedItemColor" && creation.arguments.size == 2) {
                actions += creation to {
                    creation.getArgument(1).remove()
                }
            }
            if (createdFqn == INVENTORY && creation.arguments.size == 1) {
                actions += creation to {
                    creation.addArgument(StaticJavaParser.parseExpression("new net.minecraft.world.entity.EntityEquipment()"))
                }
            }
            if (createdFqn == RESOLVABLE_PROFILE && creation.arguments.size == 3) {
                val arg0 = creation.getArgument(0) as? MethodCallExpr
                val arg1 = creation.getArgument(1) as? MethodCallExpr
                val nameArg = arg0?.takeIf { it.nameAsString == "of" && it.arguments.size == 1 }?.getArgument(0)
                val uuidArg = arg1?.takeIf { it.nameAsString == "of" && it.arguments.size == 1 }?.getArgument(0)
                if (nameArg != null) {
                    actions += creation to {
                        creation.replace(
                            MethodCallExpr(StaticJavaParser.parseExpression(RESOLVABLE_PROFILE), "createUnresolved", NodeList(nameArg.clone()))
                        )
                    }
                } else if (uuidArg != null) {
                    actions += creation to {
                        creation.replace(
                            MethodCallExpr(StaticJavaParser.parseExpression(RESOLVABLE_PROFILE), "createUnresolved", NodeList(uuidArg.clone()))
                        )
                    }
                }
            } else if (createdFqn == RESOLVABLE_PROFILE && creation.arguments.size == 1) {
                val arg0Desc = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                if (arg0Desc == GAME_PROFILE) {
                    actions += creation to {
                        creation.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(RESOLVABLE_PROFILE),
                                "createResolved",
                                NodeList(creation.getArgument(0).clone())
                            )
                        )
                    }
                }
            }
        }

        // PathType enum constant renames (including switch case labels)
        val pathRenames = mapOf(
            "DAMAGE_FIRE" to "FIRE",
            "DANGER_FIRE" to "FIRE_IN_NEIGHBOR",
            "DAMAGE_OTHER" to "DAMAGING",
            "DANGER_OTHER" to "DAMAGING_IN_NEIGHBOR",
            "DANGER_POWDER_SNOW" to "ON_TOP_OF_POWDER_SNOW",
            "DANGER_TRAPDOOR" to "ON_TOP_OF_TRAPDOOR"
        )
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val target = pathRenames[access.nameAsString] ?: continue
            val resolved = runCatching { access.resolve() }.getOrNull() ?: continue
            if (resolved.isEnumConstant && resolved.asEnumConstant().type.asReferenceType().qualifiedName == PATH_TYPE) {
                actions += access to { access.setName(target) }
            }
        }
        val pathSwitches: List<Pair<Expression, List<com.github.javaparser.ast.stmt.SwitchEntry>>> =
            unit.findAll(com.github.javaparser.ast.stmt.SwitchStmt::class.java).map { it.selector to it.entries } +
                unit.findAll(com.github.javaparser.ast.expr.SwitchExpr::class.java).map { it.selector to it.entries }
        for ((selector, entries) in pathSwitches) {
            val selectorType = runCatching { Neo2612Resolution.type(selector, types)?.describe() }.getOrNull() ?: continue
            if (selectorType != PATH_TYPE) continue
            for (entry in entries) {
                for (label in entry.labels) {
                    val nameExpr = label as? NameExpr ?: continue
                    val target = pathRenames[nameExpr.nameAsString] ?: continue
                    actions += nameExpr to { nameExpr.setName(target) }
                }
            }
        }

        // MethodCallExpr rewrites across Items, Entities, BlockEntities, Players, Maps, LevelHeightAccessor
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            when (name) {
                "getRepairIngredient" -> {
                    if (call.arguments.isNotEmpty() || !call.scope.isPresent) continue
                    val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (enclosing != null && enclosing.nameAsString == "isValidRepairItem" && enclosing.parameters.size == 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val declaring = resolved.declaringType().qualifiedName
                    if (declaring !in setOf("net.minecraft.world.item.Tier", "net.minecraft.world.item.Tiers")) continue
                    val scope = call.scope.orElseThrow()
                    val scopeType = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull()
                    if (scopeType !in setOf(
                            "net.minecraft.world.item.Tier",
                            "net.minecraft.world.item.Tiers",
                            "net.minecraft.world.item.ToolMaterial"
                        )
                    ) continue
                    actions += call to {
                        val tag = MethodCallExpr(scope.clone(), "repairItems")
                        val holderSet = StaticJavaParser.parseExpression<MethodCallExpr>(
                            "net.minecraft.core.registries.BuiltInRegistries.ITEM.getOrThrow(null)"
                        ).apply { setArgument(0, tag) }
                        call.replace(
                            StaticJavaParser.parseExpression<MethodCallExpr>(
                                "net.minecraft.world.item.crafting.Ingredient.of((net.minecraft.core.HolderSet<net.minecraft.world.item.Item>) null)"
                            ).apply {
                                val cast = getArgument(0) as CastExpr
                                cast.setExpression(holderSet)
                            }
                        )
                    }
                }
                "addPotionTooltip" -> {
                    if (call.arguments.size != 3) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != POTION_CONTENTS || resolved.isStatic) continue
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(POTION_CONTENTS))
                        call.arguments.add(0, MethodCallExpr(scope.clone(), "getAllEffects"))
                    }
                }
                "setOwner" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != SKULL_BLOCK_ENTITY) continue
                    val mixinFqn = registerSkullMixin(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                EnclosedExpr(CastExpr(StaticJavaParser.parseType(mixinFqn), scope.clone())),
                                "modporter\$setOwner",
                                NodeList(call.getArgument(0).clone())
                            )
                        )
                    }
                }
                "updateCustomEntityTag" -> {
                    if (call.arguments.size != 4) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != ENTITY_TYPE || !resolved.isStatic) continue
                    val arg3Desc = runCatching { Neo2612Resolution.type(call.getArgument(3), types).describe() }.getOrNull() ?: continue
                    if ("CustomData" in arg3Desc) {
                        val ent = call.getArgument(2).clone()
                        val data = call.getArgument(3).clone()
                        actions += call to {
                            call.setArgument(
                                3,
                                StaticJavaParser.parseExpression(
                                    "net.minecraft.world.item.component.TypedEntityData.of($ent.getType(), $data.copyTag())"
                                )
                            )
                        }
                    }
                }
                "getFreeMapId" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeDesc = runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull() ?: continue
                    if (scopeDesc == LEVEL) {
                        val compat = markServer(project)
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(compat),
                                    "getFreeMapId",
                                    NodeList(scope.clone())
                                )
                            )
                        }
                    }
                }
                "tickCarriedBy" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != MAP_ITEM_SAVED_DATA) continue
                    actions += call to { call.addArgument(NullLiteralExpr()) }
                }
                "setRespawnPosition" -> {
                    if (call.arguments.size != 5) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), SERVER_PLAYER)) continue
                    val compat = markServer(project)
                    actions += call to {
                        val args = NodeList<Expression>(scope.clone())
                        call.arguments.forEach { args.add(it.clone()) }
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "setRespawnPosition", args))
                    }
                }
                "getRespawnPosition", "getRespawnDimension", "getRespawnAngle", "isRespawnForced" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), SERVER_PLAYER)) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), name, NodeList(scope.clone())))
                    }
                }
                "getNewDamage" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName == LIVING_DAMAGE_POST) {
                        actions += call to { call.setName("getHealthDamage") }
                    }
                }
                "kill" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (scope is SuperExpr || (scope is ThisExpr && scope.typeName.isEmpty)) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), ENTITY)) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "kill", NodeList(scope.clone())))
                    }
                }
                "convertTo" -> {
                    if (call.arguments.size != 2) continue
                    val scope = call.scope.orElse(null)
                    if (scope is SuperExpr) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), MOB)) continue
                    val arg1Desc = runCatching { Neo2612Resolution.type(call.getArgument(1), types).describe() }.getOrNull() ?: continue
                    if (arg1Desc != "boolean") continue
                    val receiverExpr = scope?.clone() ?: ThisExpr()
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "convertTo",
                                NodeList(receiverExpr, call.getArgument(0).clone(), call.getArgument(1).clone())
                            )
                        )
                    }
                }
                "getGameProfiles" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic || resolved.declaringType().qualifiedName != GAME_PROFILE_ARGUMENT) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "toGameProfiles",
                                NodeList(call.clone())
                            )
                        )
                    }
                }
                "sendParticles" -> {
                    if (call.arguments.size != 10 && call.arguments.size != 11) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), SERVER_LEVEL)) continue
                    if (call.arguments.size == 11) {
                        val arg0Desc = runCatching { Neo2612Resolution.type(call.getArgument(0), types).describe() }.getOrNull() ?: continue
                        val arg2Desc = runCatching { Neo2612Resolution.type(call.getArgument(2), types).describe() }.getOrNull() ?: continue
                        val arg3Desc = runCatching { Neo2612Resolution.type(call.getArgument(3), types).describe() }.getOrNull()
                        if (arg0Desc == SERVER_PLAYER && arg2Desc == "boolean" && arg3Desc != "boolean") {
                            actions += call to { call.arguments.add(3, BooleanLiteralExpr(false)) }
                        }
                    } else {
                        val arg1Desc = runCatching { Neo2612Resolution.type(call.getArgument(1), types).describe() }.getOrNull() ?: continue
                        val arg2Desc = runCatching { Neo2612Resolution.type(call.getArgument(2), types).describe() }.getOrNull()
                        if (arg1Desc == "boolean" && arg2Desc != "boolean") {
                            actions += call to { call.arguments.add(2, BooleanLiteralExpr(false)) }
                        }
                    }
                }
                "startRiding" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val owner = resolved.declaringType()
                    // api-types.json appends `true` only for exact Entity#startRiding(Entity, boolean); cover subclass overrides here.
                    if (owner.qualifiedName == ENTITY || !isSubtype(owner, ENTITY)) continue
                    val arg1Desc = runCatching { Neo2612Resolution.type(call.getArgument(1), types).describe() }.getOrNull() ?: continue
                    if (arg1Desc == "boolean") {
                        actions += call to { call.addArgument(BooleanLiteralExpr(true)) }
                    }
                }
                "putLongArray" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != COMPOUND_TAG) continue
                    val arg1Type = runCatching { Neo2612Resolution.type(call.getArgument(1), types) }.getOrNull() ?: continue
                    if (arg1Type.isReferenceType && isSubtype(arg1Type.asReferenceType().typeDeclaration.orElseThrow(), "java.util.List")) {
                        val compat = markServer(project)
                        actions += call to {
                            call.setArgument(
                                1,
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(compat),
                                    "toLongArray",
                                    NodeList(call.getArgument(1).clone())
                                )
                            )
                        }
                    }
                }
                "getDyeColor" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), DYE_ITEM)) continue
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                MethodCallExpr(scope.clone(), "components"),
                                "getOrDefault",
                                NodeList(
                                    FieldAccessExpr(StaticJavaParser.parseExpression(DATA_COMPONENTS), "DYE"),
                                    FieldAccessExpr(StaticJavaParser.parseExpression(DYE_COLOR), "WHITE")
                                )
                            )
                        )
                    }
                }
                "canEntityGrief" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic || resolved.declaringType().qualifiedName != EVENT_HOOKS) continue
                    val arg0Type = runCatching { Neo2612Resolution.type(call.getArgument(0), types) }.getOrNull()
                    if (arg0Type != null && arg0Type.isReferenceType &&
                        isSubtype(arg0Type.asReferenceType().typeDeclaration.orElseThrow(), SERVER_LEVEL)) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(MethodCallExpr(
                            StaticJavaParser.parseExpression(compat),
                            "canEntityGrief",
                            NodeList(call.getArgument(0).clone(), call.getArgument(1).clone())
                        ))
                    }
                }
                "getCurrentDifficultyAt" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeType = runCatching { Neo2612Resolution.type(scope, types) }.getOrNull() ?: continue
                    if (!scopeType.isReferenceType || isSubtype(scopeType.asReferenceType().typeDeclaration.orElseThrow(), SERVER_LEVEL_ACCESSOR)) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), LEVEL_ACCESSOR) && !isSubtype(resolved.declaringType(), LEVEL)) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "getCurrentDifficultyAt",
                                NodeList(scope.clone(), call.getArgument(0).clone())
                            )
                        )
                    }
                }
                "getMinSection", "getMaxSection", "getMinBuildHeight", "getMaxBuildHeight" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), LEVEL_HEIGHT_ACCESSOR)) continue
                    val renamed = when (name) {
                        "getMinSection" -> "getMinSectionY"
                        "getMaxSection" -> "getMaxSectionY"
                        "getMinBuildHeight" -> "getMinY"
                        else -> "getMaxY"
                    }
                    actions += call to { call.setName(renamed) }
                }
                "setOwnerUUID" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), TAMABLE_ANIMAL)) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "setOwnerUUID",
                                NodeList(scope.clone(), call.getArgument(0).clone())
                            )
                        )
                    }
                }
                "getDigSpeed" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (isSubtype(resolved.declaringType(), PLAYER)) {
                        actions += call to { call.setName("getDestroySpeed") }
                    }
                }
                "disableShield" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), PLAYER)) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "disableShield", NodeList(scope.clone())))
                    }
                }
                "getColor" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.isStatic && resolved.declaringType().qualifiedName in setOf(SHEEP_OLD, SHEEP_NEW)) {
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression("net.minecraft.client.color.ColorLerper.Type.SHEEP"),
                                    "getColor",
                                    NodeList(call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                "angerNearbyPiglins" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.isStatic && resolved.declaringType().qualifiedName == PIGLIN_AI) {
                        val compat = markServer(project)
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(compat),
                                    "angerNearbyPiglins",
                                    NodeList(call.getArgument(0).clone(), call.getArgument(1).clone())
                                )
                            )
                        }
                    }
                }
                "applyInstantenousEffect" -> {
                    if (call.arguments.size != 5) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), MOB_EFFECT)) continue
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        val mobArg = call.getArgument(2).clone()
                        actions += stmt to {
                            val cloneCall = call.clone()
                            val lvlName = uniqueName(usedNames(stmt), "modporterLevel")
                            cloneCall.arguments.addFirst(StaticJavaParser.parseExpression("($SERVER_LEVEL) $lvlName"))
                            stmt.replace(
                                StaticJavaParser.parseStatement("{ final net.minecraft.world.level.Level $lvlName = $mobArg.level(); if ($lvlName instanceof $SERVER_LEVEL) { $cloneCall; } }")
                            )
                        }
                    }
                }
                "isResolved", "resolve" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != RESOLVABLE_PROFILE) continue
                    val compat = markServer(project)
                    val helperName = if (name == "isResolved") "isProfileResolved" else "resolveProfile"
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), helperName, NodeList(scope.clone())))
                    }
                }
                "wrapThreadWithTaskName" -> {
                    if (call.arguments.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic || resolved.declaringType().qualifiedName != "net.minecraft.Util") continue
                    val compat = markServer(project)
                    actions += call to { call.setScope(StaticJavaParser.parseExpression(compat)) }
                }
                "getOrCreateTag" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), "net.minecraft.core.Registry")) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "getOrCreateTag",
                                NodeList(scope.clone(), call.getArgument(0).clone())
                            )
                        )
                    }
                }
                "addParticle" -> {
                    if (call.arguments.size != 8) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), LEVEL) || resolved.declaringType().qualifiedName == LEVEL) continue
                    val arg1Desc = runCatching { Neo2612Resolution.type(call.getArgument(1), types).describe() }.getOrNull()
                    val arg2Desc = runCatching { Neo2612Resolution.type(call.getArgument(2), types).describe() }.getOrNull()
                    if (arg1Desc == "boolean" && arg2Desc in setOf("double", "float", "int", "long")) {
                        actions += call to { call.arguments.add(2, BooleanLiteralExpr(false)) }
                    }
                }
                "killedEntity" -> {
                    if (call.arguments.size != 2 || call.scope.orElse(null) is SuperExpr) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!isSubtype(resolved.declaringType(), ENTITY)) continue
                    val compat = markServer(project)
                    val killerExpr = call.scope.map { it.clone() }.orElseGet { ThisExpr() }
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(compat),
                                "killedEntity",
                                NodeList(killerExpr, call.getArgument(0).clone(), call.getArgument(1).clone())
                            )
                        )
                    }
                }
                "isInFluidType" -> {
                    if (call.arguments.size != 1) continue
                    val lambda = call.getArgument(0) as? LambdaExpr ?: continue
                    if (lambda.parameters.size != 2) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val ownerFqn = resolved.declaringType().qualifiedName
                    if (ownerFqn != I_ENTITY_EXTENSION && !isSubtype(resolved.declaringType(), ENTITY)) continue
                    val pName = uniqueName(usedNames(lambda), "modporterEntity")
                    val entityParamType = if (lambda.getParameter(0).type is UnknownType) UnknownType()
                    else StaticJavaParser.parseType(ENTITY)
                    actions += lambda to {
                        lambda.parameters.addFirst(Parameter(entityParamType, pName))
                        if (!lambda.isEnclosingParameters) lambda.isEnclosingParameters = true
                    }
                }
            }
        }

        // MethodReferenceExpr rewrites: Entity::kill
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (ref.identifier != "kill") continue
            val typeExpr = ref.scope as? TypeExpr ?: continue
            val resolvedType = runCatching { typeExpr.type.resolve() }.getOrNull() ?: continue
            if (!resolvedType.isReferenceType) continue
            val decl = resolvedType.asReferenceType().typeDeclaration.orElse(null) ?: continue
            if (!isSubtype(decl, ENTITY)) continue
            val compat = markServer(project)
            actions += ref to {
                val pName = uniqueName(usedNames(ref), "modporterEntity")
                ref.replace(
                    LambdaExpr(
                        NodeList(Parameter(UnknownType(), pName)),
                        MethodCallExpr(StaticJavaParser.parseExpression(compat), "kill", NodeList(NameExpr(pName)))
                    )
                )
            }
        }
        planBatchA25ServerAndNbt(project, unit, types, actions)
        planBatchA26Gameplay(project, unit, types, reprintExpressions, actions)
    }

    private fun planNitrogenContracts(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val nitrogenRecipeItemArities = mapOf(
            "oreBlockStorageRecipesRecipesWithCustomUnpacking" to 7,
            "makePickaxeWithTag" to 4,
            "makeAxeWithTag" to 4,
            "makeShovelWithTag" to 4,
            "makeHoeWithTag" to 4,
            "makeSwordWithTag" to 4,
            "makePendantWithTag" to 4,
            "fence" to 3,
            "fenceGate" to 3,
            "makePickaxeWithBlock" to 3,
            "makeAxeWithBlock" to 3,
            "makeShovelWithBlock" to 3,
            "makeHoeWithBlock" to 3,
            "makeSwordWithBlock" to 3,
            "makePickaxe" to 3,
            "makeAxe" to 3,
            "makeShovel" to 3,
            "makeHoe" to 3,
            "makeSword" to 3,
            "makeHelmetWithTag" to 3,
            "makeChestplateWithTag" to 3,
            "makeLeggingsWithTag" to 3,
            "makeBootsWithTag" to 3,
            "makeGlovesWithTag" to 3,
            "makePendant" to 3,
            "makeRingWithTag" to 3,
            "makeHelmetWithBlock" to 2,
            "makeChestplateWithBlock" to 2,
            "makeLeggingsWithBlock" to 2,
            "makeBootsWithBlock" to 2,
            "makeGlovesWithBlock" to 2,
            "makeHelmet" to 2,
            "makeChestplate" to 2,
            "makeLeggings" to 2,
            "makeBoots" to 2,
            "makeGloves" to 2,
            "makeRing" to 2
        )
        val bossRoomTrackerForwardMethods = mapOf(
            "isBossWithinRoom" to 0,
            "isPlayerWithinRoom" to 1,
            "isPlayerWithinRoomInterior" to 1,
            "isPlayerTracked" to 1,
            "trackPlayers" to 0,
            "grantAdvancements" to 1,
            "modifyRoom" to 1
        )
        val blockPropertyPairPropertyCallsToSkip = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

        fun isBossMobType(decl: ClassOrInterfaceDeclaration): Boolean = runCatching {
            val resolved = decl.resolve()
            resolved.qualifiedName == BOSS_MOB || resolved.allAncestors.any { it.qualifiedName == BOSS_MOB }
        }.getOrDefault(false)

        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!isBossMobType(decl)) continue
            for (method in decl.methods) {
                when (method.nameAsString) {
                    "getDeathScore" -> if (method.parameters.isEmpty()) {
                        actions += method to {
                            method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                        }
                    }
                    "displayTooFarMessage" -> if (method.parameters.size == 1) {
                        val pType = runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull()
                        if (pType == PLAYER) {
                            actions += method to {
                                method.getParameter(0).setType(StaticJavaParser.parseType("net.minecraft.server.level.ServerPlayer"))
                            }
                        }
                    }
                    "convertBlock" -> if (!decl.isInterface && method.parameters.size == 1) {
                        val pType = runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull()
                        val hasThreeArg = decl.methods.any { it.nameAsString == "convertBlock" && it.parameters.size == 3 }
                        if (pType == BLOCK_STATE && !hasThreeArg) {
                            actions += method to {
                                method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                                decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "@Override public net.minecraft.world.level.block.state.BlockState convertBlock(" +
                                        "net.minecraft.world.level.Level modporterLevel, " +
                                        "net.minecraft.core.BlockPos modporterPos, " +
                                        "net.minecraft.world.level.block.state.BlockState modporterState) { " +
                                        "return this.convertBlock(modporterState); }"
                                ))
                            }
                        }
                    }
                }
            }
        }

        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation.arguments.size != 2) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn == BLOCK_PROPERTY_PAIR) {
                val arg1 = creation.getArgument(1)
                if (arg1 is MethodCallExpr && arg1.nameAsString == "properties" && arg1.arguments.isEmpty() &&
                    runCatching { Neo2612Resolution.method(arg1, types).declaringType().qualifiedName }.getOrNull() == BLOCK_PROPERTY_PAIR) {
                    blockPropertyPairPropertyCallsToSkip += arg1
                    continue
                }
                val recipeCompat = markRecipe(project)
                actions += creation to {
                    creation.setArgument(1, StaticJavaParser.parseExpression("$recipeCompat.toOptionalPropertyValues(${creation.getArgument(1)})"))
                }
            }
        }

        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation.arguments.size != 4) continue
            val createdFqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn != BOSS_ROOM_TRACKER) continue
            val arg2Type = runCatching { Neo2612Resolution.type(creation.getArgument(2), types).describe() }.getOrNull()
            if (arg2Type != AABB) continue
            val bossCompat = markNitrogenBoss(project)
            actions += creation to {
                val args = creation.arguments.joinToString(", ") { it.clone().toString() }
                creation.replace(StaticJavaParser.parseExpression("$bossCompat.createTracker($args)"))
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val expectedRecipeArity = nitrogenRecipeItemArities[call.nameAsString]
            if (expectedRecipeArity != null && call.arguments.size == expectedRecipeArity) {
                val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                if (declaring == NITROGEN_RECIPE_PROVIDER) {
                    actions += call to {
                        call.arguments.add(0, StaticJavaParser.parseExpression("this.items"))
                    }
                    continue
                }
            }
            when (call.nameAsString) {
                "pair" -> if (call.arguments.size == 2) {
                    val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (declaring == NITROGEN_RECIPE_PROVIDER) {
                        val arg1 = call.getArgument(1)
                        if (arg1 is MethodCallExpr && arg1.nameAsString == "properties" && arg1.arguments.isEmpty() &&
                            runCatching { Neo2612Resolution.method(arg1, types).declaringType().qualifiedName }.getOrNull() == BLOCK_PROPERTY_PAIR) {
                            blockPropertyPairPropertyCallsToSkip += arg1
                            continue
                        }
                        val recipeCompat = markRecipe(project)
                        actions += call to {
                            call.setArgument(1, StaticJavaParser.parseExpression("$recipeCompat.toOptionalPropertyValues(${call.getArgument(1)})"))
                        }
                    }
                }
                "of" -> if (call.arguments.size == 2) {
                    val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (declaring == BLOCK_PROPERTY_PAIR) {
                        val arg1 = call.getArgument(1)
                        if (arg1 is MethodCallExpr && arg1.nameAsString == "properties" && arg1.arguments.isEmpty() &&
                            runCatching { Neo2612Resolution.method(arg1, types).declaringType().qualifiedName }.getOrNull() == BLOCK_PROPERTY_PAIR) {
                            blockPropertyPairPropertyCallsToSkip += arg1
                            continue
                        }
                        val recipeCompat = markRecipe(project)
                        actions += call to {
                            call.setArgument(1, StaticJavaParser.parseExpression("$recipeCompat.toOptionalPropertyValues(${call.getArgument(1)})"))
                        }
                    }
                }
                "properties" -> if (call.arguments.isEmpty() && call !in blockPropertyPairPropertyCallsToSkip) {
                    val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (declaring == BLOCK_PROPERTY_PAIR) {
                        val recipeCompat = markRecipe(project)
                        actions += call to {
                            call.replace(StaticJavaParser.parseExpression("$recipeCompat.fromPropertyValues(${call.clone()})"))
                        }
                    }
                }
                "createForgeSilkTouchOrShearsDispatchTable" -> if (call.arguments.size == 2) {
                    val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    val inheritsNitrogenLoot = declaring == null && (
                        unit.imports.any { it.nameAsString == NITROGEN_BLOCK_LOOT_SUB_PROVIDER } ||
                            unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
                                runCatching { isSubtype(cls.resolve(), NITROGEN_BLOCK_LOOT_SUB_PROVIDER) }.getOrDefault(false) ||
                                    cls.extendedTypes.any { it.nameAsString.contains("BlockLootSubProvider") }
                            }
                        )
                    if (declaring == NITROGEN_BLOCK_LOOT_SUB_PROVIDER || inheritsNitrogenLoot) {
                        actions += call to {
                            call.arguments.add(0, StaticJavaParser.parseExpression("this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)"))
                        }
                    }
                }
                "getHighestPastTier", "getCurrentTier", "getHighestGroup" -> if (call.arguments.isEmpty()) {
                    val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (declaring == NITROGEN_USER) {
                        actions += call to {
                            val wrapped = StaticJavaParser.parseExpression<Expression>("(${call.clone()}.orElse(null))")
                            call.replace(wrapped)
                        }
                    }
                }
                "displayTooFarMessage" -> if (call.arguments.size == 1) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val declaring = resolved.declaringType().qualifiedName
                    if (declaring == BOSS_MOB || resolved.declaringType().allAncestors.any { it.qualifiedName == BOSS_MOB }) {
                        val bossCompat = markNitrogenBoss(project)
                        actions += call to {
                            val receiver = call.scope.orElse(null)?.clone()?.toString() ?: "this"
                            val arg0 = call.getArgument(0).clone()
                            call.replace(StaticJavaParser.parseExpression("$bossCompat.displayTooFarMessage($receiver, $arg0)"))
                        }
                    }
                }
                "addBossSaveData", "readBossSaveData" -> if (call.arguments.size == 2) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val declaring = resolved.declaringType().qualifiedName
                    if (declaring == BOSS_MOB) {
                        val bossCompat = markNitrogenBoss(project)
                        val mName = call.nameAsString
                        actions += call to {
                            val receiver = call.scope.orElse(null)?.clone()?.toString() ?: "this"
                            val args = call.arguments.joinToString(", ") { it.clone().toString() }
                            call.replace(StaticJavaParser.parseExpression("$bossCompat.$mName($receiver, $args)"))
                        }
                    }
                }
                "addAdditionalSaveData" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName == BOSS_ROOM_TRACKER) {
                        val bossCompat = markNitrogenBoss(project)
                        actions += call to {
                            call.replace(StaticJavaParser.parseExpression("$bossCompat.saveTracker(${call.scope.get().clone()})"))
                        }
                    }
                }
                "readAdditionalSaveData" -> if (call.arguments.size == 2) {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.isStatic && resolved.declaringType().qualifiedName == BOSS_ROOM_TRACKER) {
                        val bossCompat = markNitrogenBoss(project)
                        actions += call to {
                            val args = call.arguments.joinToString(", ") { it.clone().toString() }
                            call.replace(StaticJavaParser.parseExpression("$bossCompat.loadTracker($args)"))
                        }
                    }
                }
                in bossRoomTrackerForwardMethods -> {
                    val expectedArgs = bossRoomTrackerForwardMethods.getValue(call.nameAsString)
                    if (call.arguments.size == expectedArgs && call.scope.isPresent) {
                        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                        if (resolved.declaringType().qualifiedName == BOSS_ROOM_TRACKER) {
                            val scopeExpr = call.scope.get()
                            val bossExpr = when {
                                scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getDungeon" && scopeExpr.arguments.isEmpty() ->
                                    scopeExpr.scope.orElse(null)?.toString() ?: "this"
                                call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let(::isBossMobType) == true -> "this"
                                else -> null
                            } ?: continue
                            val bossCompat = markNitrogenBoss(project)
                            val mName = call.nameAsString
                            actions += call to {
                                val extra = if (call.arguments.isEmpty()) "" else ", " + call.arguments.joinToString(", ") { it.clone().toString().trim() }
                                call.replace(StaticJavaParser.parseExpression("$bossCompat.$mName(${scopeExpr.clone()}, $bossExpr$extra)"))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun planBatchA26Gameplay(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        reprints: MutableList<Expression>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        fun isDescendantOf(decl: ResolvedReferenceTypeDeclaration, targetFqn: String): Boolean =
            isSubtype(decl, targetFqn)

        fun resolveExprTypeFqn(expr: Expression): String? = runCatching {
            val resolved = expr.calculateResolvedType()
            if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveMethodDeclaringFqn(call: MethodCallExpr): String? =
            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

        fun resolveFieldOwnerFqn(expr: Expression): Pair<String, String>? = runCatching {
            val resolved = when (expr) {
                is FieldAccessExpr -> expr.resolve()
                is NameExpr -> expr.resolve()
                else -> return@runCatching null
            }
            if (!resolved.isField) return@runCatching null
            val fieldDecl = resolved.asField()
            val owner = fieldDecl.declaringType().qualifiedName
            val name = when (expr) {
                is FieldAccessExpr -> expr.nameAsString
                is NameExpr -> expr.nameAsString
                else -> return@runCatching null
            }
            owner to name
        }.getOrNull()

        val handledDirections = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
        for (td in unit.findAll(TypeDeclaration::class.java)) {
            if (td !is ClassOrInterfaceDeclaration || td.extendedTypes.isEmpty()) continue
            val decl = runCatching { td.resolve() }.getOrNull() ?: continue
            if (isSubtype(decl, HANGING_ENTITY)) {
                val assignTargets = IdentityHashMap<Expression, AssignExpr>()
                for (assign in td.findAll(AssignExpr::class.java)) {
                    if (assign.operator == AssignExpr.Operator.ASSIGN &&
                        (assign.target is FieldAccessExpr || assign.target is NameExpr)
                    ) {
                        assignTargets[assign.target] = assign
                    }
                }
                // Rewrite RHS reads before copying them into a setter. The old field
                // write did not perform rotation, validate horizontal axes or call
                // overridden setDirection methods (which can re-enter this write).
                for (expr in td.findAll(Expression::class.java).asReversed()) {
                    if (expr !is FieldAccessExpr && expr !is NameExpr) continue
                    val name = if (expr is FieldAccessExpr) expr.nameAsString else (expr as NameExpr).nameAsString
                    if (name != "direction") continue
                    val owner = resolveFieldOwnerFqn(expr)?.first ?: continue
                    if (owner != HANGING_ENTITY || !handledDirections.add(expr)) continue
                    val receiver = (expr as? FieldAccessExpr)?.scope ?: ThisExpr()
                    val assign = assignTargets[expr]
                    if (assign != null) {
                        actions += assign to {
                            val call = MethodCallExpr(receiver.clone(), "setDirectionRaw", NodeList(assign.value.clone()))
                            assign.replace(call)
                        }
                    } else {
                        actions += expr to {
                            expr.replace(MethodCallExpr(receiver.clone(), "getDirection"))
                        }
                    }
                }
            }
        }

        for (imp in unit.imports.toList()) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == MOSS_BLOCK) {
                actions += imp to { imp.setName(BONEMEALABLE_FEATURE_PLACER_BLOCK) }
            }
        }
        for (typeRef in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (typeRef.nameAsString != "MossBlock") continue
            val qn = runCatching {
                val r = typeRef.resolve()
                if (r.isReferenceType) r.asReferenceType().qualifiedName else null
            }.getOrNull()
            if (qn == MOSS_BLOCK) {
                actions += typeRef to {
                    if (typeRef.scope.isPresent) {
                        typeRef.setScope(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.level.block"))
                    }
                    typeRef.setName("BonemealableFeaturePlacerBlock")
                }
            }
        }

        for (assign in unit.findAll(AssignExpr::class.java)) {
            if (assign.operator != AssignExpr.Operator.ASSIGN) continue
            val target = assign.target as? ArrayAccessExpr ?: continue
            val arrField = target.name as? FieldAccessExpr ?: continue
            if (arrField.nameAsString != "handDropChances") continue
            val scopeExpr = arrField.scope
            val ownerFqn = resolveFieldOwnerFqn(arrField)?.first
                ?: resolveExprTypeFqn(scopeExpr)?.takeIf {
                    runCatching { isSubtype(types.solveType(it), MOB) }.getOrDefault(false)
                }
                ?: continue
            if (ownerFqn != MOB && !runCatching { isSubtype(types.solveType(ownerFqn), MOB) }.getOrDefault(false)) continue
            val helper = markServer(project)
            actions += assign to {
                assign.replace(
                    MethodCallExpr(
                        StaticJavaParser.parseExpression(helper),
                        "setHandDropChance",
                        NodeList(scopeExpr.clone(), target.index.clone(), assign.value.clone())
                    )
                )
            }
        }

        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            when (fa.nameAsString) {
                "lastHurtByPlayerTime" -> {
                    val scopeFqn = resolveExprTypeFqn(fa.scope)
                    if (scopeFqn != null && runCatching { isSubtype(types.solveType(scopeFqn), LIVING_ENTITY) }.getOrDefault(false)) {
                        actions += fa to { fa.setName("lastHurtByPlayerMemoryTime") }
                    }
                }
                "lastHurtByPlayer" -> {
                    val parent = fa.parentNode.orElse(null)
                    if (parent is AssignExpr && parent.target === fa) continue
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === fa && parent.nameAsString == "getPlayer") continue
                    val scopeFqn = resolveExprTypeFqn(fa.scope)
                    if (scopeFqn != null && runCatching { isSubtype(types.solveType(scopeFqn), LIVING_ENTITY) }.getOrDefault(false)) {
                        actions += fa to {
                            val levelCall = MethodCallExpr(fa.scope.clone(), "level")
                            fa.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression("net.minecraft.world.entity.EntityReference"),
                                    "getPlayer",
                                    NodeList(fa.clone(), levelCall)
                                )
                            )
                        }
                    }
                }
                "EFFECT", "INSTANT_EFFECT" -> {
                    val owner = resolveFieldOwnerFqn(fa)?.first ?: continue
                    if (owner != PARTICLE_TYPES) continue
                    val parentCall = fa.parentNode.orElse(null) as? MethodCallExpr ?: continue
                    val index = parentCall.arguments.indexOfFirst { it === fa }
                    if (index < 0) continue
                    val direct = index == 0 && parentCall.nameAsString in setOf("addParticle", "addAlwaysVisibleParticle", "sendParticles")
                    if (!direct && !runCatching {
                            val method = Neo2612Resolution.method(parentCall, types)
                            method.getParam(index).type.erasure().describe() == "net.minecraft.core.particles.ParticleOptions"
                        }.getOrDefault(false)) continue
                    val particle = fa.nameAsString
                    actions += fa to {
                        fa.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression("net.minecraft.core.particles.SpellParticleOption"),
                                "create",
                                NodeList(
                                    StaticJavaParser.parseExpression("net.minecraft.core.particles.ParticleTypes.$particle"),
                                    StaticJavaParser.parseExpression("-1"),
                                    StaticJavaParser.parseExpression("1.0F")
                                )
                            )
                        )
                    }
                }
            }
        }

        val unitText by lazy { unit.toString() }
        val usesItemProperties by lazy {
            unit.imports.any { it.nameAsString.contains("ItemProperties") || it.nameAsString.contains("ItemPropertyFunction") } ||
                unitText.contains("ItemProperties") || unitText.contains("ItemPropertyFunction") || unitText.contains("LegacyItemVisuals")
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val argCount = call.arguments.size
            val isCandidate = when (name) {
                "set" -> argCount == 2 && (call.getArgument(0) as? FieldAccessExpr)?.nameAsString == "BLOCK_ENTITY_DATA"
                "getProfilePermissions", "tell", "getTimeOfDay", "dropItem" -> argCount == 1
                "shouldRenderFace" -> argCount == 5
                "getFrame", "getIcon" -> argCount == 0
                "isEmpty" -> argCount == 0 && call.scope.isPresent
                "setPixelRGBA" -> argCount == 3
                "forEach" -> argCount == 1 && (call.getArgument(0) as? LambdaExpr)?.let {
                    it.parameters.size == 2 && it.parameters.all { p -> p.type is UnknownType }
                } == true
                else -> false
            }
            if (!isCandidate) continue
            val owner = if (name in setOf("set", "forEach", "isEmpty")) null else resolveMethodDeclaringFqn(call)
            when {
                call.nameAsString == "set" && call.arguments.size == 2 -> {
                    val arg0 = call.getArgument(0) as? FieldAccessExpr ?: continue
                    if (arg0.nameAsString != "BLOCK_ENTITY_DATA") continue
                    if (resolveFieldOwnerFqn(arg0)?.first != DATA_COMPONENTS) continue
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    val scopeFqn = resolveExprTypeFqn(scopeExpr) ?: continue
                    if (scopeFqn != ITEM_STACK) continue
                    val arg1 = call.getArgument(1)
                    val customOf = (arg1 as? MethodCallExpr)?.takeIf {
                        it.nameAsString == "of" && it.arguments.size == 1 &&
                            resolveMethodDeclaringFqn(it) == CUSTOM_DATA
                    }
                    val helper = markServer(project)
                    if (customOf != null) {
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(helper),
                                    "setBlockEntityCustomData",
                                    NodeList(scopeExpr.clone(), customOf.getArgument(0).clone())
                                )
                            )
                        }
                    } else if (resolveExprTypeFqn(arg1) == CUSTOM_DATA) {
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(helper),
                                    "setBlockEntityData",
                                    NodeList(scopeExpr.clone(), arg1.clone())
                                )
                            )
                        }
                    }
                }
                call.nameAsString == "getProfilePermissions" && call.arguments.size == 1 && owner == MINECRAFT_SERVER -> {
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    val helper = markServer(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(helper),
                                "getProfilePermissions",
                                NodeList(scopeExpr.clone(), call.getArgument(0).clone())
                            )
                        )
                    }
                }
                call.nameAsString == "tell" && call.arguments.size == 1 &&
                    (owner == BLOCKABLE_EVENT_LOOP || owner == MINECRAFT_SERVER ||
                        (owner != null && runCatching { isSubtype(types.solveType(owner), BLOCKABLE_EVENT_LOOP) }.getOrDefault(false))) -> {
                    actions += call to { call.setName("schedule") }
                }
                call.nameAsString == "getFrame" && call.arguments.isEmpty() && owner == ITEM_STACK -> {
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    val helperExpr = if (usesItemProperties) "${pkgPrefix(project)}.client.LegacyItemVisuals" else markServer(project)
                    actions += call to {
                        call.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression(helperExpr),
                                "legacyFrame",
                                NodeList(scopeExpr.clone())
                            )
                        )
                    }
                }
                call.nameAsString == "getTimeOfDay" && call.arguments.size == 1 &&
                    (owner == LEVEL || owner == CLIENT_LEVEL || owner == SERVER_LEVEL || owner == LEVEL_READER || owner == LEVEL_ACCESSOR || owner == LEVEL_TIME_ACCESS) -> {
                    val scopeExpr = call.scope.orElse(ThisExpr())
                    val helper = markServer(project)
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        call.arguments.add(0, scopeExpr.clone())
                    }
                }
                call.nameAsString == "shouldRenderFace" && call.arguments.size == 5 && owner == BLOCK -> {
                    val helper = markServer(project)
                    actions += call to {
                        if (call.scope.orElse(null)?.toString()?.contains("LegacyBakedModels") != true) {
                            call.setScope(StaticJavaParser.parseExpression(helper))
                        }
                    }
                }
                call.nameAsString == "getIcon" && call.arguments.isEmpty() && owner == DISPLAY_INFO -> {
                    val parent = call.parentNode.orElse(null) as? MethodCallExpr
                    if (parent != null && parent.nameAsString == "create" && parent.scope.orElse(null) === call) continue
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    actions += call to {
                        val createCall = MethodCallExpr(MethodCallExpr(scopeExpr.clone(), "getIcon"), "create")
                        call.replace(createCall)
                        reprints += createCall
                    }
                }
                call.nameAsString == "isEmpty" && call.arguments.isEmpty() &&
                    (resolveExprTypeFqn(call.scope.orElseThrow()) == ITEM_INSTANCE || (call.scope.orElse(null)?.let { s ->
                        val c = s as? MethodCallExpr
                        c != null && c.nameAsString in setOf("getParameter", "getOptionalParameter") &&
                            c.arguments.size == 1 && c.getArgument(0).toString().endsWith("TOOL")
                    } == true)) -> {
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    actions += call to {
                        call.replace(
                            EnclosedExpr(
                                BinaryExpr(
                                    MethodCallExpr(scopeExpr.clone(), "count"),
                                    StaticJavaParser.parseExpression("0"),
                                    BinaryExpr.Operator.LESS_EQUALS
                                )
                            )
                        )
                    }
                }
                call.nameAsString == "setPixelRGBA" && call.arguments.size == 3 && owner == NATIVE_IMAGE -> {
                    actions += call to { call.setName("setPixelABGR") }
                }
                call.nameAsString == "dropItem" && call.arguments.size == 1 -> {
                    if (owner == HANGING_ENTITY || (owner != null && runCatching { isSubtype(types.solveType(owner), HANGING_ENTITY) }.getOrDefault(false))) {
                        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        if (enclosing != null && enclosing.nameAsString == "dropItem" && enclosing.parameters.size == 2) continue
                        val scopeExpr = call.scope.orElse(null) ?: ThisExpr()
                        if (scopeExpr is ThisExpr && enclosing?.nameAsString == "dropItem") continue
                        val helper = markServer(project)
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(helper),
                                    "dropHangingItem",
                                    NodeList(scopeExpr.clone(), call.getArgument(0).clone())
                                )
                            )
                        }
                    }
                }
                call.nameAsString == "forEach" && call.arguments.size == 1 -> {
                    val lambda = call.getArgument(0) as? LambdaExpr ?: continue
                    if (lambda.parameters.size != 2 || !lambda.parameters.all { it.type is UnknownType }) continue
                    val scopeExpr = call.scope.orElse(null) ?: continue
                    val scopeFqn = resolveExprTypeFqn(scopeExpr) ?: continue
                    val unboxedParam = when {
                        scopeFqn.startsWith("it.unimi.dsi.fastutil.ints.Int2") -> lambda.parameters[0].nameAsString
                        scopeFqn.startsWith("it.unimi.dsi.fastutil.objects.Object2Int") -> lambda.parameters[1].nameAsString
                        else -> continue
                    }
                    for (intValCall in lambda.body.findAll(MethodCallExpr::class.java)) {
                        if (intValCall.nameAsString == "intValue" && intValCall.arguments.isEmpty() &&
                            (intValCall.scope.orElse(null) as? NameExpr)?.nameAsString == unboxedParam
                        ) {
                            actions += intValCall to { intValCall.replace(NameExpr(unboxedParam)) }
                        }
                    }
                }
            }
        }
    }

    private fun planBatchA25ServerAndNbt(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val compatProfileCacheFqn = "${serverCompatFqn(project)}.GameProfileCache"
        val profileCacheEdits = mutableListOf<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>()
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit.nameAsString != "GameProfileCache") continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (fqn == GAME_PROFILE_CACHE) {
                markServer(project)
                profileCacheEdits += cit to { _ -> StaticJavaParser.parseClassOrInterfaceType(compatProfileCacheFqn) }
            }
        }
        if (profileCacheEdits.isNotEmpty()) {
            actions += Neo2612SafeTypeRewriter.planTypeReplacements(unit, profileCacheEdits)
        }
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == GAME_PROFILE_CACHE) {
                actions += imp to { imp.remove() }
            }
        }

        val compoundGetterDefaults = mapOf(
            "getInt" to ("getIntOr" to "0"),
            "getLong" to ("getLongOr" to "0L"),
            "getFloat" to ("getFloatOr" to "0.0F"),
            "getDouble" to ("getDoubleOr" to "0.0D"),
            "getShort" to ("getShortOr" to "(short) 0"),
            "getByte" to ("getByteOr" to "(byte) 0"),
            "getBoolean" to ("getBooleanOr" to "false"),
            "getString" to ("getStringOr" to "\"\"")
        )
        for (mref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (mref.identifier == "getItems" && mref.scope is TypeExpr) {
                val scopeFqn = runCatching { (mref.scope as TypeExpr).type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (scopeFqn == "net.minecraft.world.item.crafting.Ingredient") {
                    val compat = markRecipe(project)
                    actions += mref to {
                        mref.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(compat)))
                    }
                }
                continue
            }
            val getterMapping = compoundGetterDefaults[mref.identifier] ?: continue
            val scope = mref.scope
            val isUnboundType = scope is TypeExpr &&
                runCatching { scope.type.resolve().asReferenceType().qualifiedName }.getOrNull() == COMPOUND_TAG
            val receiverExpr: Expression? = when {
                isUnboundType -> null
                scope is TypeExpr -> StaticJavaParser.parseExpression<Expression>(scope.type.asString())
                scope is NameExpr || scope is ThisExpr || scope is FieldAccessExpr -> scope
                else -> null
            }
            val resolvesCompound = runCatching { mref.resolve().declaringType().qualifiedName == COMPOUND_TAG }.getOrDefault(false)
            val receiverIsCompound = resolvesCompound || isUnboundType ||
                (receiverExpr != null && (
                    runCatching { Neo2612Resolution.type(receiverExpr, types).describe() }.getOrNull() == COMPOUND_TAG ||
                        (receiverExpr is NameExpr && runCatching {
                            JavaParserFactory.getContext(mref, types).solveSymbol(receiverExpr.nameAsString).let { sym ->
                                sym.isSolved && sym.correspondingDeclaration.type.describe() == COMPOUND_TAG
                            }
                        }.getOrDefault(false))
                    ))
            if (!receiverIsCompound) continue
            val keyName = uniqueName(usedNames(mref), "modporterTagKey")
            if (isUnboundType) {
                val tagName = uniqueName(usedNames(mref) + keyName, "modporterTag")
                actions += mref to {
                    mref.replace(
                        LambdaExpr(
                            NodeList(Parameter(UnknownType(), tagName), Parameter(UnknownType(), keyName)),
                            MethodCallExpr(
                                NameExpr(tagName),
                                getterMapping.first,
                                NodeList(NameExpr(keyName), StaticJavaParser.parseExpression(getterMapping.second))
                            )
                        )
                    )
                }
            } else if (receiverExpr != null) {
                actions += mref to {
                    mref.replace(
                        LambdaExpr(
                            NodeList(Parameter(UnknownType(), keyName)),
                            MethodCallExpr(
                                receiverExpr.clone(),
                                getterMapping.first,
                                NodeList(NameExpr(keyName), StaticJavaParser.parseExpression(getterMapping.second))
                            )
                        )
                    )
                }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "getProfileCache" -> {
                    if (call.arguments.isNotEmpty() || call.scope.isEmpty) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
                    if (owner != "net.minecraft.server.MinecraftServer") continue
                    val compat = markServer(project)
                    val scope = call.scope.get()
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(compat))
                        call.arguments.add(0, scope)
                    }
                }
                "getNearbyPlayers" -> {
                    if (call.arguments.size != 3 || call.scope.isEmpty) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
                    if (owner !in setOf("net.minecraft.world.level.EntityGetter", "net.minecraft.world.level.Level", "net.minecraft.server.level.ServerLevel")) continue
                    val compat = markServer(project)
                    val scope = call.scope.get()
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(compat))
                        call.arguments.add(0, scope)
                    }
                }
                "byColor" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic || resolved.declaringType().qualifiedName != DYE_ITEM) continue
                    val compat = markServer(project)
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(compat))
                        call.setName("dyeByColor")
                    }
                }
                "store" -> {
                    if (call.arguments.size != 1 || call.scope.isEmpty) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
                    if (owner != "net.minecraft.world.entity.ai.gossip.GossipContainer") continue
                    val compat = markServer(project)
                    val scope = call.scope.get()
                    actions += call to {
                        val opsArg = call.getArgument(0).clone()
                        call.setScope(StaticJavaParser.parseExpression(compat))
                        call.setName("storeGossips")
                        call.setArguments(NodeList(scope.clone(), opsArg))
                    }
                }
                "saveToItem" -> {
                    if (call.arguments.size != 2 || call.scope.isEmpty) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
                    if (owner != BLOCK_ENTITY) continue
                    val compat = markServer(project)
                    val scope = call.scope.get()
                    actions += call to {
                        val origArgs = call.arguments.map { it.clone() }
                        call.setScope(StaticJavaParser.parseExpression(compat))
                        call.setArguments(NodeList(listOf(scope.clone()) + origArgs))
                    }
                }
                "withFont" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != "net.minecraft.network.chat.Style") continue
                    val paramType = resolved.getParam(0).type.describe()
                    if (paramType !in setOf(RESOURCE_LOCATION, IDENTIFIER)) continue
                    val compat = markServer(project)
                    actions += call to {
                        val arg = call.getArgument(0).clone()
                        call.setArgument(0, MethodCallExpr(StaticJavaParser.parseExpression(compat), "fontResource", NodeList(arg)))
                    }
                }
            }
        }
    }

    private fun planBatchA27ServerAndWorldgen(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        fun resolveMethodDeclaringFqn(call: MethodCallExpr): String? =
            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

        fun resolveExprTypeFqn(expr: Expression): String? = runCatching {
            val t = Neo2612Resolution.type(expr, types)
            if (t.isReferenceType) t.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveTypeDecl(expr: Expression): ResolvedReferenceTypeDeclaration? = runCatching {
            val t = Neo2612Resolution.type(expr, types)
            if (t.isReferenceType) t.asReferenceType().typeDeclaration.orElse(null) else null
        }.getOrNull()

        // 1. FloatProvider.CODEC & UniformInt.CODEC field accesses
        var removedFloatProvider = false
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa in skipped || fa.nameAsString != "CODEC") continue
            val ownerFqn = runCatching {
                val r = fa.resolve()
                if (r.isField) r.asField().declaringType().qualifiedName else null
            }.getOrNull() ?: resolveExprTypeFqn(fa.scope)
            when (ownerFqn) {
                FLOAT_PROVIDER -> {
                    removedFloatProvider = true
                    skipped += fa
                    actions += fa to {
                        fa.replace(StaticJavaParser.parseExpression("net.minecraft.util.valueproviders.FloatProviders.CODEC"))
                    }
                }
                UNIFORM_INT -> {
                    skipped += fa
                    actions += fa to {
                        fa.replace(StaticJavaParser.parseExpression("net.minecraft.util.valueproviders.UniformInt.MAP_CODEC.codec()"))
                    }
                }
            }
        }
        if (removedFloatProvider) {
            actions += unit to {
                val stillUsed = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "FloatProvider" } ||
                    unit.findAll(NameExpr::class.java).any { it.nameAsString == "FloatProvider" }
                if (!stillUsed) {
                    unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == FLOAT_PROVIDER }
                }
            }
        }

        // 2. UserWhiteList / UserWhiteListEntry constructors & super(file)
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (oce.anonymousClassBody.isPresent || oce.arguments.size != 1) continue
            val createdFqn = runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (createdFqn == USER_WHITE_LIST) {
                actions += oce to {
                    oce.addArgument(StaticJavaParser.parseExpression("new net.minecraft.server.notifications.EmptyNotificationService()"))
                }
            } else if (createdFqn == USER_WHITE_LIST_ENTRY && resolveExprTypeFqn(oce.getArgument(0)) == GAME_PROFILE) {
                actions += oce to {
                    val arg0 = oce.getArgument(0).clone()
                    oce.setArgument(0, ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(NAME_AND_ID), NodeList(arg0)))
                }
            }
        }
        for (inv in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (inv.isThis || inv.arguments.size != 1) continue
            val cls = inv.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val resolved = runCatching { cls.resolve() }.getOrNull() ?: continue
            if (isSubtype(resolved, USER_WHITE_LIST)) {
                actions += inv to {
                    inv.addArgument(StaticJavaParser.parseExpression("new net.minecraft.server.notifications.EmptyNotificationService()"))
                }
            }
        }

        // 3. Music & SoundInstance method references
        val musicRenames = mapOf("getEvent" to "sound", "getMinDelay" to "minDelay", "getMaxDelay" to "maxDelay")
        for (mref in unit.findAll(MethodReferenceExpr::class.java)) {
            val musicTarget = musicRenames[mref.identifier]
            if (musicTarget != null) {
                val scopeFqn = (mref.scope as? TypeExpr)?.type?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
                    ?: runCatching { mref.resolve().declaringType().qualifiedName }.getOrNull()
                if (scopeFqn == MUSIC) {
                    actions += mref to { mref.setIdentifier(musicTarget) }
                }
                continue
            }
            if (mref.identifier == "getLocation") {
                val decl = (mref.scope as? TypeExpr)?.type?.let { runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() }
                    ?: runCatching { mref.resolve().declaringType() }.getOrNull()
                if (decl != null && isSubtype(decl, SOUND_INSTANCE)) {
                    actions += mref to { mref.setIdentifier("getIdentifier") }
                }
            }
        }

        // 4. MethodCallExpr deltas
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in skipped) continue
            when (call.nameAsString) {
                "findResource" -> {
                    if (hasModFilePackCandidates()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = resolveMethodDeclaringFqn(call) ?: continue
                    if (owner != MOD_FILE) continue
                    val compat = markServer(project)
                    actions += call to {
                        val args = NodeList<Expression>(scope.clone())
                        call.arguments.forEach { args.add(it.clone()) }
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "findModResource", args))
                    }
                }
                "readPackMetadata" -> {
                    if (call.arguments.size != 3) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (!resolved.isStatic || resolved.declaringType().qualifiedName != PACK) continue
                    val arg2 = call.getArgument(2)
                    val packTypeField = arg2.findAll(FieldAccessExpr::class.java).firstOrNull {
                        it.nameAsString in setOf("CLIENT_RESOURCES", "SERVER_DATA")
                    } ?: call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        ?.findAll(FieldAccessExpr::class.java)?.firstOrNull {
                            it.nameAsString in setOf("CLIENT_RESOURCES", "SERVER_DATA")
                        }
                    val packTypeExpr = if (packTypeField?.nameAsString == "SERVER_DATA") {
                        "net.minecraft.server.packs.PackType.SERVER_DATA"
                    } else {
                        "net.minecraft.server.packs.PackType.CLIENT_RESOURCES"
                    }
                    actions += call to { call.addArgument(StaticJavaParser.parseExpression(packTypeExpr)) }
                }
                "isWhiteListed", "remove", "get", "callContains" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (resolveExprTypeFqn(call.getArgument(0)) != GAME_PROFILE) continue
                    val matchesList = if (call.nameAsString == "callContains") {
                        val scopeDecl = resolveTypeDecl(scope)
                        val astDecl = scopeDecl?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                        val isStoredUserListMixin = astDecl?.annotations?.any { ann ->
                            ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                                ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                                    runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull() == STORED_USER_LIST
                                }
                        } == true
                        isStoredUserListMixin || resolveMethodDeclaringFqn(call) == STORED_USER_LIST
                    } else {
                        val ownerDecl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull()
                        val scopeDecl = resolveTypeDecl(scope)
                        (ownerDecl != null && (ownerDecl.qualifiedName == USER_WHITE_LIST || isSubtype(ownerDecl, STORED_USER_LIST))) ||
                            (scopeDecl != null && (scopeDecl.qualifiedName == USER_WHITE_LIST || isSubtype(scopeDecl, STORED_USER_LIST)))
                    }
                    if (!matchesList) continue
                    actions += call to {
                        val arg0 = call.getArgument(0).clone()
                        call.setArgument(0, ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(NAME_AND_ID), NodeList(arg0)))
                    }
                }
                "kickUnlistedPlayers" -> {
                    if (call.arguments.size != 1) continue
                    val owner = resolveMethodDeclaringFqn(call) ?: continue
                    if (owner != MINECRAFT_SERVER) continue
                    actions += call to { call.getArgument(0).remove() }
                }
                "getEvent", "getMinDelay", "getMaxDelay" -> {
                    if (call.arguments.isNotEmpty()) continue
                    if (resolveMethodDeclaringFqn(call) != MUSIC) continue
                    val target = musicRenames.getValue(call.nameAsString)
                    actions += call to { call.setName(target) }
                }
                "getLocation" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (isSubtype(decl, SOUND_INSTANCE)) {
                        actions += call to { call.setName("getIdentifier") }
                    }
                }
                "getMinBuildHeight" -> {
                    if (call.arguments.isNotEmpty()) continue
                    if (resolveMethodDeclaringFqn(call) == PLACEMENT_CONTEXT) {
                        actions += call to { call.setName("getMinY") }
                    }
                }
                "setDirtAt" -> {
                    if (call.arguments.size != 5) continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (isSubtype(decl, TRUNK_PLACER)) {
                        actions += call to { call.setName("placeBelowTrunkBlock") }
                    }
                }
                "isDirt" -> {
                    if (call.arguments.size != 1) continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (decl.qualifiedName == FEATURE) {
                        actions += call to {
                            val arg0 = call.getArgument(0).clone()
                            call.replace(StaticJavaParser.parseExpression("(($arg0).is(net.minecraft.tags.BlockTags.DIRT))"))
                        }
                    }
                }
                "isGrassOrDirt" -> {
                    if (call.arguments.size != 2) continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (decl.qualifiedName == FEATURE) {
                        actions += call to {
                            val arg0 = call.getArgument(0).clone()
                            val arg1 = call.getArgument(1).clone()
                            call.replace(
                                StaticJavaParser.parseExpression(
                                    "(($arg0).isStateAtPosition($arg1, modporterState -> modporterState.is(net.minecraft.tags.BlockTags.DIRT)))"
                                )
                            )
                        }
                    }
                }
                "getFlowerFeatures" -> {
                    if (call.arguments.isNotEmpty()) continue
                    if (resolveMethodDeclaringFqn(call) == BIOME_GENERATION_SETTINGS) {
                        actions += call to { call.setName("getBoneMealFeatures") }
                    }
                }
                "getProfiler" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (isSubtype(decl, LEVEL) || decl.qualifiedName == MINECRAFT_SERVER) {
                        actions += call to {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.util.profiling.Profiler.get()"))
                        }
                    }
                }
                "asLookup" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (isSubtype(decl, "net.minecraft.core.Registry")) {
                        actions += call to { call.replace(scope.clone()) }
                    }
                }
                "checkSlowFallDistance" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (isSubtype(decl, ENTITY)) {
                        val compat = markServer(project)
                        val recv = call.scope.orElseGet { ThisExpr() }.clone()
                        actions += call to {
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "checkSlowFallDistance", NodeList(recv)))
                        }
                    }
                }
                "dropLeash" -> {
                    if (call.arguments.size != 2) continue
                    val decl = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (!isSubtype(decl, LEASHABLE) && !isSubtype(decl, MOB)) continue
                    val dropItemArg = call.getArgument(1)
                    val targetName = if (dropItemArg is BooleanLiteralExpr && !dropItemArg.value) "removeLeash" else "dropLeash"
                    actions += call to {
                        call.arguments.clear()
                        call.setName(targetName)
                    }
                }
                "isCanceled" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (resolveExprTypeFqn(scope) != LIVING_SHIELD_BLOCK_EVENT) continue
                    actions += call to {
                        val sc = scope.clone()
                        call.replace(StaticJavaParser.parseExpression("(!$sc.getBlocked())"))
                    }
                }
                "setCanceled" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (resolveExprTypeFqn(scope) != LIVING_SHIELD_BLOCK_EVENT) continue
                    actions += call to {
                        val sc = scope.clone()
                        val arg0 = call.getArgument(0).clone()
                        call.replace(StaticJavaParser.parseExpression("$sc.setBlocked(!($arg0))"))
                    }
                }
            }
        }
        planBatchA27ExtendedServerContracts(project, unit, types, skipped, actions)
    }

    private fun planBatchA27ExtendedServerContracts(
        project: Path,
        unit: CompilationUnit,
        types: TypeSolver,
        skipped: MutableSet<Node>,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        fun resolveMethodDeclaringFqn(call: MethodCallExpr): String? =
            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

        fun resolveExprTypeFqn(expr: Expression): String? = runCatching {
            val t = Neo2612Resolution.type(expr, types)
            if (t.isReferenceType) t.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun resolveTypeDecl(expr: Expression): ResolvedReferenceTypeDeclaration? = runCatching {
            val t = Neo2612Resolution.type(expr, types)
            if (t.isReferenceType) t.asReferenceType().typeDeclaration.orElse(null) else null
        }.getOrNull()

        // 1. Wildcard net.minecraft.world.entity.animal.* explicit imports for moved entity classes
        if (unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.entity.animal" }) {
            val movedAnimalFqns = mapOf(
                "Cow" to "net.minecraft.world.entity.animal.cow.Cow",
                "Sheep" to "net.minecraft.world.entity.animal.sheep.Sheep",
                "Pig" to "net.minecraft.world.entity.animal.pig.Pig",
                "Chicken" to "net.minecraft.world.entity.animal.chicken.Chicken",
                "Wolf" to "net.minecraft.world.entity.animal.wolf.Wolf",
                "Cat" to "net.minecraft.world.entity.animal.feline.Cat",
                "Rabbit" to "net.minecraft.world.entity.animal.rabbit.Rabbit"
            )
            val explicitSimpleNames = unit.imports.filter { !it.isStatic && !it.isAsterisk }
                .map { it.name.identifier }.toSet()
            val localTypeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
            val referenced = (unit.findAll(ClassOrInterfaceType::class.java).filter { it.scope.isEmpty }.map { it.nameAsString } +
                unit.findAll(TypeExpr::class.java).mapNotNull { (it.type as? ClassOrInterfaceType)?.takeIf { t -> t.scope.isEmpty }?.nameAsString } +
                unit.findAll(NameExpr::class.java).map { it.nameAsString }).toSet()
            for ((simple, fqn) in movedAnimalFqns) {
                if (simple in referenced && simple !in explicitSimpleNames && simple !in localTypeNames) {
                    actions += unit to { unit.addImport(fqn) }
                }
            }
        }

        // 1b. @Mixin(PlayerModel.class) target rename (non-mixin PlayerModel uses LegacyPlayerModel)
        val hasPlayerModelMixin = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { decl ->
            decl.annotations.any { ann ->
                ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                    ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                        ce.type.asString() in setOf("PlayerModel", "net.minecraft.client.model.PlayerModel") ||
                            runCatching { ce.type.resolve().asReferenceType().qualifiedName == "net.minecraft.client.model.PlayerModel" }.getOrDefault(false)
                    }
            }
        }
        if (hasPlayerModelMixin) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.client.model.PlayerModel") {
                    actions += imp to { imp.setName("net.minecraft.client.model.player.PlayerModel") }
                }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "PlayerModel" && t.scope.orElse(null)?.toString() == "net.minecraft.client.model") {
                    actions += t to {
                        t.setScope(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.model.player"))
                    }
                }
            }
        }

        // 2. MilkBucketItem -> LegacyMilkBucketItem & EffectCures cleanup
        val milkImport = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == MILK_BUCKET_ITEM }
        val usesMilkBucket = milkImport != null ||
            unit.findAll(ClassOrInterfaceType::class.java).any {
                it.nameAsString == "MilkBucketItem" && (it.scope.isEmpty || it.scope.get().toString() == "net.minecraft.world.item")
            }
        if (usesMilkBucket) {
            val helperFqn = markMilkBucket(project)
            if (milkImport != null) {
                actions += milkImport to { milkImport.setName(helperFqn) }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "MilkBucketItem") {
                    if (t.scope.isPresent && t.scope.get().toString() == "net.minecraft.world.item") {
                        actions += t to { t.replace(StaticJavaParser.parseClassOrInterfaceType(helperFqn)) }
                    } else if (t.scope.isEmpty) {
                        if (milkImport != null) {
                            actions += t to { t.setName("LegacyMilkBucketItem") }
                        } else {
                            actions += t to { t.replace(StaticJavaParser.parseClassOrInterfaceType(helperFqn)) }
                        }
                    }
                }
            }
        }
        val effectCuresImport = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == EFFECT_CURES }
        if (effectCuresImport != null) {
            actions += effectCuresImport to { effectCuresImport.remove() }
        }

        // 3. Class/interface contracts: MilkBucketItem Properties, MobBucketItem, NeutralMob, Shearable, LivingEntity, BlockBehaviour, Item, EntityTeleportEvent, AbstractFurnaceBlockEntityAccessor
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!decl.isInterface) {
                val resolved = runCatching { decl.resolve() }.getOrNull()
                val isMilkBucketSub = decl.extendedTypes.any {
                    it.nameAsString == "MilkBucketItem" || it.toString().endsWith(".LegacyMilkBucketItem")
                } || (resolved != null && isSubtype(resolved, MILK_BUCKET_ITEM))
                if (isMilkBucketSub) {
                    for (t in decl.findAll(ClassOrInterfaceType::class.java)) {
                        if (t.scope.isEmpty && t.nameAsString == "Properties") {
                            actions += t to { t.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.item.Item.Properties")) }
                        }
                    }
                }

                val isMobBucketSub = (resolved != null && isSubtype(resolved, MOB_BUCKET_ITEM)) ||
                    decl.extendedTypes.any { it.nameAsString == "MobBucketItem" }
                if (isMobBucketSub) {
                    for (ctor in decl.constructors) {
                        val inv = ctor.body.findAll(ExplicitConstructorInvocationStmt::class.java)
                            .firstOrNull { !it.isThis && it.arguments.size == 4 } ?: continue
                        val a0 = inv.getArgument(0)
                        if (a0 !is CastExpr || !a0.type.toString().contains("Mob")) {
                            actions += inv to {
                                val orig = a0.clone()
                                inv.setArgument(0, StaticJavaParser.parseExpression("(net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.Mob>) ($orig)"))
                                if (listOf(ctor, decl).none { owner ->
                                        owner.annotations.any { it.nameAsString.endsWith("SuppressWarnings") && it.toString().contains("unchecked") }
                                    }) {
                                    ctor.addSingleMemberAnnotation("SuppressWarnings", StringLiteralExpr("unchecked"))
                                }
                            }
                        }
                    }
                }

                val isNeutralMob = (resolved != null && isSubtype(resolved, NEUTRAL_MOB)) ||
                    decl.implementedTypes.any { it.nameAsString == "NeutralMob" }
                if (isNeutralMob) {
                    val getRem = decl.methods.firstOrNull { it.nameAsString == "getRemainingPersistentAngerTime" && it.parameters.isEmpty() }
                    val setRem = decl.methods.firstOrNull { it.nameAsString == "setRemainingPersistentAngerTime" && it.parameters.size == 1 }
                    if (getRem != null || setRem != null) {
                        getRem?.let { m -> actions += m to { m.annotations.removeIf { it.nameAsString.endsWith("Override") } } }
                        setRem?.let { m -> actions += m to { m.annotations.removeIf { it.nameAsString.endsWith("Override") } } }
                        if (decl.methods.none { it.nameAsString == "getPersistentAngerEndTime" && it.parameters.isEmpty() }) {
                            actions += decl to {
                                decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "@Override public long getPersistentAngerEndTime() { int modporterRem = this.getRemainingPersistentAngerTime(); return modporterRem <= 0 ? -1L : this.level().getGameTime() + modporterRem; }"
                                ))
                            }
                        }
                        if (decl.methods.none { it.nameAsString == "setPersistentAngerEndTime" && it.parameters.size == 1 }) {
                            actions += decl to {
                                decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "@Override public void setPersistentAngerEndTime(long modporterEndTime) { this.setRemainingPersistentAngerTime(modporterEndTime <= 0L ? 0 : (int) Math.max(0L, modporterEndTime - this.level().getGameTime())); }"
                                ))
                            }
                        }
                    }
                    val getTargetUuid = decl.methods.firstOrNull {
                        it.nameAsString == "getPersistentAngerTarget" && it.parameters.isEmpty() &&
                            it.type.asString().substringAfterLast('.') == "UUID"
                    }
                    val setTargetUuid = decl.methods.firstOrNull {
                        it.nameAsString == "setPersistentAngerTarget" && it.parameters.size == 1 &&
                            it.getParameter(0).type.asString().substringAfterLast('.') == "UUID"
                    }
                    if (getTargetUuid != null || setTargetUuid != null) {
                        getTargetUuid?.let { m ->
                            actions += m to {
                                m.annotations.removeIf { it.nameAsString.endsWith("Override") }
                                m.setName("getPersistentAngerTargetUuid")
                            }
                        }
                        setTargetUuid?.let { m ->
                            actions += m to {
                                m.annotations.removeIf { it.nameAsString.endsWith("Override") }
                                m.setName("setPersistentAngerTargetUuid")
                            }
                        }
                        for (c in decl.findAll(MethodCallExpr::class.java)) {
                            val sc = c.scope.orElse(null)
                            if (sc != null && sc !is ThisExpr) continue
                            if (c.nameAsString == "getPersistentAngerTarget" && c.arguments.isEmpty()) {
                                skipped += c
                                actions += c to { c.setName("getPersistentAngerTargetUuid") }
                            } else if (c.nameAsString == "setPersistentAngerTarget" && c.arguments.size == 1) {
                                val argFqn = resolveExprTypeFqn(c.getArgument(0))
                                if (argFqn == null || argFqn == "java.util.UUID") {
                                    skipped += c
                                    actions += c to { c.setName("setPersistentAngerTargetUuid") }
                                }
                            }
                        }
                        val hasRefGet = decl.methods.any {
                            it.nameAsString == "getPersistentAngerTarget" && it.parameters.isEmpty() &&
                                it.type.asString().contains("EntityReference")
                        }
                        val hasRefSet = decl.methods.any {
                            it.nameAsString == "setPersistentAngerTarget" && it.parameters.size == 1 &&
                                it.getParameter(0).type.asString().contains("EntityReference")
                        }
                        if (!hasRefGet) {
                            actions += decl to {
                                decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "@Override public net.minecraft.world.entity.@org.jspecify.annotations.Nullable EntityReference<net.minecraft.world.entity.LivingEntity> getPersistentAngerTarget() { java.util.UUID modporterUuid = this.getPersistentAngerTargetUuid(); return modporterUuid == null ? null : net.minecraft.world.entity.EntityReference.of(modporterUuid); }"
                                ))
                            }
                        }
                        if (!hasRefSet) {
                            actions += decl to {
                                decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                    "@Override public void setPersistentAngerTarget(net.minecraft.world.entity.@org.jspecify.annotations.Nullable EntityReference<net.minecraft.world.entity.LivingEntity> modporterTarget) { this.setPersistentAngerTargetUuid(modporterTarget == null ? null : modporterTarget.getUUID()); }"
                                ))
                            }
                        }
                    }
                }

                val isShearable = (resolved != null && isSubtype(resolved, SHEARABLE)) ||
                    decl.implementedTypes.any { it.nameAsString == "Shearable" }
                if (isShearable) {
                    val shear1 = decl.methods.firstOrNull { it.nameAsString == "shear" && it.parameters.size == 1 && !it.isAbstract }
                    val shear3 = decl.methods.firstOrNull { it.nameAsString == "shear" && it.parameters.size == 3 }
                    if (shear1 != null && shear3 == null) {
                        actions += shear1 to { shear1.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                        actions += decl to {
                            decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                "@Override public void shear(net.minecraft.server.level.ServerLevel modporterLevel, net.minecraft.sounds.SoundSource modporterSource, net.minecraft.world.item.ItemStack modporterShears) { this.shear(modporterSource); }"
                            ))
                        }
                    }
                }

                val isLiving = resolved != null && isSubtype(resolved, LIVING_ENTITY)
                if (isLiving) {
                    for (method in decl.methods) {
                        if (method.nameAsString == "calculateFallDamage" && method.parameters.size == 2 &&
                            method.getParameter(0).type.asString() == "float" && method.getParameter(1).type.asString() == "float"
                        ) {
                            val p0 = method.getParameter(0)
                            val oldP0Name = p0.nameAsString
                            val newP0Name = uniqueName(usedNames(method), "modporterFallDistance")
                            actions += method to {
                                p0.setType(com.github.javaparser.ast.type.PrimitiveType.doubleType())
                                p0.setName(newP0Name)
                                method.body.ifPresent { body ->
                                    for (c in body.findAll(MethodCallExpr::class.java)) {
                                        if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "calculateFallDamage" && c.arguments.size == 2) {
                                            val arg0 = c.getArgument(0)
                                            if (arg0 is NameExpr && arg0.nameAsString == oldP0Name) {
                                                c.setArgument(0, NameExpr(newP0Name))
                                            } else {
                                                c.setArgument(0, StaticJavaParser.parseExpression("((double) (${arg0.clone()}))"))
                                            }
                                        }
                                    }
                                    body.statements.addFirst(StaticJavaParser.parseStatement("float $oldP0Name = (float) $newP0Name;"))
                                }
                            }
                        }
                    }
                    val declaresDeathScore = decl.fields.any { f -> f.variables.any { it.nameAsString == "deathScore" } }
                    if (!declaresDeathScore) {
                        for (fa in decl.findAll(FieldAccessExpr::class.java)) {
                            if (fa.nameAsString != "deathScore" || fa.scope !is ThisExpr) continue
                            val parent = fa.parentNode.orElse(null)
                            if (parent is AssignExpr && parent.target === fa) continue
                            actions += fa to { fa.replace(StaticJavaParser.parseExpression("0")) }
                        }
                    }
                }

                val isEntity = resolved != null && isSubtype(resolved, ENTITY)
                if (isEntity || isLiving) {
                    for (assign in decl.findAll(AssignExpr::class.java)) {
                        if (assign.operator != AssignExpr.Operator.ASSIGN) continue
                        val target = assign.target
                        val recv: Expression? = when {
                            target is FieldAccessExpr && target.nameAsString == "lerpSteps" -> {
                                val scFqn = resolveExprTypeFqn(target.scope)
                                if (target.scope is ThisExpr || scFqn == null ||
                                    runCatching { isSubtype(types.solveType(scFqn), ENTITY) }.getOrDefault(false)) {
                                    target.scope
                                } else null
                            }
                            target is NameExpr && target.nameAsString == "lerpSteps" -> ThisExpr()
                            else -> null
                        }
                        if (recv != null) {
                            actions += assign to {
                                assign.replace(MethodCallExpr(MethodCallExpr(recv.clone(), "getInterpolation"), "cancel"))
                            }
                        }
                    }
                }

                val isBlock = (resolved != null && (isSubtype(resolved, BLOCK_BEHAVIOUR) || isSubtype(resolved, BLOCK)))
                if (isBlock) {
                    for (method in decl.methods) {
                        if (method.nameAsString == "onTreeGrow" && method.parameters.size == 6 &&
                            method.getParameter(1).type.asString().substringAfterLast('.') == "LevelReader"
                        ) {
                            actions += method.getParameter(1) to {
                                method.getParameter(1).setType(StaticJavaParser.parseType("net.minecraft.world.level.WorldGenLevel"))
                            }
                        } else if (method.nameAsString == "onBlockExploded" && method.parameters.size == 4 &&
                            method.getParameter(1).type.asString().substringAfterLast('.') == "Level"
                        ) {
                            actions += method.getParameter(1) to {
                                method.getParameter(1).setType(StaticJavaParser.parseType(SERVER_LEVEL))
                            }
                        }
                    }
                }

                val isItem = resolved != null && isSubtype(resolved, ITEM)
                if (isItem) {
                    val swing2 = decl.methods.firstOrNull {
                        it.nameAsString == "onEntitySwing" && it.parameters.size == 2 && !it.isAbstract
                    }
                    val swing3 = decl.methods.firstOrNull { it.nameAsString == "onEntitySwing" && it.parameters.size == 3 }
                    if (swing2 != null && swing3 == null) {
                        val handName = uniqueName(usedNames(swing2), "modporterHand")
                        actions += swing2 to {
                            swing2.addParameter(Parameter(StaticJavaParser.parseType("net.minecraft.world.InteractionHand"), handName))
                            swing2.body.ifPresent { body ->
                                for (c in body.findAll(MethodCallExpr::class.java)) {
                                    if (c.scope.orElse(null) is SuperExpr && c.nameAsString == "onEntitySwing" && c.arguments.size == 2) {
                                        skipped += c
                                        c.addArgument(NameExpr(handName))
                                    }
                                }
                            }
                        }
                        actions += decl to {
                            decl.addMember(StaticJavaParser.parseBodyDeclaration(
                                "public boolean onEntitySwing(net.minecraft.world.item.ItemStack modporterStack, net.minecraft.world.entity.LivingEntity modporterEntity) { return this.onEntitySwing(modporterStack, modporterEntity, net.minecraft.world.InteractionHand.MAIN_HAND); }"
                            ))
                        }
                    }
                }

                val isTeleportEvent = (resolved != null && isSubtype(resolved, ENTITY_TELEPORT_EVENT)) ||
                    decl.extendedTypes.any { it.nameAsString == "EntityTeleportEvent" }
                if (isTeleportEvent) {
                    for (ctor in decl.constructors) {
                        val inv = ctor.body.findAll(ExplicitConstructorInvocationStmt::class.java)
                            .firstOrNull { !it.isThis && it.arguments.size == 4 } ?: continue
                        actions += inv to {
                            val ent = inv.getArgument(0).clone()
                            inv.arguments.add(
                                1,
                                StaticJavaParser.parseExpression(
                                    "(($ent).level() instanceof $SERVER_LEVEL ? ($SERVER_LEVEL) ($ent).level() : null)"
                                )
                            )
                        }
                    }
                }
                val mixinAnn = decl.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" }
                if (mixinAnn != null) {
                    for (m in decl.methods) {
                        for (ann in m.annotations) {
                            for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                if ("Lnet/minecraft/world/entity/MobSpawnType;" in lit.asString()) {
                                    actions += lit to {
                                        lit.setValue(lit.asString().replace("Lnet/minecraft/world/entity/MobSpawnType;", "Lnet/minecraft/world/entity/EntitySpawnReason;"))
                                    }
                                }
                            }
                        }
                    }
                    val targetFqns = mixinAnn.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).mapNotNull { ce ->
                        (ce.type as? ClassOrInterfaceType)?.let {
                            runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull()
                        } ?: ce.type.asString()
                    }
                    if (targetFqns.any { it in setOf("net.minecraft.world.entity.projectile.AbstractArrow", "net.minecraft.world.entity.projectile.arrow.AbstractArrow", "AbstractArrow") }) {
                        val inGroundField = decl.fields.firstOrNull { f ->
                            f.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" } &&
                                f.variables.size == 1 && f.getVariable(0).nameAsString == "inGround"
                        }
                        if (inGroundField != null) {
                            actions += inGroundField to {
                                if (!decl.isAbstract) decl.addModifier(Modifier.Keyword.ABSTRACT)
                                inGroundField.replace(StaticJavaParser.parseBodyDeclaration(
                                    "@org.spongepowered.asm.mixin.Shadow protected abstract boolean isInGround();"
                                ))
                            }
                            for (m in decl.methods) {
                                val paramAndLocalNames = (m.parameters.map { it.nameAsString } +
                                    m.findAll(VariableDeclarator::class.java).map { it.nameAsString }).toSet()
                                if ("inGround" in paramAndLocalNames) continue
                                for (fa in m.findAll(FieldAccessExpr::class.java)) {
                                    if (fa.nameAsString == "inGround" && fa.scope is ThisExpr) {
                                        actions += fa to { fa.replace(MethodCallExpr(ThisExpr(), "isInGround")) }
                                    }
                                }
                                for (ne in m.findAll(NameExpr::class.java)) {
                                    if (ne.nameAsString != "inGround") continue
                                    val parent = ne.parentNode.orElse(null)
                                    if (parent is FieldAccessExpr && parent.scope !is ThisExpr) continue
                                    if (parent is FieldAccessExpr && parent.name === ne.name) continue
                                    actions += ne to { ne.replace(MethodCallExpr(ThisExpr(), "isInGround")) }
                                }
                            }
                        }
                    }
                    if (targetFqns.any { it in setOf("net.minecraft.world.entity.decoration.ArmorStand", "ArmorStand") }) {
                        for (m in decl.methods) {
                            val inject = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                            val hasCanTakeItem = inject.findAll(StringLiteralExpr::class.java).any { it.asString().startsWith("canTakeItem") }
                            if (hasCanTakeItem) {
                                actions += m to { if (m.parentNode.isPresent) m.remove() }
                            }
                        }
                    }
                    if (targetFqns.any { it in setOf(MOB, "Mob") }) {
                        for (m in decl.methods) {
                            val inject = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                            val lits = inject.findAll(StringLiteralExpr::class.java)
                            if (lits.any { it.asString().startsWith("canTakeItem") }) {
                                actions += m to { if (m.parentNode.isPresent) m.remove() }
                            } else {
                                val eqLit = lits.firstOrNull {
                                    it.asString() == "equipItemIfPossible(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;"
                                }
                                if (eqLit != null && m.parameters.size == 2) {
                                    actions += m to {
                                        eqLit.setValue("equipItemIfPossible(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;")
                                        m.parameters.add(
                                            0,
                                            Parameter(StaticJavaParser.parseType("net.minecraft.server.level.ServerLevel"), "modporterServerLevel")
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (targetFqns.any { it in setOf("net.minecraft.world.level.levelgen.feature.Feature", "Feature") }) {
                        for (m in decl.methods) {
                            val inject = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                            if (inject.findAll(StringLiteralExpr::class.java).any { it.asString().startsWith("isGrassOrDirt") }) {
                                actions += m to { if (m.parentNode.isPresent) m.remove() }
                            }
                        }
                    }
                    if (targetFqns.any { it in setOf("net.minecraft.world.level.storage.LevelStorageSource", "LevelStorageSource") }) {
                        for (m in decl.methods) {
                            for (ann in m.annotations) {
                                for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                    val oldSig = "lambda\$loadLevelSummaries\$3(Lnet/minecraft/world/level/storage/LevelStorageSource\$LevelDirectory;)Lnet/minecraft/world/level/storage/LevelSummary;"
                                    val newSig = "lambda\$loadLevelSummaries\$0(Lnet/minecraft/world/level/storage/LevelStorageSource\$LevelDirectory;)Lnet/minecraft/world/level/storage/LevelSummary;"
                                    if (lit.asString() == oldSig) {
                                        actions += lit to { lit.setValue(newSig) }
                                    }
                                }
                            }
                        }
                    }
                    val modelBuilderDatagenFqn = "${pkgPrefix(project)}.datagen.ModelBuilder"
                    if (targetFqns.any {
                            it in setOf(
                                "net.neoforged.neoforge.client.model.generators.ModelBuilder",
                                modelBuilderDatagenFqn,
                                "ModelBuilder"
                            )
                        }
                    ) {
                        val modelBuilderInternal = modelBuilderDatagenFqn.replace('.', '/')
                        for (m in decl.methods) {
                            for (ann in m.annotations) {
                                for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                    if (lit.asString() == "texture(Ljava/lang/String;Lnet/minecraft/resources/ResourceLocation;)Lnet/neoforged/neoforge/client/model/generators/ModelBuilder;") {
                                        actions += lit to {
                                            lit.setValue("texture(Ljava/lang/String;Lnet/minecraft/resources/Identifier;)L$modelBuilderInternal;")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val mixinAnn = decl.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" }
                if (mixinAnn != null) {
                    for (m in decl.methods) {
                        for (ann in m.annotations) {
                            for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                if ("Lnet/minecraft/world/entity/MobSpawnType;" in lit.asString()) {
                                    actions += lit to {
                                        lit.setValue(lit.asString().replace("Lnet/minecraft/world/entity/MobSpawnType;", "Lnet/minecraft/world/entity/EntitySpawnReason;"))
                                    }
                                }
                            }
                        }
                    }
                }
                val isFurnaceAccessor = decl.annotations.any { ann ->
                    ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                        ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                            ce.type.asString().substringAfterLast('.') == "AbstractFurnaceBlockEntity" ||
                                runCatching { ce.type.resolve().asReferenceType().qualifiedName == ABSTRACT_FURNACE_BLOCK_ENTITY }.getOrDefault(false)
                        }
                }
                if (isFurnaceAccessor) {
                    val accessorRenames = mapOf(
                        "litTime" to "litTimeRemaining",
                        "litDuration" to "litTotalTime",
                        "cookingProgress" to "cookingTimer"
                    )
                    var removedAnyInvoker = false
                    var keptAnyInvoker = false
                    for (method in decl.methods) {
                        for (ann in method.annotations) {
                            if (ann.nameAsString.substringAfterLast('.') == "Accessor") {
                                when (ann) {
                                    is com.github.javaparser.ast.expr.SingleMemberAnnotationExpr -> {
                                        val lit = ann.memberValue as? StringLiteralExpr
                                        if (lit != null) {
                                            accessorRenames[lit.asString()]?.let { nextName ->
                                                actions += ann to { ann.memberValue = StringLiteralExpr(nextName) }
                                            }
                                        }
                                    }
                                    is com.github.javaparser.ast.expr.NormalAnnotationExpr -> {
                                        for (pair in ann.pairs) {
                                            if (pair.nameAsString == "value") {
                                                val lit = pair.value as? StringLiteralExpr
                                                if (lit != null) {
                                                    accessorRenames[lit.asString()]?.let { nextName ->
                                                        actions += pair to { pair.value = StringLiteralExpr(nextName) }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    for (method in decl.methods) {
                        method.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" } ?: continue
                        val handled = when {
                            method.nameAsString == "callIsLit" && !method.isStatic && method.parameters.isEmpty() -> {
                                registerFurnaceMixin(project)
                                actions += method to { if (method.parentNode.isPresent) method.remove() }
                                true
                            }
                            method.nameAsString == "callCanBurn" && method.isStatic && method.parameters.size == 5 -> {
                                markServer(project)
                                actions += method to { if (method.parentNode.isPresent) method.remove() }
                                true
                            }
                            method.nameAsString == "callGetTotalCookTime" && method.isStatic && method.parameters.size == 2 -> {
                                markServer(project)
                                actions += method to { if (method.parentNode.isPresent) method.remove() }
                                true
                            }
                            method.nameAsString == "callGetBurnDuration" && !method.isStatic && method.parameters.size == 1 -> {
                                markServer(project)
                                actions += method to { if (method.parentNode.isPresent) method.remove() }
                                true
                            }
                            else -> false
                        }
                        if (handled) removedAnyInvoker = true else keptAnyInvoker = true
                    }
                    if (removedAnyInvoker && !keptAnyInvoker) {
                        unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin.gen.Invoker" }
                            ?.let { imp -> actions += imp to { imp.remove() } }
                    }
                }
                val isPlayerAccessor = decl.annotations.any { ann ->
                    ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                        ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                            ce.type.asString().substringAfterLast('.') == "Player" ||
                                runCatching { ce.type.resolve().asReferenceType().qualifiedName == PLAYER }.getOrDefault(false)
                        }
                }
                if (isPlayerAccessor) {
                    var removedPlayerInvoker = false
                    var keptPlayerInvoker = false
                    for (method in decl.methods) {
                        method.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" } ?: continue
                        if (method.nameAsString == "callHurtCurrentlyUsedShield" && !method.isStatic && method.parameters.size == 1) {
                            markServer(project)
                            actions += method to { if (method.parentNode.isPresent) method.remove() }
                            removedPlayerInvoker = true
                        } else {
                            keptPlayerInvoker = true
                        }
                    }
                    if (removedPlayerInvoker && !keptPlayerInvoker) {
                        unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin.gen.Invoker" }
                            ?.let { imp -> actions += imp to { imp.remove() } }
                    }
                }
                val isSpreadingSnowyAccessor = decl.annotations.any { ann ->
                    ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                        ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                            val raw = ce.type.asString().substringAfterLast('.')
                            val qn = runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                            raw in setOf("SpreadingSnowyDirtBlock", "SpreadingSnowyBlock") ||
                                qn in setOf(
                                    "net.minecraft.world.level.block.SpreadingSnowyDirtBlock",
                                    "net.minecraft.world.level.block.SpreadingSnowyBlock"
                                )
                        }
                }
                if (isSpreadingSnowyAccessor) {
                    for (method in decl.methods) {
                        val invAnn = method.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" } ?: continue
                        if (method.nameAsString == "callCanBeGrass" && method.parameters.size == 3) {
                            actions += invAnn to {
                                invAnn.replace(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.gen.Invoker(\"canStayAlive\")"))
                            }
                        }
                    }
                }
            }
        }

        // 4. FieldAccessExpr rewrites
        var removeSinglePieceOfGrassUnused = false
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa in skipped) continue
            when (fa.nameAsString) {
                "BOAT", "CHEST_BOAT" -> {
                    val scopeName = fa.scope.toString()
                    val ownerFqn = runCatching {
                        val r = fa.resolve()
                        if (r.isField) r.asField().declaringType().qualifiedName else null
                    }.getOrNull() ?: if (scopeName == "EntityType" || scopeName == ENTITY_TYPE) ENTITY_TYPE else null
                    if (ownerFqn == ENTITY_TYPE) {
                        val replacementName = if (fa.nameAsString == "BOAT") "OAK_BOAT" else "OAK_CHEST_BOAT"
                        actions += fa to { fa.setName(replacementName) }
                    }
                }
                "TICKS_PER_DAY" -> {
                    val scopeName = fa.scope.toString()
                    val ownerFqn = runCatching {
                        val r = fa.resolve()
                        if (r.isField) r.asField().declaringType().qualifiedName else null
                    }.getOrNull() ?: if (scopeName == "Level" || scopeName == LEVEL) LEVEL else null
                    if (ownerFqn == LEVEL) {
                        actions += fa to { fa.replace(StaticJavaParser.parseExpression("24000")) }
                    }
                }
                "PLAYS_UNDERWATER_MUSIC" -> {
                    val scopeName = fa.scope.toString()
                    val ownerFqn = runCatching {
                        val r = fa.resolve()
                        if (r.isField) r.asField().declaringType().qualifiedName else null
                    }.getOrNull() ?: if (scopeName == "BiomeTags" || scopeName == BIOME_TAGS) BIOME_TAGS else null
                    if (ownerFqn == BIOME_TAGS) {
                        actions += fa to {
                            fa.replace(StaticJavaParser.parseExpression(
                                "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BIOME, net.minecraft.resources.Identifier.withDefaultNamespace(\"plays_underwater_music\"))"
                            ))
                        }
                    }
                }
                "SNOW_LAYER_CANNOT_SURVIVE_ON" -> {
                    val scopeName = fa.scope.toString()
                    val ownerFqn = runCatching {
                        val r = fa.resolve()
                        if (r.isField) r.asField().declaringType().qualifiedName else null
                    }.getOrNull() ?: if (scopeName == "BlockTags" || scopeName == BLOCK_TAGS) BLOCK_TAGS else null
                    if (ownerFqn == BLOCK_TAGS) {
                        actions += fa to { fa.setName("CANNOT_SUPPORT_SNOW_LAYER") }
                    }
                }
                "TALL_FLOWERS" -> {
                    val scopeName = fa.scope.toString()
                    val ownerFqn = runCatching {
                        val r = fa.resolve()
                        if (r.isField) r.asField().declaringType().qualifiedName else null
                    }.getOrNull() ?: when (scopeName) {
                        "BlockTags", BLOCK_TAGS -> BLOCK_TAGS
                        "ItemTags", ITEM_TAGS -> ITEM_TAGS
                        else -> null
                    }
                    if (ownerFqn == BLOCK_TAGS || ownerFqn == ITEM_TAGS) {
                        actions += fa to { fa.setName("FLOWERS") }
                    }
                }
                "SWORD_ENCHANTABLE" -> {
                    val scopeName = fa.scope.toString()
                    val ownerFqn = runCatching {
                        val r = fa.resolve()
                        if (r.isField) r.asField().declaringType().qualifiedName else null
                    }.getOrNull() ?: if (scopeName == "ItemTags" || scopeName == ITEM_TAGS) ITEM_TAGS else null
                    if (ownerFqn == ITEM_TAGS) {
                        actions += fa to { fa.setName("MELEE_WEAPON_ENCHANTABLE") }
                    }
                }
                "SINGLE_PIECE_OF_GRASS" -> {
                    val scopeName = fa.scope.toString()
                    val ownerFqn = runCatching {
                        val r = fa.resolve()
                        if (r.isField) r.asField().declaringType().qualifiedName else null
                    }.getOrNull() ?: if (scopeName == "VegetationFeatures" || scopeName == VEGETATION_FEATURES) VEGETATION_FEATURES else null
                    if (ownerFqn == VEGETATION_FEATURES) {
                        removeSinglePieceOfGrassUnused = true
                        actions += fa to { fa.setName("GRASS") }
                    }
                }
                "NOT_POSSIBLE_NOW" -> {
                    val scopeName = fa.scope.toString()
                    if (scopeName.endsWith("BedSleepingProblem")) {
                        actions += fa to {
                            fa.replace(StaticJavaParser.parseExpression(
                                "new net.minecraft.world.entity.player.Player.BedSleepingProblem(net.minecraft.network.chat.Component.translatable(\"block.minecraft.bed.no_sleep\"))"
                            ))
                        }
                    }
                }
            }
        }
        if (removeSinglePieceOfGrassUnused) {
            // no import change needed, field renamed in place
        }

        // 5. ObjectCreationExpr: MobCanWearArmorEntitySelector
        var removedMobCanWearImport = false
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (oce in skipped || oce.anonymousClassBody.isPresent || oce.arguments.size != 1) continue
            val tName = oce.type.nameAsString
            if (tName == "MobCanWearArmorEntitySelector" ||
                runCatching { oce.type.resolve().asReferenceType().qualifiedName == MOB_CAN_WEAR_SELECTOR }.getOrDefault(false)
            ) {
                val compat = markServer(project)
                removedMobCanWearImport = true
                actions += oce to {
                    oce.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "mobCanWearArmor", NodeList(oce.getArgument(0).clone())))
                }
            }
        }
        if (removedMobCanWearImport) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == MOB_CAN_WEAR_SELECTOR) {
                    actions += imp to { imp.remove() }
                }
            }
        }

        // 6. MethodReferenceExpr rewrites: DyeItem::getDyeColor, FriendlyByteBuf::read/writeResourceLocation
        for (mref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (mref in skipped) continue
            when (mref.identifier) {
                "getDyeColor" -> {
                    val scopeStr = mref.scope.toString()
                    val isDye = scopeStr == "DyeItem" || scopeStr == DYE_ITEM ||
                        runCatching { mref.resolve().declaringType().qualifiedName == DYE_ITEM }.getOrDefault(false)
                    if (isDye) {
                        val compat = markServer(project)
                        actions += mref to {
                            mref.setScope(StaticJavaParser.parseExpression(compat))
                        }
                    }
                }
                "readResourceLocation", "writeResourceLocation" -> {
                    val scopeStr = mref.scope.toString()
                    val scopeFqn = (mref.scope as? TypeExpr)?.type?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
                        ?: runCatching { Neo2612Resolution.type(mref.scope, types).asReferenceType().qualifiedName }.getOrNull()
                    if (scopeFqn in setOf("net.minecraft.network.FriendlyByteBuf", "net.minecraft.network.RegistryFriendlyByteBuf") ||
                        scopeStr in setOf("FriendlyByteBuf", "RegistryFriendlyByteBuf")
                    ) {
                        val nextName = if (mref.identifier == "readResourceLocation") "readIdentifier" else "writeIdentifier"
                        actions += mref to { mref.setIdentifier(nextName) }
                    }
                }
            }
        }

        // 7. MethodCallExpr rewrites
        val getSummaryInnerSkipped = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        val handledEffectCures = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in skipped || call in getSummaryInnerSkipped) continue
            when (call.nameAsString) {
                "onEffectRemoved" -> {
                    if (call.arguments.size != 3) continue
                    val scopeStr = call.scope.orElse(null)?.toString()
                    val owner = resolveMethodDeclaringFqn(call)
                    if (owner == EVENT_HOOKS || scopeStr == "EventHooks" || scopeStr == EVENT_HOOKS) {
                        val cure = call.getArgument(2)
                        val cureStr = cure.toString()
                        require(cureStr == "EffectCures.MILK" || cureStr == "$EFFECT_CURES.MILK" ||
                            runCatching {
                                val fa = cure as? FieldAccessExpr ?: return@runCatching false
                                val f = fa.resolve()
                                f.isField && f.asField().declaringType().qualifiedName == EFFECT_CURES && f.name == "MILK"
                            }.getOrDefault(false)) {
                            "Unsupported EffectCures in EventHooks.onEffectRemoved: $call"
                        }
                        handledEffectCures += cure
                        actions += call to { call.arguments.removeAt(2) }
                    }
                }
                "contains" -> {
                    if (call.arguments.size != 1) continue
                    val curesCall = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (curesCall.nameAsString != "getCures" || curesCall.arguments.isNotEmpty()) continue
                    val cure = call.getArgument(0)
                    val cureStr = cure.toString()
                    val isMilk = cureStr == "EffectCures.MILK" || cureStr == "$EFFECT_CURES.MILK" ||
                        runCatching {
                            val fa = cure as? FieldAccessExpr ?: return@runCatching false
                            val f = fa.resolve()
                            f.isField && f.asField().declaringType().qualifiedName == EFFECT_CURES && f.name == "MILK"
                        }.getOrDefault(false)
                    if (isMilk) {
                        handledEffectCures += cure
                        actions += call to { call.replace(com.github.javaparser.ast.expr.BooleanLiteralExpr(true)) }
                    }
                }
                "codec" -> {
                    if (call.arguments.size != 2) continue
                    val scopeStr = call.scope.orElse(null)?.toString()
                    val owner = resolveMethodDeclaringFqn(call)
                    if (owner == CONDITIONAL_EFFECT || scopeStr == "ConditionalEffect" || scopeStr == CONDITIONAL_EFFECT) {
                        actions += call to { call.arguments.removeAt(1) }
                    }
                }
                "unlocked" -> {
                    if (call.arguments.size != 1) continue
                    val owner = resolveMethodDeclaringFqn(call)
                    if (owner == "net.minecraft.advancements.critereon.RecipeUnlockedTrigger" ||
                        call.scope.orElse(null)?.toString()?.endsWith("RecipeUnlockedTrigger") == true) {
                        val arg0 = call.getArgument(0)
                        val argType = resolveExprTypeFqn(arg0)
                        if (argType in setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")) {
                            actions += call to {
                                call.setArgument(0, StaticJavaParser.parseExpression(
                                    "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, $arg0)"
                                ))
                            }
                        }
                    }
                }
                "recipe", "addRecipe" -> {
                    if (call.arguments.size != 1) continue
                    val owner = resolveMethodDeclaringFqn(call)
                    if (owner == "net.minecraft.advancements.AdvancementRewards.Builder") {
                        val arg0 = call.getArgument(0)
                        val argType = resolveExprTypeFqn(arg0)
                        if (argType in setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")) {
                            actions += call to {
                                call.setArgument(0, StaticJavaParser.parseExpression(
                                    "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, $arg0)"
                                ))
                            }
                        }
                    }
                }
                "removeEffectsCuredBy" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: ThisExpr()
                    val argStr = call.getArgument(0).toString()
                    val owner = resolveMethodDeclaringFqn(call)
                    if (owner == LIVING_ENTITY || argStr.contains("EffectCures") || argStr.endsWith("MILK")) {
                        handledEffectCures += call.getArgument(0)
                        actions += call to {
                            val sc = scope.clone()
                            call.replace(StaticJavaParser.parseExpression(
                                "net.minecraft.world.item.consume_effects.ClearAllStatusEffectsConsumeEffect.INSTANCE.apply(($sc).level(), net.minecraft.world.item.ItemStack.EMPTY, $sc)"
                            ))
                        }
                    }
                }
                "onEntitySwing" -> {
                    if (call.arguments.size != 2 || call.scope.orElse(null) is SuperExpr) continue
                    val owner = resolveMethodDeclaringFqn(call)
                    val scopeDecl = call.scope.orElse(null)?.let { resolveTypeDecl(it) }
                    val matchesItem = owner in setOf(ITEM, I_ITEM_EXTENSION) ||
                        (owner != null && runCatching { isSubtype(types.solveType(owner), ITEM) }.getOrDefault(false)) ||
                        (scopeDecl != null && isSubtype(scopeDecl, ITEM))
                    if (matchesItem) {
                        actions += call to {
                            call.addArgument(StaticJavaParser.parseExpression("net.minecraft.world.InteractionHand.MAIN_HAND"))
                        }
                    }
                }
                "lootFrom" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeStr = scope.toString()
                    val scopeFqn = resolveExprTypeFqn(scope)
                    if (scopeFqn == "$BLOCK_BEHAVIOUR.Properties" || scopeStr.contains("BlockBehaviour.Properties")) {
                        val compat = markServer(project)
                        actions += call to {
                            val sc = scope.clone()
                            val a0 = call.getArgument(0).clone()
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "lootFrom", NodeList(sc, a0)))
                        }
                    }
                }
                "onFarmlandTrample" -> {
                    if (call.arguments.size != 5) continue
                    val scopeStr = call.scope.orElse(null)?.toString().orEmpty()
                    val owner = resolveMethodDeclaringFqn(call)
                    if ((owner == "net.neoforged.neoforge.common.CommonHooks" || scopeStr == "CommonHooks") &&
                        resolveExprTypeFqn(call.getArgument(0)) != SERVER_LEVEL
                    ) {
                        val compat = markServer(project)
                        actions += call to {
                            call.setScope(StaticJavaParser.parseExpression(compat))
                        }
                    }
                }
                "getNearestPlayer" -> {
                    val argCount = call.arguments.size
                    if (argCount !in setOf(2, 4, 5)) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val arg0Fqn = resolveExprTypeFqn(call.getArgument(0))
                    if (arg0Fqn != "net.minecraft.world.entity.ai.targeting.TargetingConditions") continue
                    val scopeDecl = resolveTypeDecl(scope)
                    val isServerSideGetter = scopeDecl != null &&
                        (isSubtype(scopeDecl, SERVER_LEVEL) || isSubtype(scopeDecl, "net.minecraft.server.level.ServerEntityGetter"))
                    if (!isServerSideGetter && (scopeDecl == null || isSubtype(scopeDecl, "net.minecraft.world.level.EntityGetter") || isSubtype(scopeDecl, LEVEL))) {
                        val compat = markServer(project)
                        actions += call to {
                            val args = NodeList<Expression>(scope.clone())
                            call.arguments.forEach { args.add(it.clone()) }
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "getNearestPlayer", args))
                        }
                    }
                }
                "getNearestEntity" -> {
                    if (call.arguments.size != 7) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val arg1Fqn = resolveExprTypeFqn(call.getArgument(1))
                    if (arg1Fqn != "net.minecraft.world.entity.ai.targeting.TargetingConditions") continue
                    val scopeDecl = resolveTypeDecl(scope)
                    val isServerSideGetter = scopeDecl != null &&
                        (isSubtype(scopeDecl, SERVER_LEVEL) || isSubtype(scopeDecl, "net.minecraft.server.level.ServerEntityGetter"))
                    if (!isServerSideGetter && (scopeDecl == null || isSubtype(scopeDecl, "net.minecraft.world.level.EntityGetter") || isSubtype(scopeDecl, LEVEL))) {
                        val compat = markServer(project)
                        actions += call to {
                            val args = NodeList<Expression>(scope.clone())
                            call.arguments.forEach { args.add(it.clone()) }
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "getNearestEntity", args))
                        }
                    }
                }
                "set", "component" -> {
                    if (call.arguments.size != 2) continue
                    val a0Str = call.getArgument(0).toString()
                    if (call.nameAsString == "set" && a0Str.substringAfterLast('.') == "UNBREAKABLE") {
                        val scope = call.scope.orElse(null) ?: continue
                        val value = call.getArgument(1) as? ObjectCreationExpr ?: continue
                        // ItemStack.set returns the old component. Only a discarded result
                        // can move to a void helper without projecting an old Unbreakable.
                        if (call.parentNode.orElse(null) !is ExpressionStmt || value.arguments.size != 1 ||
                            value.anonymousClassBody.isPresent || resolveExprTypeFqn(scope) != ITEM_STACK ||
                            resolveExprTypeFqn(value) != "net.minecraft.world.item.component.Unbreakable") continue
                        val field = runCatching {
                            when (val key = call.getArgument(0)) {
                                is FieldAccessExpr -> key.resolve()
                                is NameExpr -> key.resolve()
                                else -> null
                            }?.asField()?.declaringType()?.qualifiedName
                        }.getOrNull()
                        if (field != DATA_COMPONENTS) continue
                        val compat = markServer(project)
                        actions += call to {
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "setUnbreakable",
                                NodeList(scope.clone(), value.getArgument(0).clone())))
                            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "Unbreakable" }) {
                                unit.imports.removeIf { !it.isStatic && !it.isAsterisk &&
                                    it.nameAsString == "net.minecraft.world.item.component.Unbreakable" }
                            }
                        }
                        continue
                    }
                    if (a0Str != "DataComponents.HIDE_ADDITIONAL_TOOLTIP" && a0Str != "$DATA_COMPONENTS.HIDE_ADDITIONAL_TOOLTIP") continue
                    val scope = call.scope.orElse(null) ?: continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "hideAdditionalTooltip", NodeList(scope.clone())))
                    }
                }
                "allOf" -> {
                    if (call.arguments.size != 1) continue
                    val scopeStr = call.scope.orElse(null)?.toString() ?: continue
                    if (scopeStr == "DataComponentPredicate" || scopeStr == DATA_COMPONENT_PREDICATE_OLD) {
                        actions += call to {
                            call.setScope(StaticJavaParser.parseExpression(DATA_COMPONENT_EXACT_PREDICATE))
                        }
                    }
                }
                "worldData" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (resolveExprTypeFqn(scope) == "net.minecraft.server.WorldStem") {
                        actions += call to {
                            call.setScope(MethodCallExpr(scope.clone(), "worldDataAndGenSettings"))
                            call.setName("data")
                        }
                    }
                }
                "getSummary" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val inner = call.getArgument(0) as? MethodCallExpr ?: continue
                    if (inner.nameAsString != "getDataTag" || inner.arguments.isNotEmpty()) continue
                    if (resolveExprTypeFqn(scope) == "net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess") {
                        getSummaryInnerSkipped += inner
                        actions += call to {
                            call.arguments.clear()
                            call.setName("fixAndGetSummary")
                        }
                    }
                }
                "getDataTag" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    if (resolveExprTypeFqn(scope) == "net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess") {
                        actions += call to {
                            call.setName("getUnfixedDataTagWithFallback")
                        }
                    }
                }
                "getRecipeFor" -> {
                    if (call.arguments.size != 2) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = resolveMethodDeclaringFqn(call)
                    val scopeDesc = runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull().orEmpty()
                    val isCachedCheck = owner == "net.minecraft.world.item.crafting.RecipeManager.CachedCheck" ||
                        scopeDesc.startsWith("net.minecraft.world.item.crafting.RecipeManager.CachedCheck") ||
                        scope.toString().contains("QuickCheck")
                    if (isCachedCheck && resolveExprTypeFqn(call.getArgument(1)) != SERVER_LEVEL) {
                        val recipeCompat = markRecipe(project)
                        actions += call to {
                            call.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression(recipeCompat),
                                    "getRecipeFor",
                                    NodeList(scope.clone(), call.getArgument(0).clone(), call.getArgument(1).clone())
                                )
                            )
                        }
                    }
                }
                "getParamOrNull", "getParam", "getOptionalParameter", "getParameter" -> {
                    if (call.arguments.size != 1) continue
                    if (!call.getArgument(0).toString().endsWith("TOOL")) continue
                    val parent = call.parentNode.orElse(null)
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString == "isEmpty") continue
                    val expectsItemStack = when (parent) {
                        is VariableDeclarator -> parent.initializer.orElse(null) === call &&
                            parent.type.asString().substringAfterLast('.') == "ItemStack"
                        is AssignExpr -> parent.value === call && resolveExprTypeFqn(parent.target) == ITEM_STACK
                        is ReturnStmt -> parent.findAncestor(MethodDeclaration::class.java).orElse(null)
                            ?.type?.asString()?.substringAfterLast('.') == "ItemStack"
                        else -> false
                    }
                    if (expectsItemStack) {
                        val compat = markServer(project)
                        actions += call to {
                            val inner = call.clone()
                            when (inner.nameAsString) {
                                "getParamOrNull" -> inner.setName("getOptionalParameter")
                                "getParam" -> inner.setName("getParameter")
                            }
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(compat), "toolAsStack", NodeList(inner)))
                        }
                    }
                }
                "of" -> {
                    if (call.arguments.size != 1 || call.typeArguments.isPresent) continue
                    val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    if (enclosingMethod.nameAsString != "getKnownEntityTypes" || enclosingMethod.parameters.isNotEmpty()) continue
                    val scopeStr = call.scope.orElse(null)?.toString()
                    if (scopeStr == "Stream" || scopeStr == "java.util.stream.Stream") {
                        actions += call to {
                            call.setTypeArguments(NodeList(StaticJavaParser.parseType("net.minecraft.world.entity.EntityType<?>")))
                        }
                    }
                }
                "readResourceLocation" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeFqn = resolveExprTypeFqn(scope)
                    if (scopeFqn in setOf("net.minecraft.network.FriendlyByteBuf", "net.minecraft.network.RegistryFriendlyByteBuf")) {
                        actions += call to { call.setName("readIdentifier") }
                    }
                }
                "writeResourceLocation" -> {
                    if (call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val scopeFqn = resolveExprTypeFqn(scope)
                    if (scopeFqn in setOf("net.minecraft.network.FriendlyByteBuf", "net.minecraft.network.RegistryFriendlyByteBuf")) {
                        actions += call to { call.setName("writeIdentifier") }
                    }
                }
                "callIsLit", "callCanBurn", "callGetTotalCookTime", "callGetBurnDuration" -> {
                    val ownerPair = resolveMixinAccessorInterface(call, types, ABSTRACT_FURNACE_BLOCK_ENTITY, "AbstractFurnaceBlockEntity") ?: continue
                    val (accessorFqn, ifaceDecl) = ownerPair
                    when {
                        call.nameAsString == "callIsLit" && call.arguments.isEmpty() && call.scope.isPresent -> {
                            val mixinFqn = registerFurnaceMixin(project)
                            actions += call to {
                                call.replace(StaticJavaParser.parseExpression(
                                    "(((($mixinFqn) (Object) (${call.scope.get().clone()})).modporter\$getLitTimeRemaining()) > 0)"
                                ))
                            }
                        }
                        call.nameAsString == "callGetBurnDuration" && call.arguments.size == 1 && call.scope.isPresent -> {
                            val compat = markServer(project)
                            actions += call to {
                                call.replace(MethodCallExpr(
                                    StaticJavaParser.parseExpression(compat),
                                    "getBurnDurationFurnace",
                                    NodeList(
                                        StaticJavaParser.parseExpression("($ABSTRACT_FURNACE_BLOCK_ENTITY) (Object) (${call.scope.get().clone()})"),
                                        call.getArgument(0).clone()
                                    )
                                ))
                            }
                        }
                        call.nameAsString == "callCanBurn" && call.arguments.size == 5 -> {
                            val compat = markServer(project)
                            actions += call to {
                                call.setScope(StaticJavaParser.parseExpression(compat))
                                call.setName("canBurnFurnace")
                            }
                        }
                        call.nameAsString == "callGetTotalCookTime" && call.arguments.size == 2 -> {
                            val compat = markServer(project)
                            val quickCheckGetter = ifaceDecl.methods.firstOrNull { m ->
                                m.parameters.isEmpty() && m.annotations.any { ann ->
                                    ann.nameAsString.substringAfterLast('.') == "Accessor" &&
                                        ann.findAll(StringLiteralExpr::class.java).any { it.asString() == "quickCheck" }
                                }
                            }?.nameAsString
                            actions += call to {
                                val p0 = call.getArgument(0).clone()
                                val p1 = call.getArgument(1).clone()
                                val qcExpr: Expression = if (quickCheckGetter != null) {
                                    StaticJavaParser.parseExpression("(($p1) instanceof $accessorFqn ? (($accessorFqn) ($p1)).$quickCheckGetter() : null)")
                                } else {
                                    NullLiteralExpr()
                                }
                                call.replace(MethodCallExpr(
                                    StaticJavaParser.parseExpression(compat),
                                    "getTotalCookTimeFurnace",
                                    NodeList(p0, qcExpr, p1.clone())
                                ))
                            }
                        }
                    }
                }
                "callHurtCurrentlyUsedShield" -> {
                    if (call.arguments.size != 1 || call.scope.isEmpty) continue
                    resolveMixinAccessorInterface(call, types, PLAYER, "Player") ?: continue
                    val compat = markServer(project)
                    actions += call to {
                        call.replace(MethodCallExpr(
                            StaticJavaParser.parseExpression(compat),
                            "hurtCurrentlyUsedShield",
                            NodeList(
                                StaticJavaParser.parseExpression("($PLAYER) (Object) (${call.scope.get().clone()})"),
                                call.getArgument(0).clone()
                            )
                        ))
                    }
                }
            }
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa in skipped || fa in handledEffectCures) continue
            val isEffectCures = fa.scope.toString() == "EffectCures" || fa.scope.toString() == EFFECT_CURES ||
                runCatching { fa.resolve().let { it.isField && it.asField().declaringType().qualifiedName == EFFECT_CURES } }.getOrDefault(false)
            require(!isEffectCures) { "Unsupported 1.21.1 EffectCures usage: $fa" }
        }
    }

    private fun planLegacyItemMethodOverride(
        method: MethodDeclaration,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        actions += method to {
            method.annotations.removeIf { it.nameAsString.endsWith("Override") }
            val superName = method.nameAsString
            method.body.ifPresent { body ->
                body.findAll(ExpressionStmt::class.java).filter { stmt ->
                    val c = stmt.expression as? MethodCallExpr
                    c != null && c.scope.orElse(null) is SuperExpr && c.nameAsString == superName
                }.toList().forEach { stmt ->
                    val c = stmt.expression as MethodCallExpr
                    if (superName == "removeFromBlockToItemMap" && c.arguments.isNotEmpty()) {
                        stmt.replace(StaticJavaParser.parseStatement("${c.getArgument(0)}.remove(getBlock());"))
                    } else {
                        stmt.remove()
                    }
                }
            }
        }
    }

    private fun resolveMixinAccessorInterface(
        call: MethodCallExpr,
        types: TypeSolver,
        targetFqn: String,
        targetSimple: String
    ): Pair<String, ClassOrInterfaceDeclaration>? {
        val declaring = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: return null
        val ifaceNode = (declaring as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserInterfaceDeclaration)?.wrappedNode
            ?: return null
        val targets = ifaceNode.annotations.any { ann ->
            ann.nameAsString.substringAfterLast('.') == "Mixin" &&
                ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { ce ->
                    ce.type.asString().substringAfterLast('.') == targetSimple ||
                        runCatching { ce.type.resolve().asReferenceType().qualifiedName == targetFqn }.getOrDefault(false)
                }
        }
        return if (targets) declaring.qualifiedName to ifaceNode else null
    }

    /**
     * In 26.1.2, `Entity`, `BlockEntity`, and `LevelChunk` implement `DebugValueSource`, which inherits nested
     * `public interface Registration`. By JLS §6.5.2, any unqualified `Registration` inside subclasses or anonymous
     * subclasses shadows an imported/package top-level `Registration` class. Qualify those references explicitly.
     */
    private fun planDebugValueSourceRegistrationShadowing(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        if ("Registration" !in unit.toString()) return
        val regFqn = resolveExternalRegistrationFqn(unit, types) ?: return
        val qualifiedTypeExprs: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())

        val shadowedOwners = linkedSetOf<Node>()
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface || declaresLocalRegistration(decl)) continue
            val resolved = runCatching { decl.resolve() }.getOrNull() ?: continue
            if (isSubtype(resolved, ENTITY) || isSubtype(resolved, BLOCK_ENTITY) || isSubtype(resolved, LEVEL_CHUNK)) {
                shadowedOwners += decl
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isEmpty) continue
            val resolved = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (isSubtype(resolved, ENTITY) || isSubtype(resolved, BLOCK_ENTITY) || isSubtype(resolved, LEVEL_CHUNK)) {
                shadowedOwners += creation
            }
        }
        if (shadowedOwners.isEmpty()) return

        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val scope = access.scope as? NameExpr ?: continue
            if (scope.nameAsString != "Registration" || !isInsideShadowedOwner(access, shadowedOwners)) continue
            actions += access to { access.setScope(StaticJavaParser.parseExpression(regFqn)) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null) as? NameExpr ?: continue
            if (scope.nameAsString != "Registration" || !isInsideShadowedOwner(call, shadowedOwners)) continue
            actions += call to { call.setScope(StaticJavaParser.parseExpression(regFqn)) }
        }
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            val scope = ref.scope as? TypeExpr ?: continue
            val t = scope.type as? ClassOrInterfaceType ?: continue
            if (t.scope.isPresent || t.nameAsString != "Registration" || !isInsideShadowedOwner(ref, shadowedOwners)) continue
            qualifiedTypeExprs += t
            actions += ref to { ref.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(regFqn))) }
        }
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t in qualifiedTypeExprs || t.scope.isPresent || t.nameAsString != "Registration") continue
            if (t.parentNode.orElse(null) is TypeDeclaration<*>) continue
            if (!isInsideShadowedOwner(t, shadowedOwners)) continue
            actions += t to { t.replace(StaticJavaParser.parseClassOrInterfaceType(regFqn)) }
        }
    }

    private fun resolveExternalRegistrationFqn(unit: CompilationUnit, types: TypeSolver): String? {
        val imported = unit.imports.firstOrNull { imp ->
            !imp.isStatic && !imp.isAsterisk && imp.nameAsString.substringAfterLast('.') == "Registration"
        }?.nameAsString
        if (imported != null && imported != DEBUG_VALUE_SOURCE_REGISTRATION) return imported
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.scope.isPresent || t.nameAsString != "Registration") continue
            val resolved = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (resolved.substringAfterLast('.') == "Registration" && resolved != DEBUG_VALUE_SOURCE_REGISTRATION) {
                return resolved
            }
        }
        for (n in unit.findAll(NameExpr::class.java)) {
            if (n.nameAsString != "Registration") continue
            val parent = n.parentNode.orElse(null)
            val resolved = runCatching {
                when (parent) {
                    is FieldAccessExpr -> if (parent.scope === n) parent.resolve().let { if (it.isField) it.asField().declaringType().qualifiedName else null } else null
                    is MethodCallExpr -> if (parent.scope.orElse(null) === n) Neo2612Resolution.method(parent, types).declaringType().qualifiedName else null
                    else -> null
                }
            }.getOrNull() ?: continue
            if (resolved.substringAfterLast('.') == "Registration" && resolved != DEBUG_VALUE_SOURCE_REGISTRATION) {
                return resolved
            }
        }
        return null
    }

    private fun declaresLocalRegistration(decl: TypeDeclaration<*>): Boolean =
        decl.members.any {
            (it is TypeDeclaration<*> && it.nameAsString == "Registration") ||
                (it is com.github.javaparser.ast.body.FieldDeclaration && it.variables.any { v -> v.nameAsString == "Registration" })
        }

    private fun isInsideShadowedOwner(node: Node, owners: Set<Node>): Boolean {
        var current: Node? = node.parentNode.orElse(null)
        while (current != null) {
            if (current is TypeDeclaration<*> && declaresLocalRegistration(current)) return false
            if (current is MethodDeclaration && (current.parameters.any { it.nameAsString == "Registration" } ||
                    current.findAll(VariableDeclarator::class.java).any { it.nameAsString == "Registration" })) return false
            if (current in owners) return true
            current = current.parentNode.orElse(null)
        }
        return false
    }

    private fun findInScopeExpression(node: Node, targetFqn: String): Expression? {
        val enclosing = node.findAncestor(MethodDeclaration::class.java).orElse(null)
        if (enclosing != null) {
            for (p in enclosing.parameters) {
                val t = runCatching { p.type.resolve() }.getOrNull() ?: continue
                if (t.isReferenceType && isSubtype(t.asReferenceType().typeDeclaration.orElseThrow(), targetFqn)) {
                    return NameExpr(p.nameAsString)
                }
            }
            val line = node.begin.map { it.line }.orElse(Int.MAX_VALUE)
            for (v in enclosing.findAll(VariableDeclarator::class.java)) {
                if (v.begin.map { it.line }.orElse(Int.MAX_VALUE) >= line) continue
                val t = runCatching { v.type.resolve() }.getOrNull() ?: continue
                if (t.isReferenceType && isSubtype(t.asReferenceType().typeDeclaration.orElseThrow(), targetFqn)) {
                    return NameExpr(v.nameAsString)
                }
            }
        }
        val cls = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        if (cls != null) {
            for (field in cls.fields) {
                for (v in field.variables) {
                    val t = runCatching { v.type.resolve() }.getOrNull() ?: continue
                    if (t.isReferenceType && isSubtype(t.asReferenceType().typeDeclaration.orElseThrow(), targetFqn)) {
                        return if (field.isStatic) NameExpr(v.nameAsString) else FieldAccessExpr(ThisExpr(), v.nameAsString)
                    }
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

    private fun planHolderDyedSignAndFallContracts(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        // 1. Subclass super(...) arg reorder for SignItem(Properties, Block, Block) -> (Block, Block, Properties).
        //    (StandingAndWallBlockItem subclasses are already reordered above in planItemContracts.)
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.extendedTypes.isEmpty()) continue
            val parentFqn = cls.extendedTypes.singleOrNull()?.let {
                runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull()
            }
            if (parentFqn == SIGN_ITEM) {
                for (ctor in cls.constructors) {
                    val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                    if (inv.isThis || inv.arguments.size != 3) continue
                    val arg0Desc = runCatching { Neo2612Resolution.type(inv.getArgument(0), types).describe() }.getOrNull()
                    if (arg0Desc == "net.minecraft.world.item.Item.Properties") {
                        actions += inv to {
                            val props = inv.getArgument(0)
                            val standing = inv.getArgument(1)
                            val wall = inv.getArgument(2)
                            props.replace(NullLiteralExpr())
                            standing.replace(NullLiteralExpr())
                            wall.replace(NullLiteralExpr())
                            inv.setArgument(0, standing)
                            inv.setArgument(1, wall)
                            inv.setArgument(2, props)
                        }
                    }
                }
            }
        }
        // 2. Concrete classes implementing Holder<T> need 26.1.2 abstract components() and areComponentsBound().
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.isAbstract || cls.implementedTypes.isEmpty()) continue
            val decl = runCatching { cls.resolve() }.getOrNull() ?: continue
            if (!isSubtype(decl, "net.minecraft.core.Holder")) continue
            val hasComponents = cls.methods.any { it.nameAsString == "components" && it.parameters.isEmpty() }
            val hasAreBound = cls.methods.any { it.nameAsString == "areComponentsBound" && it.parameters.isEmpty() }
            if (!hasComponents || !hasAreBound) {
                actions += cls to {
                    if (!hasComponents) {
                        cls.addMember(StaticJavaParser.parseMethodDeclaration(
                            "@Override public net.minecraft.core.component.DataComponentMap components() { return net.minecraft.core.component.DataComponentMap.EMPTY; }"
                        ))
                    }
                    if (!hasAreBound) {
                        cls.addMember(StaticJavaParser.parseMethodDeclaration(
                            "@Override public boolean areComponentsBound() { return false; }"
                        ))
                    }
                }
            }
        }
        // 3. Registry#holderOwner() -> registry; DyedItemColor#showInTooltip() -> true; LivingFallEvent#getDistance() float narrowing; AnvilUpdateEvent#setCost(long) -> setXpCost(int).
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "setCost" && call.arguments.size == 1) {
                val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                if (owner == "net.neoforged.neoforge.event.AnvilUpdateEvent") {
                    val arg = call.getArgument(0)
                    val argType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                    val needsIntCast = argType == "long" || argType == "java.lang.Long"
                    actions += call to {
                        call.setName("setXpCost")
                        if (needsIntCast) {
                            arg.replace(StaticJavaParser.parseExpression("(int) ($arg)"))
                        }
                    }
                }
                continue
            }
            if (call.arguments.isNotEmpty()) continue
            when (call.nameAsString) {
                "holderOwner" -> {
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType() }.getOrNull() ?: continue
                    if (isSubtype(owner, "net.minecraft.core.Registry")) {
                        actions += call to { call.replace(scope.clone()) }
                    }
                }
                "showInTooltip" -> {
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner == "net.minecraft.world.item.component.DyedItemColor") {
                        actions += call to { call.replace(BooleanLiteralExpr(true)) }
                    }
                }
                "getDistance" -> {
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner == "net.neoforged.neoforge.event.entity.living.LivingFallEvent") {
                        val parent = call.parentNode.orElse(null)
                        val needsFloatCast = when (parent) {
                            is ReturnStmt -> call.findAncestor(MethodDeclaration::class.java).orElse(null)?.typeAsString == "float"
                            is VariableDeclarator -> parent.typeAsString == "float"
                            else -> false
                        }
                        if (needsFloatCast) {
                            actions += call to {
                                call.replace(CastExpr(com.github.javaparser.ast.type.PrimitiveType.floatType(), EnclosedExpr(call.clone())))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun isWaterloggedPropertyExpr(
        expr: Expression,
        decl: ClassOrInterfaceDeclaration,
        types: TypeSolver,
        seenFields: MutableSet<String> = mutableSetOf()
    ): Boolean {
        var current: Expression = expr
        while (current is EnclosedExpr) {
            current = current.inner
        }
        val resolved = when (current) {
            is FieldAccessExpr -> runCatching { current.resolve() }.getOrNull()
            is NameExpr -> runCatching { current.resolve() }.getOrNull()
            else -> null
        }
        if (resolved is ResolvedFieldDeclaration && resolved.name == "WATERLOGGED") {
            val ownerFqn = runCatching { resolved.declaringType().qualifiedName }.getOrNull()
            if (ownerFqn in setOf(BLOCK_STATE_PROPERTIES, MULTIFACE_BLOCK)) {
                return true
            }
        }
        val declFqn = decl.fullyQualifiedName.orElse(null)
        fun fieldVarInHierarchy(fieldName: String): Pair<ClassOrInterfaceDeclaration, VariableDeclarator>? {
            var cursor: ClassOrInterfaceDeclaration? = decl
            while (cursor != null) {
                val found = cursor.fields.firstNotNullOfOrNull { f ->
                    f.variables.firstOrNull { it.nameAsString == fieldName }
                }
                if (found != null) return cursor to found
                cursor = cursor.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            }
            return null
        }
        return when (current) {
            is NameExpr -> {
                val (owner, variable) = fieldVarInHierarchy(current.nameAsString) ?: return false
                val key = "${owner.fullyQualifiedName.orElse(owner.nameAsString)}#${variable.nameAsString}"
                if (!seenFields.add(key)) return false
                val init = variable.initializer.orElse(null) ?: return false
                isWaterloggedPropertyExpr(init, owner, types, seenFields)
            }
            is FieldAccessExpr -> {
                val scope = current.scope
                val sameDecl = scope is ThisExpr ||
                    (scope is NameExpr && scope.nameAsString == decl.nameAsString) ||
                    (declFqn != null && runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull() == declFqn)
                if (!sameDecl) return false
                val variable = decl.fields.firstNotNullOfOrNull { f ->
                    f.variables.firstOrNull { it.nameAsString == current.nameAsString }
                } ?: return false
                val key = "${declFqn ?: decl.nameAsString}#${variable.nameAsString}"
                if (!seenFields.add(key)) return false
                val init = variable.initializer.orElse(null) ?: return false
                isWaterloggedPropertyExpr(init, decl, types, seenFields)
            }
            else -> false
        }
    }

    companion object {
        private const val ARMOR_ITEM = "net.minecraft.world.item.ArmorItem"
        private const val SHAPED_RECIPE_PATTERN = "net.minecraft.world.item.crafting.ShapedRecipePattern"
        private const val SHAPED_RECIPE = "net.minecraft.world.item.crafting.ShapedRecipe"
        private const val SHAPELESS_RECIPE = "net.minecraft.world.item.crafting.ShapelessRecipe"
        private const val BLASTING_RECIPE = "net.minecraft.world.item.crafting.BlastingRecipe"
        private const val CAMPFIRE_COOKING_RECIPE = "net.minecraft.world.item.crafting.CampfireCookingRecipe"
        private const val SMELTING_RECIPE = "net.minecraft.world.item.crafting.SmeltingRecipe"
        private const val SMOKING_RECIPE = "net.minecraft.world.item.crafting.SmokingRecipe"
        private const val STONECUTTER_RECIPE = "net.minecraft.world.item.crafting.StonecutterRecipe"
        private const val SMITHING_TRANSFORM_RECIPE = "net.minecraft.world.item.crafting.SmithingTransformRecipe"
        private const val RECIPE_COMMON_INFO = "net.minecraft.world.item.crafting.Recipe.CommonInfo"
        private const val SHAPED_RECIPE_SERIALIZER = "net.minecraft.world.item.crafting.RecipeSerializer<net.minecraft.world.item.crafting.ShapedRecipe>"
        private const val RECIPE_BUILDER = "net.minecraft.data.recipes.RecipeBuilder"
        private const val RECIPE_OUTPUT = "net.minecraft.data.recipes.RecipeOutput"
        private const val RECIPE = "net.minecraft.world.item.crafting.Recipe"
        private const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
        private const val IDENTIFIER = "net.minecraft.resources.Identifier"
        private const val AMBIENT_PARTICLE_OLD = "net.minecraft.world.level.biome.AmbientParticleSettings"
        private const val AMBIENT_PARTICLE_NEW = "net.minecraft.world.attribute.AmbientParticle"
        private const val BIOME = "net.minecraft.world.level.biome.Biome"
        private const val BIOME_BUILDER = "net.minecraft.world.level.biome.Biome.BiomeBuilder"
        private const val BIOME_EFFECTS_BUILDER = "net.minecraft.world.level.biome.BiomeSpecialEffects.Builder"
        private const val BIOME_DEFAULT_FEATURES = "net.minecraft.data.worldgen.BiomeDefaultFeatures"
        private const val LEVEL_READER = "net.minecraft.world.level.LevelReader"
        private const val DATA_COMPONENT_PREDICATE_OLD = "net.minecraft.core.component.DataComponentPredicate"
        private const val DATA_COMPONENT_EXACT_PREDICATE = "net.minecraft.core.component.DataComponentExactPredicate"
        private const val HOLDER_LOOKUP_PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val ENTITY_PREDICATE_BUILDER = "net.minecraft.advancements.criterion.EntityPredicate.Builder"
        private const val ENTITY_PREDICATE_BUILDER_OLD = "net.minecraft.advancements.critereon.EntityPredicate.Builder"
        private const val BLOCK_PREDICATE_BUILDER = "net.minecraft.advancements.criterion.BlockPredicate.Builder"
        private const val BLOCK_PREDICATE_BUILDER_OLD = "net.minecraft.advancements.critereon.BlockPredicate.Builder"
        private const val ITEM_PREDICATE_BUILDER = "net.minecraft.advancements.criterion.ItemPredicate.Builder"
        private const val ITEM_PREDICATE_BUILDER_OLD = "net.minecraft.advancements.critereon.ItemPredicate.Builder"
        private const val CONSUME_ITEM_INSTANCE = "net.minecraft.advancements.criterion.ConsumeItemTrigger.TriggerInstance"
        private const val CONSUME_ITEM_INSTANCE_OLD = "net.minecraft.advancements.critereon.ConsumeItemTrigger.TriggerInstance"
        private const val ADVANCEMENT_BUILDER = "net.minecraft.advancements.Advancement.Builder"
        private const val SOUND_DEFINITIONS_PROVIDER = "net.neoforged.neoforge.common.data.SoundDefinitionsProvider"
        private const val STRUCTURE_TAGS_PROVIDER = "net.minecraft.data.tags.StructureTagsProvider"
        private const val SPRITE_PROVIDER_OLD_COMMON = "net.neoforged.neoforge.common.data.SpriteSourceProvider"
        private const val SPRITE_PROVIDER_OLD_MC = "net.minecraft.data.sources.SpriteSourceProvider"
        private const val SPRITE_PROVIDER_NEW = "net.neoforged.neoforge.client.data.SpriteSourceProvider"
        private const val PACK_METADATA_SECTION = "net.minecraft.server.packs.metadata.pack.PackMetadataSection"
        private const val DETECTED_VERSION = "net.minecraft.DetectedVersion"
        private const val WORLD_VERSION = "net.minecraft.WorldVersion"
        private const val ABSTRACT_FURNACE_BLOCK_ENTITY = "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity"
        private const val ABSTRACT_FURNACE_SHA256 = "1c7793bcdc404f2da371a8a443c73eb48cdeba9bfc0700c8d159407394fec8ad"
        private const val ABSTRACT_COOKING_RECIPE = "net.minecraft.world.item.crafting.AbstractCookingRecipe"
        private const val ABSTRACT_COOKING_FACTORY = "net.minecraft.world.item.crafting.AbstractCookingRecipe.Factory"
        private const val FUEL_VALUES = "net.minecraft.world.level.block.entity.FuelValues"
        private const val COMPLEX_ITEM = "net.minecraft.world.item.ComplexItem"
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val MOB_EFFECT = "net.minecraft.world.effect.MobEffect"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val PREPARABLE_RELOAD_LISTENER = "net.minecraft.server.packs.resources.PreparableReloadListener"
        private const val THROWABLE_PROJECTILE = "net.minecraft.world.entity.projectile.ThrowableProjectile"
        private const val STANDING_AND_WALL_BLOCK_ITEM = "net.minecraft.world.item.StandingAndWallBlockItem"
        private const val SIGN_ITEM = "net.minecraft.world.item.SignItem"
        private const val RESOLVABLE_PROFILE = "net.minecraft.world.item.component.ResolvableProfile"
        private const val PATH_TYPE = "net.minecraft.world.level.pathfinder.PathType"
        private const val POTION_CONTENTS = "net.minecraft.world.item.alchemy.PotionContents"
        private const val SKULL_BLOCK_ENTITY = "net.minecraft.world.level.block.entity.SkullBlockEntity"
        private const val SKULL_BLOCK_ENTITY_SHA256 = "6c83487981b2ce0cabbde1fcfaed5abbc591e325b668e94101fbd019937a6666"
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private const val BLOCK_ITEM = "net.minecraft.world.item.BlockItem"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val LEVEL_ACCESSOR = "net.minecraft.world.level.LevelAccessor"
        private const val LEVEL_TIME_ACCESS = "net.minecraft.world.level.LevelTimeAccess"
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val SERVER_LEVEL_ACCESSOR = "net.minecraft.world.level.ServerLevelAccessor"
        private const val MAP_ITEM_SAVED_DATA = "net.minecraft.world.level.saveddata.maps.MapItemSavedData"
        private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
        private const val LIVING_DAMAGE_POST = "net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val MOB = "net.minecraft.world.entity.Mob"
        private const val MULTIFACE_BLOCK = "net.minecraft.world.level.block.MultifaceBlock"
        private const val BLOCK_STATE_PROPERTIES = "net.minecraft.world.level.block.state.properties.BlockStateProperties"
        private const val BLOCK_BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
        private const val HANGING_ENTITY = "net.minecraft.world.entity.decoration.HangingEntity"
        private const val ITEM_FRAME = "net.minecraft.world.entity.decoration.ItemFrame"
        private const val PAINTING = "net.minecraft.world.entity.decoration.Painting"
        private const val STRUCTURE = "net.minecraft.world.level.levelgen.structure.Structure"
        private const val MINECRAFT_SERVER = "net.minecraft.server.MinecraftServer"
        private const val BLOCKABLE_EVENT_LOOP = "net.minecraft.util.thread.BlockableEventLoop"
        private const val MOSS_BLOCK = "net.minecraft.world.level.block.MossBlock"
        private const val BONEMEALABLE_FEATURE_PLACER_BLOCK = "net.minecraft.world.level.block.BonemealableFeaturePlacerBlock"
        private const val PARTICLE_TYPES = "net.minecraft.core.particles.ParticleTypes"
        private const val CUSTOM_DATA = "net.minecraft.world.item.component.CustomData"
        private const val DISPLAY_INFO = "net.minecraft.advancements.DisplayInfo"
        private const val ITEM_INSTANCE = "net.minecraft.world.item.ItemInstance"
        private const val NATIVE_IMAGE = "com.mojang.blaze3d.platform.NativeImage"
        private const val CLIENT_LEVEL = "net.minecraft.client.multiplayer.ClientLevel"
        private const val LEVEL_HEIGHT_ACCESSOR = "net.minecraft.world.level.LevelHeightAccessor"
        private const val TAMABLE_ANIMAL = "net.minecraft.world.entity.TamableAnimal"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val SHEEP_OLD = "net.minecraft.world.entity.animal.Sheep"
        private const val SHEEP_NEW = "net.minecraft.world.entity.animal.sheep.Sheep"
        private const val PIGLIN_AI = "net.minecraft.world.entity.monster.piglin.PiglinAi"
        private const val EVENT_HOOKS = "net.neoforged.neoforge.event.EventHooks"
        private const val GAME_PROFILE = "com.mojang.authlib.GameProfile"
        private const val GAME_PROFILE_CACHE = "net.minecraft.server.players.GameProfileCache"
        private const val GAME_PROFILE_ARGUMENT = "net.minecraft.commands.arguments.GameProfileArgument"
        private const val COMPOUND_TAG = "net.minecraft.nbt.CompoundTag"
        private const val DYE_ITEM = "net.minecraft.world.item.DyeItem"
        private const val DATA_COMPONENTS = "net.minecraft.core.component.DataComponents"
        private const val DYE_COLOR = "net.minecraft.world.item.DyeColor"
        private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
        private const val LEVEL_CHUNK = "net.minecraft.world.level.chunk.LevelChunk"
        private const val DEBUG_VALUE_SOURCE_REGISTRATION = "net.minecraft.util.debug.DebugValueSource.Registration"
        private const val VILLAGER_TRADES = "net.minecraft.world.entity.npc.VillagerTrades"
        private const val VILLAGER_ITEM_LISTING = "net.minecraft.world.entity.npc.VillagerTrades.ItemListing"
        private val VILLAGER_TRADE_NESTED_TYPES = setOf(
            "ItemListing",
            "EmeraldForItems",
            "ItemsForEmeralds",
            "ItemsAndEmeraldsToItems",
            "TippedArrowForItemsAndEmeralds",
            "DyedArmorForEmeralds",
            "TreasureMapForEmeralds",
            "EnchantBookForEmeralds",
            "EnchantedItemForEmeralds",
            "SuspiciousStewForEmerald",
            "EmeraldsForVillagerTypeItem"
        )
        private const val BOSS_ROOM_TRACKER = "com.aetherteam.nitrogen.entity.BossRoomTracker"
        private const val BOSS_MOB = "com.aetherteam.nitrogen.entity.BossMob"
        private const val NITROGEN_RECIPE_PROVIDER = "com.aetherteam.nitrogen.data.providers.NitrogenRecipeProvider"
        private const val NITROGEN_BLOCK_LOOT_SUB_PROVIDER = "com.aetherteam.nitrogen.data.providers.NitrogenBlockLootSubProvider"
        private const val BLOCK_PROPERTY_PAIR = "com.aetherteam.nitrogen.recipe.BlockPropertyPair"
        private const val NITROGEN_USER = "com.aetherteam.nitrogen.api.users.User"
        private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        private const val AABB = "net.minecraft.world.phys.AABB"
        private const val INVENTORY = "net.minecraft.world.entity.player.Inventory"
        private const val BLOCK_LOOT_SUB_PROVIDER = "net.minecraft.data.loot.BlockLootSubProvider"
        private const val STACKED_CONTENTS_COMPATIBLE = "net.minecraft.world.inventory.StackedContentsCompatible"
        private const val TRANSIENT_CRAFTING_CONTAINER = "net.minecraft.world.inventory.TransientCraftingContainer"
        private const val STACKED_CONTENTS = "net.minecraft.world.entity.player.StackedContents"
        private const val STACKED_ITEM_CONTENTS = "net.minecraft.world.entity.player.StackedItemContents"
        private const val MERCHANT = "net.minecraft.world.item.trading.Merchant"
        private const val ABSTRACT_VILLAGER = "net.minecraft.world.entity.npc.AbstractVillager"
        private const val I_ENTITY_EXTENSION = "net.neoforged.neoforge.common.extensions.IEntityExtension"
        private const val COPY_NAME_SOURCE = "net.minecraft.world.level.storage.loot.functions.CopyNameFunction.NameSource"
        private const val MOD_FILE = "net.neoforged.neoforgespi.locating.IModFile"
        private const val PACK = "net.minecraft.server.packs.repository.Pack"
        private const val USER_WHITE_LIST = "net.minecraft.server.players.UserWhiteList"
        private const val USER_WHITE_LIST_ENTRY = "net.minecraft.server.players.UserWhiteListEntry"
        private const val STORED_USER_LIST = "net.minecraft.server.players.StoredUserList"
        private const val NAME_AND_ID = "net.minecraft.server.players.NameAndId"
        private const val MUSIC = "net.minecraft.sounds.Music"
        private const val SOUND_INSTANCE = "net.minecraft.client.resources.sounds.SoundInstance"
        private const val FLOAT_PROVIDER = "net.minecraft.util.valueproviders.FloatProvider"
        private const val UNIFORM_INT = "net.minecraft.util.valueproviders.UniformInt"
        private const val PLACEMENT_CONTEXT = "net.minecraft.world.level.levelgen.placement.PlacementContext"
        private const val TRUNK_PLACER = "net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer"
        private const val FEATURE = "net.minecraft.world.level.levelgen.feature.Feature"
        private const val BIOME_GENERATION_SETTINGS = "net.minecraft.world.level.biome.BiomeGenerationSettings"
        private const val LEASHABLE = "net.minecraft.world.entity.Leashable"
        private const val LIVING_SHIELD_BLOCK_EVENT = "net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent"
        private const val MILK_BUCKET_ITEM = "net.minecraft.world.item.MilkBucketItem"
        private const val EFFECT_CURES = "net.neoforged.neoforge.common.EffectCures"
        private const val MOB_BUCKET_ITEM = "net.minecraft.world.item.MobBucketItem"
        private const val NEUTRAL_MOB = "net.minecraft.world.entity.NeutralMob"
        private const val SHEARABLE = "net.minecraft.world.entity.Shearable"
        private const val I_ITEM_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemExtension"
        private const val ENTITY_TELEPORT_EVENT = "net.neoforged.neoforge.event.entity.EntityTeleportEvent"
        private const val BIOME_TAGS = "net.minecraft.tags.BiomeTags"
        private const val BLOCK_TAGS = "net.minecraft.tags.BlockTags"
        private const val ITEM_TAGS = "net.minecraft.tags.ItemTags"
        private const val CONDITIONAL_EFFECT = "net.minecraft.world.item.enchantment.ConditionalEffect"
        private const val SUPPLIER = "java.util.function.Supplier"
        private const val HOLDER = "net.minecraft.core.Holder"
        private const val VEGETATION_FEATURES = "net.minecraft.data.worldgen.features.VegetationFeatures"
        private const val MOB_CAN_WEAR_SELECTOR = "net.minecraft.world.entity.EntitySelector.MobCanWearArmorEntitySelector"
        private val COPY_NAME_TARGETS = mapOf(
            "BLOCK_ENTITY" to "net.minecraft.world.level.storage.loot.LootContext.BlockEntityTarget.BLOCK_ENTITY",
            "THIS" to "net.minecraft.world.level.storage.loot.LootContext.EntityTarget.THIS",
            "KILLER" to "net.minecraft.world.level.storage.loot.LootContext.EntityTarget.ATTACKER",
            "KILLER_PLAYER" to "net.minecraft.world.level.storage.loot.LootContext.EntityTarget.ATTACKING_PLAYER"
        )
        private val CLIENT_INPUT_FIELDS = mapOf(
            "left" to "left",
            "right" to "right",
            "up" to "forward",
            "down" to "backward",
            "jumping" to "jump",
            "shiftKeyDown" to "shift"
        )

        val names: List<String> = listOf(
            "ArmorItem",
            "ShapedRecipePattern",
            "ShapedRecipe",
            "RecipeBuilder",
            "getItems",
            "getIngredients",
            "canCraftInDimensions",
            "isIncomplete",
            "getDefaultRecipeId",
            "AmbientParticleSettings",
            "BiomeSpecialEffects",
            "fogColor",
            "waterFogColor",
            "skyColor",
            "ambientParticle",
            "ambientMoodSound",
            "backgroundMusic",
            "specialEffects",
            "getBackgroundMusic",
            "warmEnoughToRain",
            "getPrecipitationAt",
            "addDefaultSeagrass",
            "advancements.critereon",
            "DataComponentPredicate",
            "hasComponents",
            "EntityPredicate",
            "BlockPredicate",
            "ItemPredicate",
            "ConsumeItemTrigger",
            "SoundDefinitionsProvider",
            "StructureTagsProvider",
            "SpriteSourceProvider",
            "PackMetadataSection",
            "getPackVersion",
            "packFormat",
            "NitrogenRecipeProvider",
            "NitrogenBlockLootSubProvider",
            "createForgeSilkTouchOrShearsDispatchTable",
            "BlockPropertyPair",
            "getHighestPastTier",
            "getCurrentTier",
            "getHighestGroup",
            "BossMob",
            "addBossSaveData",
            "readBossSaveData",
            "displayTooFarMessage",
            "getDeathScore",
            "convertBlock",
            "AbstractFurnaceBlockEntity",
            "litTime",
            "litDuration",
            "cookingProgress",
            "getBurnDuration",
            "getCookingTime",
            "ComplexItem",
            "StandingAndWallBlockItem",
            "verifyComponentsAfterLoad",
            "removeFromBlockToItemMap",
            "addPotionTooltip",
            "applyInstantenousEffect",
            "PathType",
            "ResolvableProfile",
            "setOwner",
            "updateCustomEntityTag",
            "setBlockEntityData",
            "getFreeMapId",
            "tickCarriedBy",
            "setRespawnPosition",
            "getRespawnPosition",
            "getRespawnDimension",
            "getRespawnAngle",
            "isRespawnForced",
            "getNewDamage",
            "kill",
            "getCurrentDifficultyAt",
            "getMinSection",
            "getMaxSection",
            "setOwnerUUID",
            "getDigSpeed",
            "disableShield",
            "ThrowableProjectile",
            "spawnItemParticles",
            "Sheep",
            "PreparableReloadListener",
            "angerNearbyPiglins",
            "SignItem",
            "SkullModelBase",
            "SkullModel",
            "PiglinHeadModel",
            "DragonHeadModel",
            "BookModel",
            "PlayerSkin",
            "MapRenderer",
            "SignRenderer",
            "createSkullRenderers",
            "VillagerMetaDataSection",
            "GraphicsStatus",
            "modporter\$runAsFancy",
            "display",
            "usedItem",
            "critereon",
            "applyEffectTick",
            "CHECKED_MAIN_THREAD_EXECUTOR",
            "isResolved",
            "resolve",
            "wrapThreadWithTaskName",
            "getOrCreateTag",
            "addParticle",
            "getMapRenderer",
            "canEntityGrief",
            "MetadataSectionSerializer",
            "getMetadataSectionName",
            "Registration",
            "GameProfileArgument",
            "getGameProfiles",
            "DyeItem",
            "getDyeColor",
            "putLongArray",
            "sendParticles",
            "startRiding",
            "killedEntity",
            "kill",
            "convertTo",
            "Entity",
            "CopyNameFunction",
            "createShearsOnlyDrop",
            "isInFluidType",
            "StackedContents",
            "Merchant",
            "ClientInput",
            "net.minecraft.client.player.Input",
            "net.minecraft.data.models.blockstates",
            "VillagerTrades",
            "ItemListing",
            "BossRoomTracker",
            "Inventory",
            "getScale",
            "GameProfileCache",
            "getProfileCache",
            "getNearbyPlayers",
            "byColor",
            "GossipContainer",
            "saveToItem",
            "withFont",
            "canDisableShield",
            "onlyOpCanSetNbt",
            "lerpTo",
            "getEatingSound",
            "tickHeadTurn",
            "shouldDespawnInPeaceful",
            "canTakeItem",
            "MultifaceBlock",
            "getSpreader",
            "getDescriptionId",
            "playPlacementSound",
            "dropItem",
            "BLOCK_ENTITY_DATA",
            "getProfilePermissions",
            "handDropChances",
            "lastHurtByPlayerTime",
            "lastHurtByPlayer",
            "tell",
            "MossBlock",
            "getFrame",
            "getTimeOfDay",
            "getIcon",
            "LootContextParams",
            "setPixelRGBA",
            "intValue",
            "findResource",
            "readPackMetadata",
            "UserWhiteList",
            "UserWhiteListEntry",
            "kickUnlistedPlayers",
            "getEvent",
            "getMinDelay",
            "getMaxDelay",
            "getLocation",
            "FloatProvider",
            "UniformInt",
            "getMinBuildHeight",
            "setDirtAt",
            "isDirt",
            "isGrassOrDirt",
            "getFlowerFeatures",
            "getProfiler",
            "asLookup",
            "isAffectedByFluids",
            "dropEquipment",
            "checkSlowFallDistance",
            "dropLeash",
            "LivingShieldBlockEvent",
            "OPTIONAL_UUID",
            "setHelper",
            "MilkBucketItem",
            "EffectCures",
            "removeEffectsCuredBy",
            "onEffectRemoved",
            "getCures",
            "ConditionalEffect",
            "TALL_FLOWERS",
            "SWORD_ENCHANTABLE",
            "MobBucketItem",
            "PlayerModel",
            "Cow",
            "Pig",
            "Chicken",
            "Wolf",
            "Cat",
            "Rabbit",
            "NeutralMob",
            "getRemainingPersistentAngerTime",
            "setRemainingPersistentAngerTime",
            "getPersistentAngerTarget",
            "setPersistentAngerTarget",
            "Shearable",
            "shear",
            "calculateFallDamage",
            "deathScore",
            "lerpSteps",
            "onTreeGrow",
            "onBlockExploded",
            "onEntitySwing",
            "EntityTeleportEvent",
            "AbstractFurnaceBlockEntity",
            "callIsLit",
            "callCanBurn",
            "callGetTotalCookTime",
            "callGetBurnDuration",
            "lootFrom",
            "onFarmlandTrample",
            "MobCanWearArmorEntitySelector",
            "BOAT",
            "CHEST_BOAT",
            "TICKS_PER_DAY",
            "PLAYS_UNDERWATER_MUSIC",
            "SNOW_LAYER_CANNOT_SURVIVE_ON",
            "SINGLE_PIECE_OF_GRASS",
            "NOT_POSSIBLE_NOW",
            "HIDE_ADDITIONAL_TOOLTIP",
            "UNBREAKABLE",
            "DataComponentPredicate",
            "worldData",
            "getDataTag",
            "getSummary",
            "getRecipeFor",
            "getNearestPlayer",
            "getNearestEntity",
            "readResourceLocation",
            "writeResourceLocation",
            "getKnownEntityTypes",
            "createForgeSilkTouchOrShearsDispatchTable",
            "getParamOrNull",
            "getParam",
            "callHurtCurrentlyUsedShield",
            "callCanBeGrass",
            "SpreadingSnowyDirtBlock",
            "AbstractArrow",
            "inGround",
            "ArmorStand",
            "Mob",
            "equipItemIfPossible",
            "MobSpawnType",
            "finalizeMobSpawn",
            "LevelStorageSource",
            "loadLevelSummaries",
            "ModelBuilder",
            "Holder",
            "Direct",
            "holderOwner",
            "DyedItemColor",
            "showInTooltip",
            "LivingFallEvent",
            "getDistance",
            "AnvilUpdateEvent",
            "setCost",
            "getRepairIngredient",
            "ShapelessRecipe",
            "BlastingRecipe",
            "CampfireCookingRecipe",
            "SmeltingRecipe",
            "SmokingRecipe",
            "StonecutterRecipe",
            "SmithingTransformRecipe",
            "getToastSymbol",
            "FallingBlock",
            "AbstractVillager",
            "updateTrades",
            "addOffersFromItemListings",
            "makeBoundingBox"
        )
    }
}
