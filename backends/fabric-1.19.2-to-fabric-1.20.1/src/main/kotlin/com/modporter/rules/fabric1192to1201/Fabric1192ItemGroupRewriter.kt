package com.modporter.rules.fabric1192to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Migrates Fabric 1.19.2 `FabricItemGroupBuilder`, vanilla `ItemGroup.*` constants,
 * and `Item.Settings.group(...)` / `FabricItemSettings.group(...)` calls to 1.20.1
 * `FabricItemGroup` + `ItemGroups` + `ItemGroupEvents` via a generated project-local bridge.
 */
internal object Fabric1192ItemGroupRewriter {
    const val RULE_ID = "fabric1192.item-group"
    const val BRIDGE_SIMPLE = "ModPorterItemGroupBridge"

    private val VANILLA_ITEM_GROUP_RENAMES = mapOf(
        "BUILDING_BLOCKS" to "BUILDING_BLOCKS",
        "DECORATIONS" to "FUNCTIONAL",
        "REDSTONE" to "REDSTONE",
        "TRANSPORTATION" to "TOOLS",
        "MISC" to "INGREDIENTS",
        "FOOD" to "FOOD_AND_DRINK",
        "TOOLS" to "TOOLS",
        "COMBAT" to "COMBAT",
        "BREWING" to "FOOD_AND_DRINK",
        "MATERIALS" to "INGREDIENTS",
        "SEARCH" to "SEARCH",
        "HOTBAR" to "HOTBAR",
        "INVENTORY" to "INVENTORY",
    )

    private val SETTINGS_TYPES = setOf(
        "net.minecraft.item.Item.Settings",
        "net.fabricmc.fabric.api.item.v1.FabricItemSettings",
    )

    private val ITEM_GROUP_BUILDER_FQN = "net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder"

    fun rewriteProject(
        root: Path,
        parsed: Map<Path, CompilationUnit>,
        allTypes: Map<String, com.github.javaparser.ast.body.TypeDeclaration<*>>,
        sourceSolver: com.github.javaparser.resolution.TypeSolver?,
        hasSolver: Boolean,
        sdk: Fabric1192SdkContext,
        parser: JavaParser,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        accepted: MutableList<String>,
        modifiedFiles: MutableSet<Path>,
    ) {
        val basePkg = discoverBasePackage(parsed)
        val bridgeFqn = if (basePkg.isEmpty()) BRIDGE_SIMPLE else "$basePkg.$BRIDGE_SIMPLE"
        var needsBridge = false

        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result
            .orElseThrow { IllegalStateException("Failed to parse expression: $src") }

        // Pre-scan Item.Settings subclasses, Item subclasses calling super(...group(G)...),
        // and helper methods returning Item.Settings with `.group(G)`
        val settingsSubclassGroup = linkedMapOf<String, String>()
        val settingsMethodGroup = linkedMapOf<Pair<String, String>, String>()
        val itemSubclassGroup = linkedMapOf<String, String>()
        val itemSubclassOrigin = linkedMapOf<String, Pair<Path, Int>>()
        val trackedItemSubclasses = linkedSetOf<String>()

        for ((file, cu) in parsed) {
            val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
            for (cd in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = resolver.typeDeclFqn(cd)
                val isSettingsSub = resolver.isSubtypeOrEqual(clsFqn, SETTINGS_TYPES)
                if (isSettingsSub) {
                    for (ctor in cd.constructors) {
                        for (stmt in ctor.body.findAll(ExpressionStmt::class.java).toList()) {
                            val call = stmt.expression as? MethodCallExpr ?: continue
                            if (call.nameAsString == "group" && call.arguments.size == 1 &&
                                (call.scope.isEmpty || call.scope.get().toString() == "this" || call.scope.get().toString() == "super")
                            ) {
                                val argExpr = qualifyGroupExpr(call.arguments[0], resolver)
                                settingsSubclassGroup[clsFqn] = argExpr
                                val line = stmt.begin.map { it.line }.orElse(1)
                                val before = stmt.toString()
                                stmt.remove()
                                modifiedFiles.add(file)
                                accepted.add(RULE_ID)
                                changes.add(Change(file, line, "Remove deleted Item.Settings.group(...) from $clsFqn constructor (tracked on item registration)", before, "(removed; tracked via $BRIDGE_SIMPLE)", Confidence.HIGH, RULE_ID))
                            }
                        }
                    }
                }
                if (resolver.isSubtypeOrEqual(clsFqn, setOf("net.minecraft.item.Item"))) {
                    for (ctor in cd.constructors) {
                        for (superCall in ctor.body.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
                            if (superCall.isThis) continue
                            for (arg in superCall.arguments.toList()) {
                                val inlineGroup = findInlineSettingsGroupCall(arg, resolver) ?: continue
                                val strippedScope = inlineGroup.scope.orElse(null) ?: continue
                                val argExpr = qualifyGroupExpr(inlineGroup.arguments[0], resolver)
                                val line = inlineGroup.begin.map { it.line }.orElse(1)
                                val before = inlineGroup.toString()
                                inlineGroup.replace(strippedScope.clone())
                                itemSubclassGroup[clsFqn] = argExpr
                                itemSubclassOrigin[clsFqn] = file to line
                                modifiedFiles.add(file)
                                accepted.add(RULE_ID)
                                changes.add(Change(file, line, "Strip removed Item.Settings.group(...) from $clsFqn super(...) constructor (tracked on item instantiation)", before, strippedScope.toString(), Confidence.HIGH, RULE_ID))
                                break
                            }
                        }
                    }
                }
                for (md in cd.methods) {
                    val retType = resolver.resolveTypeFqn(md.type)?.replace('$', '.') ?: continue
                    if (!resolver.isSubtypeOrEqual(retType, SETTINGS_TYPES)) continue
                    val groupCall = md.findAll(MethodCallExpr::class.java).firstOrNull { mc ->
                        mc.nameAsString == "group" && mc.arguments.size == 1 && isSettingsCall(mc, resolver)
                    } ?: continue
                    val argExpr = qualifyGroupExpr(groupCall.arguments[0], resolver)
                    settingsMethodGroup[clsFqn to md.nameAsString] = argExpr
                }
            }
        }

        for ((file, cu) in parsed) {
            val resolver = Fabric1192AstResolver(cu, allTypes, typeSolver = sourceSolver, symbolSolverActive = hasSolver)
            var fileModified = false
            val importsToAdd = linkedSetOf<String>()
            val importsToRemove = linkedSetOf<String>()

            fun mark(line: Int, desc: String, before: String, after: String) {
                fileModified = true
                modifiedFiles.add(file)
                accepted.add(RULE_ID)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, RULE_ID))
            }

            // 1. Rewrite FabricItemGroupBuilder.build(id, icon) and FabricItemGroupBuilder.create(id)...build()
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "build") continue
                val scope = call.scope.orElse(null) ?: continue
                val line = call.begin.map { it.line }.orElse(1)
                val before = call.toString()

                // Pattern A: FabricItemGroupBuilder.build(idExpr, iconSupplier)
                val staticOwner = resolver.resolveStaticTypeExpr(scope)?.replace('$', '.')
                if (staticOwner == ITEM_GROUP_BUILDER_FQN && call.arguments.size == 2) {
                    val bridgeRef = bridgeName(resolver, call, bridgeFqn, importsToAdd)
                    val replSrc = "$bridgeRef.build(${call.arguments[0]}, ${call.arguments[1]})"
                    call.replace(parseExpr(replSrc))
                    needsBridge = true
                    mark(line, "Migrate FabricItemGroupBuilder.build(...) to 1.20.1 FabricItemGroup bridge", before, replSrc)
                    continue
                }

                // Pattern B: FabricItemGroupBuilder.create(idExpr)[.icon(s)][.appendItems(c)].build()
                if (call.arguments.isEmpty()) {
                    val chain = extractBuilderChain(call, resolver)
                    if (chain != null) {
                        val bridgeRef = bridgeName(resolver, call, bridgeFqn, importsToAdd)
                        val iconArg = chain.iconExpr ?: "() -> net.minecraft.item.ItemStack.EMPTY"
                        val replSrc = if (chain.appendItemsExpr != null) {
                            "$bridgeRef.build(${chain.idExpr}, $iconArg, ${chain.appendItemsExpr})"
                        } else {
                            "$bridgeRef.build(${chain.idExpr}, $iconArg)"
                        }
                        call.replace(parseExpr(replSrc))
                        needsBridge = true
                        mark(line, "Migrate FabricItemGroupBuilder.create(...).build() to 1.20.1 FabricItemGroup bridge", before, replSrc)
                    }
                }
            }

            // 2. Rewrite vanilla ItemGroup.<CONST> -> ItemGroups.<CONST>
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val owner = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (owner != "net.minecraft.item.ItemGroup") continue
                val targetConst = VANILLA_ITEM_GROUP_RENAMES[fa.nameAsString] ?: continue
                val targetIdx = sdk.targetIndex
                if (targetIdx != null && !targetIdx.hasField("net.minecraft.item.ItemGroups", targetConst)) continue
                val line = fa.begin.map { it.line }.orElse(1)
                val before = fa.toString()
                val replSrc = if (resolver.isSimpleNameSafeAt(fa, "ItemGroups", "net.minecraft.item.ItemGroups", willImportTarget = true)) {
                    importsToAdd.add("net.minecraft.item.ItemGroups")
                    "ItemGroups.$targetConst"
                } else {
                    "net.minecraft.item.ItemGroups.$targetConst"
                }
                fa.replace(parseExpr(replSrc))
                mark(line, "Migrate vanilla ItemGroup.${fa.nameAsString} -> ItemGroups.$targetConst", before, replSrc)
            }

            // 3. Rewrite Item.Settings.group(G) / FabricItemSettings.group(G) inside Item constructors & registrations
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                val createdType = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val isItemCtor = resolver.isSubtypeOrEqual(createdType, setOf("net.minecraft.item.Item"))
                if (!isItemCtor) continue
                // Skip if already wrapped by bridge.track(...)
                val parentCall = oce.parentNode.orElse(null) as? MethodCallExpr
                if (parentCall != null && parentCall.nameAsString == "track" && parentCall.scope.orElse(null)?.toString()?.endsWith(BRIDGE_SIMPLE) == true) {
                    continue
                }

                var foundGroupExpr: String? = null
                for (arg in oce.arguments.toList()) {
                    // Case 3a: inline `.group(G)` on settings expression
                    val inlineGroup = findInlineSettingsGroupCall(arg, resolver)
                    if (inlineGroup != null) {
                        val gExpr = inlineGroup.arguments[0].toString()
                        val strippedScope = inlineGroup.scope.orElse(null)
                        if (strippedScope != null) {
                            val line = inlineGroup.begin.map { it.line }.orElse(1)
                            val before = inlineGroup.toString()
                            inlineGroup.replace(strippedScope.clone())
                            mark(line, "Strip removed Item.Settings.group(...) and track item via $BRIDGE_SIMPLE", before, strippedScope.toString())
                            foundGroupExpr = gExpr
                            break
                        }
                    }
                    // Case 3b: `new ModItemSettings(...)` whose subclass constructor had `group(G)`
                    if (arg is ObjectCreationExpr) {
                        val argType = resolver.resolveTypeFqn(arg.type)?.replace('$', '.')
                        val subGroup = argType?.let { settingsSubclassGroup[it] }
                        if (subGroup != null) {
                            foundGroupExpr = subGroup
                            break
                        }
                    }
                    // Case 3c: helper method returning Item.Settings with `.group(G)`
                    if (arg is MethodCallExpr) {
                        val ownerFqn = arg.scope.orElse(null)?.let { resolver.resolveStaticTypeExpr(it) ?: resolver.resolveExprType(it) }
                            ?: resolver.findEnclosingType(arg)?.let { resolver.typeDeclFqn(it) }
                        val methGroup = ownerFqn?.let { settingsMethodGroup[it.replace('$', '.') to arg.nameAsString] }
                        if (methGroup != null) {
                            foundGroupExpr = methGroup
                            break
                        }
                    }
                }
                // Case 3d: Item subclass whose own constructor called super(new Settings().group(G))
                if (foundGroupExpr == null) {
                    val matchedOwner = itemSubclassGroup.keys.firstOrNull { ownerCls ->
                        createdType == ownerCls || resolver.isSubtypeOrEqual(createdType, setOf(ownerCls))
                    }
                    if (matchedOwner != null) {
                        foundGroupExpr = itemSubclassGroup[matchedOwner]
                        trackedItemSubclasses.add(matchedOwner)
                    }
                }
                if (foundGroupExpr != null) {
                    val bridgeRef = bridgeName(resolver, oce, bridgeFqn, importsToAdd)
                    val line = oce.begin.map { it.line }.orElse(1)
                    val before = oce.toString()
                    val wrapped = "$bridgeRef.track($foundGroupExpr, $before)"
                    oce.replace(parseExpr(wrapped))
                    needsBridge = true
                    mark(line, "Register constructed Item into 1.20.1 ItemGroup via $BRIDGE_SIMPLE.track(...)", before, wrapped)
                }
            }

            // 4. Strip `.group(G)` from settings helper methods (already captured in settingsMethodGroup)
            for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "group" || call.arguments.size != 1) continue
                if (!isSettingsCall(call, resolver)) continue
                val scope = call.scope.orElse(null) ?: continue
                // Check if inside a known settings helper method
                val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val enclosingClass = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val clsFqn = enclosingClass?.let { resolver.typeDeclFqn(it) }
                if (clsFqn != null && enclosingMethod != null && (clsFqn to enclosingMethod.nameAsString) in settingsMethodGroup) {
                    val line = call.begin.map { it.line }.orElse(1)
                    val before = call.toString()
                    call.replace(scope.clone())
                    mark(line, "Strip removed Item.Settings.group(...) from settings factory ${enclosingMethod.nameAsString}", before, scope.toString())
                    continue
                }
                // Check if inside a Registry.register(Registries.ITEM, ..., item) call chain or unknown context
                val enclosingItemReg = findEnclosingItemRegistration(call, resolver)
                if (enclosingItemReg != null) {
                    val gExpr = call.arguments[0].toString()
                    val line = call.begin.map { it.line }.orElse(1)
                    val before = call.toString()
                    call.replace(scope.clone())
                    mark(line, "Strip removed Item.Settings.group(...) inside Registry.register(ITEM, ...)", before, scope.toString())
                    val itemArg = enclosingItemReg.arguments[2]
                    val bridgeRef = bridgeName(resolver, enclosingItemReg, bridgeFqn, importsToAdd)
                    val itemBefore = itemArg.toString()
                    val wrapped = "$bridgeRef.track($gExpr, $itemBefore)"
                    itemArg.replace(parseExpr(wrapped))
                    needsBridge = true
                    mark(line, "Track registered Item into 1.20.1 ItemGroup via $BRIDGE_SIMPLE.track(...)", itemBefore, wrapped)
                } else {
                    // Check if settings expression is assigned to a static field / local variable used in same file
                    val fd = call.findAncestor(FieldDeclaration::class.java).orElse(null)
                    if (fd != null) {
                        val varNames = fd.variables.map { it.nameAsString }.toSet()
                        val gExpr = call.arguments[0].toString()
                        val line = call.begin.map { it.line }.orElse(1)
                        val before = call.toString()
                        call.replace(scope.clone())
                        mark(line, "Strip removed Item.Settings.group(...) from settings field", before, scope.toString())
                        // Track any Item construction in this CU using that field
                        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                            val tFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                            if (!resolver.isSubtypeOrEqual(tFqn, setOf("net.minecraft.item.Item"))) continue
                            if (oce.arguments.any { it.toString() in varNames }) {
                                val bridgeRef = bridgeName(resolver, oce, bridgeFqn, importsToAdd)
                                val ob = oce.toString()
                                val wrapped = "$bridgeRef.track($gExpr, $ob)"
                                oce.replace(parseExpr(wrapped))
                                needsBridge = true
                                mark(oce.begin.map { it.line }.orElse(1), "Track Item using settings field into 1.20.1 ItemGroup", ob, wrapped)
                            }
                        }
                    } else {
                        refusals.add(
                            RuleRefusal(
                                RULE_ID,
                                file,
                                call.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Unbound Item.Settings.group(...) call could not be linked to an Item creation or registration."
                            )
                        )
                    }
                }
            }

            // 5. Remove unused FabricItemGroupBuilder / ItemGroup imports
            for (imp in cu.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == ITEM_GROUP_BUILDER_FQN) {
                    val stillUsed = cu.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)
                        .any { it.nameAsString == "FabricItemGroupBuilder" }
                    if (!stillUsed) {
                        importsToRemove.add(ITEM_GROUP_BUILDER_FQN)
                        mark(imp.begin.map { it.line }.orElse(1), "Remove unused FabricItemGroupBuilder import", ITEM_GROUP_BUILDER_FQN, "(removed)")
                    }
                }
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.item.ItemGroup") {
                    val stillUsed = cu.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                        .any { it.nameAsString == "ItemGroup" } ||
                        cu.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)
                            .any { it.nameAsString == "ItemGroup" }
                    if (!stillUsed) {
                        importsToRemove.add("net.minecraft.item.ItemGroup")
                        mark(imp.begin.map { it.line }.orElse(1), "Remove unused ItemGroup import after ItemGroups migration", "net.minecraft.item.ItemGroup", "(removed)")
                    }
                }
            }

            if (fileModified) {
                for (rm in importsToRemove) {
                    cu.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == rm }
                }
                for (add in importsToAdd) {
                    if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == add }) {
                        cu.addImport(add)
                    }
                }
            }
        }

        // Refuse if an Item subclass stripped super(...group(G)...) but had zero tracked instantiations
        for ((clsFqn, origin) in itemSubclassOrigin) {
            if (clsFqn !in trackedItemSubclasses) {
                refusals.add(
                    RuleRefusal(
                        RULE_ID,
                        origin.first,
                        origin.second,
                        "[NON_LOSSLESS_FEATURE] Item subclass '$clsFqn' declared Item.Settings.group(...) in super(...) but no instantiation was found to track."
                    )
                )
            }
        }

        if (needsBridge) {
            val relPath = (if (basePkg.isEmpty()) "" else basePkg.replace('.', '/') + "/") + "$BRIDGE_SIMPLE.java"
            sdk.recordGeneratedJava(
                root,
                Fabric1192SdkContext.GeneratedJava(
                    relPath = relPath,
                    source = generateBridgeSource(basePkg),
                    description = "Generate Fabric 1.20.1 ItemGroup/ItemGroupEvents bridge for migrated FabricItemGroupBuilder & Item.Settings.group(...) calls",
                    ruleId = RULE_ID,
                )
            )
        }
    }

    private data class BuilderChain(val idExpr: String, val iconExpr: String?, val appendItemsExpr: String?)

    private fun extractBuilderChain(buildCall: MethodCallExpr, resolver: Fabric1192AstResolver): BuilderChain? {
        var cur: Expression? = buildCall.scope.orElse(null)
        var iconExpr: String? = null
        var appendItemsExpr: String? = null
        while (cur is MethodCallExpr) {
            when (cur.nameAsString) {
                "icon" -> if (cur.arguments.size == 1) iconExpr = cur.arguments[0].toString() else return null
                "appendItems" -> if (cur.arguments.size == 1) appendItemsExpr = cur.arguments[0].toString() else return null
                "create" -> {
                    val scope = cur.scope.orElse(null) ?: return null
                    if (resolver.resolveStaticTypeExpr(scope)?.replace('$', '.') == ITEM_GROUP_BUILDER_FQN && cur.arguments.size == 1) {
                        return BuilderChain(cur.arguments[0].toString(), iconExpr, appendItemsExpr)
                    }
                    return null
                }
                else -> return null
            }
            cur = cur.scope.orElse(null)
        }
        return null
    }

    private fun isSettingsCall(call: MethodCallExpr, resolver: Fabric1192AstResolver): Boolean {
        val scope = call.scope.orElse(null) ?: return false
        val t = resolver.resolveExprType(scope)?.replace('$', '.')
        if (t != null && resolver.isSubtypeOrEqual(t, SETTINGS_TYPES)) return true
        // Also walk chained builder calls on `new Item.Settings()` / `new FabricItemSettings()`
        var cur: Expression? = scope
        while (cur is MethodCallExpr) cur = cur.scope.orElse(null)
        if (cur is ObjectCreationExpr) {
            val ot = resolver.resolveTypeFqn(cur.type)?.replace('$', '.')
            if (ot != null && resolver.isSubtypeOrEqual(ot, SETTINGS_TYPES)) return true
        }
        return false
    }

    private fun findInlineSettingsGroupCall(expr: Expression, resolver: Fabric1192AstResolver): MethodCallExpr? {
        var cur: Expression? = expr
        while (cur is MethodCallExpr) {
            if (cur.nameAsString == "group" && cur.arguments.size == 1 && isSettingsCall(cur, resolver)) {
                return cur
            }
            cur = cur.scope.orElse(null)
        }
        return null
    }

    private fun findEnclosingItemRegistration(call: MethodCallExpr, resolver: Fabric1192AstResolver): MethodCallExpr? {
        var cur = call.parentNode.orElse(null)
        while (cur != null) {
            if (cur is MethodCallExpr && cur.nameAsString == "register" && cur.arguments.size == 3) {
                val scope = cur.scope.orElse(null)
                val owner = scope?.let { resolver.resolveStaticTypeExpr(it)?.replace('$', '.') }
                if (owner == "net.minecraft.util.registry.Registry" || owner == "net.minecraft.registry.Registry") {
                    val regArg = cur.arguments[0].toString()
                    if (regArg.endsWith(".ITEM")) return cur
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun qualifyGroupExpr(expr: Expression, resolver: Fabric1192AstResolver): String {
        if (expr is FieldAccessExpr) {
            val owner = resolver.resolveStaticTypeExpr(expr.scope)?.replace('$', '.')
            if (owner != null) {
                if (owner == "net.minecraft.item.ItemGroup") {
                    val mapped = VANILLA_ITEM_GROUP_RENAMES[expr.nameAsString]
                    if (mapped != null) return "net.minecraft.item.ItemGroups.$mapped"
                }
                return "$owner.${expr.nameAsString}"
            }
        }
        return expr.toString()
    }

    private fun bridgeName(
        resolver: Fabric1192AstResolver,
        anchor: com.github.javaparser.ast.Node,
        bridgeFqn: String,
        importsToAdd: MutableSet<String>,
    ): String {
        val pkg = bridgeFqn.substringBeforeLast('.', "")
        val cuPkg = anchor.findCompilationUnit().flatMap { it.packageDeclaration }.map { it.nameAsString }.orElse("")
        return if (pkg == cuPkg) {
            BRIDGE_SIMPLE
        } else if (resolver.isSimpleNameSafeAt(anchor, BRIDGE_SIMPLE, bridgeFqn, willImportTarget = true)) {
            importsToAdd.add(bridgeFqn)
            BRIDGE_SIMPLE
        } else {
            bridgeFqn
        }
    }

    private fun discoverBasePackage(parsed: Map<Path, CompilationUnit>): String {
        val pkgs = parsed.values.mapNotNull { cu -> cu.packageDeclaration.map { it.nameAsString }.orElse(null) }
        if (pkgs.isEmpty()) return "com.modporter.generated"
        return pkgs.minByOrNull { it.length } ?: "com.modporter.generated"
    }

    private fun generateBridgeSource(pkg: String): String {
        val pkgDecl = if (pkg.isEmpty()) "" else "package $pkg;\n\n"
        return """
            ${pkgDecl}import java.util.ArrayList;
            import java.util.Collections;
            import java.util.IdentityHashMap;
            import java.util.List;
            import java.util.Map;
            import java.util.function.BiConsumer;
            import java.util.function.Consumer;
            import java.util.function.Supplier;
            import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
            import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
            import net.minecraft.item.Item;
            import net.minecraft.item.ItemGroup;
            import net.minecraft.item.ItemStack;
            import net.minecraft.registry.Registries;
            import net.minecraft.registry.Registry;
            import net.minecraft.registry.RegistryKey;
            import net.minecraft.registry.RegistryKeys;
            import net.minecraft.text.Text;
            import net.minecraft.util.Identifier;

            public final class $BRIDGE_SIMPLE {
                private static final Map<ItemGroup, RegistryKey<ItemGroup>> GROUP_KEYS =
                    Collections.synchronizedMap(new IdentityHashMap<>());

                private $BRIDGE_SIMPLE() {}

                public static ItemGroup build(Identifier id, Supplier<ItemStack> iconSupplier) {
                    RegistryKey<ItemGroup> key = RegistryKey.of(RegistryKeys.ITEM_GROUP, id);
                    ItemGroup group = FabricItemGroup.builder()
                        .displayName(Text.translatable("itemGroup." + id.getNamespace() + "." + id.getPath()))
                        .icon(iconSupplier)
                        .build();
                    Registry.register(Registries.ITEM_GROUP, key, group);
                    GROUP_KEYS.put(group, key);
                    return group;
                }

                public static ItemGroup build(Identifier id, Supplier<ItemStack> iconSupplier, Consumer<List<ItemStack>> appender) {
                    RegistryKey<ItemGroup> key = RegistryKey.of(RegistryKeys.ITEM_GROUP, id);
                    ItemGroup group = FabricItemGroup.builder()
                        .displayName(Text.translatable("itemGroup." + id.getNamespace() + "." + id.getPath()))
                        .icon(iconSupplier)
                        .entries((displayContext, entries) -> {
                            List<ItemStack> stacks = new ArrayList<>();
                            appender.accept(stacks);
                            for (ItemStack stack : stacks) {
                                entries.add(stack);
                            }
                        })
                        .build();
                    Registry.register(Registries.ITEM_GROUP, key, group);
                    GROUP_KEYS.put(group, key);
                    return group;
                }

                public static ItemGroup build(Identifier id, Supplier<ItemStack> iconSupplier, BiConsumer<List<ItemStack>, ItemGroup> appender) {
                    RegistryKey<ItemGroup> key = RegistryKey.of(RegistryKeys.ITEM_GROUP, id);
                    final ItemGroup[] holder = new ItemGroup[1];
                    ItemGroup group = FabricItemGroup.builder()
                        .displayName(Text.translatable("itemGroup." + id.getNamespace() + "." + id.getPath()))
                        .icon(iconSupplier)
                        .entries((displayContext, entries) -> {
                            List<ItemStack> stacks = new ArrayList<>();
                            appender.accept(stacks, holder[0]);
                            for (ItemStack stack : stacks) {
                                entries.add(stack);
                            }
                        })
                        .build();
                    holder[0] = group;
                    Registry.register(Registries.ITEM_GROUP, key, group);
                    GROUP_KEYS.put(group, key);
                    return group;
                }

                public static <T extends Item> T track(ItemGroup group, T item) {
                    RegistryKey<ItemGroup> key = GROUP_KEYS.get(group);
                    if (key != null) {
                        ItemGroupEvents.modifyEntriesEvent(key).register(entries -> entries.add(item));
                    }
                    return item;
                }

                public static <T extends Item> T track(RegistryKey<ItemGroup> key, T item) {
                    if (key != null) {
                        ItemGroupEvents.modifyEntriesEvent(key).register(entries -> entries.add(item));
                    }
                    return item;
                }
            }
        """.trimIndent() + "\n"
    }
}
