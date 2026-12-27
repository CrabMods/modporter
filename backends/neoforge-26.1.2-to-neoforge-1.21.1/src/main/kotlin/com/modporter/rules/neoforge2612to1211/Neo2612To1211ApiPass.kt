package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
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
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Formal semantic + symbol-verified API pass for `neoforge@26.1.2 -> neoforge@1.21.1`.
 *
 * Contract enforcement:
 * - `minecraft.resource-location`: guarded `net.minecraft.resources.Identifier` -> `ResourceLocation`
 * - `minecraft.nbt.compound.read-string`: guarded `CompoundTag.getStringOr(key, "")` -> `getString(key)`
 * - `minecraft.tool-material`: ONE_WAY merge in forward direction; rejects ambiguous `ToolMaterial`
 *   type/value inference (`Tier` vs `Tiers`) while permitting proven `ToolMaterial.<STOCK>.durability()`
 *   scalar reads -> `Tiers.<STOCK>.getUses()`.
 * - `TagAppender`: rejects ambiguous `net.minecraft.data.tags.TagAppender` reverse inference.
 * - SDK-verified reverse table (`api-types-reverse.json`): 175 unique types, 45 pure methods, 17 pure fields
 *   all verified present in 26.1.2 and target present in `target-members-1.21.1.tsv.gz`.
 */
internal class Neo2612To1211ApiPass(
    private val context: MigrationContext,
    private val symbols: Neo2612SourceClasspath,
    private val targetMembersResource: String,
    private val reverseTableResource: String,
    private val staging: NeoBackportStagingBuffer? = null
) : Pass {
    override val name = "Backport NeoForge 26.1.2 Java APIs to 1.21.1"
    override val registeredRuleIds = setOf(
        "backport-identifier",
        "backport-item-predicate",
        NeoBackportFluidValue.SECTION,
        NeoBackportResourceKey.SECTION,
        NeoBackportRecipeOutputId.SECTION,
        NeoBackportRecipeCallbacks.SECTION,
        NeoBackportNativeImports.SECTION,
        "backport-special-recipe",
        "backport-recipe-category",
        NeoBackportTagScalar.SECTION,
        NeoBackportTagSwitch.SECTION,
        NeoBackportTagKeys.SECTION,
        NeoBackportAssembly.SECTION,
        "backport-model-light",
        "backport-tool-durability",
        "backport-list-tag",
        NeoBackportManualBreak.SECTION,
        NeoBackportClientPayload.SECTION,
        NeoBackportPlayerOverlay.SECTION,
        "backport-argb",
        "backport-inline-item-id",
        NeoBackportWorldCalls.SECTION,
        NeoBackportExplosionInjection.SECTION,
        NeoBackportLootPriority.SECTION,
        NeoBackportItemTagQueries.SECTION,
        "backport-item-lookup",
        "backport-direction",
        "backport-key-query",
        "backport-screen-key",
        "backport-inventory",
        "backport-compound-string",
        "backport-compound-child",
        "backport-item-api",
        NeoBackportGeneratedShims.SECTION,
        "backport-reverse-type",
        "backport-reverse-field",
        "backport-reverse-method",
        "backport-reverse-override",
        "backport-unnamed-lambda",
        "backport-loaded-dist"
    )
    override val order = 5
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")
    private val pkgResources = "net.minecraft.resources"
    private val oldIdentifier = "$pkgResources.Identifier"
    private val newResourceLocation = "$pkgResources.ResourceLocation"

    private data class ReverseMethod(val owner: String, val name: String, val parameters: List<String>, val targetName: String)
    private data class ReverseField(val owner: String, val name: String, val targetName: String)
    private data class ReverseTable(
        val types: Map<String, String>,
        val methodsByName: Map<String, List<ReverseMethod>>,
        val fieldsByName: Map<String, List<ReverseField>>,
        val ambiguousTypes: Map<String, String>
    )
    private data class Projection(val file: Path, val before: String, val after: String, val spans: List<Change>)

    private data class TargetIndex(
        val owners: Set<String>,
        val ownerDots: Set<String>,
        val fieldsByOwnerDot: Map<String, Set<String>>,
        val supertypesByOwnerDot: Map<String, List<String>>
    ) {
        fun hasField(ownerDot: String, fieldName: String): Boolean {
            val visited = HashSet<String>()
            val queue = ArrayDeque<String>()
            queue.add(ownerDot)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                if (fieldsByOwnerDot[cur]?.contains(fieldName) == true) return true
                supertypesByOwnerDot[cur]?.forEach { queue.addLast(it) }
            }
            return false
        }
    }

    private val targetIndex: TargetIndex by lazy { loadTargetIndex() }
    private val targetOwners: Set<String> get() = targetIndex.owners
    private val targetOwnerDots: Set<String> get() = targetIndex.ownerDots
    private val reverseTable: ReverseTable by lazy { loadReverseTable() }

    private fun loadTargetIndex(): TargetIndex {
        val stream = javaClass.getResourceAsStream(targetMembersResource)
            ?: error("Missing target member index resource: $targetMembersResource")
        val owners = HashSet<String>(12000)
        val fields = HashMap<String, MutableSet<String>>(8000)
        val supertypes = HashMap<String, MutableList<String>>(8000)
        val descTypeRe = Regex("""L(net/(?:minecraft|neoforged/neoforge)/[^;]+);""")
        GZIPInputStream(stream).use { gz ->
            BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty() || line[0] == '#') continue
                    val tab1 = line.indexOf('\t')
                    if (tab1 < 0) continue
                    val kind = line.substring(0, tab1)
                    val tab2 = line.indexOf('\t', tab1 + 1)
                    if (tab2 < 0) continue
                    val owner = line.substring(tab1 + 1, tab2)
                    val ownerDot = owner.replace('$', '.')
                    owners.add(owner)
                    val tab3 = line.indexOf('\t', tab2 + 1)
                    if (tab3 >= 0) {
                        val memberOrSuper = line.substring(tab2 + 1, tab3)
                        when (kind) {
                            "F" -> fields.getOrPut(ownerDot) { HashSet() }.add(memberOrSuper)
                            "S" -> supertypes.getOrPut(ownerDot) { ArrayList() }.add(memberOrSuper.replace('$', '.'))
                        }
                        val desc = line.substring(tab3 + 1)
                        for (m in descTypeRe.findAll(desc)) {
                            owners.add(m.groupValues[1].replace('/', '.'))
                        }
                    }
                }
            }
        }
        return TargetIndex(owners, owners.map { it.replace('$', '.') }.toSet(), fields, supertypes)
    }

    private fun loadReverseTable(): ReverseTable {
        val stream = javaClass.getResourceAsStream(reverseTableResource)
            ?: error("Missing reverse API table resource: $reverseTableResource")
        val root = Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
        val types = linkedMapOf<String, String>()
        for (el in root.getValue("types").jsonArray) {
            val obj = el.jsonObject
            val from = obj.getValue("from").jsonPrimitive.content
            val to = obj.getValue("to").jsonPrimitive.content
            // Skip entries already handled by dedicated semantic contracts or lifecycle rules.
            if (from in DEDICATED_TYPE_RULES) continue
            require(types.putIfAbsent(from, to) == null) { "Duplicate reverse type mapping: $from" }
        }
        val methods = root.getValue("methods").jsonArray.map { el ->
            val obj = el.jsonObject
            ReverseMethod(
                owner = obj.getValue("owner").jsonPrimitive.content,
                name = obj.getValue("name").jsonPrimitive.content,
                parameters = obj.getValue("parameters").jsonArray.map { it.jsonPrimitive.content },
                targetName = obj.getValue("targetName").jsonPrimitive.content
            )
        }.groupBy { it.name }
        val fields = root.getValue("fields").jsonArray.map { el ->
            val obj = el.jsonObject
            ReverseField(
                owner = obj.getValue("owner").jsonPrimitive.content,
                name = obj.getValue("name").jsonPrimitive.content,
                targetName = obj.getValue("targetName").jsonPrimitive.content
            )
        }.groupBy { it.name }
        val ambiguous = linkedMapOf<String, String>()
        for (el in root.getValue("ambiguousTargets").jsonArray) {
            val obj = el.jsonObject
            ambiguous[obj.getValue("from").jsonPrimitive.content] = obj.getValue("reason").jsonPrimitive.content
        }
        return ReverseTable(types, methods, fields, ambiguous)
    }

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false).report(projectDir)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true).report(projectDir, staging)

    private fun screenOwnership(project: Path, parser: JavaParser): Map<Path, CompilationUnit> {
        val paths = Files.walk(project).use { all ->
            all.filter { path ->
                if (path == project) return@filter false
                val parts = project.relativize(path).map { it.toString() }
                path.fileName.toString().endsWith(".java") &&
                    parts.indices.any { parts[it] == "src" && parts.getOrNull(it + 2) == "java" } &&
                    parts.none { it in excluded }
            }.limit(4097L).toList()
        }
        require(paths.size <= 4096) { "Unbounded screen source ownership" }
        return paths.associateWith { file ->
            require(!Files.isSymbolicLink(file) && Files.isRegularFile(file) && Files.size(file) <= 1_048_576L) {
                "Unbounded or linked screen source ownership"
            }
            val result = parser.parse(NeoBackportUnnamedLambda.lower(file.readText()))
            require(result.isSuccessful) {
                "Cannot establish callback ownership with unparsed source: ${project.relativize(file)}"
            }
            result.result.orElseThrow()
        }
    }

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory()) return PassResult(name, emptyList())
        val parser = JavaParser(symbols.parserConfiguration())
        val edits = mutableListOf<Projection>()
        val notes = mutableListOf<ReportNote>()
        val errors = mutableListOf<String>()
        val screenUnits by lazy { screenOwnership(project, parser) }
        val clientPayload by lazy { NeoBackportClientPayload(project, screenUnits) }

        val javaFiles = mutableListOf<Path>()
        Files.walk(project).use { stream ->
            stream.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val src = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (src == null || parts.take(src).any { it in excluded }) return@forEach
                javaFiles.add(file)
            }
        }

        val shimPlan = NeoBackportGeneratedShims.scan(project, javaFiles)
        errors += shimPlan.rejectedShims
        val updatedJavaTexts = linkedMapOf<Path, String>()
        val pendingShimImportErrors = linkedMapOf<Path, List<String>>()

        for (file in javaFiles) {
            try {
                require(!Files.isSymbolicLink(file)) { "Linked Java input" }
                val original = file.readText()
                val before = NeoBackportUnnamedLambda.lower(original)
                val named = before != original

                val mayMoveIdentifier = pkgResources in before && "Identifier" in before
                val mayMovePredicate = "ItemPredicate" in before && ("advancements" in before || "criterion" in before)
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
                val mayMoveToolMaterial = "ToolMaterial" in before
                val mayMoveTagAppender = "TagAppender" in before
                val mayMoveArgb = "net.minecraft.util.ARGB" in before && "colorFromFloat" in before
                val mayVetoBreak = "BreakBlockEvent" in before
                val maySendClient = "ClientPacketDistributor" in before && "sendToServer" in before
                val mayMoveOverlay = "sendOverlayMessage" in before && "Player" in before
                val mayMoveInventory = "getNonEquipmentItems" in before
                val mayMoveCompound = "getStringOr" in before
                val mayMoveListTag = NeoBackportListTag.candidate(before)
                val mayMoveCompoundChild = "getCompoundOrEmpty" in before &&
                    ("CompoundTag" in before || "ListTag" in before || "net.minecraft.nbt." in before ||
                        "CustomData" in before || "net.minecraft.world.item.component.*" in before)
                val mayReadTagScalar = NeoBackportTagScalar.candidate(before)
                val mayMatchTags = NeoBackportTagSwitch.candidate(before)
                val mayReadKeys = NeoBackportTagKeys.candidate(before)
                val mayAcceptRecipe = NeoBackportRecipeOutputId.candidate(before)
                val mayReadResourceKey = NeoBackportResourceKey.candidate(before)
                val mayMoveImport = NeoBackportNativeImports.candidate(before)
                val mayMoveReverseType = reverseTable.types.keys.any { it in before || it.substringAfterLast('.') in before }
                val mayMoveReverseMethod = reverseTable.methodsByName.keys.any { it in before }
                val mayMoveReverseField = reverseTable.fieldsByName.keys.any { it in before }
                val mayMoveLoadedDist = "FMLLoader" in before && "getCurrent" in before && "getDist" in before
                val mayMoveItemApis = NeoBackportItemApis.candidate(before)
                val mayMoveWorldCalls = NeoBackportWorldCalls.candidate(before)
                val mayBindItemId = "setId" in before && "register" in before && "Item" in before
                val mayRestoreShim = NeoBackportGeneratedShims.candidate(before, shimPlan)
                val mayCheckImports = "net.minecraft." in before || "net.neoforged.neoforge." in before

                if (!named && !mayMoveIdentifier && !mayMovePredicate && !mayMoveLookup && !mayMoveDirection &&
                    !mayMoveKeys && !mayBindAssembly && !mayMoveLight && !mayVetoBreak && !maySendClient &&
                    !mayMoveOverlay && !mayMoveInventory && !mayMoveCompound && !mayMoveListTag && !mayMoveCompoundChild &&
                    !mayReadTagScalar && !mayMatchTags && !mayReadKeys && !mayReadResourceKey && !mayAcceptRecipe &&
                    !mayMoveImport && !mayMoveScreen && !mayMoveSpecial && !mayMoveCustomRecipe &&
                    !mayMoveToolDurability && !mayMoveToolMaterial && !mayMoveTagAppender && !mayMoveArgb &&
                    !mayMoveReverseType && !mayMoveReverseMethod && !mayMoveReverseField && !mayMoveLoadedDist &&
                    !mayMoveItemApis && !mayMoveWorldCalls && !mayBindItemId && !mayRestoreShim && !mayCheckImports
                ) {
                    updatedJavaTexts[file] = original
                    continue
                }

                val parsed = parser.parse(before)
                require(parsed.isSuccessful) { "Java parser could not certify the source shape: ${parsed.problems}" }
                val unit = parsed.result.orElseThrow()
                val lineStarts = computeLineStarts(before)

                // Guarded `minecraft.resource-location` contract (`Identifier` -> `ResourceLocation`)
                val identifierOffsets = collectIdentifierOffsets(before, unit, lineStarts)

                // Explicit `minecraft.tool-material` ambiguity check (ONE_WAY in forward direction!)
                val toolDurabilityEdits = if (mayMoveToolDurability) NeoBackportToolDurability.edits(before, unit) else emptyList()
                if (mayMoveToolMaterial) {
                    rejectAmbiguousToolMaterial(before, unit, toolDurabilityEdits)
                }

                // Explicit `TagAppender` ambiguity check (multiple 1.21.1 origins merged in 26.1.2)
                if (mayMoveTagAppender) {
                    rejectAmbiguousTagAppender(unit)
                }

                // Semantic helpers from 5bea25bb8
                val resourceKey = if (mayReadResourceKey) NeoBackportResourceKey.edits(project, file, before, unit, lineStarts) { screenUnits } else emptyList()
                val recipeId = if (mayAcceptRecipe) NeoBackportRecipeOutputId.edits(project, file, before, unit, lineStarts) { screenUnits } else emptyList()
                val callbacks = if (recipeId.size == 1 && resourceKey.size == 2 && "includeRootAdvancement" in before) {
                    NeoBackportRecipeCallbacks.edits(before, unit, lineStarts, resourceKey, recipeId, screenUnits.values)
                } else emptyList()
                val nativeImports = if (mayMoveImport) NeoBackportNativeImports.edits(project, file, before, unit, lineStarts) { screenUnits } else emptyList()
                val predicates = if (mayMovePredicate) NeoBackportItemPredicateOwner.edits(before, unit) else emptyList()
                val stockLookup = if (mayMoveLookup) NeoBackportStockItemLookup.edits(before, unit, symbols.resolved) else emptyList()
                val fluid = if (mayMoveLookup && "FLUID" in before) {
                    NeoBackportFluidValue.edits(project, file, before, unit, lineStarts, identifierOffsets) { screenUnits }
                } else emptyList()
                val direction = if (mayMoveDirection) {
                    NeoBackportDirectionVector.edits(before, unit) + NeoBackportDirectionVector.nearestEdits(before, unit)
                } else emptyList()
                val keyQuery = if (mayMoveKeys) NeoBackportLocalKeyQueries.edits(before, unit) else emptyList()
                val screenKey = if (mayMoveScreen) {
                    NeoBackportLocalKeyQueries.screenKeyEdits(before, unit).also { planned ->
                        if (planned.isNotEmpty()) certifyScreenDispatch(file, unit, screenUnits, planned, lineStarts)
                    }
                } else emptyList()
                val veto = if (mayVetoBreak && NeoBackportManualBreak.candidate(unit)) {
                    NeoBackportManualBreak.edits(project, file, before, lineStarts, screenUnits)
                } else emptyList()
                val sent = if (maySendClient && NeoBackportClientPayload.candidate(unit)) {
                    clientPayload.edits(file, before, lineStarts, symbols.resolved)
                } else emptyList()
                val overlay = if (mayMoveOverlay && NeoBackportPlayerOverlay.candidate(unit)) {
                    NeoBackportPlayerOverlay.edits(before, unit, lineStarts, screenUnits.values)
                } else emptyList()
                val inventory = if (mayMoveInventory) NeoBackportMainInventoryList.edits(before, unit, symbols.resolved) else emptyList()
                val listTagEdits = if (mayMoveListTag) NeoBackportListTag.edits(before, unit, lineStarts, symbols.resolved) else emptyList()
                val compound = if (mayMoveCompound) NeoBackportCompoundString.edits(before, unit, symbols.resolved) else emptyList()
                val compoundChild = if (mayMoveCompoundChild) NeoBackportCompoundChild.edits(before, unit, symbols.resolved) else emptyList()
                val keyViews = if (mayReadKeys) NeoBackportTagKeys.edits(project, file, before, unit, lineStarts) { screenUnits } else emptyList()
                val tagDispatch = if (mayMatchTags) NeoBackportTagSwitch.edits(project, file, before, unit, lineStarts) { screenUnits } else emptyList()
                val scalar = if (mayReadTagScalar) NeoBackportTagScalar.edits(project, file, before, unit, lineStarts) { screenUnits } else emptyList()
                val special = if (mayMoveSpecial) NeoBackportSpecialRecipe.edits(before, unit, lineStarts) { screenUnits.values } else emptyList()
                val customRecipe = if (mayMoveCustomRecipe) NeoBackportCustomRecipeCategory.edits(before, unit) else emptyList()
                val assembly = if (mayBindAssembly && NeoBackportAssembly.candidate(unit)) {
                    NeoBackportAssembly.edits(project, file, before, unit, lineStarts, screenUnits, customRecipe.isNotEmpty())
                } else emptyList()
                val modelLight = if (mayMoveLight && NeoBackportModelLight.candidate(unit)) {
                    NeoBackportModelLight.edits(project, file, before, unit, lineStarts, screenUnits, symbols.resolved)
                } else emptyList()
                val argb = if (mayMoveArgb) NeoBackportArgbScalar.edits(before, unit) else emptyList()
                val itemIds = if (mayBindItemId) NeoBackportStaticItemFactories.inlineItemIds(before, unit, symbols.resolved) else emptyList()
                val worldCalls = if (mayMoveWorldCalls) {
                    NeoBackportWorldCalls.edits(before, unit, lineStarts, symbols.resolved)
                } else emptyList()
                val injections = NeoBackportExplosionInjection.edits(before, unit, lineStarts, symbols.resolved)
                val lootPriority = NeoBackportLootPriority.edits(project, before, unit, lineStarts, symbols.resolved) {
                    screenUnits.filterKeys { it != file }.values
                }
                val itemTags = if (symbols.resolved && "SPEARS" in before) {
                    NeoBackportItemTagQueries.edits(before, unit, lineStarts) { screenUnits.values }
                } else emptyList()

                // Collect all existing edit ranges so reverse table edits never double-own a span.
                val owners = linkedMapOf<NeoBackportItemPredicateOwner.Edit, String>()
                fun own(rule: String, spans: List<NeoBackportItemPredicateOwner.Edit>) {
                    for (span in spans) {
                        val previous = owners.putIfAbsent(span, rule)
                        require(previous == null || previous == rule) { "Conflicting API edit ownership" }
                    }
                }
                own("backport-identifier", identifierOffsets.map { NeoBackportItemPredicateOwner.Edit(it, "Identifier", "ResourceLocation") })
                own("backport-item-predicate", predicates)
                own(NeoBackportFluidValue.SECTION, fluid)
                own(NeoBackportResourceKey.SECTION, resourceKey)
                own(NeoBackportRecipeOutputId.SECTION, recipeId)
                own(NeoBackportRecipeCallbacks.SECTION, callbacks)
                own(NeoBackportNativeImports.SECTION, nativeImports)
                own("backport-special-recipe", special)
                own("backport-recipe-category", customRecipe)
                own(NeoBackportTagScalar.SECTION, scalar)
                own(NeoBackportTagSwitch.SECTION, tagDispatch)
                own(NeoBackportTagKeys.SECTION, keyViews)
                own(NeoBackportAssembly.SECTION, assembly)
                own("backport-model-light", modelLight)
                own("backport-tool-durability", toolDurabilityEdits)
                own("backport-list-tag", listTagEdits)
                own(NeoBackportManualBreak.SECTION, veto)
                own(NeoBackportClientPayload.SECTION, sent)
                own(NeoBackportPlayerOverlay.SECTION, overlay)
                own("backport-argb", argb)
                own("backport-inline-item-id", itemIds)
                own(NeoBackportWorldCalls.SECTION, worldCalls)
                own(NeoBackportExplosionInjection.SECTION, injections)
                own(NeoBackportLootPriority.SECTION, lootPriority)
                own(NeoBackportItemTagQueries.SECTION, itemTags)
                own("backport-item-lookup", stockLookup.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) })
                own("backport-direction", direction.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) })
                own("backport-key-query", keyQuery.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) })
                own("backport-screen-key", screenKey.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) })
                own("backport-inventory", inventory.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) })
                own("backport-compound-string", compound.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) })
                own("backport-compound-child", compoundChild.map { NeoBackportItemPredicateOwner.Edit(it.offset(), it.before(), it.after()) })

                val claimedRanges = owners.keys.map { it.offset() until (it.offset() + it.before().length) }
                fun overlapsClaimed(start: Int, end: Int): Boolean =
                    claimedRanges.any { r -> start < r.last + 1 && r.first < end }

                // Apply SDK-verified reverse type/method/field renames strictly where owner is proven & non-overlapping
                fun overlapsAll(start: Int, end: Int): Boolean =
                    owners.keys.any { e -> start < e.offset() + e.before().length && e.offset() < end }
                if (mayMoveItemApis) {
                    own("backport-item-api", NeoBackportItemApis.edits(before, unit, lineStarts, symbols.resolved, ::overlapsClaimed))
                }
                val shimEdits = if (mayRestoreShim) {
                    NeoBackportGeneratedShims.edits(before, unit, lineStarts, shimPlan, ::overlapsAll)
                } else emptyList()
                own(NeoBackportGeneratedShims.SECTION, shimEdits)
                if (mayMoveReverseType) {
                    own("backport-reverse-type", collectVerifiedReverseTypeEdits(before, unit, lineStarts, ::overlapsAll))
                }
                if (mayMoveReverseField && symbols.resolved) {
                    own("backport-reverse-field", collectVerifiedReverseFieldEdits(before, unit, lineStarts, ::overlapsAll))
                }
                if (mayMoveReverseMethod && symbols.resolved) {
                    own("backport-reverse-method", collectVerifiedReverseMethodEdits(before, unit, lineStarts, ::overlapsAll))
                    own("backport-reverse-override", collectVerifiedReverseOverrideEdits(before, unit, lineStarts, ::overlapsAll))
                }

                val allEdits = owners.keys.toList()
                val interim = StringBuilder(before).also { b ->
                    var preceding = before.length
                    for (token in allEdits.sortedByDescending { it.offset() }) {
                        val end = token.offset() + token.before().length
                        require(token.offset() >= 0 && end <= preceding && before.startsWith(token.before(), token.offset())) {
                            "Java token drift or overlapping source ownership at offset ${token.offset()}"
                        }
                        b.replace(token.offset(), end, token.after())
                        preceding = token.offset()
                    }
                }.toString()

                val after = if (mayMoveLoadedDist) {
                    applyLoadedDistIfOwned(interim, file, unit, javaFiles)
                } else interim
                updatedJavaTexts[file] = after

                // Post-rewrite fail-loud verification: refuse unmigrated 26.1.2-only Minecraft/NeoForge imports.
                if ("net.minecraft." in after || "net.neoforged.neoforge." in after) {
                    val afterUnit = if (after == before) unit else {
                        val reparsed = parser.parse(after)
                        require(reparsed.isSuccessful) { "Rewritten Java source failed to parse: ${reparsed.problems}" }
                        reparsed.result.orElseThrow()
                    }
                    if (lootPriority.isNotEmpty()) NeoBackportLootPriority.verifyGenerated(afterUnit, lootPriority.size / 2)
                    val missingImports = afterUnit.imports
                        .filter { !it.isStatic && !it.isAsterisk }
                        .map { it.nameAsString }
                        .filter { (it.startsWith("net.minecraft.") || it.startsWith("net.neoforged.neoforge.")) && it !in targetOwnerDots }
                        .distinct()
                        .sorted()
                    val missingFields = collectMissingTargetFieldErrors(project, file, unit, afterUnit, lineStarts, allEdits)
                    val isCertifiedShimFile = shimPlan.certifiedByFqn.values.any { it.file == file && !it.isMixin }
                    val fileApiErrors = missingImports.map { fq ->
                        "${project.relativize(file)}: Unsupported 26.1.2 API with no verified 1.21.1 backport rule: $fq"
                    } + missingFields
                    if (isCertifiedShimFile) {
                        if (fileApiErrors.isNotEmpty()) {
                            pendingShimImportErrors[file] = fileApiErrors
                        }
                    } else {
                        errors += fileApiErrors
                    }
                }

                if (original != after) {
                    if (lootPriority.isNotEmpty()) notes += ReportNote(NeoBackportLootPriority.SECTION,
                        "${project.relativize(file)}: Only default loot priority 1000 is supported. The target codec rejects other priorities.")
                    if (itemTags.isNotEmpty()) notes += ReportNote(NeoBackportItemTagQueries.SECTION,
                        "${project.relativize(file)}: Query minecraft:spears in the target item registry. Membership depends on installed data packs.")
                    if (itemIds.isNotEmpty()) notes += ReportNote("backport-inline-item-id",
                        "${project.relativize(file)}: Preserved ${itemIds.size} DeferredRegister.Items factories with matching registration keys.")
                    if (resourceKey.isNotEmpty()) notes += ReportNote(NeoBackportResourceKey.SECTION, "${project.relativize(file)}: ${NeoBackportResourceKey.POLICY}")
                    if (callbacks.isNotEmpty()) notes += ReportNote(NeoBackportRecipeCallbacks.SECTION, "${project.relativize(file)}: ${NeoBackportRecipeCallbacks.POLICY}")
                    if (recipeId.isNotEmpty()) notes += ReportNote(NeoBackportRecipeOutputId.SECTION, "${project.relativize(file)}: ${NeoBackportRecipeOutputId.POLICY}")
                    if (fluid.isNotEmpty()) notes += ReportNote(NeoBackportFluidValue.SECTION, "${project.relativize(file)}: ${NeoBackportFluidValue.POLICY}")
                    if (nativeImports.isNotEmpty()) notes += ReportNote(NeoBackportNativeImports.SECTION, "${project.relativize(file)}: ${NeoBackportNativeImports.POLICY}")
                    if (keyViews.isNotEmpty()) notes += ReportNote(NeoBackportTagKeys.SECTION, "${project.relativize(file)}: ${NeoBackportTagKeys.POLICY}")
                    if (tagDispatch.isNotEmpty()) notes += ReportNote(NeoBackportTagSwitch.SECTION, "${project.relativize(file)}: ${NeoBackportTagSwitch.POLICY}")
                    if (scalar.isNotEmpty()) notes += ReportNote(NeoBackportTagScalar.SECTION, "${project.relativize(file)}: ${NeoBackportTagScalar.POLICY}")
                    if ((tagDispatch.isNotEmpty() || scalar.isNotEmpty() || keyViews.isNotEmpty()) && NeoBackportTagScalar.usesUnwrap(unit)) {
                        errors += "${project.relativize(file)}: ${NeoBackportTagScalar.MIXED}"
                    }
                    if (assembly.isNotEmpty()) notes += ReportNote(NeoBackportAssembly.SECTION, "${project.relativize(file)}: ${NeoBackportAssembly.POLICY}")
                    if (veto.isNotEmpty()) notes += ReportNote(NeoBackportManualBreak.SECTION, "${project.relativize(file)}: ${NeoBackportManualBreak.POLICY}")
                    if (sent.isNotEmpty()) notes += ReportNote(NeoBackportClientPayload.SECTION, "${project.relativize(file)}: ${NeoBackportClientPayload.POLICY}")
                    if (overlay.isNotEmpty()) notes += ReportNote(NeoBackportPlayerOverlay.SECTION, "${project.relativize(file)}: ${NeoBackportPlayerOverlay.POLICY}")
                    if (shimEdits.isNotEmpty()) notes += ReportNote(NeoBackportGeneratedShims.SECTION, "${project.relativize(file)}: ${NeoBackportGeneratedShims.POLICY}")

                    val spans = mutableListOf<Change>()
                    fun record(rule: String, line: Int, old: String, new: String) {
                        spans += Change(file, line, rule, old, new, Confidence.HIGH, rule)
                    }
                    if (named) {
                        NeoBackportUnnamedLambda.lower(original) { line, fresh ->
                            record("backport-unnamed-lambda", line, "_", fresh)
                        }
                    }
                    for ((span, rule) in owners.entries.sortedBy { it.key.offset() }) {
                        val index = lineStarts.binarySearch(span.offset())
                        record(rule, if (index >= 0) index + 1 else -index - 1, span.before(), span.after())
                    }
                    if (interim != after) {
                        val start = interim.commonPrefixWith(after).length
                        val suffix = interim.drop(start).commonSuffixWith(after.drop(start)).length
                        record("backport-loaded-dist", interim.take(start).count { it == '\n' } + 1,
                            interim.substring(start, interim.length - suffix), after.substring(start, after.length - suffix))
                    }
                    edits += Projection(file, original, after, spans)
                }
            } catch (err: RuntimeException) {
                errors += "${project.relativize(file)}: ${err.message}"
            }
        }

        val itemModelPlan = NeoBackportItemModelResources.plan(project)
        val removableShims = NeoBackportGeneratedShims.findRemovableShims(
            project, shimPlan, updatedJavaTexts, itemModelPlan.restorableItemJsons
        )
        val removableFiles = removableShims.map { it.file }.toSet()
        for ((shimFile, shimErrs) in pendingShimImportErrors) {
            if (shimFile !in removableFiles) {
                errors += shimErrs
            }
        }
        for (shim in shimPlan.certifiedByFqn.values) {
            if (shim.file !in removableFiles && pendingShimImportErrors[shim.file].isNullOrEmpty()) {
                errors += "${project.relativize(shim.file)}: Forward-generated shim '${shim.fqn}' still has unprovable/unrestored references and cannot be carried to 1.21.1"
            }
        }
        for (shim in removableShims) {
            notes += ReportNote(
                NeoBackportGeneratedShims.SECTION,
                "${project.relativize(shim.file)}: Removed verified unused shim '${shim.fqn}' after restoring all calls"
            )
        }

        val removalChanges = removableShims.map { shim ->
            Change(
                shim.file,
                1,
                "Remove verified unused forward-generated shim ${shim.fqn}",
                shim.file.takeIf { it.isRegularFile() }?.readText() ?: "",
                "",
                Confidence.HIGH,
                NeoBackportGeneratedShims.SECTION
            )
        }
        if (apply && errors.isEmpty()) {
            if (staging != null) {
                edits.forEach { staging.stageTextWrite(it.file, it.before, it.after) }
                removableShims.forEach { staging.stageDelete(it.file) }
            } else {
                edits.forEach { it.file.writeText(it.after) }
                removableShims.forEach { Files.deleteIfExists(it.file) }
            }
        }
        return PassResult(
            name,
            edits.flatMap { it.spans } + removalChanges,
            errors = errors,
            notes = notes
        )
    }

    private fun computeLineStarts(text: String): List<Int> {
        val starts = mutableListOf(0)
        for (i in text.indices) {
            if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) starts += i + 1
        }
        return starts
    }

    private fun collectIdentifierOffsets(before: String, unit: CompilationUnit, lineStarts: List<Int>): Set<Int> {
        if (pkgResources !in before || "Identifier" !in before) return emptySet()
        val direct = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == oldIdentifier }
        val wildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == pkgResources }
        val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
        val allCalls = unit.findAll(MethodCallExpr::class.java)
        val allFields = unit.findAll(FieldAccessExpr::class.java)
        val allRefs = unit.findAll(MethodReferenceExpr::class.java)
        if (wildcard && direct == null) {
            require(
                allTypes.none { it.nameWithScope == "Identifier" } &&
                    allCalls.none { it.scope.map { s -> s.toString() == "Identifier" }.orElse(false) } &&
                    allFields.none { it.scope.toString() == "Identifier" } &&
                    allRefs.none { it.scope.toString() == "Identifier" }
            ) {
                "Wildcard Identifier binding requires the resolved source classpath"
            }
        }
        val nameCollision = unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "ResourceLocation" && it.nameAsString != newResourceLocation }
        if (direct != null) require(!nameCollision) { "Conflicting Identifier/ResourceLocation type binding" }
        val valueShadow = direct != null && unit.findAll(SimpleName::class.java).any {
            it.asString() in setOf("Identifier", "ResourceLocation") && it.parentNode.orElse(null).let { p ->
                p is VariableDeclarator || p is Parameter || p is EnumConstantDeclaration
            }
        }
        val offsets = sortedSetOf<Int>()
        fun append(node: Node) {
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
                oldIdentifier -> append(expr)
                "Identifier" -> if (direct != null) {
                    require(!valueShadow) { "Identifier/ResourceLocation can be value names" }
                    append(expr)
                }
            }
        }
        for (type in allTypes) if (type.nameWithScope == oldIdentifier || (direct != null && type.nameWithScope == "Identifier")) append(type.name)
        for (call in allCalls) call.scope.orElse(null)?.let(::recordOwner)
        for (field in allFields) recordOwner(field.scope)
        for (ref in allRefs) recordOwner(ref.scope)
        direct?.name?.let(::append)
        for (decl in unit.imports.filter { it.isStatic }) {
            var at: Name? = decl.name
            while (at != null) {
                if (at.asString() == oldIdentifier) {
                    append(at)
                    break
                }
                at = at.qualifier.orElse(null)
            }
        }
        return offsets
    }

    /**
     * Explicit enforcement of `minecraft.tool-material` ONE_WAY contract:
     * Reject any `net.minecraft.world.item.ToolMaterial` usage that was NOT completely lowered by
     * `NeoBackportToolDurability` (proven stock `.durability()` int scalar read).
     */
    private fun rejectAmbiguousToolMaterial(
        before: String,
        unit: CompilationUnit,
        allowedEdits: List<NeoBackportItemPredicateOwner.Edit>
    ) {
        val fq = "net.minecraft.world.item.ToolMaterial"
        val imported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fq }
        val qualified = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == fq } ||
            unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == fq } ||
            unit.findAll(MethodCallExpr::class.java).any { it.scope.map { s -> s.toString() == fq }.orElse(false) }
        if (!imported && !qualified) return
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (pkg.startsWith("net.minecraft")) return
        val projected = StringBuilder(before)
        for (e in allowedEdits.sortedByDescending { it.offset() }) {
            projected.replace(e.offset(), e.offset() + e.before().length, e.after())
        }
        val remaining = Regex("""(?<![\p{javaJavaIdentifierPart}])ToolMaterial(?![\p{javaJavaIdentifierPart}])""")
            .containsMatchIn(projected)
        require(!remaining) {
            "Ambiguous ToolMaterial reverse inference rejected (contract minecraft.tool-material): both net.minecraft.world.item.Tier and Tiers merged into ToolMaterial in 26.1.2"
        }
    }

    private fun rejectAmbiguousTagAppender(unit: CompilationUnit) {
        val fq = "net.minecraft.data.tags.TagAppender"
        val imported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fq }
        val qualified = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == fq }
        require(!imported && !qualified) {
            "Ambiguous TagAppender reverse inference rejected: both TagsProvider.TagAppender and IntrinsicHolderTagsProvider.IntrinsicTagAppender merged into TagAppender in 26.1.2"
        }
    }

    private fun applyLoadedDistIfOwned(
        source: String,
        file: Path,
        unit: CompilationUnit,
        javaFiles: List<Path>
    ): String {
        val modCls = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { cls -> cls.annotations.any { it.nameAsString == "Mod" || it.nameAsString == "net.neoforged.fml.common.Mod" } }
            ?: return source
        val modAnn = modCls.annotations.singleOrNull { it.nameAsString == "Mod" || it.nameAsString == "net.neoforged.fml.common.Mod" }
            ?: return source
        val modId = NeoBackportLoadedDist.ownerId(modAnn, modCls)
        val samePackageTypes = javaFiles.asSequence()
            .filter { it != file && it.parent == file.parent }
            .flatMap { sibling ->
                runCatching {
                    val sText = sibling.readText()
                    Regex("""\b(?:public\s+)?(?:final\s+|abstract\s+)?(?:class|interface|enum|record)\s+([A-Za-z_$][A-Za-z0-9_$]*)""")
                        .findAll(sText).map { it.groupValues[1] }
                }.getOrDefault(emptySequence())
            }.toSet()
        val res = NeoBackportLoadedDist.project(source, context.route.id, modId, samePackageTypes)
        return res.source()
    }

    private fun collectVerifiedReverseTypeEdits(
        before: String,
        unit: CompilationUnit,
        lineStarts: List<Int>,
        overlaps: (Int, Int) -> Boolean
    ): List<NeoBackportItemPredicateOwner.Edit> {
        val edits = mutableListOf<NeoBackportItemPredicateOwner.Edit>()
        val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
        val allCalls = unit.findAll(MethodCallExpr::class.java)
        val allFields = unit.findAll(FieldAccessExpr::class.java)
        val allRefs = unit.findAll(MethodReferenceExpr::class.java)

        fun addEdit(start: Int, text: String, replacement: String) {
            val end = start + text.length
            if (start >= 0 && end <= before.length && !overlaps(start, end) && before.startsWith(text, start)) {
                edits += NeoBackportItemPredicateOwner.Edit(start, text, replacement)
            }
        }
        fun nodeEndOffset(node: Node, token: String): Int {
            val end = node.range.orElseThrow().end
            return lineStarts[end.line - 1] + end.column - token.length
        }

        val renamedSimple = mutableMapOf<String, Pair<String, String>>() // srcSimple -> (fq, targetSimple)
        for (imp in unit.imports) {
            if (imp.isStatic || imp.isAsterisk) continue
            val fq = imp.nameAsString
            val target = reverseTable.types[fq] ?: continue
            val targetSimple = target.substringAfterLast('.')
            val srcSimple = fq.substringAfterLast('.')
            val typeCollision = unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf(srcSimple, targetSimple) } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString in setOf(srcSimple, targetSimple) } ||
                unit.imports.any { it !== imp && !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == targetSimple && it.nameAsString != target }
            if (typeCollision) continue
            val pos = imp.name.begin.orElseThrow()
            addEdit(lineStarts[pos.line - 1] + pos.column - 1, fq, target)
            if (srcSimple != targetSimple) {
                renamedSimple[srcSimple] = fq to targetSimple
            }
        }

        for ((srcSimple, pair) in renamedSimple) {
            val (fq, targetSimple) = pair
            val valueShadow = unit.findAll(SimpleName::class.java).any {
                it.asString() in setOf(srcSimple, targetSimple) && it.parentNode.orElse(null).let { p ->
                    p is VariableDeclarator || p is Parameter || p is EnumConstantDeclaration
                }
            }
            for (t in allTypes) {
                if (t.nameWithScope == srcSimple) {
                    addEdit(nodeEndOffset(t.name, srcSimple), srcSimple, targetSimple)
                }
            }
            if (!valueShadow) {
                for (call in allCalls) {
                    call.scope.orElse(null)?.let { s ->
                        if (s.toString() == srcSimple) addEdit(nodeEndOffset(s, srcSimple), srcSimple, targetSimple)
                    }
                }
                for (field in allFields) {
                    if (field.scope.toString() == srcSimple) {
                        addEdit(nodeEndOffset(field.scope, srcSimple), srcSimple, targetSimple)
                    }
                }
                for (ref in allRefs) {
                    if (ref.scope.toString() == srcSimple) {
                        addEdit(nodeEndOffset(ref.scope, srcSimple), srcSimple, targetSimple)
                    }
                }
            }
            // Check static imports qualified by the imported type
            for (decl in unit.imports.filter { it.isStatic }) {
                var at: Name? = decl.name
                while (at != null) {
                    if (at.asString() == fq) {
                        addEdit(nodeEndOffset(at, srcSimple), srcSimple, targetSimple)
                        break
                    }
                    at = at.qualifier.orElse(null)
                }
            }
        }

        // Wildcard-imported relocated/renamed types (e.g. `import net.minecraft.world.entity.*;` + `EntitySpawnReason`).
        val wildcardPackages = unit.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toSet()
        if (wildcardPackages.isNotEmpty()) {
            val directSimpleImports = unit.imports.filter { !it.isAsterisk && !it.isStatic }
                .map { it.nameAsString.substringAfterLast('.') }.toSet()
            val localTypeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }.toSet()
            val grouped = reverseTable.types.entries
                .filter { (fq, _) -> fq.substringBeforeLast('.', "") in wildcardPackages }
                .groupBy { (fq, _) -> fq.substringAfterLast('.') }
            for ((srcSimple, candidates) in grouped) {
                if (srcSimple in directSimpleImports || srcSimple in renamedSimple || srcSimple in localTypeNames) continue
                val unique = candidates.singleOrNull() ?: continue
                val (fromFq, targetFq) = unique
                val targetSimple = targetFq.substringAfterLast('.')
                val samePackage = fromFq.substringBeforeLast('.') == targetFq.substringBeforeLast('.')
                if (targetSimple in localTypeNames) continue
                if (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == targetSimple && it.nameAsString != targetFq }) continue
                val replacement = if (samePackage) targetSimple else targetFq
                if (!symbols.resolved && !samePackage) continue

                val valueShadow = unit.findAll(SimpleName::class.java).any {
                    it.asString() in setOf(srcSimple, targetSimple) && it.parentNode.orElse(null).let { p ->
                        p is VariableDeclarator || p is Parameter || p is EnumConstantDeclaration
                    }
                }
                for (t in allTypes) {
                    if (t.nameWithScope != srcSimple) continue
                    if (symbols.resolved) {
                        val resolvedQ = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                        if (resolvedQ != fromFq) continue
                    }
                    addEdit(nodeEndOffset(t.name, srcSimple), srcSimple, replacement)
                }
                if (!valueShadow) {
                    for (call in allCalls) {
                        val sc = call.scope.orElse(null) ?: continue
                        if (sc.toString() != srcSimple) continue
                        if (symbols.resolved) {
                            val resolvedQ = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                            if (resolvedQ != fromFq) continue
                        }
                        addEdit(nodeEndOffset(sc, srcSimple), srcSimple, replacement)
                    }
                    for (field in allFields) {
                        if (field.scope.toString() != srcSimple) continue
                        if (symbols.resolved) {
                            val resolvedQ = runCatching {
                                val v = field.resolve()
                                when {
                                    v.isField -> v.asField().declaringType().qualifiedName
                                    v.isEnumConstant -> v.asEnumConstant().type.asReferenceType().qualifiedName
                                    else -> null
                                }
                            }.getOrNull() ?: runCatching {
                                field.scope.calculateResolvedType().asReferenceType().qualifiedName
                            }.getOrNull()
                            if (resolvedQ != fromFq) continue
                        }
                        addEdit(nodeEndOffset(field.scope, srcSimple), srcSimple, replacement)
                    }
                    for (ref in allRefs) {
                        if (ref.scope.toString() != srcSimple) continue
                        if (symbols.resolved) {
                            val resolvedQ = runCatching { ref.resolve().declaringType().qualifiedName }.getOrNull()
                            if (resolvedQ != fromFq) continue
                        }
                        addEdit(nodeEndOffset(ref.scope, srcSimple), srcSimple, replacement)
                    }
                }
            }
        }

        // Fully-qualified usages not covered by an import.
        for (t in allTypes) {
            val fq = t.nameWithScope
            val target = reverseTable.types[fq] ?: continue
            val pos = t.begin.orElseThrow()
            addEdit(lineStarts[pos.line - 1] + pos.column - 1, fq, target)
        }
        fun rewriteQualifiedScope(scope: Expression) {
            val fq = scope.toString()
            val target = reverseTable.types[fq] ?: return
            val pos = scope.begin.orElseThrow()
            addEdit(lineStarts[pos.line - 1] + pos.column - 1, fq, target)
        }
        for (call in allCalls) call.scope.orElse(null)?.let(::rewriteQualifiedScope)
        for (field in allFields) rewriteQualifiedScope(field.scope)
        for (ref in allRefs) rewriteQualifiedScope(ref.scope)
        for (decl in unit.imports.filter { it.isStatic }) {
            var at: Name? = decl.name
            while (at != null) {
                val fq = at.asString()
                val target = reverseTable.types[fq]
                if (target != null && fq !in renamedSimple.values.map { it.first }) {
                    val pos = at.begin.orElseThrow()
                    addEdit(lineStarts[pos.line - 1] + pos.column - 1, fq, target)
                    break
                }
                at = at.qualifier.orElse(null)
            }
        }
        return edits.distinctBy { Triple(it.offset(), it.before(), it.after()) }
    }

    private fun collectMissingTargetFieldErrors(
        project: Path,
        file: Path,
        beforeUnit: CompilationUnit,
        afterUnit: CompilationUnit,
        lineStarts: List<Int>,
        allEdits: List<NeoBackportItemPredicateOwner.Edit>
    ): List<String> {
        val found = linkedSetOf<String>()
        val editRanges = allEdits.map { it.offset() until (it.offset() + it.before().length) }
        fun overlapsEdit(start: Int, end: Int): Boolean =
            editRanges.any { r -> start < r.last + 1 && r.first < end }

        // 1. Live symbol-resolved check across ALL net.minecraft.* / net.neoforged.neoforge.* fields.
        if (symbols.resolved) {
            for (fa in beforeUnit.findAll(FieldAccessExpr::class.java)) {
                val name = fa.nameAsString
                if (name == "length" || name == "class") continue
                val pos = fa.name.begin.orElse(null) ?: continue
                val start = lineStarts.getOrNull(pos.line - 1)?.plus(pos.column - 1) ?: continue
                if (overlapsEdit(start, start + name.length)) continue
                val rawOwner = runCatching {
                    val v = fa.resolve()
                    when {
                        v.isField -> v.asField().declaringType().qualifiedName
                        v.isEnumConstant -> v.asEnumConstant().type.asReferenceType().qualifiedName
                        else -> null
                    }
                }.getOrNull() ?: continue
                if (!rawOwner.startsWith("net.minecraft.") && !rawOwner.startsWith("net.neoforged.neoforge.")) continue
                val targetOwner = when {
                    rawOwner == oldIdentifier -> newResourceLocation
                    rawOwner in reverseTable.types -> reverseTable.types.getValue(rawOwner)
                    else -> rawOwner
                }
                if (targetOwner !in targetIndex.fieldsByOwnerDot && targetOwner !in targetIndex.supertypesByOwnerDot) continue
                if (!targetIndex.hasField(targetOwner, name)) {
                    found += "${project.relativize(file)}: Unsupported 26.1.2 field with no verified 1.21.1 counterpart: $targetOwner#$name"
                }
            }
        }

        // 2. AST check for explicitly imported static constant registries (tags/items/blocks/components/sounds/effects)
        //    so unit tests and offline parses also refuse 26.1.2-only constants like ItemTags.SPEARS.
        val importedHolders = afterUnit.imports
            .filter { !it.isStatic && !it.isAsterisk && it.nameAsString in VERIFIED_CONSTANT_HOLDERS }
            .associateBy { it.name.identifier }
        if (importedHolders.isNotEmpty()) {
            val shadowed = afterUnit.findAll(VariableDeclarator::class.java).map { it.nameAsString }.toSet() +
                afterUnit.findAll(Parameter::class.java).map { it.nameAsString }.toSet() +
                afterUnit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
            for (fa in afterUnit.findAll(FieldAccessExpr::class.java)) {
                val fieldName = fa.nameAsString
                if (!CONSTANT_FIELD_RE.matches(fieldName)) continue
                val scopeStr = fa.scope.toString()
                val holderFqn = when {
                    scopeStr in VERIFIED_CONSTANT_HOLDERS -> scopeStr
                    scopeStr in importedHolders && scopeStr !in shadowed -> importedHolders.getValue(scopeStr).nameAsString
                    else -> continue
                }
                if (holderFqn in targetIndex.fieldsByOwnerDot && !targetIndex.hasField(holderFqn, fieldName)) {
                    found += "${project.relativize(file)}: Unsupported 26.1.2 field with no verified 1.21.1 counterpart: $holderFqn#$fieldName"
                }
            }
        }
        return found.toList()
    }

    private fun collectVerifiedReverseFieldEdits(
        before: String,
        unit: CompilationUnit,
        lineStarts: List<Int>,
        overlaps: (Int, Int) -> Boolean
    ): List<NeoBackportItemPredicateOwner.Edit> {
        val edits = mutableListOf<NeoBackportItemPredicateOwner.Edit>()
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val name = fa.nameAsString
            val candidates = reverseTable.fieldsByName[name] ?: continue
            val resolvedOwner = runCatching {
                fa.resolve().asField().declaringType().qualifiedName
            }.getOrNull() ?: continue
            val match = candidates.singleOrNull { it.owner == resolvedOwner } ?: continue
            val pos = fa.name.begin.orElseThrow()
            val start = lineStarts[pos.line - 1] + pos.column - 1
            val end = start + name.length
            if (!overlaps(start, end) && before.startsWith(name, start)) {
                edits += NeoBackportItemPredicateOwner.Edit(start, name, match.targetName)
            }
        }
        return edits
    }

    private fun collectVerifiedReverseMethodEdits(
        before: String,
        unit: CompilationUnit,
        lineStarts: List<Int>,
        overlaps: (Int, Int) -> Boolean
    ): List<NeoBackportItemPredicateOwner.Edit> {
        val edits = mutableListOf<NeoBackportItemPredicateOwner.Edit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val candidates = reverseTable.methodsByName[name] ?: continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            val arity = resolved.numberOfParams
            val paramTypes = (0 until arity).map { idx ->
                runCatching { resolved.getParam(idx).describeType() }.getOrDefault("")
            }
            val match = candidates.singleOrNull { cand ->
                cand.owner == owner && cand.parameters.size == arity &&
                    cand.parameters.zip(paramTypes).all { (exp, act) -> exp == act }
            } ?: continue
            val pos = call.name.begin.orElseThrow()
            val start = lineStarts[pos.line - 1] + pos.column - 1
            val end = start + name.length
            if (!overlaps(start, end) && before.startsWith(name, start)) {
                edits += NeoBackportItemPredicateOwner.Edit(start, name, match.targetName)
            }
        }
        return edits
    }

    private fun collectVerifiedReverseOverrideEdits(
        before: String,
        unit: CompilationUnit,
        lineStarts: List<Int>,
        overlaps: (Int, Int) -> Boolean
    ): List<NeoBackportItemPredicateOwner.Edit> {
        val edits = mutableListOf<NeoBackportItemPredicateOwner.Edit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (!method.isAnnotationPresent("Override")) continue
            val name = method.nameAsString
            val candidates = reverseTable.methodsByName[name] ?: continue
            val declType = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val arity = method.parameters.size
            val paramTypes = method.parameters.map { p ->
                runCatching { p.type.resolve().describe() }.getOrDefault("")
            }
            val matchingCands = candidates.filter { cand ->
                cand.parameters.size == arity && cand.parameters.zip(paramTypes).all { (exp, act) -> exp == act }
            }
            if (matchingCands.isEmpty()) continue
            val ancestors = runCatching {
                declType.resolve().allAncestors.map { it.qualifiedName }.toSet()
            }.getOrNull() ?: continue
            val match = matchingCands.filter { it.owner in ancestors }.map { it.targetName }.distinct().singleOrNull()
                ?: continue
            val pos = method.name.begin.orElseThrow()
            val start = lineStarts[pos.line - 1] + pos.column - 1
            val end = start + name.length
            if (!overlaps(start, end) && before.startsWith(name, start)) {
                edits += NeoBackportItemPredicateOwner.Edit(start, name, match)
            }
        }
        return edits
    }

    private fun certifyScreenDispatch(
        file: Path,
        unit: CompilationUnit,
        sources: Map<Path, CompilationUnit>,
        edited: List<NeoBackportLocalKeyQueries.Edit>,
        lineStarts: List<Int>
    ) {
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
            .filter { decl ->
                decl.getMethodsByName("keyPressed").any { m ->
                    m.parameters.size == 1 && sourceOffset(m.getParameter(0)) in declarationOffsets
                }
            }.map { it.nameAsString }.toSet()
        require(ownerNames.isNotEmpty()) { "No exact projected Screen owner" }
        val qualifiedOwners = ownerNames.map { "$pkg.$it" }.toSet()
        require(sources.values.none { u ->
            u.packageDeclaration.map { it.nameAsString.startsWith("net.minecraft.") }.orElse(false)
        }) { "Project sources declare a native Minecraft package; screen classes cannot be bound" }

        fun resolvesAffectedType(token: String, u: CompilationUnit): Boolean {
            if (token in qualifiedOwners) return true
            if (token !in ownerNames) return false
            val packageName = u.packageDeclaration.map { it.nameAsString }.orElse("")
            val direct = u.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString.substringAfterLast('.') == token }
            if (direct.isNotEmpty()) return direct.any { it.nameAsString == "$pkg.$token" }
            if (packageName == pkg) return true
            return u.imports.any { it.isAsterisk && !it.isStatic && it.nameAsString == pkg }
        }
        fun bindsNativeKey(parameter: Parameter, u: CompilationUnit): Boolean {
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
            val derived = subtypes.firstOrNull { decl ->
                decl.extendedTypes.any { e -> resolvesAffectedType(e.nameWithScope, other) }
            }
            if (derived != null) {
                val overrides = derived.getMethodsByName("keyPressed").any { m ->
                    m.parameters.size == 1 && bindsNativeKey(m.getParameter(0), other)
                }
                require(!overrides) {
                    "Project Screen subclass ${derived.nameAsString} still overrides native keyPressed(KeyEvent)"
                }
                throw IllegalArgumentException("Project Screen subclass ${derived.nameAsString} needs resolved key callback inheritance")
            }
            val affectedReceiver = other.findAll(ClassOrInterfaceType::class.java).any { t ->
                resolvesAffectedType(t.nameWithScope, other)
            }
            if (other.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any { call ->
                    call.anonymousClassBody.isPresent && resolvesAffectedType(call.type.nameWithScope, other)
                }
            ) throw IllegalArgumentException("Anonymous project Screen subclass needs resolved key callback inheritance")
            val callsNativeEvent = other.findAll(ClassOrInterfaceType::class.java).any { t ->
                t.nameWithScope == nativeKey || t.nameWithScope == "KeyEvent" && other.imports.any { i ->
                    !i.isStatic && (i.nameAsString == nativeKey || i.isAsterisk && i.nameAsString == nativeKey.substringBeforeLast('.'))
                }
            }
            val indirectNativeReceiver = callsNativeEvent && (
                other.imports.any { i ->
                    !i.isStatic && (i.nameAsString == nativeScreen || i.nameAsString == nativeListener ||
                        i.isAsterisk && i.nameAsString == nativeScreen.substringBeforeLast('.'))
                } || other.findAll(ClassOrInterfaceType::class.java).any { t ->
                    t.nameWithScope == nativeScreen || t.nameWithScope == nativeListener
                }
            )
            require(
                !(affectedReceiver || indirectNativeReceiver) || (
                    other.findAll(MethodCallExpr::class.java).none { it.nameAsString == "keyPressed" && it.arguments.size == 1 } &&
                        other.findAll(MethodReferenceExpr::class.java).none { it.identifier == "keyPressed" }
                    )
            ) { "Cross-source screen key callback or type binding needs actual classpath ownership" }
        }
    }

    companion object {
        private val CONSTANT_FIELD_RE = Regex("""[A-Z][A-Z0-9_]+""")
        private val VERIFIED_CONSTANT_HOLDERS = setOf(
            "net.minecraft.tags.ItemTags",
            "net.minecraft.tags.BlockTags",
            "net.minecraft.tags.EntityTypeTags",
            "net.minecraft.tags.FluidTags",
            "net.minecraft.tags.BiomeTags",
            "net.minecraft.tags.DamageTypeTags",
            "net.minecraft.world.item.Items",
            "net.minecraft.world.level.block.Blocks",
            "net.minecraft.core.component.DataComponents",
            "net.minecraft.sounds.SoundEvents",
            "net.minecraft.world.effect.MobEffects"
        )
        // Types owned by dedicated semantic contracts or lifecycle handlers.
        private val DEDICATED_TYPE_RULES = setOf(
            "net.minecraft.resources.Identifier",
            "net.minecraft.advancements.criterion.ItemPredicate",
            "net.neoforged.neoforge.data.event.GatherDataEvent.Client"
        )
    }
}
