package com.modporter.rules.neoforge2612to262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

@Serializable
internal data class Neo262TypeDelta(
    val from: String,
    val to: String,
    val targetSource: String = "",
    val targetSourceSha256: String = "",
)

@Serializable
internal data class Neo262MethodDelta(
    val owner: String,
    val name: String,
    val parameters: List<String> = emptyList(),
    val targetOwner: String,
    val targetName: String,
)

@Serializable
internal data class Neo262FieldDelta(
    val owner: String,
    val name: String,
    val targetOwner: String,
    val targetName: String,
)

@Serializable
internal data class Neo262BreakingSymbol(
    val fqn: String,
    val ruleId: String,
    val reason: String,
)

@Serializable
internal data class Neo262ColorCollection(
    val owner: String,
    val suffix: String,
    val collectionField: String,
)

@Serializable
internal data class Neo262CopperCollection(
    val owner: String,
    val baseField: String,
    val weatheredStem: String,
    val collectionField: String,
)

@Serializable
internal data class Neo262BlockItemTagDelta(
    val owner: String,
    val name: String,
    val accessor: String,
)

@Serializable
internal data class Neo262ApiCatalog(
    val from: String,
    val to: String,
    val targetLoaderVersion: String,
    val types: List<Neo262TypeDelta> = emptyList(),
    val methods: List<Neo262MethodDelta> = emptyList(),
    val fields: List<Neo262FieldDelta> = emptyList(),
    val refusedTypes: List<Neo262BreakingSymbol> = emptyList(),
    val colorCollections: List<Neo262ColorCollection> = emptyList(),
    val copperCollections: List<Neo262CopperCollection> = emptyList(),
    val blockItemTags: List<Neo262BlockItemTagDelta> = emptyList(),
)

/**
 * AST-backed Java migration pass using relocated JavaParser 3.28.2 (Java 25 language level).
 * Applies strictly scoped, bytecode-verified 26.1.2 -> 26.2 transformations:
 * - Exact 1-to-1 type & nested enum moves (api-types.json `types`)
 * - EntityType.<FIELD> -> EntityTypes.<FIELD> and BlockEntityType.<FIELD> -> BlockEntityTypes.<FIELD>
 * - BlockPos.getCenter() -> Vec3.atCenterOf(pos), BlockPos.getBottomCenter() -> Vec3.atBottomCenterOf(pos)
 * - Minecraft.screen -> Minecraft.gui.screen() (and assignment -> gui.setScreen(...))
 * - Gui.setOverlayMessage(...) / Gui.getChat() -> Gui.hud.*
 * - Explicit RuleRefusal diagnostics for breaking 26.2 symbols without a lossless mapping.
 * Leaves unrelated and locally shadowed symbols completely untouched.
 */
class Neo262ApiPass(private val context: MigrationContext) : ProjectScopedPass {
    override val name = "NeoForge 26.2 API"
    override val order = 1

    internal val catalog: Neo262ApiCatalog = loadCatalog()

    private val typeRenamesByFqn: Map<String, Neo262TypeDelta> =
        catalog.types.associateBy { it.from.replace('$', '.') }
    private val refusedByFqn: Map<String, Neo262BreakingSymbol> =
        catalog.refusedTypes.associateBy { it.fqn.replace('$', '.') }
    private val entityTypeFields: Set<String> = catalog.fields
        .filter { it.owner == ENTITY_TYPE_FQN && it.targetOwner == ENTITY_TYPES_FQN }
        .map { it.name }.toSet()
    private val blockEntityTypeFields: Set<String> = catalog.fields
        .filter { it.owner == BLOCK_ENTITY_TYPE_FQN && it.targetOwner == BLOCK_ENTITY_TYPES_FQN }
        .map { it.name }.toSet()
    private val blocksCollectionExprs: Map<String, String> = buildCollectionMap(BLOCKS_FQN)
    private val itemsCollectionExprs: Map<String, String> = buildCollectionMap(ITEMS_FQN)
    private val blockTagToBlockItemAccessor: Map<String, String> = catalog.blockItemTags
        .filter { it.owner == BLOCK_TAGS_FQN }.associate { it.name to it.accessor }
    private val itemTagToBlockItemAccessor: Map<String, String> = catalog.blockItemTags
        .filter { it.owner == ITEM_TAGS_FQN }.associate { it.name to it.accessor }

    private fun buildCollectionMap(ownerFqn: String): Map<String, String> = buildMap {
        for (cc in catalog.colorCollections) {
            if (cc.owner != ownerFqn) continue
            for ((prefix, method) in DYE_COLOR_ACCESSORS) {
                put("${prefix}_${cc.suffix}", "${cc.collectionField}.$method()")
            }
        }
        for (cu in catalog.copperCollections) {
            if (cu.owner != ownerFqn) continue
            put(cu.baseField, "${cu.collectionField}.weathering().unaffected()")
            put("EXPOSED_${cu.weatheredStem}", "${cu.collectionField}.weathering().exposed()")
            put("WEATHERED_${cu.weatheredStem}", "${cu.collectionField}.weathering().weathered()")
            put("OXIDIZED_${cu.weatheredStem}", "${cu.collectionField}.weathering().oxidized()")
            put("WAXED_${cu.baseField}", "${cu.collectionField}.waxed().unaffected()")
            put("WAXED_EXPOSED_${cu.weatheredStem}", "${cu.collectionField}.waxed().exposed()")
            put("WAXED_WEATHERED_${cu.weatheredStem}", "${cu.collectionField}.waxed().weathered()")
            put("WAXED_OXIDIZED_${cu.weatheredStem}", "${cu.collectionField}.waxed().oxidized()")
        }
    }

    override val registeredRuleIds: Set<String> = buildSet {
        add(RULE_TYPE_RENAME)
        add(RULE_MOVED_REGISTRY_FIELD)
        add(RULE_OBJECT_COLLECTION_FIELD)
        add(RULE_BLOCK_ITEM_TAGS)
        add(RULE_BLOCKPOS_CENTER)
        add(RULE_GUI_SCREEN)
        add(RULE_GUI_HUD)
        add(RULE_GUI_TOAST_MANAGER)
        add(RULE_MOB_EFFECT_INSTANTANEOUS)
        add(RULE_POST_SPAWN_PROCESSOR_APPLY)
        add(RULE_RUINED_PORTAL_PROPERTIES_RECORD)
        add(RULE_TAGS_PROVIDER_KEY)
        add(RULE_LEVEL_EXTRACTOR)
        add(RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT)
        add(RULE_PARSE_ERROR)
        catalog.refusedTypes.forEach { add(it.ruleId) }
    }

    init {
        require(context.source.platform == Neo262Rules.SOURCE_PLATFORM && context.target.platform == Neo262Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun newParser(): JavaParser = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
    )

    private fun process(project: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()
        val javaRoots = discoverJavaRoots(project)
        val parser = newParser()

        for (javaRoot in javaRoots) {
            val files = Files.walk(javaRoot).use { stream ->
                stream.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList()
            }
            for (file in files) {
                val before = file.readText()
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || !parsed.result.isPresent) {
                    val msg = parsed.problems.joinToString("; ") { it.message }
                    refusals += RuleRefusal(RULE_PARSE_ERROR, file, 1, "Failed to parse Java 25 source: $msg")
                    continue
                }
                val cu = parsed.result.get()
                val localChanged = transformUnit(file, cu, parser, changes, refusals)
                if (localChanged) {
                    val after = cu.toString()
                    if (after != before) {
                        val reparsed = parser.parse(after)
                        if (!reparsed.isSuccessful || !reparsed.result.isPresent) {
                            refusals += RuleRefusal(
                                RULE_PARSE_ERROR,
                                file,
                                1,
                                "Transformed source failed Java 25 reparse verification",
                            )
                        } else {
                            edits[file] = after
                        }
                    }
                }
            }
        }

        if (write && refusals.isEmpty()) {
            for ((file, content) in edits) {
                file.writeText(content)
            }
        }
        return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    private fun transformUnit(
        file: Path,
        cu: CompilationUnit,
        parser: JavaParser,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val locallyDeclared = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
        val imports = cu.imports.filter { !it.isAsterisk && !it.isStatic }.associateBy { it.nameAsString.substringAfterLast('.') }
        val packageName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val hasEntityTypeImport = imports["EntityType"]?.nameAsString == ENTITY_TYPE_FQN ||
            packageName == "net.minecraft.world.entity"
        val hasBlockEntityTypeImport = imports["BlockEntityType"]?.nameAsString == BLOCK_ENTITY_TYPE_FQN ||
            packageName == "net.minecraft.world.level.block.entity"
        val hasBlockPosImport = imports["BlockPos"]?.nameAsString == BLOCK_POS_FQN ||
            packageName == "net.minecraft.core"
        val hasMinecraftImport = imports["Minecraft"]?.nameAsString == MINECRAFT_FQN ||
            packageName == "net.minecraft.client"
        val hasGuiImport = imports["Gui"]?.nameAsString == GUI_FQN ||
            packageName == "net.minecraft.client.gui"
        val hasVertexFormatImport = imports["VertexFormat"]?.nameAsString == VERTEX_FORMAT_FQN ||
            packageName == "com.mojang.blaze3d.vertex"
        val hasBlocksImport = imports["Blocks"]?.nameAsString == BLOCKS_FQN ||
            packageName == "net.minecraft.world.level.block"
        val hasItemsImport = imports["Items"]?.nameAsString == ITEMS_FQN ||
            packageName == "net.minecraft.world.item"
        val hasMobEffectImport = imports["MobEffect"]?.nameAsString == MOB_EFFECT_FQN ||
            packageName == "net.minecraft.world.effect"
        val hasInstantMobEffectImport = imports["InstantenousMobEffect"]?.nameAsString == OLD_INSTANT_EFFECT_FQN ||
            imports["InstantaneousMobEffect"]?.nameAsString == NEW_INSTANT_EFFECT_FQN ||
            packageName == "net.minecraft.world.effect"
        val hasBlockTagsImport = imports["BlockTags"]?.nameAsString == BLOCK_TAGS_FQN ||
            packageName == "net.minecraft.tags"
        val hasItemTagsImport = imports["ItemTags"]?.nameAsString == ITEM_TAGS_FQN ||
            packageName == "net.minecraft.tags"
        val hasRuinedPortalPieceImport = imports["RuinedPortalPiece"]?.nameAsString == RUINED_PORTAL_PIECE_FQN ||
            imports["Properties"]?.nameAsString == "$RUINED_PORTAL_PIECE_FQN.Properties" ||
            packageName == "net.minecraft.world.level.levelgen.structure.structures"

        val importsToAdd = linkedSetOf<String>()
        var changed = false

        // 1. Check explicit refusals on imports and qualified type references.
        for (imp in cu.imports) {
            if (imp.isAsterisk) continue
            val fqn = imp.nameAsString
            refusedByFqn[fqn]?.let { sym ->
                refusals += RuleRefusal(sym.ruleId, file, imp.begin.map { it.line }.orElse(1), sym.reason)
            }
        }

        // 2. Rename imported types & nested types (`api-types.json` `types`).
        val renamesForUnit = mutableMapOf<String, Neo262TypeDelta>()
        for (imp in cu.findAll(ImportDeclaration::class.java)) {
            if (imp.isAsterisk || imp.isStatic) continue
            val fqn = imp.nameAsString
            val delta = typeRenamesByFqn[fqn] ?: continue
            val oldSimple = fqn.substringAfterLast('.')
            if (oldSimple in locallyDeclared) continue
            val targetFqn = delta.to.replace('$', '.')
            imp.setName(targetFqn)
            renamesForUnit[oldSimple] = delta
            changed = true
            changes += Change(
                file, imp.begin.map { it.line }.orElse(1),
                "Rename imported type $fqn -> $targetFqn",
                fqn, targetFqn, Confidence.HIGH, RULE_TYPE_RENAME,
            )
        }

        // Handle static imports of moved EntityType/BlockEntityType fields.
        for (imp in cu.findAll(ImportDeclaration::class.java)) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val fqn = imp.nameAsString
            val owner = fqn.substringBeforeLast('.')
            val member = fqn.substringAfterLast('.')
            val newOwner = when {
                owner == ENTITY_TYPE_FQN && member in entityTypeFields -> ENTITY_TYPES_FQN
                owner == BLOCK_ENTITY_TYPE_FQN && member in blockEntityTypeFields -> BLOCK_ENTITY_TYPES_FQN
                else -> null
            } ?: continue
            val targetFqn = "$newOwner.$member"
            imp.setName(targetFqn)
            changed = true
            changes += Change(
                file, imp.begin.map { it.line }.orElse(1),
                "Move static registry import $fqn -> $targetFqn",
                fqn, targetFqn, Confidence.HIGH, RULE_MOVED_REGISTRY_FIELD,
            )
        }

        // Rewrite qualified and simple ClassOrInterfaceType references.
        val typeRefs = cu.findAll(ClassOrInterfaceType::class.java).toList()
        for (typeRef in typeRefs) {
            val rawName = typeRef.nameWithScope
            val refused = refusedByFqn[rawName]
            if (refused != null) {
                refusals += RuleRefusal(refused.ruleId, file, typeRef.begin.map { it.line }.orElse(1), refused.reason)
                continue
            }
            // Handle VertexFormat.Mode / VertexFormat.IndexType and Gui.HeartType / Gui.ContextualInfo
            val expanded = when {
                rawName in typeRenamesByFqn -> rawName
                rawName == "VertexFormat.Mode" && hasVertexFormatImport && "VertexFormat" !in locallyDeclared ->
                    "$VERTEX_FORMAT_FQN.Mode"
                rawName == "VertexFormat.IndexType" && hasVertexFormatImport && "VertexFormat" !in locallyDeclared ->
                    "$VERTEX_FORMAT_FQN.IndexType"
                rawName == "Gui.HeartType" && hasGuiImport && "Gui" !in locallyDeclared ->
                    "$GUI_FQN.HeartType"
                rawName == "Gui.ContextualInfo" && hasGuiImport && "Gui" !in locallyDeclared ->
                    "$GUI_FQN.ContextualInfo"
                else -> null
            }
            if (expanded != null) {
                val delta = typeRenamesByFqn[expanded] ?: continue
                val targetFqn = delta.to.replace('$', '.')
                val newSimple = targetFqn.substringAfterLast('.')
                val useSimple = rawName == "VertexFormat.Mode" || rawName == "VertexFormat.IndexType"
                val useHudNested = rawName == "Gui.HeartType" || rawName == "Gui.ContextualInfo"
                if (useSimple) {
                    typeRef.removeScope()
                    typeRef.setName(newSimple)
                    importsToAdd += targetFqn
                } else if (useHudNested) {
                    typeRef.setScope(parser.parseClassOrInterfaceType("Hud").result.get())
                    typeRef.setName(newSimple)
                    importsToAdd += HUD_FQN
                } else {
                    val newScope = targetFqn.substringBeforeLast('.')
                    typeRef.setName(newSimple)
                    typeRef.setScope(parser.parseClassOrInterfaceType(newScope).result.get())
                }
                changed = true
                changes += Change(
                    file, typeRef.begin.map { it.line }.orElse(1),
                    "Rename type $rawName -> $targetFqn",
                    rawName, targetFqn, Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }
            if (!typeRef.scope.isPresent) {
                val simple = typeRef.nameAsString
                val delta = renamesForUnit[simple] ?: continue
                if (simple in locallyDeclared) continue
                val newSimple = delta.to.replace('$', '.').substringAfterLast('.')
                if (newSimple != simple) {
                    typeRef.setName(newSimple)
                    changed = true
                    changes += Change(
                        file, typeRef.begin.map { it.line }.orElse(1),
                        "Rename type reference $simple -> $newSimple",
                        simple, newSimple, Confidence.HIGH, RULE_TYPE_RENAME,
                    )
                }
            }
        }

        // 3. FieldAccessExpr rewrites (strictly scoped type checking):
        val fieldTypes = collectFieldTypes(cu)
        val fieldAccesses = cu.findAll(FieldAccessExpr::class.java).toList()
        for (fa in fieldAccesses) {
            if (fa.parentNode.isEmpty) continue
            val scopeStr = fa.scope.toString()
            val fieldName = fa.nameAsString

            // Fully-qualified static field access on a moved class (e.g. net.minecraft.advancements.CriteriaTriggers.SUMMONED_ENTITY)
            val movedScope = typeRenamesByFqn[scopeStr]
            if (movedScope != null) {
                val targetScope = movedScope.to.replace('$', '.')
                fa.setScope(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(targetScope).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rename qualified type scope $scopeStr -> $targetScope",
                    "$scopeStr.$fieldName", "$targetScope.$fieldName", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            // VertexFormat.Mode -> PrimitiveTopology, VertexFormat.IndexType -> IndexType (expression scope)
            if (fieldName == "Mode" && ((scopeStr == "VertexFormat" && hasVertexFormatImport && "VertexFormat" !in locallyDeclared) || scopeStr == VERTEX_FORMAT_FQN)) {
                val replacement = if (scopeStr == VERTEX_FORMAT_FQN) PRIMITIVE_TOPOLOGY_FQN else {
                    importsToAdd += PRIMITIVE_TOPOLOGY_FQN
                    "PrimitiveTopology"
                }
                fa.replace(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rename $scopeStr.Mode -> $PRIMITIVE_TOPOLOGY_FQN",
                    "$scopeStr.Mode", replacement, Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }
            if (fieldName == "IndexType" && ((scopeStr == "VertexFormat" && hasVertexFormatImport && "VertexFormat" !in locallyDeclared) || scopeStr == VERTEX_FORMAT_FQN)) {
                val replacement = if (scopeStr == VERTEX_FORMAT_FQN) INDEX_TYPE_FQN else {
                    importsToAdd += INDEX_TYPE_FQN
                    "IndexType"
                }
                fa.replace(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rename $scopeStr.IndexType -> $INDEX_TYPE_FQN",
                    "$scopeStr.IndexType", replacement, Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            // Gui.HeartType / Gui.ContextualInfo -> Hud.HeartType / Hud.ContextualInfo (expression scope)
            if ((fieldName == "HeartType" || fieldName == "ContextualInfo") &&
                ((scopeStr == "Gui" && hasGuiImport && "Gui" !in locallyDeclared) || scopeStr == GUI_FQN)
            ) {
                val newScope = if (scopeStr == GUI_FQN) HUD_FQN else {
                    importsToAdd += HUD_FQN
                    "Hud"
                }
                fa.setScope(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(newScope).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rename $scopeStr.$fieldName -> $newScope.$fieldName",
                    "$scopeStr.$fieldName", "$newScope.$fieldName", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            // Blocks.<COLOR/COPPER> -> Blocks.<COLLECTION>.<accessor>()
            val blockExprSuffix = blocksCollectionExprs[fieldName]
            if (blockExprSuffix != null &&
                ((scopeStr == "Blocks" && hasBlocksImport && "Blocks" !in locallyDeclared) || scopeStr == BLOCKS_FQN) &&
                !isAlreadyCollectionAccess(fa)
            ) {
                val replacement = "$scopeStr.$blockExprSuffix"
                fa.replace(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rewrite $scopeStr.$fieldName to $replacement",
                    "$scopeStr.$fieldName", replacement, Confidence.HIGH, RULE_OBJECT_COLLECTION_FIELD,
                )
                continue
            }

            // Items.<COLOR/COPPER> -> Items.<COLLECTION>.<accessor>()
            val itemExprSuffix = itemsCollectionExprs[fieldName]
            if (itemExprSuffix != null &&
                ((scopeStr == "Items" && hasItemsImport && "Items" !in locallyDeclared) || scopeStr == ITEMS_FQN) &&
                !isAlreadyCollectionAccess(fa)
            ) {
                val replacement = "$scopeStr.$itemExprSuffix"
                fa.replace(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rewrite $scopeStr.$fieldName to $replacement",
                    "$scopeStr.$fieldName", replacement, Confidence.HIGH, RULE_OBJECT_COLLECTION_FIELD,
                )
                continue
            }

            // BlockTags.<TAG> -> BlockItemTags.<TAG>.block()
            val blockTagAcc = blockTagToBlockItemAccessor[fieldName]
            if (blockTagAcc != null &&
                ((scopeStr == "BlockTags" && hasBlockTagsImport && "BlockTags" !in locallyDeclared) || scopeStr == BLOCK_TAGS_FQN)
            ) {
                val targetOwner = if (scopeStr == BLOCK_TAGS_FQN) BLOCK_ITEM_TAGS_FQN else {
                    importsToAdd += BLOCK_ITEM_TAGS_FQN
                    "BlockItemTags"
                }
                val replacement = "$targetOwner.$fieldName.$blockTagAcc()"
                fa.replace(parser.parseExpression<Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rewrite $scopeStr.$fieldName to $replacement",
                    "$scopeStr.$fieldName", replacement, Confidence.HIGH, RULE_BLOCK_ITEM_TAGS,
                )
                continue
            }

            // ItemTags.<TAG> -> BlockItemTags.<TAG>.item()
            val itemTagAcc = itemTagToBlockItemAccessor[fieldName]
            if (itemTagAcc != null &&
                ((scopeStr == "ItemTags" && hasItemTagsImport && "ItemTags" !in locallyDeclared) || scopeStr == ITEM_TAGS_FQN)
            ) {
                val targetOwner = if (scopeStr == ITEM_TAGS_FQN) BLOCK_ITEM_TAGS_FQN else {
                    importsToAdd += BLOCK_ITEM_TAGS_FQN
                    "BlockItemTags"
                }
                val replacement = "$targetOwner.$fieldName.$itemTagAcc()"
                fa.replace(parser.parseExpression<Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Rewrite $scopeStr.$fieldName to $replacement",
                    "$scopeStr.$fieldName", replacement, Confidence.HIGH, RULE_BLOCK_ITEM_TAGS,
                )
                continue
            }

            // RuinedPortalPiece.Properties record field reads -> accessor method calls
            if (fieldName in RUINED_PORTAL_PROPERTIES_FIELDS &&
                isRuinedPortalPropertiesReceiver(fa.scope, fa, fieldTypes, hasRuinedPortalPieceImport, locallyDeclared)
            ) {
                val parent = fa.parentNode.orElse(null)
                if (!(parent is AssignExpr && parent.target === fa)) {
                    val replacement = "${fa.scope}.$fieldName()"
                    fa.replace(parser.parseExpression<Expression>(replacement).result.get())
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Rewrite RuinedPortalPiece.Properties.$fieldName field read to record accessor $fieldName()",
                        "${fa.scope}.$fieldName", replacement, Confidence.HIGH, RULE_RUINED_PORTAL_PROPERTIES_RECORD,
                    )
                    continue
                }
            }

            // EntityType.<FIELD> -> EntityTypes.<FIELD>
            if (fieldName in entityTypeFields && ((scopeStr == "EntityType" && hasEntityTypeImport && "EntityType" !in locallyDeclared) || scopeStr == ENTITY_TYPE_FQN)) {
                val newScope = if (scopeStr == ENTITY_TYPE_FQN) ENTITY_TYPES_FQN else {
                    importsToAdd += ENTITY_TYPES_FQN
                    "EntityTypes"
                }
                fa.setScope(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(newScope).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Move field access $scopeStr.$fieldName -> $newScope.$fieldName",
                    "$scopeStr.$fieldName", "$newScope.$fieldName", Confidence.HIGH, RULE_MOVED_REGISTRY_FIELD,
                )
                continue
            }

            // BlockEntityType.<FIELD> -> BlockEntityTypes.<FIELD>
            if (fieldName in blockEntityTypeFields && ((scopeStr == "BlockEntityType" && hasBlockEntityTypeImport && "BlockEntityType" !in locallyDeclared) || scopeStr == BLOCK_ENTITY_TYPE_FQN)) {
                val newScope = if (scopeStr == BLOCK_ENTITY_TYPE_FQN) BLOCK_ENTITY_TYPES_FQN else {
                    importsToAdd += BLOCK_ENTITY_TYPES_FQN
                    "BlockEntityTypes"
                }
                fa.setScope(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(newScope).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Move field access $scopeStr.$fieldName -> $newScope.$fieldName",
                    "$scopeStr.$fieldName", "$newScope.$fieldName", Confidence.HIGH, RULE_MOVED_REGISTRY_FIELD,
                )
                continue
            }

            // Minecraft.levelRenderer.debugRenderer -> Minecraft.levelExtractor.debugRenderer
            if (fieldName == "debugRenderer" && fa.scope is FieldAccessExpr) {
                val inner = fa.scope as FieldAccessExpr
                if (inner.nameAsString == "levelRenderer" &&
                    isMinecraftReceiver(inner.scope, fa, fieldTypes, hasMinecraftImport, locallyDeclared)
                ) {
                    inner.setName("levelExtractor")
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Route Minecraft.levelRenderer.debugRenderer through Minecraft.levelExtractor",
                        "${inner.scope}.levelRenderer.debugRenderer",
                        "${inner.scope}.levelExtractor.debugRenderer",
                        Confidence.HIGH, RULE_LEVEL_EXTRACTOR,
                    )
                    continue
                }
            }

            // Minecraft.screen -> Minecraft.gui.screen() (or assignment -> gui.setScreen(value))
            if (fieldName == "screen" && isMinecraftReceiver(fa.scope, fa, fieldTypes, hasMinecraftImport, locallyDeclared)) {
                val parent = fa.parentNode.orElse(null)
                if (parent is AssignExpr && parent.target === fa && parent.operator == AssignExpr.Operator.ASSIGN) {
                    val expr = parser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                        "${fa.scope}.gui.setScreen(${parent.value})"
                    ).result.get()
                    parent.replace(expr)
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Rewrite Minecraft.screen assignment to gui.setScreen(...)",
                        "${fa.scope}.screen = ...", "${fa.scope}.gui.setScreen(...)", Confidence.HIGH, RULE_GUI_SCREEN,
                    )
                } else {
                    val expr = parser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                        "${fa.scope}.gui.screen()"
                    ).result.get()
                    fa.replace(expr)
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Rewrite Minecraft.screen to gui.screen()",
                        "${fa.scope}.screen", "${fa.scope}.gui.screen()", Confidence.HIGH, RULE_GUI_SCREEN,
                    )
                }
            }
        }

        // 4. MethodCallExpr rewrites:
        val calls = cu.findAll(MethodCallExpr::class.java).toList()
        for (call in calls) {
            if (call.parentNode.isEmpty) continue
            val scope = call.scope.orElse(null) ?: continue
            val name = call.nameAsString

            // Fully-qualified static call on a moved class (e.g. net.minecraft.commands.arguments.ColorArgument.color())
            val scopeStr = scope.toString()
            val movedCallScope = typeRenamesByFqn[scopeStr]
            if (movedCallScope != null) {
                val targetScope = movedCallScope.to.replace('$', '.')
                call.setScope(parser.parseExpression<com.github.javaparser.ast.expr.Expression>(targetScope).result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rename qualified static call scope $scopeStr -> $targetScope",
                    "$scopeStr.$name", "$targetScope.$name", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            if ((name == "getCenter" || name == "getBottomCenter") && call.arguments.isEmpty() &&
                isBlockPosReceiver(scope, call, fieldTypes, hasBlockPosImport, locallyDeclared)
            ) {
                val targetMethod = if (name == "getCenter") "atCenterOf" else "atBottomCenterOf"
                importsToAdd += VEC3_FQN
                val replacement = parser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                    "Vec3.$targetMethod($scope)"
                ).result.get()
                call.replace(replacement)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rewrite BlockPos.$name() to Vec3.$targetMethod(...)",
                    "$scope.$name()", "Vec3.$targetMethod($scope)", Confidence.HIGH, RULE_BLOCKPOS_CENTER,
                )
                continue
            }

            if (name in GUI_TO_HUD_METHODS &&
                isGuiReceiver(scope, call, fieldTypes, hasGuiImport, hasMinecraftImport, locallyDeclared)
            ) {
                val newScope = parser.parseExpression<com.github.javaparser.ast.expr.Expression>("$scope.hud").result.get()
                call.setScope(newScope)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Route Gui.$name through Gui.hud",
                    "$scope.$name", "$scope.hud.$name", Confidence.HIGH, RULE_GUI_HUD,
                )
                continue
            }

            if (name in MINECRAFT_TO_GUI_METHODS &&
                isMinecraftReceiver(scope, call, fieldTypes, hasMinecraftImport, locallyDeclared)
            ) {
                val newScope = parser.parseExpression<com.github.javaparser.ast.expr.Expression>("$scope.gui").result.get()
                call.setScope(newScope)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Route Minecraft.$name through Minecraft.gui",
                    "$scope.$name", "$scope.gui.$name", Confidence.HIGH, RULE_GUI_SCREEN,
                )
                continue
            }

            if (name == "getToastManager" && call.arguments.isEmpty() &&
                isMinecraftReceiver(scope, call, fieldTypes, hasMinecraftImport, locallyDeclared)
            ) {
                val replacement = parser.parseExpression<Expression>("$scope.gui.toastManager()").result.get()
                call.replace(replacement)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rewrite Minecraft.getToastManager() to Minecraft.gui.toastManager()",
                    "$scope.getToastManager()", "$scope.gui.toastManager()", Confidence.HIGH, RULE_GUI_TOAST_MANAGER,
                )
                continue
            }

            // EntityType.*StackConfig(...).accept(entity) -> .apply(entity) (PostSpawnProcessor in 26.2)
            if (name == "accept" && call.arguments.size == 1 &&
                isPostSpawnProcessorCall(scope, hasEntityTypeImport, locallyDeclared)
            ) {
                call.setName("apply")
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rewrite PostSpawnProcessor.accept(...) to apply(...)",
                    "accept", "apply", Confidence.HIGH, RULE_POST_SPAWN_PROCESSOR_APPLY,
                )
                continue
            }

            if (name == "getWaypointStyles" && call.arguments.isEmpty() &&
                isMinecraftReceiver(scope, call, fieldTypes, hasMinecraftImport, locallyDeclared)
            ) {
                val newScope = parser.parseExpression<com.github.javaparser.ast.expr.Expression>("$scope.gui.hud").result.get()
                call.setScope(newScope)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Route Minecraft.getWaypointStyles() through Minecraft.gui.hud",
                    "$scope.getWaypointStyles()", "$scope.gui.hud.getWaypointStyles()", Confidence.HIGH, RULE_GUI_HUD,
                )
                continue
            }

            if (((name == "isInstantenous" && call.arguments.isEmpty()) ||
                    (name == "applyInstantenousEffect" && call.arguments.size == 6)) &&
                isMobEffectReceiver(scope, call, fieldTypes, hasMobEffectImport, hasInstantMobEffectImport, locallyDeclared)
            ) {
                val targetName = if (name == "isInstantenous") "isInstantaneous" else "applyInstantaneousEffect"
                call.setName(targetName)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rename MobEffect.$name to $targetName",
                    name, targetName, Confidence.HIGH, RULE_MOB_EFFECT_INSTANTANEOUS,
                )
                continue
            }

            // Minecraft.levelRenderer.<method> -> Minecraft.levelExtractor.<method>
            if (scope is FieldAccessExpr && scope.nameAsString == "levelRenderer" &&
                isMinecraftReceiver(scope.scope, call, fieldTypes, hasMinecraftImport, locallyDeclared)
            ) {
                if (name in LEVEL_RENDERER_TO_EXTRACTOR_METHODS) {
                    scope.setName("levelExtractor")
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Route Minecraft.levelRenderer.$name through Minecraft.levelExtractor",
                        "${scope.scope}.levelRenderer.$name", "${scope.scope}.levelExtractor.$name",
                        Confidence.HIGH, RULE_LEVEL_EXTRACTOR,
                    )
                    continue
                }
                if (name == "blockChanged" && call.arguments.size == 5) {
                    val dropped = listOf(call.getArgument(0), call.getArgument(2), call.getArgument(3))
                    if (dropped.all(::isProvablySideEffectFree)) {
                        val posArg = call.getArgument(1)
                        val flagsArg = call.getArgument(4)
                        val replacement = parser.parseExpression<Expression>(
                            "${scope.scope}.levelExtractor.blockChanged($posArg, $flagsArg)"
                        ).result.get()
                        call.replace(replacement)
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Rewrite Minecraft.levelRenderer.blockChanged(5 args) to levelExtractor.blockChanged(pos, flags)",
                            "$scope.blockChanged(...)", "${scope.scope}.levelExtractor.blockChanged($posArg, $flagsArg)",
                            Confidence.HIGH, RULE_LEVEL_EXTRACTOR,
                        )
                    } else {
                        refusals += RuleRefusal(
                            RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT,
                            file,
                            call.begin.map { it.line }.orElse(1),
                            "[EVALUATION_ORDER_UNSAFE] LevelRenderer#blockChanged dropped arguments may have side effects; refusing automatic rewrite to LevelExtractor#blockChanged(BlockPos, int).",
                        )
                    }
                    continue
                }
            }

            // IntrinsicHolderTagsProvider -> TagsProvider<T>: wrap TagAppender.add/addOptional element args with .builtInRegistryHolder().key()
            if ((name == "add" || name == "addOptional") && call.arguments.isNotEmpty() &&
                isTagAppenderChain(scope) &&
                isInsideIntrinsicTagsProvider(call, imports, packageName, locallyDeclared)
            ) {
                var wrappedAny = false
                for (i in 0 until call.arguments.size) {
                    val arg = call.getArgument(i)
                    if (isAlreadyResourceKeyArg(arg)) continue
                    val wrappedExpr = when (arg) {
                        is NameExpr, is FieldAccessExpr, is MethodCallExpr -> "$arg.builtInRegistryHolder().key()"
                        else -> "($arg).builtInRegistryHolder().key()"
                    }
                    call.setArgument(i, parser.parseExpression<Expression>(wrappedExpr).result.get())
                    wrappedAny = true
                }
                if (wrappedAny) {
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Convert TagAppender.$name element arguments to ResourceKey via builtInRegistryHolder().key()",
                        "$name(...)", "$name(...builtInRegistryHolder().key())",
                        Confidence.HIGH, RULE_TAGS_PROVIDER_KEY,
                    )
                }
            }
        }

        // 4b. MethodDeclaration overrides on MobEffect / InstantaneousMobEffect subclasses:
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!extendsMobEffect(cls, hasMobEffectImport, hasInstantMobEffectImport, locallyDeclared)) continue
            for (method in cls.methods) {
                val mName = method.nameAsString
                val targetName = when {
                    mName == "isInstantenous" && method.parameters.isEmpty() -> "isInstantaneous"
                    mName == "applyInstantenousEffect" && method.parameters.size == 6 -> "applyInstantaneousEffect"
                    else -> null
                } ?: continue
                method.setName(targetName)
                changed = true
                changes += Change(
                    file, method.begin.map { it.line }.orElse(1),
                    "Rename overridden MobEffect#$mName to $targetName",
                    mName, targetName, Confidence.HIGH, RULE_MOB_EFFECT_INSTANTANEOUS,
                )
            }
        }

        // 5. Add any required target imports if not already present (and not in same package).
        val existingImports = cu.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
        for (impFqn in importsToAdd) {
            if (impFqn in existingImports) continue
            if (impFqn.substringBeforeLast('.') == packageName) continue
            cu.addImport(impFqn)
            changed = true
        }
        return changed
    }

    private fun collectFieldTypes(cu: CompilationUnit): Map<String, String> {
        val map = mutableMapOf<String, String>()
        cu.findAll(FieldDeclaration::class.java).forEach { f ->
            val typeName = f.elementType.asString()
            f.variables.forEach { v -> map[v.nameAsString] = typeName }
        }
        return map
    }

    private fun resolveScopedVarType(
        varName: String,
        node: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
    ): String? {
        // Walk enclosing callable (method/constructor) for local vars and parameters before falling back to fields.
        val callable = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .firstOrNull { it is com.github.javaparser.ast.body.CallableDeclaration<*> } as? com.github.javaparser.ast.body.CallableDeclaration<*>
        if (callable != null) {
            val local = callable.findAll(VariableDeclarator::class.java)
                .firstOrNull { it.nameAsString == varName }
            if (local != null) return local.type.asString()
            val param = callable.parameters.firstOrNull { it.nameAsString == varName }
            if (param != null) return param.type.asString()
        }
        return fieldTypes[varName]
    }

    private fun matchesType(typeName: String?, simple: String, fqn: String, hasImport: Boolean, locallyDeclared: Set<String>): Boolean =
        typeName != null && (typeName == fqn || (typeName == simple && hasImport && simple !in locallyDeclared))

    private fun isProvablySideEffectFree(expr: Expression): Boolean = when (expr) {
        is LiteralExpr, is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> isProvablySideEffectFree(expr.scope)
        else -> false
    }

    private fun isTagAppenderChain(expr: Expression): Boolean {
        var cur: Expression? = expr
        while (cur is MethodCallExpr) {
            if (cur.nameAsString == "tag") return true
            if (cur.nameAsString !in TAG_APPENDER_CHAIN_METHODS) return false
            cur = cur.scope.orElse(null)
        }
        return false
    }

    private fun isInsideIntrinsicTagsProvider(
        node: com.github.javaparser.ast.Node,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        locallyDeclared: Set<String>,
    ): Boolean {
        val enclosing = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return enclosing.extendedTypes.any { ext ->
            val raw = ext.nameWithScope
            if (raw in INTRINSIC_TAGS_PROVIDER_FQNS) return@any true
            val simple = raw.substringAfterLast('.')
            if (simple in locallyDeclared) return@any false
            val importedFqn = imports[simple]?.nameAsString
            (importedFqn != null && importedFqn in INTRINSIC_TAGS_PROVIDER_FQNS) ||
                ("$packageName.$simple" in INTRINSIC_TAGS_PROVIDER_FQNS)
        }
    }

    private fun isAlreadyResourceKeyArg(arg: Expression): Boolean {
        val s = arg.toString()
        if (s.endsWith(".key()") || s.endsWith(".getKey()") || s.contains("ResourceKey.")) return true
        if (arg is FieldAccessExpr) {
            val ownerSimple = arg.scope.toString().substringAfterLast('.')
            if (ownerSimple in VANILLA_IDS_CLASSES) return true
        }
        return false
    }

    private fun isAlreadyCollectionAccess(fa: FieldAccessExpr): Boolean {
        val parent = fa.parentNode.orElse(null)
        return parent is MethodCallExpr && parent.scope.orElse(null) === fa &&
            parent.nameAsString in COLLECTION_RECEIVER_METHODS
    }

    private fun extendsMobEffect(
        cls: ClassOrInterfaceDeclaration,
        hasMobEffectImport: Boolean,
        hasInstantMobEffectImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        return cls.extendedTypes.any { ext ->
            val name = ext.nameWithScope
            name == MOB_EFFECT_FQN ||
                name == OLD_INSTANT_EFFECT_FQN ||
                name == NEW_INSTANT_EFFECT_FQN ||
                (name == "MobEffect" && hasMobEffectImport && "MobEffect" !in locallyDeclared) ||
                ((name == "InstantenousMobEffect" || name == "InstantaneousMobEffect") &&
                    hasInstantMobEffectImport && name !in locallyDeclared)
        }
    }

    private fun isPostSpawnProcessorCall(
        scope: Expression,
        hasEntityTypeImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope !is MethodCallExpr) return false
        if (scope.nameAsString !in POST_SPAWN_FACTORY_METHODS) return false
        val owner = scope.scope.orElse(null)?.toString() ?: return false
        return owner == ENTITY_TYPE_FQN || (owner == "EntityType" && hasEntityTypeImport && "EntityType" !in locallyDeclared)
    }

    private fun isRuinedPortalPropertiesReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasRuinedPortalPieceImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        val varType = when {
            scope is NameExpr -> resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            scope is FieldAccessExpr && scope.scope is ThisExpr -> fieldTypes[scope.nameAsString]
            else -> null
        } ?: return false
        return varType == "$RUINED_PORTAL_PIECE_FQN.Properties" ||
            (hasRuinedPortalPieceImport && (varType == "RuinedPortalPiece.Properties" ||
                (varType == "Properties" && "Properties" !in locallyDeclared)))
    }

    private fun isMobEffectReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasMobEffectImport: Boolean,
        hasInstantMobEffectImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is SuperExpr || scope is ThisExpr) {
            val enclosing = site.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
            return extendsMobEffect(enclosing, hasMobEffectImport, hasInstantMobEffectImport, locallyDeclared)
        }
        if (scope is MethodCallExpr && scope.nameAsString == "value" && scope.arguments.isEmpty()) {
            val holderScope = scope.scope.orElse(null)
            val holderType = when {
                holderScope is NameExpr -> resolveScopedVarType(holderScope.nameAsString, site, fieldTypes)
                holderScope is FieldAccessExpr && holderScope.scope is ThisExpr -> fieldTypes[holderScope.nameAsString]
                else -> null
            }
            if (holderType != null && (holderType.contains("MobEffect") || holderType.contains("InstantenousMobEffect") || holderType.contains("InstantaneousMobEffect"))) {
                return hasMobEffectImport || hasInstantMobEffectImport || holderType.contains(MOB_EFFECT_FQN)
            }
            // Map.Entry<Holder<MobEffect>, ...>.getKey().value() when MobEffect is imported
            if (holderScope is MethodCallExpr && holderScope.nameAsString in setOf("getKey", "getValue") &&
                (hasMobEffectImport || hasInstantMobEffectImport)
            ) {
                return true
            }
        }
        val varType = when {
            scope is NameExpr -> resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            scope is FieldAccessExpr && scope.scope is ThisExpr -> fieldTypes[scope.nameAsString]
            else -> null
        } ?: return false
        return matchesType(varType, "MobEffect", MOB_EFFECT_FQN, hasMobEffectImport, locallyDeclared) ||
            matchesType(varType, "InstantenousMobEffect", OLD_INSTANT_EFFECT_FQN, hasInstantMobEffectImport, locallyDeclared) ||
            matchesType(varType, "InstantaneousMobEffect", NEW_INSTANT_EFFECT_FQN, hasInstantMobEffectImport, locallyDeclared)
    }

    private fun isBlockPosReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasBlockPosImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is NameExpr) {
            return matchesType(resolveScopedVarType(scope.nameAsString, site, fieldTypes), "BlockPos", BLOCK_POS_FQN, hasBlockPosImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.scope is ThisExpr) {
            return matchesType(fieldTypes[scope.nameAsString], "BlockPos", BLOCK_POS_FQN, hasBlockPosImport, locallyDeclared)
        }
        if (scope is ObjectCreationExpr) {
            val t = scope.type.nameWithScope
            return t == BLOCK_POS_FQN || (t == "BlockPos" && hasBlockPosImport && "BlockPos" !in locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.nameAsString == "ZERO") {
            val owner = scope.scope.toString()
            return owner == BLOCK_POS_FQN || (owner == "BlockPos" && hasBlockPosImport && "BlockPos" !in locallyDeclared)
        }
        return false
    }

    private fun isMinecraftReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasMinecraftImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is NameExpr) {
            return matchesType(resolveScopedVarType(scope.nameAsString, site, fieldTypes), "Minecraft", MINECRAFT_FQN, hasMinecraftImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.scope is ThisExpr) {
            return matchesType(fieldTypes[scope.nameAsString], "Minecraft", MINECRAFT_FQN, hasMinecraftImport, locallyDeclared)
        }
        if (scope is MethodCallExpr && scope.nameAsString == "getInstance") {
            val callScope = scope.scope.orElse(null)?.toString() ?: return false
            return callScope == MINECRAFT_FQN || (callScope == "Minecraft" && hasMinecraftImport && "Minecraft" !in locallyDeclared)
        }
        return false
    }

    private fun isGuiReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasGuiImport: Boolean,
        hasMinecraftImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is NameExpr) {
            return matchesType(resolveScopedVarType(scope.nameAsString, site, fieldTypes), "Gui", GUI_FQN, hasGuiImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.scope is ThisExpr) {
            return matchesType(fieldTypes[scope.nameAsString], "Gui", GUI_FQN, hasGuiImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.nameAsString == "gui") {
            return isMinecraftReceiver(scope.scope, site, fieldTypes, hasMinecraftImport, locallyDeclared)
        }
        return false
    }

    private fun discoverJavaRoots(project: Path): List<Path> {
        val modRoot = GradleModLayout.modModule(project)
        return listOf(
            modRoot.resolve("src/main/java"),
            modRoot.resolve("src/client/java"),
            project.resolve("src/main/java"),
        ).distinct().filter { it.isDirectory() }
    }

    companion object {
        const val RULE_TYPE_RENAME = "neo262-type-rename"
        const val RULE_MOVED_REGISTRY_FIELD = "neo262-moved-registry-field"
        const val RULE_OBJECT_COLLECTION_FIELD = "neoforge-26.1.2-to-neoforge-26.2.api.object-collection-field"
        const val RULE_BLOCK_ITEM_TAGS = "neoforge-26.1.2-to-neoforge-26.2.api.block-item-tags"
        const val RULE_BLOCKPOS_CENTER = "neo262-blockpos-center"
        const val RULE_GUI_SCREEN = "neo262-gui-screen"
        const val RULE_GUI_HUD = "neo262-gui-hud"
        const val RULE_GUI_TOAST_MANAGER = "neoforge-26.1.2-to-neoforge-26.2.api.gui-toast-manager"
        const val RULE_MOB_EFFECT_INSTANTANEOUS = "neoforge-26.1.2-to-neoforge-26.2.api.mob-effect-instantaneous-rename"
        const val RULE_POST_SPAWN_PROCESSOR_APPLY = "neoforge-26.1.2-to-neoforge-26.2.api.post-spawn-processor-apply"
        const val RULE_RUINED_PORTAL_PROPERTIES_RECORD = "neoforge-26.1.2-to-neoforge-26.2.api.ruined-portal-properties-record"
        const val RULE_TAGS_PROVIDER_KEY = "neoforge-26.1.2-to-neoforge-26.2.api.tags-provider-resource-key"
        const val RULE_LEVEL_EXTRACTOR = "neoforge-26.1.2-to-neoforge-26.2.api.level-renderer-to-extractor"
        const val RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT = "neoforge-26.1.2-to-neoforge-26.2.refuse.level-renderer-block-changed-side-effect"
        const val RULE_PARSE_ERROR = "neo262-java25-parse-error"

        internal fun loadCatalog(): Neo262ApiCatalog =
            Json { ignoreUnknownKeys = false }.decodeFromString<Neo262ApiCatalog>(
                requireNotNull(Neo262ApiPass::class.java.getResourceAsStream("/rules/neoforge2612to262/api-types.json")) {
                    "Missing /rules/neoforge2612to262/api-types.json"
                }.bufferedReader().use { it.readText() }
            ).also { loaded ->
                require(loaded.from == Neo262Rules.SOURCE_PLATFORM && loaded.to == Neo262Rules.TARGET_PLATFORM) {
                    "api-types.json route mismatch: ${loaded.from} -> ${loaded.to}"
                }
            }

        private const val ENTITY_TYPE_FQN = "net.minecraft.world.entity.EntityType"
        private const val ENTITY_TYPES_FQN = "net.minecraft.world.entity.EntityTypes"
        private const val BLOCK_ENTITY_TYPE_FQN = "net.minecraft.world.level.block.entity.BlockEntityType"
        private const val BLOCK_ENTITY_TYPES_FQN = "net.minecraft.world.level.block.entity.BlockEntityTypes"
        private const val BLOCKS_FQN = "net.minecraft.world.level.block.Blocks"
        private const val ITEMS_FQN = "net.minecraft.world.item.Items"
        private const val BLOCK_TAGS_FQN = "net.minecraft.tags.BlockTags"
        private const val ITEM_TAGS_FQN = "net.minecraft.tags.ItemTags"
        private const val BLOCK_ITEM_TAGS_FQN = "net.minecraft.tags.BlockItemTags"
        private const val RUINED_PORTAL_PIECE_FQN = "net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece"
        private const val BLOCK_POS_FQN = "net.minecraft.core.BlockPos"
        private const val VEC3_FQN = "net.minecraft.world.phys.Vec3"
        private const val MINECRAFT_FQN = "net.minecraft.client.Minecraft"
        private const val GUI_FQN = "net.minecraft.client.gui.Gui"
        private const val HUD_FQN = "net.minecraft.client.gui.Hud"
        private const val MOB_EFFECT_FQN = "net.minecraft.world.effect.MobEffect"
        private const val OLD_INSTANT_EFFECT_FQN = "net.minecraft.world.effect.InstantenousMobEffect"
        private const val NEW_INSTANT_EFFECT_FQN = "net.minecraft.world.effect.InstantaneousMobEffect"
        private const val VERTEX_FORMAT_FQN = "com.mojang.blaze3d.vertex.VertexFormat"
        private const val PRIMITIVE_TOPOLOGY_FQN = "com.mojang.blaze3d.PrimitiveTopology"
        private const val INDEX_TYPE_FQN = "com.mojang.blaze3d.IndexType"

        private val MINECRAFT_TO_GUI_METHODS = setOf("setScreen", "setOverlay", "openChatScreen")
        private val POST_SPAWN_FACTORY_METHODS = setOf(
            "createDefaultStackConfig",
            "appendDefaultStackConfig",
            "appendComponentsConfig",
            "appendCustomEntityStackConfig",
        )
        private val RUINED_PORTAL_PROPERTIES_FIELDS = setOf(
            "cold", "mossiness", "airPocket", "overgrown", "vines", "replaceWithBlackstone",
        )
        private val LEVEL_RENDERER_TO_EXTRACTOR_METHODS = setOf(
            "setBlocksDirty",
            "setSectionDirtyWithNeighbors",
            "setSectionRangeDirty",
            "setSectionDirty",
        )
        private val TAG_APPENDER_CHAIN_METHODS = setOf(
            "add", "addTag", "addTags", "addOptional", "addOptionalTag", "addAll", "replace", "remove",
        )
        private val INTRINSIC_TAGS_PROVIDER_FQNS = setOf(
            "net.neoforged.neoforge.common.data.BlockTagsProvider",
            "net.neoforged.neoforge.common.data.ItemTagsProvider",
            "net.minecraft.data.tags.EntityTypeTagsProvider",
            "net.minecraft.data.tags.FluidTagsProvider",
            "net.minecraft.data.tags.GameEventTagsProvider",
            "net.minecraft.data.tags.VanillaBlockTagsProvider",
            "net.minecraft.data.tags.VanillaItemTagsProvider",
        )
        private val VANILLA_IDS_CLASSES = setOf(
            "BlockIds", "ItemIds", "BlockItemIds", "EntityTypeIds", "BlockEntityTypeIds", "FluidIds", "PotionIds",
        )
        private val GUI_TO_HUD_METHODS = setOf(
            "clearCache",
            "clearTitles",
            "extractDebugOverlay",
            "extractDeferredSubtitles",
            "extractRenderState",
            "extractSavingIndicator",
            "getBossOverlay",
            "getChat",
            "getDebugOverlay",
            "getFont",
            "getGuiTicks",
            "getSpectatorGui",
            "getTabList",
            "onDisconnected",
            "resetTitleTimes",
            "setNowPlaying",
            "setOverlayMessage",
            "setSubtitle",
            "setTimes",
            "setTitle",
            "tick",
        )
        private val COLLECTION_RECEIVER_METHODS = setOf(
            "weathering", "waxed", "asList", "forEach", "map", "apply", "zipUnwaxedWaxed", "pick",
            "white", "orange", "magenta", "lightBlue", "yellow", "lime", "pink", "gray",
            "lightGray", "cyan", "purple", "blue", "brown", "green", "red", "black",
        )
        private val DYE_COLOR_ACCESSORS = listOf(
            "WHITE" to "white",
            "ORANGE" to "orange",
            "MAGENTA" to "magenta",
            "LIGHT_BLUE" to "lightBlue",
            "YELLOW" to "yellow",
            "LIME" to "lime",
            "PINK" to "pink",
            "GRAY" to "gray",
            "LIGHT_GRAY" to "lightGray",
            "CYAN" to "cyan",
            "PURPLE" to "purple",
            "BLUE" to "blue",
            "BROWN" to "brown",
            "GREEN" to "green",
            "RED" to "red",
            "BLACK" to "black",
        )
    }
}
