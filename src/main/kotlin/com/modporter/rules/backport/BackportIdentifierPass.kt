package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Canonical first-hop Java token edits, not similarly named user types or string literals. */
internal class BackportIdentifierPass : Pass {
    override val name = "Backport proven native Java types and member tokens"
    override val order = 5
    override val migratesBuildRoot = true
    private val pkg = "net.minecraft.resources"
    private val old = "$pkg.Identifier"
    private val replacement = "$pkg.ResourceLocation"
    private val parser = JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))

    private data class Projection(val file: Path, val before: String, val after: String, val description: String)

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun screenOwnership(project: Path): Map<Path, com.github.javaparser.ast.CompilationUnit> {
        val paths = Files.walk(project).use { all ->
            all.filter { path ->
                if (path == project) return@filter false
                val parts = project.relativize(path).map { it.toString() }
                path.fileName.toString().endsWith(".java") &&
                    parts.indices.any { parts[it] == "src" && parts.getOrNull(it + 2) == "java" } &&
                    parts.none { it in setOf(".git", ".gradle", "build", "out", "run") }
            }.limit(4097L).toList()
        }
        require(paths.size <= 4096) { "Unbounded screen source ownership" }
        return paths.associateWith { file ->
            require(!Files.isSymbolicLink(file) && Files.isRegularFile(file) && Files.size(file) <= 1_048_576L) {
                "Unbounded or linked screen source ownership"
            }
            val result = parser.parse(NeoBackportUnnamedLambda.lower(file.readText()))
            require(result.isSuccessful) {
                "Cannot establish screen callback ownership with unparsed source: ${project.relativize(file)}"
            }
            result.result.orElseThrow()
        }
    }

    private fun certifyScreenDispatch(file: Path, unit: com.github.javaparser.ast.CompilationUnit,
                                      sources: Map<Path, com.github.javaparser.ast.CompilationUnit>,
                                      edited: List<NeoBackportLocalKeyQueries.Edit>,
                                      lineStarts: List<Int>) {
        val pkg = unit.packageDeclaration.orElseThrow().nameAsString
        val nativeScreen = "net.minecraft.client.gui.screens.Screen"
        val nativeKey = "net.minecraft.client.input.KeyEvent"
        val nativeListener = "net.minecraft.client.gui.components.events.GuiEventListener"
        val declarationOffsets = edited.map { it.offset() }.toSet()
        fun sourceOffset(node: Node): Int {
            val pos = node.begin.orElseThrow()
            return lineStarts[pos.line - 1] + pos.column - 1
        }
        val ownerNames = unit.types.filterIsInstance<com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>()
            .filter { declaration -> declaration.getMethodsByName("keyPressed").any { m ->
                m.parameters.size == 1 && sourceOffset(m.getParameter(0)) in declarationOffsets
            } }.map { it.nameAsString }.toSet()
        require(ownerNames.isNotEmpty()) { "No exact projected Screen owner" }
        val qualifiedOwners = ownerNames.map { "$pkg.$it" }.toSet()
        require(sources.values.none { u ->
            u.packageDeclaration.map { it.nameAsString.startsWith("net.minecraft.") }.orElse(false)
        }) { "Project sources declare a native Minecraft package; screen classes cannot be bound" }

        fun resolvesAffectedType(token: String, u: com.github.javaparser.ast.CompilationUnit): Boolean {
            if (token in qualifiedOwners) return true
            if (token !in ownerNames) return false
            val packageName = u.packageDeclaration.map { it.nameAsString }.orElse("")
            val direct = u.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString.substringAfterLast('.') == token }
            // An unrelated explicit import wins for the same simple name. Wildcards cannot prove ambiguity away.
            if (direct.isNotEmpty()) return direct.any { it.nameAsString == "$pkg.$token" }
            if (packageName == pkg) return true
            return u.imports.any { it.isAsterisk && !it.isStatic && it.nameAsString == pkg }
        }
        fun bindsNativeKey(parameter: com.github.javaparser.ast.body.Parameter, u: com.github.javaparser.ast.CompilationUnit): Boolean {
            val token = parameter.typeAsString
            return token == nativeKey || token == "KeyEvent" && u.imports.any { i ->
                !i.isStatic && (i.nameAsString == nativeKey || i.isAsterisk && i.nameAsString == nativeKey.substringBeforeLast('.'))
            }
        }
        for ((candidate, other) in sources) {
            if (candidate == file) continue
            val here = other.packageDeclaration.map { it.nameAsString }.orElse("")
            require(here != pkg || other.types.none { it.nameAsString in setOf("Screen", "Minecraft", "KeyEvent", "Override") }) {
                "Cross-source screen key callback or type binding needs actual classpath ownership"
            }
            val subtypes = other.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
            val derived = subtypes.firstOrNull { declaration ->
                declaration.extendedTypes.any { e -> resolvesAffectedType(e.nameWithScope, other) }
            }
            if (derived != null) {
                val overrides = derived.getMethodsByName("keyPressed").any { m ->
                    m.parameters.size == 1 && bindsNativeKey(m.getParameter(0), other)
                }
                require(!overrides) {
                    "Project Screen subclass ${derived.nameAsString} still overrides native keyPressed(KeyEvent)"
                }
                // Refuse even a currently empty direct inherited surface. An unresolved downstream chain
                // may inherit the old event method or override it without ever calling super in this file.
                throw IllegalArgumentException("Project Screen subclass ${derived.nameAsString} needs resolved key callback inheritance")
            }
            val affectedReceiver = other.findAll(ClassOrInterfaceType::class.java).any { t ->
                resolvesAffectedType(t.nameWithScope, other)
            }
            if (other.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any { call ->
                    call.anonymousClassBody.isPresent && resolvesAffectedType(call.type.nameWithScope, other)
                }) throw IllegalArgumentException("Anonymous project Screen subclass needs resolved key callback inheritance")
            val callsNativeEvent = other.findAll(ClassOrInterfaceType::class.java).any { t ->
                t.nameWithScope == nativeKey || t.nameWithScope == "KeyEvent" && other.imports.any { i ->
                    !i.isStatic && (i.nameAsString == nativeKey || i.isAsterisk && i.nameAsString == nativeKey.substringBeforeLast('.'))
                }
            }
            val indirectNativeReceiver = callsNativeEvent && (
                other.imports.any { i -> !i.isStatic && (i.nameAsString == nativeScreen || i.nameAsString == nativeListener ||
                    i.isAsterisk && i.nameAsString == nativeScreen.substringBeforeLast('.')) } ||
                other.findAll(ClassOrInterfaceType::class.java).any { t ->
                    t.nameWithScope == nativeScreen || t.nameWithScope == nativeListener
                }
            )
            require(!(affectedReceiver || indirectNativeReceiver) || (
                other.findAll(MethodCallExpr::class.java).none { it.nameAsString == "keyPressed" && it.arguments.size == 1 } &&
                other.findAll(MethodReferenceExpr::class.java).none { it.identifier == "keyPressed" }
            )) { "Cross-source screen key callback or type binding needs actual classpath ownership" }
        }
    }

    private fun run(project: Path, apply: Boolean): PassResult {
        val edits = mutableListOf<Projection>()
        val notes = mutableListOf<ReportNote>()
        val errors = mutableListOf<String>()
        // Inspect cross-file ownership only when this narrow client callback actually occurs.
        // A wrapped call/reference elsewhere cannot silently be left using the removed signature.
        val screenUnits by lazy { screenOwnership(project) }
        val clientPayload by lazy { NeoBackportClientPayload(project, screenUnits) }
        Files.walk(project).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val src = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (src == null || parts.take(src).any { it in setOf(".git", ".gradle", "build", "out", "run") }) return@forEach
                try {
                    require(!Files.isSymbolicLink(file)) { "Linked Java input" }
                    val original = file.readText()
                    val before = NeoBackportUnnamedLambda.lower(original)
                    val named = before != original
                    val mayMoveIdentifier = pkg in before && "Identifier" in before
                    val mayMovePredicate = "ItemPredicate" in before &&
                        ("advancements" in before || "criterion" in before)
                    val mayMoveLookup = "BuiltInRegistries" in before && "getValue" in before
                    val mayMoveDirection = "getUnitVec3i" in before || "getApproximateNearest" in before
                    val mayMoveKeys = "InputConstants" in before && ("isKeyDown" in before || "getKey" in before)
                    val mayMoveScreen = "keyPressed" in before && "net.minecraft.client.input.KeyEvent" in before &&
                        "net.minecraft.client.gui.screens.Screen" in before
                    val mayBindAssembly = "assemble" in before && "Override" in before &&
                        ("RecipeWrapper" in before || "CustomRecipe" in before)
                    val mayMoveLight = "GuiLight" in before && "UnbakedModel" in before
                    val mayMoveSpecial = NeoBackportSpecialRecipe.candidate(before)
                    val mayMoveCustomRecipe = "CustomRecipe" in before && "net.minecraft.world.item.crafting." in before
                    val mayMoveToolDurability = "ToolMaterial" in before && "durability" in before
                    val mayMoveArgb = "net.minecraft.util.ARGB" in before && "colorFromFloat" in before
                    val mayVetoBreak = "BreakBlockEvent" in before
                    val maySendClient = "ClientPacketDistributor" in before && "sendToServer" in before
                    val mayMoveOverlay = "sendOverlayMessage" in before && "Player" in before
                    val mayMoveInventory = "getNonEquipmentItems" in before
                    val mayMoveCompound = "getStringOr" in before && ("CompoundTag" in before || "net.minecraft.nbt." in before)
                    val mayReadTagScalar = NeoBackportTagScalar.candidate(before)
                    val mayMatchTags = NeoBackportTagSwitch.candidate(before)
                    val mayReadKeys = NeoBackportTagKeys.candidate(before)
                    val mayAcceptRecipe = NeoBackportRecipeOutputId.candidate(before)
                    val mayReadResourceKey = NeoBackportResourceKey.candidate(before)
                    val mayMoveImport = NeoBackportNativeImports.candidate(before)
                    val mayMoveCompoundChild = "getCompoundOrEmpty" in before &&
                        ("CompoundTag" in before || "ListTag" in before || "net.minecraft.nbt." in before || "CustomData" in before ||
                            "net.minecraft.world.item.component.*" in before)
                    if (!named && !mayMoveIdentifier && !mayMovePredicate && !mayMoveLookup && !mayMoveDirection && !mayMoveKeys &&
                        !mayBindAssembly && !mayMoveLight && !mayVetoBreak && !maySendClient && !mayMoveOverlay && !mayMoveInventory && !mayMoveCompound && !mayMoveCompoundChild && !mayReadTagScalar && !mayMatchTags && !mayReadKeys && !mayReadResourceKey && !mayAcceptRecipe && !mayMoveImport && !mayMoveScreen && !mayMoveSpecial && !mayMoveCustomRecipe && !mayMoveToolDurability && !mayMoveArgb) return@forEach
                    val result = parser.parse(before)
                    require(result.isSuccessful) { "Java parser could not certify the source shape: ${result.problems}" }
                    val unit = result.result.orElseThrow()
                    val direct = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == old }
                    val wildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == pkg }
                    val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
                    val allCalls = unit.findAll(MethodCallExpr::class.java)
                    val allFields = unit.findAll(FieldAccessExpr::class.java)
                    val allRefs = unit.findAll(MethodReferenceExpr::class.java)
                    if (wildcard && direct == null) require(allTypes.none { it.nameWithScope == "Identifier" } &&
                        allCalls.none { it.scope.map { s -> s.toString() == "Identifier" }.orElse(false) } &&
                        allFields.none { it.scope.toString() == "Identifier" } && allRefs.none { it.scope.toString() == "Identifier" }) {
                        "Wildcard Identifier binding requires the resolved source classpath"
                    }
                    val nameCollision = unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
                        unit.findAll(TypeParameter::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
                        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "ResourceLocation" && it.nameAsString != replacement }
                    if (direct != null) require(!nameCollision) { "Conflicting Identifier/ResourceLocation type binding" }
                    val valueShadow = direct != null && unit.findAll(SimpleName::class.java).any {
                        it.asString() in setOf("Identifier", "ResourceLocation") && it.parentNode.orElse(null).let { p ->
                            p is com.github.javaparser.ast.body.VariableDeclarator || p is com.github.javaparser.ast.body.Parameter ||
                                p is com.github.javaparser.ast.body.EnumConstantDeclaration
                        }
                    }
                    val lineStarts = mutableListOf(0)
                    // Keep original CRLF and infer offsets in UTF-16 code units as the Java reader does.
                    for (i in before.indices) if (before[i] == '\n' ||
                        (before[i] == '\r' && before.getOrNull(i + 1) != '\n')) lineStarts += i + 1
                    val offsets = sortedSetOf<Int>()
                    fun appendIdentifierToken(node: Node) {
                        val end = node.range.orElseThrow().end
                        val finish = lineStarts[end.line - 1] + end.column
                        val start = finish - "Identifier".length
                        require(start >= 0 && finish <= before.length && before.substring(start, finish) == "Identifier") {
                            "Identifier token did not match its source position"
                        }
                        offsets += start
                    }
                    fun recordOwner(expr: Expression) {
                        when (expr.toString()) {
                            old -> appendIdentifierToken(expr)
                            "Identifier" -> if (direct != null) {
                                require(!valueShadow) { "Identifier/ResourceLocation can be value names" }
                                appendIdentifierToken(expr)
                            }
                        }
                    }
                    for (type in allTypes) if (type.nameWithScope == old || (direct != null && type.nameWithScope == "Identifier")) appendIdentifierToken(type.name)
                    for (call in allCalls) call.scope.orElse(null)?.let(::recordOwner)
                    for (field in allFields) recordOwner(field.scope)
                    for (ref in allRefs) recordOwner(ref.scope)
                    direct?.name?.let(::appendIdentifierToken)
                    for (declaration in unit.imports.filter { it.isStatic }) {
                        var at: Name? = declaration.name
                        while (at != null) {
                            if (at.asString() == old) { appendIdentifierToken(at); break }
                            at = at.qualifier.orElse(null)
                        }
                    }
                    val resourceKey = if (mayReadResourceKey) {
                        NeoBackportResourceKey.edits(project, file, before, unit, lineStarts) { screenUnits }
                    } else emptyList()
                    val recipeId = if (mayAcceptRecipe) {
                        NeoBackportRecipeOutputId.edits(project, file, before, unit, lineStarts) { screenUnits }
                    } else emptyList()
                    val callbacks = if (recipeId.size == 1 && resourceKey.size == 2 &&
                        "includeRootAdvancement" in before) {
                        NeoBackportRecipeCallbacks.edits(before, unit, lineStarts, resourceKey, recipeId, screenUnits.values)
                    } else emptyList()
                    val nativeImports = if (mayMoveImport) {
                        NeoBackportNativeImports.edits(project, file, before, unit, lineStarts) { screenUnits }
                    } else emptyList()
                    val predicates = if (mayMovePredicate) NeoBackportItemPredicateOwner.edits(before, unit) else emptyList()
                    val stockLookup = if (mayMoveLookup) NeoBackportStockItemLookup.edits(before, unit) else emptyList()
                    val fluid = if (mayMoveLookup && "FLUID" in before)
                        NeoBackportFluidValue.edits(project, file, before, unit, lineStarts, offsets) { screenUnits }
                    else emptyList()
                    val direction = if (mayMoveDirection) NeoBackportDirectionVector.edits(before, unit) +
                        NeoBackportDirectionVector.nearestEdits(before, unit) else emptyList()
                    val keyQuery = if (mayMoveKeys) NeoBackportLocalKeyQueries.edits(before, unit) else emptyList()
                    val screenKey = if (mayMoveScreen) {
                        NeoBackportLocalKeyQueries.screenKeyEdits(before, unit).also { planned ->
                            if (planned.isNotEmpty()) certifyScreenDispatch(file, unit, screenUnits, planned, lineStarts)
                        }
                    } else emptyList()
                    val veto = if (mayVetoBreak && NeoBackportManualBreak.candidate(unit))
                        NeoBackportManualBreak.edits(project, file, before, lineStarts, screenUnits) else emptyList()
                    val sent = if (maySendClient && NeoBackportClientPayload.candidate(unit))
                        clientPayload.edits(file, before, lineStarts) else emptyList()
                    val overlay = if (mayMoveOverlay && NeoBackportPlayerOverlay.candidate(unit))
                        NeoBackportPlayerOverlay.edits(before, unit, lineStarts, screenUnits.values) else emptyList()
                    val inventory = if (mayMoveInventory) NeoBackportMainInventoryList.edits(before, unit) else emptyList()
                    val compound = if (mayMoveCompound) NeoBackportCompoundString.edits(before, unit) else emptyList()
                    val compoundChild = if (mayMoveCompoundChild) NeoBackportCompoundChild.edits(before, unit) else emptyList()
                    val keyViews = if (mayReadKeys) {
                        NeoBackportTagKeys.edits(project, file, before, unit, lineStarts) { screenUnits }
                    } else emptyList()
                    val tagDispatch = if (mayMatchTags) {
                        NeoBackportTagSwitch.edits(project, file, before, unit, lineStarts) { screenUnits }
                    } else emptyList()
                    val scalar = if (mayReadTagScalar) {
                        NeoBackportTagScalar.edits(project, file, before, unit, lineStarts) { screenUnits }
                    } else emptyList()
                    val special = if (mayMoveSpecial) NeoBackportSpecialRecipe.edits(before, unit, lineStarts) {
                        screenUnits.values
                    } else emptyList()
                    val customRecipe = if (mayMoveCustomRecipe) NeoBackportCustomRecipeCategory.edits(before, unit) else emptyList()
                    val assembly = if (mayBindAssembly && NeoBackportAssembly.candidate(unit)) {
                        NeoBackportAssembly.edits(project, file, before, unit, lineStarts, screenUnits, customRecipe.isNotEmpty())
                    } else emptyList()
                    val modelLight = if (mayMoveLight && NeoBackportModelLight.candidate(unit)) {
                        NeoBackportModelLight.edits(project, file, before, unit, lineStarts, screenUnits)
                    } else emptyList()
                    val toolDurability = if (mayMoveToolDurability) NeoBackportToolDurability.edits(before, unit) else emptyList()
                    val argb = if (mayMoveArgb) NeoBackportArgbScalar.edits(before, unit) else emptyList()
                    val tokens = offsets.map { NeoBackportItemPredicateOwner.Edit(it, "Identifier", "ResourceLocation") } +
                        predicates + fluid + resourceKey + recipeId + callbacks + nativeImports + special + customRecipe + scalar + tagDispatch + keyViews + assembly + modelLight + toolDurability + veto + sent + overlay + argb + stockLookup.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        direction.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        keyQuery.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        screenKey.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        inventory.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) } +
                        (compound + compoundChild).map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) }
                    val after = StringBuilder(before).also { b ->
                        var preceding = before.length
                        for (token in tokens.sortedByDescending { it.offset() }) {
                            val end = token.offset() + token.before().length
                            require(token.offset() >= 0 && end <= preceding && before.startsWith(token.before(), token.offset())) {
                                "Java type token drift or overlapping source ownership"
                            }
                            b.replace(token.offset(), end, token.after())
                            preceding = token.offset()
                        }
                    }.toString()
                    if (original != after) {
                        val description = listOfNotNull(
                            "Name only unused lambda parameters for non-preview Java 21; leave expressions, arity and captures intact".takeIf { named },
                            "Retain resource identifier type on 1.21.1".takeIf { offsets.isNotEmpty() },
                            "Relocate exact same-name native imports without touching member uses".takeIf { nativeImports.isNotEmpty() },
                            "Bind anonymous RecipeOutput callbacks without new key construction".takeIf { callbacks.isNotEmpty() },
                            "Project a direct RECIPE key onto the native 1.21.1 output ID".takeIf { recipeId.isNotEmpty() },
                            "Read the native key entry location without changing the carrier".takeIf { resourceKey.isNotEmpty() },
                            "Retain the native ItemPredicate type in its 1.21.1 package".takeIf { predicates.isNotEmpty() },
                            "Bind the native FLUID defaulted value lookup".takeIf { fluid.isNotEmpty() },
                            "Bind the equivalent 1.21.1 ITEM registry key lookup".takeIf { stockLookup.isNotEmpty() },
                            "Use the equivalent native 1.21.1 Direction vector operation".takeIf { direction.isNotEmpty() },
                            "Use the original native 1.21.1 local key query argument carriers".takeIf { keyQuery.isNotEmpty() },
                            "Restore the native 1.21.1 Screen keyPressed argument carriers".takeIf { screenKey.isNotEmpty() },
                            "Preserve direct block-break cancellation before native removal".takeIf { veto.isNotEmpty() },
                            "Preserve one native client payload send on 1.21.1".takeIf { sent.isNotEmpty() },
                            "Route native Player overlays through the 1.21.1 action bar".takeIf { overlay.isNotEmpty() },
                            "Keep the same native 1.21.1 player main inventory list carrier".takeIf { inventory.isNotEmpty() },
                            "Preserve the documented empty default of the native 1.21.1 CompoundTag string getter".takeIf { compound.isNotEmpty() },
                            "Preserve the native 1.21.1 CompoundTag child read and existing CustomData ownership".takeIf { compoundChild.isNotEmpty() },
                            "Rebind direct native compound key iteration".takeIf { keyViews.isNotEmpty() },
                            "Restore the compiler fallback on the open native Tag interface".takeIf { tagDispatch.isNotEmpty() },
                            "Read native scalar tags directly without coercion".takeIf { scalar.isNotEmpty() },
                            "Keep the captured special recipe and explicit category lazy until native save".takeIf { special.isNotEmpty() },
                            "Pass the same stored category to the native 1.21.1 CustomRecipe constructor".takeIf { customRecipe.isNotEmpty() },
                            "Preserve both assemble overloads and bind Override to the native lookup callback".takeIf { assembly.isNotEmpty() },
                            "Keep the bound fluent model API and native GuiLight serialization".takeIf { modelLight.isNotEmpty() },
                            "Read the same native scalar durability from the 1.21.1 common stock tier".takeIf { toolDurability.isNotEmpty() },
                            "Pack native 26.1.2 float ARGB channels with equivalent Java 21 scalar arithmetic".takeIf { argb.isNotEmpty() }
                        ).joinToString("; ")
                        if (resourceKey.isNotEmpty()) notes += ReportNote(NeoBackportResourceKey.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportResourceKey.POLICY)
                        if (callbacks.isNotEmpty()) notes += ReportNote(NeoBackportRecipeCallbacks.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportRecipeCallbacks.POLICY)
                        if (recipeId.isNotEmpty()) notes += ReportNote(NeoBackportRecipeOutputId.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportRecipeOutputId.POLICY)
                        if (fluid.isNotEmpty()) notes += ReportNote(NeoBackportFluidValue.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportFluidValue.POLICY)
                        if (nativeImports.isNotEmpty()) notes += ReportNote(NeoBackportNativeImports.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportNativeImports.POLICY)
                        if (keyViews.isNotEmpty()) notes += ReportNote(NeoBackportTagKeys.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportTagKeys.POLICY)
                        if (tagDispatch.isNotEmpty()) notes += ReportNote(NeoBackportTagSwitch.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportTagSwitch.POLICY)
                        if (scalar.isNotEmpty()) notes += ReportNote(NeoBackportTagScalar.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportTagScalar.POLICY)
                        if ((tagDispatch.isNotEmpty() || scalar.isNotEmpty() || keyViews.isNotEmpty()) &&
                            NeoBackportTagScalar.usesUnwrap(unit))
                            errors += project.relativize(file).toString() + ": " + NeoBackportTagScalar.MIXED
                        if (assembly.isNotEmpty()) notes += ReportNote(NeoBackportAssembly.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportAssembly.POLICY)
                        if (veto.isNotEmpty()) notes += ReportNote(NeoBackportManualBreak.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportManualBreak.POLICY)
                        if (sent.isNotEmpty()) notes += ReportNote(NeoBackportClientPayload.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportClientPayload.POLICY)
                        if (overlay.isNotEmpty()) notes += ReportNote(NeoBackportPlayerOverlay.SECTION,
                            project.relativize(file).toString() + ": " + NeoBackportPlayerOverlay.POLICY)
                        edits += Projection(file, original, after, description)
                    }
                } catch (err: RuntimeException) { errors += "${project.relativize(file)}: ${err.message}" }
            }
        }
        if (apply && errors.isEmpty()) edits.forEach { it.file.writeText(it.after) }
        // Keep the existing canonical Java-token rule id consumed by the H1 source transaction.
        return PassResult(name, edits.map { Change(it.file, 1, it.description, it.before, it.after,
            Confidence.HIGH, "backport-identifier") }, errors, notes = notes)
    }
}
