package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import com.modporter.mapping.TargetMembers
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Project-wide NeoForge 1.21 API contract migrations for entities, projectiles, equipables,
 * hoppers, tooltips, advancements, item data components, falling blocks, spawn placements,
 * onboarding screens, and LevelRenderer mixins.
 */
internal object LegacyApiContracts121 {
    const val RULE_ID = "struct-legacy-api-contracts-121"

    private data class ParsedFile(
        val file: Path,
        var source: String,
        var cu: CompilationUnit
    )

    private data class TextEdit(
        val start: Int,
        val end: Int,
        val replacement: String
    )

    private data class SpawnPlacementListenerAddition(
        val setupMethodOwner: String,
        val setupMethodName: String,
        val listenerMethodName: String
    )

    fun migrate(
        pass: StructuralRefactorPass,
        projectDir: Path,
        compatPackageSupplier: () -> String,
        dryRun: Boolean
    ): List<Change> {
        val sourceRoot = projectDir.resolve("src/main/java")
        if (!sourceRoot.isDirectory()) return emptyList()
        val files = JavaSourceText.walkJavaSourceRoots(sourceRoot).use { paths ->
            paths.filter { it.extension == "java" }
                .filter { !it.toString().replace('\\', '/').contains("/com/modporter/generated/") }
                .sorted()
                .toList()
        }
        if (files.isEmpty()) return emptyList()

        val parsedFiles = files.mapNotNull { parseFile(it) }.toMutableList()
        if (parsedFiles.isEmpty()) return emptyList()

        val originalByFile = parsedFiles.associate { it.file to it.source }
        val facts = ProjectValueFacts.collect(pass, files)
        val changes = mutableListOf<Change>()
        val probePackage = "com.modporter.generated.__api121_probe__"
        var needsInventoryHookHelper = false
        val pendingSpawnListeners = mutableListOf<SpawnPlacementListenerAddition>()

        for (pf in parsedFiles) {
            val (updated, usedHook, spawnListener) = migrateSingleFile(pf, facts, probePackage)
            if (usedHook) needsInventoryHookHelper = true
            if (spawnListener != null) pendingSpawnListeners.add(spawnListener)
            if (updated != pf.source) {
                reparse(pf, updated)
            }
        }

        if (pendingSpawnListeners.isNotEmpty()) {
            wireSpawnPlacementListeners(parsedFiles, pendingSpawnListeners)
        }

        val compatPackage = if (needsInventoryHookHelper) compatPackageSupplier() else null
        for (pf in parsedFiles) {
            var finalSource = pf.source
            if (compatPackage != null && finalSource.contains(probePackage)) {
                finalSource = finalSource.replace(probePackage, compatPackage)
            }
            val orig = originalByFile[pf.file] ?: continue
            if (finalSource == orig) continue
            if (!dryRun) {
                pf.file.writeText(finalSource)
            }
            changes += Change(
                file = pf.file,
                line = 1,
                description = "Align entity, hopper, equipable, item tag, spawn placement, client onboarding, and LevelRenderer contracts with NeoForge 1.21",
                before = orig.lineSequence().firstOrNull().orEmpty(),
                after = finalSource.lineSequence().firstOrNull().orEmpty(),
                confidence = Confidence.HIGH,
                ruleId = RULE_ID
            )
        }

        if (compatPackage != null) {
            val helperPath = sourceRoot.resolve(compatPackage.replace('.', '/'))
                .resolve("LegacyInventoryCodeHooks.java")
            val helperCode = legacyInventoryHookHelperSource(compatPackage)
            val existing = runCatching { helperPath.readText() }.getOrNull()
            if (existing != helperCode) {
                if (!dryRun) {
                    helperPath.parent.createDirectories()
                    helperPath.writeText(helperCode)
                }
                changes += Change(
                    file = helperPath,
                    line = 1,
                    description = "Generate LegacyInventoryCodeHooks capability-backed hopper lookup helper",
                    before = "",
                    after = "LegacyInventoryCodeHooks",
                    confidence = Confidence.HIGH,
                    ruleId = RULE_ID
                )
            }
        }

        return changes
    }

    private data class FileMigrationOutcome(
        val source: String,
        val usedInventoryHookHelper: Boolean,
        val spawnListener: SpawnPlacementListenerAddition?
    )

    private fun migrateSingleFile(
        pf: ParsedFile,
        facts: ProjectValueFacts,
        helperPackage: String
    ): FileMigrationOutcome {
        var current = pf.source
        var cu = pf.cu
        val addedImports = mutableSetOf<String>()
        var usedHook = false
        var spawnListener: SpawnPlacementListenerAddition? = null

        fun applyRound(edits: List<TextEdit>) {
            val clean = deduplicateNonOverlapping(edits)
            if (clean.isEmpty()) return
            current = applyTextEdits(current, clean)
            parseString(current)?.let { cu = it }
        }

        // Round 1: Simple structural API replacements (disjoint AST expressions/types/annotations)
        run {
            val edits = mutableListOf<TextEdit>()
            val starts = lineStarts(current)
            val primaryType = cu.types.firstOrNull() as? ClassOrInterfaceDeclaration
            val primaryName = primaryType?.nameAsString

            val isProjectileClass = { decl: ClassOrInterfaceDeclaration? ->
                decl != null && inheritsFromAny(
                    fqnOf(decl, cu), cu, facts,
                    setOf(
                        "net.minecraft.world.entity.projectile.ThrowableItemProjectile",
                        "net.minecraft.world.entity.projectile.Fireball"
                    )
                )
            }
            val isEntityClass = { decl: ClassOrInterfaceDeclaration? ->
                decl != null && inheritsFromAny(
                    fqnOf(decl, cu), cu, facts,
                    setOf("net.minecraft.world.entity.Entity")
                )
            }
            val declaresOwnLevelField = { decl: ClassOrInterfaceDeclaration? ->
                decl?.fields?.any { f ->
                    f.variables.any { it.nameAsString == "level" }
                } == true
            }
            val isHopperClass = { decl: ClassOrInterfaceDeclaration? ->
                decl != null && inheritsFromAny(
                    fqnOf(decl, cu), cu, facts,
                    setOf("net.minecraft.world.level.block.entity.Hopper")
                )
            }
            val isBlockEntityClass = { decl: ClassOrInterfaceDeclaration? ->
                decl != null && inheritsFromAny(
                    fqnOf(decl, cu), cu, facts,
                    setOf("net.minecraft.world.level.block.entity.BlockEntity")
                )
            }
            val isEquipableClass = { decl: ClassOrInterfaceDeclaration? ->
                decl != null && inheritsFromAny(
                    fqnOf(decl, cu), cu, facts,
                    setOf("net.minecraft.world.item.Equipable")
                )
            }

            // (1) ThrowableItemProjectile.getItemRaw() -> getItem()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getItemRaw" || call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null)
                val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val valid = when {
                    scope == null || scope is ThisExpr -> isProjectileClass(enclosing)
                    else -> {
                        val t = inferExprType(scope, enclosing, cu)
                        t != null && inheritsFromAny(t, cu, facts, setOf(
                            "net.minecraft.world.entity.projectile.ThrowableItemProjectile",
                            "net.minecraft.world.entity.projectile.Fireball"
                        ))
                    }
                }
                if (valid) {
                    addNodeReplacement(edits, starts, call.name, "getItem")
                }
            }

            // (2) Equipable.getEquipSound(): SoundEvent -> Holder<SoundEvent>
            for (method in cu.findAll(MethodDeclaration::class.java)) {
                if (method.nameAsString != "getEquipSound" || method.parameters.isNotEmpty()) continue
                if (simpleTypeName(method.typeAsString) != "SoundEvent") continue
                val enclosing = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (!isEquipableClass(enclosing)) continue
                addNodeReplacement(edits, starts, method.type, "Holder<SoundEvent>")
                addedImports.add("net.minecraft.core.Holder")
                val body = method.body.orElse(null) ?: continue
                for (ret in body.findAll(ReturnStmt::class.java)) {
                    val expr = ret.expression.orElse(null) ?: continue
                    if (expr is NullLiteralExpr) continue
                    val unwrapped = unwrapEnclosed(expr)
                    if (unwrapped is MethodCallExpr &&
                        unwrapped.nameAsString == "value" &&
                        unwrapped.arguments.isEmpty() &&
                        unwrapped.scope.isPresent
                    ) {
                        addNodeReplacement(edits, starts, expr, rawText(current, starts, unwrapped.scope.get()))
                    } else if (!expr.toString().contains("wrapAsHolder")) {
                        addNodeReplacement(
                            edits, starts, expr,
                            "net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.wrapAsHolder(${rawText(current, starts, expr)})"
                        )
                    }
                }
            }

            // (3a) Hopper.isGridAligned() on concrete Hopper subclasses
            for (decl in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (decl.isAbstract || decl.isInterface || decl.isLocalClassDeclaration) continue
                if (!isHopperClass(decl)) continue
                val hasIsGridAligned = decl.methods.any { it.nameAsString == "isGridAligned" && it.parameters.isEmpty() }
                if (!hasIsGridAligned) {
                    val classRange = decl.range.orElse(null)
                    if (classRange != null) {
                        val insertPos = offsetEnd(starts, classRange) - 1
                        if (insertPos in 0..current.length && current[insertPos] == '}') {
                            edits += TextEdit(
                                insertPos,
                                insertPos,
                                "\n    @Override\n    public boolean isGridAligned() {\n        return true;\n    }\n"
                            )
                        }
                    }
                }
            }

            // (3b) Hopper.getSuckShape() -> Shapes.create(getSuckAabb())
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getSuckShape" || call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null)
                val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val valid = when {
                    scope == null || scope is ThisExpr -> isHopperClass(enclosing)
                    else -> {
                        val t = inferExprType(scope, enclosing, cu)
                        t != null && inheritsFromAny(t, cu, facts, setOf("net.minecraft.world.level.block.entity.Hopper"))
                    }
                }
                if (valid) {
                    val aabbCall = if (scope == null) "getSuckAabb()" else "${rawText(current, starts, scope)}.getSuckAabb()"
                    addNodeReplacement(edits, starts, call, "net.minecraft.world.phys.shapes.Shapes.create($aabbCall)")
                }
            }

            // (3c) VanillaInventoryCodeHooks.getItemHandler(...) -> LegacyInventoryCodeHooks.getItemHandler(...)
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "getItemHandler" &&
                    call.arguments.size == 5 &&
                    call.scope.orElse(null)?.toString()?.endsWith("VanillaInventoryCodeHooks") == true
                ) {
                    val scopeNode = call.scope.get()
                    addNodeReplacement(edits, starts, scopeNode, "LegacyInventoryCodeHooks")
                    addedImports.add("$helperPackage.LegacyInventoryCodeHooks")
                    usedHook = true
                }
            }

            // (4) Remove obsolete @Override on createUnSidedHandler() in BlockEntity subclasses
            for (method in cu.findAll(MethodDeclaration::class.java)) {
                if (method.nameAsString != "createUnSidedHandler") continue
                val enclosing = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (!isBlockEntityClass(enclosing)) continue
                val ovAnn = method.annotations.firstOrNull { simpleTypeName(it.nameAsString) == "Override" } ?: continue
                val annRange = ovAnn.range.orElse(null) ?: continue
                val b = offsetBegin(starts, annRange)
                var e = offsetEnd(starts, annRange)
                while (e < current.length && (current[e] == ' ' || current[e] == '\t')) e++
                if (e < current.length && current[e] == '\r') e++
                if (e < current.length && current[e] == '\n') e++
                edits += TextEdit(b, e, "")
            }

            // (5) Entity subclass this.level -> this.level()
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString != "level") continue
                val thisExpr = fa.scope as? ThisExpr ?: continue
                if (thisExpr.typeName.isPresent) continue
                val parent = fa.parentNode.orElse(null)
                if (parent is AssignExpr && parent.target === fa) continue

                var child: Node = fa
                var cur: Node? = fa.parentNode.orElse(null)
                var rewrite = false
                while (cur != null) {
                    if (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent &&
                        cur.anonymousClassBody.get().any { it === child }) {
                        val anonBody = cur.anonymousClassBody.get()
                        val anonDeclaresLevel = anonBody.any { member ->
                            member is FieldDeclaration && member.variables.any { it.nameAsString == "level" }
                        }
                        rewrite = !anonDeclaresLevel && inheritsFromAny(
                            cur.typeAsString, cu, facts,
                            setOf("net.minecraft.world.entity.Entity")
                        )
                        break
                    }
                    if (cur is ClassOrInterfaceDeclaration) {
                        rewrite = isEntityClass(cur) && !declaresOwnLevelField(cur)
                        break
                    }
                    child = cur
                    cur = cur.parentNode.orElse(null)
                }
                if (rewrite) {
                    addNodeReplacement(edits, starts, fa, "this.level()")
                }
            }

            // (6) Direct new FallingBlock(props)
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                if (simpleTypeName(oce.typeAsString) != "FallingBlock" || oce.arguments.size != 1 || oce.anonymousClassBody.isPresent) continue
                addNodeReplacement(
                    edits, starts, oce,
                    "new net.minecraft.world.level.block.ColoredFallingBlock(new net.minecraft.util.ColorRGBA(-16777216), ${rawText(current, starts, oce.arguments[0])})"
                )
            }

            // (7) new BundleTooltip(items, weight)
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                if (simpleTypeName(oce.typeAsString) != "BundleTooltip" || oce.arguments.size != 2) continue
                addNodeReplacement(
                    edits, starts, oce,
                    "new BundleTooltip(new net.minecraft.world.item.component.BundleContents(${rawText(current, starts, oce.arguments[0])}))"
                )
            }

            // (8) AdvancementHolder.getDisplay()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getDisplay" || call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null) ?: continue
                val isAdvHolder = (scope is MethodCallExpr && scope.nameAsString == "getAdvancement") ||
                    inferExprType(scope, call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null), cu)
                        ?.let { simpleTypeName(it) == "AdvancementHolder" } == true
                if (isAdvHolder) {
                    addNodeReplacement(edits, starts, call, "${rawText(current, starts, scope)}.value().display().orElse(null)")
                }
            }

            // (9) Read-only ItemStack.getTag()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getTag" || call.arguments.isNotEmpty()) continue
                val scope = call.scope.orElse(null) ?: continue
                val isStack = (scope is MethodCallExpr && scope.nameAsString == "getItemStack") ||
                    inferExprType(scope, call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null), cu)
                        ?.let { simpleTypeName(it) == "ItemStack" } == true
                if (!isStack) continue
                // Guard against direct mutation of returned CompoundTag local variable
                val vd = call.findAncestor(VariableDeclarator::class.java).orElse(null)
                if (vd != null && vd.initializer.orElse(null) === call) {
                    val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val tagVar = vd.nameAsString
                    val hasMutation = enclosingMethod?.findAll(MethodCallExpr::class.java)?.any { mc ->
                        mc.scope.orElse(null)?.toString() == tagVar &&
                            (mc.nameAsString.startsWith("put") || mc.nameAsString == "remove" || mc.nameAsString == "merge")
                    } == true
                    if (hasMutation) continue
                }
                addNodeReplacement(
                    edits, starts, call,
                    "${rawText(current, starts, scope)}.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag()"
                )
            }

            // (12) Client Onboarding & QuickPlay 1.21 APIs
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "AccessibilityOnboardingTextWidget") {
                    val parent = t.parentNode.orElse(null)
                    if (parent !is ObjectCreationExpr) {
                        addNodeReplacement(edits, starts, t, "FocusableTextWidget")
                        addedImports.add("net.minecraft.client.gui.components.FocusableTextWidget")
                    }
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val typeSimple = simpleTypeName(oce.typeAsString)
                if (typeSimple == "AccessibilityOnboardingTextWidget" && oce.arguments.size == 3) {
                    val (font, msg, width) = oce.arguments
                    addNodeReplacement(
                        edits, starts, oce,
                        "new FocusableTextWidget(${rawText(current, starts, width)}, ${rawText(current, starts, msg)}, ${rawText(current, starts, font)})"
                    )
                    addedImports.add("net.minecraft.client.gui.components.FocusableTextWidget")
                } else if (typeSimple == "AccessibilityOnboardingScreen" && oce.arguments.size == 1) {
                    val opts = rawText(current, starts, oce.arguments[0])
                    addNodeReplacement(
                        edits, starts, oce,
                        "new AccessibilityOnboardingScreen($opts, () -> net.minecraft.client.Minecraft.getInstance().setScreen(new net.minecraft.client.gui.screens.TitleScreen(true)))"
                    )
                }
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "languageTextAndImage" &&
                    call.arguments.size == 1 &&
                    call.scope.orElse(null)?.toString()?.endsWith("CommonButtons") == true
                ) {
                    addNodeReplacement(edits, starts, call, "CommonButtons.language(150, ${rawText(current, starts, call.arguments[0])}, false)")
                } else if (call.nameAsString == "connect" &&
                    call.arguments.size == 4 &&
                    call.scope.orElse(null)?.toString()?.endsWith("QuickPlay") == true
                ) {
                    val a = call.arguments
                    addNodeReplacement(
                        edits, starts, call,
                        "QuickPlay.connect(${rawText(current, starts, a[0])}, ${rawText(current, starts, a[1])}, ${rawText(current, starts, a[3])})"
                    )
                }
            }

            applyRound(edits)
        }

        // Round 2: ZombieEvent.SummonAidEvent / SpawnPlacements.Type / NaturalSpawner.isSpawnPositionOk
        if (current.contains("SummonAidEvent") || current.contains("SpawnPlacements.Type") || current.contains("NaturalSpawner.isSpawnPositionOk")) {
            val edits = mutableListOf<TextEdit>()
            val starts = lineStarts(current)
            val aidEventVars = mutableSetOf<String>()

            for (vd in cu.findAll(VariableDeclarator::class.java)) {
                if (simpleTypeName(vd.typeAsString) == "SummonAidEvent" &&
                    vd.initializer.orElse(null)?.toString()?.contains("fireZombieSummonAid") == true
                ) {
                    aidEventVars.add(vd.nameAsString)
                    val stmt = vd.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null) removeStatementEdit(edits, starts, current, stmt)
                }
            }

            if (aidEventVars.isNotEmpty()) {
                for (ifStmt in cu.findAll(IfStmt::class.java)) {
                    val condStr = ifStmt.condition.toString()
                    val checksFalse = aidEventVars.any { ev ->
                        condStr.contains("$ev.getResult()") && condStr.contains("TriState.FALSE")
                    }
                    if (checksFalse && ifStmt.elseStmt.isEmpty) {
                        removeStatementEdit(edits, starts, current, ifStmt)
                        continue
                    }
                    val bin = ifStmt.condition as? BinaryExpr
                    if (bin != null && bin.operator == BinaryExpr.Operator.OR) {
                        val leftStr = bin.left.toString()
                        if (aidEventVars.any { ev -> leftStr.contains("$ev.getResult()") && leftStr.contains("TriState.TRUE") }) {
                            addNodeReplacement(edits, starts, bin, rawText(current, starts, bin.right))
                        }
                    }
                }
                for (ce in cu.findAll(ConditionalExpr::class.java)) {
                    val cStr = ce.condition.toString()
                    if (aidEventVars.any { ev -> cStr.contains("$ev.getCustomSummonedAid()") && cStr.contains("TriState.TRUE") }) {
                        addNodeReplacement(edits, starts, ce, rawText(current, starts, ce.elseExpr))
                    }
                }
            }

            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "Type" && t.scope.orElse(null)?.toString() == "SpawnPlacements") {
                    addNodeReplacement(edits, starts, t, "SpawnPlacementType")
                    addedImports.add("net.minecraft.world.entity.SpawnPlacementType")
                }
            }

            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "isSpawnPositionOk" &&
                    call.arguments.size == 4 &&
                    call.scope.orElse(null)?.toString()?.endsWith("NaturalSpawner") == true
                ) {
                    val a = call.arguments
                    addNodeReplacement(
                        edits, starts, call,
                        "SpawnPlacements.isSpawnPositionOk(${rawText(current, starts, a[3])}, ${rawText(current, starts, a[1])}, ${rawText(current, starts, a[2])})"
                    )
                }
            }

            applyRound(edits)
        }

        // Round 3: SpawnPlacements.register(...) in FMLCommonSetupEvent
        if (current.contains("FMLCommonSetupEvent") && current.contains("SpawnPlacements.register(")) {
            val edits = mutableListOf<TextEdit>()
            val starts = lineStarts(current)
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val primaryType = cu.types.firstOrNull() as? ClassOrInterfaceDeclaration
            val ownerSimple = primaryType?.nameAsString
            val ownerFqn = if (pkg.isNotEmpty() && ownerSimple != null) "$pkg.$ownerSimple" else ownerSimple

            for (method in cu.findAll(MethodDeclaration::class.java)) {
                val isSetup = method.parameters.any { simpleTypeName(it.typeAsString) == "FMLCommonSetupEvent" }
                if (!isSetup || ownerFqn == null) continue
                val body = method.body.orElse(null) ?: continue
                val registerBodies = mutableListOf<String>()
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "register" || call.arguments.size != 4) continue
                    if (call.scope.orElse(null)?.toString() != "SpawnPlacements") continue
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                    val a = call.arguments
                    registerBodies.add(
                        "        event.register(${rawText(current, starts, a[0])}, ${rawText(current, starts, a[1])}, ${rawText(current, starts, a[2])}, ${rawText(current, starts, a[3])}, net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent.Operation.REPLACE);"
                    )
                    removeStatementEdit(edits, starts, current, stmt)
                }
                if (registerBodies.isNotEmpty() && primaryType != null) {
                    val classRange = primaryType.range.orElse(null)
                    if (classRange != null) {
                        val insertPos = offsetEnd(starts, classRange) - 1
                        val existingMethod = primaryType.methods.any { it.nameAsString == "modporter\$registerSpawnPlacements" }
                        if (!existingMethod && insertPos in 0..current.length && current[insertPos] == '}') {
                            val methodText = "\n    public static void modporter\$registerSpawnPlacements(net.neoforged.neoforge.event.entity.RegisterSpawnPlacementsEvent event) {\n" +
                                registerBodies.joinToString("\n") + "\n    }\n"
                            edits += TextEdit(insertPos, insertPos, methodText)
                            spawnListener = SpawnPlacementListenerAddition(
                                setupMethodOwner = ownerFqn,
                                setupMethodName = method.nameAsString,
                                listenerMethodName = "modporter\$registerSpawnPlacements"
                            )
                        }
                    }
                }
            }

            applyRound(edits)
        }

        // Round 4: @Mixin(LevelRenderer.class) 1.21 signatures
        if (current.contains("@Mixin(LevelRenderer.class)")) {
            val edits = mutableListOf<TextEdit>()
            val starts = lineStarts(current)

            for (method in cu.findAll(MethodDeclaration::class.java)) {
                val hasShadow = method.annotations.any { it.nameAsString == "Shadow" }
                if (hasShadow && method.nameAsString == "buildClouds" && method.parameters.isNotEmpty()) {
                    val p0 = method.parameters[0]
                    if (simpleTypeName(p0.typeAsString) == "BufferBuilder") {
                        addNodeReplacement(edits, starts, p0.type, "Tesselator")
                    }
                }
            }

            for (vd in cu.findAll(VariableDeclarator::class.java)) {
                if (simpleTypeName(vd.typeAsString) != "BufferBuilder") continue
                val initText = vd.initializer.orElse(null)?.toString()?.trim() ?: continue
                if (initText != "Tesselator.getInstance().getBuilder()") continue
                val enclosing = vd.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val vName = vd.nameAsString
                val buildCalls = enclosing.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString == "buildClouds" && it.arguments.firstOrNull()?.toString() == vName }
                val totalUses = enclosing.findAll(NameExpr::class.java).count { it.nameAsString == vName }
                if (buildCalls.isNotEmpty() && totalUses == buildCalls.size) {
                    vd.findAncestor(ExpressionStmt::class.java).orElse(null)?.let {
                        removeStatementEdit(edits, starts, current, it)
                    }
                    for (bc in buildCalls) {
                        addNodeReplacement(edits, starts, bc.arguments[0], "Tesselator.getInstance()")
                    }
                }
            }

            for (method in cu.findAll(MethodDeclaration::class.java)) {
                val injectAnn = method.annotations.firstOrNull { it.nameAsString == "Inject" } ?: continue
                val annStr = injectAnn.toString()
                val body = method.body.orElse(null) ?: continue
                if (annStr.contains("\"renderSky\"") && method.parameters.size == 7) {
                    val p0 = method.parameters[0]
                    val p1 = method.parameters[1]
                    if (simpleTypeName(p0.typeAsString) == "PoseStack" && simpleTypeName(p1.typeAsString) == "Matrix4f") {
                        val poseName = p0.nameAsString
                        val projName = p1.nameAsString
                        addNodeReplacement(edits, starts, p0, "Matrix4f modporter\$frustumMatrix")
                        val openBrace = body.range.orElse(null)?.let { offsetBegin(starts, it) }
                        if (openBrace != null) {
                            edits += TextEdit(
                                openBrace + 1,
                                openBrace + 1,
                                "\n        PoseStack $poseName = new PoseStack();\n        $poseName.mulPose(modporter\$frustumMatrix);"
                            )
                        }
                        for (call in body.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString == "renderSky" &&
                                call.arguments.size == 8 &&
                                call.arguments[3].toString() == poseName &&
                                call.arguments[5].toString() == projName
                            ) {
                                addNodeReplacement(edits, starts, call.arguments[3], "modporter\$frustumMatrix")
                            }
                        }
                    }
                } else if (annStr.contains("\"renderClouds\"") && method.parameters.size == 7) {
                    val p0 = method.parameters[0]
                    val p1 = method.parameters[1]
                    if (simpleTypeName(p0.typeAsString) == "PoseStack" && simpleTypeName(p1.typeAsString) == "Matrix4f") {
                        val p1Range = p1.range.orElse(null)
                        val projName = p1.nameAsString
                        if (p1Range != null) {
                            val p1Start = offsetBegin(starts, p1Range)
                            edits += TextEdit(p1Start, p1Start, "Matrix4f modporter\$frustumMatrix, ")
                        }
                        for (call in body.findAll(MethodCallExpr::class.java)) {
                            if (call.nameAsString == "renderClouds" &&
                                call.arguments.size == 8 &&
                                call.arguments[7].toString() == projName
                            ) {
                                val arg7Range = call.arguments[7].range.orElse(null)
                                if (arg7Range != null) {
                                    val arg7Start = offsetBegin(starts, arg7Range)
                                    edits += TextEdit(arg7Start, arg7Start, "modporter\$frustumMatrix, ")
                                }
                            }
                        }
                    }
                }
            }

            applyRound(edits)
        }

        // Cleanup unused VanillaInventoryCodeHooks import if we rewrote all calls
        if (usedHook && !JavaSourceText.maskCommentsAndLiterals(current).contains("VanillaInventoryCodeHooks")) {
            current = JavaSourceText.removeImport(current, "net.neoforged.neoforge.items.VanillaInventoryCodeHooks")
        }

        for (imp in addedImports) {
            current = JavaSourceText.addImport(current, imp)
        }
        return FileMigrationOutcome(current, usedHook, spawnListener)
    }

    private fun wireSpawnPlacementListeners(
        parsedFiles: List<ParsedFile>,
        listeners: List<SpawnPlacementListenerAddition>
    ) {
        val byMethod = listeners.associateBy { it.setupMethodName }
        for (pf in parsedFiles) {
            val masked = JavaSourceText.maskCommentsAndLiterals(pf.source)
            if (!masked.contains("addListener(")) continue
            var updated = pf.source
            var changed = false
            for ((_, addition) in byMethod) {
                val simpleOwner = simpleTypeName(addition.setupMethodOwner)
                val targetLine = Regex(
                    """(?m)^([ \t]*)([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*)\.addListener\s*\(\s*((?:${Regex.escape(addition.setupMethodOwner)}|${Regex.escape(simpleOwner)}|this))\s*::\s*${Regex.escape(addition.setupMethodName)}\s*\)\s*;"""
                ).find(updated) ?: continue
                val indent = targetLine.groupValues[1]
                val busExpr = targetLine.groupValues[2]
                val ownerRef = targetLine.groupValues[3]
                val listenerCall = "$busExpr.addListener($ownerRef::${addition.listenerMethodName});"
                if (!updated.contains(listenerCall)) {
                    val insertAt = targetLine.range.last + 1
                    updated = updated.substring(0, insertAt) + "\n$indent$listenerCall" + updated.substring(insertAt)
                    changed = true
                }
            }
            if (changed && updated != pf.source) {
                reparse(pf, updated)
            }
        }
    }

    private fun inferExprType(expr: Expression, enclosingDecl: ClassOrInterfaceDeclaration?, cu: CompilationUnit): String? {
        val unwrapped = unwrapEnclosed(expr)
        when (unwrapped) {
            is ThisExpr -> return enclosingDecl?.let { fqnOf(it, cu) }
            is CastExpr -> return unwrapped.typeAsString
            is ObjectCreationExpr -> return unwrapped.typeAsString
            is NameExpr -> {
                val name = unwrapped.nameAsString
                var cur: Node? = unwrapped.parentNode.orElse(null)
                while (cur != null) {
                    if (cur is MethodDeclaration) {
                        cur.parameters.firstOrNull { it.nameAsString == name }?.let { return it.typeAsString }
                        cur.findAll(VariableDeclarator::class.java)
                            .firstOrNull { it.nameAsString == name && it.range.map { r -> r.isBefore(unwrapped.range.get().begin) }.orElse(true) }
                            ?.let { return it.typeAsString }
                        break
                    }
                    cur = cur.parentNode.orElse(null)
                }
                if (enclosingDecl != null) {
                    for (field in enclosingDecl.fields) {
                        if (field.variables.any { it.nameAsString == name }) return field.elementType.asString()
                    }
                }
                return null
            }
            else -> return null
        }
    }

    private fun fqnOf(decl: ClassOrInterfaceDeclaration, cu: CompilationUnit): String {
        val parts = mutableListOf(decl.nameAsString)
        var parent: Node? = decl.parentNode.orElse(null)
        while (parent != null) {
            if (parent is ClassOrInterfaceDeclaration) {
                parts.add(0, parent.nameAsString)
            }
            parent = parent.parentNode.orElse(null)
        }
        val nested = parts.joinToString(".")
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        return if (pkg.isNotEmpty()) "$pkg.$nested" else nested
    }

    private fun rawText(source: String, starts: IntArray, node: Node): String {
        val r = node.range.orElse(null) ?: return node.toString()
        val b = offsetBegin(starts, r)
        val e = offsetEnd(starts, r)
        return if (b in 0..e && e <= source.length) source.substring(b, e) else node.toString()
    }

    private fun inheritsFromAny(
        typeName: String,
        cu: CompilationUnit,
        facts: ProjectValueFacts,
        targets: Set<String>
    ): Boolean {
        val raw = typeName.substringBefore('<').trim()
        if (raw.isEmpty()) return false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val queue = ArrayDeque<String>()
        val seen = mutableSetOf<String>()
        queue.add(raw)

        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            if (cur in targets) return true

            if ('.' in cur) {
                if (TargetMembers.hasClass(cur) && targets.any { cur == it || TargetMembers.inheritsFrom(cur, it) }) {
                    return true
                }
                facts.parents[cur]?.let { queue.add(it.substringBefore('<').trim()) }
                facts.interfaces[cur]?.forEach { queue.add(it.substringBefore('<').trim()) }
            } else {
                facts.parents[cur]?.let { queue.add(it.substringBefore('<').trim()) }
                facts.interfaces[cur]?.forEach { queue.add(it.substringBefore('<').trim()) }
                val candidates = buildList {
                    cu.imports
                        .filter { !it.isAsterisk && !it.isStatic && it.nameAsString.substringAfterLast('.') == cur }
                        .forEach { add(it.nameAsString) }
                    if (pkg.isNotEmpty()) add("$pkg.$cur")
                    cu.imports
                        .filter { it.isAsterisk && !it.isStatic }
                        .forEach { add("${it.nameAsString}.$cur") }
                }
                var resolvedAny = false
                for (fqn in candidates) {
                    if (fqn in targets) return true
                    if (fqn in facts.parents || fqn in facts.interfaces || fqn in facts.types) {
                        queue.add(fqn)
                        resolvedAny = true
                    }
                    if (TargetMembers.hasClass(fqn)) {
                        if (targets.any { fqn == it || TargetMembers.inheritsFrom(fqn, it) }) return true
                        resolvedAny = true
                    }
                }
                if (!resolvedAny) {
                    for (fqn in TargetMembers.classesNamed(cur)) {
                        if (TargetMembers.hasClass(fqn) && targets.any { fqn == it || TargetMembers.inheritsFrom(fqn, it) }) {
                            return true
                        }
                    }
                }
            }
        }
        return false
    }

    private fun newParser(): JavaParser = JavaParser(
        ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setTabSize(1)
    )

    private fun parseString(source: String): CompilationUnit? =
        runCatching { newParser().parse(source) }.getOrNull()?.result?.orElse(null)

    private fun parseFile(file: Path): ParsedFile? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val cu = parseString(text) ?: return null
        return ParsedFile(file, text, cu)
    }

    private fun reparse(pf: ParsedFile, updated: String) {
        pf.source = updated
        parseString(updated)?.let { pf.cu = it }
    }

    private fun removeStatementEdit(
        edits: MutableList<TextEdit>,
        starts: IntArray,
        source: String,
        stmt: Node
    ) {
        val r = stmt.range.orElse(null) ?: return
        var start = offsetBegin(starts, r)
        while (start > 0 && (source[start - 1] == ' ' || source[start - 1] == '\t')) start--
        var end = offsetEnd(starts, r)
        if (end < source.length && source[end] == '\r') end++
        if (end < source.length && source[end] == '\n') end++
        edits += TextEdit(start, end, "")
    }

    private fun simpleTypeName(raw: String): String =
        raw.substringBefore('<').substringAfterLast('.').trim()

    private fun unwrapEnclosed(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        return cur
    }

    private fun lineStarts(source: String): IntArray {
        val starts = mutableListOf(0)
        for (i in source.indices) {
            if (source[i] == '\n') starts.add(i + 1)
        }
        return starts.toIntArray()
    }

    private fun offsetBegin(starts: IntArray, range: Range): Int =
        starts[range.begin.line - 1] + range.begin.column - 1

    private fun offsetEnd(starts: IntArray, range: Range): Int =
        starts[range.end.line - 1] + range.end.column

    private fun addNodeReplacement(
        edits: MutableList<TextEdit>,
        starts: IntArray,
        node: Node,
        replacement: String
    ) {
        val range = node.range.orElse(null) ?: return
        edits += TextEdit(offsetBegin(starts, range), offsetEnd(starts, range), replacement)
    }

    private fun deduplicateNonOverlapping(edits: List<TextEdit>): List<TextEdit> {
        val sorted = edits.sortedWith(compareBy<TextEdit> { it.start }.thenByDescending { it.end })
        val kept = mutableListOf<TextEdit>()
        var lastEnd = -1
        for (edit in sorted) {
            if (edit.start >= lastEnd) {
                kept.add(edit)
                lastEnd = edit.end
            }
        }
        return kept
    }

    private fun applyTextEdits(source: String, edits: List<TextEdit>): String {
        val sorted = edits.sortedWith(compareByDescending<TextEdit> { it.start }.thenByDescending { it.end })
        val sb = StringBuilder(source)
        for (edit in sorted) {
            sb.replace(edit.start, edit.end, edit.replacement)
        }
        return sb.toString()
    }

    private fun legacyInventoryHookHelperSource(compatPackage: String): String = """
        package $compatPackage;

        import java.util.Collections;
        import java.util.List;
        import java.util.Optional;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Direction;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.EntitySelector;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.phys.AABB;
        import net.neoforged.neoforge.capabilities.Capabilities;
        import net.neoforged.neoforge.items.IItemHandler;
        import org.apache.commons.lang3.tuple.ImmutablePair;
        import org.apache.commons.lang3.tuple.Pair;

        /** Capability-backed item handler lookup matching Forge 1.20.1 VanillaInventoryCodeHooks.getItemHandler. */
        public final class LegacyInventoryCodeHooks {
            private LegacyInventoryCodeHooks() {
            }

            public static Optional<Pair<IItemHandler, Object>> getItemHandler(
                    Level level, double x, double y, double z, final Direction side) {
                BlockPos blockpos = BlockPos.containing(x, y, z);
                BlockState state = level.getBlockState(blockpos);
                BlockEntity blockEntity = state.hasBlockEntity() ? level.getBlockEntity(blockpos) : null;

                IItemHandler blockCap = level.getCapability(Capabilities.ItemHandler.BLOCK, blockpos, state, blockEntity, side);
                if (blockCap != null) {
                    return Optional.of(ImmutablePair.of(blockCap, blockEntity));
                }

                List<Entity> list = level.getEntities((Entity) null, new AABB(x - 0.5D, y - 0.5D, z - 0.5D, x + 0.5D, y + 0.5D, z + 0.5D), EntitySelector.ENTITY_STILL_ALIVE);
                if (!list.isEmpty()) {
                    Collections.shuffle(list);
                    for (Entity entity : list) {
                        IItemHandler entityCap = entity.getCapability(Capabilities.ItemHandler.ENTITY_AUTOMATION, side);
                        if (entityCap != null) {
                            return Optional.of(ImmutablePair.of(entityCap, entity));
                        }
                    }
                }
                return Optional.empty();
            }
        }
    """.trimIndent() + "\n"
}
