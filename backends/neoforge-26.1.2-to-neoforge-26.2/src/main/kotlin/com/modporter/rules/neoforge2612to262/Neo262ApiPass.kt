package com.modporter.rules.neoforge2612to262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.AnnotationDeclaration
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.SwitchExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.DoStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.LabeledStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.SwitchStmt
import com.github.javaparser.ast.stmt.SynchronizedStmt
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.stmt.WhileStmt
import com.github.javaparser.ast.stmt.YieldStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.zip.GZIPInputStream
import kotlin.io.path.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private typealias FieldTypes = IdentityHashMap<Node, Map<String, String>>
private typealias StaticOwners = Lazy<Map<String, List<TypeDeclaration<*>>>>

@Serializable
internal data class Neo262MixinTargetEntry(
    val sourceClass: String = "",
    val removedMethods: Map<String, String> = emptyMap(),
    val removedFields: Map<String, String> = emptyMap(),
    val removedMethodDescs: List<String> = emptyList(),
)

@Serializable
internal data class Neo262MixinTargetIndex(
    val schema: String,
    val sourceSha256: String,
    val targetSha256: String,
    val targetClassCount: Int = 0,
    val targets: Map<String, Neo262MixinTargetEntry> = emptyMap(),
)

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
        uniqueOwners(catalog.types) { it.from }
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
        add(RULE_OPTIONS_HIDE_GUI_READ)
        add(RULE_GAME_RENDERER_MAIN_CAMERA)
        add(RULE_MINECRAFT_MAIN_RENDER_TARGET)
        add(RULE_MODEL_RENDER_TO_BUFFER_COLOR)
        add(RULE_I18N_EXISTS)
        add(RULE_CORELIB_FONT_COLOR)
        add(RULE_REFUSE_CORELIB_FONT_COLOR)
        add(RULE_REMOVED_WILDCARD_IMPORT)
        add(RULE_GEODE_BLOCK_SETTINGS_HOLDER_SET)
        add(RULE_ENTITY_SUB_PREDICATE_CODEC)
        add(RULE_MOB_EFFECT_INSTANTANEOUS)
        add(RULE_POST_SPAWN_PROCESSOR_APPLY)
        add(RULE_RUINED_PORTAL_PROPERTIES_RECORD)
        add(RULE_TAGS_PROVIDER_KEY)
        add(RULE_LEVEL_EXTRACTOR)
        add(RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT)
        add(RULE_REFUSE_OPTIONS_HIDE_GUI)
        add(RULE_REFUSE_NEOFORGE_NAMETAG_DISTANCE)
        add(RULE_REFUSE_EDITBOX_SET_FILTER)
        add(RULE_REFUSE_TREE_CONFIG_BUILDER_5ARG)
        add(RULE_REFUSE_GEODE_BLOCK_SETTINGS_TAG)
        add(RULE_REFUSE_MIXIN_MISSING_TARGET)
        add(RULE_REFUSE_PATTERN_SCOPE)
        add(RULE_PARSE_ERROR)
        catalog.refusedTypes.forEach { add(it.ruleId) }
    }

    init {
        require(context.source.platform == Neo262Rules.SOURCE_PLATFORM && context.target.platform == Neo262Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = Neo262Project(projectDir).single(false, ::plan)
    override fun apply(projectDir: Path) = Neo262Project(projectDir).single(true, ::plan)

    private fun newParser(): JavaParser = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
    )

    internal fun plan(project: Path, view: Neo262Project): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val edits = linkedMapOf<Path, String>()
        val javaRoots = discoverJavaRoots(project)
        val parser = newParser()
        val hasCoreLib = Neo262Coordinates(context).hasPairedCoreLib(project, view)

        val sources = javaRoots.map { javaRoot ->
            Files.walk(javaRoot).use { stream ->
                stream.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList()
            }
        }
        // Only index original source when a single static import competes with
        // an on-demand Mixin type. Resolution must not depend on file order.
        val staticOwners: StaticOwners = lazy {
            sources.flatten().flatMap { source ->
                val parsed = parser.parse(view.read(source))
                if (!parsed.isSuccessful) return@flatMap emptyList()
                val unit = parsed.result.orElse(null) ?: return@flatMap emptyList()
                unit.findAll(TypeDeclaration::class.java).mapNotNull { owner ->
                    val fqn = owner.fullyQualifiedName.orElse(null) ?: return@mapNotNull null
                    fqn to owner
                }
            }.groupBy({ it.first }, { it.second })
        }
        for (files in sources) {
            for (file in files) {
                val before = view.read(file)
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || !parsed.result.isPresent) {
                    refusals += RuleRefusal(RULE_PARSE_ERROR, file, 1, "Failed to parse Java 25 source.")
                    continue
                }
                val cu = parsed.result.get()
                val unitChanges = mutableListOf<Change>()
                val localChanged = try {
                    transformUnit(file, cu, parser, unitChanges, refusals, hasCoreLib, staticOwners)
                } catch (failure: UncertainPatternScope) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_PATTERN_SCOPE, file, failure.site.begin.map { it.line }.orElse(1),
                        "Cannot prove pattern variable scope for receiver '${failure.receiver}' after a guard.",
                    )
                    continue
                }
                changes += unitChanges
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

        view.stage(edits)
        return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    private fun transformUnit(
        file: Path,
        cu: CompilationUnit,
        parser: JavaParser,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        hasCoreLib: Boolean,
        staticOwners: StaticOwners,
    ): Boolean {
        // Import edits affect the whole file. Resolve individual references at their use sites.
        val declarations = cu.findAll(TypeDeclaration::class.java)
        val declaredInUnit = declarations.map { it.nameAsString }.toSet()
        fun visibleTypes(site: Node) =
            if (declarations.size == cu.types.size) declaredInUnit else declaredTypesAt(site)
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
        val hasOptionsImport = imports["Options"]?.nameAsString == OPTIONS_FQN ||
            packageName == "net.minecraft.client"
        val hasGameRendererImport = imports["GameRenderer"]?.nameAsString == GAME_RENDERER_FQN ||
            packageName == "net.minecraft.client.renderer"
        val hasNeoForgeModImport = imports["NeoForgeMod"]?.nameAsString == NEOFORGE_MOD_FQN ||
            packageName == "net.neoforged.neoforge.common"
        val hasEditBoxImport = imports["EditBox"]?.nameAsString == EDIT_BOX_FQN ||
            packageName == "net.minecraft.client.gui.components"
        val hasPoseStackImport = imports["PoseStack"]?.nameAsString == POSE_STACK_FQN
        val hasVertexConsumerImport = imports["VertexConsumer"]?.nameAsString == VERTEX_CONSUMER_FQN
        val hasI18nImport = imports["I18n"]?.nameAsString == I18N_FQN ||
            packageName == "net.minecraft.client.resources.language"
        val hasTreeConfigImport = imports["TreeConfiguration"]?.nameAsString == TREE_CONFIG_FQN ||
            packageName == "net.minecraft.world.level.levelgen.feature.configurations"
        val hasTreeConfigBuilderImport = imports["TreeConfigurationBuilder"]?.nameAsString == "$TREE_CONFIG_FQN.TreeConfigurationBuilder" ||
            packageName == "net.minecraft.world.level.levelgen.feature.configurations"
        val hasGeodeBlockSettingsImport = imports["GeodeBlockSettings"]?.nameAsString == GEODE_BLOCK_SETTINGS_FQN ||
            packageName == "net.minecraft.world.level.levelgen"
        val hasBootstrapContextImport = imports["BootstrapContext"]?.nameAsString == BOOTSTRAP_CONTEXT_FQN ||
            packageName == "net.minecraft.data.worldgen"
        val hasHolderGetterImport = imports["HolderGetter"]?.nameAsString == HOLDER_GETTER_FQN ||
            packageName == "net.minecraft.core"
        val hasEntitySubPredicateImport = imports["EntitySubPredicate"]?.nameAsString in ENTITY_SUB_PREDICATE_FQNS ||
            packageName == "net.minecraft.advancements.predicates.entity" ||
            packageName == "net.minecraft.advancements.criterion"

        val importsToAdd = linkedSetOf<String>()
        var changed = false

        // 1. Check explicit refusals on imports and qualified type references.
        for (imp in cu.imports) {
            if (imp.isAsterisk) continue
            val fqn = imp.nameAsString
            if (imp.isStatic && fqn == "$NEOFORGE_MOD_FQN.NAMETAG_DISTANCE") {
                refusals += RuleRefusal(
                    RULE_REFUSE_NEOFORGE_NAMETAG_DISTANCE,
                    file,
                    imp.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] NeoForgeMod.NAMETAG_DISTANCE was removed in NeoForge 26.2; vanilla Attributes.NAME_TAG_DISTANCE changes registry ID (neoforge:nametag_distance -> minecraft:name_tag_distance) and clamp range (32768.0 -> 512.0).",
                )
                continue
            }
            refusedByFqn[fqn]?.let { sym ->
                refusals += RuleRefusal(sym.ruleId, file, imp.begin.map { it.line }.orElse(1), sym.reason)
            }
        }

        // 2. Rename imported types & nested types (`api-types.json` `types`), deduplicating merged targets (e.g. SourceFactor/DestFactor -> BlendFactor).
        val renamesForUnit = mutableMapOf<String, Neo262TypeDelta>()
        val seenNonStaticImports = cu.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toMutableSet()
        for (imp in cu.findAll(ImportDeclaration::class.java).toList()) {
            if (imp.isAsterisk || imp.isStatic) continue
            val fqn = imp.nameAsString
            val delta = typeRenamesByFqn[fqn] ?: continue
            val oldSimple = fqn.substringAfterLast('.')
            if (oldSimple in declaredInUnit) continue
            val targetFqn = delta.to.replace('$', '.')
            seenNonStaticImports.remove(fqn)
            if (targetFqn in seenNonStaticImports) {
                imp.remove()
            } else {
                imp.setName(targetFqn)
                seenNonStaticImports.add(targetFqn)
            }
            renamesForUnit[oldSimple] = delta
            changed = true
            changes += Change(
                file, imp.begin.map { it.line }.orElse(1),
                "Rename imported type $fqn -> $targetFqn",
                fqn, targetFqn, Confidence.HIGH, RULE_TYPE_RENAME,
            )
        }

        // 2b. Expand wildcard imports of packages completely removed in 26.2 (e.g. net.minecraft.advancements.criterion.*)
        for (imp in cu.findAll(ImportDeclaration::class.java).toList()) {
            if (!imp.isAsterisk || imp.isStatic) continue
            val pkg = imp.nameAsString
            if (pkg !in REMOVED_WILDCARD_PACKAGES) continue
            val candidateNames = linkedSetOf<String>()
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                var root = t
                while (root.scope.isPresent) root = root.scope.get()
                candidateNames += root.nameAsString
            }
            for (ne in cu.findAll(NameExpr::class.java)) {
                candidateNames += ne.nameAsString
            }
            val expandedTargets = linkedSetOf<String>()
            for (simple in candidateNames) {
                if (simple in declaredInUnit || simple in imports) continue
                val delta = typeRenamesByFqn["$pkg.$simple"] ?: continue
                val targetFqn = delta.to.replace('$', '.')
                expandedTargets += targetFqn
                importsToAdd += targetFqn
                renamesForUnit[simple] = delta
            }
            imp.remove()
            changed = true
            changes += Change(
                file, imp.begin.map { it.line }.orElse(1),
                "Expand removed wildcard import $pkg.* to ${expandedTargets.size} target import(s)",
                "import $pkg.*;", expandedTargets.joinToString(", "), Confidence.HIGH, RULE_REMOVED_WILDCARD_IMPORT,
            )
        }

        // 2c. Explicit refusal: removed 5-arg TreeConfiguration.TreeConfigurationBuilder constructor
        for (ctor in cu.findAll(ObjectCreationExpr::class.java)) {
            if (ctor.arguments.size != 5) continue
            val locallyDeclared = visibleTypes(ctor)
            val typeName = ctor.type.nameWithScope
            val isTreeBuilder = when (typeName) {
                "$TREE_CONFIG_FQN.TreeConfigurationBuilder" -> true
                "TreeConfiguration.TreeConfigurationBuilder" -> hasTreeConfigImport && "TreeConfiguration" !in locallyDeclared
                "TreeConfigurationBuilder" -> hasTreeConfigBuilderImport && "TreeConfigurationBuilder" !in locallyDeclared
                else -> false
            }
            if (isTreeBuilder) {
                refusals += RuleRefusal(
                    RULE_REFUSE_TREE_CONFIG_BUILDER_5ARG,
                    file,
                    ctor.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] 5-arg TreeConfiguration.TreeConfigurationBuilder was removed in 26.2 because PLACE_BELOW_OVERWORLD_TRUNKS now requires TreeConfiguration.defaultPlaceBelowTreeTrunkProvider(HolderGetter<Biome>).",
                )
            }
        }

        // 2d. Paired-SDK bytecode Mixin target verifier (@Mixin / @Shadow / injector targets)
        verifyMixins(file, cu, imports, packageName, refusals, staticOwners)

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
            val locallyDeclared = visibleTypes(typeRef)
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
            val locallyDeclared = visibleTypes(fa)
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

            // Simple-name static field access on a renamed imported class (e.g. SourceFactor.SRC_ALPHA -> BlendFactor.SRC_ALPHA)
            if (fa.scope is NameExpr) {
                val renamedDelta = renamesForUnit[scopeStr]
                if (renamedDelta != null && resolveScopedVarType(scopeStr, fa, fieldTypes) == null) {
                    val newSimple = renamedDelta.to.replace('$', '.').substringAfterLast('.')
                    if (newSimple != scopeStr) {
                        fa.setScope(parser.parseExpression<Expression>(newSimple).result.get())
                        changed = true
                        changes += Change(
                            file, fa.begin.map { it.line }.orElse(1),
                            "Rename static field scope $scopeStr -> $newSimple",
                            "$scopeStr.$fieldName", "$newSimple.$fieldName", Confidence.HIGH, RULE_TYPE_RENAME,
                        )
                        continue
                    }
                }
            }

            // Explicit refusal: NeoForgeMod.NAMETAG_DISTANCE
            if (fieldName == "NAMETAG_DISTANCE" &&
                ((scopeStr == "NeoForgeMod" && hasNeoForgeModImport && "NeoForgeMod" !in locallyDeclared &&
                    resolveScopedVarType("NeoForgeMod", fa, fieldTypes) == null) ||
                    scopeStr == NEOFORGE_MOD_FQN)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_NEOFORGE_NAMETAG_DISTANCE,
                    file,
                    fa.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] NeoForgeMod.NAMETAG_DISTANCE was removed in NeoForge 26.2; vanilla Attributes.NAME_TAG_DISTANCE changes registry ID (neoforge:nametag_distance -> minecraft:name_tag_distance) and clamp range (32768.0 -> 512.0).",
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
                    isMinecraftReceiver(inner.scope, fa, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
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

            // Options.hideGui: lossless read (<mc>.options.hideGui -> <mc>.gui.hud.isHidden()), fail-closed refusal on writes or detached Options
            if (fieldName == "hideGui") {
                val parent = fa.parentNode.orElse(null)
                val isWrite = parent is AssignExpr && parent.target === fa
                if (fa.scope is FieldAccessExpr) {
                    val inner = fa.scope as FieldAccessExpr
                    if (inner.nameAsString == "options" &&
                        isMinecraftReceiver(inner.scope, fa, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
                    ) {
                        if (isWrite) {
                            refusals += RuleRefusal(
                                RULE_REFUSE_OPTIONS_HIDE_GUI,
                                file,
                                fa.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Options#hideGui was removed in 26.2; Hud exposes isHidden() and toggle() with no boolean setter, so assignments cannot be losslessly rewritten.",
                            )
                        } else {
                            val replacement = "${inner.scope}.gui.hud.isHidden()"
                            fa.replace(parser.parseExpression<Expression>(replacement).result.get())
                            changed = true
                            changes += Change(
                                file, fa.begin.map { it.line }.orElse(1),
                                "Rewrite Minecraft.options.hideGui read to gui.hud.isHidden()",
                                "${inner.scope}.options.hideGui", replacement, Confidence.HIGH, RULE_OPTIONS_HIDE_GUI_READ,
                            )
                        }
                        continue
                    }
                }
                if (isOptionsReceiver(fa.scope, fa, fieldTypes, hasOptionsImport, locallyDeclared)) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_OPTIONS_HIDE_GUI,
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Options#hideGui was removed in 26.2 and moved to Minecraft#gui.hud.isHidden(); detached Options access has no Minecraft receiver in scope.",
                    )
                    continue
                }
            }

            // Minecraft.screen -> Minecraft.gui.screen() (or assignment -> gui.setScreen(value))
            if (fieldName == "screen" && isMinecraftReceiver(fa.scope, fa, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)) {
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
            val locallyDeclared = visibleTypes(call)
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

            // Simple-name static call on a renamed imported class (e.g. ColorArgument.color() -> TeamColorArgument.color())
            if (scope is NameExpr) {
                val renamedDelta = renamesForUnit[scopeStr]
                if (renamedDelta != null && resolveScopedVarType(scopeStr, call, fieldTypes) == null) {
                    val newSimple = renamedDelta.to.replace('$', '.').substringAfterLast('.')
                    if (newSimple != scopeStr) {
                        call.setScope(parser.parseExpression<Expression>(newSimple).result.get())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Rename static call scope $scopeStr -> $newSimple",
                            "$scopeStr.$name", "$newSimple.$name", Confidence.HIGH, RULE_TYPE_RENAME,
                        )
                        continue
                    }
                }
            }

            if (name == "getFontColor" && call.arguments.size == 1 &&
                (scopeStr == CORELIB_FONT_COLOR_FQN ||
                    (scopeStr == "FontColorUtils" && imports[scopeStr]?.nameAsString == CORELIB_FONT_COLOR_FQN &&
                        scopeStr !in locallyDeclared && resolveScopedVarType(scopeStr, call, fieldTypes) == null))
            ) {
                val arg = call.getArgument(0) as? FieldAccessExpr
                val owner = arg?.scope?.toString()
                if (owner == "net.minecraft.network.chat.TextColor" ||
                    (owner == "TextColor" && imports[owner]?.nameAsString == "net.minecraft.network.chat.TextColor")
                ) continue
                val isFormatting = owner == "net.minecraft.ChatFormatting" ||
                    (owner == "ChatFormatting" && imports[owner]?.nameAsString == "net.minecraft.ChatFormatting" &&
                        owner !in locallyDeclared && resolveScopedVarType(owner, call, fieldTypes) == null)
                if (arg == null || !isFormatting || !hasCoreLib || arg.nameAsString !in LEGACY_FONT_COLORS ||
                    resolveScopedVarType("net", call, fieldTypes) != null || arg.comment.isPresent ||
                    arg.allContainedComments.isNotEmpty()
                ) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_CORELIB_FONT_COLOR, file, call.begin.map { it.line }.orElse(1),
                        "[AMBIGUOUS_TARGET] CoreLib getFontColor requires the paired 2.1.12 binding and a named ChatFormatting color.",
                    )
                } else {
                    val replacement = "net.minecraft.network.chat.TextColor.${arg.nameAsString}"
                    call.setArgument(0, parser.parseExpression<Expression>(replacement).result.get())
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Pass the corresponding TextColor to CoreLib getFontColor", arg.toString(), replacement,
                        Confidence.HIGH, RULE_CORELIB_FONT_COLOR,
                    )
                }
                continue
            }

            // Bytecode-proven I18n.exists(key) -> Language.getInstance().has(key)
            if (name == "exists" && call.arguments.size == 1 &&
                ((scopeStr == "I18n" && hasI18nImport && "I18n" !in locallyDeclared &&
                    resolveScopedVarType("I18n", call, fieldTypes) == null) ||
                    scopeStr == I18N_FQN)
            ) {
                val langRef = if (scopeStr == I18N_FQN) LANGUAGE_FQN else {
                    importsToAdd += LANGUAGE_FQN
                    "Language"
                }
                val arg = call.getArgument(0)
                val replacement = "$langRef.getInstance().has($arg)"
                call.replace(parser.parseExpression<Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rewrite removed I18n#exists(String) to Language.getInstance().has(String)",
                    "$scopeStr.exists($arg)", replacement, Confidence.HIGH, RULE_I18N_EXISTS,
                )
                continue
            }

            // Explicit refusal: EditBox.setFilter(Predicate<String>)
            if (name == "setFilter" && call.arguments.size == 1 &&
                isEditBoxReceiver(scope, call, fieldTypes, hasEditBoxImport, locallyDeclared)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_EDITBOX_SET_FILTER,
                    file,
                    call.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] EditBox#setFilter(Predicate<String>) is absent from 26.2 EditBox with no lossless drop-in predicate filter API.",
                )
                continue
            }

            // Bytecode-proven Model.renderToBuffer(poseStack, consumer, light, overlay) -> (..., -1)
            if (name == "renderToBuffer" && call.arguments.size == 4 &&
                isModelReceiver(scope, call, fieldTypes, imports, packageName, hasPoseStackImport, hasVertexConsumerImport)
            ) {
                call.addArgument(parser.parseExpression<Expression>("-1").result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Append default color -1 to removed 4-arg Model#renderToBuffer overload",
                    "$scope.renderToBuffer(4 args)", "$scope.renderToBuffer(5 args, -1)",
                    Confidence.HIGH, RULE_MODEL_RENDER_TO_BUFFER_COLOR,
                )
                continue
            }

            // Bytecode-proven GameRenderer.getMainCamera() -> GameRenderer.mainCamera()
            if (name == "getMainCamera" && call.arguments.isEmpty() &&
                isGameRendererReceiver(scope, call, fieldTypes, hasGameRendererImport, hasMinecraftImport, imports, packageName, locallyDeclared)
            ) {
                call.setName("mainCamera")
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rename GameRenderer#getMainCamera() to mainCamera()",
                    "$scope.getMainCamera()", "$scope.mainCamera()",
                    Confidence.HIGH, RULE_GAME_RENDERER_MAIN_CAMERA,
                )
                continue
            }

            // Bytecode-proven Minecraft.getMainRenderTarget() -> Minecraft.mainRenderTarget()
            if (name == "getMainRenderTarget" && call.arguments.isEmpty() &&
                isMinecraftReceiver(scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
            ) {
                call.setName("mainRenderTarget")
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Rename Minecraft#getMainRenderTarget() to mainRenderTarget()",
                    "$scope.getMainRenderTarget()", "$scope.mainRenderTarget()",
                    Confidence.HIGH, RULE_MINECRAFT_MAIN_RENDER_TARGET,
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
                isGuiReceiver(scope, call, fieldTypes, hasGuiImport, hasMinecraftImport, imports, packageName, locallyDeclared)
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
                isMinecraftReceiver(scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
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
                isMinecraftReceiver(scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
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
                isMinecraftReceiver(scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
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
                isMinecraftReceiver(scope.scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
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
            if (!extendsMobEffect(cls, hasMobEffectImport, hasInstantMobEffectImport, visibleTypes(cls))) continue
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

        // 4c. GeodeBlockSettings (26.2 takes HolderSet<Block> for args 6 and 7 instead of TagKey<Block>)
        for (ctor in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (ctor.arguments.size != 8) continue
            val locallyDeclared = visibleTypes(ctor)
            val tName = ctor.type.nameWithScope
            val isGeode = tName == GEODE_BLOCK_SETTINGS_FQN ||
                (tName == "GeodeBlockSettings" && hasGeodeBlockSettingsImport && "GeodeBlockSettings" !in locallyDeclared)
            if (!isGeode) continue
            val tagIndices = listOf(6, 7).filter { idx ->
                isBlockTagKeyExpr(ctor.getArgument(idx), ctor, fieldTypes, hasBlockTagsImport, imports, locallyDeclared)
            }
            if (tagIndices.isEmpty()) continue
            val lookupExpr = findBlockHolderGetterExpr(
                ctor, hasBootstrapContextImport, hasHolderGetterImport, locallyDeclared, imports, packageName, fieldTypes,
            )
            if (lookupExpr == null) {
                refusals += RuleRefusal(
                    RULE_REFUSE_GEODE_BLOCK_SETTINGS_TAG,
                    file,
                    ctor.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] GeodeBlockSettings now requires HolderSet<Block> instead of TagKey<Block>, and a unique visible BootstrapContext or HolderGetter<Block> could not be established.",
                )
                continue
            }
            val (getterPrefix, needsRegistriesImport) = lookupExpr
            for (idx in tagIndices) {
                val arg = ctor.getArgument(idx)
                val replacement = "$getterPrefix.getOrThrow($arg)"
                ctor.setArgument(idx, parser.parseExpression<Expression>(replacement).result.get())
            }
            if (needsRegistriesImport) importsToAdd += REGISTRIES_FQN
            changed = true
            changes += Change(
                file, ctor.begin.map { it.line }.orElse(1),
                "Convert GeodeBlockSettings TagKey<Block> arguments to HolderSet<Block> via $getterPrefix.getOrThrow(...)",
                "GeodeBlockSettings(..., TagKey, TagKey)", "GeodeBlockSettings(..., $getterPrefix.getOrThrow(...))",
                Confidence.HIGH, RULE_GEODE_BLOCK_SETTINGS_HOLDER_SET,
            )
        }

        // 4d. EntitySubPredicate 26.2 migration (removed codec() interface method; Registries.ENTITY_SUB_PREDICATE_TYPE uses Codec instead of MapCodec)
        if (migrateEntitySubPredicates(file, cu, parser, hasEntitySubPredicateImport, importsToAdd, changes)) {
            changed = true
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

    // JLS 6.3: member types cover the enclosing body (not its annotations).
    // Local types start at their own declaration and stay in that statement group.
    private fun declaredTypesAt(site: Node): Set<String> = buildSet {
        var child = site
        while (true) {
            val parent = child.parentNode.orElse(null) ?: break
            val body: List<Node>? = when (parent) {
                is CompilationUnit -> parent.types
                is TypeDeclaration<*> -> parent.members
                is EnumConstantDeclaration -> parent.classBody
                is ObjectCreationExpr -> parent.anonymousClassBody.orElse(null)
                else -> null
            }
            if (body != null && (body.any { it === child } ||
                    parent is EnumDeclaration && child is EnumConstantDeclaration ||
                    parent is RecordDeclaration && child is Parameter)) {
                for (member in body) if (member is TypeDeclaration<*>) add(member.nameAsString)
            }
            if (child is Statement && (parent is BlockStmt || parent is SwitchEntry)) {
                val statements = if (parent is BlockStmt) parent.statements else (parent as SwitchEntry).statements
                for (stmt in statements) {
                    for (type in stmt.childNodes) if (type is TypeDeclaration<*>) add(type.nameAsString)
                    if (stmt === child) break
                }
            }
            child = parent
        }
    }

    // JavaParser nodes have structural equality and are mutated during the pass.
    private fun collectFieldTypes(cu: CompilationUnit): FieldTypes {
        val fields = FieldTypes()
        for (owner in cu.findAll(TypeDeclaration::class.java)) {
            fields[owner] = buildMap {
                if (owner is RecordDeclaration) for (p in owner.parameters) put(p.nameAsString, p.type.asString())
                for (field in owner.fields) for (v in field.variables) put(v.nameAsString, v.type.asString())
            }
        }
        return fields
    }

    private fun enclosingType(site: Node): Node? =
        generateSequence(site.parentNode.orElse(null)) { it.parentNode.orElse(null) }.firstOrNull {
            it is TypeDeclaration<*> || it is EnumConstantDeclaration ||
                (it is ObjectCreationExpr && it.anonymousClassBody.isPresent)
        }

    private fun thisField(scope: FieldAccessExpr, fields: FieldTypes): String? {
        val receiver = scope.scope as? ThisExpr ?: return null
        if (receiver.typeName.isPresent) return null
        val owner = enclosingType(scope) ?: return null
        return fields[owner]?.get(scope.nameAsString)
    }

    private class UncertainPatternScope(val receiver: String, val site: Node) : RuntimeException()

    private fun resolveScopedVarType(varName: String, node: Node, fieldTypes: FieldTypes): String? {
        val local = lexicalBinding(varName, node)
        if (local != null && !local.scopeCertain) throw UncertainPatternScope(varName, node)
        if (local != null) return local.type
        val owner = enclosingType(node) ?: return null
        return fieldTypes[owner]?.get(varName)
    }

    // Walk from the use outwards. The nearest declaration wins, even when
    // its type or definite assignment cannot be proved.
    private data class Binding(
        val type: String,
        val proven: Boolean = true,
        val readable: Boolean = true,
        val declaration: Node? = null,
        val captured: Boolean = false,
        val scopeCertain: Boolean = true,
    )

    // JLS 6.3.1. Only a successful instanceof introduces its pattern.
    // Short-circuit operands and negation determine which edge carries it.
    private fun flowPatterns(expr: Expression, truth: Boolean): List<TypePatternExpr> = when (expr) {
        is EnclosedExpr -> flowPatterns(expr.inner, truth)
        is UnaryExpr -> if (expr.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT)
            flowPatterns(expr.expression, !truth) else emptyList()
        is InstanceOfExpr -> if (truth) expr.pattern.orElse(null)?.findAll(TypePatternExpr::class.java).orEmpty()
            else emptyList()
        is BinaryExpr -> if ((truth && expr.operator == BinaryExpr.Operator.AND) ||
            (!truth && expr.operator == BinaryExpr.Operator.OR)) {
            flowPatterns(expr.left, truth) + flowPatterns(expr.right, truth)
        } else emptyList()
        else -> emptyList()
    }

    // JLS 14.22. An unsupported statement or constant expression is not evidence
    // of fall-through. A possible pattern then blocks both field and local rewrites.
    private enum class Completion { NORMAL, ABRUPT, UNKNOWN }

    private fun alternatives(paths: List<Completion>): Completion = when {
        Completion.NORMAL in paths -> Completion.NORMAL
        Completion.UNKNOWN in paths -> Completion.UNKNOWN
        else -> Completion.ABRUPT
    }

    // A break in a nested loop/switch does not exit this loop. A finally
    // between the jump and its target may prevent the transfer altogether.
    private fun breakExit(stmt: Statement): Completion {
        var result = Completion.ABRUPT
        for (jump in stmt.findAll(BreakStmt::class.java)) {
            val label = jump.label.orElse(null)?.asString()
            var intercepted = false
            for (parent in generateSequence(jump.parentNode.orElse(null)) { it.parentNode.orElse(null) }) {
                if (parent is TryStmt && parent.finallyBlock.isPresent) intercepted = true
                val target = if (label != null) parent is LabeledStmt && parent.label.asString() == label
                    else parent is WhileStmt || parent is DoStmt || parent is ForStmt ||
                        parent is ForEachStmt || parent is SwitchStmt
                if (target) {
                    if (parent === stmt) {
                        if (!intercepted) return Completion.NORMAL
                        result = Completion.UNKNOWN
                    }
                    break
                }
                if (parent === stmt || parent is LambdaExpr || parent is TypeDeclaration<*>) break
            }
        }
        return result
    }

    // A parameter (even final) is never a constant variable. For a final
    // boolean declaration only claim a constant value we can actually prove.
    private fun namedLoopCondition(test: NameExpr, viaBreak: Completion): Completion {
        val name = test.nameAsString
        val binding = lexicalBinding(name, test)
        if (binding != null && !binding.scopeCertain) return Completion.UNKNOWN
        val variable = when (val declaration = binding?.declaration) {
            is Parameter, is TypePatternExpr -> return Completion.NORMAL
            is VariableDeclarator -> declaration
            null -> (enclosingType(test) as? TypeDeclaration<*>)?.fields
                ?.flatMap { it.variables }?.singleOrNull { it.nameAsString == name } ?: return Completion.UNKNOWN
            else -> return Completion.UNKNOWN
        }
        val isFinal = when (val parent = variable.parentNode.orElse(null)) {
            is VariableDeclarationExpr -> parent.isFinal
            is FieldDeclaration -> {
                val owner = parent.parentNode.orElse(null)
                parent.isFinal || owner is AnnotationDeclaration ||
                    (owner is ClassOrInterfaceDeclaration && owner.isInterface)
            }
            else -> return Completion.UNKNOWN
        }
        if (!isFinal) return Completion.NORMAL
        if (variable.type.asString() != "boolean") return Completion.UNKNOWN
        val literal = variable.initializer.orElse(null) as? BooleanLiteralExpr ?: return Completion.UNKNOWN
        return if (literal.value) viaBreak else Completion.NORMAL
    }

    private fun loopCompletion(stmt: Statement, condition: Expression?): Completion {
        val viaBreak = breakExit(stmt)
        if (viaBreak == Completion.NORMAL) return viaBreak
        var test = condition
        while (test is EnclosedExpr) test = test.inner
        if (test == null || test is BooleanLiteralExpr && test.value) return viaBreak
        if (stmt is DoStmt && completion(stmt.body) != Completion.NORMAL) return Completion.UNKNOWN
        if (test is NameExpr) return namedLoopCondition(test, viaBreak)
        return if (test is BooleanLiteralExpr || test is MethodCallExpr || test is InstanceOfExpr)
            Completion.NORMAL else Completion.UNKNOWN
    }

    private fun completion(stmt: Statement?): Completion = when (stmt) {
        null, is ExpressionStmt, is ForEachStmt -> Completion.NORMAL
        is ReturnStmt, is ThrowStmt, is ContinueStmt, is BreakStmt, is YieldStmt -> Completion.ABRUPT
        is BlockStmt -> completion(stmt.statements.lastOrNull())
        is IfStmt -> alternatives(listOf(completion(stmt.thenStmt), completion(stmt.elseStmt.orElse(null))))
        is SynchronizedStmt -> completion(stmt.body)
        is WhileStmt -> loopCompletion(stmt, stmt.condition)
        is DoStmt -> loopCompletion(stmt, stmt.condition)
        is ForStmt -> loopCompletion(stmt, stmt.compare.orElse(null))
        is LabeledStmt -> alternatives(listOf(breakExit(stmt), completion(stmt.statement)))
        is TryStmt -> {
            val body = alternatives(listOf(completion(stmt.tryBlock)) + stmt.catchClauses.map { completion(it.body) })
            val cleanup = completion(stmt.finallyBlock.orElse(null))
            when {
                body == Completion.ABRUPT || cleanup == Completion.ABRUPT -> Completion.ABRUPT
                body == Completion.NORMAL && cleanup == Completion.NORMAL -> Completion.NORMAL
                else -> Completion.UNKNOWN
            }
        }
        else -> if (stmt.isEmptyStmt || stmt.isAssertStmt || stmt.isLocalClassDeclarationStmt)
            Completion.NORMAL else Completion.UNKNOWN
    }

    private fun followingPatterns(stmt: Statement, wanted: String?, bind: (List<TypePatternExpr>, Boolean) -> Unit) {
        fun after(condition: Expression, truth: Boolean, other: Statement) {
            val patterns = flowPatterns(condition, truth)
            if (patterns.none { wanted == null || it.nameAsString == wanted }) return
            val edge = completion(other)
            if (edge != Completion.NORMAL) bind(patterns, edge == Completion.ABRUPT)
        }
        when (stmt) {
            is IfStmt -> {
                after(stmt.condition, false, stmt.thenStmt)
                stmt.elseStmt.ifPresent { after(stmt.condition, true, it) }
            }
            is LabeledStmt -> followingPatterns(stmt.statement, wanted) { patterns, certain ->
                val edge = breakExit(stmt)
                if (edge != Completion.NORMAL) bind(patterns, certain && edge == Completion.ABRUPT)
            }
            is WhileStmt, is DoStmt, is ForStmt -> {
                val condition = when (stmt) {
                    is WhileStmt -> stmt.condition
                    is DoStmt -> stmt.condition
                    else -> (stmt as ForStmt).compare.orElse(null) ?: return
                }
                val patterns = flowPatterns(condition, false)
                if (patterns.isEmpty()) return
                val edge = breakExit(stmt)
                if (edge != Completion.NORMAL) bind(patterns, edge == Completion.ABRUPT)
            }
        }
    }

    // A newly generated use can turn an ordinary local into a capture. Check
    // writes on both sides of the lambda against the declaration, not its name.
    private fun captureAllowed(name: String, binding: Binding): Boolean {
        if (!binding.captured) return true
        val declaration = binding.declaration ?: return false
        val scope = generateSequence(declaration.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .firstOrNull { it is CallableDeclaration<*> || it is LambdaExpr || it is TypeDeclaration<*> }
            ?: return false
        fun writes(expr: Expression): Boolean {
            var target = expr
            while (target is EnclosedExpr) target = target.inner
            return target is NameExpr && target.nameAsString == name &&
                lexicalBinding(name, target)?.declaration === declaration
        }
        if (scope.findAll(AssignExpr::class.java).any { writes(it.target) }) return false
        return scope.findAll(UnaryExpr::class.java).none {
            it.operator in setOf(UnaryExpr.Operator.POSTFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.PREFIX_INCREMENT) && writes(it.expression)
        }
    }

    private fun lexicalBinding(name: String, site: Node): Binding? = lexicalBindings(site, name)[name]

    private fun lexicalBindings(site: Node, wanted: String? = null): Map<String, Binding> {
        val visible = linkedMapOf<String, Binding>()
        var crossesLambda = false
        fun bind(name: String, binding: Binding) {
            if (wanted == null || name == wanted) visible.putIfAbsent(name, binding.copy(captured = crossesLambda))
        }
        fun parameter(p: Parameter) {
            bind(p.nameAsString, Binding(if (p.isVarArgs) p.type.asString() + "[]" else p.type.asString(), declaration = p))
        }
        fun declare(expr: Expression, assigned: Boolean = false) {
            if (expr is VariableDeclarationExpr) for (v in expr.variables) {
                bind(v.nameAsString, Binding(v.type.asString(), readable = assigned || v.initializer.isPresent, declaration = v))
            }
        }
        fun patterns(found: List<TypePatternExpr>, certain: Boolean = true) {
            for (p in found) bind(p.nameAsString, Binding(p.type.asString(),
                proven = false, readable = certain, declaration = p, scopeCertain = certain))
        }
        var child = site
        while (true) {
            val parent = child.parentNode.orElse(null) ?: break
            when (parent) {
                is TypeDeclaration<*>, is EnumConstantDeclaration -> break
                is ObjectCreationExpr -> if (parent.anonymousClassBody.isPresent &&
                    parent.anonymousClassBody.get().any { it === child }) break
                is LambdaExpr -> {
                    parent.parameters.forEach(::parameter)
                    crossesLambda = true
                }
                is CatchClause -> parameter(parent.parameter)
                is CallableDeclaration<*> -> {
                    parent.parameters.forEach(::parameter)
                    break
                }
                is BinaryExpr -> if (parent.right === child) {
                    when (parent.operator) {
                        BinaryExpr.Operator.AND -> patterns(flowPatterns(parent.left, true))
                        BinaryExpr.Operator.OR -> patterns(flowPatterns(parent.left, false))
                        else -> Unit
                    }
                }
                is ConditionalExpr -> if (child === parent.thenExpr || child === parent.elseExpr)
                    patterns(flowPatterns(parent.condition, child === parent.thenExpr))
                is IfStmt -> if (child === parent.thenStmt || child === parent.elseStmt.orElse(null))
                    patterns(flowPatterns(parent.condition, child === parent.thenStmt))
                is WhileStmt -> if (child === parent.body) patterns(flowPatterns(parent.condition, true))
                is VariableDeclarationExpr -> for (v in parent.variables) {
                    if (v === child) {
                        bind(v.nameAsString, Binding("", false, declaration = v))
                        break
                    }
                    bind(v.nameAsString, Binding(v.type.asString(), readable = v.initializer.isPresent, declaration = v))
                }
                is BlockStmt, is SwitchEntry -> {
                    val statements = if (parent is BlockStmt) parent.statements else (parent as SwitchEntry).statements
                    if (parent is SwitchEntry) {
                        for (label in parent.labels) patterns(label.findAll(TypePatternExpr::class.java))
                        if (parent.statements.any { it === child }) {
                            parent.guard.ifPresent { patterns(flowPatterns(it, true)) }
                        }
                    }
                    for (stmt in statements.takeWhile { it !== child }.asReversed()) {
                        if (stmt is ExpressionStmt) declare(stmt.expression)
                        followingPatterns(stmt, wanted, ::patterns)
                    }
                }
                is SwitchStmt, is SwitchExpr -> {
                    val entries = if (parent is SwitchStmt) parent.entries else (parent as SwitchExpr).entries
                    if ((child as? SwitchEntry)?.type == SwitchEntry.Type.STATEMENT_GROUP) {
                        for (entry in entries.takeWhile { it !== child }) for (stmt in entry.statements) {
                            if (stmt !is ExpressionStmt) continue
                            val decl = stmt.expression as? VariableDeclarationExpr ?: continue
                            for (v in decl.variables) bind(v.nameAsString, Binding("", false, declaration = v))
                        }
                    }
                }
                is ForEachStmt -> if (child === parent.body) declare(parent.variable, assigned = true)
                is ForStmt -> {
                    if (child === parent.body || parent.update.any { it === child }) {
                        parent.compare.ifPresent { patterns(flowPatterns(it, true)) }
                    }
                    for (init in parent.initialization) {
                        if (init === child) break
                        declare(init)
                    }
                }
                is TryStmt -> for (resource in parent.resources) {
                    if (resource === child || child === parent.finallyBlock.orElse(null) || child is CatchClause) break
                    declare(resource)
                }
            }
            if (wanted != null && wanted in visible) break
            child = parent
        }
        return visible
    }

    private fun matchesType(typeName: String?, simple: String, fqn: String, hasImport: Boolean, locallyDeclared: Set<String>): Boolean =
        typeName != null && (typeName == fqn || (typeName == simple && hasImport && simple !in locallyDeclared))

    private fun isProvablySideEffectFree(expr: Expression): Boolean = when (expr) {
        is LiteralExpr, is ThisExpr -> true
        is NameExpr -> lexicalBinding(expr.nameAsString, expr)?.proven == true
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
        fieldTypes: FieldTypes,
        hasRuinedPortalPieceImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        val varType = when {
            scope is NameExpr -> resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            scope is FieldAccessExpr && scope.scope is ThisExpr -> thisField(scope, fieldTypes)
            else -> null
        } ?: return false
        return varType == "$RUINED_PORTAL_PIECE_FQN.Properties" ||
            (hasRuinedPortalPieceImport && (varType == "RuinedPortalPiece.Properties" ||
                (varType == "Properties" && "Properties" !in locallyDeclared)))
    }

    private fun isMobEffectReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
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
                holderScope is FieldAccessExpr && holderScope.scope is ThisExpr -> thisField(holderScope, fieldTypes)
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
            scope is FieldAccessExpr && scope.scope is ThisExpr -> thisField(scope, fieldTypes)
            else -> null
        } ?: return false
        return matchesType(varType, "MobEffect", MOB_EFFECT_FQN, hasMobEffectImport, locallyDeclared) ||
            matchesType(varType, "InstantenousMobEffect", OLD_INSTANT_EFFECT_FQN, hasInstantMobEffectImport, locallyDeclared) ||
            matchesType(varType, "InstantaneousMobEffect", NEW_INSTANT_EFFECT_FQN, hasInstantMobEffectImport, locallyDeclared)
    }

    private fun isBlockPosReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        hasBlockPosImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is NameExpr) {
            return matchesType(resolveScopedVarType(scope.nameAsString, site, fieldTypes), "BlockPos", BLOCK_POS_FQN, hasBlockPosImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.scope is ThisExpr) {
            return matchesType(thisField(scope, fieldTypes), "BlockPos", BLOCK_POS_FQN, hasBlockPosImport, locallyDeclared)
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

    private fun isInsideScreenSubclass(
        site: com.github.javaparser.ast.Node,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        locallyDeclared: Set<String>,
    ): Boolean {
        val hasMcGuiImport = imports.values.any { it.nameAsString.startsWith("net.minecraft.client.gui.") } ||
            packageName.startsWith("net.minecraft.client.gui")
        val owner = enclosingType(site) as? ClassOrInterfaceDeclaration ?: return false
        for (ext in owner.extendedTypes) {
            val raw = ext.nameWithScope
            if (raw.startsWith("net.minecraft.client.gui.screens.")) return true
            val simple = raw.substringAfterLast('.')
            if (simple in locallyDeclared) continue
            val importedFqn = imports[simple]?.nameAsString
            if (importedFqn != null && importedFqn.startsWith("net.minecraft.client.gui.screens.")) return true
            if (hasMcGuiImport && (simple.endsWith("Screen") || simple == "ScreenBase")) return true
        }
        return false
    }

    private fun isOptionsReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        hasOptionsImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        val varType = when {
            scope is NameExpr -> resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            scope is FieldAccessExpr && scope.scope is ThisExpr -> thisField(scope, fieldTypes)
            else -> null
        } ?: return false
        return matchesType(varType, "Options", OPTIONS_FQN, hasOptionsImport, locallyDeclared)
    }

    private fun isEditBoxReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        hasEditBoxImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is ThisExpr || scope is SuperExpr) {
            val enclosing = site.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
            return enclosing.extendedTypes.any { ext ->
                val raw = ext.nameWithScope
                raw == EDIT_BOX_FQN || (raw == "EditBox" && hasEditBoxImport && "EditBox" !in locallyDeclared)
            }
        }
        val varType = when {
            scope is NameExpr -> resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            scope is FieldAccessExpr && scope.scope is ThisExpr -> thisField(scope, fieldTypes)
            else -> null
        } ?: return false
        return matchesType(varType, "EditBox", EDIT_BOX_FQN, hasEditBoxImport, locallyDeclared)
    }

    private fun isGameRendererReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        hasGameRendererImport: Boolean,
        hasMinecraftImport: Boolean,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is FieldAccessExpr && scope.nameAsString == "gameRenderer") {
            return isMinecraftReceiver(scope.scope, site, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
        }
        val varType = when {
            scope is NameExpr -> resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            scope is FieldAccessExpr && scope.scope is ThisExpr -> thisField(scope, fieldTypes)
            else -> null
        } ?: return false
        return matchesType(varType, "GameRenderer", GAME_RENDERER_FQN, hasGameRendererImport, locallyDeclared)
    }

    private fun isModelReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        hasPoseStackImport: Boolean,
        hasVertexConsumerImport: Boolean,
    ): Boolean {
        if (scope is ThisExpr || scope is SuperExpr) {
            val enclosing = site.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
            return enclosing.extendedTypes.any { ext ->
                val raw = ext.nameWithScope
                if (raw.startsWith("net.minecraft.client.model.")) return@any true
                val simple = raw.substringAfterLast('.')
                val imp = imports[simple]?.nameAsString
                imp != null && imp.startsWith("net.minecraft.client.model.")
            }
        }
        val rawType = when {
            scope is NameExpr -> resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            scope is FieldAccessExpr && scope.scope is ThisExpr -> thisField(scope, fieldTypes)
            else -> null
        } ?: return false
        val stripped = rawType.substringBefore('<').trim()
        if (stripped.startsWith("net.minecraft.client.model.")) return true
        val simple = stripped.substringAfterLast('.')
        val importedFqn = imports[simple]?.nameAsString
        if (importedFqn != null && importedFqn.startsWith("net.minecraft.client.model.")) return true
        if (packageName.startsWith("net.minecraft.client.model") && simple.endsWith("Model")) return true
        // Custom mod Model subclass (e.g. GravestoneModel) in a renderer importing PoseStack + VertexConsumer
        if (hasPoseStackImport && hasVertexConsumerImport && (simple == "Model" || simple.endsWith("Model")) &&
            (importedFqn == null || !importedFqn.startsWith("java."))
        ) {
            return true
        }
        return false
    }

    private fun isMinecraftReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        hasMinecraftImport: Boolean,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is NameExpr) {
            val resolved = resolveScopedVarType(scope.nameAsString, site, fieldTypes)
            if (resolved != null) {
                return matchesType(resolved, "Minecraft", MINECRAFT_FQN, hasMinecraftImport, locallyDeclared)
            }
            return scope.nameAsString == "minecraft" && isInsideScreenSubclass(site, imports, packageName, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.scope is ThisExpr) {
            if (scope.scope.asThisExpr().typeName.isPresent) return false
            val resolved = thisField(scope, fieldTypes)
            if (resolved != null) {
                return matchesType(resolved, "Minecraft", MINECRAFT_FQN, hasMinecraftImport, locallyDeclared)
            }
            return scope.nameAsString == "minecraft" && isInsideScreenSubclass(site, imports, packageName, locallyDeclared)
        }
        if (scope is MethodCallExpr && scope.nameAsString == "getInstance") {
            val callScope = scope.scope.orElse(null)?.toString() ?: return false
            if (resolveScopedVarType(callScope.substringBefore('.'), site, fieldTypes) != null) return false
            return callScope == MINECRAFT_FQN || (callScope == "Minecraft" && hasMinecraftImport && "Minecraft" !in locallyDeclared)
        }
        return false
    }

    private fun isGuiReceiver(
        scope: com.github.javaparser.ast.expr.Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        hasGuiImport: Boolean,
        hasMinecraftImport: Boolean,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope is NameExpr) {
            return matchesType(resolveScopedVarType(scope.nameAsString, site, fieldTypes), "Gui", GUI_FQN, hasGuiImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.scope is ThisExpr) {
            return matchesType(thisField(scope, fieldTypes), "Gui", GUI_FQN, hasGuiImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.nameAsString == "gui") {
            return isMinecraftReceiver(scope.scope, site, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
        }
        return false
    }

    private enum class StaticMember { ANNOTATION, VALUE_OR_METHOD, UNKNOWN }

    private fun staticMember(owner: TypeDeclaration<*>?, name: String, pkg: String): StaticMember {
        if (owner == null) return StaticMember.UNKNOWN
        val samePackage = owner.findCompilationUnit().flatMap { it.packageDeclaration }
            .map { it.nameAsString }.orElse("") == pkg
        val implicit = owner is AnnotationDeclaration || owner is ClassOrInterfaceDeclaration && owner.isInterface
        fun accessible(isPublic: Boolean, isPrivate: Boolean) =
            !isPrivate && (isPublic || samePackage || implicit)
        val types = owner.members.filterIsInstance<TypeDeclaration<*>>().filter { it.nameAsString == name }
        if (types.isNotEmpty()) {
            val annotation = types.singleOrNull() as? AnnotationDeclaration ?: return StaticMember.UNKNOWN
            return if (accessible(annotation.isPublic, annotation.isPrivate)) StaticMember.ANNOTATION
                else StaticMember.UNKNOWN
        }
        // An inherited member type can coexist with a declared field or method.
        val inherited = when (owner) {
            is ClassOrInterfaceDeclaration -> owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty()
            is EnumDeclaration -> owner.implementedTypes.isNotEmpty()
            is RecordDeclaration -> owner.implementedTypes.isNotEmpty()
            is AnnotationDeclaration -> false
            else -> true
        }
        if (inherited) return StaticMember.UNKNOWN
        if (owner is EnumDeclaration && owner.entries.any { it.nameAsString == name }) return StaticMember.VALUE_OR_METHOD
        val field = owner.fields.any { f ->
            (implicit || f.isStatic) && accessible(f.isPublic, f.isPrivate) &&
                f.variables.any { it.nameAsString == name }
        }
        val method = owner.methods.any { it.nameAsString == name && it.isStatic && accessible(it.isPublic, it.isPrivate) }
        return if (field || method) StaticMember.VALUE_OR_METHOD else StaticMember.UNKNOWN
    }

    private fun verifyMixins(
        file: Path,
        cu: CompilationUnit,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        refusals: MutableList<RuleRefusal>,
        staticOwners: StaticOwners,
    ) {
        val mixinIndex = cachedMixinIndex
        fun owns(ann: AnnotationExpr, fqn: String): Boolean {
            val name = ann.nameAsString
            if (name == fqn) return true
            if (name != fqn.substringAfterLast('.') || name in declaredTypesAt(ann)) return false
            imports[name]?.let { return it.nameAsString == fqn }
            val pkg = fqn.substringBeforeLast('.')
            if (packageName != pkg && cu.imports.none { it.isAsterisk && !it.isStatic && it.nameAsString == pkg })
                return false
            val owners = cu.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == name }
                .map { it.nameAsString.substringBeforeLast('.') }.distinct()
            val members = owners.map { staticMember(staticOwners.value[it]?.singleOrNull(), name, packageName) }
            if (StaticMember.UNKNOWN in members || members.count { it == StaticMember.ANNOTATION } > 1) {
                refusals += RuleRefusal(
                    RULE_REFUSE_MIXIN_MISSING_TARGET, file, ann.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Cannot establish annotation ownership for @$name with competing static imports.",
                )
                return false
            }
            return StaticMember.ANNOTATION !in members
        }
        fun targetOwner(raw: String): String {
            val key = ownerKey(raw)
            return typeRenamesByFqn[key]?.let { ownerKey(it.to) } ?: key
        }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull { owns(it, MIXIN_FQN) } ?: continue
            fun unresolved(expr: Expression) {
                refusals += RuleRefusal(
                    RULE_REFUSE_MIXIN_MISSING_TARGET, file, expr.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Cannot resolve Mixin target expression '$expr' against the 26.2 index.",
                )
            }
            val targetFqns = extractMixinTargets(mixinAnn, imports, packageName, declaredTypesAt(mixinAnn), ::unresolved)
                .map(::targetOwner)
                .distinct()
            val targetEntries = targetFqns.mapNotNull { t -> mixinIndex.targets[t]?.let { t to it } }
            if (targetFqns.isEmpty()) unresolved(mixinAnn)

            for (method in cls.methods) {
                val hasShadow = method.annotations.any { owns(it, SHADOW_FQN) }
                if (hasShadow) {
                    val mName = method.nameAsString
                    for ((targetFqn, entry) in targetEntries) {
                        val movedTo = entry.removedMethods[mName] ?: continue
                        val detail = if (movedTo.isNotEmpty()) {
                            "moved to superclass $movedTo (Mixin @Shadow only binds direct target members)"
                        } else {
                            "was removed or renamed in 26.2"
                        }
                        refusals += RuleRefusal(
                            RULE_REFUSE_MIXIN_MISSING_TARGET,
                            file,
                            method.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] @Mixin($targetFqn) @Shadow method '$mName' is not declared directly on $targetFqn in 26.2 ($detail).",
                        )
                    }
                }
                for (ann in method.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    val injector = MIXIN_METHOD_INJECTORS[annSimple]
                    val targetedSpecs = if (injector != null && owns(ann, injector))
                        extractMixinMethodSpecs(ann, ::unresolved) else emptyList()
                    for ((rawName, fullDesc) in targetedSpecs) {
                        for ((targetFqn, entry) in targetEntries) {
                            val movedTo = entry.removedMethods[rawName]
                            if (movedTo != null) {
                                val detail = if (movedTo.isNotEmpty()) {
                                    "moved to superclass $movedTo"
                                } else {
                                    "was removed or renamed in 26.2"
                                }
                                refusals += RuleRefusal(
                                    RULE_REFUSE_MIXIN_MISSING_TARGET,
                                    file,
                                    ann.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] @Mixin($targetFqn) @$annSimple target method '$rawName' is not declared directly on $targetFqn in 26.2 ($detail).",
                                )
                            } else if (fullDesc != null && fullDesc in entry.removedMethodDescs) {
                                refusals += RuleRefusal(
                                    RULE_REFUSE_MIXIN_MISSING_TARGET,
                                    file,
                                    ann.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] @Mixin($targetFqn) @$annSimple target descriptor '$fullDesc' changed signature or was removed on $targetFqn in 26.2.",
                                )
                            }
                        }
                    }
                    // Verify nested @At(target = "Lowner;member(desc)ret" / "Lowner;field:desc") references against paired-SDK bytecode index
                    for (atAnn in ann.findAll(NormalAnnotationExpr::class.java)) {
                        if (!owns(atAnn, "$INJECTION_PACKAGE.At")) continue
                        for (pair in atAnn.pairs) {
                            if (pair.nameAsString != "target") continue
                            val targetSpec = (pair.value as? StringLiteralExpr)?.asString()?.trim()
                            val m = targetSpec?.let { MIXIN_AT_TARGET.matchEntire(it) }
                            if (m == null) {
                                unresolved(pair.value)
                                continue
                            }
                            val owner262 = targetOwner(m.groupValues[1])
                            val entry = mixinIndex.targets[owner262] ?: continue
                            val memberName = m.groupValues[2]
                            val desc = m.groupValues[3]
                            if (desc.startsWith("(")) {
                                val fullSig = "$memberName$desc"
                                val movedTo = entry.removedMethods[memberName]
                                if (movedTo != null || fullSig in entry.removedMethodDescs) {
                                    val detail = when {
                                        movedTo != null && movedTo.isNotEmpty() -> "moved to superclass $movedTo"
                                        movedTo != null -> "was removed or renamed in 26.2"
                                        else -> "signature '$fullSig' no longer exists in 26.2"
                                    }
                                    refusals += RuleRefusal(
                                        RULE_REFUSE_MIXIN_MISSING_TARGET,
                                        file,
                                        atAnn.begin.map { it.line }.orElse(1),
                                        "[MISSING_TARGET_SDK] @At(target = \"$targetSpec\") references missing 26.2 target on $owner262 ($detail).",
                                    )
                                }
                            } else if (desc.startsWith(":") && memberName in entry.removedFields) {
                                val movedTo = entry.removedFields[memberName].orEmpty()
                                val detail = if (movedTo.isNotEmpty()) "moved to superclass $movedTo" else "was removed in 26.2"
                                refusals += RuleRefusal(
                                    RULE_REFUSE_MIXIN_MISSING_TARGET,
                                    file,
                                    atAnn.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] @At(target = \"$targetSpec\") references missing 26.2 field '$memberName' on $owner262 ($detail).",
                                )
                            }
                        }
                    }
                }
            }
            for (field in cls.fields) {
                val hasShadow = field.annotations.any { owns(it, SHADOW_FQN) }
                if (!hasShadow) continue
                for (v in field.variables) {
                    val fName = v.nameAsString
                    for ((targetFqn, entry) in targetEntries) {
                        val movedTo = entry.removedFields[fName] ?: continue
                        val detail = if (movedTo.isNotEmpty()) {
                            "moved to superclass $movedTo"
                        } else {
                            "was removed or renamed in 26.2"
                        }
                        refusals += RuleRefusal(
                            RULE_REFUSE_MIXIN_MISSING_TARGET,
                            file,
                            field.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] @Mixin($targetFqn) @Shadow field '$fName' is not declared directly on $targetFqn in 26.2 ($detail).",
                        )
                    }
                }
            }
        }
    }

    private fun extractMixinTargets(
        ann: AnnotationExpr,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        locallyDeclared: Set<String>,
        unresolved: (Expression) -> Unit,
    ): List<String> {
        val out = mutableListOf<String>()
        fun collectExpr(expr: Expression) {
            when (expr) {
                is ClassExpr -> {
                    val raw = expr.type.asString()
                    val resolved = if (raw.contains('.')) {
                        val head = raw.substringBefore('.')
                        val rest = raw.substringAfter('.')
                        val imp = imports[head]?.nameAsString
                        if (imp != null && head !in locallyDeclared) "$imp.$rest" else raw
                    } else {
                        imports[raw]?.nameAsString ?: if (packageName.isNotEmpty()) "$packageName.$raw" else raw
                    }
                    out += resolved
                }
                is StringLiteralExpr -> {
                    out += expr.asString()
                }
                is ArrayInitializerExpr -> expr.values.forEach(::collectExpr)
                else -> unresolved(expr)
            }
        }
        when (ann) {
            is SingleMemberAnnotationExpr -> collectExpr(ann.memberValue)
            is NormalAnnotationExpr -> ann.pairs
                .filter { it.nameAsString == "value" || it.nameAsString == "targets" }
                .forEach { collectExpr(it.value) }
        }
        return out
    }

    private fun extractMixinMethodSpecs(ann: AnnotationExpr, unresolved: (Expression) -> Unit): List<Pair<String, String?>> {
        val raw = mutableListOf<String>()
        fun collect(expr: Expression) {
            when (expr) {
                is StringLiteralExpr -> raw += expr.asString()
                is ArrayInitializerExpr -> expr.values.forEach(::collect)
                else -> unresolved(expr)
            }
        }
        if (ann is NormalAnnotationExpr) {
            ann.pairs.filter { it.nameAsString == "method" }.forEach { collect(it.value) }
        }
        return raw.mapNotNull { spec ->
            var s = spec.trim()
            if (s.startsWith("L") && s.contains(';')) {
                s = s.substringAfter(';')
            }
            val paren = s.indexOf('(')
            val name = (if (paren >= 0) s.substring(0, paren) else s).trim()
            val fullDesc = if (paren >= 0) s else null
            if (!MIXIN_METHOD_SPEC.matches(s)) {
                unresolved(ann)
                null
            } else name to fullDesc
        }
    }

    private fun isBlockTagKeyExpr(
        expr: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: FieldTypes,
        hasBlockTagsImport: Boolean,
        imports: Map<String, ImportDeclaration>,
        locallyDeclared: Set<String>,
    ): Boolean {
        val txt = expr.toString()
        if (txt.contains(".getOrThrow(")) return false
        if (expr is FieldAccessExpr) {
            val sc = expr.scope.toString()
            if ((sc == "BlockTags" && hasBlockTagsImport && "BlockTags" !in locallyDeclared) || sc == BLOCK_TAGS_FQN) {
                return true
            }
        }
        if (expr is MethodCallExpr && expr.nameAsString == "block" && expr.arguments.isEmpty()) {
            val sc = expr.scope.orElse(null)
            if (sc is FieldAccessExpr) {
                val owner = sc.scope.toString()
                val hasBit = imports["BlockItemTags"]?.nameAsString == BLOCK_ITEM_TAGS_FQN
                if ((owner == "BlockItemTags" && hasBit && "BlockItemTags" !in locallyDeclared) || owner == BLOCK_ITEM_TAGS_FQN) {
                    return true
                }
            }
        }
        if (expr is NameExpr) {
            val t = resolveScopedVarType(expr.nameAsString, site, fieldTypes) ?: return false
            return t.startsWith("TagKey<") || t.startsWith("net.minecraft.tags.TagKey<")
        }
        return false
    }

    private fun findBlockHolderGetterExpr(
        site: Node,
        hasBootstrapContextImport: Boolean,
        hasHolderGetterImport: Boolean,
        locallyDeclared: Set<String>,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        fieldTypes: FieldTypes,
    ): Pair<String, Boolean>? {
        val block = "net.minecraft.world.level.block.Block"
        val hasBlock = imports["Block"]?.nameAsString == block || packageName == block.substringBeforeLast('.')
        val visible = lexicalBindings(site)
        val registriesAvailable = "Registries" !in locallyDeclared &&
            (imports["Registries"] == null || imports["Registries"]?.nameAsString == REGISTRIES_FQN) &&
            resolveScopedVarType("Registries", site, fieldTypes) == null
        return visible.mapNotNull { (name, binding) ->
            if (!binding.proven || !binding.readable) return@mapNotNull null
            val raw = binding.type
            val base = raw.substringBefore('<').trim()
            val getter = when {
                registriesAvailable && !raw.endsWith("[]") &&
                    matchesType(base, "BootstrapContext", BOOTSTRAP_CONTEXT_FQN, hasBootstrapContextImport, locallyDeclared) ->
                    "$name.lookup(Registries.BLOCK)" to true
                matchesType(base, "HolderGetter", HOLDER_GETTER_FQN, hasHolderGetterImport, locallyDeclared) &&
                    raw.endsWith('>') && matchesType(raw.substringAfter('<').dropLast(1).trim(), "Block", block, hasBlock, locallyDeclared) ->
                    name to false
                else -> return@mapNotNull null
            }
            getter to captureAllowed(name, binding)
        }.singleOrNull()?.takeIf { it.second }?.first
    }

    private fun migrateEntitySubPredicates(
        file: Path,
        cu: CompilationUnit,
        parser: JavaParser,
        hasEntitySubPredicateImport: Boolean,
        importsToAdd: MutableSet<String>,
        changes: MutableList<Change>,
    ): Boolean {
        var modified = false
        fun implementsEntitySubPredicate(types: List<ClassOrInterfaceType>): Boolean = types.any { t ->
            val raw = t.nameWithScope
            raw in ENTITY_SUB_PREDICATE_FQNS ||
                (raw == "EntitySubPredicate" && hasEntitySubPredicateImport && "EntitySubPredicate" !in declaredTypesAt(t))
        }

        // 1. Strip dead @Override on codec() in EntitySubPredicate implementations (records & classes)
        val implMethods = buildList {
            for (rec in cu.findAll(RecordDeclaration::class.java)) {
                if (implementsEntitySubPredicate(rec.implementedTypes)) addAll(rec.methods)
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (implementsEntitySubPredicate(cls.implementedTypes)) addAll(cls.methods)
            }
        }
        for (m in implMethods) {
            if (m.nameAsString != "codec" || m.parameters.isNotEmpty()) continue
            val ov = m.annotations.firstOrNull { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" } ?: continue
            ov.remove()
            modified = true
            changes += Change(
                file, m.begin.map { it.line }.orElse(1),
                "Remove obsolete @Override on EntitySubPredicate#codec() (removed from EntitySubPredicate interface in 26.2)",
                "@Override public ... codec()", "public ... codec()",
                Confidence.HIGH, RULE_ENTITY_SUB_PREDICATE_CODEC,
            )
        }

        // 2. Rewrite DeferredRegister<MapCodec<? extends EntitySubPredicate>> & its DeferredHolder<MapCodec<...>, MapCodec<T>> entries
        val espRegisters = mutableSetOf<String>()
        for (field in cu.findAll(FieldDeclaration::class.java)) {
            val fTypeStr = field.commonType.asString()
            if (!fTypeStr.contains("DeferredRegister") || !fTypeStr.contains("MapCodec") || !fTypeStr.contains("EntitySubPredicate")) continue
            val hasEspInit = field.variables.any { v ->
                val init = v.initializer.orElse(null)?.toString() ?: ""
                init.contains("ENTITY_SUB_PREDICATE_TYPE")
            }
            if (!hasEspInit) continue
            field.commonType.findAll(ClassOrInterfaceType::class.java)
                .filter { it.nameAsString == "MapCodec" }
                .forEach { it.setName("Codec") }
            importsToAdd += CODEC_FQN
            field.variables.forEach { espRegisters += it.nameAsString }
            modified = true
            changes += Change(
                file, field.begin.map { it.line }.orElse(1),
                "Migrate DeferredRegister<MapCodec<? extends EntitySubPredicate>> to Codec for 26.2 Registries.ENTITY_SUB_PREDICATE_TYPE",
                fTypeStr, field.commonType.asString(),
                Confidence.HIGH, RULE_ENTITY_SUB_PREDICATE_CODEC,
            )
        }

        if (espRegisters.isNotEmpty()) {
            for (field in cu.findAll(FieldDeclaration::class.java)) {
                val fTypeStr = field.commonType.asString()
                if (!fTypeStr.contains("DeferredHolder") || !fTypeStr.contains("MapCodec")) continue
                val matchedVars = field.variables.filter { v ->
                    val call = v.initializer.orElse(null) as? MethodCallExpr ?: return@filter false
                    val sc = call.scope.orElse(null)?.toString() ?: return@filter false
                    call.nameAsString == "register" && sc in espRegisters && call.arguments.size == 2
                }
                if (matchedVars.isEmpty()) continue
                field.commonType.findAll(ClassOrInterfaceType::class.java)
                    .filter { it.nameAsString == "MapCodec" }
                    .forEach { it.setName("Codec") }
                importsToAdd += CODEC_FQN
                for (v in matchedVars) {
                    val call = v.initializer.get() as MethodCallExpr
                    val supplier = call.getArgument(1)
                    if (supplier is LambdaExpr) {
                        val body = supplier.expressionBody.orElse(null)
                        if (body != null && !body.toString().endsWith(".codec()")) {
                            val wrapped = parser.parseExpression<Expression>("$body.codec()").result.get()
                            body.replace(wrapped)
                        }
                    }
                }
                modified = true
                changes += Change(
                    file, field.begin.map { it.line }.orElse(1),
                    "Migrate DeferredHolder<MapCodec<...>> EntitySubPredicate registration to Codec via .codec()",
                    fTypeStr, field.commonType.asString(),
                    Confidence.HIGH, RULE_ENTITY_SUB_PREDICATE_CODEC,
                )
            }
        }
        return modified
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
        const val RULE_OPTIONS_HIDE_GUI_READ = "neoforge-26.1.2-to-neoforge-26.2.api.options-hide-gui-read"
        const val RULE_GAME_RENDERER_MAIN_CAMERA = "neoforge-26.1.2-to-neoforge-26.2.api.game-renderer-main-camera"
        const val RULE_MINECRAFT_MAIN_RENDER_TARGET = "neoforge-26.1.2-to-neoforge-26.2.api.minecraft-main-render-target"
        const val RULE_MODEL_RENDER_TO_BUFFER_COLOR = "neoforge-26.1.2-to-neoforge-26.2.api.model-render-to-buffer-color"
        const val RULE_I18N_EXISTS = "neoforge-26.1.2-to-neoforge-26.2.api.i18n-exists-to-language-has"
        const val RULE_CORELIB_FONT_COLOR = "neoforge-26.1.2-to-neoforge-26.2.api.corelib-font-color"
        const val RULE_REFUSE_CORELIB_FONT_COLOR = "neoforge-26.1.2-to-neoforge-26.2.refuse.corelib-font-color"
        private const val CORELIB_FONT_COLOR_FQN = "de.maxhenkel.corelib.FontColorUtils"
        private val LEGACY_FONT_COLORS = setOf(
            "BLACK", "DARK_BLUE", "DARK_GREEN", "DARK_AQUA", "DARK_RED", "DARK_PURPLE", "GOLD", "GRAY",
            "DARK_GRAY", "BLUE", "GREEN", "AQUA", "RED", "LIGHT_PURPLE", "YELLOW", "WHITE",
        )
        const val RULE_REMOVED_WILDCARD_IMPORT = "neoforge-26.1.2-to-neoforge-26.2.api.removed-wildcard-import"
        const val RULE_GEODE_BLOCK_SETTINGS_HOLDER_SET = "neoforge-26.1.2-to-neoforge-26.2.api.geode-block-settings-holder-set"
        const val RULE_ENTITY_SUB_PREDICATE_CODEC = "neoforge-26.1.2-to-neoforge-26.2.api.entity-sub-predicate-codec"
        const val RULE_MOB_EFFECT_INSTANTANEOUS = "neoforge-26.1.2-to-neoforge-26.2.api.mob-effect-instantaneous-rename"
        const val RULE_POST_SPAWN_PROCESSOR_APPLY = "neoforge-26.1.2-to-neoforge-26.2.api.post-spawn-processor-apply"
        const val RULE_RUINED_PORTAL_PROPERTIES_RECORD = "neoforge-26.1.2-to-neoforge-26.2.api.ruined-portal-properties-record"
        const val RULE_TAGS_PROVIDER_KEY = "neoforge-26.1.2-to-neoforge-26.2.api.tags-provider-resource-key"
        const val RULE_LEVEL_EXTRACTOR = "neoforge-26.1.2-to-neoforge-26.2.api.level-renderer-to-extractor"
        const val RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT = "neoforge-26.1.2-to-neoforge-26.2.refuse.level-renderer-block-changed-side-effect"
        const val RULE_REFUSE_OPTIONS_HIDE_GUI = "neoforge-26.1.2-to-neoforge-26.2.refuse.options-hide-gui"
        const val RULE_REFUSE_NEOFORGE_NAMETAG_DISTANCE = "neoforge-26.1.2-to-neoforge-26.2.refuse.neoforge-nametag-distance"
        const val RULE_REFUSE_EDITBOX_SET_FILTER = "neoforge-26.1.2-to-neoforge-26.2.refuse.editbox-set-filter"
        const val RULE_REFUSE_TREE_CONFIG_BUILDER_5ARG = "neoforge-26.1.2-to-neoforge-26.2.refuse.tree-configuration-builder-5arg"
        const val RULE_REFUSE_GEODE_BLOCK_SETTINGS_TAG = "neoforge-26.1.2-to-neoforge-26.2.refuse.geode-block-settings-tag"
        const val RULE_REFUSE_MIXIN_MISSING_TARGET = "neoforge-26.1.2-to-neoforge-26.2.refuse.mixin-missing-target"
        const val RULE_REFUSE_PATTERN_SCOPE = "neoforge-26.1.2-to-neoforge-26.2.refuse.pattern-scope"
        const val RULE_PARSE_ERROR = "neo262-java25-parse-error"

        private const val MIXIN_RESOURCE = "/rules/neoforge2612to262/mixin-target-diff.json.gz"
        private val cachedMixinIndex by lazy { loadMixinIndex() }

        // The pinned resource stores JVM binary names. Class literals, string
        // targets, renames and descriptors all use the same source-name key.
        private fun ownerKey(name: String) = name.replace('/', '.').replace('$', '.')

        internal fun <T> uniqueOwners(items: Collection<T>, owner: (T) -> String): Map<String, T> =
            buildMap {
                for (entry in items) {
                    val key = ownerKey(owner(entry))
                    require(key !in this) { "Ambiguous normalized owner: $key" }
                    put(key, entry)
                }
            }

        internal fun loadMixinIndex(
            open: (String) -> java.io.InputStream? = { Neo262ApiPass::class.java.getResourceAsStream(it) },
        ): Neo262MixinTargetIndex {
            val bytes = requireNotNull(open(MIXIN_RESOURCE)) { "Missing $MIXIN_RESOURCE" }.use { it.readBytes() }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            require(java.util.HexFormat.of().formatHex(digest) ==
                "ae1b8b72fe4ba364579492e7acb9f7139832195ee7caac1effa58df9773ebb40") {
                "Unexpected $MIXIN_RESOURCE digest"
            }
            val raw = GZIPInputStream(bytes.inputStream()).bufferedReader().use { it.readText() }
            val index = Json.decodeFromString<Neo262MixinTargetIndex>(raw)
            require(index.targetClassCount == index.targets.size) { "Mixin target count mismatch" }
            return index.copy(targets = uniqueOwners(index.targets.entries) { it.key }.mapValues { it.value.value })
        }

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
        private const val OPTIONS_FQN = "net.minecraft.client.Options"
        private const val GAME_RENDERER_FQN = "net.minecraft.client.renderer.GameRenderer"
        private const val EDIT_BOX_FQN = "net.minecraft.client.gui.components.EditBox"
        private const val NEOFORGE_MOD_FQN = "net.neoforged.neoforge.common.NeoForgeMod"
        private const val POSE_STACK_FQN = "com.mojang.blaze3d.vertex.PoseStack"
        private const val VERTEX_CONSUMER_FQN = "com.mojang.blaze3d.vertex.VertexConsumer"
        private const val I18N_FQN = "net.minecraft.client.resources.language.I18n"
        private const val LANGUAGE_FQN = "net.minecraft.locale.Language"
        private const val TREE_CONFIG_FQN = "net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration"
        private const val GEODE_BLOCK_SETTINGS_FQN = "net.minecraft.world.level.levelgen.GeodeBlockSettings"
        private const val BOOTSTRAP_CONTEXT_FQN = "net.minecraft.data.worldgen.BootstrapContext"
        private const val HOLDER_GETTER_FQN = "net.minecraft.core.HolderGetter"
        private const val REGISTRIES_FQN = "net.minecraft.core.registries.Registries"
        private const val CODEC_FQN = "com.mojang.serialization.Codec"
        private const val MIXIN_FQN = "org.spongepowered.asm.mixin.Mixin"
        private const val SHADOW_FQN = "org.spongepowered.asm.mixin.Shadow"
        private val ENTITY_SUB_PREDICATE_FQNS = setOf(
            "net.minecraft.advancements.criterion.EntitySubPredicate",
            "net.minecraft.advancements.predicates.entity.EntitySubPredicate",
        )
        private const val INJECTION_PACKAGE = "org.spongepowered.asm.mixin.injection"
        private const val EXTRAS_PACKAGE = "com.llamalad7.mixinextras.injector"
        private val MIXIN_METHOD_INJECTORS = listOf(
            "$INJECTION_PACKAGE.Inject", "$INJECTION_PACKAGE.Redirect", "$INJECTION_PACKAGE.ModifyArg",
            "$INJECTION_PACKAGE.ModifyArgs", "$INJECTION_PACKAGE.ModifyConstant", "$INJECTION_PACKAGE.ModifyVariable",
            "$EXTRAS_PACKAGE.ModifyExpressionValue", "$EXTRAS_PACKAGE.ModifyReturnValue",
            "$EXTRAS_PACKAGE.wrapoperation.WrapOperation", "$EXTRAS_PACKAGE.wrapmethod.WrapMethod",
        ).associateBy { it.substringAfterLast('.') }
        private const val JVM_TYPE = """\[*+(?:[BCDFIJSZ]|L[A-Za-z0-9_$/]+;)"""
        private const val JVM_METHOD = """\((?:$JVM_TYPE)*\)(?:V|$JVM_TYPE)"""
        private val MIXIN_METHOD_SPEC = Regex("""(?:[A-Za-z0-9_$]+|<init>|<clinit>)(?:$JVM_METHOD)?""")
        private val MIXIN_AT_TARGET = Regex("""L([A-Za-z0-9_$/]+);([A-Za-z0-9_$]+|<init>)($JVM_METHOD|:$JVM_TYPE)""")
        private val REMOVED_WILDCARD_PACKAGES = setOf(
            "net.minecraft.advancements.criterion",
        )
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
