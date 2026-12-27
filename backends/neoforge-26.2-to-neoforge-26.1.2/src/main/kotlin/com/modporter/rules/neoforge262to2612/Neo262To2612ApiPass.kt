package com.modporter.rules.neoforge262to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.*

@Serializable
internal data class Neo262To2612MixinTargetEntry(
    val sourceClass: String = "",
    val removedMethods: Map<String, String> = emptyMap(),
    val removedFields: Map<String, String> = emptyMap(),
    val removedMethodDescs: List<String> = emptyList(),
)

@Serializable
internal data class Neo262To2612MixinTargetIndex(
    val schema: String,
    val sourceSha256: String,
    val targetSha256: String,
    val targetClassCount: Int = 0,
    val targets: Map<String, Neo262To2612MixinTargetEntry> = emptyMap(),
)

@Serializable
internal data class Neo262To2612TypeDelta(
    val from: String,
    val to: String,
    val targetSource: String = "",
    val targetSourceSha256: String = "",
)

@Serializable
internal data class Neo262To2612MethodDelta(
    val owner: String,
    val name: String,
    val parameters: List<String> = emptyList(),
    val targetOwner: String,
    val targetName: String,
)

@Serializable
internal data class Neo262To2612FieldDelta(
    val owner: String,
    val name: String,
    val targetOwner: String,
    val targetName: String,
)

@Serializable
internal data class Neo262To2612BreakingSymbol(
    val fqn: String,
    val ruleId: String,
    val reason: String,
)

@Serializable
internal data class Neo262To2612ColorCollection(
    val owner: String,
    val suffix: String,
    val collectionField: String,
)

@Serializable
internal data class Neo262To2612CopperCollection(
    val owner: String,
    val baseField: String,
    val weatheredStem: String,
    val collectionField: String,
)

@Serializable
internal data class Neo262To2612BlockItemTagDelta(
    val owner: String,
    val name: String,
    val accessor: String,
)

@Serializable
internal data class Neo262To2612ApiCatalog(
    val from: String,
    val to: String,
    val targetLoaderVersion: String,
    val types: List<Neo262To2612TypeDelta> = emptyList(),
    val methods: List<Neo262To2612MethodDelta> = emptyList(),
    val fields: List<Neo262To2612FieldDelta> = emptyList(),
    val refusedTypes: List<Neo262To2612BreakingSymbol> = emptyList(),
    val colorCollections: List<Neo262To2612ColorCollection> = emptyList(),
    val copperCollections: List<Neo262To2612CopperCollection> = emptyList(),
    val blockItemTags: List<Neo262To2612BlockItemTagDelta> = emptyList(),
    val removedVanillaBlockIds: List<String> = emptyList(),
    val removedVanillaItemIds: List<String> = emptyList(),
    val removedBlocksFields: List<String> = emptyList(),
    val removedItemsFields: List<String> = emptyList(),
    val removedBlockTagsFields: List<String> = emptyList(),
    val removedItemTagsFields: List<String> = emptyList(),
    val removedEntityTypeTagsFields: List<String> = emptyList(),
)

private data class NestedTargetRename(
    val outerSimple: String,
    val innerSimple: String,
    val outerFqn: String,
)

private data class CleanupTarget(
    val fqn: String,
    val simple: String,
    val inScope: Boolean,
    val refusalRule: String,
)

/**
 * AST-backed Java backport pass using relocated JavaParser 3.28.2 (Java 25 language level).
 * Applies strictly scoped, bytecode-verified 26.2 -> 26.1.2 inverse transformations and
 * fail-closed refusals for 26.2-only APIs without a provable lossless 26.1.2 target.
 */
class Neo262To2612ApiPass internal constructor(
    private val context: MigrationContext,
    private val staging: Neo262To2612StagingCoordinator? = null,
) : ProjectScopedPass {
    constructor(context: MigrationContext) : this(context, null)
    override val name = "NeoForge 26.2 -> 26.1.2 API"
    override val order = 1

    internal val catalog: Neo262To2612ApiCatalog = loadCatalog()
    private val renderLight = catalog.methods.single {
        it.owner == "net.minecraft.util.LightCoordsUtil" && it.name == "getLightCoords" &&
            it.parameters == listOf("net.minecraft.world.level.BlockAndLightGetter", "net.minecraft.core.BlockPos")
    }

    private val typeRenamesByFqn: Map<String, Neo262To2612TypeDelta> =
        catalog.types.associateBy { it.from.replace('$', '.') }
    private val refusedByFqn: Map<String, Neo262To2612BreakingSymbol> =
        catalog.refusedTypes.associateBy { it.fqn.replace('$', '.') }
    private val entityTypesFields: Set<String> = catalog.fields
        .filter { it.owner == ENTITY_TYPES_FQN && it.targetOwner == ENTITY_TYPE_FQN }
        .map { it.name }.toSet()
    private val blockEntityTypesFields: Set<String> = catalog.fields
        .filter { it.owner == BLOCK_ENTITY_TYPES_FQN && it.targetOwner == BLOCK_ENTITY_TYPE_FQN }
        .map { it.name }.toSet()

    private val blocksColorSuffixByCollection: Map<String, String> = catalog.colorCollections
        .filter { it.owner == BLOCKS_FQN }
        .associate { it.collectionField to it.suffix }
    private val itemsColorSuffixByCollection: Map<String, String> = catalog.colorCollections
        .filter { it.owner == ITEMS_FQN }
        .associate { it.collectionField to it.suffix }
    private val blocksCopperByCollection: Map<String, Neo262To2612CopperCollection> = catalog.copperCollections
        .filter { it.owner == BLOCKS_FQN }
        .associateBy { it.collectionField }
    private val itemsCopperByCollection: Map<String, Neo262To2612CopperCollection> = catalog.copperCollections
        .filter { it.owner == ITEMS_FQN }
        .associateBy { it.collectionField }
    private val blockItemTagTargetByKey: Map<Pair<String, String>, String> = catalog.blockItemTags
        .associate { (it.name to it.accessor) to it.owner }
    private val removedBlocksFields: Set<String> = catalog.removedBlocksFields.toSet()
    private val removedItemsFields: Set<String> = catalog.removedItemsFields.toSet()
    private val removedBlockTagsFields: Set<String> = catalog.removedBlockTagsFields.toSet()
    private val removedItemTagsFields: Set<String> = catalog.removedItemTagsFields.toSet()
    private val removedEntityTypeTagsFields: Set<String> = catalog.removedEntityTypeTagsFields.toSet()

    override val registeredRuleIds: Set<String> = buildSet {
        add(RULE_TYPE_RENAME)
        add(RULE_REMOVED_WILDCARD_IMPORT)
        add(RULE_MOVED_REGISTRY_FIELD)
        add(RULE_OBJECT_COLLECTION_FIELD)
        add(RULE_OBJECT_COLLECTION_PICK_SWITCH)
        add(RULE_OBJECT_COLLECTION_LIST)
        add(RULE_BLOCK_ITEM_TAGS)
        add(RULE_GUI_SCREEN)
        add(RULE_GUI_HUD)
        add(RULE_GUI_TOAST_MANAGER)
        add(RULE_HUD_IS_HIDDEN)
        add(RULE_GAME_RENDERER_MAIN_CAMERA)
        add(RULE_GAME_RENDERER_STATE)
        add(RULE_RENDER_LIGHT)
        add(RULE_REFUSE_RENDER_LIGHT)
        add(RULE_MINECRAFT_MAIN_RENDER_TARGET)
        add(RULE_LEVEL_EXTRACTOR)
        add(RULE_MOB_EFFECT_INSTANTANEOUS)
        add(RULE_POST_SPAWN_PROCESSOR_ACCEPT)
        add(RULE_RUINED_PORTAL_PROPERTIES_FIELD)
        add(RULE_TAGS_PROVIDER_UNWRAP_KEY)
        add(RULE_TAG_APPENDER_ARITY)
        add(RULE_PARTICLE_RENDER_TYPE_CTOR)
        add(RULE_GUI_ENTITY_JOML_COPY)
        add(RULE_TEXT_COLOR_CONSTANT)
        add(RULE_CORELIB_FONT_COLOR)
        add(RULE_REFUSE_CORELIB_FONT_COLOR)
        add(RULE_MUTABLE_COMPONENT_WITH_COLOR)
        add(RULE_ENTITY_SPAWN_REQUEST_UNWRAP)
        add(RULE_CHUNK_ACCESS_POSTPROCESSING)
        add(RULE_GEODE_BLOCK_SETTINGS_TAG_KEY)
        add(RULE_ENTITY_SUB_PREDICATE_MAP_CODEC)
        add(RULE_REFUSE_HUD_API)
        add(RULE_REFUSE_LEVEL_EXTRACTOR)
        add(RULE_REFUSE_LEVEL_EXTRACTOR_BLOCK_CHANGED)
        add(RULE_REMOTE_PLAYER_NAME_TAG_ZERO)
        add(RULE_REFUSE_VANILLA_NAMETAG_DISTANCE)
        add(RULE_REFUSE_TREE_DEFAULT_BELOW_TRUNK)
        add(RULE_REFUSE_COLLECTION_API)
        add(RULE_REFUSE_BLOCK_ITEM_TAG_ID)
        add(RULE_REFUSE_UNMAPPED_ENTITY_TYPES)
        add(RULE_REFUSE_UNMAPPED_BLOCK_ENTITY_TYPES)
        add(RULE_REFUSE_GEODE_BLOCK_SETTINGS_HOLDER_SET)
        add(RULE_REFUSE_ENTITY_SUB_PREDICATE_MISSING_CODEC)
        add(RULE_REFUSE_STRUCTURE_PROCESSOR_INTERFACE)
        add(RULE_REFUSE_TAG_APPENDER_ARITY)
        add(RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND)
        add(RULE_REFUSE_ENTITY_SPAWN_REQUEST)
        add(RULE_REFUSE_PIP_RENDERER_SUBMIT_NODE)
        add(RULE_REFUSE_CUSTOM_BLOCK_OUTLINE_RENDERER)
        add(RULE_REFUSE_VULKAN_BACKEND)
        add(RULE_REFUSE_VANILLA_262_CONTENT)
        add(RULE_REFUSE_GAMETEST_MOCK_SERVER_PLAYER)
        add(RULE_REFUSE_SUBMIT_MOVING_BLOCK_OUTLINE)
        add(RULE_REFUSE_VILLAGER_DATA_FINALIZED)
        add(RULE_REFUSE_MIXIN_MISSING_TARGET)
        add(RULE_PARSE_ERROR)
        catalog.refusedTypes.forEach { add(it.ruleId) }
    }

    init {
        require(context.source.platform == Neo262To2612Rules.SOURCE_PLATFORM && context.target.platform == Neo262To2612Rules.TARGET_PLATFORM)
    }

    override fun finishProject(projectDir: Path) {
        staging?.flushIfReady()
    }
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
        val coreLibApi = lazy { Neo262To2612BuildPass(context).hasPairedCoreLibApi(project) }
        val declaresTextColor = lazy {
            javaRoots.any { root ->
                Files.walk(root).use { files ->
                    files.anyMatch { it.isRegularFile() && it.extension == "java" && TEXT_COLOR_DECLARATION.containsMatchIn(it.readText()) }
                }
            }
        }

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
                val localChanged = transformUnit(file, cu, parser, changes, refusals, coreLibApi, declaresTextColor)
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

        val hasBlocking = refusals.isNotEmpty()
        if (staging != null) {
            staging.recordPass(name, write, if (hasBlocking) emptyMap() else edits, hasBlocking)
        } else if (write && !hasBlocking) {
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
        coreLibApi: Lazy<Boolean>,
        declaresTextColor: Lazy<Boolean>,
    ): Boolean {
        val locallyDeclared = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
        val imports = cu.imports.filter { !it.isAsterisk && !it.isStatic }.associateBy { it.nameAsString.substringAfterLast('.') }
        val packageName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val wildcardPackages = cu.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toSet()
        val scopePackages = buildSet {
            if (packageName.isNotEmpty()) add(packageName)
            addAll(wildcardPackages)
        }

        fun hasTypeInScope(simple: String, pkg: String): Boolean {
            val explicit = imports[simple]?.nameAsString
            return explicit == "$pkg.$simple" || (explicit == null && simple !in locallyDeclared && pkg in scopePackages)
        }

        val hasEntityTypesImport = hasTypeInScope("EntityTypes", "net.minecraft.world.entity")
        val hasEntityTypeImport = hasTypeInScope("EntityType", "net.minecraft.world.entity")
        val hasBlockEntityTypesImport = hasTypeInScope("BlockEntityTypes", "net.minecraft.world.level.block.entity")
        val hasMinecraftImport = hasTypeInScope("Minecraft", "net.minecraft.client")
        val hasGuiImport = hasTypeInScope("Gui", "net.minecraft.client.gui")
        val hasHudImport = hasTypeInScope("Hud", "net.minecraft.client.gui")
        val hasGameRendererImport = hasTypeInScope("GameRenderer", "net.minecraft.client.renderer")
        val hasBlocksImport = hasTypeInScope("Blocks", "net.minecraft.world.level.block")
        val hasItemsImport = hasTypeInScope("Items", "net.minecraft.world.item")
        val hasDyeColorImport = hasTypeInScope("DyeColor", "net.minecraft.world.item")
        val hasBlockItemTagsImport = hasTypeInScope("BlockItemTags", "net.minecraft.tags")
        val hasBlockTagsImport = hasTypeInScope("BlockTags", "net.minecraft.tags")
        val hasItemTagsImport = hasTypeInScope("ItemTags", "net.minecraft.tags")
        val hasEntityTypeTagsImport = hasTypeInScope("EntityTypeTags", "net.minecraft.tags")
        val hasGameTestHelperImport = hasTypeInScope("GameTestHelper", "net.minecraft.gametest.framework")
        val hasVillagerImport = hasTypeInScope("Villager", "net.minecraft.world.entity.npc.villager")
        val hasSubmitNodeCollectorImport = hasTypeInScope("SubmitNodeCollector", "net.minecraft.client.renderer") ||
            hasTypeInScope("OrderedSubmitNodeCollector", "net.minecraft.client.renderer") ||
            hasTypeInScope("SubmitNodeStorage", "net.minecraft.client.renderer")
        val hasEntityTypeLoadStaticImport = cu.imports.any {
            it.isStatic && (it.nameAsString == "$ENTITY_TYPE_FQN.loadEntityRecursive" || (it.isAsterisk && it.nameAsString == ENTITY_TYPE_FQN))
        }
        val hasMobEffectImport = hasTypeInScope("MobEffect", "net.minecraft.world.effect")
        val hasInstantMobEffectImport = hasTypeInScope("InstantaneousMobEffect", "net.minecraft.world.effect") ||
            hasTypeInScope("InstantenousMobEffect", "net.minecraft.world.effect")
        val hasRuinedPortalPieceImport = hasTypeInScope("RuinedPortalPiece", "net.minecraft.world.level.levelgen.structure.structures") ||
            imports["Properties"]?.nameAsString == "$RUINED_PORTAL_PIECE_FQN.Properties"
        val hasAttributesImport = hasTypeInScope("Attributes", "net.minecraft.world.entity.ai.attributes")
        val hasTreeConfigImport = hasTypeInScope("TreeConfiguration", "net.minecraft.world.level.levelgen.feature.configurations")
        val hasGeodeBlockSettingsImport = hasTypeInScope("GeodeBlockSettings", "net.minecraft.world.level.levelgen")
        val hasEntitySubPredicateImport = hasTypeInScope("EntitySubPredicate", "net.minecraft.advancements.predicates.entity") ||
            hasTypeInScope("EntitySubPredicate", "net.minecraft.advancements.criterion")
        val hasStructureProcessorImport = hasTypeInScope("StructureProcessor", "net.minecraft.world.level.levelgen.structure.templatesystem")
        val hasTagAppenderImport = hasTypeInScope("TagAppender", "net.minecraft.data.tags")
        val hasParticleRenderTypeImport = hasTypeInScope("ParticleRenderType", "net.minecraft.client.particle")
        val hasGuiGraphicsExtractorImport = hasTypeInScope("GuiGraphicsExtractor", "net.minecraft.client.gui")
        val hasVector3fcImport = hasTypeInScope("Vector3fc", "org.joml")
        val hasQuaternionfcImport = hasTypeInScope("Quaternionfc", "org.joml")
        val hasTextColorImport = hasTypeInScope("TextColor", "net.minecraft.network.chat")
        val hasComponentImport = hasTypeInScope("Component", "net.minecraft.network.chat")
        val hasMutableComponentImport = hasTypeInScope("MutableComponent", "net.minecraft.network.chat")
        val hasEntitySpawnRequestImport = hasTypeInScope("EntitySpawnRequest", "net.minecraft.world.entity")
        val hasPipRendererImport = hasTypeInScope("PictureInPictureRenderer", "net.minecraft.client.gui.render.pip")
        val hasCustomBlockOutlineRendererImport = hasTypeInScope("CustomBlockOutlineRenderer", "net.neoforged.neoforge.client")
        val hasChunkAccessImport = CHUNK_ACCESS_SIMPLE_TO_PKG.any { (simple, pkg) -> hasTypeInScope(simple, pkg) }
        val hasLevelImport = LEVEL_SIMPLE_TO_PKG.any { (simple, pkg) -> hasTypeInScope(simple, pkg) }
        val hasMixinImport = hasTypeInScope("Mixin", "org.spongepowered.asm.mixin")
        val hasShadowImport = hasTypeInScope("Shadow", "org.spongepowered.asm.mixin")
        // The SDK diff stores source descriptors. ImportDeclaration nodes are renamed below.
        val sourceImports = imports.mapValues { it.value.nameAsString }
        val hasAccessorImport = sourceImports["Accessor"]?.let { it == ACCESSOR_FQN }
            ?: (ACCESSOR_FQN.substringBeforeLast('.') in scopePackages)

        val importsToAdd = linkedSetOf<String>()
        var changed = false

        // 1. Check explicit refusals on imports (refusedTypes, LevelExtractor, Attributes.NAME_TAG_DISTANCE, direct Hud)
        val hudOnlyNested = hasHudImport && "Hud" !in locallyDeclared && isHudOnlyUsedForNestedTypes(cu)
        for (imp in cu.imports) {
            if (imp.isAsterisk) continue
            val fqn = imp.nameAsString
            if (imp.isStatic && fqn == "${renderLight.owner}.${renderLight.name}") {
                refusals += RuleRefusal(
                    RULE_REFUSE_RENDER_LIGHT, file, imp.begin.map { it.line }.orElse(1),
                    "[AMBIGUOUS_TARGET] A static getLightCoords import does not establish a client renderer call site.",
                )
                continue
            }
            if (imp.isStatic && fqn == "$ATTRIBUTES_FQN.NAME_TAG_DISTANCE") {
                refusals += RuleRefusal(
                    RULE_REFUSE_VANILLA_NAMETAG_DISTANCE,
                    file,
                    imp.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] Vanilla Attributes.NAME_TAG_DISTANCE (26.2, minecraft:name_tag_distance, max 512.0) does not losslessly map to 26.1.2 NeoForgeMod.NAMETAG_DISTANCE (neoforge:nametag_distance, max 32.0).",
                )
                continue
            }
            if (imp.isStatic && fqn.startsWith("$BLOCKS_FQN.")) {
                val field = fqn.removePrefix("$BLOCKS_FQN.")
                if (field in removedBlocksFields) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_VANILLA_262_CONTENT,
                        file,
                        imp.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Vanilla Blocks.$field was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                    )
                    continue
                }
            }
            if (imp.isStatic && fqn.startsWith("$ITEMS_FQN.")) {
                val field = fqn.removePrefix("$ITEMS_FQN.")
                if (field in removedItemsFields) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_VANILLA_262_CONTENT,
                        file,
                        imp.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Vanilla Items.$field was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                    )
                    continue
                }
            }
            if (imp.isStatic && fqn.startsWith("$BLOCK_TAGS_FQN.")) {
                val field = fqn.removePrefix("$BLOCK_TAGS_FQN.")
                if (field in removedBlockTagsFields) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_VANILLA_262_CONTENT,
                        file,
                        imp.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Vanilla BlockTags.$field was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                    )
                    continue
                }
            }
            if (imp.isStatic && fqn.startsWith("$ITEM_TAGS_FQN.")) {
                val field = fqn.removePrefix("$ITEM_TAGS_FQN.")
                if (field in removedItemTagsFields) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_VANILLA_262_CONTENT,
                        file,
                        imp.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Vanilla ItemTags.$field was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                    )
                    continue
                }
            }
            if (imp.isStatic && fqn.startsWith("$ENTITY_TYPE_TAGS_FQN.")) {
                val field = fqn.removePrefix("$ENTITY_TYPE_TAGS_FQN.")
                if (field in removedEntityTypeTagsFields) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_VANILLA_262_CONTENT,
                        file,
                        imp.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Vanilla EntityTypeTags.$field was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                    )
                    continue
                }
            }
            if (isVulkanBackendFqn(fqn)) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VULKAN_BACKEND,
                    file,
                    imp.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Vulkan rendering backend import '$fqn' does not exist in Minecraft 26.1.2.",
                )
                continue
            }
            if (!imp.isStatic && fqn == LEVEL_EXTRACTOR_FQN) {
                refusals += RuleRefusal(
                    RULE_REFUSE_LEVEL_EXTRACTOR,
                    file,
                    imp.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] net.minecraft.client.renderer.LevelExtractor does not exist in Minecraft 26.1.2.",
                )
                continue
            }
            if (!imp.isStatic && fqn == HUD_FQN && "Hud" !in locallyDeclared && !hudOnlyNested) {
                refusals += RuleRefusal(
                    RULE_REFUSE_HUD_API,
                    file,
                    imp.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Direct net.minecraft.client.gui.Hud type references do not exist in Minecraft 26.1.2 (only Hud.HeartType, Hud.ContextualInfo, and concrete Minecraft.gui.hud.* calls are invertible).",
                )
                continue
            }
            refusedByFqn[fqn]?.let { sym ->
                refusals += RuleRefusal(sym.ruleId, file, imp.begin.map { it.line }.orElse(1), sym.reason)
            }
        }

        // 2. Rename imported 1-to-1 types (`api-types.json` `types`)
        val renamesForUnit = mutableMapOf<String, Neo262To2612TypeDelta>()
        val nestedTargetRenames = mutableMapOf<String, NestedTargetRename>()
        val seenNonStaticImports = cu.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toMutableSet()
        for (imp in cu.findAll(ImportDeclaration::class.java).toList()) {
            if (imp.isAsterisk || imp.isStatic) continue
            val fqn = imp.nameAsString
            val delta = typeRenamesByFqn[fqn] ?: continue
            val oldSimple = fqn.substringAfterLast('.')
            if (oldSimple in locallyDeclared) continue

            if (delta.to.contains('$') && !delta.from.contains('$')) {
                // Top-level 26.2 type -> nested 26.1.2 type (e.g. PrimitiveTopology -> VertexFormat.Mode)
                val outerFqn = delta.to.substringBefore('$')
                val outerSimple = outerFqn.substringAfterLast('.')
                val innerSimple = delta.to.substringAfter('$')
                seenNonStaticImports.remove(fqn)
                if (outerFqn in seenNonStaticImports) {
                    imp.remove()
                } else {
                    imp.setName(outerFqn)
                    seenNonStaticImports.add(outerFqn)
                }
                nestedTargetRenames[oldSimple] = NestedTargetRename(outerSimple, innerSimple, outerFqn)
                changed = true
                changes += Change(
                    file, imp.begin.map { it.line }.orElse(1),
                    "Backport imported type $fqn -> $outerFqn.$innerSimple",
                    fqn, "$outerFqn.$innerSimple", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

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
                "Backport imported type $fqn -> $targetFqn",
                fqn, targetFqn, Confidence.HIGH, RULE_TYPE_RENAME,
            )
        }

        // 2b. Expand wildcard imports of 26.2-only packages removed in 26.1.2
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
                if (simple in locallyDeclared || simple in imports) continue
                val refused = refusedByFqn["$pkg.$simple"]
                if (refused != null) {
                    refusals += RuleRefusal(refused.ruleId, file, imp.begin.map { it.line }.orElse(1), refused.reason)
                    continue
                }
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
                "Expand 26.2-only wildcard import $pkg.* to ${expandedTargets.size} 26.1.2 target import(s)",
                "import $pkg.*;", expandedTargets.joinToString(", "), Confidence.HIGH, RULE_REMOVED_WILDCARD_IMPORT,
            )
        }

        // 2c. Static imports of moved EntityTypes / BlockEntityTypes fields
        for (imp in cu.findAll(ImportDeclaration::class.java)) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val fqn = imp.nameAsString
            val owner = fqn.substringBeforeLast('.')
            val member = fqn.substringAfterLast('.')
            val newOwner = when {
                owner == ENTITY_TYPES_FQN && member in entityTypesFields -> ENTITY_TYPE_FQN
                owner == BLOCK_ENTITY_TYPES_FQN && member in blockEntityTypesFields -> BLOCK_ENTITY_TYPE_FQN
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

        // 2d. Paired-SDK reverse bytecode Mixin target verifier
        verifyMixins(
            file, cu, imports, packageName, scopePackages,
            hasMixinImport, hasShadowImport, sourceImports, hasAccessorImport,
            locallyDeclared, refusals,
        )

        // 3. Rewrite ClassOrInterfaceType references (including wildcard-resolved refusals & TagAppender<T> -> <E, T>)
        for (typeRef in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val rawName = typeRef.nameWithScope
            if (isVulkanBackendFqn(rawName)) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VULKAN_BACKEND,
                    file,
                    typeRef.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Vulkan rendering backend type '$rawName' does not exist in Minecraft 26.1.2.",
                )
                continue
            }
            val refused = refusedByFqn[rawName]
            if (refused != null) {
                refusals += RuleRefusal(refused.ruleId, file, typeRef.begin.map { it.line }.orElse(1), refused.reason)
                continue
            }
            if (rawName == LEVEL_EXTRACTOR_FQN) {
                refusals += RuleRefusal(
                    RULE_REFUSE_LEVEL_EXTRACTOR,
                    file,
                    typeRef.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] net.minecraft.client.renderer.extract.LevelExtractor does not exist in Minecraft 26.1.2.",
                )
                continue
            }
            if (rawName == HUD_FQN) {
                val parentType = typeRef.parentNode.orElse(null) as? ClassOrInterfaceType
                if (parentType == null || parentType.nameAsString !in HUD_NESTED_TYPES) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_HUD_API,
                        file,
                        typeRef.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Direct net.minecraft.client.gui.Hud type references do not exist in Minecraft 26.1.2.",
                    )
                }
                continue
            }

            // Check unqualified type references resolved via wildcard import or same package against refused 26.2-only types
            if (!typeRef.scope.isPresent && rawName !in locallyDeclared && rawName !in imports) {
                var matchedWildcardRefusal = false
                for (pkg in scopePackages) {
                    val candidateFqn = "$pkg.$rawName"
                    val wRefused = refusedByFqn[candidateFqn]
                    if (wRefused != null) {
                        refusals += RuleRefusal(wRefused.ruleId, file, typeRef.begin.map { it.line }.orElse(1), wRefused.reason)
                        matchedWildcardRefusal = true
                        break
                    }
                    if (candidateFqn == HUD_FQN) {
                        val parentType = typeRef.parentNode.orElse(null) as? ClassOrInterfaceType
                        if (parentType == null || parentType.scope.orElse(null) !== typeRef || parentType.nameAsString !in HUD_NESTED_TYPES) {
                            refusals += RuleRefusal(
                                RULE_REFUSE_HUD_API,
                                file,
                                typeRef.begin.map { it.line }.orElse(1),
                                "[MISSING_TARGET_SDK] Direct net.minecraft.client.gui.Hud type references do not exist in Minecraft 26.1.2.",
                            )
                            matchedWildcardRefusal = true
                            break
                        }
                    }
                }
                if (matchedWildcardRefusal) continue
            }

            // TagAppender<T> (26.2) -> TagAppender<T, T> (intrinsic) or TagAppender<ResourceKey<T>, T> (key-based) in 26.1.2
            val isTagAppender = rawName == TAG_APPENDER_FQN ||
                (rawName == "TagAppender" && hasTagAppenderImport && "TagAppender" !in locallyDeclared)
            if (isTagAppender && typeRef.typeArguments.isPresent && typeRef.typeArguments.get().size == 1) {
                val elemType = typeRef.typeArguments.get()[0]
                when {
                    isInsideIntrinsicTagsProvider(typeRef, imports, scopePackages, locallyDeclared) -> {
                        typeRef.setTypeArguments(elemType.clone(), elemType.clone())
                        changed = true
                        changes += Change(
                            file, typeRef.begin.map { it.line }.orElse(1),
                            "Expand 26.2 TagAppender<$elemType> to intrinsic 26.1.2 TagAppender<$elemType, $elemType>",
                            "TagAppender<$elemType>", "TagAppender<$elemType, $elemType>",
                            Confidence.HIGH, RULE_TAG_APPENDER_ARITY,
                        )
                    }
                    isInsideKeyTagsProvider(typeRef, imports, scopePackages, locallyDeclared) -> {
                        val keyType = parser.parseClassOrInterfaceType("ResourceKey<$elemType>").result.get()
                        typeRef.setTypeArguments(keyType, elemType.clone())
                        importsToAdd += RESOURCE_KEY_FQN
                        changed = true
                        changes += Change(
                            file, typeRef.begin.map { it.line }.orElse(1),
                            "Expand 26.2 TagAppender<$elemType> to key-based 26.1.2 TagAppender<ResourceKey<$elemType>, $elemType>",
                            "TagAppender<$elemType>", "TagAppender<ResourceKey<$elemType>, $elemType>",
                            Confidence.HIGH, RULE_TAG_APPENDER_ARITY,
                        )
                    }
                    else -> {
                        refusals += RuleRefusal(
                            RULE_REFUSE_TAG_APPENDER_ARITY,
                            file,
                            typeRef.begin.map { it.line }.orElse(1),
                            "[AMBIGUOUS_TARGET] 26.2 TagAppender<$elemType> maps to 26.1.2 TagAppender<E, $elemType> where E is either $elemType (IntrinsicHolderTagsProvider) or ResourceKey<$elemType> (KeyTagProvider); refusing ambiguous arity expansion outside a provable provider context.",
                        )
                    }
                }
                continue
            }

            // Hud.HeartType / Hud.ContextualInfo -> Gui.HeartType / Gui.ContextualInfo
            if ((rawName == "Hud.HeartType" || rawName == "Hud.ContextualInfo") &&
                hasHudImport && "Hud" !in locallyDeclared
            ) {
                val nested = rawName.substringAfter('.')
                typeRef.setScope(parser.parseClassOrInterfaceType("Gui").result.get())
                typeRef.setName(nested)
                importsToAdd += GUI_FQN
                changed = true
                changes += Change(
                    file, typeRef.begin.map { it.line }.orElse(1),
                    "Backport type $rawName -> Gui.$nested",
                    rawName, "Gui.$nested", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            // Qualified type rename (including net.minecraft.client.gui.Hud.HeartType, com.mojang.blaze3d.PrimitiveTopology, etc.)
            val qualifiedDelta = typeRenamesByFqn[rawName]
            if (qualifiedDelta != null) {
                val targetFqn = qualifiedDelta.to.replace('$', '.')
                val newSimple = targetFqn.substringAfterLast('.')
                val newScope = targetFqn.substringBeforeLast('.')
                typeRef.setName(newSimple)
                typeRef.setScope(parser.parseClassOrInterfaceType(newScope).result.get())
                changed = true
                changes += Change(
                    file, typeRef.begin.map { it.line }.orElse(1),
                    "Backport qualified type $rawName -> $targetFqn",
                    rawName, targetFqn, Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            if (!typeRef.scope.isPresent) {
                val simple = typeRef.nameAsString
                if (simple in locallyDeclared) continue
                val nestedTarget = nestedTargetRenames[simple]
                if (nestedTarget != null) {
                    typeRef.setScope(parser.parseClassOrInterfaceType(nestedTarget.outerSimple).result.get())
                    typeRef.setName(nestedTarget.innerSimple)
                    importsToAdd += nestedTarget.outerFqn
                    changed = true
                    changes += Change(
                        file, typeRef.begin.map { it.line }.orElse(1),
                        "Backport type reference $simple -> ${nestedTarget.outerSimple}.${nestedTarget.innerSimple}",
                        simple, "${nestedTarget.outerSimple}.${nestedTarget.innerSimple}", Confidence.HIGH, RULE_TYPE_RENAME,
                    )
                    continue
                }
                val delta = renamesForUnit[simple] ?: continue
                val newSimple = delta.to.replace('$', '.').substringAfterLast('.')
                if (newSimple != simple) {
                    typeRef.setName(newSimple)
                    changed = true
                    changes += Change(
                        file, typeRef.begin.map { it.line }.orElse(1),
                        "Backport type reference $simple -> $newSimple",
                        simple, newSimple, Confidence.HIGH, RULE_TYPE_RENAME,
                    )
                }
            }
        }

        // 4. MethodCallExpr rewrites (processed before FieldAccessExpr so collection/tag/gui.hud chains collapse cleanly)
        val fieldTypes = collectFieldTypes(cu)
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.parentNode.isEmpty) continue
            val name = call.nameAsString
            val scope = call.scope.orElse(null)
            if (scope == null) {
                if (name == "loadEntityRecursive" && call.arguments.size == 4 && hasEntityTypeLoadStaticImport) {
                    val esrArg = call.getArgument(2)
                    if (esrArg is ObjectCreationExpr && esrArg.arguments.size == 2) {
                        val ctorType = esrArg.type.nameWithScope
                        val isEsr = ctorType == ENTITY_SPAWN_REQUEST_FQN ||
                            (ctorType == "EntitySpawnRequest" && hasEntitySpawnRequestImport && "EntitySpawnRequest" !in locallyDeclared)
                        if (isEsr) {
                            val ignoreArg = esrArg.getArgument(1)
                            if (ignoreArg is BooleanLiteralExpr && !ignoreArg.value) {
                                val before = esrArg.toString()
                                val reasonExpr = esrArg.getArgument(0).clone()
                                call.setArgument(2, reasonExpr)
                                changed = true
                                changes += Change(
                                    file, call.begin.map { it.line }.orElse(1),
                                    "Backport EntityType.loadEntityRecursive(..., new EntitySpawnRequest(reason, false), ...) to EntitySpawnReason for 26.1.2",
                                    before, reasonExpr.toString(),
                                    Confidence.HIGH, RULE_ENTITY_SPAWN_REQUEST_UNWRAP,
                                )
                            } else {
                                refusals += RuleRefusal(
                                    RULE_REFUSE_ENTITY_SPAWN_REQUEST,
                                    file,
                                    esrArg.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] EntitySpawnRequest with ignoreChecks=$ignoreArg has no 26.1.2 equivalent (26.1.2 EntityType.loadEntityRecursive always enforces spawn checks).",
                                )
                            }
                        }
                    }
                } else if (name == "makeMockServerPlayer" && call.arguments.size == 1 &&
                    isGameTestHelperExpr(null, call, fieldTypes, hasGameTestHelperImport, locallyDeclared)
                ) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_GAMETEST_MOCK_SERVER_PLAYER,
                        file,
                        call.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] GameTestHelper#makeMockServerPlayer(GameType) was introduced in Minecraft 26.2 and has no equivalent in 26.1.2.",
                    )
                } else if (((name == "setVillagerDataFinalized" && call.arguments.size == 1) ||
                        (name == "getVillagerDataFinalized" && call.arguments.isEmpty())) &&
                    isVillagerExpr(null, call, fieldTypes, hasVillagerImport, locallyDeclared)
                ) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_VILLAGER_DATA_FINALIZED,
                        file,
                        call.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] Villager#$name was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                    )
                }
                continue
            }
            val scopeStr = scope.toString()

            // CoreLib 2.1.12 takes TextColor on 26.2 but ChatFormatting on
            // 26.1.2. Bind this call before the general TextColor field pass.
            if (name == "getFontColor" && (scopeStr == CORELIB_FONT_COLORS ||
                    (scopeStr == "FontColorUtils" && hasTypeInScope("FontColorUtils", "de.maxhenkel.corelib")))) {
                if (shadowsQualifier(cu, scopeStr.substringBefore('.'), locallyDeclared)) continue
                val arg = call.arguments.singleOrNull()
                val field = arg as? FieldAccessExpr
                if (field != null && field.nameAsString in LEGACY_TEXT_COLOR_FIELDS &&
                    (field.scope.toString() == CHAT_FORMATTING_FQN ||
                        (field.scope.toString() == "ChatFormatting" && sourceImports["ChatFormatting"] == CHAT_FORMATTING_FQN))
                ) continue
                val explicitOwner = scopeStr == CORELIB_FONT_COLORS || sourceImports[scopeStr] == CORELIB_FONT_COLORS
                // A single on-demand chat import is sufficient only when no other
                // source type or explicit import can supply the same simple name.
                val boundColor = when (field?.scope?.toString()) {
                    TEXT_COLOR_FQN -> true
                    "TextColor" -> sourceImports["TextColor"]?.let { it == TEXT_COLOR_FQN }
                        ?: (wildcardPackages == setOf("net.minecraft.network.chat") && !declaresTextColor.value)
                    else -> false
                }
                if (!explicitOwner || !coreLibApi.value || field == null || field.nameAsString !in LEGACY_TEXT_COLOR_FIELDS ||
                    !boundColor ||
                    shadowsQualifier(cu, "TextColor", locallyDeclared) || shadowsQualifier(cu, "net", locallyDeclared) ||
                    cu.imports.any { it.isStatic && it.isAsterisk } || field.allContainedComments.isNotEmpty()
                ) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_CORELIB_FONT_COLOR, file, call.begin.map { it.line }.orElse(1),
                        "[AMBIGUOUS_TARGET] CoreLib getFontColor requires the paired 2.1.12 API and a bound legacy TextColor constant.",
                    )
                    continue
                }
                val before = field.toString()
                field.setScope(parser.parseExpression<Expression>(CHAT_FORMATTING_FQN).result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Pass the equivalent legacy color directly to CoreLib getFontColor",
                    before, field.toString(), Confidence.HIGH, RULE_CORELIB_FONT_COLOR,
                )
                continue
            }

            // The target owner is client-only. Move only an explicitly bound, two-argument
            // call in a block entity renderer, retaining both expressions in evaluation order.
            if (name == renderLight.name && (scopeStr == renderLight.owner ||
                    (scopeStr == "LightCoordsUtil" && imports[scopeStr]?.nameAsString == renderLight.owner))) {
                if (shadowsQualifier(cu, scopeStr.substringBefore('.'), locallyDeclared)) continue
                val renderer = call.findAncestor(TypeDeclaration::class.java).orElse(null)
                val client = renderer is ClassOrInterfaceDeclaration && renderer.extendedTypes.isEmpty() &&
                    renderer.implementedTypes.any { type ->
                        type.nameWithScope == BLOCK_ENTITY_RENDERER_FQN ||
                            (type.nameWithScope == "BlockEntityRenderer" &&
                                imports["BlockEntityRenderer"]?.nameAsString == BLOCK_ENTITY_RENDERER_FQN &&
                                "BlockEntityRenderer" !in locallyDeclared)
                    }
                if (!client || call.arguments.size != renderLight.parameters.size ||
                    shadowsQualifier(cu, "net", locallyDeclared)) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_RENDER_LIGHT, file, call.begin.map { it.line }.orElse(1),
                        "[AMBIGUOUS_TARGET] LevelRenderer.getLightCoords requires an unambiguous client block entity " +
                            "renderer and the (BlockAndLightGetter, BlockPos) overload.",
                    )
                    continue
                }
                call.setScope(parser.parseExpression<Expression>(renderLight.targetOwner).result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Use the target renderer's packed light for the same world and block position",
                    "$scopeStr.$name", "${renderLight.targetOwner}.${renderLight.targetName}",
                    Confidence.HIGH, RULE_RENDER_LIGHT,
                )
                continue
            }

            // 4.1 Reverse ColorCollection concrete accessor: Blocks.<COLL>.<color>() / Items.<COLL>.<color>()
            if (call.arguments.isEmpty() && name in DYE_METHOD_TO_PREFIX && scope is FieldAccessExpr) {
                val ownerStr = scope.scope.toString()
                val collField = scope.nameAsString
                val suffix = when {
                    (ownerStr == "Blocks" && hasBlocksImport && "Blocks" !in locallyDeclared) || ownerStr == BLOCKS_FQN ->
                        blocksColorSuffixByCollection[collField]
                    (ownerStr == "Items" && hasItemsImport && "Items" !in locallyDeclared) || ownerStr == ITEMS_FQN ->
                        itemsColorSuffixByCollection[collField]
                    else -> null
                }
                if (suffix != null) {
                    val prefix = DYE_METHOD_TO_PREFIX.getValue(name)
                    val replacement = "$ownerStr.${prefix}_$suffix"
                    call.replace(parser.parseExpression<Expression>(replacement).result.get())
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport $scopeStr.$name() to $replacement",
                        "$scopeStr.$name()", replacement, Confidence.HIGH, RULE_OBJECT_COLLECTION_FIELD,
                    )
                    continue
                }
            }

            // 4.1b Reverse ColorCollection.pick(DyeColor.<CONST>) -> Blocks/Items.<COLOR>_<SUFFIX>
            // 4.1c Reverse ColorCollection.pick(<non-null DyeColor expr>) -> exhaustive Java 25 switch expression
            // Bytecode-verified in mc-26.2-client.jar: ColorCollection#pick compiles to an exhaustive 16-branch switch over DyeColor.
            if (name == "pick" && call.arguments.size == 1 && scope is FieldAccessExpr) {
                val ownerStr = scope.scope.toString()
                val collField = scope.nameAsString
                val suffix = when {
                    (ownerStr == "Blocks" && hasBlocksImport && "Blocks" !in locallyDeclared) || ownerStr == BLOCKS_FQN ->
                        blocksColorSuffixByCollection[collField]
                    (ownerStr == "Items" && hasItemsImport && "Items" !in locallyDeclared) || ownerStr == ITEMS_FQN ->
                        itemsColorSuffixByCollection[collField]
                    else -> null
                }
                if (suffix != null) {
                    val argExpr = call.getArgument(0)
                    val colorConst = extractConstantDyeColor(argExpr, hasDyeColorImport, locallyDeclared)
                    if (colorConst != null) {
                        val replacement = "$ownerStr.${colorConst}_$suffix"
                        call.replace(parser.parseExpression<Expression>(replacement).result.get())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $scopeStr.pick($argExpr) to $replacement",
                            "$scopeStr.pick($argExpr)", replacement,
                            Confidence.HIGH, RULE_OBJECT_COLLECTION_FIELD,
                        )
                        continue
                    }
                    if (argExpr !is NullLiteralExpr) {
                        val switchExprText = buildColorPickSwitchExprText(ownerStr, suffix, argExpr)
                        call.replace(parser.parseExpression<Expression>(switchExprText).result.get())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $scopeStr.pick($argExpr) to exhaustive DyeColor switch expression",
                            "$scopeStr.pick($argExpr)", switchExprText,
                            Confidence.HIGH, RULE_OBJECT_COLLECTION_PICK_SWITCH,
                        )
                        continue
                    }
                }
            }

            // 4.2 Reverse WeatheringCopperCollection concrete accessor: Blocks/Items.<COLL>.weathering()/.waxed().<stage>()
            if (call.arguments.isEmpty() && name in COPPER_STAGE_METHODS && scope is MethodCallExpr &&
                scope.arguments.isEmpty() && (scope.nameAsString == "weathering" || scope.nameAsString == "waxed")
            ) {
                val innerScope = scope.scope.orElse(null)
                if (innerScope is FieldAccessExpr) {
                    val ownerStr = innerScope.scope.toString()
                    val collField = innerScope.nameAsString
                    val copper = when {
                        (ownerStr == "Blocks" && hasBlocksImport && "Blocks" !in locallyDeclared) || ownerStr == BLOCKS_FQN ->
                            blocksCopperByCollection[collField]
                        (ownerStr == "Items" && hasItemsImport && "Items" !in locallyDeclared) || ownerStr == ITEMS_FQN ->
                            itemsCopperByCollection[collField]
                        else -> null
                    }
                    if (copper != null) {
                        val waxed = scope.nameAsString == "waxed"
                        val fieldName = resolveCopperFieldName(copper, waxed, name)
                        val replacement = "$ownerStr.$fieldName"
                        call.replace(parser.parseExpression<Expression>(replacement).result.get())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $scopeStr.$name() to $replacement",
                            "$scopeStr.$name()", replacement, Confidence.HIGH, RULE_OBJECT_COLLECTION_FIELD,
                        )
                        continue
                    }
                }
            }

            // 4.2b Reverse ColorCollection / WeatheringCopperCollection #asList() and #forEach(Consumer)
            // Bytecode-verified in mc-26.2-client.jar: asList() builds an immutable List<T> in exact DyeColor/WeatherState order;
            // forEach(Consumer<T>) visits the exact same ordered fields.
            if (((name == "asList" && call.arguments.isEmpty()) || (name == "forEach" && call.arguments.size == 1)) &&
                scope is FieldAccessExpr
            ) {
                val ownerStr = scope.scope.toString()
                val collField = scope.nameAsString
                val isBlocksOwner = (ownerStr == "Blocks" && hasBlocksImport && "Blocks" !in locallyDeclared) || ownerStr == BLOCKS_FQN
                val isItemsOwner = (ownerStr == "Items" && hasItemsImport && "Items" !in locallyDeclared) || ownerStr == ITEMS_FQN
                val elemExprs: List<String>? = when {
                    isBlocksOwner && collField in blocksColorSuffixByCollection ->
                        colorCollectionElementExprs(ownerStr, blocksColorSuffixByCollection.getValue(collField))
                    isItemsOwner && collField in itemsColorSuffixByCollection ->
                        colorCollectionElementExprs(ownerStr, itemsColorSuffixByCollection.getValue(collField))
                    isBlocksOwner && collField in blocksCopperByCollection ->
                        copperCollectionElementExprs(ownerStr, blocksCopperByCollection.getValue(collField))
                    isItemsOwner && collField in itemsCopperByCollection ->
                        copperCollectionElementExprs(ownerStr, itemsCopperByCollection.getValue(collField))
                    else -> null
                }
                if (elemExprs != null) {
                    val listExpr = "java.util.List.of(${elemExprs.joinToString(", ")})"
                    val replacement = if (name == "asList") listExpr else "$listExpr.forEach(${call.getArgument(0)})"
                    val before = call.toString()
                    call.replace(parser.parseExpression<Expression>(replacement).result.get())
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport $scopeStr.$name(...) to immutable java.util.List.of(...) for 26.1.2",
                        before, replacement, Confidence.HIGH, RULE_OBJECT_COLLECTION_LIST,
                    )
                    continue
                }
            }

            // 4.3 Refuse non-lossless ColorCollection / WeatheringCopperCollection container methods
            if (name in NON_LOSSLESS_COLLECTION_METHODS && scope is FieldAccessExpr) {
                val ownerStr = scope.scope.toString()
                val collField = scope.nameAsString
                val isBlockColl = ((ownerStr == "Blocks" && hasBlocksImport && "Blocks" !in locallyDeclared) || ownerStr == BLOCKS_FQN) &&
                    (collField in blocksColorSuffixByCollection || collField in blocksCopperByCollection)
                val isItemColl = ((ownerStr == "Items" && hasItemsImport && "Items" !in locallyDeclared) || ownerStr == ITEMS_FQN) &&
                    (collField in itemsColorSuffixByCollection || collField in itemsCopperByCollection)
                if (isBlockColl || isItemColl) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_COLLECTION_API,
                        file,
                        call.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] $ownerStr.$collField.$name(...) uses 26.2 collection container operations with no single-field 26.1.2 equivalent.",
                    )
                    continue
                }
            }

            // 4.4 Reverse BlockItemTags.<TAG>.block() / .item() -> BlockTags.<TAG> / ItemTags.<TAG>
            if (call.arguments.isEmpty() && (name == "block" || name == "item") && scope is FieldAccessExpr) {
                val ownerStr = scope.scope.toString()
                if ((ownerStr == "BlockItemTags" && hasBlockItemTagsImport && "BlockItemTags" !in locallyDeclared) ||
                    ownerStr == BLOCK_ITEM_TAGS_FQN
                ) {
                    val tagName = scope.nameAsString
                    val targetOwnerFqn = blockItemTagTargetByKey[tagName to name]
                    if (targetOwnerFqn != null) {
                        val targetOwnerExpr = if (ownerStr == BLOCK_ITEM_TAGS_FQN) {
                            targetOwnerFqn
                        } else {
                            importsToAdd += targetOwnerFqn
                            targetOwnerFqn.substringAfterLast('.')
                        }
                        val replacement = "$targetOwnerExpr.$tagName"
                        call.replace(parser.parseExpression<Expression>(replacement).result.get())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $scopeStr.$name() to $replacement",
                            "$scopeStr.$name()", replacement, Confidence.HIGH, RULE_BLOCK_ITEM_TAGS,
                        )
                        continue
                    }
                }
            }

            // 4.5 Reverse TreeConfiguration.defaultPlaceBelowTreeTrunkProvider(...) -> explicit refusal
            if (name == "defaultPlaceBelowTreeTrunkProvider" &&
                ((scopeStr == "TreeConfiguration" && hasTreeConfigImport && "TreeConfiguration" !in locallyDeclared &&
                    resolveScopedVarType("TreeConfiguration", call, fieldTypes) == null) ||
                    scopeStr == TREE_CONFIG_FQN)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_TREE_DEFAULT_BELOW_TRUNK,
                    file,
                    call.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] TreeConfiguration#defaultPlaceBelowTreeTrunkProvider was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }

            // 4.6 Reverse *.hud.* calls (Minecraft.gui.hud.* and Gui.hud.*)
            if (scope is FieldAccessExpr && scope.nameAsString == "hud") {
                val guiScope = scope.scope
                val mcScopeFromGui = if (guiScope is FieldAccessExpr && guiScope.nameAsString == "gui" &&
                    isMinecraftReceiver(guiScope.scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
                ) guiScope.scope else null

                if (mcScopeFromGui != null) {
                    if (name == "isHidden" && call.arguments.isEmpty()) {
                        val replacement = "$mcScopeFromGui.options.hideGui"
                        call.replace(parser.parseExpression<Expression>(replacement).result.get())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $mcScopeFromGui.gui.hud.isHidden() to $replacement",
                            "$mcScopeFromGui.gui.hud.isHidden()", replacement, Confidence.HIGH, RULE_HUD_IS_HIDDEN,
                        )
                        continue
                    }
                    if (name == "getWaypointStyles" && call.arguments.isEmpty()) {
                        call.setScope(mcScopeFromGui.clone())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $mcScopeFromGui.gui.hud.getWaypointStyles() to $mcScopeFromGui.getWaypointStyles()",
                            "$mcScopeFromGui.gui.hud.getWaypointStyles()", "$mcScopeFromGui.getWaypointStyles()",
                            Confidence.HIGH, RULE_GUI_HUD,
                        )
                        continue
                    }
                    if (name in HUD_TO_GUI_METHODS) {
                        call.setScope(guiScope.clone())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $guiScope.hud.$name to $guiScope.$name",
                            "$guiScope.hud.$name", "$guiScope.$name", Confidence.HIGH, RULE_GUI_HUD,
                        )
                        continue
                    }
                    refusals += RuleRefusal(
                        RULE_REFUSE_HUD_API,
                        file,
                        call.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Hud#$name has no lossless 26.1.2 Gui equivalent.",
                    )
                    continue
                } else if (isGuiReceiver(guiScope, call, fieldTypes, hasGuiImport, hasMinecraftImport, imports, packageName, locallyDeclared)) {
                    if (name in HUD_TO_GUI_METHODS) {
                        call.setScope(guiScope.clone())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport $guiScope.hud.$name to $guiScope.$name",
                            "$guiScope.hud.$name", "$guiScope.$name", Confidence.HIGH, RULE_GUI_HUD,
                        )
                        continue
                    }
                    refusals += RuleRefusal(
                        RULE_REFUSE_HUD_API,
                        file,
                        call.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Detached Gui.hud#$name has no lossless 26.1.2 Gui equivalent without a Minecraft receiver.",
                    )
                    continue
                }
            }

            // 4.7 Reverse Minecraft.gui.screen(), toastManager(), setScreen/setOverlay/openChatScreen
            if (scope is FieldAccessExpr && scope.nameAsString == "gui" &&
                isMinecraftReceiver(scope.scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
            ) {
                val mcScope = scope.scope
                if (name == "screen" && call.arguments.isEmpty()) {
                    val replacement = "$mcScope.screen"
                    call.replace(parser.parseExpression<Expression>(replacement).result.get())
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport $mcScope.gui.screen() to $replacement",
                        "$mcScope.gui.screen()", replacement, Confidence.HIGH, RULE_GUI_SCREEN,
                    )
                    continue
                }
                val mappedGetter = GUI_TO_MINECRAFT_GETTERS[name]
                if (mappedGetter != null && call.arguments.isEmpty()) {
                    val replacement = "$mcScope.$mappedGetter()"
                    call.replace(parser.parseExpression<Expression>(replacement).result.get())
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport $mcScope.gui.$name() to $replacement",
                        "$mcScope.gui.$name()", replacement, Confidence.HIGH, RULE_GUI_TOAST_MANAGER,
                    )
                    continue
                }
                if (name in GUI_TO_MINECRAFT_METHODS) {
                    call.setScope(mcScope.clone())
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport $mcScope.gui.$name to $mcScope.$name",
                        "$mcScope.gui.$name", "$mcScope.$name", Confidence.HIGH, RULE_GUI_SCREEN,
                    )
                    continue
                }
            }

            // 4.8 Reverse GameRenderer#mainCamera() -> getMainCamera()
            if (name == "mainCamera" && call.arguments.isEmpty() &&
                isGameRendererReceiver(scope, call, fieldTypes, hasGameRendererImport, hasMinecraftImport, imports, packageName, locallyDeclared)
            ) {
                call.setName("getMainCamera")
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport GameRenderer#mainCamera() to getMainCamera()",
                    "$scope.mainCamera()", "$scope.getMainCamera()",
                    Confidence.HIGH, RULE_GAME_RENDERER_MAIN_CAMERA,
                )
                continue
            }

            // 4.8b Reverse GameRenderer#gameRenderState() -> getGameRenderState()
            // Bytecode-verified in mc-26.2-client.jar vs mc-26.1.2-client.jar.
            if (name == "gameRenderState" && call.arguments.isEmpty() &&
                isGameRendererReceiver(scope, call, fieldTypes, hasGameRendererImport, hasMinecraftImport, imports, packageName, locallyDeclared)
            ) {
                call.setName("getGameRenderState")
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport GameRenderer#gameRenderState() to getGameRenderState()",
                    "$scope.gameRenderState()", "$scope.getGameRenderState()",
                    Confidence.HIGH, RULE_GAME_RENDERER_STATE,
                )
                continue
            }

            // 4.9 Reverse <mc>.gameRenderer.mainRenderTarget() -> <mc>.getMainRenderTarget()
            if (name == "mainRenderTarget" && call.arguments.isEmpty() &&
                scope is FieldAccessExpr && scope.nameAsString == "gameRenderer" &&
                isMinecraftReceiver(scope.scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
            ) {
                val mcScope = scope.scope
                val replacement = "$mcScope.getMainRenderTarget()"
                call.replace(parser.parseExpression<Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport $mcScope.gameRenderer.mainRenderTarget() to $replacement",
                    "$mcScope.gameRenderer.mainRenderTarget()", replacement,
                    Confidence.HIGH, RULE_MINECRAFT_MAIN_RENDER_TARGET,
                )
                continue
            }

            // 4.10 Reverse Minecraft.levelExtractor.* -> levelRenderer.* (refuse blockChanged & unmapped methods)
            if (scope is FieldAccessExpr && scope.nameAsString == "levelExtractor" &&
                isMinecraftReceiver(scope.scope, call, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
            ) {
                if (name in LEVEL_EXTRACTOR_TO_RENDERER_METHODS) {
                    scope.setName("levelRenderer")
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport Minecraft.levelExtractor.$name to levelRenderer.$name",
                        "${scope.scope}.levelExtractor.$name", "${scope.scope}.levelRenderer.$name",
                        Confidence.HIGH, RULE_LEVEL_EXTRACTOR,
                    )
                    continue
                }
                if (name == "blockChanged") {
                    refusals += RuleRefusal(
                        RULE_REFUSE_LEVEL_EXTRACTOR_BLOCK_CHANGED,
                        file,
                        call.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] LevelExtractor#blockChanged(BlockPos, int) lacks the BlockGetter and old/new BlockState arguments required by 26.1.2 LevelRenderer#blockChanged(BlockGetter, BlockPos, BlockState, BlockState, int).",
                    )
                    continue
                }
                refusals += RuleRefusal(
                    RULE_REFUSE_LEVEL_EXTRACTOR,
                    file,
                    call.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] LevelExtractor#$name has no verified 26.1.2 LevelRenderer equivalent.",
                )
                continue
            }

            // 4.11 Reverse EntityType.*StackConfig(...).apply(entity) -> .accept(entity)
            if (name == "apply" && call.arguments.size == 1 &&
                isPostSpawnProcessorCall(scope, hasEntityTypeImport, locallyDeclared)
            ) {
                call.setName("accept")
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport PostSpawnProcessor#apply(...) to Consumer#accept(...)",
                    "apply", "accept", Confidence.HIGH, RULE_POST_SPAWN_PROCESSOR_ACCEPT,
                )
                continue
            }

            // 4.12 Reverse MobEffect#isInstantaneous() / applyInstantaneousEffect(6 args)
            if (((name == "isInstantaneous" && call.arguments.isEmpty()) ||
                    (name == "applyInstantaneousEffect" && call.arguments.size == 6)) &&
                isMobEffectReceiver(scope, call, fieldTypes, hasMobEffectImport, hasInstantMobEffectImport, locallyDeclared)
            ) {
                val targetName = if (name == "isInstantaneous") "isInstantenous" else "applyInstantenousEffect"
                call.setName(targetName)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport MobEffect#$name to $targetName",
                    name, targetName, Confidence.HIGH, RULE_MOB_EFFECT_INSTANTANEOUS,
                )
                continue
            }

            // 4.13 Reverse RuinedPortalPiece.Properties record accessor calls -> field reads
            if (name in RUINED_PORTAL_PROPERTIES_FIELDS && call.arguments.isEmpty() &&
                isRuinedPortalPropertiesReceiver(scope, call, fieldTypes, hasRuinedPortalPieceImport, locallyDeclared)
            ) {
                val replacement = "$scope.$name"
                call.replace(parser.parseExpression<Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport RuinedPortalPiece.Properties#$name() record accessor to field read",
                    "$scope.$name()", replacement, Confidence.HIGH, RULE_RUINED_PORTAL_PROPERTIES_FIELD,
                )
                continue
            }

            // 4.13b Explicit refusal: ParticleRenderType#shorthand() does not exist in 26.1.2
            if (name == "shorthand" && call.arguments.isEmpty() &&
                isParticleRenderTypeExpr(scope, call, fieldTypes, hasParticleRenderTypeImport, locallyDeclared)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND,
                    file,
                    call.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] ParticleRenderType#shorthand() was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }

            // 4.13c GuiGraphicsExtractor#entity(EntityRenderState, float, Vector3f, Quaternionf, Quaternionf, int, int, int, int):
            // 26.2 widened args 2/3/4 from Vector3f/Quaternionf to Vector3fc/Quaternionfc.
            // Convert side-effect-free local/field references of declared read-only JOML interface types via null-safe copy constructors.
            if (name == "entity" && call.arguments.size == 9) {
                val recvType = when (scope) {
                    is NameExpr -> resolveScopedVarType(scope.nameAsString, call, fieldTypes)
                    is FieldAccessExpr -> if (scope.scope is ThisExpr) fieldTypes[scope.nameAsString] else null
                    else -> null
                }
                if (matchesType(recvType, "GuiGraphicsExtractor", GUI_GRAPHICS_EXTRACTOR_FQN, hasGuiGraphicsExtractorImport, locallyDeclared)) {
                    var jomlChanged = false
                    val specs = listOf(
                        Triple(2, "Vector3fc" to VECTOR3FC_FQN, Triple("Vector3f", VECTOR3F_FQN, hasVector3fcImport)),
                        Triple(3, "Quaternionfc" to QUATERNIONFC_FQN, Triple("Quaternionf", QUATERNIONF_FQN, hasQuaternionfcImport)),
                        Triple(4, "Quaternionfc" to QUATERNIONFC_FQN, Triple("Quaternionf", QUATERNIONF_FQN, hasQuaternionfcImport)),
                    )
                    for ((argIdx, roPair, mutTriple) in specs) {
                        val arg = call.getArgument(argIdx)
                        val argVarType = when (arg) {
                            is NameExpr -> resolveScopedVarType(arg.nameAsString, call, fieldTypes)
                            is FieldAccessExpr -> if (arg.scope is ThisExpr) fieldTypes[arg.nameAsString] else null
                            else -> null
                        }
                        if (matchesType(argVarType, roPair.first, roPair.second, mutTriple.third, locallyDeclared)) {
                            val ctorType = if (mutTriple.first !in locallyDeclared &&
                                (imports[mutTriple.first] == null || imports[mutTriple.first]?.nameAsString == mutTriple.second)
                            ) {
                                importsToAdd += mutTriple.second
                                mutTriple.first
                            } else {
                                mutTriple.second
                            }
                            val argText = arg.toString()
                            val wrapped = parser.parseExpression<Expression>("($argText == null ? null : new $ctorType($argText))").result.get()
                            call.setArgument(argIdx, wrapped)
                            jomlChanged = true
                        }
                    }
                    if (jomlChanged) {
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport GuiGraphicsExtractor#entity read-only JOML Vector3fc/Quaternionfc arguments to mutable 26.1.2 copy constructors",
                            "GuiGraphicsExtractor#entity(..., Vector3fc/Quaternionfc, ...)",
                            "GuiGraphicsExtractor#entity(..., new Vector3f/Quaternionf(...), ...)",
                            Confidence.HIGH, RULE_GUI_ENTITY_JOML_COPY,
                        )
                        continue
                    }
                }
            }

            // 4.13d EntityType.create(..., new EntitySpawnRequest(reason, false)) -> EntityType.create(..., reason)
            // and EntityType.loadEntityRecursive(tagOrInput, level, new EntitySpawnRequest(reason, false), processor)
            //   -> EntityType.loadEntityRecursive(tagOrInput, level, reason, processor)
            // Bytecode-verified in mc-26.2-client.jar vs mc-26.1.2-client.jar: only ignoreChecks == false is lossless.
            val esrArgIdx = when {
                name == "create" && (call.arguments.size == 2 || call.arguments.size == 3) -> call.arguments.size - 1
                name == "loadEntityRecursive" && call.arguments.size == 4 &&
                    (
                        scopeStr == ENTITY_TYPE_FQN ||
                            (scopeStr == "EntityType" && hasEntityTypeImport && "EntityType" !in locallyDeclared &&
                                resolveScopedVarType("EntityType", call, fieldTypes) == null)
                        ) -> 2
                else -> -1
            }
            if (esrArgIdx >= 0) {
                val esrArg = call.getArgument(esrArgIdx)
                if (esrArg is ObjectCreationExpr && esrArg.arguments.size == 2) {
                    val ctorType = esrArg.type.nameWithScope
                    val isEsr = ctorType == ENTITY_SPAWN_REQUEST_FQN ||
                        (ctorType == "EntitySpawnRequest" && hasEntitySpawnRequestImport && "EntitySpawnRequest" !in locallyDeclared)
                    if (isEsr) {
                        val ignoreArg = esrArg.getArgument(1)
                        if (ignoreArg is BooleanLiteralExpr && !ignoreArg.value) {
                            val before = esrArg.toString()
                            val reasonExpr = esrArg.getArgument(0).clone()
                            call.setArgument(esrArgIdx, reasonExpr)
                            changed = true
                            changes += Change(
                                file, call.begin.map { it.line }.orElse(1),
                                "Backport EntityType.$name(..., new EntitySpawnRequest(reason, false)) to EntitySpawnReason for 26.1.2",
                                before, reasonExpr.toString(),
                                Confidence.HIGH, RULE_ENTITY_SPAWN_REQUEST_UNWRAP,
                            )
                            continue
                        } else {
                            refusals += RuleRefusal(
                                RULE_REFUSE_ENTITY_SPAWN_REQUEST,
                                file,
                                esrArg.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] EntitySpawnRequest with ignoreChecks=$ignoreArg has no 26.1.2 equivalent (26.1.2 EntityType.$name always enforces spawn checks).",
                            )
                            continue
                        }
                    }
                }
            }

            // 4.13g Explicit refusal: GameTestHelper#makeMockServerPlayer(GameType) (26.2 only)
            if (name == "makeMockServerPlayer" && call.arguments.size == 1 &&
                isGameTestHelperExpr(scope, call, fieldTypes, hasGameTestHelperImport, locallyDeclared)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_GAMETEST_MOCK_SERVER_PLAYER,
                    file,
                    call.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] GameTestHelper#makeMockServerPlayer(GameType) was introduced in Minecraft 26.2 and has no equivalent in 26.1.2.",
                )
                continue
            }

            // 4.13h Explicit refusal: OrderedSubmitNodeCollector#submitMovingBlock(PoseStack, MovingBlockRenderState, int outlineColor)
            // 26.1.2 only provides 2-arg submitMovingBlock(PoseStack, MovingBlockRenderState) without an outline color parameter.
            if (name == "submitMovingBlock" && call.arguments.size == 3 &&
                isSubmitNodeCollectorExpr(scope, call, fieldTypes, hasSubmitNodeCollectorImport, locallyDeclared)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_SUBMIT_MOVING_BLOCK_OUTLINE,
                    file,
                    call.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] 26.2 OrderedSubmitNodeCollector#submitMovingBlock(PoseStack, MovingBlockRenderState, int outlineColor) has no 26.1.2 3-arg equivalent.",
                )
                continue
            }

            // 4.13i Explicit refusal: Villager#setVillagerDataFinalized(boolean) / getVillagerDataFinalized() (26.2 only)
            if (((name == "setVillagerDataFinalized" && call.arguments.size == 1) ||
                    (name == "getVillagerDataFinalized" && call.arguments.isEmpty())) &&
                isVillagerExpr(scope, call, fieldTypes, hasVillagerImport, locallyDeclared)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VILLAGER_DATA_FINALIZED,
                    file,
                    call.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Villager#$name was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }

            // 4.13e MutableComponent#withColor(TextColor) (26.2 only) -> MutableComponent#withStyle(mpStyle -> mpStyle.withColor(tc))
            // Bytecode-verified in mc-26.2-client.jar: withColor(TextColor) literally executes setStyle(getStyle().withColor(color)).
            // Leaves MutableComponent#withColor(int) and Style#withColor(TextColor) untouched.
            if (name == "withColor" && call.arguments.size == 1 &&
                isMutableComponentExpr(scope, call, fieldTypes, hasComponentImport, hasMutableComponentImport, locallyDeclared) &&
                isTextColorExpr(call.getArgument(0), call, fieldTypes, hasTextColorImport, locallyDeclared)
            ) {
                val argExpr = call.getArgument(0)
                val usedNames = call.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                val paramName = generateSequence(0) { it + 1 }
                    .map { if (it == 0) "mpStyle" else "mpStyle$it" }
                    .first { it !in usedNames }
                val lambdaExpr = parser.parseExpression<Expression>("$paramName -> $paramName.withColor($argExpr)").result.get()
                val before = call.toString()
                call.setName("withStyle")
                call.setArgument(0, lambdaExpr)
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport 26.2 MutableComponent#withColor(TextColor) to MutableComponent#withStyle(UnaryOperator<Style>)",
                    before, call.toString(),
                    Confidence.HIGH, RULE_MUTABLE_COMPONENT_WITH_COLOR,
                )
                continue
            }

            // 4.13f ChunkAccess#markPosForPostProcessing(BlockPos) -> markPosForPostprocessing(BlockPos)
            // Bytecode-verified in mc-26.2-client.jar vs mc-26.1.2-client.jar (capitalization typo fixed in 26.2).
            if (name == "markPosForPostProcessing" && call.arguments.size == 1 &&
                isChunkAccessExpr(scope, call, fieldTypes, hasChunkAccessImport, hasLevelImport, locallyDeclared)
            ) {
                call.setName("markPosForPostprocessing")
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport ChunkAccess#markPosForPostProcessing(BlockPos) to 26.1.2 markPosForPostprocessing(BlockPos)",
                    "markPosForPostProcessing", "markPosForPostprocessing",
                    Confidence.HIGH, RULE_CHUNK_ACCESS_POSTPROCESSING,
                )
                continue
            }

            // 4.14 Fully-qualified & simple static call scopes on renamed types
            val movedCallScope = typeRenamesByFqn[scopeStr]
            if (movedCallScope != null) {
                val targetScope = movedCallScope.to.replace('$', '.')
                call.setScope(parser.parseExpression<Expression>(targetScope).result.get())
                changed = true
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Backport qualified static call scope $scopeStr -> $targetScope",
                    "$scopeStr.$name", "$targetScope.$name", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }
            if (scope is NameExpr && resolveScopedVarType(scopeStr, call, fieldTypes) == null) {
                val nestedTarget = nestedTargetRenames[scopeStr]
                if (nestedTarget != null) {
                    val targetScope = "${nestedTarget.outerSimple}.${nestedTarget.innerSimple}"
                    call.setScope(parser.parseExpression<Expression>(targetScope).result.get())
                    importsToAdd += nestedTarget.outerFqn
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport static call scope $scopeStr -> $targetScope",
                        "$scopeStr.$name", "$targetScope.$name", Confidence.HIGH, RULE_TYPE_RENAME,
                    )
                    continue
                }
                val renamedDelta = renamesForUnit[scopeStr]
                if (renamedDelta != null) {
                    val newSimple = renamedDelta.to.replace('$', '.').substringAfterLast('.')
                    if (newSimple != scopeStr) {
                        call.setScope(parser.parseExpression<Expression>(newSimple).result.get())
                        changed = true
                        changes += Change(
                            file, call.begin.map { it.line }.orElse(1),
                            "Backport static call scope $scopeStr -> $newSimple",
                            "$scopeStr.$name", "$newSimple.$name", Confidence.HIGH, RULE_TYPE_RENAME,
                        )
                    }
                }
            }
        }

        // 4b. Reverse TagsProvider<T> -> IntrinsicHolderTagsProvider<T>: unwrap ResourceKey<T> arguments
        // (direct .builtInRegistryHolder().key(), ResourceKey.create(Registries.*, BuiltInRegistries.*.getKey(x)),
        // BuiltInRegistries.*.getResourceKey(x).orElseThrow(), proven same-class key(x) helpers, and DeferredHolder#getKey() -> get()).
        // Run after Step 4 so nested collection/tag expressions inside add(...) are already backported before unwrapping.
        val keyHelperMethods = collectRegistryKeyHelperMethods(cu)
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.parentNode.isEmpty) continue
            val scope = call.scope.orElse(null) ?: continue
            val name = call.nameAsString
            if ((name == "add" || name == "addOptional") && call.arguments.isNotEmpty() &&
                isTagAppenderChain(scope, call, fieldTypes) &&
                isInsideIntrinsicTagsProvider(call, imports, scopePackages, locallyDeclared)
            ) {
                var unwrappedAny = false
                for (i in 0 until call.arguments.size) {
                    val arg = call.getArgument(i)
                    val unwrapped = unwrapIntrinsicTagKeyArg(arg, call, fieldTypes, keyHelperMethods) ?: continue
                    call.setArgument(i, unwrapped)
                    unwrappedAny = true
                }
                if (unwrappedAny) {
                    changed = true
                    changes += Change(
                        file, call.begin.map { it.line }.orElse(1),
                        "Backport ResourceKey<T> argument to intrinsic T inside IntrinsicHolderTagsProvider TagAppender.$name",
                        "$name(ResourceKey<T>)", "$name(T)",
                        Confidence.HIGH, RULE_TAGS_PROVIDER_UNWRAP_KEY,
                    )
                }
            }
        }

        // 5. FieldAccessExpr rewrites
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.parentNode.isEmpty) continue
            val scopeStr = fa.scope.toString()
            val fieldName = fa.nameAsString

            // Fully-qualified static field access on a moved class
            val movedScope = typeRenamesByFqn[scopeStr]
            if (movedScope != null) {
                val targetScope = movedScope.to.replace('$', '.')
                fa.setScope(parser.parseExpression<Expression>(targetScope).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Backport qualified field scope $scopeStr -> $targetScope",
                    "$scopeStr.$fieldName", "$targetScope.$fieldName", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            // Simple-name static field access on a renamed/nested-target/wildcard-refused class
            if (fa.scope is NameExpr && resolveScopedVarType(scopeStr, fa, fieldTypes) == null) {
                if (scopeStr !in locallyDeclared && scopeStr !in imports) {
                    val wildcardRefused = scopePackages.firstNotNullOfOrNull { pkg -> refusedByFqn["$pkg.$scopeStr"] }
                    if (wildcardRefused != null) {
                        refusals += RuleRefusal(
                            wildcardRefused.ruleId,
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            wildcardRefused.reason,
                        )
                        continue
                    }
                    if (scopeStr == "Hud" && hasHudImport && fieldName !in HUD_NESTED_TYPES) {
                        refusals += RuleRefusal(
                            RULE_REFUSE_HUD_API,
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] Direct net.minecraft.client.gui.Hud references do not exist in Minecraft 26.1.2.",
                        )
                        continue
                    }
                }
                val nestedTarget = nestedTargetRenames[scopeStr]
                if (nestedTarget != null) {
                    val targetScope = "${nestedTarget.outerSimple}.${nestedTarget.innerSimple}"
                    fa.setScope(parser.parseExpression<Expression>(targetScope).result.get())
                    importsToAdd += nestedTarget.outerFqn
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Backport static field scope $scopeStr -> $targetScope",
                        "$scopeStr.$fieldName", "$targetScope.$fieldName", Confidence.HIGH, RULE_TYPE_RENAME,
                    )
                    continue
                }
                val renamedDelta = renamesForUnit[scopeStr]
                if (renamedDelta != null) {
                    val newSimple = renamedDelta.to.replace('$', '.').substringAfterLast('.')
                    if (newSimple != scopeStr) {
                        fa.setScope(parser.parseExpression<Expression>(newSimple).result.get())
                        changed = true
                        changes += Change(
                            file, fa.begin.map { it.line }.orElse(1),
                            "Backport static field scope $scopeStr -> $newSimple",
                            "$scopeStr.$fieldName", "$newSimple.$fieldName", Confidence.HIGH, RULE_TYPE_RENAME,
                        )
                        continue
                    }
                }
            }

            // TextColor.<LEGACY_COLOR> -> TextColor.fromLegacyFormat(ChatFormatting.<LEGACY_COLOR>)
            if (fieldName in LEGACY_TEXT_COLOR_FIELDS &&
                ((scopeStr == "TextColor" && hasTextColorImport && "TextColor" !in locallyDeclared &&
                    resolveScopedVarType("TextColor", fa, fieldTypes) == null) ||
                    scopeStr == TEXT_COLOR_FQN)
            ) {
                val cfRef = if ("ChatFormatting" !in locallyDeclared &&
                    (imports["ChatFormatting"] == null || imports["ChatFormatting"]?.nameAsString == CHAT_FORMATTING_FQN)
                ) {
                    importsToAdd += CHAT_FORMATTING_FQN
                    "ChatFormatting"
                } else {
                    CHAT_FORMATTING_FQN
                }
                val tcRef = if (scopeStr == TEXT_COLOR_FQN) TEXT_COLOR_FQN else "TextColor"
                val replacement = "$tcRef.fromLegacyFormat($cfRef.$fieldName)"
                fa.replace(parser.parseExpression<Expression>(replacement).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Backport 26.2 TextColor.$fieldName constant to $replacement",
                    "$scopeStr.$fieldName", replacement,
                    Confidence.HIGH, RULE_TEXT_COLOR_CONSTANT,
                )
                continue
            }

            // Explicit refusal: 26.2-only vanilla Blocks.* / Items.* fields (e.g. Blocks.CINNABAR, Items.SULFUR)
            if (fieldName in removedBlocksFields &&
                ((scopeStr == "Blocks" && hasBlocksImport && "Blocks" !in locallyDeclared &&
                    resolveScopedVarType("Blocks", fa, fieldTypes) == null) ||
                    scopeStr == BLOCKS_FQN)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VANILLA_262_CONTENT,
                    file,
                    fa.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Vanilla Blocks.$fieldName was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }
            if (fieldName in removedItemsFields &&
                ((scopeStr == "Items" && hasItemsImport && "Items" !in locallyDeclared &&
                    resolveScopedVarType("Items", fa, fieldTypes) == null) ||
                    scopeStr == ITEMS_FQN)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VANILLA_262_CONTENT,
                    file,
                    fa.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Vanilla Items.$fieldName was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }
            if (fieldName in removedBlockTagsFields &&
                ((scopeStr == "BlockTags" && hasBlockTagsImport && "BlockTags" !in locallyDeclared &&
                    resolveScopedVarType("BlockTags", fa, fieldTypes) == null) ||
                    scopeStr == BLOCK_TAGS_FQN)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VANILLA_262_CONTENT,
                    file,
                    fa.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Vanilla BlockTags.$fieldName was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }
            if (fieldName in removedItemTagsFields &&
                ((scopeStr == "ItemTags" && hasItemTagsImport && "ItemTags" !in locallyDeclared &&
                    resolveScopedVarType("ItemTags", fa, fieldTypes) == null) ||
                    scopeStr == ITEM_TAGS_FQN)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VANILLA_262_CONTENT,
                    file,
                    fa.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Vanilla ItemTags.$fieldName was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }
            if (fieldName in removedEntityTypeTagsFields &&
                ((scopeStr == "EntityTypeTags" && hasEntityTypeTagsImport && "EntityTypeTags" !in locallyDeclared &&
                    resolveScopedVarType("EntityTypeTags", fa, fieldTypes) == null) ||
                    scopeStr == ENTITY_TYPE_TAGS_FQN)
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_VANILLA_262_CONTENT,
                    file,
                    fa.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] Vanilla EntityTypeTags.$fieldName was introduced in Minecraft 26.2 and does not exist in 26.1.2.",
                )
                continue
            }

            // The registry holders are not interchangeable. Only a local zero write
            // to the client player's name-tag distance has the same effect.
            if (fieldName == "NAME_TAG_DISTANCE" &&
                ((scopeStr == "Attributes" && hasAttributesImport && "Attributes" !in locallyDeclared &&
                    resolveScopedVarType("Attributes", fa, fieldTypes) == null) ||
                    scopeStr == ATTRIBUTES_FQN)
            ) {
                if (isRemotePlayerNameTagZero(fa, cu, locallyDeclared)) {
                    fa.setScope(parser.parseExpression<Expression>(NEOFORGE_MOD_FQN).result.get())
                    fa.setName("NAMETAG_DISTANCE")
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Set the remote player's name-tag distance to zero on NeoForge 26.1.2",
                        "$scopeStr.$fieldName", "$NEOFORGE_MOD_FQN.NAMETAG_DISTANCE",
                        Confidence.HIGH, RULE_REMOTE_PLAYER_NAME_TAG_ZERO,
                    )
                    continue
                }
                refusals += RuleRefusal(
                    RULE_REFUSE_VANILLA_NAMETAG_DISTANCE,
                    file,
                    fa.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] Vanilla Attributes.NAME_TAG_DISTANCE (26.2) does not losslessly map to 26.1.2 NeoForgeMod.NAMETAG_DISTANCE (different registry ID and clamp range).",
                )
                continue
            }

            // Hud.HeartType / Hud.ContextualInfo -> Gui.HeartType / Gui.ContextualInfo (expression scope)
            if ((fieldName == "HeartType" || fieldName == "ContextualInfo") &&
                ((scopeStr == "Hud" && hasHudImport && "Hud" !in locallyDeclared) || scopeStr == HUD_FQN)
            ) {
                val newScope = if (scopeStr == HUD_FQN) GUI_FQN else {
                    importsToAdd += GUI_FQN
                    "Gui"
                }
                fa.setScope(parser.parseExpression<Expression>(newScope).result.get())
                changed = true
                changes += Change(
                    file, fa.begin.map { it.line }.orElse(1),
                    "Backport $scopeStr.$fieldName -> $newScope.$fieldName",
                    "$scopeStr.$fieldName", "$newScope.$fieldName", Confidence.HIGH, RULE_TYPE_RENAME,
                )
                continue
            }

            // EntityTypes.<FIELD> -> EntityType.<FIELD>
            if ((scopeStr == "EntityTypes" && hasEntityTypesImport && "EntityTypes" !in locallyDeclared) ||
                scopeStr == ENTITY_TYPES_FQN
            ) {
                if (fieldName in entityTypesFields) {
                    val newScope = if (scopeStr == ENTITY_TYPES_FQN) ENTITY_TYPE_FQN else {
                        importsToAdd += ENTITY_TYPE_FQN
                        "EntityType"
                    }
                    fa.setScope(parser.parseExpression<Expression>(newScope).result.get())
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Move field access $scopeStr.$fieldName -> $newScope.$fieldName",
                        "$scopeStr.$fieldName", "$newScope.$fieldName", Confidence.HIGH, RULE_MOVED_REGISTRY_FIELD,
                    )
                } else {
                    refusals += RuleRefusal(
                        RULE_REFUSE_UNMAPPED_ENTITY_TYPES,
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] EntityTypes.$fieldName has no matching EntityType field in Minecraft 26.1.2.",
                    )
                }
                continue
            }

            // BlockEntityTypes.<FIELD> -> BlockEntityType.<FIELD>
            if ((scopeStr == "BlockEntityTypes" && hasBlockEntityTypesImport && "BlockEntityTypes" !in locallyDeclared) ||
                scopeStr == BLOCK_ENTITY_TYPES_FQN
            ) {
                if (fieldName in blockEntityTypesFields) {
                    val newScope = if (scopeStr == BLOCK_ENTITY_TYPES_FQN) BLOCK_ENTITY_TYPE_FQN else {
                        importsToAdd += BLOCK_ENTITY_TYPE_FQN
                        "BlockEntityType"
                    }
                    fa.setScope(parser.parseExpression<Expression>(newScope).result.get())
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Move field access $scopeStr.$fieldName -> $newScope.$fieldName",
                        "$scopeStr.$fieldName", "$newScope.$fieldName", Confidence.HIGH, RULE_MOVED_REGISTRY_FIELD,
                    )
                } else {
                    refusals += RuleRefusal(
                        RULE_REFUSE_UNMAPPED_BLOCK_ENTITY_TYPES,
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] BlockEntityTypes.$fieldName has no matching BlockEntityType field in Minecraft 26.1.2.",
                    )
                }
                continue
            }

            // NeoForge Gui#leftHeight / rightHeight moved to Hud in 26.2: <gui>.hud.leftHeight -> <gui>.leftHeight
            if (fieldName in HUD_TO_GUI_FIELDS && fa.scope is FieldAccessExpr) {
                val hudAccess = fa.scope as FieldAccessExpr
                if (hudAccess.nameAsString == "hud" &&
                    isGuiReceiver(hudAccess.scope, fa, fieldTypes, hasGuiImport, hasMinecraftImport, imports, packageName, locallyDeclared)
                ) {
                    fa.setScope(hudAccess.scope.clone())
                    changed = true
                    changes += Change(
                        file, fa.begin.map { it.line }.orElse(1),
                        "Backport ${hudAccess.scope}.hud.$fieldName to ${hudAccess.scope}.$fieldName",
                        "${hudAccess.scope}.hud.$fieldName", "${hudAccess.scope}.$fieldName",
                        Confidence.HIGH, RULE_GUI_HUD,
                    )
                    continue
                }
            }

            // Minecraft.levelExtractor.debugRenderer -> Minecraft.levelRenderer.debugRenderer (and refuse other levelExtractor fields)
            if (fa.scope is FieldAccessExpr) {
                val inner = fa.scope as FieldAccessExpr
                if (inner.nameAsString == "levelExtractor" &&
                    isMinecraftReceiver(inner.scope, fa, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
                ) {
                    if (fieldName == "debugRenderer") {
                        inner.setName("levelRenderer")
                        changed = true
                        changes += Change(
                            file, fa.begin.map { it.line }.orElse(1),
                            "Backport Minecraft.levelExtractor.debugRenderer to levelRenderer.debugRenderer",
                            "${inner.scope}.levelExtractor.debugRenderer",
                            "${inner.scope}.levelRenderer.debugRenderer",
                            Confidence.HIGH, RULE_LEVEL_EXTRACTOR,
                        )
                    } else {
                        refusals += RuleRefusal(
                            RULE_REFUSE_LEVEL_EXTRACTOR,
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] LevelExtractor.$fieldName has no verified 26.1.2 LevelRenderer equivalent.",
                        )
                    }
                    continue
                }
            }
        }

        // 6. MethodDeclaration overrides on MobEffect / InstantenousMobEffect subclasses
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.extendedTypes.any { t ->
                    val raw = t.nameWithScope
                    raw == PIP_RENDERER_FQN || (raw == "PictureInPictureRenderer" && hasPipRendererImport && "PictureInPictureRenderer" !in locallyDeclared)
                } && cls.methods.any { it.nameAsString == "renderToTexture" && it.parameters.size == 3 }
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_PIP_RENDERER_SUBMIT_NODE,
                    file,
                    cls.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] 26.2 PictureInPictureRenderer uses 0-arg super() and 3-arg renderToTexture(state, PoseStack, SubmitNodeCollector), whereas 26.1.2 requires MultiBufferSource.BufferSource and 2-arg renderToTexture(state, PoseStack).",
                )
            }
            if (!extendsMobEffect(cls, hasMobEffectImport, hasInstantMobEffectImport, locallyDeclared)) continue
            for (method in cls.methods) {
                val mName = method.nameAsString
                val targetName = when {
                    mName == "isInstantaneous" && method.parameters.isEmpty() -> "isInstantenous"
                    mName == "applyInstantaneousEffect" && method.parameters.size == 6 -> "applyInstantenousEffect"
                    else -> null
                } ?: continue
                method.setName(targetName)
                changed = true
                changes += Change(
                    file, method.begin.map { it.line }.orElse(1),
                    "Backport overridden MobEffect#$mName to $targetName",
                    mName, targetName, Confidence.HIGH, RULE_MOB_EFFECT_INSTANTANEOUS,
                )
            }
        }

        // 7. Reverse GeodeBlockSettings (26.2 HolderSet<Block> -> 26.1.2 TagKey<Block> for args 6 and 7)
        for (ctor in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (ctor.arguments.size != 8) continue
            val tName = ctor.type.nameWithScope
            val isGeode = tName == GEODE_BLOCK_SETTINGS_FQN ||
                (tName == "GeodeBlockSettings" && hasGeodeBlockSettingsImport && "GeodeBlockSettings" !in locallyDeclared)
            if (!isGeode) continue
            var geodeChanged = false
            for (idx in listOf(6, 7)) {
                val arg = ctor.getArgument(idx)
                val unwrapped = unwrapHolderGetterGetOrThrow(arg, ctor, fieldTypes, hasBlockTagsImport, locallyDeclared)
                if (unwrapped != null) {
                    ctor.setArgument(idx, unwrapped)
                    geodeChanged = true
                } else if (isDirectHolderSetExpr(arg)) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_GEODE_BLOCK_SETTINGS_HOLDER_SET,
                        file,
                        ctor.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] GeodeBlockSettings argument ${idx + 1} uses a non-tag HolderSet<Block> ($arg) that cannot be represented as a 26.1.2 TagKey<Block>.",
                    )
                }
            }
            if (geodeChanged) {
                changed = true
                changes += Change(
                    file, ctor.begin.map { it.line }.orElse(1),
                    "Backport GeodeBlockSettings HolderGetter.getOrThrow(TagKey) arguments to TagKey<Block>",
                    "GeodeBlockSettings(..., getOrThrow(TagKey))", "GeodeBlockSettings(..., TagKey)",
                    Confidence.HIGH, RULE_GEODE_BLOCK_SETTINGS_TAG_KEY,
                )
            }
        }

        // 7b. Reverse ParticleRenderType(String name, String shorthand) -> ParticleRenderType(String name)
        for (ctor in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (ctor.arguments.size != 2) continue
            val tName = ctor.type.nameWithScope
            val isPrt = tName == PARTICLE_RENDER_TYPE_FQN ||
                (tName == "ParticleRenderType" && hasParticleRenderTypeImport && "ParticleRenderType" !in locallyDeclared)
            if (!isPrt) continue
            val shorthandArg = ctor.getArgument(1)
            if (shorthandArg is StringLiteralExpr) {
                val before = ctor.toString()
                ctor.arguments.removeAt(1)
                changed = true
                changes += Change(
                    file, ctor.begin.map { it.line }.orElse(1),
                    "Backport 2-arg ParticleRenderType(name, shorthand) to 26.1.2 1-arg ParticleRenderType(name)",
                    before, ctor.toString(),
                    Confidence.HIGH, RULE_PARTICLE_RENDER_TYPE_CTOR,
                )
            } else {
                refusals += RuleRefusal(
                    RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND,
                    file,
                    ctor.begin.map { it.line }.orElse(1),
                    "[EVALUATION_ORDER_UNSAFE] ParticleRenderType 2nd argument '$shorthandArg' is not a side-effect-free string literal; cannot safely drop it for 26.1.2's 1-arg constructor.",
                )
            }
        }

        // 8. Reverse EntitySubPredicate (Codec -> MapCodec and restore @Override codec())
        if (backportEntitySubPredicates(file, cu, hasEntitySubPredicateImport, locallyDeclared, importsToAdd, changes, refusals)) {
            changed = true
        }

        // 8b. Explicit refusal: 26.2 StructureProcessor interface implementations (class, record, sub-interface, or anonymous class)
        fun isStructureProcessorType(t: ClassOrInterfaceType): Boolean {
            val raw = t.nameWithScope
            return raw == STRUCTURE_PROCESSOR_FQN ||
                (raw == "StructureProcessor" && hasStructureProcessorImport && "StructureProcessor" !in locallyDeclared)
        }
        val spReason = "[NON_LOSSLESS_FEATURE] 26.2 StructureProcessor is an interface (MapCodec registry + templateRelativePos processBlock), whereas 26.1.2 StructureProcessor is an abstract class requiring StructureProcessorType#getType() and an originalBlockInfo processBlock signature."
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.implementedTypes.any(::isStructureProcessorType) ||
                (cls.isInterface && cls.extendedTypes.any(::isStructureProcessorType))
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_STRUCTURE_PROCESSOR_INTERFACE,
                    file,
                    cls.begin.map { it.line }.orElse(1),
                    spReason,
                )
            }
        }
        for (rec in cu.findAll(RecordDeclaration::class.java)) {
            if (rec.implementedTypes.any(::isStructureProcessorType)) {
                refusals += RuleRefusal(
                    RULE_REFUSE_STRUCTURE_PROCESSOR_INTERFACE,
                    file,
                    rec.begin.map { it.line }.orElse(1),
                    spReason,
                )
            }
        }
        for (ctor in cu.findAll(ObjectCreationExpr::class.java)) {
            if (ctor.anonymousClassBody.isPresent && isStructureProcessorType(ctor.type)) {
                refusals += RuleRefusal(
                    RULE_REFUSE_STRUCTURE_PROCESSOR_INTERFACE,
                    file,
                    ctor.begin.map { it.line }.orElse(1),
                    spReason,
                )
            }
        }

        // 8c. Explicit refusal for NeoForge 26.2 CustomBlockOutlineRenderer (4-arg SubmitNodeCollector render vs 26.1.2 5-arg BufferSource render)
        fun isCustomBlockOutlineRendererType(t: ClassOrInterfaceType): Boolean {
            val raw = t.nameWithScope
            return raw == CUSTOM_BLOCK_OUTLINE_RENDERER_FQN ||
                (raw == "CustomBlockOutlineRenderer" && hasCustomBlockOutlineRendererImport && "CustomBlockOutlineRenderer" !in locallyDeclared)
        }
        val cborReason = "[NON_LOSSLESS_FEATURE] NeoForge 26.2 CustomBlockOutlineRenderer#render uses 4-arg SubmitNodeCollector, whereas NeoForge 26.1.2 requires 5-arg MultiBufferSource.BufferSource + boolean translucent."
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.implementedTypes.any(::isCustomBlockOutlineRendererType) ||
                (cls.isInterface && cls.extendedTypes.any(::isCustomBlockOutlineRendererType))
            ) {
                refusals += RuleRefusal(
                    RULE_REFUSE_CUSTOM_BLOCK_OUTLINE_RENDERER,
                    file,
                    cls.begin.map { it.line }.orElse(1),
                    cborReason,
                )
            }
        }
        for (rec in cu.findAll(RecordDeclaration::class.java)) {
            if (rec.implementedTypes.any(::isCustomBlockOutlineRendererType)) {
                refusals += RuleRefusal(
                    RULE_REFUSE_CUSTOM_BLOCK_OUTLINE_RENDERER,
                    file,
                    rec.begin.map { it.line }.orElse(1),
                    cborReason,
                )
            }
        }
        for (ctor in cu.findAll(ObjectCreationExpr::class.java)) {
            if (ctor.anonymousClassBody.isPresent && isCustomBlockOutlineRendererType(ctor.type)) {
                refusals += RuleRefusal(
                    RULE_REFUSE_CUSTOM_BLOCK_OUTLINE_RENDERER,
                    file,
                    ctor.begin.map { it.line }.orElse(1),
                    cborReason,
                )
            }
        }

        // 9. Clean up obsolete 26.2-only imports & fail closed on any unmigrated references to removed 26.2 classes
        val cleanupTargets = listOf(
            CleanupTarget(BLOCK_ITEM_TAGS_FQN, "BlockItemTags", hasBlockItemTagsImport, RULE_REFUSE_BLOCK_ITEM_TAG_ID),
            CleanupTarget(ENTITY_TYPES_FQN, "EntityTypes", hasEntityTypesImport, RULE_REFUSE_UNMAPPED_ENTITY_TYPES),
            CleanupTarget(BLOCK_ENTITY_TYPES_FQN, "BlockEntityTypes", hasBlockEntityTypesImport, RULE_REFUSE_UNMAPPED_BLOCK_ENTITY_TYPES),
            CleanupTarget(ENTITY_SPAWN_REQUEST_FQN, "EntitySpawnRequest", hasEntitySpawnRequestImport, RULE_REFUSE_ENTITY_SPAWN_REQUEST),
        )
        for ((fqn, simple, inScope, refusalRule) in cleanupTargets) {
            if (simple in locallyDeclared) continue
            val imp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
            val hasRemainingRef = hasSimpleIdentifierOrTypeRef(cu, simple) || hasQualifiedRef(cu, fqn)
            if (hasRemainingRef) {
                if (imp != null || inScope || hasQualifiedRef(cu, fqn)) {
                    val alreadyRefused = refusals.any { it.file == file && it.ruleId == refusalRule }
                    if (!alreadyRefused) {
                        refusals += RuleRefusal(
                            refusalRule,
                            file,
                            imp?.begin?.map { it.line }?.orElse(1) ?: 1,
                            "[MISSING_TARGET_SDK] Unmigrated reference to 26.2-only class $fqn cannot be compiled on 26.1.2.",
                        )
                    }
                }
            } else if (imp != null) {
                imp.remove()
                changed = true
            }
        }
        if (hudOnlyNested) {
            val hudImp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == HUD_FQN }
            if (hudImp != null && !hasSimpleIdentifierOrTypeRef(cu, "Hud")) {
                hudImp.remove()
                changed = true
            }
        }

        // 10. Add required target imports (deduplicated, skipping same package)
        val existingImports = cu.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
        for (impFqn in importsToAdd) {
            if (impFqn in existingImports) continue
            if (impFqn.substringBeforeLast('.') == packageName) continue
            cu.addImport(impFqn)
            changed = true
        }
        return changed
    }

    private fun isHudOnlyUsedForNestedTypes(cu: CompilationUnit): Boolean {
        for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
            if (t.scope.isEmpty && t.nameAsString == "Hud") {
                val parent = t.parentNode.orElse(null) as? ClassOrInterfaceType
                if (parent == null || parent.scope.orElse(null) !== t || parent.nameAsString !in HUD_NESTED_TYPES) {
                    return false
                }
            }
        }
        for (ne in cu.findAll(NameExpr::class.java)) {
            if (ne.nameAsString == "Hud") {
                val parent = ne.parentNode.orElse(null) as? FieldAccessExpr
                if (parent == null || parent.scope !== ne || parent.nameAsString !in HUD_NESTED_TYPES) {
                    return false
                }
            }
        }
        return true
    }

    private fun hasSimpleIdentifierOrTypeRef(cu: CompilationUnit, simple: String): Boolean {
        if (cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }) return true
        if (cu.findAll(ClassOrInterfaceType::class.java).any { it.scope.isEmpty && it.nameAsString == simple }) return true
        return false
    }

    private fun hasQualifiedRef(cu: CompilationUnit, fqn: String): Boolean {
        if (cu.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == fqn }) return true
        if (cu.findAll(FieldAccessExpr::class.java).any { it.toString() == fqn }) return true
        return false
    }

    private fun extractConstantDyeColor(
        arg: Expression,
        hasDyeColorImport: Boolean,
        locallyDeclared: Set<String>,
    ): String? {
        if (arg !is FieldAccessExpr) return null
        val colorName = arg.nameAsString
        if (colorName !in DYE_COLOR_CONSTANTS) return null
        val owner = arg.scope.toString()
        val isDyeColor = owner == DYE_COLOR_FQN ||
            (owner == "DyeColor" && hasDyeColorImport && "DyeColor" !in locallyDeclared)
        return if (isDyeColor) colorName else null
    }

    private fun resolveCopperFieldName(
        copper: Neo262To2612CopperCollection,
        waxed: Boolean,
        stage: String,
    ): String {
        val prefix = if (waxed) "WAXED_" else ""
        return when (stage) {
            "unaffected" -> "$prefix${copper.baseField}"
            "exposed" -> "${prefix}EXPOSED_${copper.weatheredStem}"
            "weathered" -> "${prefix}WEATHERED_${copper.weatheredStem}"
            "oxidized" -> "${prefix}OXIDIZED_${copper.weatheredStem}"
            else -> error("Unexpected copper oxidation stage: $stage")
        }
    }

    private fun colorCollectionElementExprs(ownerStr: String, suffix: String): List<String> =
        DYE_COLOR_ORDERED.map { color -> "$ownerStr.${color}_$suffix" }

    private fun copperCollectionElementExprs(ownerStr: String, copper: Neo262To2612CopperCollection): List<String> =
        listOf(false, true).flatMap { waxed ->
            COPPER_STAGE_ORDERED.map { stage -> "$ownerStr.${resolveCopperFieldName(copper, waxed, stage)}" }
        }

    private fun buildColorPickSwitchExprText(ownerStr: String, suffix: String, argExpr: Expression): String {
        val arms = DYE_COLOR_ORDERED.joinToString(" ") { color ->
            "case $color -> $ownerStr.${color}_$suffix;"
        }
        return "(switch ($argExpr) { $arms })"
    }

    private fun isGameTestHelperExpr(
        scope: Expression?,
        call: MethodCallExpr,
        fieldTypes: Map<String, String>,
        hasGameTestHelperImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (!hasGameTestHelperImport && scope == null) return false
        val recvType = when (scope) {
            null, is ThisExpr -> {
                val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                cls?.extendedTypes?.firstOrNull()?.nameWithScope
            }
            is NameExpr -> resolveScopedVarType(scope.nameAsString, call, fieldTypes)
            is FieldAccessExpr -> if (scope.scope is ThisExpr) fieldTypes[scope.nameAsString] else null
            is CastExpr -> scope.type.asString()
            is EnclosedExpr -> return isGameTestHelperExpr(scope.inner, call, fieldTypes, hasGameTestHelperImport, locallyDeclared)
            else -> null
        } ?: return false
        return matchesType(recvType, "GameTestHelper", GAME_TEST_HELPER_FQN, hasGameTestHelperImport, locallyDeclared)
    }

    private fun isVillagerExpr(
        scope: Expression?,
        call: MethodCallExpr,
        fieldTypes: Map<String, String>,
        hasVillagerImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        val recvType = when (scope) {
            null, is ThisExpr, is SuperExpr -> {
                val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                cls?.extendedTypes?.firstOrNull()?.nameWithScope
            }
            is NameExpr -> resolveScopedVarType(scope.nameAsString, call, fieldTypes)
            is FieldAccessExpr -> if (scope.scope is ThisExpr) fieldTypes[scope.nameAsString] else null
            is CastExpr -> scope.type.asString()
            is EnclosedExpr -> return isVillagerExpr(scope.inner, call, fieldTypes, hasVillagerImport, locallyDeclared)
            else -> null
        } ?: return false
        return matchesType(recvType, "Villager", VILLAGER_FQN, hasVillagerImport, locallyDeclared)
    }

    private fun isSubmitNodeCollectorExpr(
        scope: Expression?,
        call: MethodCallExpr,
        fieldTypes: Map<String, String>,
        hasSubmitNodeCollectorImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean {
        if (scope == null) return false
        if (scope is EnclosedExpr) {
            return isSubmitNodeCollectorExpr(scope.inner, call, fieldTypes, hasSubmitNodeCollectorImport, locallyDeclared)
        }
        if (scope is MethodCallExpr && scope.nameAsString == "order" && scope.arguments.size == 1) {
            return isSubmitNodeCollectorExpr(scope.scope.orElse(null), call, fieldTypes, hasSubmitNodeCollectorImport, locallyDeclared)
        }
        val recvType = when (scope) {
            is NameExpr -> resolveScopedVarType(scope.nameAsString, call, fieldTypes)
            is FieldAccessExpr -> if (scope.scope is ThisExpr) fieldTypes[scope.nameAsString] else null
            is CastExpr -> scope.type.asString()
            else -> null
        } ?: return false
        return SUBMIT_NODE_COLLECTOR_TYPES.any { (simple, fqn) ->
            matchesType(recvType, simple, fqn, hasSubmitNodeCollectorImport, locallyDeclared)
        }
    }

    private fun unwrapBuiltInRegistryHolderKey(expr: Expression): Expression? {
        if (expr !is MethodCallExpr) return null
        // 1. <x>.builtInRegistryHolder().key() or <x>.builtInRegistryHolder().getKey() (NeoForge IHolderExtension#getKey)
        if ((expr.nameAsString == "key" || expr.nameAsString == "getKey") && expr.arguments.isEmpty()) {
            val holderCall = expr.scope.orElse(null) as? MethodCallExpr ?: return null
            if (holderCall.nameAsString != "builtInRegistryHolder" || holderCall.arguments.isNotEmpty()) return null
            val target = holderCall.scope.orElse(null) ?: return null
            return if (target is EnclosedExpr) target.inner.clone() else target.clone()
        }
        // 2. ResourceKey.create(Registries.<R>, BuiltInRegistries.<R>.getKey(<x>))
        if (expr.nameAsString == "create" && expr.arguments.size == 2) {
            val sc = expr.scope.orElse(null)?.toString()
            if (sc == "ResourceKey" || sc == RESOURCE_KEY_FQN) {
                val getKeyCall = expr.getArgument(1) as? MethodCallExpr ?: return null
                if (getKeyCall.nameAsString == "getKey" && getKeyCall.arguments.size == 1) {
                    val regScope = getKeyCall.scope.orElse(null)?.toString() ?: ""
                    if (regScope.startsWith("BuiltInRegistries.") || regScope.startsWith("net.minecraft.core.registries.BuiltInRegistries.")) {
                        val target = getKeyCall.getArgument(0)
                        return if (target is EnclosedExpr) target.inner.clone() else target.clone()
                    }
                }
            }
        }
        // 3. BuiltInRegistries.<R>.getResourceKey(<x>).orElseThrow(...)
        if (expr.nameAsString == "orElseThrow" && expr.arguments.size <= 1) {
            val inner = expr.scope.orElse(null) as? MethodCallExpr ?: return null
            if (inner.nameAsString == "getResourceKey" && inner.arguments.size == 1) {
                val regScope = inner.scope.orElse(null)?.toString() ?: ""
                if (regScope.startsWith("BuiltInRegistries.") || regScope.startsWith("net.minecraft.core.registries.BuiltInRegistries.")) {
                    val target = inner.getArgument(0)
                    return if (target is EnclosedExpr) target.inner.clone() else target.clone()
                }
            }
        }
        return null
    }

    private fun collectRegistryKeyHelperMethods(cu: CompilationUnit): Set<String> {
        val helpers = mutableSetOf<String>()
        for (method in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
            if (method.parameters.size != 1) continue
            val retType = method.type.asString()
            if (!retType.startsWith("ResourceKey<") && !retType.startsWith("$RESOURCE_KEY_FQN<")) continue
            val body = method.body.orElse(null) ?: continue
            if (body.statements.size != 1) continue
            val retStmt = body.statements[0] as? com.github.javaparser.ast.stmt.ReturnStmt ?: continue
            val retExpr = retStmt.expression.orElse(null) ?: continue
            val unwrapped = unwrapBuiltInRegistryHolderKey(retExpr) ?: continue
            val paramName = method.parameters[0].nameAsString
            if (unwrapped is NameExpr && unwrapped.nameAsString == paramName) {
                helpers += method.nameAsString
            }
        }
        return helpers
    }

    private fun unwrapIntrinsicTagKeyArg(
        expr: Expression,
        contextNode: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        keyHelperMethods: Set<String>,
    ): Expression? {
        unwrapBuiltInRegistryHolderKey(expr)?.let { return it }
        if (expr !is MethodCallExpr) return null
        // Same-class proven ResourceKey<T> helper call: key(x) / this.key(x) -> x
        if (expr.arguments.size == 1 && expr.nameAsString in keyHelperMethods) {
            val sc = expr.scope.orElse(null)
            if (sc == null || sc is ThisExpr) {
                val target = expr.getArgument(0)
                return if (target is EnclosedExpr) target.inner.clone() else target.clone()
            }
        }
        // DeferredBlock/DeferredItem/DeferredHolder#getKey() -> get() inside IntrinsicHolderTagsProvider
        if (expr.nameAsString == "getKey" && expr.arguments.isEmpty()) {
            val sc = expr.scope.orElse(null) ?: return null
            val scStr = sc.toString()
            if (scStr.startsWith("BuiltInRegistries.") || scStr.startsWith("net.minecraft.core.registries.BuiltInRegistries.")) {
                return null
            }
            if (sc is NameExpr) {
                val vt = resolveScopedVarType(sc.nameAsString, contextNode, fieldTypes)
                if (vt != null && (vt.startsWith("Map.Entry") || vt.startsWith("Entry<") || vt == "Entry")) {
                    return null
                }
            }
            val cloned = expr.clone()
            cloned.setName("get")
            return cloned
        }
        return null
    }

    private fun unwrapHolderGetterGetOrThrow(
        expr: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasBlockTagsImport: Boolean,
        locallyDeclared: Set<String>,
    ): Expression? {
        if (expr !is MethodCallExpr || expr.nameAsString != "getOrThrow" || expr.arguments.size != 1) return null
        val inner = expr.getArgument(0)
        if (inner is FieldAccessExpr) {
            val sc = inner.scope.toString()
            if ((sc == "BlockTags" && hasBlockTagsImport && "BlockTags" !in locallyDeclared) || sc == BLOCK_TAGS_FQN) {
                return inner.clone()
            }
        }
        if (inner is NameExpr) {
            val t = resolveScopedVarType(inner.nameAsString, site, fieldTypes)
            if (t != null && (t.startsWith("TagKey<") || t.startsWith("net.minecraft.tags.TagKey<"))) {
                return inner.clone()
            }
        }
        return null
    }

    private fun isDirectHolderSetExpr(expr: Expression): Boolean {
        val s = expr.toString()
        return s.startsWith("HolderSet.") || s.startsWith("net.minecraft.core.HolderSet.")
    }

    private fun backportEntitySubPredicates(
        file: Path,
        cu: CompilationUnit,
        hasEntitySubPredicateImport: Boolean,
        locallyDeclared: Set<String>,
        importsToAdd: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        var modified = false
        fun implementsEntitySubPredicate(types: List<ClassOrInterfaceType>): Boolean = types.any { t ->
            val raw = t.nameWithScope
            raw in ENTITY_SUB_PREDICATE_FQNS ||
                (raw == "EntitySubPredicate" && hasEntitySubPredicateImport && "EntitySubPredicate" !in locallyDeclared)
        }

        // 1. Restore @Override on codec() in EntitySubPredicate implementations (or refuse if codec() is missing)
        val implDecls: List<Pair<com.github.javaparser.ast.Node, List<com.github.javaparser.ast.body.MethodDeclaration>>> = buildList {
            for (rec in cu.findAll(RecordDeclaration::class.java)) {
                if (implementsEntitySubPredicate(rec.implementedTypes)) add(rec to rec.methods)
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!cls.isInterface && !cls.isAbstract && implementsEntitySubPredicate(cls.implementedTypes)) {
                    add(cls to cls.methods)
                }
            }
        }
        for ((decl, methods) in implDecls) {
            val codecMethod = methods.firstOrNull { it.nameAsString == "codec" && it.parameters.isEmpty() }
            if (codecMethod == null) {
                refusals += RuleRefusal(
                    RULE_REFUSE_ENTITY_SUB_PREDICATE_MISSING_CODEC,
                    file,
                    decl.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] 26.1.2 EntitySubPredicate requires implementing MapCodec<? extends EntitySubPredicate> codec(), which is absent in this 26.2 implementation.",
                )
                continue
            }
            val hasOverride = codecMethod.annotations.any { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
            if (!hasOverride) {
                codecMethod.addAnnotation(MarkerAnnotationExpr("Override"))
                modified = true
                changes += Change(
                    file, codecMethod.begin.map { it.line }.orElse(1),
                    "Restore @Override on EntitySubPredicate#codec() for Minecraft 26.1.2",
                    "public ... codec()", "@Override public ... codec()",
                    Confidence.HIGH, RULE_ENTITY_SUB_PREDICATE_MAP_CODEC,
                )
            }
        }

        // 2. Backport DeferredRegister<Codec<? extends EntitySubPredicate>> & DeferredHolder<Codec<...>>
        val espRegisterFields = cu.findAll(FieldDeclaration::class.java).filter { field ->
            val fTypeStr = field.commonType.asString()
            fTypeStr.contains("DeferredRegister") &&
                fTypeStr.contains("Codec") && !fTypeStr.contains("MapCodec") &&
                fTypeStr.contains("EntitySubPredicate") &&
                field.variables.any { v ->
                    (v.initializer.orElse(null)?.toString() ?: "").contains("ENTITY_SUB_PREDICATE_TYPE")
                }
        }
        val espRegisterNames = espRegisterFields.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()

        if (espRegisterNames.isNotEmpty()) {
            val holderFields = cu.findAll(FieldDeclaration::class.java).filter { field ->
                val fTypeStr = field.commonType.asString()
                fTypeStr.contains("DeferredHolder") && fTypeStr.contains("Codec") && !fTypeStr.contains("MapCodec") &&
                    field.variables.any { v ->
                        val call = v.initializer.orElse(null) as? MethodCallExpr ?: return@any false
                        val sc = call.scope.orElse(null)?.toString() ?: return@any false
                        call.nameAsString == "register" && sc in espRegisterNames && call.arguments.size == 2
                    }
            }
            // Verify every registered supplier lambda returns a MapCodec via `.codec()` so reversal is provably lossless.
            var allLossless = true
            for (field in holderFields) {
                for (v in field.variables) {
                    val call = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                    val sc = call.scope.orElse(null)?.toString() ?: continue
                    if (call.nameAsString != "register" || sc !in espRegisterNames || call.arguments.size != 2) continue
                    val supplier = call.getArgument(1)
                    val body = (supplier as? LambdaExpr)?.expressionBody?.orElse(null)
                    val isUnwrappable = body is MethodCallExpr && body.nameAsString == "codec" &&
                        body.arguments.isEmpty() && body.scope.isPresent
                    if (!isUnwrappable) {
                        allLossless = false
                        refusals += RuleRefusal(
                            RULE_REFUSE_ENTITY_SUB_PREDICATE_MISSING_CODEC,
                            file,
                            field.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Registries.ENTITY_SUB_PREDICATE_TYPE requires MapCodec in 26.1.2, but '${v.nameAsString}' supplies an arbitrary Codec ($supplier) not derived from MapCodec#codec().",
                        )
                    }
                }
            }
            if (allLossless) {
                for (field in espRegisterFields) {
                    val before = field.commonType.asString()
                    field.commonType.findAll(ClassOrInterfaceType::class.java)
                        .filter { it.nameAsString == "Codec" }
                        .forEach { it.setName("MapCodec") }
                    importsToAdd += MAP_CODEC_FQN
                    modified = true
                    changes += Change(
                        file, field.begin.map { it.line }.orElse(1),
                        "Backport DeferredRegister<Codec<? extends EntitySubPredicate>> to MapCodec for 26.1.2",
                        before, field.commonType.asString(),
                        Confidence.HIGH, RULE_ENTITY_SUB_PREDICATE_MAP_CODEC,
                    )
                }
                for (field in holderFields) {
                    val before = field.commonType.asString()
                    field.commonType.findAll(ClassOrInterfaceType::class.java)
                        .filter { it.nameAsString == "Codec" }
                        .forEach { it.setName("MapCodec") }
                    importsToAdd += MAP_CODEC_FQN
                    for (v in field.variables) {
                        val call = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                        val sc = call.scope.orElse(null)?.toString() ?: continue
                        if (call.nameAsString != "register" || sc !in espRegisterNames || call.arguments.size != 2) continue
                        val lambda = call.getArgument(1) as LambdaExpr
                        val body = lambda.expressionBody.get() as MethodCallExpr
                        body.replace(body.scope.get().clone())
                    }
                    modified = true
                    changes += Change(
                        file, field.begin.map { it.line }.orElse(1),
                        "Backport DeferredHolder<Codec<...>> EntitySubPredicate registration to MapCodec",
                        before, field.commonType.asString(),
                        Confidence.HIGH, RULE_ENTITY_SUB_PREDICATE_MAP_CODEC,
                    )
                }
            }
        }
        return modified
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
        val callable = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .firstOrNull { it is com.github.javaparser.ast.body.CallableDeclaration<*> } as? com.github.javaparser.ast.body.CallableDeclaration<*>
        if (callable != null) {
            val local = callable.findAll(VariableDeclarator::class.java)
                .firstOrNull { it.nameAsString == varName }
            if (local != null) {
                val rawType = local.type.asString()
                if (rawType != "var") return rawType
                return inferVarInitializerType(local.initializer.orElse(null))
            }
            val param = callable.parameters.firstOrNull { it.nameAsString == varName }
            if (param != null) return param.type.asString()
        }
        return fieldTypes[varName]
    }

    private fun isRemotePlayerNameTagZero(
        field: FieldAccessExpr,
        cu: CompilationUnit,
        localTypes: Set<String>,
    ): Boolean {
        fun bound(simple: String, fqn: String): Boolean =
            !shadowsQualifier(cu, simple, localTypes) && cu.imports.singleOrNull {
                !it.isAsterisk && it.nameAsString.substringAfterLast('.') == simple
            }?.nameAsString == fqn

        if (field.scope.toString() != "Attributes" || !bound("Attributes", ATTRIBUTES_FQN) ||
            !bound("RemotePlayer", "net.minecraft.client.player.RemotePlayer") ||
            !bound("AttributeInstance", "net.minecraft.world.entity.ai.attributes.AttributeInstance") ||
            shadowsQualifier(cu, "net", localTypes) || cu.imports.any { it.isStatic && it.isAsterisk }
        ) return false

        val lookup = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (lookup.nameAsString != "getInstance" || lookup.arguments.singleOrNull() !== field) return false
        val receiver = lookup.scope.orElse(null) as? MethodCallExpr ?: return false
        if (receiver.scope.isPresent || receiver.nameAsString != "getAttributes" || receiver.arguments.isNotEmpty()) return false
        val local = lookup.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        if (local.type.asString() != "AttributeInstance" || declaration.variables.size != 1) return false
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val ctor = statement.findAncestor(ConstructorDeclaration::class.java).orElse(null) ?: return false
        val owner = ctor.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (owner.parentNode.orElse(null) !== cu || owner.extendedTypes.singleOrNull()?.asString() != "RemotePlayer" ||
            owner.getMethodsByName("getAttributes").isNotEmpty()
        ) return false

        val statements = ctor.body.statements
        val index = statements.indexOfFirst { it === statement }
        if (index < 0) return false
        val guard = statements.getOrNull(index + 1) as? IfStmt ?: return false
        val test = guard.condition as? BinaryExpr ?: return false
        fun isLocal(expr: Expression?) = expr is NameExpr && expr.nameAsString == local.nameAsString
        if (guard.elseStmt.isPresent || test.operator != BinaryExpr.Operator.NOT_EQUALS ||
            !isLocal(test.left) || test.right !is NullLiteralExpr || !guard.thenStmt.isBlockStmt
        ) return false
        val write = guard.thenStmt.asBlockStmt().statements.singleOrNull() as? ExpressionStmt ?: return false
        val setter = write.expression as? MethodCallExpr ?: return false
        // Only the guard and the setter may reference this local. A read, escape,
        // modifier or computed value could expose the different holder or clamp.
        return isLocal(setter.scope.orElse(null)) && setter.nameAsString == "setBaseValue" &&
            setter.arguments.singleOrNull()?.toString() in setOf("0", "0D", "0d", "0.0", "0.0D", "0.0d") &&
            ctor.body.findAll(NameExpr::class.java).count(::isLocal) == 2
    }

    private fun shadowsQualifier(cu: CompilationUnit, name: String, localTypes: Set<String>): Boolean =
        name in localTypes ||
            cu.imports.any { !it.isAsterisk && (it.isStatic || name == "net") && it.nameAsString.substringAfterLast('.') == name } ||
            cu.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            cu.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            cu.findAll(TypePatternExpr::class.java).any { it.nameAsString == name } ||
            cu.findAll(TypeParameter::class.java).any { it.nameAsString == name }

    private fun inferVarInitializerType(init: Expression?): String? = when (init) {
        is ObjectCreationExpr -> init.type.nameWithScope
        is MethodCallExpr -> {
            val sc = init.scope.orElse(null)?.toString()
            if (init.nameAsString == "getInstance" && init.arguments.isEmpty() &&
                (sc == "Minecraft" || sc == MINECRAFT_FQN)
            ) {
                sc
            } else {
                null
            }
        }
        else -> null
    }

    private fun matchesType(typeName: String?, simple: String, fqn: String, hasImport: Boolean, locallyDeclared: Set<String>): Boolean =
        typeName != null && (typeName == fqn || (typeName == simple && hasImport && simple !in locallyDeclared))

    private fun isChunkAccessExpr(
        expr: Expression,
        contextNode: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasChunkAccessImport: Boolean,
        hasLevelImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean = when (expr) {
        is EnclosedExpr -> isChunkAccessExpr(expr.inner, contextNode, fieldTypes, hasChunkAccessImport, hasLevelImport, locallyDeclared)
        is NameExpr -> {
            val t = resolveScopedVarType(expr.nameAsString, contextNode, fieldTypes)
            CHUNK_ACCESS_SIMPLE_TO_PKG.any { (simple, pkg) ->
                matchesType(t, simple, "$pkg.$simple", hasChunkAccessImport, locallyDeclared)
            }
        }
        is FieldAccessExpr -> expr.scope is ThisExpr && CHUNK_ACCESS_SIMPLE_TO_PKG.any { (simple, pkg) ->
            matchesType(fieldTypes[expr.nameAsString], simple, "$pkg.$simple", hasChunkAccessImport, locallyDeclared)
        }
        is MethodCallExpr -> {
            if (expr.nameAsString != "getChunk") false
            else {
                val recv = expr.scope.orElse(null)
                val recvType = when (recv) {
                    is NameExpr -> resolveScopedVarType(recv.nameAsString, contextNode, fieldTypes)
                    is FieldAccessExpr -> if (recv.scope is ThisExpr) fieldTypes[recv.nameAsString] else null
                    else -> null
                }
                LEVEL_SIMPLE_TO_PKG.any { (simple, pkg) ->
                    matchesType(recvType, simple, "$pkg.$simple", hasLevelImport, locallyDeclared)
                }
            }
        }
        else -> false
    }

    private fun isMutableComponentExpr(
        expr: Expression,
        contextNode: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasComponentImport: Boolean,
        hasMutableComponentImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean = when (expr) {
        is EnclosedExpr -> isMutableComponentExpr(expr.inner, contextNode, fieldTypes, hasComponentImport, hasMutableComponentImport, locallyDeclared)
        is NameExpr -> matchesType(
            resolveScopedVarType(expr.nameAsString, contextNode, fieldTypes),
            "MutableComponent", MUTABLE_COMPONENT_FQN, hasMutableComponentImport, locallyDeclared,
        )
        is FieldAccessExpr -> expr.scope is ThisExpr && matchesType(
            fieldTypes[expr.nameAsString],
            "MutableComponent", MUTABLE_COMPONENT_FQN, hasMutableComponentImport, locallyDeclared,
        )
        is MethodCallExpr -> {
            val sc = expr.scope.orElse(null)
            val scStr = sc?.toString()
            val mName = expr.nameAsString
            when {
                sc != null && mName in COMPONENT_MUTABLE_FACTORIES &&
                    (scStr == COMPONENT_FQN ||
                        (scStr == "Component" && hasComponentImport && "Component" !in locallyDeclared &&
                            resolveScopedVarType("Component", contextNode, fieldTypes) == null)) -> true
                sc != null && mName in MUTABLE_COMPONENT_CHAIN_METHODS ->
                    isMutableComponentExpr(sc, contextNode, fieldTypes, hasComponentImport, hasMutableComponentImport, locallyDeclared)
                else -> false
            }
        }
        else -> false
    }

    private fun isTextColorExpr(
        expr: Expression,
        contextNode: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasTextColorImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean = when (expr) {
        is EnclosedExpr -> isTextColorExpr(expr.inner, contextNode, fieldTypes, hasTextColorImport, locallyDeclared)
        is NameExpr -> matchesType(
            resolveScopedVarType(expr.nameAsString, contextNode, fieldTypes),
            "TextColor", TEXT_COLOR_FQN, hasTextColorImport, locallyDeclared,
        )
        is FieldAccessExpr -> {
            val sc = expr.scope
            val scStr = sc.toString()
            when {
                sc is ThisExpr -> matchesType(
                    fieldTypes[expr.nameAsString],
                    "TextColor", TEXT_COLOR_FQN, hasTextColorImport, locallyDeclared,
                )
                expr.nameAsString in LEGACY_TEXT_COLOR_FIELDS &&
                    (scStr == TEXT_COLOR_FQN ||
                        (scStr == "TextColor" && hasTextColorImport && "TextColor" !in locallyDeclared &&
                            resolveScopedVarType("TextColor", contextNode, fieldTypes) == null)) -> true
                else -> false
            }
        }
        is MethodCallExpr -> {
            val scStr = expr.scope.orElse(null)?.toString()
            (expr.nameAsString == "fromLegacyFormat" || expr.nameAsString == "fromRgb") &&
                (scStr == TEXT_COLOR_FQN ||
                    (scStr == "TextColor" && hasTextColorImport && "TextColor" !in locallyDeclared &&
                        resolveScopedVarType("TextColor", contextNode, fieldTypes) == null))
        }
        else -> false
    }

    private fun isParticleRenderTypeExpr(
        expr: Expression,
        contextNode: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
        hasParticleRenderTypeImport: Boolean,
        locallyDeclared: Set<String>,
    ): Boolean = when (expr) {
        is EnclosedExpr -> isParticleRenderTypeExpr(expr.inner, contextNode, fieldTypes, hasParticleRenderTypeImport, locallyDeclared)
        is NameExpr -> matchesType(
            resolveScopedVarType(expr.nameAsString, contextNode, fieldTypes),
            "ParticleRenderType", PARTICLE_RENDER_TYPE_FQN, hasParticleRenderTypeImport, locallyDeclared,
        )
        is ObjectCreationExpr -> matchesType(
            expr.type.nameWithScope,
            "ParticleRenderType", PARTICLE_RENDER_TYPE_FQN, hasParticleRenderTypeImport, locallyDeclared,
        )
        is CastExpr -> matchesType(
            expr.type.asString(),
            "ParticleRenderType", PARTICLE_RENDER_TYPE_FQN, hasParticleRenderTypeImport, locallyDeclared,
        )
        is FieldAccessExpr -> {
            val sc = expr.scope
            val scStr = sc.toString()
            when {
                sc is ThisExpr -> matchesType(
                    fieldTypes[expr.nameAsString],
                    "ParticleRenderType", PARTICLE_RENDER_TYPE_FQN, hasParticleRenderTypeImport, locallyDeclared,
                )
                scStr == PARTICLE_RENDER_TYPE_FQN ||
                    (scStr == "ParticleRenderType" && hasParticleRenderTypeImport && "ParticleRenderType" !in locallyDeclared &&
                        resolveScopedVarType("ParticleRenderType", contextNode, fieldTypes) == null) -> true
                sc is NameExpr && sc.nameAsString in locallyDeclared -> matchesType(
                    fieldTypes[expr.nameAsString],
                    "ParticleRenderType", PARTICLE_RENDER_TYPE_FQN, hasParticleRenderTypeImport, locallyDeclared,
                )
                else -> false
            }
        }
        else -> false
    }

    private fun isVulkanBackendFqn(fqn: String): Boolean =
        fqn == "com.mojang.blaze3d.vulkan" ||
            fqn.startsWith("com.mojang.blaze3d.vulkan.") ||
            fqn == "org.lwjgl.vulkan" ||
            fqn.startsWith("org.lwjgl.vulkan.")

    private fun isTagAppenderChain(
        expr: Expression,
        site: com.github.javaparser.ast.Node? = null,
        fieldTypes: Map<String, String> = emptyMap(),
    ): Boolean {
        var cur: Expression? = expr
        while (cur is MethodCallExpr) {
            if (cur.nameAsString == "tag") return true
            if (cur.nameAsString !in TAG_APPENDER_CHAIN_METHODS) return false
            cur = cur.scope.orElse(null)
        }
        if (cur is NameExpr && site != null) {
            return isTagAppenderVar(cur.nameAsString, site, fieldTypes)
        }
        return false
    }

    private fun isTagAppenderVar(
        varName: String,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
    ): Boolean {
        fun matchesAppenderType(typeStr: String): Boolean =
            typeStr == "TagAppender" || typeStr.startsWith("TagAppender<") ||
                typeStr == "IntrinsicTagAppender" || typeStr.startsWith("IntrinsicTagAppender<") ||
                typeStr.startsWith("net.minecraft.data.tags.TagAppender")
        var cur: com.github.javaparser.ast.Node? = site
        while (cur != null) {
            when (cur) {
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    for (stmt in cur.statements) {
                        if (stmt is com.github.javaparser.ast.stmt.ExpressionStmt &&
                            stmt.expression is com.github.javaparser.ast.expr.VariableDeclarationExpr
                        ) {
                            val vde = stmt.expression as com.github.javaparser.ast.expr.VariableDeclarationExpr
                            for (v in vde.variables) {
                                if (v.nameAsString != varName) continue
                                val ts = v.type.asString()
                                if (matchesAppenderType(ts)) return true
                                if (ts == "var") {
                                    val init = v.initializer.orElse(null)
                                    if (init != null && isTagAppenderChain(init)) return true
                                }
                                return false
                            }
                        }
                    }
                }
                is com.github.javaparser.ast.body.MethodDeclaration -> {
                    for (p in cur.parameters) {
                        if (p.nameAsString == varName) return matchesAppenderType(p.type.asString())
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        val ft = fieldTypes[varName] ?: return false
        return matchesAppenderType(ft)
    }

    private fun isInsideProviderFamily(
        node: com.github.javaparser.ast.Node,
        imports: Map<String, ImportDeclaration>,
        scopePackages: Set<String>,
        locallyDeclared: Set<String>,
        providerFqns: Set<String>,
    ): Boolean {
        val enclosing = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return enclosing.extendedTypes.any { ext ->
            val raw = ext.nameWithScope
            if (raw in providerFqns) return@any true
            val simple = raw.substringAfterLast('.')
            if (simple in locallyDeclared) return@any false
            val importedFqn = imports[simple]?.nameAsString
            (importedFqn != null && importedFqn in providerFqns) ||
                (importedFqn == null && scopePackages.any { pkg -> "$pkg.$simple" in providerFqns })
        }
    }

    private fun isInsideIntrinsicTagsProvider(
        node: com.github.javaparser.ast.Node,
        imports: Map<String, ImportDeclaration>,
        scopePackages: Set<String>,
        locallyDeclared: Set<String>,
    ): Boolean = isInsideProviderFamily(node, imports, scopePackages, locallyDeclared, INTRINSIC_TAGS_PROVIDER_FQNS)

    private fun isInsideKeyTagsProvider(
        node: com.github.javaparser.ast.Node,
        imports: Map<String, ImportDeclaration>,
        scopePackages: Set<String>,
        locallyDeclared: Set<String>,
    ): Boolean = isInsideProviderFamily(node, imports, scopePackages, locallyDeclared, KEY_TAGS_PROVIDER_FQNS)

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
        scope: Expression,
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

    private fun isInsideScreenSubclass(
        site: com.github.javaparser.ast.Node,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        locallyDeclared: Set<String>,
    ): Boolean {
        val hasMcGuiImport = imports.values.any { it.nameAsString.startsWith("net.minecraft.client.gui.") } ||
            packageName.startsWith("net.minecraft.client.gui")
        var cur: com.github.javaparser.ast.Node? = site
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                for (ext in cur.extendedTypes) {
                    val raw = ext.nameWithScope
                    if (raw.startsWith("net.minecraft.client.gui.screens.")) return true
                    val simple = raw.substringAfterLast('.')
                    if (simple in locallyDeclared) continue
                    val importedFqn = imports[simple]?.nameAsString
                    if (importedFqn != null && importedFqn.startsWith("net.minecraft.client.gui.screens.")) return true
                    if (hasMcGuiImport && (simple.endsWith("Screen") || simple == "ScreenBase")) return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isGameRendererReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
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
            scope is FieldAccessExpr && scope.scope is ThisExpr -> fieldTypes[scope.nameAsString]
            else -> null
        } ?: return false
        return matchesType(varType, "GameRenderer", GAME_RENDERER_FQN, hasGameRendererImport, locallyDeclared)
    }

    private fun isMinecraftReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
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
            val resolved = fieldTypes[scope.nameAsString]
            if (resolved != null) {
                return matchesType(resolved, "Minecraft", MINECRAFT_FQN, hasMinecraftImport, locallyDeclared)
            }
            return scope.nameAsString == "minecraft" && isInsideScreenSubclass(site, imports, packageName, locallyDeclared)
        }
        if (scope is MethodCallExpr && scope.nameAsString == "getInstance") {
            val callScope = scope.scope.orElse(null)?.toString() ?: return false
            return callScope == MINECRAFT_FQN || (callScope == "Minecraft" && hasMinecraftImport && "Minecraft" !in locallyDeclared)
        }
        return false
    }

    private fun isGuiReceiver(
        scope: Expression,
        site: com.github.javaparser.ast.Node,
        fieldTypes: Map<String, String>,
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
            return matchesType(fieldTypes[scope.nameAsString], "Gui", GUI_FQN, hasGuiImport, locallyDeclared)
        }
        if (scope is FieldAccessExpr && scope.nameAsString == "gui") {
            return isMinecraftReceiver(scope.scope, site, fieldTypes, hasMinecraftImport, imports, packageName, locallyDeclared)
        }
        return false
    }

    private fun verifyMixins(
        file: Path,
        cu: CompilationUnit,
        imports: Map<String, ImportDeclaration>,
        packageName: String,
        scopePackages: Set<String>,
        hasMixinImport: Boolean,
        hasShadowImport: Boolean,
        sourceImports: Map<String, String>,
        hasAccessorImport: Boolean,
        locallyDeclared: Set<String>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val mixinIndex = cachedMixinIndex ?: return
        val hasInvokerImport = sourceImports["Invoker"]?.let { it == INVOKER_FQN }
            ?: (INVOKER_FQN.substringBeforeLast('.') in scopePackages)
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull { ann ->
                val n = ann.nameAsString
                n == MIXIN_FQN || (n == "Mixin" && hasMixinImport)
            } ?: continue
            val rawTargets = extractMixinTargets(mixinAnn, imports, packageName, scopePackages, locallyDeclared, mixinIndex)
            for (raw in rawTargets) {
                refusedByFqn[raw]?.let { sym ->
                    refusals += RuleRefusal(
                        RULE_REFUSE_MIXIN_MISSING_TARGET,
                        file,
                        mixinAnn.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] @Mixin target '$raw' does not exist in Minecraft 26.1.2 (${sym.reason}).",
                    )
                }
                if (raw == HUD_FQN || raw == LEVEL_EXTRACTOR_FQN) {
                    refusals += RuleRefusal(
                        RULE_REFUSE_MIXIN_MISSING_TARGET,
                        file,
                        mixinAnn.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] @Mixin target '$raw' does not exist in Minecraft 26.1.2.",
                    )
                }
            }
            val targetFqns = rawTargets
                .map { fqn -> typeRenamesByFqn[fqn]?.to?.replace('$', '.') ?: fqn }
                .distinct()
            val targetEntries = targetFqns.mapNotNull { t -> mixinIndex.targets[t]?.let { t to it } }
            if (targetEntries.isEmpty()) continue

            for (method in cls.methods) {
                val hasShadow = method.annotations.any {
                    it.nameAsString == SHADOW_FQN || (it.nameAsString == "Shadow" && hasShadowImport)
                }
                if (hasShadow) {
                    val mName = method.nameAsString
                    for ((targetFqn, entry) in targetEntries) {
                        val movedTo = entry.removedMethods[mName] ?: continue
                        val detail = if (movedTo.isNotEmpty()) {
                            "declared on superclass $movedTo in 26.1.2 (Mixin @Shadow only binds direct target members)"
                        } else {
                            "does not exist in 26.1.2"
                        }
                        refusals += RuleRefusal(
                            RULE_REFUSE_MIXIN_MISSING_TARGET,
                            file,
                            method.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] @Mixin($targetFqn) @Shadow method '$mName' is not declared directly on $targetFqn in 26.1.2 ($detail).",
                        )
                    }
                }
                val accessorAnn = method.annotations.firstOrNull {
                    it.nameAsString == ACCESSOR_FQN ||
                        (it.nameAsString == "Accessor" && hasAccessorImport && !hasLexicalType(method, "Accessor"))
                }
                if (accessorAnn != null) {
                    val explicitField = extractSingleStringAnnotationValue(accessorAnn)
                    val fieldCandidates = if (explicitField != null) {
                        listOf(explicitField)
                    } else {
                        inferAccessorTargetNames(method.nameAsString)
                    }
                    for (fName in fieldCandidates) {
                        for ((targetFqn, entry) in targetEntries) {
                            val movedTo = entry.removedFields[fName] ?: continue
                            val detail = if (movedTo.isNotEmpty()) {
                                "declared on superclass $movedTo in 26.1.2"
                            } else {
                                "does not exist in 26.1.2"
                            }
                            refusals += RuleRefusal(
                                RULE_REFUSE_MIXIN_MISSING_TARGET,
                                file,
                                accessorAnn.begin.map { it.line }.orElse(1),
                                "[MISSING_TARGET_SDK] @Mixin($targetFqn) @Accessor target field '$fName' is not declared directly on $targetFqn in 26.1.2 ($detail).",
                            )
                        }
                    }
                }
                for (ann in method.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    val isInvoker = ann.nameAsString == INVOKER_FQN ||
                        (ann.nameAsString == "Invoker" && hasInvokerImport && !hasLexicalType(method, "Invoker"))
                    if (!isInvoker && annSimple !in MIXIN_METHOD_INJECTORS) continue
                    val targetedSpecs = if (isInvoker) {
                        val value = when (ann) {
                            is SingleMemberAnnotationExpr -> ann.memberValue
                            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value
                            else -> null
                        }
                        // Only an omitted or empty value selects the call/invoke naming convention.
                        if (value != null && value !is StringLiteralExpr) {
                            refusals += RuleRefusal(
                                RULE_REFUSE_MIXIN_MISSING_TARGET,
                                file,
                                ann.begin.map { it.line }.orElse(1),
                                "[MISSING_TARGET_SDK] Cannot verify non-literal @Invoker target on $targetFqns against 26.1.2.",
                            )
                            continue
                        }
                        val spec = (value as? StringLiteralExpr)?.asString()?.trim()?.takeIf { it.isNotEmpty() }
                            ?: inferInvokerTargetName(method.nameAsString) ?: continue
                        // Mixin takes the target name from @Invoker and the descriptor from the method.
                        parseMixinMethodSpecs(listOf(spec)).map { (name, _) ->
                            name to invokerSignature(method, name, sourceImports)
                        }
                    } else {
                        extractMixinMethodSpecs(ann)
                    }
                    for ((rawName, fullDesc) in targetedSpecs) {
                        for ((targetFqn, entry) in targetEntries) {
                            val movedTo = entry.removedMethods[rawName]
                            if (movedTo != null) {
                                val detail = if (movedTo.isNotEmpty()) {
                                    "declared on superclass $movedTo in 26.1.2"
                                } else {
                                    "does not exist in 26.1.2"
                                }
                                refusals += RuleRefusal(
                                    RULE_REFUSE_MIXIN_MISSING_TARGET,
                                    file,
                                    ann.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] @Mixin($targetFqn) @$annSimple target method '$rawName' is not declared directly on $targetFqn in 26.1.2 ($detail).",
                                )
                            } else if (fullDesc != null && fullDesc in entry.removedMethodDescs) {
                                refusals += RuleRefusal(
                                    RULE_REFUSE_MIXIN_MISSING_TARGET,
                                    file,
                                    ann.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] @Mixin($targetFqn) @$annSimple target descriptor '$fullDesc' does not match any 26.1.2 method on $targetFqn.",
                                )
                            }
                        }
                    }
                    for (atAnn in ann.findAll(NormalAnnotationExpr::class.java)) {
                        if (atAnn.nameAsString.substringAfterLast('.') != "At") continue
                        for (pair in atAnn.pairs) {
                            if (pair.nameAsString != "target") continue
                            val targetSpec = (pair.value as? StringLiteralExpr)?.asString()?.trim() ?: continue
                            val m = MIXIN_AT_TARGET.matchEntire(targetSpec) ?: continue
                            val ownerRaw = m.groupValues[1].replace('/', '.').replace('$', '.')
                            val owner2612 = typeRenamesByFqn[ownerRaw]?.to?.replace('$', '.') ?: ownerRaw
                            val entry = mixinIndex.targets[owner2612] ?: continue
                            val memberName = m.groupValues[2]
                            val desc = m.groupValues[3]
                            if (desc.startsWith("(")) {
                                val fullSig = "$memberName$desc"
                                val movedTo = entry.removedMethods[memberName]
                                if (movedTo != null || fullSig in entry.removedMethodDescs) {
                                    val detail = when {
                                        movedTo != null && movedTo.isNotEmpty() -> "declared on superclass $movedTo in 26.1.2"
                                        movedTo != null -> "does not exist in 26.1.2"
                                        else -> "signature '$fullSig' does not exist in 26.1.2"
                                    }
                                    refusals += RuleRefusal(
                                        RULE_REFUSE_MIXIN_MISSING_TARGET,
                                        file,
                                        atAnn.begin.map { it.line }.orElse(1),
                                        "[MISSING_TARGET_SDK] @At(target = \"$targetSpec\") references missing 26.1.2 target on $owner2612 ($detail).",
                                    )
                                }
                            } else if (desc.startsWith(":") && memberName in entry.removedFields) {
                                val movedTo = entry.removedFields[memberName].orEmpty()
                                val detail = if (movedTo.isNotEmpty()) "declared on superclass $movedTo in 26.1.2" else "does not exist in 26.1.2"
                                refusals += RuleRefusal(
                                    RULE_REFUSE_MIXIN_MISSING_TARGET,
                                    file,
                                    atAnn.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] @At(target = \"$targetSpec\") references missing 26.1.2 field '$memberName' on $owner2612 ($detail).",
                                )
                            }
                        }
                    }
                }
            }
            for (field in cls.fields) {
                val hasShadow = field.annotations.any {
                    it.nameAsString == SHADOW_FQN || (it.nameAsString == "Shadow" && hasShadowImport)
                }
                if (!hasShadow) continue
                for (v in field.variables) {
                    val fName = v.nameAsString
                    for ((targetFqn, entry) in targetEntries) {
                        val movedTo = entry.removedFields[fName] ?: continue
                        val detail = if (movedTo.isNotEmpty()) {
                            "declared on superclass $movedTo in 26.1.2"
                        } else {
                            "does not exist in 26.1.2"
                        }
                        refusals += RuleRefusal(
                            RULE_REFUSE_MIXIN_MISSING_TARGET,
                            file,
                            field.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] @Mixin($targetFqn) @Shadow field '$fName' is not declared directly on $targetFqn in 26.1.2 ($detail).",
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
        scopePackages: Set<String>,
        locallyDeclared: Set<String>,
        mixinIndex: Neo262To2612MixinTargetIndex,
    ): List<String> {
        val out = mutableListOf<String>()
        fun resolveSimple(raw: String): String {
            imports[raw]?.nameAsString?.let { return it }
            if (raw !in locallyDeclared) {
                for (pkg in scopePackages) {
                    val cand = "$pkg.$raw"
                    if (cand in refusedByFqn || cand == HUD_FQN || cand == LEVEL_EXTRACTOR_FQN ||
                        cand in typeRenamesByFqn || cand in mixinIndex.targets
                    ) {
                        return cand
                    }
                }
            }
            return if (packageName.isNotEmpty()) "$packageName.$raw" else raw
        }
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
                        resolveSimple(raw)
                    }
                    out += resolved
                }
                is StringLiteralExpr -> out += expr.asString().replace('/', '.').replace('$', '.')
                is ArrayInitializerExpr -> expr.values.forEach(::collectExpr)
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

    private fun hasLexicalType(method: MethodDeclaration, name: String): Boolean {
        var scope: Node? = method
        while (scope != null) {
            if (scope is NodeWithTypeParameters<*> && scope.typeParameters.any { it.nameAsString == name }) return true
            if (scope is TypeDeclaration<*> && (scope.nameAsString == name ||
                    scope.members.any { it is TypeDeclaration<*> && it.nameAsString == name })) return true
            if (scope is CompilationUnit && scope.types.any { it.nameAsString == name }) return true
            scope = scope.parentNode.orElse(null)
        }
        return false
    }

    private fun invokerSignature(
        method: MethodDeclaration,
        name: String,
        sourceImports: Map<String, String>,
    ): String? {
        fun descriptor(type: Type): String? {
            if (type.isPrimitiveType || type.isVoidType) return type.toDescriptor()
            if (type.isArrayType) return descriptor(type.asArrayType().componentType)?.let { "[$it" }
            if (type !is ClassOrInterfaceType) return null
            val raw = type.nameWithScope
            val head = raw.substringBefore('.')
            if (hasLexicalType(method, head)) return null
            // No guessing from wildcard imports, unresolved simple names or an imported outer type.
            val fqn = when {
                '.' !in raw -> sourceImports[raw] ?: return null
                head in sourceImports -> return null
                else -> raw
            }
            return "L${fqn.replace('.', '/')};"
        }

        val signature = StringBuilder(name).append('(')
        for (param in method.parameters) {
            if (param.isVarArgs) signature.append('[')
            signature.append(descriptor(param.type) ?: return null)
        }
        return signature.append(')').append(descriptor(method.type) ?: return null).toString()
    }

    private fun inferInvokerTargetName(methodName: String): String? {
        for (prefix in listOf("call", "invoke")) {
            if (methodName.length > prefix.length && methodName.startsWith(prefix) && methodName[prefix.length].isUpperCase()) {
                return methodName.substring(prefix.length).replaceFirstChar { it.lowercaseChar() }
            }
        }
        return null
    }

    private fun extractMixinMethodSpecs(ann: AnnotationExpr): List<Pair<String, String?>> {
        val raw = mutableListOf<String>()
        fun collect(expr: Expression) {
            when (expr) {
                is StringLiteralExpr -> raw += expr.asString()
                is ArrayInitializerExpr -> expr.values.forEach(::collect)
            }
        }
        if (ann is NormalAnnotationExpr) {
            ann.pairs.filter { it.nameAsString == "method" }.forEach { collect(it.value) }
        }
        return parseMixinMethodSpecs(raw)
    }

    private fun parseMixinMethodSpecs(raw: List<String>): List<Pair<String, String?>> {
        return raw.mapNotNull { spec ->
            var s = spec.trim()
            if (s.startsWith("L") && s.contains(';')) {
                s = s.substringAfter(';')
            }
            val paren = s.indexOf('(')
            val name = (if (paren >= 0) s.substring(0, paren) else s).trim()
            val fullDesc = if (paren >= 0) s else null
            if (name.isEmpty() || name == "<init>" || name == "<clinit>" || name.contains('*')) null else (name to fullDesc)
        }
    }

    private fun extractSingleStringAnnotationValue(ann: AnnotationExpr): String? = when (ann) {
        is SingleMemberAnnotationExpr -> (ann.memberValue as? StringLiteralExpr)?.asString()?.trim()?.takeIf { it.isNotEmpty() }
        is NormalAnnotationExpr -> ann.pairs
            .firstOrNull { it.nameAsString == "value" }
            ?.value
            ?.let { (it as? StringLiteralExpr)?.asString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        else -> null
    }

    private fun inferAccessorTargetNames(methodName: String): List<String> {
        for (prefix in listOf("get", "set", "is")) {
            if (methodName.length > prefix.length && methodName.startsWith(prefix) && methodName[prefix.length].isUpperCase()) {
                val tail = methodName.substring(prefix.length)
                val lower = tail.replaceFirstChar { it.lowercaseChar() }
                return if (tail.all { !it.isLowerCase() }) listOf(tail, lower).distinct() else listOf(lower)
            }
        }
        return emptyList()
    }

    private fun discoverJavaRoots(project: Path): List<Path> {
        val modRoot = GradleModLayout.modModule(project)
        return buildList {
            add(modRoot.resolve("src/main/java"))
            add(modRoot.resolve("src/client/java"))
            if (!modRoot.resolve("src/main/java").isDirectory() && modRoot.resolve("java").isDirectory()) {
                add(modRoot.resolve("java"))
            }
            add(project.resolve("src/main/java"))
            if (!project.resolve("src/main/java").isDirectory() && project.resolve("java").isDirectory()) {
                add(project.resolve("java"))
            }
        }.distinct().filter { it.isDirectory() }
    }

    companion object {
        const val RULE_TYPE_RENAME = "neoforge-26.2-to-neoforge-26.1.2.api.type-rename"
        const val RULE_REMOVED_WILDCARD_IMPORT = "neoforge-26.2-to-neoforge-26.1.2.api.removed-wildcard-import"
        const val RULE_MOVED_REGISTRY_FIELD = "neoforge-26.2-to-neoforge-26.1.2.api.moved-registry-field"
        const val RULE_OBJECT_COLLECTION_FIELD = "neoforge-26.2-to-neoforge-26.1.2.api.object-collection-field"
        const val RULE_OBJECT_COLLECTION_PICK_SWITCH = "neoforge-26.2-to-neoforge-26.1.2.api.object-collection-pick-switch"
        const val RULE_OBJECT_COLLECTION_LIST = "neoforge-26.2-to-neoforge-26.1.2.api.object-collection-list"
        const val RULE_BLOCK_ITEM_TAGS = "neoforge-26.2-to-neoforge-26.1.2.api.block-item-tags"
        const val RULE_GUI_SCREEN = "neoforge-26.2-to-neoforge-26.1.2.api.gui-screen"
        const val RULE_GUI_HUD = "neoforge-26.2-to-neoforge-26.1.2.api.gui-hud"
        const val RULE_GUI_TOAST_MANAGER = "neoforge-26.2-to-neoforge-26.1.2.api.gui-toast-manager"
        const val RULE_HUD_IS_HIDDEN = "neoforge-26.2-to-neoforge-26.1.2.api.hud-is-hidden"
        const val RULE_GAME_RENDERER_MAIN_CAMERA = "neoforge-26.2-to-neoforge-26.1.2.api.game-renderer-main-camera"
        const val RULE_GAME_RENDERER_STATE = "neoforge-26.2-to-neoforge-26.1.2.api.game-renderer-state"
        const val RULE_RENDER_LIGHT = "neoforge-26.2-to-neoforge-26.1.2.api.block-entity-render-light"
        const val RULE_REFUSE_RENDER_LIGHT = "neoforge-26.2-to-neoforge-26.1.2.refuse.block-entity-render-light"
        const val RULE_MINECRAFT_MAIN_RENDER_TARGET = "neoforge-26.2-to-neoforge-26.1.2.api.minecraft-main-render-target"
        const val RULE_LEVEL_EXTRACTOR = "neoforge-26.2-to-neoforge-26.1.2.api.level-extractor-to-renderer"
        const val RULE_MOB_EFFECT_INSTANTANEOUS = "neoforge-26.2-to-neoforge-26.1.2.api.mob-effect-instantaneous-rename"
        const val RULE_POST_SPAWN_PROCESSOR_ACCEPT = "neoforge-26.2-to-neoforge-26.1.2.api.post-spawn-processor-accept"
        const val RULE_RUINED_PORTAL_PROPERTIES_FIELD = "neoforge-26.2-to-neoforge-26.1.2.api.ruined-portal-properties-field"
        const val RULE_TAGS_PROVIDER_UNWRAP_KEY = "neoforge-26.2-to-neoforge-26.1.2.api.tags-provider-unwrap-key"
        const val RULE_TAG_APPENDER_ARITY = "neoforge-26.2-to-neoforge-26.1.2.api.tag-appender-arity"
        const val RULE_PARTICLE_RENDER_TYPE_CTOR = "neoforge-26.2-to-neoforge-26.1.2.api.particle-render-type-ctor"
        const val RULE_GUI_ENTITY_JOML_COPY = "neoforge-26.2-to-neoforge-26.1.2.api.gui-entity-joml-copy"
        const val RULE_TEXT_COLOR_CONSTANT = "neoforge-26.2-to-neoforge-26.1.2.api.text-color-constant"
        const val RULE_CORELIB_FONT_COLOR = "neoforge-26.2-to-neoforge-26.1.2.api.corelib-font-color"
        const val RULE_REFUSE_CORELIB_FONT_COLOR = "neoforge-26.2-to-neoforge-26.1.2.refuse.corelib-font-color"
        const val RULE_MUTABLE_COMPONENT_WITH_COLOR = "neoforge-26.2-to-neoforge-26.1.2.api.mutable-component-with-color"
        const val RULE_ENTITY_SPAWN_REQUEST_UNWRAP = "neoforge-26.2-to-neoforge-26.1.2.api.entity-spawn-request-unwrap"
        const val RULE_CHUNK_ACCESS_POSTPROCESSING = "neoforge-26.2-to-neoforge-26.1.2.api.chunk-access-postprocessing"
        const val RULE_GEODE_BLOCK_SETTINGS_TAG_KEY = "neoforge-26.2-to-neoforge-26.1.2.api.geode-block-settings-tag-key"
        const val RULE_ENTITY_SUB_PREDICATE_MAP_CODEC = "neoforge-26.2-to-neoforge-26.1.2.api.entity-sub-predicate-map-codec"

        const val RULE_REFUSE_HUD_API = "neoforge-26.2-to-neoforge-26.1.2.refuse.hud-api"
        const val RULE_REFUSE_LEVEL_EXTRACTOR = "neoforge-26.2-to-neoforge-26.1.2.refuse.level-extractor"
        const val RULE_REFUSE_LEVEL_EXTRACTOR_BLOCK_CHANGED = "neoforge-26.2-to-neoforge-26.1.2.refuse.level-extractor-block-changed"
        const val RULE_REFUSE_VANILLA_NAMETAG_DISTANCE = "neoforge-26.2-to-neoforge-26.1.2.refuse.vanilla-name-tag-distance"
        const val RULE_REMOTE_PLAYER_NAME_TAG_ZERO = "neoforge-26.2-to-neoforge-26.1.2.api.remote-player-name-tag-zero"
        const val RULE_REFUSE_TREE_DEFAULT_BELOW_TRUNK = "neoforge-26.2-to-neoforge-26.1.2.refuse.tree-default-below-trunk"
        const val RULE_REFUSE_COLLECTION_API = "neoforge-26.2-to-neoforge-26.1.2.refuse.collection-api"
        const val RULE_REFUSE_BLOCK_ITEM_TAG_ID = "neoforge-26.2-to-neoforge-26.1.2.refuse.block-item-tag-id"
        const val RULE_REFUSE_UNMAPPED_ENTITY_TYPES = "neoforge-26.2-to-neoforge-26.1.2.refuse.unmapped-entity-types"
        const val RULE_REFUSE_UNMAPPED_BLOCK_ENTITY_TYPES = "neoforge-26.2-to-neoforge-26.1.2.refuse.unmapped-block-entity-types"
        const val RULE_REFUSE_GEODE_BLOCK_SETTINGS_HOLDER_SET = "neoforge-26.2-to-neoforge-26.1.2.refuse.geode-block-settings-holder-set"
        const val RULE_REFUSE_ENTITY_SUB_PREDICATE_MISSING_CODEC = "neoforge-26.2-to-neoforge-26.1.2.refuse.entity-sub-predicate-missing-codec"
        const val RULE_REFUSE_STRUCTURE_PROCESSOR_INTERFACE = "neoforge-26.2-to-neoforge-26.1.2.refuse.structure-processor-interface"
        const val RULE_REFUSE_TAG_APPENDER_ARITY = "neoforge-26.2-to-neoforge-26.1.2.refuse.tag-appender-arity"
        const val RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND = "neoforge-26.2-to-neoforge-26.1.2.refuse.particle-render-type-shorthand"
        const val RULE_REFUSE_ENTITY_SPAWN_REQUEST = "neoforge-26.2-to-neoforge-26.1.2.refuse.entity-spawn-request"
        const val RULE_REFUSE_PIP_RENDERER_SUBMIT_NODE = "neoforge-26.2-to-neoforge-26.1.2.refuse.pip-renderer-submit-node"
        const val RULE_REFUSE_CUSTOM_BLOCK_OUTLINE_RENDERER = "neoforge-26.2-to-neoforge-26.1.2.refuse.custom-block-outline-renderer"
        const val RULE_REFUSE_VULKAN_BACKEND = "neoforge-26.2-to-neoforge-26.1.2.refuse.vulkan-backend"
        const val RULE_REFUSE_VANILLA_262_CONTENT = "neoforge-26.2-to-neoforge-26.1.2.refuse.vanilla-262-content"
        const val RULE_REFUSE_GAMETEST_MOCK_SERVER_PLAYER = "neoforge-26.2-to-neoforge-26.1.2.refuse.gametest-mock-server-player"
        const val RULE_REFUSE_SUBMIT_MOVING_BLOCK_OUTLINE = "neoforge-26.2-to-neoforge-26.1.2.refuse.submit-moving-block-outline"
        const val RULE_REFUSE_VILLAGER_DATA_FINALIZED = "neoforge-26.2-to-neoforge-26.1.2.refuse.villager-data-finalized"
        const val RULE_REFUSE_MIXIN_MISSING_TARGET = "neoforge-26.2-to-neoforge-26.1.2.refuse.mixin-missing-target"
        const val RULE_PARSE_ERROR = "neoforge-26.2-to-neoforge-26.1.2.refuse.java25-parse-error"

        private val cachedMixinIndex: Neo262To2612MixinTargetIndex? by lazy {
            val stream = Neo262To2612ApiPass::class.java.getResourceAsStream("/rules/neoforge262to2612/mixin-target-diff.json.gz")
                ?: return@lazy null
            val raw = GZIPInputStream(stream).bufferedReader().use { it.readText() }
            Json { ignoreUnknownKeys = false }.decodeFromString<Neo262To2612MixinTargetIndex>(raw)
        }

        internal fun loadCatalog(): Neo262To2612ApiCatalog =
            Json { ignoreUnknownKeys = false }.decodeFromString<Neo262To2612ApiCatalog>(
                requireNotNull(Neo262To2612ApiPass::class.java.getResourceAsStream("/rules/neoforge262to2612/api-types.json")) {
                    "Missing /rules/neoforge262to2612/api-types.json"
                }.bufferedReader().use { it.readText() }
            ).also { loaded ->
                require(loaded.from == Neo262To2612Rules.SOURCE_PLATFORM && loaded.to == Neo262To2612Rules.TARGET_PLATFORM) {
                    "api-types.json route mismatch: ${loaded.from} -> ${loaded.to}"
                }
            }

        private const val ENTITY_TYPE_FQN = "net.minecraft.world.entity.EntityType"
        private const val ENTITY_TYPES_FQN = "net.minecraft.world.entity.EntityTypes"
        private const val ENTITY_SPAWN_REQUEST_FQN = "net.minecraft.world.entity.EntitySpawnRequest"
        private const val PIP_RENDERER_FQN = "net.minecraft.client.gui.render.pip.PictureInPictureRenderer"
        private const val TEXT_COLOR_FQN = "net.minecraft.network.chat.TextColor"
        private const val CORELIB_FONT_COLORS = "de.maxhenkel.corelib.FontColorUtils"
        private val TEXT_COLOR_DECLARATION = Regex("""\b(?:class|interface|record|enum)\s+TextColor\b""")
        private const val COMPONENT_FQN = "net.minecraft.network.chat.Component"
        private const val MUTABLE_COMPONENT_FQN = "net.minecraft.network.chat.MutableComponent"
        private const val CHAT_FORMATTING_FQN = "net.minecraft.ChatFormatting"
        private const val BLOCK_ENTITY_TYPE_FQN = "net.minecraft.world.level.block.entity.BlockEntityType"
        private const val BLOCK_ENTITY_TYPES_FQN = "net.minecraft.world.level.block.entity.BlockEntityTypes"
        private const val BLOCKS_FQN = "net.minecraft.world.level.block.Blocks"
        private const val ITEMS_FQN = "net.minecraft.world.item.Items"
        private const val DYE_COLOR_FQN = "net.minecraft.world.item.DyeColor"
        private const val BLOCK_TAGS_FQN = "net.minecraft.tags.BlockTags"
        private const val ITEM_TAGS_FQN = "net.minecraft.tags.ItemTags"
        private const val ENTITY_TYPE_TAGS_FQN = "net.minecraft.tags.EntityTypeTags"
        private const val BLOCK_ITEM_TAGS_FQN = "net.minecraft.tags.BlockItemTags"
        private const val GAME_TEST_HELPER_FQN = "net.minecraft.gametest.framework.GameTestHelper"
        private const val VILLAGER_FQN = "net.minecraft.world.entity.npc.villager.Villager"
        private const val RUINED_PORTAL_PIECE_FQN = "net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece"
        private const val MINECRAFT_FQN = "net.minecraft.client.Minecraft"
        private const val GAME_RENDERER_FQN = "net.minecraft.client.renderer.GameRenderer"
        private const val BLOCK_ENTITY_RENDERER_FQN = "net.minecraft.client.renderer.blockentity.BlockEntityRenderer"
        private const val LEVEL_EXTRACTOR_FQN = "net.minecraft.client.renderer.extract.LevelExtractor"
        private const val ATTRIBUTES_FQN = "net.minecraft.world.entity.ai.attributes.Attributes"
        private const val NEOFORGE_MOD_FQN = "net.neoforged.neoforge.common.NeoForgeMod"
        private const val TREE_CONFIG_FQN = "net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration"
        private const val GEODE_BLOCK_SETTINGS_FQN = "net.minecraft.world.level.levelgen.GeodeBlockSettings"
        private const val STRUCTURE_PROCESSOR_FQN = "net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor"
        private const val TAG_APPENDER_FQN = "net.minecraft.data.tags.TagAppender"
        private const val PARTICLE_RENDER_TYPE_FQN = "net.minecraft.client.particle.ParticleRenderType"
        private const val GUI_GRAPHICS_EXTRACTOR_FQN = "net.minecraft.client.gui.GuiGraphicsExtractor"
        private const val VECTOR3FC_FQN = "org.joml.Vector3fc"
        private const val VECTOR3F_FQN = "org.joml.Vector3f"
        private const val QUATERNIONFC_FQN = "org.joml.Quaternionfc"
        private const val QUATERNIONF_FQN = "org.joml.Quaternionf"
        private const val RESOURCE_KEY_FQN = "net.minecraft.resources.ResourceKey"
        private const val MAP_CODEC_FQN = "com.mojang.serialization.MapCodec"
        private const val GUI_FQN = "net.minecraft.client.gui.Gui"
        private const val HUD_FQN = "net.minecraft.client.gui.Hud"
        private const val MOB_EFFECT_FQN = "net.minecraft.world.effect.MobEffect"
        private const val OLD_INSTANT_EFFECT_FQN = "net.minecraft.world.effect.InstantenousMobEffect"
        private const val NEW_INSTANT_EFFECT_FQN = "net.minecraft.world.effect.InstantaneousMobEffect"
        private const val MIXIN_FQN = "org.spongepowered.asm.mixin.Mixin"
        private const val SHADOW_FQN = "org.spongepowered.asm.mixin.Shadow"
        private const val INVOKER_FQN = "org.spongepowered.asm.mixin.gen.Invoker"
        private const val ACCESSOR_FQN = "org.spongepowered.asm.mixin.gen.Accessor"
        private const val CUSTOM_BLOCK_OUTLINE_RENDERER_FQN = "net.neoforged.neoforge.client.CustomBlockOutlineRenderer"

        private val HUD_NESTED_TYPES = setOf("HeartType", "ContextualInfo")
        private val ENTITY_SUB_PREDICATE_FQNS = setOf(
            "net.minecraft.advancements.criterion.EntitySubPredicate",
            "net.minecraft.advancements.predicates.entity.EntitySubPredicate",
        )
        private val REMOVED_WILDCARD_PACKAGES = setOf(
            "net.minecraft.advancements.triggers",
            "net.minecraft.advancements.predicates",
            "net.minecraft.advancements.predicates.entity",
            "net.minecraft.world.entity.monster.cubemob",
        )
        private val MIXIN_METHOD_INJECTORS = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyConstant",
            "ModifyVariable", "ModifyExpressionValue", "ModifyReturnValue",
            "WrapOperation", "WrapMethod",
        )
        private val MIXIN_AT_TARGET = Regex("""^L([A-Za-z0-9_$/]+);([A-Za-z0-9_$]+)(\(.*|:.*)$""")
        private val GUI_TO_MINECRAFT_METHODS = setOf("setScreen", "setOverlay", "openChatScreen")
        private val GUI_TO_MINECRAFT_GETTERS = mapOf(
            "toastManager" to "getToastManager",
            "splashManager" to "getSplashManager",
            "overlay" to "getOverlay",
            "chatListener" to "getChatListener",
        )
        private val POST_SPAWN_FACTORY_METHODS = setOf(
            "createDefaultStackConfig",
            "appendDefaultStackConfig",
            "appendComponentsConfig",
            "appendCustomEntityStackConfig",
        )
        private val RUINED_PORTAL_PROPERTIES_FIELDS = setOf(
            "cold", "mossiness", "airPocket", "overgrown", "vines", "replaceWithBlackstone",
        )
        private val LEGACY_TEXT_COLOR_FIELDS = setOf(
            "BLACK", "DARK_BLUE", "DARK_GREEN", "DARK_AQUA", "DARK_RED", "DARK_PURPLE",
            "GOLD", "GRAY", "DARK_GRAY", "BLUE", "GREEN", "AQUA", "RED", "LIGHT_PURPLE",
            "YELLOW", "WHITE",
        )
        private val COMPONENT_MUTABLE_FACTORIES = setOf(
            "literal", "translatable", "translatableWithFallback", "translatableEscape",
            "empty", "keybind", "score", "selector", "nbt", "object",
        )
        private val MUTABLE_COMPONENT_CHAIN_METHODS = setOf(
            "append", "withStyle", "setStyle", "withColor", "copy", "plainCopy",
        )
        private val CHUNK_ACCESS_SIMPLE_TO_PKG = mapOf(
            "ChunkAccess" to "net.minecraft.world.level.chunk",
            "LevelChunk" to "net.minecraft.world.level.chunk",
            "ProtoChunk" to "net.minecraft.world.level.chunk",
            "ImposterProtoChunk" to "net.minecraft.world.level.chunk",
        )
        private val LEVEL_SIMPLE_TO_PKG = mapOf(
            "Level" to "net.minecraft.world.level",
            "ServerLevel" to "net.minecraft.server.level",
            "LevelAccessor" to "net.minecraft.world.level",
            "ServerLevelAccessor" to "net.minecraft.world.level",
            "WorldGenLevel" to "net.minecraft.world.level",
            "LevelReader" to "net.minecraft.world.level",
            "ChunkSource" to "net.minecraft.world.level.chunk",
        )
        private val LEVEL_EXTRACTOR_TO_RENDERER_METHODS = setOf(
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
            "net.minecraft.data.tags.ValueLookupTagsProvider",
            "net.minecraft.data.tags.IntrinsicHolderTagsProvider",
        )
        private val KEY_TAGS_PROVIDER_FQNS = setOf(
            "net.minecraft.data.tags.KeyTagProvider",
            "net.minecraft.data.tags.BiomeTagsProvider",
            "net.minecraft.data.tags.DamageTypeTagsProvider",
            "net.minecraft.data.tags.EnchantmentTagsProvider",
            "net.minecraft.data.tags.BannerPatternTagsProvider",
            "net.minecraft.data.tags.PaintingVariantTagsProvider",
            "net.minecraft.data.tags.WorldPresetTagsProvider",
            "net.minecraft.data.tags.FlatLevelGeneratorPresetTagsProvider",
            "net.minecraft.data.tags.StructureTagsProvider",
            "net.minecraft.data.tags.PoiTypeTagsProvider",
            "net.minecraft.data.tags.InstrumentTagsProvider",
            "net.minecraft.data.tags.CatVariantTagsProvider",
            "net.minecraft.data.tags.DialogTagsProvider",
            "net.minecraft.data.tags.TimelineTagsProvider",
        )
        private val HUD_TO_GUI_METHODS = setOf(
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
        private val HUD_TO_GUI_FIELDS = setOf("leftHeight", "rightHeight")
        private val DYE_COLOR_ORDERED = listOf(
            "WHITE", "ORANGE", "MAGENTA", "LIGHT_BLUE", "YELLOW", "LIME", "PINK", "GRAY",
            "LIGHT_GRAY", "CYAN", "PURPLE", "BLUE", "BROWN", "GREEN", "RED", "BLACK",
        )
        private val DYE_COLOR_CONSTANTS = DYE_COLOR_ORDERED.toSet()
        private val NON_LOSSLESS_COLLECTION_METHODS = setOf(
            "asList", "forEach", "map", "apply", "zipUnwaxedWaxed", "pick",
        )
        private val COPPER_STAGE_ORDERED = listOf("unaffected", "exposed", "weathered", "oxidized")
        private val COPPER_STAGE_METHODS = COPPER_STAGE_ORDERED.toSet()
        private val SUBMIT_NODE_COLLECTOR_TYPES = listOf(
            "SubmitNodeCollector" to "net.minecraft.client.renderer.SubmitNodeCollector",
            "OrderedSubmitNodeCollector" to "net.minecraft.client.renderer.OrderedSubmitNodeCollector",
            "SubmitNodeStorage" to "net.minecraft.client.renderer.SubmitNodeStorage",
        )
        private val DYE_METHOD_TO_PREFIX = mapOf(
            "white" to "WHITE",
            "orange" to "ORANGE",
            "magenta" to "MAGENTA",
            "lightBlue" to "LIGHT_BLUE",
            "yellow" to "YELLOW",
            "lime" to "LIME",
            "pink" to "PINK",
            "gray" to "GRAY",
            "lightGray" to "LIGHT_GRAY",
            "cyan" to "CYAN",
            "purple" to "PURPLE",
            "blue" to "BLUE",
            "brown" to "BROWN",
            "green" to "GREEN",
            "red" to "RED",
            "black" to "BLACK",
        )
    }
}
