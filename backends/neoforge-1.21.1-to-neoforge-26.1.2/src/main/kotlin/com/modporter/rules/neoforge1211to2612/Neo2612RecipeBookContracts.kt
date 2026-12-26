// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * Preserves 1.21.1 RecipeBook menus, custom RecipeBookComponent/StateSwitchingButton screens,
 * and client RecipeBookCategories registration on NeoForge 26.1.2.
 */
internal class Neo2612RecipeBookContracts(
    private val project: Path,
    private val units: Collection<CompilationUnit>
) {
    private val modId = Neo2612ModMetadata.supportOwner(project)
    private val guiPkg get() = "com.modporter.generated.${requireNotNull(modId)}.v2612.client.gui"
    private var usedStateButton = false
    private var usedComponent = false
    private var usedFurnaceComponent = false
    private var usedHolder = false
    private var usedCategories = false
    private var usedRegisterEvent = false

    private val clientTypeMap = mapOf(
        STATE_SWITCHING_BUTTON to "LegacyStateSwitchingButton",
        RECIPE_BOOK_COMPONENT to "LegacyRecipeBookComponent",
        ABSTRACT_FURNACE_RECIPE_BOOK_COMPONENT to "LegacyFurnaceRecipeBookComponent",
        CLIENT_RECIPE_BOOK_CATEGORIES to "LegacyRecipeBookCategories",
        REGISTER_RECIPE_BOOK_CATEGORIES_EVENT to "LegacyRegisterRecipeBookCategoriesEvent"
    )

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (modId == null) return emptyList()
        val unitPkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val primaryName = unit.primaryType.map { it.nameAsString }.orElse("")
        if (unitPkg.startsWith("com.modporter.generated.") && unitPkg.endsWith(".compat") && primaryName == "ModRecipeBookCategories") {
            return emptyList()
        }
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val queued = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        fun addAction(node: Node, block: () -> Unit) {
            if (queued.add(node)) actions += node to block
        }

        val importsToAdd = linkedSetOf<String>()
        val sourceSimpleTypeNames = unit.types.map { it.nameAsString }.toSet()

        fun resolveTypeFqn(t: ClassOrInterfaceType): String? = runCatching {
            val r = t.resolve()
            if (r.isReferenceType) r.asReferenceType().qualifiedName else null
        }.getOrNull()

        fun isA(fqn: String, target: String, resolved: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean =
            fqn == target || runCatching { resolved.allAncestors.any { it.qualifiedName == target } }.getOrDefault(false)

        fun markHelper(simple: String) {
            when (simple) {
                "LegacyStateSwitchingButton" -> usedStateButton = true
                "LegacyRecipeBookComponent" -> usedComponent = true
                "LegacyFurnaceRecipeBookComponent" -> { usedFurnaceComponent = true; usedComponent = true }
                "LegacyRecipeBookHolder" -> { usedHolder = true; usedComponent = true }
                "LegacyRecipeBookCategories" -> usedCategories = true
                "LegacyRegisterRecipeBookCategoriesEvent" -> { usedRegisterEvent = true; usedCategories = true }
            }
        }

        // 1. RecipeBookMenu subclasses: strip type args, adapt fillCraftSlotsStackedContents & legacy overrides
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.nameAsString != "RecipeBookMenu" || t.typeArguments.isEmpty) continue
            val qn = resolveTypeFqn(t)
            if (qn == RECIPE_BOOK_MENU || (qn == null && unit.imports.any { it.nameAsString == RECIPE_BOOK_MENU || it.nameAsString == "net.minecraft.world.inventory.*" })) {
                addAction(t) {
                    val scopeStr = t.scope.map { "$it." }.orElse("")
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(scopeStr + t.nameAsString))
                }
            }
        }

        for (clazz in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (clazz.isInterface) continue
            val resolved = runCatching { clazz.resolve() }.getOrNull() ?: continue
            val isMenu = isA(resolved.qualifiedName, RECIPE_BOOK_MENU, resolved)
            if (isMenu) {
                val directMenuParent = clazz.extendedTypes.any { ext ->
                    ext.nameAsString == "RecipeBookMenu" && (resolveTypeFqn(ext) ?: RECIPE_BOOK_MENU) == RECIPE_BOOK_MENU
                }
                for (method in clazz.methods) {
                    if (method.nameAsString == "fillCraftSlotsStackedContents" && method.parameters.size == 1) {
                        val p0 = method.getParameter(0)
                        val p0Fqn = runCatching { p0.type.resolve().describe() }.getOrNull()
                        if (p0Fqn == STACKED_CONTENTS || p0.typeAsString == "StackedContents") {
                            addAction(p0) { p0.setType("net.minecraft.world.entity.player.StackedItemContents") }
                        }
                    }
                    val stripOverride = when {
                        method.nameAsString == "clearCraftingContent" && method.parameters.isEmpty() -> true
                        method.nameAsString == "recipeMatches" && method.parameters.size == 1 -> true
                        method.nameAsString == "shouldMoveToInventory" && method.parameters.size == 1 -> true
                        method.nameAsString in setOf("getResultSlotIndex", "getGridWidth", "getGridHeight", "getSize") &&
                            method.parameters.isEmpty() -> true
                        else -> false
                    }
                    if (stripOverride) {
                        val ov = method.annotations.firstOrNull { it.nameAsString in setOf("Override", "java.lang.Override") }
                        if (ov != null) addAction(ov) { ov.remove() }
                    }
                }
                val metricNames = setOf("getResultSlotIndex", "getGridWidth", "getGridHeight", "getSize")
                val declaredMetrics = clazz.methods.filter {
                    !it.isStatic && it.parameters.isEmpty() && it.nameAsString in metricNames && it.isPublic
                }.map { it.nameAsString }.toSet()
                val addMenuMetrics = declaredMetrics == metricNames &&
                    clazz.implementedTypes.none { it.nameAsString.endsWith("MenuMetrics") }
                val hasPlacement = !directMenuParent || clazz.methods.any { it.nameAsString == "handlePlacement" && it.parameters.size == 5 }
                val hasBookType = !directMenuParent || clazz.methods.any { it.nameAsString == "getRecipeBookType" && it.parameters.isEmpty() }
                val bookTypeField = if (!hasBookType) {
                    clazz.fields.flatMap { it.variables }.firstOrNull {
                        it.nameAsString == "recipeBookType"
                    }?.nameAsString
                } else null
                if (addMenuMetrics || !hasPlacement || !hasBookType) {
                    val ifaceTarget = if (addMenuMetrics) {
                        markHelper("LegacyRecipeBookComponent")
                        "$guiPkg.LegacyRecipeBookComponent.MenuMetrics"
                    } else null
                    addAction(clazz) {
                        if (ifaceTarget != null) {
                            clazz.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(ifaceTarget))
                        }
                        if (!hasPlacement) {
                            clazz.addMember(
                                StaticJavaParser.parseMethodDeclaration(
                                    "@Override public net.minecraft.world.inventory.RecipeBookMenu.PostPlaceAction handlePlacement(" +
                                        "boolean modporterCraftAll, boolean modporterCreative, " +
                                        "net.minecraft.world.item.crafting.RecipeHolder<?> modporterRecipe, " +
                                        "net.minecraft.server.level.ServerLevel modporterLevel, " +
                                        "net.minecraft.world.entity.player.Inventory modporterInventory) { " +
                                        "return net.minecraft.world.inventory.RecipeBookMenu.PostPlaceAction.NOTHING; }"
                                )
                            )
                        }
                        if (!hasBookType) {
                            val expr = if (bookTypeField != null) "this.$bookTypeField" else "net.minecraft.world.inventory.RecipeBookType.CRAFTING"
                            clazz.addMember(
                                StaticJavaParser.parseMethodDeclaration(
                                    "@Override public net.minecraft.world.inventory.RecipeBookType getRecipeBookType() { return $expr; }"
                                )
                            )
                        }
                    }
                }
            }

            // Rewrite StackedContentsCompatible#fillStackedContents calls if variable came from RecipeBookMenu
            val isContainerScreen = isA(resolved.qualifiedName, ABSTRACT_CONTAINER_SCREEN, resolved)
            if (isContainerScreen) {
                val m5 = clazz.methods.firstOrNull { it.nameAsString == "hasClickedOutside" && it.parameters.size == 5 }
                if (m5 != null) {
                    val ov = m5.annotations.firstOrNull { it.nameAsString in setOf("Override", "java.lang.Override") }
                    if (ov != null) addAction(ov) { ov.remove() }
                    if (clazz.methods.none { it.nameAsString == "hasClickedOutside" && it.parameters.size == 4 }) {
                        addAction(m5) {
                            clazz.addMember(
                                StaticJavaParser.parseMethodDeclaration(
                                    "@Override protected boolean hasClickedOutside(double modporterMouseX, double modporterMouseY, int modporterGuiLeft, int modporterGuiTop) { " +
                                        "return this.hasClickedOutside(modporterMouseX, modporterMouseY, modporterGuiLeft, modporterGuiTop, 0); }"
                                )
                            )
                        }
                    }
                }
            }
        }

        fun inRecipeBookComponent(node: Node): Boolean =
            generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { anc ->
                when (anc) {
                    is ClassOrInterfaceDeclaration ->
                        anc.extendedTypes.any { it.nameAsString == "RecipeBookComponent" || it.nameAsString == "LegacyRecipeBookComponent" } ||
                            runCatching { anc.resolve() }.getOrNull()?.let { isA(it.qualifiedName, RECIPE_BOOK_COMPONENT, it) } == true
                    is ObjectCreationExpr ->
                        anc.anonymousClassBody.isPresent && (
                            anc.type.nameAsString == "RecipeBookComponent" || anc.type.nameAsString == "LegacyRecipeBookComponent" ||
                                runCatching { anc.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
                                    ?.let { isA(it.qualifiedName, RECIPE_BOOK_COMPONENT, it) } == true
                        )
                    else -> false
                }
            }

        // 2. Rewrite RecipeCraftingHolder#setRecipeUsed(Level, ServerPlayer, RecipeHolder) -> setRecipeUsed(ServerPlayer, RecipeHolder)
        // and RecipeBookMenu#getSize() -> Math.max(0, receiver.slots.size() - 36) outside RecipeBookComponent subclasses
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "setRecipeUsed" && call.arguments.size == 3) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                val owner = resolved.declaringType().qualifiedName
                val ownerDecls = runCatching { resolved.declaringType().allAncestors.map { it.qualifiedName } }.getOrDefault(emptyList())
                if (owner == RECIPE_CRAFTING_HOLDER || owner == RESULT_CONTAINER || RECIPE_CRAFTING_HOLDER in ownerDecls) {
                    val p0 = runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                    if (p0 == LEVEL) {
                        addAction(call) { call.getArgument(0).remove() }
                    }
                }
            } else if (call.nameAsString == "getSize" && call.arguments.isEmpty()) {
                val scope = call.scope.orElse(null) ?: continue
                val recvType = runCatching { scope.calculateResolvedType() }.getOrNull() ?: continue
                if (!recvType.isReferenceType) continue
                val refDecl = recvType.asReferenceType().typeDeclaration.orElse(null) ?: continue
                if (refDecl.qualifiedName != RECIPE_BOOK_MENU && refDecl.declaredMethods.any { it.name == "getSize" && it.numberOfParams == 0 }) continue
                if (isA(refDecl.qualifiedName, RECIPE_BOOK_MENU, refDecl) && !inRecipeBookComponent(call)) {
                    addAction(call) {
                        call.replace(StaticJavaParser.parseExpression("java.lang.Math.max(0, $scope.slots.size() - 36)"))
                    }
                }
            }
        }

        // 3. RecipeUpdateListener -> LegacyRecipeBookHolder when getRecipeBookComponent() is declared or called
        val callsGetRecipeBookComponent = unit.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "getRecipeBookComponent" && it.arguments.isEmpty()
        }
        val declaresGetRecipeBookComponent = unit.findAll(MethodDeclaration::class.java).any {
            it.nameAsString == "getRecipeBookComponent" && it.parameters.isEmpty()
        }
        if (callsGetRecipeBookComponent || declaresGetRecipeBookComponent) {
            val holderFqn = "$guiPkg.LegacyRecipeBookHolder"
            for (imp in unit.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == RECIPE_UPDATE_LISTENER) {
                    markHelper("LegacyRecipeBookHolder")
                    addAction(imp) { imp.setName(holderFqn) }
                }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString != "RecipeUpdateListener") continue
                val qn = resolveTypeFqn(t) ?: continue
                if (qn == RECIPE_UPDATE_LISTENER) {
                    markHelper("LegacyRecipeBookHolder")
                    val qualify = "LegacyRecipeBookHolder" in sourceSimpleTypeNames
                    addAction(t) {
                        if (qualify) {
                            t.setScope(StaticJavaParser.parseClassOrInterfaceType(guiPkg))
                        } else if (t.scope.isPresent) {
                            t.setScope(StaticJavaParser.parseClassOrInterfaceType(guiPkg))
                        } else {
                            importsToAdd += holderFqn
                        }
                        t.setName("LegacyRecipeBookHolder")
                    }
                }
            }
        }

        // Menu metric calls on RecipeBookMenu receivers: menu.getGridWidth() -> LegacyRecipeBookComponent.getGridWidth(menu)
        val menuMetricNames = setOf("getResultSlotIndex", "getGridWidth", "getGridHeight", "getSize")
        for (mc in unit.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString !in menuMetricNames || mc.arguments.isNotEmpty() || mc in queued) continue
            val scope = mc.scope.orElse(null)
            if (scope is SuperExpr) continue
            if (scope == null || scope is ThisExpr) continue
            val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull() ?: continue
            if (!scopeType.isReferenceType) continue
            val ref = scopeType.asReferenceType()
            val isMenuReceiver = ref.qualifiedName == RECIPE_BOOK_MENU ||
                runCatching { ref.allAncestors.any { it.qualifiedName == RECIPE_BOOK_MENU } }.getOrDefault(false)
            if (!isMenuReceiver) continue
            markHelper("LegacyRecipeBookComponent")
            val compExpr = if ("LegacyRecipeBookComponent" in sourceSimpleTypeNames) "$guiPkg.LegacyRecipeBookComponent"
            else "LegacyRecipeBookComponent".also { importsToAdd += "$guiPkg.LegacyRecipeBookComponent" }
            val mName = mc.nameAsString
            addAction(mc) {
                mc.replace(
                    MethodCallExpr(
                        StaticJavaParser.parseExpression(compExpr),
                        mName,
                        com.github.javaparser.ast.NodeList(scope.clone())
                    )
                )
            }
        }

        // EnumProxy<RecipeBookCategories> -> LegacyRecipeBookCategories.Proxy & EnumProxy<HumanoidModel.ArmPose> offhand boolean
        val rewrittenEnumProxyNodes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
        for (occ in unit.findAll(ObjectCreationExpr::class.java)) {
            if (occ.type.nameAsString != "EnumProxy") continue
            val typeFqn = resolveTypeFqn(occ.type)
            if (typeFqn != null && typeFqn != ENUM_PROXY) continue
            val arg0Class = (occ.arguments.firstOrNull() as? ClassExpr)?.type
            val arg0Fqn = (arg0Class as? ClassOrInterfaceType)?.let(::resolveTypeFqn) ?: arg0Class?.toString()
            when {
                arg0Fqn == CLIENT_RECIPE_BOOK_CATEGORIES || arg0Fqn == "RecipeBookCategories" -> {
                    markHelper("LegacyRecipeBookCategories")
                    val targetProxy = "$guiPkg.LegacyRecipeBookCategories.Proxy"
                    val targetCat = "$guiPkg.LegacyRecipeBookCategories"
                    rewrittenEnumProxyNodes += occ
                    rewrittenEnumProxyNodes += occ.type
                    addAction(occ.type) {
                        occ.setType(StaticJavaParser.parseClassOrInterfaceType(targetProxy))
                    }
                    occ.arguments.firstOrNull()?.takeIf { it is ClassExpr }?.let { ce ->
                        rewrittenEnumProxyNodes += ce
                        addAction(ce) {
                            (ce as ClassExpr).setType(StaticJavaParser.parseClassOrInterfaceType(targetCat))
                        }
                    }
                }
                (arg0Fqn == HUMANOID_ARM_POSE || arg0Fqn == "HumanoidModel.ArmPose" || arg0Fqn?.endsWith(".ArmPose") == true) &&
                    occ.arguments.size == 3 -> {
                    addAction(occ) {
                        occ.arguments.add(2, BooleanLiteralExpr(false))
                    }
                }
            }
        }
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.nameAsString != "EnumProxy" || t in rewrittenEnumProxyNodes) continue
            val parentOcc = t.parentNode.orElse(null) as? ObjectCreationExpr
            if (parentOcc != null && parentOcc.type === t) continue
            val singleArg = t.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: continue
            val argFqn = resolveTypeFqn(singleArg)
            if (argFqn == CLIENT_RECIPE_BOOK_CATEGORIES || singleArg.nameAsString == "RecipeBookCategories") {
                markHelper("LegacyRecipeBookCategories")
                rewrittenEnumProxyNodes += t
                val targetProxy = "$guiPkg.LegacyRecipeBookCategories.Proxy"
                addAction(t) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(targetProxy))
                }
            }
        }
        val remainingEnumProxy = unit.findAll(ClassOrInterfaceType::class.java).any {
            it.nameAsString == "EnumProxy" && it !in rewrittenEnumProxyNodes
        } || unit.findAll(ObjectCreationExpr::class.java).any {
            it.type.nameAsString == "EnumProxy" && it !in rewrittenEnumProxyNodes
        }
        if (rewrittenEnumProxyNodes.isNotEmpty() && !remainingEnumProxy) {
            unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == ENUM_PROXY }?.let { imp ->
                addAction(imp) { imp.remove() }
            }
        }

        // 4. Client RecipeBook & StateSwitchingButton type/import/expression rewrites
        for (imp in unit.imports.toList()) {
            if (imp.isStatic || imp.isAsterisk) continue
            val mappedSimple = clientTypeMap[imp.nameAsString] ?: continue
            markHelper(mappedSimple)
            val targetFqn = "$guiPkg.$mappedSimple"
            if (mappedSimple in sourceSimpleTypeNames) {
                addAction(imp) { imp.remove() }
            } else {
                addAction(imp) { imp.setName(targetFqn) }
            }
        }

        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            val qn = resolveTypeFqn(t) ?: continue
            val mappedSimple = clientTypeMap[qn] ?: continue
            markHelper(mappedSimple)
            val targetFqn = "$guiPkg.$mappedSimple"
            val qualify = mappedSimple in sourceSimpleTypeNames
            val parentOcc = t.parentNode.orElse(null) as? ObjectCreationExpr
            if (parentOcc != null && parentOcc.type === t) continue
            addAction(t) {
                if (t.typeArguments.isPresent) {
                    val rep = if (qualify || t.scope.isPresent) targetFqn else mappedSimple.also { importsToAdd += targetFqn }
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(rep))
                } else {
                    if (qualify || t.scope.isPresent) {
                        t.setScope(StaticJavaParser.parseClassOrInterfaceType(guiPkg))
                    } else {
                        importsToAdd += targetFqn
                    }
                    t.setName(mappedSimple)
                }
            }
        }

        // Static / expression references (RecipeBookCategories.valueOf(...), StateSwitchingButton::..., etc.)
        fun resolveStaticScopeFqn(scope: NameExpr): String? {
            val ctx = JavaParserFactory.getContext(scope, types)
            if (runCatching { ctx.solveSymbol(scope.nameAsString).isSolved }.getOrDefault(false)) return null
            val solvedType = runCatching { ctx.solveType(scope.nameAsString) }.getOrNull()
            if (solvedType != null && solvedType.isSolved) {
                return solvedType.correspondingDeclaration.qualifiedName
            }
            return unit.imports.firstOrNull {
                !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == scope.nameAsString
            }?.nameAsString
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val scope = fa.scope as? NameExpr ?: continue
            if (scope.nameAsString !in clientTypeMap.keys.map { it.substringAfterLast('.') }) continue
            val matchedFqn = resolveStaticScopeFqn(scope)?.takeIf { it in clientTypeMap } ?: continue
            val mappedSimple = clientTypeMap.getValue(matchedFqn)
            markHelper(mappedSimple)
            val targetFqn = "$guiPkg.$mappedSimple"
            val exprText = if (mappedSimple in sourceSimpleTypeNames) targetFqn else mappedSimple.also { importsToAdd += targetFqn }
            addAction(scope) { scope.replace(StaticJavaParser.parseExpression(exprText)) }
        }
        for (mc in unit.findAll(MethodCallExpr::class.java)) {
            val scope = mc.scope.orElse(null) as? NameExpr ?: continue
            if (scope.nameAsString !in clientTypeMap.keys.map { it.substringAfterLast('.') }) continue
            val matchedFqn = resolveStaticScopeFqn(scope)?.takeIf { it in clientTypeMap } ?: continue
            val mappedSimple = clientTypeMap.getValue(matchedFqn)
            markHelper(mappedSimple)
            val targetFqn = "$guiPkg.$mappedSimple"
            val exprText = if (mappedSimple in sourceSimpleTypeNames) targetFqn else mappedSimple.also { importsToAdd += targetFqn }
            addAction(scope) { scope.replace(StaticJavaParser.parseExpression(exprText)) }
        }
        for (mr in unit.findAll(MethodReferenceExpr::class.java)) {
            val scope = mr.scope as? TypeExpr ?: continue
            val qn = resolveTypeFqn(scope.type as? ClassOrInterfaceType ?: continue) ?: continue
            val mappedSimple = clientTypeMap[qn] ?: continue
            markHelper(mappedSimple)
            val targetFqn = "$guiPkg.$mappedSimple"
            val t = scope.type as ClassOrInterfaceType
            val qualify = mappedSimple in sourceSimpleTypeNames
            addAction(t) {
                if (qualify || t.scope.isPresent) t.setScope(StaticJavaParser.parseClassOrInterfaceType(guiPkg))
                else importsToAdd += targetFqn
                t.setName(mappedSimple)
            }
        }
        for (occ in unit.findAll(ObjectCreationExpr::class.java)) {
            val qn = resolveTypeFqn(occ.type) ?: continue
            val mappedSimple = clientTypeMap[qn] ?: continue
            markHelper(mappedSimple)
            val targetFqn = "$guiPkg.$mappedSimple"
            val qualify = mappedSimple in sourceSimpleTypeNames
            addAction(occ.type) {
                if (occ.type.typeArguments.isPresent) {
                    val rep = if (qualify || occ.type.scope.isPresent) targetFqn else mappedSimple.also { importsToAdd += targetFqn }
                    occ.setType(StaticJavaParser.parseClassOrInterfaceType(rep))
                } else {
                    if (qualify || occ.type.scope.isPresent) {
                        occ.type.setScope(StaticJavaParser.parseClassOrInterfaceType(guiPkg))
                    } else {
                        importsToAdd += targetFqn
                    }
                    occ.type.setName(mappedSimple)
                }
            }
        }

        if (importsToAdd.isEmpty() && actions.isEmpty()) return emptyList()
        val sorted = actions.sortedByDescending { (node, _) -> nodeDepth(node) }.map { it.second }
        return sorted + {
            for (fqn in importsToAdd) {
                val simple = fqn.substringAfterLast('.')
                if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == simple } &&
                    unit.types.none { it.nameAsString == simple }
                ) {
                    unit.addImport(fqn)
                }
            }
        }
    }

    fun generated(): Map<Path, String> {
        if (modId == null) return emptyMap()
        if (!usedStateButton && !usedComponent && !usedFurnaceComponent && !usedHolder && !usedCategories && !usedRegisterEvent) {
            return emptyMap()
        }
        val out = linkedMapOf<Path, String>()
        fun emit(name: String) {
            val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", guiPkg)
                .replace("@MODID@", modId)
            out[project.resolve("src/main/java/${guiPkg.replace('.', '/')}/$name.java")] = text
        }
        if (usedStateButton || usedComponent || usedFurnaceComponent || usedHolder) emit("LegacyStateSwitchingButton")
        if (usedComponent || usedFurnaceComponent || usedHolder) emit("LegacyRecipeBookComponent")
        if (usedFurnaceComponent) emit("LegacyFurnaceRecipeBookComponent")
        if (usedHolder) emit("LegacyRecipeBookHolder")
        if (usedCategories || usedRegisterEvent) emit("LegacyRecipeBookCategories")
        if (usedRegisterEvent) emit("LegacyRegisterRecipeBookCategoriesEvent")
        return out
    }

    private fun nodeDepth(node: Node): Int {
        var d = 0
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            d++
            cur = cur.parentNode.orElse(null)
        }
        return d
    }

    internal companion object {
        const val RECIPE_BOOK_MENU = "net.minecraft.world.inventory.RecipeBookMenu"
        const val STACKED_CONTENTS = "net.minecraft.world.entity.player.StackedContents"
        const val RECIPE_CRAFTING_HOLDER = "net.minecraft.world.inventory.RecipeCraftingHolder"
        const val RESULT_CONTAINER = "net.minecraft.world.inventory.ResultContainer"
        const val ABSTRACT_CONTAINER_SCREEN = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
        const val STATE_SWITCHING_BUTTON = "net.minecraft.client.gui.components.StateSwitchingButton"
        const val RECIPE_BOOK_COMPONENT = "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent"
        const val ABSTRACT_FURNACE_RECIPE_BOOK_COMPONENT = "net.minecraft.client.gui.screens.recipebook.AbstractFurnaceRecipeBookComponent"
        const val RECIPE_UPDATE_LISTENER = "net.minecraft.client.gui.screens.recipebook.RecipeUpdateListener"
        const val CLIENT_RECIPE_BOOK_CATEGORIES = "net.minecraft.client.RecipeBookCategories"
        const val REGISTER_RECIPE_BOOK_CATEGORIES_EVENT = "net.neoforged.neoforge.client.event.RegisterRecipeBookCategoriesEvent"
        const val ENUM_PROXY = "net.neoforged.fml.common.asm.enumextension.EnumProxy"
        const val HUMANOID_ARM_POSE = "net.minecraft.client.model.HumanoidModel.ArmPose"
        const val LEVEL = "net.minecraft.world.level.Level"

        val names: List<String> = listOf(
            "RecipeBookMenu",
            "StackedContents",
            "setRecipeUsed",
            "hasClickedOutside",
            "StateSwitchingButton",
            "RecipeBookComponent",
            "AbstractFurnaceRecipeBookComponent",
            "RecipeUpdateListener",
            "getRecipeBookComponent",
            "RecipeBookCategories",
            "RegisterRecipeBookCategoriesEvent",
            "EnumProxy"
        )
    }
}
