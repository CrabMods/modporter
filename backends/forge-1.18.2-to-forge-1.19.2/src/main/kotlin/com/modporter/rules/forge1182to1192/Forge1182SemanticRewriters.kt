package com.modporter.rules.forge1182to1192

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.ast.type.VoidType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

internal object Forge1182SemanticRewriters {
    const val RULE_TEXT_COMPONENTS = "forge1182-1192.text-components"
    const val RULE_RANDOM_SOURCE = "forge1182-1192.random-source"
    const val RULE_REGISTRIES = "forge1182-1192.registries"
    const val RULE_EVENTS = "forge1182-1192.events"
    const val RULE_BIOME_MODIFIERS = "forge1182-1192.biome-modifiers"
    const val RULE_CLIENT_RENDERING = "forge1182-1192.client-rendering"
    const val RULE_GAMEPLAY_API = "forge1182-1192.gameplay-api"
    const val RULE_SDK_MAPPINGS = "forge1182-1192.sdk-mappings"
    const val RULE_CATALOG_APIS = "forge1182-1192.catalog-apis"
    const val RULE_ACCESS_TRANSFORMER = "forge1182-1192.access-transformer"

    private val VERIFIED_REGISTRY_ENTRY_DISPATCH = listOf(
        "net.minecraft.world.level.block.Block" to "BLOCKS",
        "net.minecraft.world.item.Item" to "ITEMS",
        "net.minecraft.world.level.material.Fluid" to "FLUIDS",
        "net.minecraft.world.entity.EntityType" to "ENTITY_TYPES",
        "net.minecraft.world.level.block.entity.BlockEntityType" to "BLOCK_ENTITY_TYPES",
        "net.minecraft.sounds.SoundEvent" to "SOUND_EVENTS",
        "net.minecraft.world.item.alchemy.Potion" to "POTIONS",
        "net.minecraft.world.item.enchantment.Enchantment" to "ENCHANTMENTS",
        "net.minecraft.world.effect.MobEffect" to "MOB_EFFECTS",
        "net.minecraft.core.particles.ParticleType" to "PARTICLE_TYPES",
        "net.minecraft.world.inventory.MenuType" to "MENU_TYPES",
        "net.minecraft.world.item.crafting.RecipeSerializer" to "RECIPE_SERIALIZERS",
        "net.minecraft.world.item.crafting.RecipeType" to "RECIPE_TYPES",
        "net.minecraft.world.entity.ai.attributes.Attribute" to "ATTRIBUTES",
        "net.minecraft.world.entity.npc.VillagerProfession" to "VILLAGER_PROFESSIONS",
        "net.minecraft.world.entity.ai.village.poi.PoiType" to "POI_TYPES",
        "net.minecraft.world.level.levelgen.feature.Feature" to "FEATURES",
        "net.minecraft.world.entity.decoration.PaintingVariant" to "PAINTING_VARIANTS",
        "net.minecraft.world.level.biome.Biome" to "BIOMES",
        "net.minecraft.stats.StatType" to "STAT_TYPES",
    )

    val ALL_RULE_IDS = setOf(
        RULE_TEXT_COMPONENTS,
        RULE_RANDOM_SOURCE,
        RULE_REGISTRIES,
        RULE_EVENTS,
        RULE_BIOME_MODIFIERS,
        RULE_CLIENT_RENDERING,
        RULE_GAMEPLAY_API,
        RULE_SDK_MAPPINGS,
        RULE_CATALOG_APIS,
        RULE_ACCESS_TRANSFORMER,
    )

    internal data class CustomRegistryInfo(
        val entryTypeFqn: String,
        val ownerClassFqn: String,
        val ownerSimpleName: String,
        val registryNameField: String?,
        val registryNameLiteral: String?,
        val supplierField: String?,
    )

    internal data class RegistryNameHelper(
        val ownerFqn: String,
        val paramNames: List<String>,
        val rawArgs: List<Expression>,
    )

    internal class FileRewriteContext(
        val project: Path,
        val file: Path,
        val cu: CompilationUnit,
        val sdkContext: Forge1182SdkContext,
        val defaultModId: String?,
        val sourceHierarchy: Map<String, List<String>>,
        val sourceFieldTypes: Map<Pair<String, String>, String>,
        val sourceBiomeTagCollectionFields: Set<Pair<String, String>> = emptySet(),
        val sourceMethodReturnTypes: Map<Pair<String, String>, String>,
        val sourceClassFqns: Set<String>,
        val structureClassNames: Set<String> = emptySet(),
        val structureTypeRegistrations: Map<String, Forge1182StructureRewriter.StructureTypeReg> = emptyMap(),
        val registryNameHelpers: Map<Pair<String, Int>, RegistryNameHelper> = emptyMap(),
        val customRegistries: Map<String, CustomRegistryInfo> = emptyMap(),
        val customRegistryInterfacesWithImplGetName: Set<String> = emptySet(),
        val projectRandomSourceMethods: Set<Triple<String, Pair<String, Int>, Int>> = emptySet(),
        val promotedRandomSourceMethods: MutableSet<Triple<String, Pair<String, Int>, Int>> = linkedSetOf(),
        val jeiCategoryRecipeTypes: Map<String, String> = emptyMap(),
        val changes: MutableList<Change>,
        val accepted: MutableList<String>,
        val errors: MutableList<String> = mutableListOf(),
    ) {
        val impMap: MutableMap<String, String> = buildImportMap(cu)
        val remappedSimpleTypes: MutableMap<String, String> = linkedMapOf()
        val importsToAdd: MutableSet<String> = linkedSetOf()
        val importsToRemove: MutableSet<String> = linkedSetOf()
        val extractedRegistryKeys: MutableMap<String, Expression> = linkedMapOf()
        val componentKeyHelpers: MutableMap<TypeDeclaration<*>, String> = java.util.IdentityHashMap()
        val crystalGrowthHelpers: MutableMap<TypeDeclaration<*>, String> = java.util.IdentityHashMap()
        var modified: Boolean = false

        fun lineOf(node: com.github.javaparser.ast.Node): Int =
            node.begin.map { it.line }.orElse(1)

        fun record(
            line: Int,
            description: String,
            before: String,
            after: String,
            ruleId: String,
            confidence: Confidence = Confidence.HIGH,
        ) {
            if (before == after) return
            modified = true
            changes += Change(
                file = file,
                line = line,
                description = description,
                before = before,
                after = after,
                confidence = confidence,
                ruleId = ruleId,
            )
        }

        fun addImport(fqn: String) {
            importsToAdd += fqn
            val simple = fqn.substringAfterLast('.')
            impMap[simple] = fqn
        }

        fun removeImport(fqn: String) {
            importsToRemove += fqn
        }
    }

    /** Forge & common class renames missing from Mojang client/server SRG (package moves / renamed interfaces). */
    private val EXTRA_CLASS_RENAMES = mapOf(
        "net.minecraft.network.chat.TextComponent" to "net.minecraft.network.chat.MutableComponent",
        "net.minecraft.network.chat.TranslatableComponent" to "net.minecraft.network.chat.MutableComponent",
        "net.minecraft.network.chat.KeybindComponent" to "net.minecraft.network.chat.MutableComponent",
        "net.minecraft.network.chat.SelectorComponent" to "net.minecraft.network.chat.MutableComponent",
        "net.minecraft.network.chat.ScoreComponent" to "net.minecraft.network.chat.MutableComponent",
        "net.minecraft.network.chat.NbtComponent" to "net.minecraft.network.chat.MutableComponent",
        "net.minecraftforge.client.IItemRenderProperties" to "net.minecraftforge.client.extensions.common.IClientItemExtensions",
        "net.minecraftforge.client.RenderProperties" to "net.minecraftforge.client.extensions.common.IClientItemExtensions",
        "net.minecraftforge.client.model.data.IModelData" to "net.minecraftforge.client.model.data.ModelData",
        "net.minecraftforge.client.model.data.ModelDataMap" to "net.minecraftforge.client.model.data.ModelData",
        "net.minecraftforge.client.model.data.EmptyModelData" to "net.minecraftforge.client.model.data.ModelData",
        "net.minecraftforge.client.event.ColorHandlerEvent" to "net.minecraftforge.client.event.RegisterColorHandlersEvent",
        "net.minecraftforge.client.event.ColorHandlerEvent\$Block" to "net.minecraftforge.client.event.RegisterColorHandlersEvent\$Block",
        "net.minecraftforge.client.event.ColorHandlerEvent\$Item" to "net.minecraftforge.client.event.RegisterColorHandlersEvent\$Item",
        "net.minecraftforge.client.event.ParticleFactoryRegisterEvent" to "net.minecraftforge.client.event.RegisterParticleProvidersEvent",
        "net.minecraftforge.client.event.ModelBakeEvent" to "net.minecraftforge.client.event.ModelEvent\$BakingCompleted",
        "net.minecraftforge.client.event.ModelRegistryEvent" to "net.minecraftforge.client.event.ModelEvent\$RegisterAdditional",
        "net.minecraftforge.client.event.InputEvent\$ClickInputEvent" to "net.minecraftforge.client.event.InputEvent\$InteractionKeyMappingTriggered",
        "net.minecraftforge.client.event.RenderGameOverlayEvent" to "net.minecraftforge.client.event.RenderGuiOverlayEvent",
        "net.minecraftforge.client.event.RenderGameOverlayEvent\$Pre" to "net.minecraftforge.client.event.RenderGuiOverlayEvent\$Pre",
        "net.minecraftforge.client.event.RenderGameOverlayEvent\$Post" to "net.minecraftforge.client.event.RenderGuiOverlayEvent\$Post",
        "net.minecraftforge.client.gui.IIngameOverlay" to "net.minecraftforge.client.gui.overlay.IGuiOverlay",
        "net.minecraft.world.level.block.OreBlock" to "net.minecraft.world.level.block.DropExperienceBlock",
        "net.minecraftforge.event.entity.EntityJoinWorldEvent" to "net.minecraftforge.event.entity.EntityJoinLevelEvent",
        "net.minecraftforge.event.entity.living.LivingEvent\$LivingUpdateEvent" to "net.minecraftforge.event.entity.living.LivingEvent\$LivingTickEvent",
        "net.minecraftforge.event.entity.living.LivingSetAttackTargetEvent" to "net.minecraftforge.event.entity.living.LivingChangeTargetEvent",
        "net.minecraftforge.event.TickEvent\$WorldTickEvent" to "net.minecraftforge.event.TickEvent\$LevelTickEvent",
        "net.minecraftforge.event.world.WorldEvent" to "net.minecraftforge.event.level.LevelEvent",
        "net.minecraftforge.event.world.WorldEvent\$Load" to "net.minecraftforge.event.level.LevelEvent\$Load",
        "net.minecraftforge.event.world.WorldEvent\$Unload" to "net.minecraftforge.event.level.LevelEvent\$Unload",
        "net.minecraftforge.event.world.WorldEvent\$Save" to "net.minecraftforge.event.level.LevelEvent\$Save",
        "net.minecraftforge.event.world.WorldEvent\$CreateSpawnPosition" to "net.minecraftforge.event.level.LevelEvent\$CreateSpawnPosition",
        "net.minecraftforge.event.world.WorldEvent\$PotentialSpawns" to "net.minecraftforge.event.level.LevelEvent\$PotentialSpawns",
        "net.minecraftforge.event.world.BlockEvent" to "net.minecraftforge.event.level.BlockEvent",
        "net.minecraftforge.event.world.ChunkEvent" to "net.minecraftforge.event.level.ChunkEvent",
        "net.minecraftforge.event.world.ChunkDataEvent" to "net.minecraftforge.event.level.ChunkDataEvent",
        "net.minecraftforge.event.world.ChunkWatchEvent" to "net.minecraftforge.event.level.ChunkWatchEvent",
        "net.minecraftforge.event.world.ExplosionEvent" to "net.minecraftforge.event.level.ExplosionEvent",
        "net.minecraftforge.event.world.NoteBlockEvent" to "net.minecraftforge.event.level.NoteBlockEvent",
        "net.minecraftforge.event.world.PistonEvent" to "net.minecraftforge.event.level.PistonEvent",
        "net.minecraftforge.event.world.SaplingGrowTreeEvent" to "net.minecraftforge.event.level.SaplingGrowTreeEvent",
        "net.minecraftforge.event.world.SleepFinishedTimeEvent" to "net.minecraftforge.event.level.SleepFinishedTimeEvent",
        "net.minecraftforge.fluids.FluidAttributes" to "net.minecraftforge.fluids.FluidType",
        "net.minecraftforge.registries.RegistryObject" to "net.minecraftforge.registries.RegistryObject",
        "net.minecraft.world.level.block.entity.StructureBlockEntity\$UpdateType" to "net.minecraft.world.level.block.entity.StructureBlockEntity\$UpdateType",
        "net.minecraft.advancements.critereon.LocationTrigger" to "net.minecraft.advancements.critereon.PlayerTrigger",
        "net.minecraft.world.level.StructureFeatureManager" to "net.minecraft.world.level.StructureManager",
        "net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager" to "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager",
        "net.minecraft.world.level.levelgen.feature.ConfiguredStructureFeature" to "net.minecraft.world.level.levelgen.structure.Structure",
        "net.minecraft.network.protocol.game.ClientboundAddMobPacket" to "net.minecraft.network.protocol.game.ClientboundAddEntityPacket",
        "net.minecraftforge.client.gui.ForgeIngameGui" to "net.minecraftforge.client.gui.overlay.ForgeGui",
    )

    private val COMPONENT_SUBCLASS_CTORS = mapOf(
        "TextComponent" to "literal",
        "net.minecraft.network.chat.TextComponent" to "literal",
        "TranslatableComponent" to "translatable",
        "net.minecraft.network.chat.TranslatableComponent" to "translatable",
        "KeybindComponent" to "keybind",
        "net.minecraft.network.chat.KeybindComponent" to "keybind",
        "SelectorComponent" to "selector",
        "net.minecraft.network.chat.SelectorComponent" to "selector",
        "ScoreComponent" to "score",
        "net.minecraft.network.chat.ScoreComponent" to "score",
    )

    private val COMPONENT_REMOVED_SIMPLE_TYPES = setOf(
        "TextComponent",
        "TranslatableComponent",
        "KeybindComponent",
        "SelectorComponent",
        "ScoreComponent",
        "NbtComponent",
        "BaseComponent",
    )

    private val COMPONENT_REMOVED_FQNS = setOf(
        "net.minecraft.network.chat.TextComponent",
        "net.minecraft.network.chat.TranslatableComponent",
        "net.minecraft.network.chat.KeybindComponent",
        "net.minecraft.network.chat.SelectorComponent",
        "net.minecraft.network.chat.ScoreComponent",
        "net.minecraft.network.chat.NbtComponent",
        "net.minecraft.network.chat.BaseComponent",
    )

    private val RANDOM_SOURCE_ACCESSORS = setOf(
        "net.minecraft.world.level.Level#getRandom",
        "net.minecraft.world.level.LevelAccessor#getRandom",
        "net.minecraft.world.level.WorldGenLevel#getRandom",
        "net.minecraft.world.entity.Entity#getRandom",
        "net.minecraft.world.entity.LivingEntity#getRandom",
        "net.minecraft.world.level.storage.loot.LootContext#getRandom",
        "net.minecraft.server.level.ServerLevel#getRandom",
    )

    private val REGISTRY_TYPE_TO_KEY = mapOf(
        "Block" to "BLOCKS",
        "Item" to "ITEMS",
        "BlockItem" to "ITEMS",
        "EntityType" to "ENTITY_TYPES",
        "BlockEntityType" to "BLOCK_ENTITY_TYPES",
        "TileEntityType" to "BLOCK_ENTITY_TYPES",
        "SoundEvent" to "SOUND_EVENTS",
        "MenuType" to "MENU_TYPES",
        "ContainerType" to "MENU_TYPES",
        "MobEffect" to "MOB_EFFECTS",
        "Effect" to "MOB_EFFECTS",
        "Enchantment" to "ENCHANTMENTS",
        "Potion" to "POTIONS",
        "Fluid" to "FLUIDS",
        "FluidType" to "FLUID_TYPES",
        "ParticleType" to "PARTICLE_TYPES",
        "RecipeSerializer" to "RECIPE_SERIALIZERS",
        "IRecipeSerializer" to "RECIPE_SERIALIZERS",
        "RecipeType" to "RECIPE_TYPES",
        "Biome" to "BIOMES",
        "Attribute" to "ATTRIBUTES",
        "VillagerProfession" to "VILLAGER_PROFESSIONS",
        "PoiType" to "POI_TYPES",
        "Feature" to "FEATURES",
        "StatType" to "STAT_TYPES",
        "PaintingVariant" to "PAINTING_VARIANTS",
        "Motive" to "PAINTING_VARIANTS",
        "GlobalLootModifierSerializer" to "GLOBAL_LOOT_MODIFIER_SERIALIZERS",
        "IGlobalLootModifier" to "GLOBAL_LOOT_MODIFIER_SERIALIZERS",
    )

    private val FORGE_REGISTRIES_FIELD_RENAMES = mapOf(
        "CONTAINERS" to "MENU_TYPES",
        "TILE_ENTITIES" to "BLOCK_ENTITY_TYPES",
        "BLOCK_ENTITIES" to "BLOCK_ENTITY_TYPES",
        "ENTITIES" to "ENTITY_TYPES",
        "PROFESSIONS" to "VILLAGER_PROFESSIONS",
        "MOD_ENCHANTMENTS" to "ENCHANTMENTS",
        "POTION_TYPES" to "POTIONS",
    )

    private val BIOME_CATEGORY_TO_TAG = mapOf(
        "NETHER" to "BiomeTags.IS_NETHER",
        "THEEND" to "BiomeTags.IS_END",
        "THE_END" to "BiomeTags.IS_END",
        "FOREST" to "BiomeTags.IS_FOREST",
        "TAIGA" to "BiomeTags.IS_TAIGA",
        "JUNGLE" to "BiomeTags.IS_JUNGLE",
        "OCEAN" to "BiomeTags.IS_OCEAN",
        "RIVER" to "BiomeTags.IS_RIVER",
        "MOUNTAIN" to "BiomeTags.IS_MOUNTAIN",
        "EXTREME_HILLS" to "BiomeTags.IS_MOUNTAIN",
        "MESA" to "BiomeTags.IS_BADLANDS",
        "BADLANDS" to "BiomeTags.IS_BADLANDS",
        "BEACH" to "BiomeTags.IS_BEACH",
        "SAVANNA" to "BiomeTags.IS_SAVANNA",
        "ICY" to "Tags.Biomes.IS_SNOWY",
        "DESERT" to "Tags.Biomes.IS_DESERT",
        "PLAINS" to "Tags.Biomes.IS_PLAINS",
        "SWAMP" to "Tags.Biomes.IS_SWAMP",
        "MUSHROOM" to "Tags.Biomes.IS_MUSHROOM",
        "UNDERGROUND" to "Tags.Biomes.IS_UNDERGROUND",
        "NONE" to "BiomeTags.IS_OVERWORLD",
    )

    private val BIOME_DICT_TYPE_TO_TAG = mapOf(
        "OVERWORLD" to "BiomeTags.IS_OVERWORLD",
        "NETHER" to "BiomeTags.IS_NETHER",
        "END" to "BiomeTags.IS_END",
        "FOREST" to "BiomeTags.IS_FOREST",
        "JUNGLE" to "BiomeTags.IS_JUNGLE",
        "OCEAN" to "BiomeTags.IS_OCEAN",
        "RIVER" to "BiomeTags.IS_RIVER",
        "MOUNTAIN" to "BiomeTags.IS_MOUNTAIN",
        "HILLS" to "BiomeTags.IS_HILL",
        "MESA" to "BiomeTags.IS_BADLANDS",
        "BEACH" to "BiomeTags.IS_BEACH",
        "SAVANNA" to "BiomeTags.IS_SAVANNA",
        "HOT" to "Tags.Biomes.IS_HOT",
        "COLD" to "Tags.Biomes.IS_COLD",
        "WET" to "Tags.Biomes.IS_WET",
        "DRY" to "Tags.Biomes.IS_DRY",
        "PLAINS" to "Tags.Biomes.IS_PLAINS",
        "SWAMP" to "Tags.Biomes.IS_SWAMP",
        "SANDY" to "Tags.Biomes.IS_SANDY",
        "SNOWY" to "Tags.Biomes.IS_SNOWY",
        "WASTELAND" to "Tags.Biomes.IS_WASTELAND",
        "VOID" to "Tags.Biomes.IS_VOID",
        "MAGICAL" to "Tags.Biomes.IS_MAGICAL",
        "CONIFEROUS" to "Tags.Biomes.IS_CONIFEROUS",
        "SPOOKY" to "Tags.Biomes.IS_SPOOKY",
        "DEAD" to "Tags.Biomes.IS_DEAD",
        "LUSH" to "Tags.Biomes.IS_LUSH",
        "MUSHROOM" to "Tags.Biomes.IS_MUSHROOM",
        "SPARSE" to "Tags.Biomes.IS_SPARSE",
        "DENSE" to "Tags.Biomes.IS_DENSE",
        "WATER" to "Tags.Biomes.IS_WATER",
        "PEAK" to "Tags.Biomes.IS_PEAK",
        "SLOPE" to "Tags.Biomes.IS_SLOPE",
    )

    fun buildImportMap(cu: CompilationUnit): MutableMap<String, String> {
        val map = LinkedHashMap<String, String>()
        for (imp in cu.imports) {
            if (!imp.isAsterisk && !imp.isStatic) {
                val name = imp.nameAsString
                map[name.substringAfterLast('.')] = name
            }
        }
        return map
    }

    fun typeFqn(cu: CompilationUnit, td: TypeDeclaration<*>): String {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val parent = td.parentNode.orElse(null) as? TypeDeclaration<*>
        return if (parent != null) {
            typeFqn(cu, parent) + "." + td.nameAsString
        } else if (pkg.isNotEmpty()) {
            "$pkg.${td.nameAsString}"
        } else {
            td.nameAsString
        }
    }

    private val MC_RANDOM_SOURCE_FQNS = setOf(
        "net.minecraft.util.RandomSource",
        "net.minecraft.world.level.levelgen.WorldgenRandom",
        "net.minecraft.world.level.levelgen.LegacyRandomSource",
    )

    private fun resolveTypeNameAtNode(
        rawName: String,
        node: com.github.javaparser.ast.Node,
        ctx: FileRewriteContext,
    ): String? {
        val clean = rawName.substringBefore('<').trim()
        if (clean.isEmpty()) return null
        if ('.' in clean) {
            if (clean in ctx.sourceClassFqns ||
                ctx.sdkContext.targetIndex?.hasSourceOrBinary(clean) == true ||
                ctx.sdkContext.sourceIndex?.hasSourceOrBinary(clean) == true ||
                (clean.count { it == '.' } >= 2 && (
                    clean.startsWith("net.minecraft.") ||
                        clean.startsWith("net.minecraftforge.") ||
                        clean.startsWith("java.") ||
                        clean.startsWith("com.mojang.")
                    ))
            ) {
                return clean
            }
            val first = clean.substringBefore('.')
            val rest = clean.substringAfter('.')
            val resolvedFirst = resolveTypeNameAtNode(first, node, ctx)
            if (resolvedFirst != null) {
                return "$resolvedFirst.$rest"
            }
            return null
        }

        // 1. Enclosing type declarations and their direct member types (innermost to outermost)
        var cur: com.github.javaparser.ast.Node? = node
        while (cur != null) {
            if (cur is TypeDeclaration<*>) {
                if (cur.nameAsString == clean) {
                    return typeFqn(ctx.cu, cur)
                }
                val member = cur.members.filterIsInstance<TypeDeclaration<*>>()
                    .firstOrNull { it.nameAsString == clean }
                if (member != null) {
                    return typeFqn(ctx.cu, member)
                }
            }
            cur = cur.parentNode.orElse(null)
        }

        // 2. Top-level types in this compilation unit
        ctx.cu.types.firstOrNull { it.nameAsString == clean }?.let {
            return typeFqn(ctx.cu, it)
        }

        // 3. Explicit single-type import
        ctx.impMap[clean]?.let { return it }

        // 4. Same-package class
        val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")
        if (pkg.isNotEmpty()) {
            val samePkg = "$pkg.$clean"
            if (samePkg in ctx.sourceClassFqns ||
                ctx.sdkContext.targetIndex?.hasSourceOrBinary(samePkg) == true ||
                ctx.sdkContext.sourceIndex?.hasSourceOrBinary(samePkg) == true
            ) {
                return samePkg
            }
        }

        // 5. Wildcard imports (unique match across project + SDK indices)
        val wildcardMatches = linkedSetOf<String>()
        for (imp in ctx.cu.imports) {
            if (!imp.isAsterisk || imp.isStatic) continue
            val cand = "${imp.nameAsString}.$clean"
            if (cand in ctx.sourceClassFqns ||
                ctx.sdkContext.targetIndex?.hasSourceOrBinary(cand) == true ||
                ctx.sdkContext.sourceIndex?.hasSourceOrBinary(cand) == true
            ) {
                wildcardMatches += cand
            }
        }
        if (wildcardMatches.size == 1) return wildcardMatches.single()
        return null
    }

    private fun isTypeNameShadowedAt(
        targetFqn: String,
        site: com.github.javaparser.ast.Node,
        ctx: FileRewriteContext,
        expressionContext: Boolean = false,
    ): Boolean {
        val simple = targetFqn.substringAfterLast('.')
        val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")

        // 1. Top-level type in this file
        if (ctx.cu.types.any { it.nameAsString == simple && typeFqn(ctx.cu, it) != targetFqn }) {
            return true
        }

        // 2. Enclosing types, their member types, and their type parameters
        var cur: com.github.javaparser.ast.Node? = site
        while (cur != null) {
            when (cur) {
                is TypeDeclaration<*> -> {
                    if (cur.nameAsString == simple && typeFqn(ctx.cu, cur) != targetFqn) return true
                    if (cur.members.filterIsInstance<TypeDeclaration<*>>()
                            .any { it.nameAsString == simple && typeFqn(ctx.cu, it) != targetFqn }
                    ) return true
                    if (cur is ClassOrInterfaceDeclaration && cur.typeParameters.any { it.nameAsString == simple }) {
                        return true
                    }
                    if (expressionContext && cur.fields.any { fd -> fd.variables.any { it.nameAsString == simple } }) {
                        return true
                    }
                }
                is MethodDeclaration -> {
                    if (cur.typeParameters.any { it.nameAsString == simple }) return true
                    if (expressionContext) {
                        if (cur.parameters.any { it.nameAsString == simple }) return true
                        if (cur.body.map { b -> b.findAll(VariableDeclarator::class.java).any { it.nameAsString == simple } }.orElse(false)) {
                            return true
                        }
                    }
                }
                is ConstructorDeclaration -> {
                    if (cur.typeParameters.any { it.nameAsString == simple }) return true
                    if (expressionContext) {
                        if (cur.parameters.any { it.nameAsString == simple }) return true
                        if (cur.body.findAll(VariableDeclarator::class.java).any { it.nameAsString == simple }) return true
                    }
                }
                is LambdaExpr -> {
                    if (expressionContext && cur.parameters.any { it.nameAsString == simple }) return true
                }
                is CatchClause -> {
                    if (expressionContext && cur.parameter.nameAsString == simple) return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }

        // 3. Same-package source class
        if (pkg.isNotEmpty() && "$pkg.$simple" in ctx.sourceClassFqns && "$pkg.$simple" != targetFqn) {
            return true
        }

        // 4. Conflicting single-type non-static import (existing or scheduled)
        if (ctx.cu.imports.any { imp ->
                !imp.isAsterisk && !imp.isStatic &&
                    imp.nameAsString !in ctx.importsToRemove &&
                    imp.nameAsString.substringAfterLast('.') == simple &&
                    imp.nameAsString != targetFqn
            }
        ) return true
        if (ctx.importsToAdd.any { imp -> imp.substringAfterLast('.') == simple && imp != targetFqn }) {
            return true
        }

        return false
    }

    private fun qualifyTypeRef(
        targetFqn: String,
        site: com.github.javaparser.ast.Node,
        ctx: FileRewriteContext,
        expressionContext: Boolean = false,
    ): String {
        return if (isTypeNameShadowedAt(targetFqn, site, ctx, expressionContext)) {
            targetFqn
        } else {
            ctx.addImport(targetFqn)
            targetFqn.substringAfterLast('.')
        }
    }

    private fun isKnownMcClassFqn(fqn: String, ctx: FileRewriteContext): Boolean {
        return fqn in ctx.sourceClassFqns ||
            ctx.sdkContext.targetIndex?.hasSourceOrBinary(fqn) == true ||
            ctx.sdkContext.sourceIndex?.hasSourceOrBinary(fqn) == true
    }

    fun resolveTypeFqn(type: ClassOrInterfaceType, ctx: FileRewriteContext): String? {
        val resolved = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
        if (!resolved.isNullOrBlank()) return resolved
        return resolveTypeNameAtNode(type.nameWithScope.substringBefore('<'), type, ctx)
    }

    fun resolveExprType(expr: Expression, ctx: FileRewriteContext): String? {
        runCatching { expr.calculateResolvedType() }.getOrNull()?.let { rt ->
            if (rt.isReferenceType) return rt.asReferenceType().qualifiedName
        }
        return when (expr) {
            is EnclosedExpr -> resolveExprType(expr.inner, ctx)
            is ConditionalExpr -> {
                val thenType = resolveExprType(expr.thenExpr, ctx)
                val elseType = resolveExprType(expr.elseExpr, ctx)
                if (thenType != null && thenType == elseType) thenType else null
            }
            is ThisExpr -> expr.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { typeFqn(ctx.cu, it) }
            is SuperExpr -> expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                ?.extendedTypes?.firstOrNull()?.let { resolveTypeFqn(it, ctx) ?: it.nameWithScope }
            is ObjectCreationExpr -> resolveTypeFqn(expr.type, ctx)
            is CastExpr -> (expr.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(it, ctx) }
            is NameExpr -> {
                val name = expr.nameAsString
                val enclosingMethod = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
                // Untyped/typed lambda parameter takes shadowing precedence over sibling method locals
                val enclosingLambda = expr.findAncestor(LambdaExpr::class.java).orElse(null)
                val lambdaParam = enclosingLambda?.parameters?.firstOrNull { it.nameAsString == name }
                if (lambdaParam != null) {
                    (lambdaParam.type as? ClassOrInterfaceType)?.let { return resolveTypeFqn(it, ctx) }
                    val parentCall = enclosingLambda.parentNode.orElse(null) as? MethodCallExpr
                    val receiver = parentCall?.scope?.orElse(null)
                    if (receiver is NameExpr) {
                        val declType = enclosingMethod?.findAll(VariableDeclarator::class.java)
                            ?.firstOrNull { it.nameAsString == receiver.nameAsString }?.type as? ClassOrInterfaceType
                            ?: enclosingMethod?.parameters?.firstOrNull { it.nameAsString == receiver.nameAsString }?.type as? ClassOrInterfaceType
                        val elemCit = declType?.typeArguments?.orElse(null)?.firstOrNull() as? ClassOrInterfaceType
                        if (elemCit != null) {
                            return resolveTypeFqn(elemCit, ctx)
                        }
                    }
                }
                enclosingMethod?.parameters?.firstOrNull { it.nameAsString == name }?.let { p ->
                    (p.type as? ClassOrInterfaceType)?.let { return resolveTypeFqn(it, ctx) }
                }
                enclosingMethod?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == name }?.let { v ->
                    (v.type as? ClassOrInterfaceType)?.let { return resolveTypeFqn(it, ctx) }
                }
                val enclosingCls = expr.findAncestor(TypeDeclaration::class.java).orElse(null)
                if (enclosingCls != null) {
                    val clsFqn = typeFqn(ctx.cu, enclosingCls)
                    enclosingCls.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == name }?.let { v ->
                        (v.type as? ClassOrInterfaceType)?.let { return resolveTypeFqn(it, ctx) }
                    }
                    ctx.sourceFieldTypes[clsFqn to name]?.let { return it }
                    if (enclosingCls is ClassOrInterfaceDeclaration) {
                        for (idx in listOfNotNull(ctx.sdkContext.targetIndex, ctx.sdkContext.sourceIndex)) {
                            for (bin in collectSdkSuperBins(enclosingCls, ctx, idx)) {
                                val mem = idx.findField(bin, name) ?: continue
                                if (mem.desc.startsWith("L") && mem.desc.endsWith(";")) {
                                    return mem.desc.substring(1, mem.desc.length - 1).replace('/', '.').replace('$', '.')
                                }
                            }
                        }
                    }
                }
                resolveTypeNameAtNode(name, expr, ctx)
            }
            is FieldAccessExpr -> {
                val scopeRaw = resolveExprType(expr.scope, ctx)
                if (scopeRaw != null) {
                    ctx.sourceFieldTypes[scopeRaw to expr.nameAsString]?.let { return it }
                }
                val scopeFqn = scopeRaw?.let { mapClassFqn(it, ctx) }
                if (scopeFqn != null) {
                    val bin = ctx.sdkContext.targetIndex?.resolveBinaryName(scopeFqn)
                        ?: ctx.sdkContext.sourceIndex?.resolveBinaryName(scopeFqn)
                    val mem = bin?.let {
                        ctx.sdkContext.targetIndex?.findField(it, expr.nameAsString)
                            ?: ctx.sdkContext.sourceIndex?.findField(it, expr.nameAsString)
                    }
                    if (mem != null && mem.desc.startsWith("L") && mem.desc.endsWith(";")) {
                        return mem.desc.substring(1, mem.desc.length - 1).replace('/', '.').replace('$', '.')
                    }
                    // Walk source hierarchy / enclosing class superbins for inherited SDK fields
                    val visited = linkedSetOf<String>()
                    val queue = ArrayDeque<String>()
                    queue.addLast(scopeRaw)
                    if (expr.scope is ThisExpr) {
                        val encCls = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        if (encCls != null) {
                            for (t in encCls.extendedTypes + encCls.implementedTypes) {
                                resolveTypeFqn(t, ctx)?.let { queue.addLast(it) }
                            }
                        }
                    }
                    while (queue.isNotEmpty()) {
                        val cur = queue.removeFirst()
                        if (!visited.add(cur)) continue
                        ctx.sourceFieldTypes[cur to expr.nameAsString]?.let { return it }
                        val mappedCur = mapClassFqn(cur, ctx)
                        for (idx in listOfNotNull(ctx.sdkContext.targetIndex, ctx.sdkContext.sourceIndex)) {
                            val curBin = idx.resolveBinaryName(mappedCur) ?: continue
                            val inherited = idx.findField(curBin, expr.nameAsString) ?: continue
                            if (inherited.desc.startsWith("L") && inherited.desc.endsWith(";")) {
                                return inherited.desc.substring(1, inherited.desc.length - 1).replace('/', '.').replace('$', '.')
                            }
                        }
                        ctx.sourceHierarchy[cur]?.forEach { queue.addLast(it) }
                        if (cur !in ctx.sourceHierarchy) {
                            val simple = cur.substringAfterLast('.')
                            ctx.sourceHierarchy.keys.firstOrNull { it.endsWith(".$simple") }?.let { k ->
                                ctx.sourceHierarchy[k]?.forEach { queue.addLast(it) }
                            }
                        }
                    }
                }
                val rawFqn = expr.toString()
                if (rawFqn.count { it == '.' } >= 2 && isKnownMcClassFqn(rawFqn, ctx)) {
                    return rawFqn
                }
                null
            }
            is MethodCallExpr -> {
                val scope = expr.scope.orElse(null)
                if (scope == null) {
                    var cur: com.github.javaparser.ast.Node? = expr
                    while (cur != null) {
                        if (cur is TypeDeclaration<*>) {
                            val directMethod = cur.methods.firstOrNull {
                                it.nameAsString == expr.nameAsString && it.parameters.size == expr.arguments.size
                            }
                            if (directMethod != null) {
                                val retCit = directMethod.type as? ClassOrInterfaceType
                                return retCit?.let { resolveTypeFqn(it, ctx) } ?: directMethod.type.asString()
                            }
                            val ancFqn = typeFqn(ctx.cu, cur)
                            ctx.sourceMethodReturnTypes[ancFqn to expr.nameAsString]?.let { return it }
                            val mapped = mapClassFqn(ancFqn, ctx)
                            val bin = ctx.sdkContext.targetIndex?.resolveBinaryName(mapped)
                                ?: ctx.sdkContext.sourceIndex?.resolveBinaryName(mapped)
                            val m = bin?.let {
                                ctx.sdkContext.targetIndex?.findMethodByArity(it, expr.nameAsString, expr.arguments.size)?.firstOrNull()
                                    ?: ctx.sdkContext.sourceIndex?.findMethodByArity(it, expr.nameAsString, expr.arguments.size)?.firstOrNull()
                            }
                            if (m != null && m.returnType.startsWith("L") && m.returnType.endsWith(";")) {
                                return m.returnType.substring(1, m.returnType.length - 1).replace('/', '.').replace('$', '.')
                            }
                        }
                        cur = cur.parentNode.orElse(null)
                    }
                    return null
                }
                val ownerRaw = resolveExprType(scope, ctx)
                val owner = ownerRaw?.let { mapClassFqn(it, ctx) }
                if (owner != null) {
                    ctx.sourceMethodReturnTypes[ownerRaw to expr.nameAsString]?.let { return it }
                    val bin = ctx.sdkContext.targetIndex?.resolveBinaryName(owner)
                        ?: ctx.sdkContext.sourceIndex?.resolveBinaryName(owner)
                    val m = bin?.let {
                        ctx.sdkContext.targetIndex?.findMethodByArity(it, expr.nameAsString, expr.arguments.size)?.firstOrNull()
                            ?: ctx.sdkContext.sourceIndex?.findMethodByArity(it, expr.nameAsString, expr.arguments.size)?.firstOrNull()
                    }
                    if (m != null && m.returnType.startsWith("L") && m.returnType.endsWith(";")) {
                        return m.returnType.substring(1, m.returnType.length - 1).replace('/', '.').replace('$', '.')
                    }
                }
                null
            }
            else -> null
        }
    }

    fun mapClassFqn(fqn: String, ctx: FileRewriteContext): String {
        EXTRA_CLASS_RENAMES[fqn]?.let { return it.replace('$', '.') }
        if ('.' in fqn) {
            val innerBin = fqn.substringBeforeLast('.') + '$' + fqn.substringAfterLast('.')
            EXTRA_CLASS_RENAMES[innerBin]?.let { return it.replace('$', '.') }
        }
        val targetIndex = ctx.sdkContext.targetIndex
        if (targetIndex != null) {
            val bin = targetIndex.resolveBinaryName(fqn)
            if (bin != null) EXTRA_CLASS_RENAMES[bin]?.let { return it.replace('$', '.') }
        }
        return ctx.sdkContext.mappings.mapClassName(
            fqn,
            targetIndex,
            dotInner = true,
            catalogPrefixes = ctx.sdkContext.catalogPackagePrefixes,
        )
    }

    /** Run all semantic rewriters in dependency-safe order on a single CompilationUnit. */
    fun rewriteFile(ctx: FileRewriteContext) {
        rewriteTextComponents(ctx)
        Forge1182StructureRewriter.rewriteStructures(ctx)
        rewriteBiomeModifiers(ctx)
        rewriteRegistries(ctx)
        rewriteRecipeTypeDirectRegistration(ctx)
        rewriteEventsAndClientSetup(ctx)
        rewriteGlobalLootModifiers(ctx)
        rewriteRandomSource(ctx)
        rewriteMixinRandomSourceTargets(ctx)
        rewriteClientAndGameplayApis(ctx)
        rewriteJei9To11(ctx)
        rewriteAe211To12(ctx)
        rewriteKubeJs5To6(ctx)
        rewriteClassAndMemberMappings(ctx)
        isolateClientOnlyCode(ctx)
        finalizeImports(ctx)
    }

    // -------------------------------------------------------------------------
    // 1. Text Components & Chat APIs (1.18.2 -> 1.19.2)
    // -------------------------------------------------------------------------

    private fun isProvenMcComponentType(
        rawName: String,
        resolvedFqn: String?,
        node: com.github.javaparser.ast.Node,
        ctx: FileRewriteContext,
    ): Boolean {
        val fqn = resolvedFqn ?: resolveTypeNameAtNode(rawName, node, ctx)
        return fqn != null && fqn in COMPONENT_REMOVED_FQNS
    }

    private fun isProvenMcComponentExprType(
        rawType: String?,
        node: com.github.javaparser.ast.Node,
        ctx: FileRewriteContext,
    ): Boolean {
        if (rawType.isNullOrBlank()) return false
        val clean = rawType.substringBefore('<').trim()
        val fqn = if ('.' in clean) clean else resolveTypeNameAtNode(clean, node, ctx)
        if (fqn == null || '.' !in fqn) return false
        if (fqn in COMPONENT_REMOVED_FQNS ||
            fqn == "net.minecraft.network.chat.Component" ||
            fqn == "net.minecraft.network.chat.MutableComponent"
        ) {
            return true
        }
        val targetIndex = ctx.sdkContext.targetIndex
        if (targetIndex != null) {
            val mapped = mapClassFqn(fqn, ctx)
            val bin = targetIndex.resolveBinaryName(mapped)
            if (bin != null && targetIndex.isSubtype(bin, "net.minecraft.network.chat.Component")) {
                return true
            }
        }
        return isSubtypeInSource(fqn, "net.minecraft.network.chat.Component", ctx)
    }

    private fun findHelperHost(site: com.github.javaparser.ast.Node): TypeDeclaration<*>? {
        var cur: com.github.javaparser.ast.Node? = site.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ObjectCreationExpr && cur.anonymousClassBody.isPresent) {
                cur = cur.parentNode.orElse(null)
                continue
            }
            if (cur is ClassOrInterfaceDeclaration || cur is EnumDeclaration) {
                return cur as TypeDeclaration<*>
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun allocateUnusedMethodName(cu: CompilationUnit, baseName: String): String {
        val used = cu.findAll(MethodDeclaration::class.java).mapTo(HashSet()) { it.nameAsString }
        if (baseName !in used) return baseName
        var idx = 1
        while ("${baseName}_$idx" in used) idx++
        return "${baseName}_$idx"
    }

    private fun ensureComponentKeyHelper(site: com.github.javaparser.ast.Node, ctx: FileRewriteContext): String? {
        val host = findHelperHost(site) ?: return null
        ctx.componentKeyHelpers[host]?.let { return it }
        val helperName = allocateUnusedMethodName(ctx.cu, "_modporterComponentKey")
        val helper = StaticJavaParser.parseMethodDeclaration(
            """
            private static String $helperName(net.minecraft.network.chat.Component _component) {
                net.minecraft.network.chat.ComponentContents _contents = _component.getContents();
                return _contents instanceof net.minecraft.network.chat.contents.TranslatableContents
                    ? ((net.minecraft.network.chat.contents.TranslatableContents) _contents).getKey()
                    : _component.getString();
            }
            """.trimIndent()
        )
        host.addMember(helper)
        ctx.componentKeyHelpers[host] = helperName
        ctx.modified = true
        return helperName
    }

    private fun ensureCrystalGrowthHelper(site: com.github.javaparser.ast.Node, ctx: FileRewriteContext): String? {
        val host = findHelperHost(site) ?: return null
        ctx.crystalGrowthHelpers[host]?.let { return it }
        val helperName = allocateUnusedMethodName(ctx.cu, "_modporterCrystalGrowthTicks")
        val helper = StaticJavaParser.parseMethodDeclaration(
            """
            private static int $helperName(net.minecraft.world.item.ItemStack _stack) {
                return _stack.hasTag() ? _stack.getTag().getInt("progress") : 0;
            }
            """.trimIndent()
        )
        host.addMember(helper)
        ctx.crystalGrowthHelpers[host] = helperName
        ctx.modified = true
        return helperName
    }

    private fun rewriteTextComponents(ctx: FileRewriteContext) {
        val cu = ctx.cu

        // `TextComponent.EMPTY` -> `Component.empty()` (fully qualified when shadowed)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "EMPTY") {
                val scopeStr = fa.scope.toString()
                if ((scopeStr == "TextComponent" || scopeStr == "net.minecraft.network.chat.TextComponent") &&
                    isProvenMcComponentType(scopeStr, resolveTypeNameAtNode(scopeStr, fa, ctx), fa, ctx)
                ) {
                    val before = fa.toString()
                    val compRef = qualifyTypeRef("net.minecraft.network.chat.Component", fa, ctx, expressionContext = true)
                    val call = StaticJavaParser.parseExpression<Expression>("$compRef.empty()")
                    fa.replace(call)
                    ctx.record(ctx.lineOf(call), "Replace TextComponent.EMPTY with $compRef.empty()", before, call.toString(), RULE_TEXT_COMPONENTS)
                }
            }
        }

        // `TextComponent::new` / `TranslatableComponent::new` / `KeybindComponent::new` -> `Component::literal/translatable/keybind`
        for (mref in cu.findAll(MethodReferenceExpr::class.java).toList()) {
            if (mref.identifier != "new") continue
            val rawName = mref.scope.toString()
            val resolved = resolveTypeNameAtNode(rawName, mref, ctx)
            if (!isProvenMcComponentType(rawName, resolved, mref, ctx)) continue
            val factoryMethod = COMPONENT_SUBCLASS_CTORS[resolved ?: rawName]
                ?: COMPONENT_SUBCLASS_CTORS[rawName]
                ?: continue
            if (factoryMethod !in setOf("literal", "translatable", "keybind")) continue
            val before = mref.toString()
            val compRef = qualifyTypeRef("net.minecraft.network.chat.Component", mref, ctx, expressionContext = true)
            val replacement = StaticJavaParser.parseExpression<Expression>("$compRef::$factoryMethod")
            mref.replace(replacement)
            ctx.record(ctx.lineOf(replacement), "Replace $rawName::new with $compRef::$factoryMethod", before, replacement.toString(), RULE_TEXT_COMPONENTS)
        }

        // `new TextComponent(...)` / `new TranslatableComponent(...)` etc. -> `Component.literal/translatable/...(...)`
        // Process bottom-up (reversed pre-order) so nested Component constructors in arguments rewrite first.
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList().asReversed()) {
            val rawName = oce.type.nameWithScope
            val resolved = resolveTypeFqn(oce.type, ctx)
            if (!isProvenMcComponentType(rawName, resolved, oce, ctx)) continue
            val factoryMethod = COMPONENT_SUBCLASS_CTORS[resolved ?: rawName]
                ?: COMPONENT_SUBCLASS_CTORS[rawName]
                ?: continue
            if (oce.anonymousClassBody.isPresent) continue
            val before = oce.toString()
            val compRef = qualifyTypeRef("net.minecraft.network.chat.Component", oce, ctx, expressionContext = true)
            val compScopeExpr = StaticJavaParser.parseExpression<Expression>(compRef)
            val call = if (factoryMethod == "literal" && oce.arguments.size == 1 &&
                (oce.arguments[0] as? StringLiteralExpr)?.value?.isEmpty() == true
            ) {
                MethodCallExpr(compScopeExpr, "empty")
            } else {
                MethodCallExpr(compScopeExpr, factoryMethod, NodeList(oce.arguments.map { it.clone() }))
            }
            oce.replace(call)
            ctx.record(ctx.lineOf(call), "Replace $rawName constructor with $compRef.$factoryMethod", before, call.toString(), RULE_TEXT_COMPONENTS)
        }

        // `.getText()` / String-context `.getContents()` on a proven Minecraft Component/MutableComponent -> `.getString()`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            val isGetText = mc.nameAsString == "getText"
            val isStringGetContents = mc.nameAsString == "getContents" && run {
                val p = mc.parentNode.orElse(null)
                (p is VariableDeclarator && p.typeAsString == "String") ||
                    (p is ReturnStmt && mc.findAncestor(MethodDeclaration::class.java).map { it.typeAsString == "String" }.orElse(false)) ||
                    (p is com.github.javaparser.ast.expr.BinaryExpr && p.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) ||
                    (p is MethodCallExpr && p.nameAsString == "putString")
            }
            if (!isGetText && !isStringGetContents) continue
            val scope = mc.scope.orElse(null) ?: continue
            val t = resolveExprType(scope, ctx)
            if (isProvenMcComponentExprType(t, scope, ctx)) {
                val before = mc.toString()
                mc.setName("getString")
                ctx.record(ctx.lineOf(mc), "Replace Component#${if (isGetText) "getText" else "getContents"}() with getString()", before, mc.toString(), RULE_TEXT_COMPONENTS)
            }
        }

        // `translatableComponent.getKey()` -> single-evaluation helper calling `TranslatableContents#getKey()` (MC 1.19.2)
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getKey" || mc.arguments.isNotEmpty()) continue
            val scope = mc.scope.orElse(null)
            if (scope == null) {
                val enclosingCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val extendsRemovedComp = enclosingCls.extendedTypes.any { ext ->
                    isProvenMcComponentType(ext.nameWithScope, resolveTypeFqn(ext, ctx), ext, ctx)
                }
                if (extendsRemovedComp) {
                    ctx.errors += "${ctx.file}:${ctx.lineOf(mc)}: Cannot prove single-evaluation rewrite for unqualified getKey() on removed Minecraft component subclass ${enclosingCls.nameAsString}"
                }
                continue
            }
            if (scope is SuperExpr) {
                val enclosingCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val extendsRemovedComp = enclosingCls?.extendedTypes?.any { ext ->
                    isProvenMcComponentType(ext.nameWithScope, resolveTypeFqn(ext, ctx), ext, ctx)
                } == true
                if (extendsRemovedComp || isProvenMcComponentExprType(resolveExprType(scope, ctx), scope, ctx)) {
                    ctx.errors += "${ctx.file}:${ctx.lineOf(mc)}: Cannot prove single-evaluation rewrite for super.getKey() on removed Minecraft TranslatableComponent"
                }
                continue
            }
            val t = resolveExprType(scope, ctx)
            if (!isProvenMcComponentExprType(t, scope, ctx)) continue
            val helperName = ensureComponentKeyHelper(mc, ctx)
            if (helperName == null) {
                ctx.errors += "${ctx.file}:${ctx.lineOf(mc)}: Cannot prove single-evaluation rewrite for $mc: no enclosing type host for helper"
                continue
            }
            val before = mc.toString()
            val rep = MethodCallExpr(null, helperName, NodeList(scope.clone()))
            mc.replace(rep)
            ctx.record(ctx.lineOf(rep), "Replace removed TranslatableComponent#getKey() with single-evaluation helper $helperName", before, rep.toString(), RULE_TEXT_COMPONENTS)
        }

        // `Entity.sendMessage(comp, uuid)` / `ServerPlayer.sendMessage(comp, chatType, uuid)` -> `sendSystemMessage(comp)`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "sendMessage") continue
            val args = mc.arguments
            if (args.size != 2 && args.size != 3) continue
            val scope = mc.scope.orElse(null)
            val receiverFqn = if (scope != null) resolveExprType(scope, ctx) else null
            val targetIdx = ctx.sdkContext.targetIndex
            val isMcEntity = if (scope == null) {
                val enclosingCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                if (!isSubtypeOfSdk(enclosingCls, "net.minecraft.world.entity.Entity", ctx)) continue
                true
            } else {
                val resolvedIsEntity = receiverFqn != null && targetIdx != null &&
                    targetIdx.resolveBinaryName(mapClassFqn(receiverFqn, ctx))?.let {
                        targetIdx.isSubtype(it, "net.minecraft.world.entity.Entity")
                    } == true
                if (receiverFqn != null && !resolvedIsEntity) continue
                resolvedIsEntity
            }
            val secondArgText = args[1].toString()
            val lastArgText = args.last().toString()
            val looksLikeUuidCall = args.size == 2 && (
                "NIL_UUID" in secondArgText || "UUID" in secondArgText || "getUUID" in secondArgText ||
                    resolveExprType(args[1], ctx) == "java.util.UUID"
                )
            val looksLikeChatTypeCall = args.size == 3 && (
                "ChatType" in secondArgText || "UUID" in lastArgText || "NIL_UUID" in lastArgText ||
                    resolveExprType(args[2], ctx) == "java.util.UUID"
                )
            if (isMcEntity || looksLikeUuidCall || looksLikeChatTypeCall) {
                val before = mc.toString()
                val msgArg = args[0].clone()
                mc.setName("sendSystemMessage")
                mc.setArguments(NodeList(msgArg))
                ctx.record(ctx.lineOf(mc), "Replace Entity#sendMessage(..., UUID) with sendSystemMessage(Component)", before, mc.toString(), RULE_TEXT_COMPONENTS)
            }
        }

        // `class Foo extends BaseComponent` -> `class Foo implements Component` (MutableComponent ctor is package-private in 1.19.2)
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if (cls.isInterface) continue
            val baseExt = cls.extendedTypes.firstOrNull { ext ->
                val raw = ext.nameWithScope
                val fqn = resolveTypeFqn(ext, ctx)
                (ext.nameAsString == "BaseComponent" || raw.endsWith(".BaseComponent")) &&
                    isProvenMcComponentType(raw, fqn, ext, ctx)
            } ?: continue
            val before = "${cls.nameAsString} extends $baseExt"
            cls.extendedTypes.remove(baseExt)
            val compRef = qualifyTypeRef("net.minecraft.network.chat.Component", cls, ctx, expressionContext = false)
            if (cls.implementedTypes.none { it.nameAsString == compRef || it.nameWithScope == "net.minecraft.network.chat.Component" }) {
                cls.addImplementedType(compRef)
            }
            if (cls.methods.none { it.nameAsString == "getStyle" && it.parameters.isEmpty() }) {
                if (cls.fields.none { fd -> fd.variables.any { it.nameAsString == "_modporterStyle" } }) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("private net.minecraft.network.chat.Style _modporterStyle = net.minecraft.network.chat.Style.EMPTY;"))
                }
                cls.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.network.chat.Style getStyle() { return this._modporterStyle; }"))
            }
            if (cls.methods.none { it.nameAsString == "getSiblings" && it.parameters.isEmpty() }) {
                if (cls.fields.none { fd -> fd.variables.any { it.nameAsString == "_modporterSiblings" } }) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("private final java.util.List<net.minecraft.network.chat.Component> _modporterSiblings = new java.util.ArrayList<>();"))
                }
                cls.addMember(StaticJavaParser.parseMethodDeclaration("@Override public java.util.List<net.minecraft.network.chat.Component> getSiblings() { return this._modporterSiblings; }"))
            }
            if (cls.methods.none { it.nameAsString == "getContents" && it.parameters.isEmpty() }) {
                cls.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.network.chat.ComponentContents getContents() { return net.minecraft.network.chat.ComponentContents.EMPTY; }"))
            }
            if (cls.methods.none { it.nameAsString == "getVisualOrderText" && it.parameters.isEmpty() }) {
                cls.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.util.FormattedCharSequence getVisualOrderText() { net.minecraft.network.chat.Component _c = this.plainCopy(); return _c == this ? net.minecraft.util.FormattedCharSequence.EMPTY : _c.getVisualOrderText(); }"))
            }
            ctx.record(ctx.lineOf(cls), "Convert BaseComponent subclass to implement Component (MutableComponent ctor is package-private in 1.19.2)", before, "${cls.nameAsString} implements $compRef", RULE_TEXT_COMPONENTS)
        }

        // Replace removed Component class type references -> `MutableComponent` (fully qualified when shadowed)
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val raw = cit.nameWithScope
            val fqn = resolveTypeFqn(cit, ctx)
            if (isProvenMcComponentType(raw, fqn, cit, ctx)) {
                val before = cit.toString()
                val mutRef = qualifyTypeRef("net.minecraft.network.chat.MutableComponent", cit, ctx, expressionContext = false)
                if ('.' in mutRef) {
                    val replacement = StaticJavaParser.parseClassOrInterfaceType(mutRef)
                    cit.typeArguments.ifPresent { replacement.setTypeArguments(NodeList(it.map { a -> a.clone() })) }
                    cit.replace(replacement)
                    ctx.record(ctx.lineOf(replacement), "Update removed component type $before to $mutRef", before, replacement.toString(), RULE_TEXT_COMPONENTS)
                } else {
                    cit.removeScope()
                    cit.setName(mutRef)
                    ctx.record(ctx.lineOf(cit), "Update removed component type $before to $mutRef", before, cit.toString(), RULE_TEXT_COMPONENTS)
                }
            }
        }

        for (fqn in COMPONENT_REMOVED_FQNS) {
            ctx.removeImport(fqn)
        }
    }

    // -------------------------------------------------------------------------
    // 2. Random -> RandomSource (1.18.2 -> 1.19.2)
    // -------------------------------------------------------------------------

    private fun collectSdkSuperBins(
        cls: ClassOrInterfaceDeclaration,
        ctx: FileRewriteContext,
        targetIndex: Forge1182SdkIndex,
    ): Set<String> {
        val sdkBins = linkedSetOf<String>()
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque<String>()

        fun enqueueParents(fqn: String) {
            ctx.sourceHierarchy[fqn]?.forEach { queue.addLast(it) }
            val simple = fqn.substringAfterLast('.')
            if (fqn !in ctx.sourceHierarchy) {
                ctx.sourceHierarchy.keys.firstOrNull { it.endsWith(".$simple") }?.let { key ->
                    ctx.sourceHierarchy[key]?.forEach { queue.addLast(it) }
                }
            }
        }

        for (t in cls.extendedTypes + cls.implementedTypes) {
            resolveTypeFqn(t, ctx)?.let { queue.addLast(it) }
        }
        enqueueParents(typeFqn(ctx.cu, cls))

        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            val mapped = mapClassFqn(cur, ctx)
            val bin = targetIndex.resolveBinaryName(mapped)
            if (bin != null) {
                sdkBins += bin
            }
            enqueueParents(cur)
        }
        return sdkBins
    }

    private fun isSubtypeOfSdk(
        cls: ClassOrInterfaceDeclaration,
        sdkTargetFqn: String,
        ctx: FileRewriteContext,
    ): Boolean {
        val targetIndex = ctx.sdkContext.targetIndex ?: return false
        return collectSdkSuperBins(cls, ctx, targetIndex).any { bin ->
            targetIndex.isSubtype(bin, sdkTargetFqn)
        }
    }

    private fun rewriteMixinRandomSourceTargets(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val targetRegex = Regex("""^L([A-Za-z0-9_$/]+);([A-Za-z0-9_<>]+)(\([^)]*\).*)$""")
        for (ann in ctx.cu.findAll(com.github.javaparser.ast.expr.NormalAnnotationExpr::class.java)) {
            val annName = ann.nameAsString
            if (annName != "At" && annName != "org.spongepowered.asm.mixin.injection.At") continue
            for (pair in ann.pairs) {
                if (pair.nameAsString != "target") continue
                val strLit = pair.value as? StringLiteralExpr ?: continue
                val raw = strLit.value
                if ("Ljava/util/Random;" !in raw) continue
                val m = targetRegex.matchEntire(raw) ?: continue
                val ownerInternal = m.groupValues[1]
                val methodName = m.groupValues[2]
                val desc = m.groupValues[3]
                val ownerBin = ownerInternal.replace('/', '.')
                val oldParams = desc.substring(0, desc.indexOf(')') + 1)
                if (targetIndex.findMethod(ownerBin, methodName, oldParams) != null) continue
                val newDesc = desc.replace("Ljava/util/Random;", "Lnet/minecraft/util/RandomSource;")
                val newParams = newDesc.substring(0, newDesc.indexOf(')') + 1)
                if (targetIndex.findMethod(ownerBin, methodName, newParams) == null) continue
                val updated = "L$ownerInternal;$methodName$newDesc"
                strLit.setString(updated)
                ctx.record(ctx.lineOf(strLit), "Update Mixin @At target descriptor Random -> RandomSource", raw, updated, RULE_RANDOM_SOURCE)
            }
        }
    }

    private fun rewriteRandomSource(ctx: FileRewriteContext) {
        val cu = ctx.cu
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val convertVarNames = linkedSetOf<String>()

        // 2a. Overridden methods on Minecraft/Forge subtypes & cross-file RandomSource call targets
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsFqn = typeFqn(cu, cls)
            val parentNames = collectSdkSuperBins(cls, ctx, targetIndex)
            for (method in cls.methods) {
                val randParams = method.parameters.withIndex().filter { (_, p) ->
                    isJavaUtilRandomType(p.type, ctx)
                }
                if (randParams.isEmpty()) continue
                val arity = method.parameters.size
                val matchingParentMethods = if (parentNames.isEmpty()) emptyList() else parentNames.flatMap { owner ->
                    targetIndex.findMethodByArity(owner, method.nameAsString, arity)
                }
                for ((idx, param) in randParams) {
                    val takesRandomSource = matchingParentMethods.any { m ->
                        descriptorParamAt(m.desc, idx) == "Lnet/minecraft/util/RandomSource;"
                    } || Triple(clsFqn, method.nameAsString to arity, idx) in ctx.projectRandomSourceMethods
                    if (takesRandomSource) {
                        val before = param.toString()
                        param.setType("RandomSource")
                        convertVarNames += param.nameAsString
                        ctx.promotedRandomSourceMethods += Triple(clsFqn, method.nameAsString to arity, idx)
                        ctx.addImport("net.minecraft.util.RandomSource")
                        ctx.record(
                            ctx.lineOf(param),
                            "Update parameter '${param.nameAsString}' from Random to RandomSource in ${method.nameAsString}",
                            before,
                            param.toString(),
                            RULE_RANDOM_SOURCE,
                        )
                    }
                }
            }
        }

        // Fixed-point propagation across locals, fields, SDK calls, and same-CU helpers/constructors
        repeat(4) {
            var progressed = false

            // 2b. Track locals/fields/params initialized from RandomSource expressions
            for (vd in cu.findAll(VariableDeclarator::class.java)) {
                if (!isJavaUtilRandomType(vd.type, ctx)) continue
                val initExpr = vd.initializer.orElse(null)
                if (vd.nameAsString in convertVarNames || (initExpr != null && isRandomSourceValueExpr(initExpr, convertVarNames, ctx))) {
                    convertVarDeclaratorToRandomSource(vd, ctx)
                    if (convertVarNames.add(vd.nameAsString)) progressed = true
                }
            }

            // 2c. Method & constructor arguments where 1.19.2 target takes RandomSource
            val methodsTakingRandomSource = findRandomSourceArgPositions(cu, ctx, targetIndex)
            for ((callNode, argIdx) in methodsTakingRandomSource) {
                val args = when (callNode) {
                    is MethodCallExpr -> callNode.arguments
                    is ObjectCreationExpr -> callNode.arguments
                    else -> continue
                }
                if (argIdx !in args.indices) continue
                val arg = args[argIdx]
                when (arg) {
                    is ObjectCreationExpr -> {
                        if (isJavaUtilRandomType(arg.type, ctx) && arg.anonymousClassBody.isEmpty) {
                            val before = arg.toString()
                            val replacement = MethodCallExpr(NameExpr("RandomSource"), "create", NodeList(arg.arguments.map { it.clone() }))
                            arg.replace(replacement)
                            ctx.addImport("net.minecraft.util.RandomSource")
                            ctx.record(ctx.lineOf(replacement), "Replace new Random(...) with RandomSource.create(...)", before, replacement.toString(), RULE_RANDOM_SOURCE)
                            progressed = true
                        }
                    }
                    is NameExpr -> if (convertVarNames.add(arg.nameAsString)) progressed = true
                    is FieldAccessExpr -> {
                        val fType = resolveExprType(arg, ctx)
                        if (fType == "java.util.Random") {
                            val before = arg.toString()
                            val replacement = StaticJavaParser.parseExpression<Expression>("RandomSource.create($arg.nextLong())")
                            arg.replace(replacement)
                            ctx.addImport("net.minecraft.util.RandomSource")
                            ctx.record(ctx.lineOf(replacement), "Wrap external java.util.Random with RandomSource.create(rand.nextLong())", before, replacement.toString(), RULE_RANDOM_SOURCE)
                            progressed = true
                        }
                    }
                }
            }

            val localMethodsByName = cu.findAll(MethodDeclaration::class.java).groupBy { it.nameAsString }
            val localCtorsByClass = cu.findAll(com.github.javaparser.ast.body.ConstructorDeclaration::class.java)
                .groupBy { it.nameAsString }

            for (md in cu.findAll(MethodDeclaration::class.java)) {
                val body = md.body.orElse(null) ?: continue
                val usedAsRs = body.findAll(NameExpr::class.java).mapTo(HashSet()) { ne ->
                    val p = ne.parentNode.orElse(null)
                    if (ne.nameAsString in convertVarNames) ne.nameAsString
                    else if (p is CastExpr && (p.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(it, ctx) } == "net.minecraft.world.level.levelgen.WorldgenRandom") ne.nameAsString
                    else ""
                }
                for ((idx, p) in md.parameters.withIndex()) {
                    if (isJavaUtilRandomType(p.type, ctx) && p.nameAsString in usedAsRs) {
                        val before = p.toString()
                        val rsRef = qualifyTypeRef("net.minecraft.util.RandomSource", p, ctx, expressionContext = false)
                        p.setType(rsRef)
                        convertVarNames += p.nameAsString
                        md.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { owner ->
                            ctx.promotedRandomSourceMethods += Triple(typeFqn(cu, owner), md.nameAsString to md.parameters.size, idx)
                        }
                        ctx.record(ctx.lineOf(p), "Propagate RandomSource to helper parameter '${p.nameAsString}' in ${md.nameAsString}", before, p.toString(), RULE_RANDOM_SOURCE)
                        progressed = true
                    }
                }
            }
            for (ctor in cu.findAll(com.github.javaparser.ast.body.ConstructorDeclaration::class.java)) {
                val body = ctor.body
                val usedAsRs = body.findAll(NameExpr::class.java).mapTo(HashSet()) { ne ->
                    val p = ne.parentNode.orElse(null)
                    if (ne.nameAsString in convertVarNames) ne.nameAsString
                    else if (p is CastExpr && (p.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(it, ctx) } == "net.minecraft.world.level.levelgen.WorldgenRandom") ne.nameAsString
                    else ""
                }
                for (p in ctor.parameters) {
                    if (isJavaUtilRandomType(p.type, ctx) && p.nameAsString in usedAsRs) {
                        val before = p.toString()
                        val rsRef = qualifyTypeRef("net.minecraft.util.RandomSource", p, ctx, expressionContext = false)
                        p.setType(rsRef)
                        convertVarNames += p.nameAsString
                        ctx.record(ctx.lineOf(p), "Propagate RandomSource to constructor parameter '${p.nameAsString}' in ${ctor.nameAsString}", before, p.toString(), RULE_RANDOM_SOURCE)
                        progressed = true
                    }
                }
            }

            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val targets = localMethodsByName[mc.nameAsString]?.filter { it.parameters.size == mc.arguments.size } ?: continue
                for (target in targets) {
                    for (i in mc.arguments.indices) {
                        val p = target.parameters[i]
                        val arg = mc.arguments[i]
                        if (isJavaUtilRandomType(p.type, ctx) && isRandomSourceValueExpr(arg, convertVarNames, ctx)) {
                            val before = p.toString()
                            val rsRef = qualifyTypeRef("net.minecraft.util.RandomSource", p, ctx, expressionContext = false)
                            p.setType(rsRef)
                            convertVarNames += p.nameAsString
                            target.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { owner ->
                                ctx.promotedRandomSourceMethods += Triple(typeFqn(cu, owner), target.nameAsString to target.parameters.size, i)
                            }
                            ctx.record(ctx.lineOf(p), "Upgrade helper parameter '${p.nameAsString}' to RandomSource from call site", before, p.toString(), RULE_RANDOM_SOURCE)
                            progressed = true
                        } else if ((p.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(it, ctx) } in MC_RANDOM_SOURCE_FQNS && arg is NameExpr) {
                            if (convertVarNames.add(arg.nameAsString)) progressed = true
                        }
                    }
                }
            }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val ctors = localCtorsByClass[oce.type.nameAsString]?.filter { it.parameters.size == oce.arguments.size } ?: continue
                for (ctor in ctors) {
                    for (i in oce.arguments.indices) {
                        val p = ctor.parameters[i]
                        val arg = oce.arguments[i]
                        if (isJavaUtilRandomType(p.type, ctx) && isRandomSourceValueExpr(arg, convertVarNames, ctx)) {
                            val before = p.toString()
                            val rsRef = qualifyTypeRef("net.minecraft.util.RandomSource", p, ctx, expressionContext = false)
                            p.setType(rsRef)
                            convertVarNames += p.nameAsString
                            ctx.record(ctx.lineOf(p), "Upgrade constructor parameter '${p.nameAsString}' to RandomSource from instantiation", before, p.toString(), RULE_RANDOM_SOURCE)
                            progressed = true
                        } else if ((p.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(it, ctx) } in MC_RANDOM_SOURCE_FQNS && arg is NameExpr) {
                            if (convertVarNames.add(arg.nameAsString)) progressed = true
                        }
                    }
                }
            }

            if (!progressed) return@repeat
        }
    }

    private fun isRandomSourceValueExpr(
        expr: Expression,
        convertVarNames: Set<String>,
        ctx: FileRewriteContext,
    ): Boolean {
        if (expr is NameExpr && expr.nameAsString in convertVarNames) return true
        if (expressionReturnsRandomSource(expr, ctx)) return true
        val resolvedRaw = resolveExprType(expr, ctx)?.substringBefore('<')?.trim()
        if (resolvedRaw != null) {
            val resolvedType = if ('.' in resolvedRaw) resolvedRaw else resolveTypeNameAtNode(resolvedRaw, expr, ctx)
            if (resolvedType in MC_RANDOM_SOURCE_FQNS) {
                return true
            }
            if (resolvedType != null) {
                val targetIdx = ctx.sdkContext.targetIndex
                val bin = targetIdx?.resolveBinaryName(mapClassFqn(resolvedType, ctx))
                if (bin != null && targetIdx.isSubtype(bin, "net.minecraft.util.RandomSource")) {
                    return true
                }
            }
        }
        if (expr is MethodCallExpr && expr.nameAsString == "getRandom" && expr.arguments.isEmpty()) {
            val scType = expr.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
            if (scType != null) {
                val mapped = mapClassFqn(scType, ctx)
                val targetIdx = ctx.sdkContext.targetIndex
                val bin = targetIdx?.resolveBinaryName(mapped)
                val isMcRandomOwner = bin != null && (
                    targetIdx.isSubtype(bin, "net.minecraft.world.entity.Entity") ||
                        targetIdx.isSubtype(bin, "net.minecraft.world.level.Level") ||
                        targetIdx.isSubtype(bin, "net.minecraft.world.level.LevelAccessor")
                    ) || isSubtypeInSource(scType, "net.minecraft.world.entity.Entity", ctx) ||
                    isSubtypeInSource(scType, "net.minecraft.world.level.Level", ctx) ||
                    isSubtypeInSource(scType, "net.minecraft.world.level.LevelAccessor", ctx)
                if (isMcRandomOwner) return true
            }
        }
        return false
    }

    private fun isSubtypeInSource(fqn: String, target: String, ctx: FileRewriteContext): Boolean {
        val targetIdx = ctx.sdkContext.targetIndex
        val seen = linkedSetOf<String>()
        val queue = ArrayDeque<String>()
        queue += fqn
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            if (cur == target) return true
            val bin = targetIdx?.resolveBinaryName(mapClassFqn(cur, ctx))
            if (bin != null && targetIdx.isSubtype(bin, target)) return true
            ctx.sourceHierarchy[cur]?.forEach { queue += it }
        }
        return false
    }

    fun rewritePromotedRandomSourceCallSites(ctx: FileRewriteContext): Boolean {
        val cu = ctx.cu
        val promoted = ctx.promotedRandomSourceMethods
        if (promoted.isEmpty()) return false
        var changed = false
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isEmpty()) continue
            val sc = mc.scope.orElse(null) ?: continue
            val ownerRaw = when (sc) {
                is NameExpr -> ctx.impMap[sc.nameAsString]
                    ?: ctx.sourceClassFqns.firstOrNull { it.endsWith(".${sc.nameAsString}") }
                    ?: resolveExprType(sc, ctx)
                else -> resolveExprType(sc, ctx)
            }?.substringBefore('<') ?: continue
            val arity = mc.arguments.size
            for (idx in mc.arguments.indices) {
                if (Triple(ownerRaw, mc.nameAsString to arity, idx) !in promoted) continue
                val arg = mc.arguments[idx]
                if (arg is ObjectCreationExpr && isJavaUtilRandomType(arg.type, ctx) && arg.anonymousClassBody.isEmpty) {
                    val before = arg.toString()
                    val replacement = MethodCallExpr(NameExpr("RandomSource"), "create", NodeList(arg.arguments.map { it.clone() }))
                    arg.replace(replacement)
                    ctx.addImport("net.minecraft.util.RandomSource")
                    ctx.record(ctx.lineOf(replacement), "Replace new Random(...) with RandomSource.create(...) for promoted RandomSource parameter", before, replacement.toString(), RULE_RANDOM_SOURCE)
                    changed = true
                } else {
                    val argType = resolveExprType(arg, ctx)?.substringBefore('<')
                    if (argType == "java.util.Random") {
                        val before = arg.toString()
                        val replacement = StaticJavaParser.parseExpression<Expression>("RandomSource.create($arg.nextLong())")
                        arg.replace(replacement)
                        ctx.addImport("net.minecraft.util.RandomSource")
                        ctx.record(ctx.lineOf(replacement), "Wrap java.util.Random with RandomSource.create(...nextLong()) for promoted RandomSource parameter", before, replacement.toString(), RULE_RANDOM_SOURCE)
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun convertVarDeclaratorToRandomSource(vd: VariableDeclarator, ctx: FileRewriteContext) {
        val parent = vd.parentNode.orElse(null)
        val before = vd.toString()
        val initExpr = vd.initializer.orElse(null)
        if (initExpr is ObjectCreationExpr && isJavaUtilRandomType(initExpr.type, ctx) && initExpr.anonymousClassBody.isEmpty) {
            val createCall = MethodCallExpr(NameExpr("RandomSource"), "create", NodeList(initExpr.arguments.map { it.clone() }))
            vd.setInitializer(createCall)
        }
        when (parent) {
            is FieldDeclaration -> {
                if (parent.variables.size == 1) {
                    parent.variables[0].setType("RandomSource")
                } else {
                    vd.setType("RandomSource")
                }
            }
            else -> vd.setType("RandomSource")
        }
        ctx.addImport("net.minecraft.util.RandomSource")
        ctx.record(ctx.lineOf(vd), "Convert Random variable/field '${vd.nameAsString}' to RandomSource", before, vd.toString(), RULE_RANDOM_SOURCE)
    }

    private fun isJavaUtilRandomType(type: Type, ctx: FileRewriteContext): Boolean {
        val cit = type as? ClassOrInterfaceType ?: return false
        val name = cit.nameWithScope
        if (name == "java.util.Random") return true
        if (name == "Random") {
            val resolved = resolveTypeFqn(cit, ctx)
            if (resolved != null) return resolved == "java.util.Random"
            if (ctx.impMap["Random"] == "java.util.Random") return true
            val hasJavaUtilWildcard = ctx.cu.imports.any { it.isAsterisk && !it.isStatic && it.nameAsString == "java.util" }
            if (!hasJavaUtilWildcard) return false
            val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")
            if (pkg.isNotEmpty() && "$pkg.Random" in ctx.sourceClassFqns) return false
            if (ctx.cu.findAll(TypeDeclaration::class.java).any { it.nameAsString == "Random" }) return false
            return true
        }
        return false
    }

    private fun expressionReturnsRandomSource(expr: Expression, ctx: FileRewriteContext): Boolean {
        if (expr is MethodCallExpr && expr.nameAsString == "getRandom" && expr.arguments.isEmpty()) {
            val scopeFqn = expr.scope.orElse(null)?.let { resolveExprType(it, ctx) } ?: return true
            val mapped = mapClassFqn(scopeFqn, ctx)
            return "$mapped#getRandom" in RANDOM_SOURCE_ACCESSORS ||
                mapped.startsWith("net.minecraft.")
        }
        if (expr is FieldAccessExpr && expr.nameAsString == "random") {
            val scopeFqn = resolveExprType(expr.scope, ctx)
            return scopeFqn?.startsWith("net.minecraft.") == true
        }
        return false
    }

    private fun findRandomSourceArgPositions(
        cu: CompilationUnit,
        ctx: FileRewriteContext,
        targetIndex: Forge1182SdkIndex,
    ): List<Pair<Expression, Int>> {
        val out = mutableListOf<Pair<Expression, Int>>()
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            if (mc.arguments.isEmpty()) continue
            val ownerRaw = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                ?: mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                    cls.extendedTypes.firstOrNull()?.let { resolveTypeFqn(it, ctx) }
                }
                ?: continue
            val mapped = mapClassFqn(ownerRaw, ctx)
            val bin = targetIndex.resolveBinaryName(mapped) ?: continue
            val candidates = targetIndex.findMethodByArity(bin, mc.nameAsString, mc.arguments.size)
            for (i in mc.arguments.indices) {
                if (candidates.any { descriptorParamAt(it.desc, i) == "Lnet/minecraft/util/RandomSource;" }) {
                    out += mc to i
                }
            }
        }
        for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
            if (oce.arguments.isEmpty()) continue
            val fqn = resolveTypeFqn(oce.type, ctx)?.let { mapClassFqn(it, ctx) } ?: continue
            val bin = targetIndex.resolveBinaryName(fqn) ?: continue
            val ctors = targetIndex.constructors(bin).filter { it.arity == oce.arguments.size }
            for (i in oce.arguments.indices) {
                if (ctors.any { descriptorParamAt(it.desc, i) == "Lnet/minecraft/util/RandomSource;" }) {
                    out += oce to i
                }
            }
        }
        return out
    }

    private fun descriptorParamAt(desc: String, index: Int): String? {
        val params = parseDescriptorParams(desc)
        return params.getOrNull(index)
    }

    private fun parseGenericSigParams(sig: String): List<String> {
        val start = sig.indexOf('(')
        val end = sig.indexOf(')')
        if (start < 0 || end <= start) return emptyList()
        val params = mutableListOf<String>()
        var i = start + 1
        while (i < end) {
            val s = i
            while (i < end && sig[i] == '[') i++
            if (sig[i] == 'L') {
                var depth = 0
                i++
                while (i < end) {
                    val ch = sig[i]
                    if (ch == '<') depth++
                    else if (ch == '>') depth--
                    else if (ch == ';' && depth == 0) {
                        i++
                        break
                    }
                    i++
                }
            } else {
                i++
            }
            params += sig.substring(s, i)
        }
        return params
    }

    private fun parseDescriptorParams(desc: String): List<String> {
        val end = desc.indexOf(')')
        if (!desc.startsWith("(") || end < 0) return emptyList()
        val out = mutableListOf<String>()
        var i = 1
        while (i < end) {
            val start = i
            while (i < end && desc[i] == '[') i++
            if (i < end && desc[i] == 'L') {
                val semi = desc.indexOf(';', i)
                i = if (semi >= 0) semi + 1 else end
            } else {
                i++
            }
            out += desc.substring(start, i)
        }
        return out
    }

    // -------------------------------------------------------------------------
    // 3. Registries, ForgeRegistryEntry Removal & RegisterEvent (1.18.2 -> 1.19.2)
    // -------------------------------------------------------------------------

    private fun rewriteRegistries(ctx: FileRewriteContext) {
        val cu = ctx.cu

        // 3a. Remove `extends ForgeRegistryEntry<...>` and `implements IForgeRegistryEntry<...>`
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val removedExt = cls.extendedTypes.filter { t ->
                val n = t.nameWithScope.substringBefore('<')
                n == "ForgeRegistryEntry" || n.endsWith(".ForgeRegistryEntry") ||
                    (cls.isInterface && (n == "IForgeRegistryEntry" || n.endsWith(".IForgeRegistryEntry")))
            }
            var removedForgeRegistryEntry = false
            var removedInterfaceRegistryEntry = false
            for (ext in removedExt) {
                val n = ext.nameWithScope.substringBefore('<')
                val isIForge = n == "IForgeRegistryEntry" || n.endsWith(".IForgeRegistryEntry")
                val before = cls.nameAsString + " extends " + ext
                cls.extendedTypes.remove(ext)
                if (isIForge) {
                    removedInterfaceRegistryEntry = true
                    ctx.record(ctx.lineOf(cls), "Remove IForgeRegistryEntry superinterface (removed in Forge 1.19)", before, cls.nameAsString, RULE_REGISTRIES)
                } else {
                    removedForgeRegistryEntry = true
                    ctx.record(ctx.lineOf(cls), "Remove ForgeRegistryEntry superclass (removed in Forge 1.19)", before, cls.nameAsString, RULE_REGISTRIES)
                }
            }
            val clsFqn = typeFqn(cu, cls)
            if (removedForgeRegistryEntry) {
                val regInfo = ctx.customRegistries[clsFqn]
                if (regInfo != null && cls.methods.none { it.nameAsString == "getRegistryName" && it.parameters.isEmpty() }) {
                    val bodyStmt = when {
                        regInfo.supplierField != null -> {
                            if (regInfo.ownerClassFqn != clsFqn) ctx.addImport(regInfo.ownerClassFqn)
                            "return ${regInfo.ownerSimpleName}.${regInfo.supplierField}.get().getKey(this);"
                        }
                        regInfo.registryNameField != null -> {
                            ctx.addImport("net.minecraftforge.registries.RegistryManager")
                            if (regInfo.ownerClassFqn != clsFqn) ctx.addImport(regInfo.ownerClassFqn)
                            "return RegistryManager.ACTIVE.<${cls.nameAsString}>getRegistry(${regInfo.ownerSimpleName}.${regInfo.registryNameField}).getKey(this);"
                        }
                        regInfo.registryNameLiteral != null -> {
                            ctx.addImport("net.minecraftforge.registries.RegistryManager")
                            "return RegistryManager.ACTIVE.<${cls.nameAsString}>getRegistry(${regInfo.registryNameLiteral}).getKey(this);"
                        }
                        else -> null
                    }
                    if (bodyStmt != null) {
                        val methodDecl = StaticJavaParser.parseBodyDeclaration(
                            "public net.minecraft.resources.ResourceLocation getRegistryName() { $bodyStmt }"
                        )
                        cls.addMember(methodDecl)
                        ctx.record(ctx.lineOf(cls), "Generate Forge 1.19 getRegistryName() backed by custom registry for ${cls.nameAsString}", "extends ForgeRegistryEntry", "getRegistryName()", RULE_REGISTRIES)
                    }
                }
            }
            if (removedInterfaceRegistryEntry) {
                for (member in cls.methods) {
                    if (member.nameAsString in setOf("setRegistryName", "getRegistryName", "getRegistryType")) {
                        val overrideAnn = member.annotations.firstOrNull { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                        if (overrideAnn != null) {
                            val before = member.nameAsString
                            overrideAnn.remove()
                            ctx.record(ctx.lineOf(member), "Remove @Override on $before after removing IForgeRegistryEntry superinterface", "@Override $before", before, RULE_REGISTRIES)
                        }
                    }
                }
                if (clsFqn in ctx.customRegistryInterfacesWithImplGetName &&
                    cls.methods.none { it.nameAsString == "getRegistryName" && it.parameters.isEmpty() }
                ) {
                    val ifaceMethod = StaticJavaParser.parseBodyDeclaration(
                        "net.minecraft.resources.ResourceLocation getRegistryName();"
                    )
                    cls.addMember(ifaceMethod)
                    ctx.record(ctx.lineOf(cls), "Retain getRegistryName() contract on custom registry interface ${cls.nameAsString}", "extends IForgeRegistryEntry", "getRegistryName();", RULE_REGISTRIES)
                }
            }
            val removedImpl = cls.implementedTypes.filter { t ->
                val n = t.nameWithScope.substringBefore('<')
                n == "IForgeRegistryEntry" || n.endsWith(".IForgeRegistryEntry")
            }
            for (impl in removedImpl) {
                val before = cls.nameAsString + " implements " + impl
                cls.implementedTypes.remove(impl)
                ctx.record(ctx.lineOf(cls), "Remove IForgeRegistryEntry superinterface (removed in Forge 1.19)", before, cls.nameAsString, RULE_REGISTRIES)
            }
        }
        val strippedEntryTypeParams = mutableListOf<Pair<com.github.javaparser.ast.Node, String>>()
        for (tp in cu.findAll(TypeParameter::class.java)) {
            val removedBounds = tp.typeBound.filter { b ->
                val n = b.nameWithScope.substringBefore('<')
                n == "IForgeRegistryEntry" || n.endsWith(".IForgeRegistryEntry") ||
                    n == "ForgeRegistryEntry" || n.endsWith(".ForgeRegistryEntry")
            }
            for (bound in removedBounds) {
                val before = tp.toString()
                tp.typeBound.remove(bound)
                tp.parentNode.orElse(null)?.let { owner ->
                    if (owner is MethodDeclaration || owner is ClassOrInterfaceDeclaration) {
                        strippedEntryTypeParams += owner to tp.nameAsString
                    }
                }
                ctx.record(ctx.lineOf(tp), "Remove IForgeRegistryEntry type parameter bound (removed in Forge 1.19)", before, tp.toString(), RULE_REGISTRIES)
            }
        }
        ctx.removeImport("net.minecraftforge.registries.ForgeRegistryEntry")
        ctx.removeImport("net.minecraftforge.registries.IForgeRegistryEntry")
        ctx.removeImport("net.minecraft.tags.Tag")

        // 3a-ii. Rewrite single-parameter IForgeRegistryEntry<?> helper methods whose body only
        // reads `<param>.getRegistryName()` when all local call sites prove ItemLike ownership.
        rewriteRegistryEntryNameHelpers(cu, ctx)

        // 3a-iii. Rewrite generic expressions whose type parameter dropped IForgeRegistryEntry
        // (`entry.getRegistryName()`, `RegistryManager.ACTIVE.getRegistry(entry.getRegistryType())`)
        // using zero-reflection instanceof dispatch helpers emitted on the outermost class.
        if (strippedEntryTypeParams.isNotEmpty()) {
            rewriteStrippedEntryTypeParamCalls(cu, strippedEntryTypeParams, ctx)
        }

        // 3a-iv. Rewrite Registrate AbstractBuilder 5-arg `super(..., <Type>.class)` to `ForgeRegistries.Keys.<KEY>`
        rewriteRegistrateAbstractBuilderSuper(cu, ctx)

        // 3b. Extract `.setRegistryName(...)` on variables/fields before rewriting `register(...)`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "setRegistryName") continue
            val keyExpr = buildRegistryKeyExpr(mc.arguments, ctx) ?: continue
            val scope = mc.scope.orElse(null)
            when (scope) {
                is NameExpr -> ctx.extractedRegistryKeys[scope.nameAsString] = keyExpr
                is FieldAccessExpr -> ctx.extractedRegistryKeys[scope.nameAsString] = keyExpr
            }
            // If part of a variable declarator / return / cast / assign: `(T) new Foo().setRegistryName("bar")`
            val parentNode = mc.parentNode.orElse(null)
            val assignInsideCall = parentNode is AssignExpr && parentNode.parentNode.orElse(null) is MethodCallExpr
            if (scope != null && !assignInsideCall &&
                (parentNode is VariableDeclarator || parentNode is ReturnStmt || parentNode is CastExpr || parentNode is AssignExpr)
            ) {
                val before = mc.toString()
                if (parentNode is VariableDeclarator) {
                    ctx.extractedRegistryKeys[parentNode.nameAsString] = keyExpr
                } else if (parentNode is AssignExpr) {
                    val target = parentNode.target
                    if (target is NameExpr) ctx.extractedRegistryKeys[target.nameAsString] = keyExpr
                    else if (target is FieldAccessExpr) ctx.extractedRegistryKeys[target.nameAsString] = keyExpr
                }
                mc.replace(scope.clone())
                ctx.record(ctx.lineOf(parentNode), "Strip .setRegistryName for RegisterEvent", before, scope.toString(), RULE_REGISTRIES)
            } else if (parentNode is ExpressionStmt && scope != null && scope !is ObjectCreationExpr) {
                val stmt = parentNode
                val before = stmt.toString()
                stmt.remove()
                ctx.record(ctx.lineOf(mc), "Remove standalone .setRegistryName statement", before, "", RULE_REGISTRIES)
            }
        }

        // 3c. Rewrite `modBus.addGenericListener(Item.class, this::registerFn)` -> `modBus.addListener(this::registerFn)`
        // when the listener handles RegistryEvent.Register
        val regMethodNames = cu.findAll(MethodDeclaration::class.java)
            .filter { m -> m.parameters.any { isRegistryRegisterEventType(it.type) } }
            .mapTo(HashSet()) { it.nameAsString }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "addGenericListener" && mc.arguments.size == 2) {
                val arg1 = mc.arguments[1]
                val referencesReg = (arg1 is MethodReferenceExpr && arg1.identifier in regMethodNames) ||
                    (arg1 is LambdaExpr && arg1.parameters.any { isRegistryRegisterEventType(it.type) })
                if (referencesReg) {
                    val before = mc.toString()
                    val listenerArg = arg1.clone()
                    mc.setName("addListener")
                    mc.setArguments(NodeList(listenerArg))
                    ctx.record(ctx.lineOf(mc), "Switch IEventBus#addGenericListener to addListener for RegisterEvent", before, mc.toString(), RULE_REGISTRIES)
                }
            }
        }

        // Rewrite `RegistryEvent.Register<T>` deferred-list holders + subscriber methods/lambdas -> `RegisterEvent`
        rewriteDeferredListRegistries(cu, ctx)
        for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
            val regParam = method.parameters.firstOrNull { isRegistryRegisterEventType(it.type) } ?: continue
            rewriteRegisterEventMethod(method, regParam, ctx)
        }
        for (lambda in cu.findAll(LambdaExpr::class.java).toList()) {
            val regParam = lambda.parameters.firstOrNull { isRegistryRegisterEventType(it.type) } ?: continue
            rewriteRegisterEventBody(lambda.body, regParam, ctx)
        }
        val missingParamTypeArgs = java.util.IdentityHashMap<Parameter, String>()
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (isRegistryRegisterEventType(cit)) {
                val before = cit.toString()
                cit.removeScope()
                cit.removeTypeArguments()
                cit.setName("RegisterEvent")
                ctx.addImport("net.minecraftforge.registries.RegisterEvent")
                ctx.record(ctx.lineOf(cit), "Update RegistryEvent.Register to RegisterEvent", before, cit.toString(), RULE_REGISTRIES)
            } else if (isMissingMappingsType(cit)) {
                val parentParam = cit.parentNode.orElse(null) as? Parameter
                val elemArg = cit.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<')?.substringAfterLast('.')
                if (parentParam != null && !elemArg.isNullOrEmpty()) {
                    missingParamTypeArgs[parentParam] = elemArg
                }
                val before = cit.toString()
                cit.removeScope()
                cit.removeTypeArguments()
                cit.setName("MissingMappingsEvent")
                ctx.addImport("net.minecraftforge.registries.MissingMappingsEvent")
                ctx.record(ctx.lineOf(cit), "Update RegistryEvent.MissingMappings to MissingMappingsEvent", before, cit.toString(), RULE_REGISTRIES)
            }
        }
        ctx.removeImport("net.minecraftforge.event.RegistryEvent")

        // 3c-ii. Migrate MissingMappingsEvent 1.19 API (`getAllMappings()`, `getMappings(modid)`, `map.key`, `setModContainer`)
        rewriteMissingMappingsEventUsages(cu, ctx, missingParamTypeArgs)

        // 3d. Rewrite `registryObject.get().getRegistryName()` -> `registryObject.getId()`,
        // `x.getRegistryName()` -> `ForgeRegistries.<REG>.getKey(x)`, and implicit `this.getRegistryName()`
        // inside a provably-standard Forge registry subtype.
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getRegistryName" || mc.arguments.isNotEmpty()) continue
            val scope = mc.scope.orElse(null)
            if (scope == null) {
                val enclosing = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val registryField = strictEnclosingForgeRegistryField(enclosing, ctx) ?: continue
                val before = mc.toString()
                val replacement = StaticJavaParser.parseExpression<Expression>("ForgeRegistries.$registryField.getKey(this)")
                mc.replace(replacement)
                ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                ctx.record(ctx.lineOf(replacement), "Replace implicit getRegistryName() with ForgeRegistries.$registryField.getKey(this)", before, replacement.toString(), RULE_REGISTRIES)
                continue
            }
            if (scope is MethodCallExpr && scope.nameAsString == "get" && scope.arguments.isEmpty() && scope.scope.isPresent) {
                val holderExpr = scope.scope.get()
                val holderType = resolveExprType(holderExpr, ctx)
                val isRegObj = holderType?.substringBefore('<')?.endsWith("RegistryObject") == true
                if (isRegObj) {
                    val before = mc.toString()
                    val replacement = StaticJavaParser.parseExpression<Expression>("$holderExpr.getId()")
                    mc.replace(replacement)
                    ctx.record(ctx.lineOf(replacement), "Replace RegistryObject.get().getRegistryName() with RegistryObject.getId()", before, replacement.toString(), RULE_REGISTRIES)
                    continue
                }
            }
            if (scope is MethodCallExpr && scope.nameAsString == "getEntry" && scope.arguments.isEmpty() && scope.scope.isPresent) {
                val ctxExpr = scope.scope.get()
                val ctxType = resolveExprType(ctxExpr, ctx)?.substringBefore('<')
                val encLambda = mc.findAncestor(LambdaExpr::class.java).orElse(null)
                val parentCall = encLambda?.parentNode?.orElse(null) as? MethodCallExpr
                val isRegistrateLambda = encLambda != null && encLambda.parameters.size == 2 &&
                    ctxExpr is NameExpr && encLambda.parameters[0].nameAsString == ctxExpr.nameAsString &&
                    parentCall?.nameAsString in setOf("blockstate", "model", "recipe", "loot", "item", "block")
                if (ctxType == "com.tterrag.registrate.providers.DataGenContext" || isRegistrateLambda) {
                    val before = mc.toString()
                    val replacement = StaticJavaParser.parseExpression<Expression>("$ctxExpr.getId()")
                    mc.replace(replacement)
                    ctx.record(ctx.lineOf(replacement), "Replace Registrate DataGenContext#getEntry().getRegistryName() with getId()", before, replacement.toString(), RULE_REGISTRIES)
                    continue
                }
            }
                val scopeType = resolveExprType(scope, ctx)
                val registryField = inferForgeRegistryCollectionField(scopeType, ctx)
                if (registryField != null) {
                    val before = mc.toString()
                    val replacement = StaticJavaParser.parseExpression<Expression>("ForgeRegistries.$registryField.getKey(${scope})")
                    mc.replace(replacement)
                    ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                    ctx.record(ctx.lineOf(replacement), "Replace getRegistryName() with ForgeRegistries.$registryField.getKey(...)", before, replacement.toString(), RULE_REGISTRIES)
                } else if (isProvenItemLikeExpr(scope, ctx)) {
                    val enclosing = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val before = mc.toString()
                    val helperName = ensureItemLikeRegistryKeyHelper(enclosing, ctx)
                    val replacement = StaticJavaParser.parseExpression<Expression>("$helperName($scope)")
                    mc.replace(replacement)
                    ctx.record(ctx.lineOf(replacement), "Replace ItemLike#getRegistryName() with ForgeRegistries key lookup helper", before, replacement.toString(), RULE_REGISTRIES)
                }
        }

        // 3d-i. Rewrite `ForgeRegistryEntry::getRegistryName`, `IForgeRegistryEntry::getRegistryName`,
        // and `<StandardRegistryType>::getRegistryName` method references.
        rewriteRegistryEntryMethodRefs(cu, ctx)

        // 3d-ii. Rewrite `DeferredRegister.create(<Type>.class, modId)` -> `DeferredRegister.create(ForgeRegistries.<FIELD>, modId)`
        // and 2-arg `DeferredRegister#makeRegistry(Class, Supplier)` -> `makeRegistry(Supplier)`.
        rewriteDeferredRegisterCreateAndMake(cu, ctx)

        // 3e. Rewrite deprecated/renamed ForgeRegistries static fields
        // and `RegistryManager.ACTIVE.getRegistry(<CustomEntry>.class)` -> `getRegistry(Owner.REGISTRY_NAME)`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getRegistry" || mc.arguments.size != 1) continue
            val classExpr = mc.arguments[0] as? com.github.javaparser.ast.expr.ClassExpr ?: continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeStr = scope.toString()
            val isRegistryManager = scopeStr == "RegistryManager.ACTIVE" ||
                scopeStr == "net.minecraftforge.registries.RegistryManager.ACTIVE" ||
                resolveExprType(scope, ctx)?.substringBefore('<') == "net.minecraftforge.registries.RegistryManager"
            if (!isRegistryManager) continue
            val cit = classExpr.type as? ClassOrInterfaceType ?: continue
            val entryFqn = resolveTypeFqn(cit, ctx)?.substringBefore('<') ?: continue
            val info = ctx.customRegistries[entryFqn] ?: continue
            val newArg = when {
                info.registryNameField != null -> {
                    ctx.addImport(info.ownerClassFqn)
                    "${info.ownerSimpleName}.${info.registryNameField}"
                }
                info.registryNameLiteral != null -> info.registryNameLiteral
                else -> continue
            }
            val before = mc.toString()
            mc.setTypeArguments(NodeList(cit.clone()))
            mc.setArgument(0, StaticJavaParser.parseExpression<Expression>(newArg))
            ctx.record(ctx.lineOf(mc), "Replace RegistryManager.getRegistry(${cit.nameAsString}.class) with ResourceLocation key", before, mc.toString(), RULE_REGISTRIES)
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scopeStr = fa.scope.toString()
            if (scopeStr == "ForgeRegistries" || scopeStr == "net.minecraftforge.registries.ForgeRegistries") {
                val renamed = FORGE_REGISTRIES_FIELD_RENAMES[fa.nameAsString]
                if (renamed != null) {
                    val before = fa.toString()
                    fa.setName(renamed)
                    ctx.record(ctx.lineOf(fa), "Update ForgeRegistries.${before.substringAfterLast('.')} to ForgeRegistries.$renamed", before, fa.toString(), RULE_REGISTRIES)
                }
            }
        }
        // Static imports of renamed ForgeRegistries fields (`import static ForgeRegistries.ENTITIES;`)
        val renamedStaticFields = linkedMapOf<String, String>()
        for (imp in cu.imports.toList()) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val impName = imp.nameAsString
            if (impName.startsWith("net.minecraftforge.registries.ForgeRegistries.")) {
                val oldField = impName.substringAfterLast('.')
                val newField = FORGE_REGISTRIES_FIELD_RENAMES[oldField]
                if (newField != null) {
                    val before = imp.toString().trim()
                    imp.setName("net.minecraftforge.registries.ForgeRegistries.$newField")
                    renamedStaticFields[oldField] = newField
                    ctx.record(ctx.lineOf(imp), "Update static import ForgeRegistries.$oldField -> $newField", before, imp.toString().trim(), RULE_REGISTRIES)
                }
            }
        }
        if (renamedStaticFields.isNotEmpty()) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                val newField = renamedStaticFields[ne.nameAsString] ?: continue
                val parent = ne.parentNode.orElse(null)
                if (parent is VariableDeclarator && parent.nameAsString == ne.nameAsString) continue
                val before = ne.toString()
                ne.setName(newField)
                ctx.record(ctx.lineOf(ne), "Update statically imported ForgeRegistries.$before -> $newField", before, newField, RULE_REGISTRIES)
            }
        }
        // `<Entry>.delegate` -> `ForgeRegistries.<FIELD>.getDelegateOrThrow(<Entry>)`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "delegate") continue
            val scType = resolveExprType(fa.scope, ctx)?.substringBefore('<') ?: continue
            val registryField = inferForgeRegistryCollectionField(scType, ctx) ?: continue
            val before = fa.toString()
            val replacement = StaticJavaParser.parseExpression<Expression>("ForgeRegistries.$registryField.getDelegateOrThrow(${fa.scope})")
            fa.replace(replacement)
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
            ctx.record(ctx.lineOf(replacement), "Replace ${before} with ForgeRegistries.$registryField.getDelegateOrThrow(...)", before, replacement.toString(), RULE_REGISTRIES)
        }
        // Registrate `simple([name,] <Type>.class, supplier)` -> `ForgeRegistries.Keys.<KEY>`
        val targetIdxReg = ctx.sdkContext.targetIndex
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "simple" || mc.arguments.size !in 2..4) continue
            val clsArgIdx = mc.arguments.indexOfFirst { it is com.github.javaparser.ast.expr.ClassExpr }
            if (clsArgIdx < 0) continue
            val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') } ?: continue
            val isRegistrate = scType.startsWith("com.tterrag.registrate.") ||
                scType.endsWith(".Registrate") ||
                scType.endsWith(".AbstractRegistrate") ||
                (targetIdxReg != null && targetIdxReg.resolveBinaryName(scType)?.let {
                    targetIdxReg.isSubtype(it, "com.tterrag.registrate.AbstractRegistrate")
                } == true)
            if (!isRegistrate) continue
            val clsExpr = mc.arguments[clsArgIdx] as com.github.javaparser.ast.expr.ClassExpr
            val simpleType = clsExpr.type.asString().substringBefore('<').substringAfterLast('.')
            val keyConst = REGISTRY_TYPE_TO_KEY[simpleType] ?: continue
            if (targetIdxReg != null && targetIdxReg.findField("net.minecraftforge.registries.ForgeRegistries\$Keys", keyConst) == null) continue
            val before = mc.toString()
            mc.setArgument(clsArgIdx, StaticJavaParser.parseExpression<Expression>("ForgeRegistries.Keys.$keyConst"))
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
            ctx.record(ctx.lineOf(mc), "Replace Registrate simple() Class arg with ForgeRegistries.Keys.$keyConst", before, mc.toString(), RULE_REGISTRIES)
        }
    }

    private fun strictEnclosingForgeRegistryField(cls: ClassOrInterfaceDeclaration, ctx: FileRewriteContext): String? {
        val targetIndex = ctx.sdkContext.targetIndex ?: return null
        val registryBaseToField = listOf(
            "net.minecraft.world.level.block.Block" to "BLOCKS",
            "net.minecraft.world.item.Item" to "ITEMS",
            "net.minecraft.world.entity.EntityType" to "ENTITY_TYPES",
            "net.minecraft.world.level.block.entity.BlockEntityType" to "BLOCK_ENTITY_TYPES",
            "net.minecraft.sounds.SoundEvent" to "SOUND_EVENTS",
            "net.minecraft.world.inventory.MenuType" to "MENU_TYPES",
            "net.minecraft.world.effect.MobEffect" to "MOB_EFFECTS",
            "net.minecraft.world.item.enchantment.Enchantment" to "ENCHANTMENTS",
            "net.minecraft.world.item.alchemy.Potion" to "POTIONS",
            "net.minecraft.world.level.material.Fluid" to "FLUIDS",
            "net.minecraft.core.particles.ParticleType" to "PARTICLE_TYPES",
            "net.minecraft.world.item.crafting.RecipeSerializer" to "RECIPE_SERIALIZERS",
            "net.minecraft.world.item.crafting.RecipeType" to "RECIPE_TYPES",
            "net.minecraft.world.level.biome.Biome" to "BIOMES",
            "net.minecraft.world.entity.ai.attributes.Attribute" to "ATTRIBUTES",
            "net.minecraft.world.entity.npc.VillagerProfession" to "VILLAGER_PROFESSIONS",
            "net.minecraft.world.entity.ai.village.poi.PoiType" to "POI_TYPES",
            "net.minecraft.world.level.levelgen.feature.Feature" to "FEATURES",
            "net.minecraft.world.entity.decoration.PaintingVariant" to "PAINTING_VARIANTS",
        )
        for (ext in cls.extendedTypes) {
            val rawFqn = resolveTypeFqn(ext, ctx)?.substringBefore('<') ?: continue
            val mapped = mapClassFqn(rawFqn, ctx)
            for ((base, field) in registryBaseToField) {
                if (mapped == base || targetIndex.isSubtype(mapped, base)) {
                    return field
                }
            }
        }
        return null
    }

    private fun rewriteDeferredRegisterCreateAndMake(cu: CompilationUnit, ctx: FileRewriteContext) {
        val deferredRegisterFqn = "net.minecraftforge.registries.DeferredRegister"
        val classFqnToForgeField = mapOf(
            "net.minecraft.world.level.block.Block" to "BLOCKS",
            "net.minecraft.world.item.Item" to "ITEMS",
            "net.minecraft.world.entity.EntityType" to "ENTITY_TYPES",
            "net.minecraft.world.level.block.entity.BlockEntityType" to "BLOCK_ENTITY_TYPES",
            "net.minecraft.sounds.SoundEvent" to "SOUND_EVENTS",
            "net.minecraft.world.inventory.MenuType" to "MENU_TYPES",
            "net.minecraft.world.effect.MobEffect" to "MOB_EFFECTS",
            "net.minecraft.world.item.enchantment.Enchantment" to "ENCHANTMENTS",
            "net.minecraft.world.item.alchemy.Potion" to "POTIONS",
            "net.minecraft.world.level.material.Fluid" to "FLUIDS",
            "net.minecraft.core.particles.ParticleType" to "PARTICLE_TYPES",
            "net.minecraft.world.item.crafting.RecipeSerializer" to "RECIPE_SERIALIZERS",
            "net.minecraft.world.item.crafting.RecipeType" to "RECIPE_TYPES",
            "net.minecraft.world.level.biome.Biome" to "BIOMES",
            "net.minecraft.world.entity.ai.attributes.Attribute" to "ATTRIBUTES",
            "net.minecraft.world.entity.npc.VillagerProfession" to "VILLAGER_PROFESSIONS",
            "net.minecraft.world.entity.ai.village.poi.PoiType" to "POI_TYPES",
            "net.minecraft.world.level.levelgen.feature.Feature" to "FEATURES",
            "net.minecraft.world.entity.decoration.PaintingVariant" to "PAINTING_VARIANTS",
        )
        val hasDeferredImport = ctx.impMap["DeferredRegister"] == deferredRegisterFqn
        val targetIndex = ctx.sdkContext.targetIndex
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "create" && mc.arguments.size == 2) {
                val scopeStr = mc.scope.map { it.toString() }.orElse("")
                val isDeferredCreate = scopeStr == deferredRegisterFqn || (scopeStr == "DeferredRegister" && hasDeferredImport)
                if (!isDeferredCreate) continue
                val classExpr = mc.arguments[0] as? com.github.javaparser.ast.expr.ClassExpr ?: continue
                val cit = classExpr.type as? ClassOrInterfaceType ?: continue
                val argFqn = resolveTypeFqn(cit, ctx)?.substringBefore('<')?.let { mapClassFqn(it, ctx) } ?: continue
                val fieldName = classFqnToForgeField[argFqn]
                if (fieldName != null) {
                    if (targetIndex != null) {
                        val hasField = targetIndex.findField("net.minecraftforge.registries.ForgeRegistries", fieldName) != null
                        if (!hasField) continue
                    }
                    val before = mc.toString()
                    mc.setArgument(0, StaticJavaParser.parseExpression<Expression>("ForgeRegistries.$fieldName"))
                    ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                    ctx.record(ctx.lineOf(mc), "Replace DeferredRegister.create(<Class>, modId) with ForgeRegistries.$fieldName", before, mc.toString(), RULE_REGISTRIES)
                } else {
                    val customInfo = ctx.customRegistries[argFqn] ?: continue
                    val keyExpr = when {
                        customInfo.registryNameField != null -> {
                            ctx.addImport(customInfo.ownerClassFqn)
                            "${customInfo.ownerSimpleName}.${customInfo.registryNameField}"
                        }
                        customInfo.registryNameLiteral != null -> customInfo.registryNameLiteral
                        else -> continue
                    }
                    val before = mc.toString()
                    mc.setArgument(0, StaticJavaParser.parseExpression<Expression>(keyExpr))
                    ctx.record(ctx.lineOf(mc), "Replace DeferredRegister.create(${cit.nameAsString}.class, modId) with $keyExpr", before, mc.toString(), RULE_REGISTRIES)
                }
            } else if (mc.nameAsString == "makeRegistry" && mc.arguments.size == 2 && mc.arguments[0] is com.github.javaparser.ast.expr.ClassExpr) {
                val scope = mc.scope.orElse(null) ?: continue
                val scopeType = resolveExprType(scope, ctx)?.substringBefore('<')
                val isDeferredRecv = scopeType == deferredRegisterFqn || (scopeType == "DeferredRegister" && hasDeferredImport)
                if (!isDeferredRecv) continue
                val before = mc.toString()
                val supplierArg = mc.arguments[1].clone()
                mc.setArguments(NodeList(supplierArg))
                ctx.record(ctx.lineOf(mc), "Drop removed Class argument from DeferredRegister#makeRegistry", before, mc.toString(), RULE_REGISTRIES)
            }
        }
    }

    private fun rewriteStrippedEntryTypeParamCalls(
        cu: CompilationUnit,
        strippedEntryTypeParams: List<Pair<com.github.javaparser.ast.Node, String>>,
        ctx: FileRewriteContext,
    ) {
        val outerCls = cu.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull() ?: return

        fun hasTrackedTypeParam(owner: com.github.javaparser.ast.Node, typeName: String): Boolean =
            strippedEntryTypeParams.any { (o, n) -> o === owner && n == typeName }

        fun isTrackedEntryVar(expr: Expression): Boolean {
            val ne = expr as? NameExpr ?: return false
            val varName = ne.nameAsString
            var cur: com.github.javaparser.ast.Node? = ne
            while (cur != null) {
                if (cur is MethodDeclaration) {
                    val param = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (param != null) {
                        val pTypeName = param.type.asString().substringBefore('<').trim()
                        if (hasTrackedTypeParam(cur, pTypeName)) return true
                        val clsParent = cur.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        if (clsParent != null && hasTrackedTypeParam(clsParent, pTypeName)) return true
                        return false
                    }
                    val local = cur.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == varName }
                    if (local != null) {
                        val lTypeName = local.type.asString().substringBefore('<').trim()
                        if (hasTrackedTypeParam(cur, lTypeName)) return true
                        val clsParent = cur.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        if (clsParent != null && hasTrackedTypeParam(clsParent, lTypeName)) return true
                        return false
                    }
                } else if (cur is com.github.javaparser.ast.body.ConstructorDeclaration) {
                    val param = cur.parameters.firstOrNull { it.nameAsString == varName }
                    if (param != null) {
                        val pTypeName = param.type.asString().substringBefore('<').trim()
                        val clsParent = cur.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        if (clsParent != null && hasTrackedTypeParam(clsParent, pTypeName)) return true
                        return false
                    }
                } else if (cur is ClassOrInterfaceDeclaration) {
                    val field = cur.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == varName }
                    if (field != null) {
                        val fTypeName = field.type.asString().substringBefore('<').trim()
                        return hasTrackedTypeParam(cur, fTypeName)
                    }
                }
                cur = cur.parentNode.orElse(null)
            }
            return false
        }

        val verifiedEntries = VERIFIED_REGISTRY_ENTRY_DISPATCH
        var needFindRegistry = false
        var needGetKey = false

        // 1. Rewrite `RegistryManager.ACTIVE.getRegistry(entry.getRegistryType())`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getRegistry" || mc.arguments.size != 1) continue
            val scStr = mc.scope.map { it.toString() }.orElse("")
            if (scStr != "RegistryManager.ACTIVE" && scStr != "net.minecraftforge.registries.RegistryManager.ACTIVE") continue
            val arg = mc.arguments[0] as? MethodCallExpr ?: continue
            if (arg.nameAsString != "getRegistryType" || arg.arguments.isNotEmpty()) continue
            val entryExpr = arg.scope.orElse(null) ?: continue
            if (!isTrackedEntryVar(entryExpr)) continue
            val before = mc.toString()
            val replacement = StaticJavaParser.parseExpression<Expression>("_modporterFindRegistry($entryExpr)")
            mc.replace(replacement)
            needFindRegistry = true
            ctx.record(ctx.lineOf(replacement), "Replace RegistryManager.getRegistry(entry.getRegistryType()) with zero-reflection ForgeRegistries dispatch", before, replacement.toString(), RULE_REGISTRIES)
        }

        // 2. Rewrite `entry.getRegistryName()`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getRegistryName" || mc.arguments.isNotEmpty()) continue
            val entryExpr = mc.scope.orElse(null) ?: continue
            if (!isTrackedEntryVar(entryExpr)) continue
            val before = mc.toString()
            val replacement = StaticJavaParser.parseExpression<Expression>("_modporterGetRegistryKey($entryExpr)")
            mc.replace(replacement)
            needGetKey = true
            ctx.record(ctx.lineOf(replacement), "Replace generic getRegistryName() with zero-reflection ForgeRegistries key dispatch", before, replacement.toString(), RULE_REGISTRIES)
        }

        if (needFindRegistry && outerCls.methods.none { it.nameAsString == "_modporterFindRegistry" }) {
            val branches = verifiedEntries.joinToString("\n") { (fqn, field) ->
                "    if (entry instanceof $fqn) return (net.minecraftforge.registries.IForgeRegistry<T>) ForgeRegistries.$field;"
            }
            val helper = StaticJavaParser.parseBodyDeclaration(
                """
                @SuppressWarnings("unchecked")
                private static <T> net.minecraftforge.registries.IForgeRegistry<T> _modporterFindRegistry(T entry) {
                $branches
                    throw new IllegalArgumentException("Unsupported registry entry type: " + (entry == null ? "null" : entry.getClass().getName()));
                }
                """.trimIndent()
            )
            outerCls.addMember(helper)
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
        }
        if (needGetKey) {
            ensureStrippedEntryRegistryKeyHelper(outerCls, ctx)
        }
    }

    private fun ensureStrippedEntryRegistryKeyHelper(outerCls: ClassOrInterfaceDeclaration, ctx: FileRewriteContext): String {
        val helperName = "_modporterGetRegistryKey"
        if (outerCls.methods.none { it.nameAsString == helperName }) {
            val branches = VERIFIED_REGISTRY_ENTRY_DISPATCH.joinToString("\n") { (fqn, field) ->
                "    if (entry instanceof $fqn) return ForgeRegistries.$field.getKey(($fqn) entry);"
            }
            val helper = StaticJavaParser.parseBodyDeclaration(
                """
                private static net.minecraft.resources.ResourceLocation $helperName(Object entry) {
                $branches
                    throw new IllegalArgumentException("Unsupported registry entry type: " + (entry == null ? "null" : entry.getClass().getName()));
                }
                """.trimIndent()
            )
            outerCls.addMember(helper)
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
        }
        return helperName
    }

    private fun rewriteRegistryEntryMethodRefs(cu: CompilationUnit, ctx: FileRewriteContext) {
        val outerCls = cu.findFirst(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return
        for (mr in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
            if (mr.identifier != "getRegistryName") continue
            val typeExpr = mr.scope as? com.github.javaparser.ast.expr.TypeExpr ?: continue
            val cit = typeExpr.type as? ClassOrInterfaceType ?: continue
            val rawName = cit.nameWithScope.substringBefore('<')
            val resolvedFqn = resolveTypeFqn(cit, ctx)?.substringBefore('<')
                ?: ctx.impMap[rawName]
                ?: rawName
            val isDeletedEntryType = resolvedFqn == "net.minecraftforge.registries.ForgeRegistryEntry" ||
                resolvedFqn == "net.minecraftforge.registries.IForgeRegistryEntry"
            if (!isDeletedEntryType) {
                val registryField = inferForgeRegistryCollectionField(resolvedFqn, ctx) ?: continue
                val before = mr.toString()
                val replacement = StaticJavaParser.parseExpression<Expression>("ForgeRegistries.$registryField::getKey")
                mr.replace(replacement)
                ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                ctx.record(ctx.lineOf(replacement), "Replace $before method reference with ForgeRegistries.$registryField::getKey", before, replacement.toString(), RULE_REGISTRIES)
                continue
            }
            // Case B: ForgeRegistryEntry::getRegistryName / IForgeRegistryEntry::getRegistryName
            val elemType = inferStreamElementTypeForMethodRef(mr, ctx)
            val elemRegistryField = elemType?.let { inferForgeRegistryCollectionField(it, ctx) }
            val before = mr.toString()
            val replacement = when {
                elemRegistryField != null -> {
                    ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                    StaticJavaParser.parseExpression<Expression>("ForgeRegistries.$elemRegistryField::getKey")
                }
                elemType != null && elemType in ctx.customRegistries -> {
                    val simpleElem = elemType.substringAfterLast('.')
                    StaticJavaParser.parseExpression<Expression>("$simpleElem::getRegistryName")
                }
                else -> {
                    val helperName = ensureStrippedEntryRegistryKeyHelper(outerCls, ctx)
                    StaticJavaParser.parseExpression<Expression>("${outerCls.nameAsString}::$helperName")
                }
            }
            mr.replace(replacement)
            ctx.record(ctx.lineOf(replacement), "Replace $before method reference with Forge 1.19 registry key lookup", before, replacement.toString(), RULE_REGISTRIES)
        }
    }

    private fun inferStreamElementTypeForMethodRef(
        mr: com.github.javaparser.ast.expr.MethodReferenceExpr,
        ctx: FileRewriteContext,
    ): String? {
        val mapCall = mr.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (mapCall.nameAsString != "map" || mapCall.arguments.size != 1 || mapCall.arguments[0] !== mr) return null
        var streamScope = mapCall.scope.orElse(null) ?: return null
        while (streamScope is MethodCallExpr && streamScope.nameAsString in setOf("filter", "distinct", "sorted", "peek", "limit", "skip", "parallel", "sequential")) {
            streamScope = streamScope.scope.orElse(null) ?: return null
        }
        val rawScope = if (streamScope is MethodCallExpr && streamScope.nameAsString == "stream" && streamScope.arguments.isEmpty()) {
            streamScope.scope.orElse(null)
        } else {
            streamScope
        }
        val astType = if (rawScope is NameExpr) {
            val vName = rawScope.nameAsString
            val encMethod = mr.findAncestor(MethodDeclaration::class.java).orElse(null)
            val encCls = mr.findAncestor(TypeDeclaration::class.java).orElse(null)
            encMethod?.parameters?.firstOrNull { it.nameAsString == vName }?.type
                ?: encMethod?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == vName }?.type
                ?: encCls?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == vName }?.type
        } else null
        val parsed = (astType as? ClassOrInterfaceType)
            ?: run {
                val sourceType = if (streamScope is MethodCallExpr && streamScope.nameAsString == "stream" && streamScope.arguments.isEmpty()) {
                    streamScope.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                } else {
                    resolveExprType(streamScope, ctx)
                } ?: return null
                runCatching { StaticJavaParser.parseType(sourceType) }.getOrNull() as? ClassOrInterfaceType ?: return null
            }
        val containerName = parsed.nameWithScope.substringBefore('<').substringAfterLast('.')
        if (containerName !in setOf("Stream", "Collection", "Set", "List", "Iterable", "Queue", "Deque", "HashSet", "LinkedHashSet", "ArrayList", "LinkedList", "SortedSet", "NavigableSet", "TreeSet")) {
            return null
        }
        val typeArgs = parsed.typeArguments.orElse(null) ?: return null
        if (typeArgs.size != 1) return null
        val argType = typeArgs[0]
        val argCit = when (argType) {
            is ClassOrInterfaceType -> argType
            is com.github.javaparser.ast.type.WildcardType -> argType.extendedType.orElse(null) as? ClassOrInterfaceType
            else -> null
        } ?: return null
        return resolveTypeFqn(argCit, ctx)?.substringBefore('<')
    }

    private fun rewriteRegistrateAbstractBuilderSuper(cu: CompilationUnit, ctx: FileRewriteContext) {
        val targetIdx = ctx.sdkContext.targetIndex
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val extendsAbstractBuilder = cls.extendedTypes.any { ext ->
                val raw = ext.nameWithScope.substringBefore('<')
                raw == "com.tterrag.registrate.builders.AbstractBuilder" ||
                    (raw == "AbstractBuilder" && ctx.impMap["AbstractBuilder"] == "com.tterrag.registrate.builders.AbstractBuilder")
            }
            if (!extendsAbstractBuilder) continue
            for (ctor in cls.constructors) {
                for (inv in ctor.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)) {
                    if (inv.isThis || inv.arguments.size != 5) continue
                    val classExpr = inv.arguments[4] as? com.github.javaparser.ast.expr.ClassExpr ?: continue
                    val simpleType = classExpr.type.asString().substringBefore('<').substringAfterLast('.')
                    val keyConst = REGISTRY_TYPE_TO_KEY[simpleType] ?: continue
                    if (targetIdx != null && targetIdx.findField("net.minecraftforge.registries.ForgeRegistries\$Keys", keyConst) == null) continue
                    val before = inv.toString()
                    inv.setArgument(4, StaticJavaParser.parseExpression<Expression>("ForgeRegistries.Keys.$keyConst"))
                    ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                    ctx.record(ctx.lineOf(inv), "Replace Registrate AbstractBuilder Class arg with ForgeRegistries.Keys.$keyConst", before, inv.toString(), RULE_REGISTRIES)
                }
            }
        }
    }

    private fun rewriteMissingMappingsEventUsages(
        cu: CompilationUnit,
        ctx: FileRewriteContext,
        missingParamTypeArgs: Map<Parameter, String>,
    ) {
        val hasMissingImport = ctx.impMap.values.any {
            it == "net.minecraftforge.registries.MissingMappingsEvent" || it == "net.minecraftforge.event.RegistryEvent"
        } || cu.findAll(ClassOrInterfaceType::class.java).any {
            val n = it.nameWithScope.substringBefore('<')
            n == "MissingMappingsEvent" || n == "net.minecraftforge.registries.MissingMappingsEvent"
        }
        if (!hasMissingImport) return

        val mappingVarNames = linkedSetOf<String>()
        for (vd in cu.findAll(VariableDeclarator::class.java)) {
            val t = vd.type.asString()
            if ("MissingMappingsEvent.Mapping" in t || "RegistryEvent.MissingMappings.Mapping" in t) {
                mappingVarNames += vd.nameAsString
            }
        }
        for (p in cu.findAll(Parameter::class.java)) {
            val t = p.type.asString()
            if ("MissingMappingsEvent.Mapping" in t || "RegistryEvent.MissingMappings.Mapping" in t) {
                mappingVarNames += p.nameAsString
            }
        }

        val eventParams = cu.findAll(Parameter::class.java).filter { p ->
            val raw = (p.type as? ClassOrInterfaceType)?.nameWithScope?.substringBefore('<')
            raw == "MissingMappingsEvent" || raw == "net.minecraftforge.registries.MissingMappingsEvent"
        }
        val eventParamNames = eventParams.mapTo(linkedSetOf()) { it.nameAsString }
        val eventParamSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Parameter, Boolean>())
        eventParamSet.addAll(eventParams)

        fun enclosingEventParam(node: com.github.javaparser.ast.Node, name: String): Parameter? {
            var cur = node.parentNode.orElse(null)
            while (cur != null) {
                val params = when (cur) {
                    is MethodDeclaration -> cur.parameters
                    is LambdaExpr -> cur.parameters
                    else -> null
                }
                val match = params?.firstOrNull { it.nameAsString == name && it in eventParamSet }
                if (match != null) return match
                cur = cur.parentNode.orElse(null)
            }
            return null
        }

        // Remove obsolete MissingMappingsEvent#setModContainer calls (direct, method ref, or lambda)
        var removedSetModContainer = false
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            val expr = stmt.expression as? MethodCallExpr ?: continue
            val matchesDirect = expr.nameAsString == "setModContainer" && expr.arguments.size == 1 &&
                expr.scope.map { sc -> sc is NameExpr && enclosingEventParam(expr, sc.nameAsString) != null }.orElse(false)
            val matchesIfPresent = expr.nameAsString == "ifPresent" && expr.arguments.size == 1 && run {
                val arg = expr.arguments[0]
                when (arg) {
                    is MethodReferenceExpr -> arg.identifier == "setModContainer" &&
                        enclosingEventParam(arg, arg.scope.toString()) != null
                    is LambdaExpr -> {
                        val bodyExpr = (arg.body as? ExpressionStmt)?.expression as? MethodCallExpr
                        bodyExpr != null && bodyExpr.nameAsString == "setModContainer" &&
                            bodyExpr.scope.map { sc -> sc is NameExpr && enclosingEventParam(bodyExpr, sc.nameAsString) != null }.orElse(false)
                    }
                    else -> false
                }
            }
            if (matchesDirect || matchesIfPresent) {
                val before = stmt.toString().trim()
                stmt.remove()
                removedSetModContainer = true
                ctx.record(ctx.lineOf(stmt), "Remove obsolete MissingMappingsEvent#setModContainer call", before, "", RULE_REGISTRIES)
            }
        }
        if (removedSetModContainer &&
            cu.findAll(NameExpr::class.java).none { it.nameAsString == "ModList" } &&
            cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ModList" }
        ) {
            ctx.removeImport("net.minecraftforge.fml.ModList")
        }

        val chainedLambdas = mutableListOf<Pair<LambdaExpr, String>>()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
            if (sc.nameAsString !in eventParamNames) continue
            val eventParam = enclosingEventParam(mc, sc.nameAsString)
            val eventTypeArg = eventParam?.let { missingParamTypeArgs[it] }
            if (mc.nameAsString == "getAllMappings" && mc.arguments.isEmpty()) {
                val before = mc.toString()
                val keyArgExpr = inferMissingMappingRegistryKeyExpr(mc, sc.nameAsString, ctx, eventTypeArg)
                mc.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>(keyArgExpr)))
                if ("ForgeRegistries.Keys." in keyArgExpr) ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                ctx.record(ctx.lineOf(mc), "Pass ResourceKey to MissingMappingsEvent#getAllMappings", before, mc.toString(), RULE_REGISTRIES)
                val vd = mc.parentNode.orElse(null) as? VariableDeclarator
                val vCit = vd?.type as? ClassOrInterfaceType
                if (vCit != null && vCit.nameAsString == "ImmutableList") {
                    val beforeType = vCit.toString()
                    vCit.removeScope()
                    vCit.setName("List")
                    ctx.addImport("java.util.List")
                    ctx.record(ctx.lineOf(vCit), "Change ImmutableList to List for MissingMappingsEvent#getAllMappings return type", beforeType, vCit.toString(), RULE_REGISTRIES)
                }
                collectChainedMappingLambdas(mc, chainedLambdas)
            } else if (mc.nameAsString == "getMappings" && mc.arguments.size == 1) {
                val before = mc.toString()
                val modArg = mc.arguments[0].clone()
                val keyArgExpr = inferMissingMappingRegistryKeyExpr(mc, sc.nameAsString, ctx, eventTypeArg)
                mc.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>(keyArgExpr), modArg))
                if ("ForgeRegistries.Keys." in keyArgExpr) ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                ctx.record(ctx.lineOf(mc), "Pass ResourceKey to MissingMappingsEvent#getMappings", before, mc.toString(), RULE_REGISTRIES)
                val vd = mc.parentNode.orElse(null) as? VariableDeclarator
                val vCit = vd?.type as? ClassOrInterfaceType
                if (vCit != null && vCit.nameAsString == "ImmutableList") {
                    val beforeType = vCit.toString()
                    vCit.removeScope()
                    vCit.setName("List")
                    ctx.addImport("java.util.List")
                    ctx.record(ctx.lineOf(vCit), "Change ImmutableList to List for MissingMappingsEvent#getMappings return type", beforeType, vCit.toString(), RULE_REGISTRIES)
                }
                collectChainedMappingLambdas(mc, chainedLambdas)
            }
        }

        for ((lambda, paramName) in chainedLambdas) {
            for (fa in lambda.body.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "key") continue
                val sc = fa.scope as? NameExpr ?: continue
                if (sc.nameAsString != paramName) continue
                val before = fa.toString()
                val replacement = StaticJavaParser.parseExpression<Expression>("$paramName.getKey()")
                fa.replace(replacement)
                ctx.record(ctx.lineOf(replacement), "Replace package-private MissingMappingsEvent.Mapping#key with getKey()", before, replacement.toString(), RULE_REGISTRIES)
            }
        }

        if (mappingVarNames.isNotEmpty()) {
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "key") continue
                val sc = fa.scope as? NameExpr ?: continue
                if (sc.nameAsString !in mappingVarNames) continue
                val before = fa.toString()
                val replacement = StaticJavaParser.parseExpression<Expression>("${sc.nameAsString}.getKey()")
                fa.replace(replacement)
                ctx.record(ctx.lineOf(replacement), "Replace package-private MissingMappingsEvent.Mapping#key with getKey()", before, replacement.toString(), RULE_REGISTRIES)
            }
        }
    }

    private fun collectChainedMappingLambdas(
        rootCall: MethodCallExpr,
        out: MutableList<Pair<LambdaExpr, String>>,
    ) {
        var cur: com.github.javaparser.ast.Node = rootCall
        while (true) {
            val parent = cur.parentNode.orElse(null) as? MethodCallExpr ?: break
            if (parent.scope.orElse(null) !== cur) break
            if (parent.nameAsString in setOf("forEach", "map", "filter", "peek") && parent.arguments.size == 1) {
                val lambda = parent.arguments[0] as? LambdaExpr
                val param = lambda?.parameters?.firstOrNull()
                if (lambda != null && param != null) {
                    out += lambda to param.nameAsString
                }
            }
            if (parent.nameAsString !in setOf("stream", "filter", "peek")) break
            cur = parent
        }
    }

    private fun inferMissingMappingRegistryKeyExpr(
        mc: MethodCallExpr,
        eventName: String,
        ctx: FileRewriteContext,
        eventTypeArg: String? = null,
    ): String {
        val localMappingTypeArg = run {
            val forEach = mc.parentNode.orElse(null) as? ForEachStmt
            val feType = forEach?.variable?.variables?.firstOrNull()?.type as? ClassOrInterfaceType
            val vd = mc.parentNode.orElse(null) as? VariableDeclarator
            val vdElem = (vd?.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.firstOrNull()
            val candidateCit = feType ?: when (vdElem) {
                is ClassOrInterfaceType -> vdElem
                is com.github.javaparser.ast.type.WildcardType -> vdElem.extendedType.orElse(null) as? ClassOrInterfaceType
                else -> null
            }
            val innerArg = candidateCit?.typeArguments?.orElse(null)?.firstOrNull()
            innerArg?.asString()?.substringBefore('<')?.substringAfterLast('.')
        }
        val mappingTypeArg = localMappingTypeArg ?: eventTypeArg
        val keyConst = mappingTypeArg?.let { REGISTRY_TYPE_TO_KEY[it] }
        if (keyConst != null) {
            val targetIdx = ctx.sdkContext.targetIndex
            if (targetIdx == null || targetIdx.findField("net.minecraftforge.registries.ForgeRegistries\$Keys", keyConst) != null) {
                return "ForgeRegistries.Keys.$keyConst"
            }
        }
        return "(net.minecraft.resources.ResourceKey) $eventName.getKey()"
    }

    private fun rewriteRegistryEntryNameHelpers(cu: CompilationUnit, ctx: FileRewriteContext) {
        val hadIForgeImport = ctx.impMap.values.any { it == "net.minecraftforge.registries.IForgeRegistryEntry" }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val methods = cls.methods.toList()
            for (method in methods) {
                if (method.parameters.size != 1) continue
                val param = method.parameters[0]
                val paramCit = param.type as? ClassOrInterfaceType ?: continue
                val rawName = paramCit.nameWithScope.substringBefore('<')
                val isProvenIForgeEntry = rawName == "net.minecraftforge.registries.IForgeRegistryEntry" ||
                    (rawName == "IForgeRegistryEntry" && hadIForgeImport)
                if (!isProvenIForgeEntry) continue
                val body = method.body.orElse(null) ?: continue
                val paramName = param.nameAsString
                val nameExprs = body.findAll(NameExpr::class.java).filter { it.nameAsString == paramName }
                if (nameExprs.isEmpty()) continue
                val allOnlyGetRegistryName = nameExprs.all { ne ->
                    val parent = ne.parentNode.orElse(null)
                    parent is MethodCallExpr && parent.scope.orElse(null) === ne &&
                        parent.nameAsString == "getRegistryName" && parent.arguments.isEmpty()
                }
                if (!allOnlyGetRegistryName) continue
                val hasItemLikeOverload = methods.any { other ->
                    other !== method && other.nameAsString == method.nameAsString && other.parameters.size == 1 &&
                        (other.parameters[0].type as? ClassOrInterfaceType)?.nameWithScope?.substringBefore('<')
                            ?.let { it == "ItemLike" || it == "net.minecraft.world.level.ItemLike" } == true
                }
                if (hasItemLikeOverload) continue
                val siblingOverloadParamTypes = methods
                    .filter { other -> other !== method && other.nameAsString == method.nameAsString && other.parameters.size == 1 }
                    .mapNotNull { other ->
                        val cit = other.parameters[0].type as? ClassOrInterfaceType ?: return@mapNotNull null
                        resolveTypeFqn(cit, ctx)?.substringBefore('<') ?: cit.nameWithScope.substringBefore('<')
                    }
                    .toSet()
                val callSites = cu.findAll(MethodCallExpr::class.java).filter { mc ->
                    mc.nameAsString == method.nameAsString && mc.arguments.size == 1 &&
                        (mc.scope.isEmpty || mc.scope.get().toString() == "this" || mc.scope.get().toString() == cls.nameAsString)
                }
                val allCompatible = callSites.all { cs ->
                    val arg = cs.arguments[0]
                    if (isProvenItemLikeExpr(arg, ctx)) return@all true
                    val argType = resolveExprType(arg, ctx)?.substringBefore('<')
                    val argSimple = argType?.substringAfterLast('.')
                    val matchesSibling = (argType != null && argType in siblingOverloadParamTypes) ||
                        (argSimple != null && siblingOverloadParamTypes.any { it.substringAfterLast('.') == argSimple }) ||
                        ("net.minecraft.resources.ResourceLocation" in siblingOverloadParamTypes &&
                            arg is MethodCallExpr && arg.nameAsString == "getRegistryName")
                    matchesSibling
                }
                if (!allCompatible) continue
                val beforeSig = method.declarationAsString
                param.setType("ItemLike")
                for (ne in nameExprs.toList()) {
                    val mc = ne.parentNode.orElse(null) as? MethodCallExpr ?: continue
                    val replacement = StaticJavaParser.parseExpression<Expression>(
                        "($paramName instanceof net.minecraft.world.level.block.Block ? ForgeRegistries.BLOCKS.getKey((net.minecraft.world.level.block.Block) $paramName) : ForgeRegistries.ITEMS.getKey($paramName.asItem()))"
                    )
                    mc.replace(replacement)
                }
                ctx.addImport("net.minecraft.world.level.ItemLike")
                ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                ctx.record(ctx.lineOf(method), "Rewrite IForgeRegistryEntry<?> key helper '${method.nameAsString}' to ItemLike", beforeSig, method.declarationAsString, RULE_REGISTRIES)
            }
        }
    }

    private fun ensureItemLikeRegistryKeyHelper(cls: ClassOrInterfaceDeclaration, ctx: FileRewriteContext): String {
        val helperName = "_modporterRegistryKey"
        if (cls.methods.none { it.nameAsString == helperName }) {
            val helper = StaticJavaParser.parseBodyDeclaration(
                """
                private static net.minecraft.resources.ResourceLocation $helperName(net.minecraft.world.level.ItemLike entry) {
                    return entry instanceof net.minecraft.world.level.block.Block
                        ? ForgeRegistries.BLOCKS.getKey((net.minecraft.world.level.block.Block) entry)
                        : ForgeRegistries.ITEMS.getKey(entry.asItem());
                }
                """.trimIndent()
            )
            cls.addMember(helper)
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
        }
        return helperName
    }

    private fun isProvenItemLikeExpr(expr: Expression, ctx: FileRewriteContext): Boolean {
        val rawType = resolveExprType(expr, ctx)?.substringBefore('<')
        if (rawType != null && isItemLikeOrSubtype(rawType, ctx)) return true
        val enclosingMethod = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
        if (expr is MethodCallExpr && expr.nameAsString == "get" && expr.arguments.isEmpty()) {
            val scope = expr.scope.orElse(null)
            if (scope is NameExpr && enclosingMethod != null) {
                val p = enclosingMethod.parameters.firstOrNull { it.nameAsString == scope.nameAsString }
                val pType = p?.type as? ClassOrInterfaceType
                val arg = pType?.typeArguments?.orElse(null)?.firstOrNull()
                val argTypeName = when (arg) {
                    is com.github.javaparser.ast.type.WildcardType -> arg.extendedType.orElse(null)?.asString()
                    is ClassOrInterfaceType -> arg.nameWithScope
                    else -> null
                }?.substringBefore('<')
                if (argTypeName != null) {
                    val tp = enclosingMethod.typeParameters.firstOrNull { it.nameAsString == argTypeName }
                    if (tp != null && tp.typeBound.any { b -> isItemLikeOrSubtype(resolveTypeFqn(b, ctx) ?: b.nameWithScope.substringBefore('<'), ctx) }) {
                        return true
                    }
                    val resolvedArg = ctx.impMap[argTypeName] ?: argTypeName
                    if (isItemLikeOrSubtype(resolvedArg, ctx)) return true
                }
            }
        }
        return false
    }

    private fun isItemLikeOrSubtype(fqn: String, ctx: FileRewriteContext): Boolean {
        if (fqn == "net.minecraft.world.level.ItemLike" || fqn == "ItemLike" ||
            fqn == "net.minecraft.world.item.Item" || fqn == "net.minecraft.world.level.block.Block"
        ) return true
        return ctx.sdkContext.targetIndex?.isSubtype(fqn, "net.minecraft.world.level.ItemLike") == true
    }

    private fun isRegistryRegisterEventType(type: Type): Boolean {
        val cit = type as? ClassOrInterfaceType ?: return false
        val raw = cit.nameWithScope.substringBefore('<')
        return raw == "RegistryEvent.Register" || raw == "net.minecraftforge.event.RegistryEvent.Register"
    }

    private fun isMissingMappingsType(type: Type): Boolean {
        val cit = type as? ClassOrInterfaceType ?: return false
        val raw = cit.nameWithScope.substringBefore('<')
        return raw == "RegistryEvent.MissingMappings" || raw == "net.minecraftforge.event.RegistryEvent.MissingMappings"
    }

    private fun rewriteRegisterEventMethod(
        method: MethodDeclaration,
        regParam: Parameter,
        ctx: FileRewriteContext,
    ) {
        val body = method.body.orElse(null) ?: return
        val eventName = regParam.nameAsString
        val hasRegCalls = body.findAll(MethodCallExpr::class.java).any { mc ->
            (mc.nameAsString == "register" || mc.nameAsString == "registerAll") &&
                mc.scope.map { sc -> sc is MethodCallExpr && sc.nameAsString == "getRegistry" && sc.scope.map { it.toString() == eventName }.orElse(false) }.orElse(false)
        }
        if (!hasRegCalls && hasSubscribeEvent(method) && method.parameters.size == 1 &&
            body.findAll(NameExpr::class.java).none { it.nameAsString == eventName }
        ) {
            val hasSetRenderLayer = body.findAll(MethodCallExpr::class.java).any { mc ->
                if (mc.nameAsString != "setRenderLayer") return@any false
                val sc = mc.scope.map { it.toString() }.orElse("")
                sc == "net.minecraft.client.renderer.ItemBlockRenderTypes" ||
                    (sc == "ItemBlockRenderTypes" && ctx.impMap["ItemBlockRenderTypes"] == "net.minecraft.client.renderer.ItemBlockRenderTypes")
            }
            if (hasSetRenderLayer) {
                val before = method.toString()
                regParam.setType("FMLClientSetupEvent")
                ctx.addImport("net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent")
                if (body.findAll(ReturnStmt::class.java).isEmpty() && method.thrownExceptions.isEmpty()) {
                    val inner = BlockStmt(NodeList(body.statements.map { it.clone() }))
                    val enqueueCall = MethodCallExpr(
                        NameExpr(eventName),
                        "enqueueWork",
                        NodeList(LambdaExpr(NodeList(), inner)),
                    )
                    method.setBody(BlockStmt(NodeList(ExpressionStmt(enqueueCall))))
                }
                ctx.record(
                    ctx.lineOf(method),
                    "Move render-layer setup from unused RegistryEvent.Register handler '${method.nameAsString}' to FMLClientSetupEvent",
                    before,
                    method.toString(),
                    RULE_CLIENT_RENDERING,
                )
                return
            }
        }
        rewriteRegisterEventBody(body, regParam, ctx)
    }

    private fun rewriteRegisterEventBody(
        body: Statement,
        regParam: Parameter,
        ctx: FileRewriteContext,
    ) {
        val typeCit = regParam.type as? ClassOrInterfaceType ?: return
        val regGenericType = typeCit.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<')?.substringAfterLast('.')
        val keyConst = regGenericType?.let { REGISTRY_TYPE_TO_KEY[it] } ?: return
        val eventName = regParam.nameAsString

        val regCalls = body.findAll(MethodCallExpr::class.java).filter { mc ->
            (mc.nameAsString == "register" || mc.nameAsString == "registerAll") &&
                mc.scope.map { sc -> sc is MethodCallExpr && sc.nameAsString == "getRegistry" && sc.scope.map { it.toString() == eventName }.orElse(false) }.orElse(false)
        }
        if (regCalls.isEmpty()) {
            if (body is BlockStmt && body.statements.isNotEmpty()) {
                val firstStr = body.statements[0].toString()
                if ("getRegistryKey()" !in firstStr) {
                    val guardStmt = StaticJavaParser.parseStatement(
                        "if (!$eventName.getRegistryKey().equals(ForgeRegistries.Keys.$keyConst)) return;"
                    )
                    body.statements.add(0, guardStmt)
                    ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
                    ctx.record(
                        ctx.lineOf(guardStmt),
                        "Guard non-registering RegistryEvent.Register handler with RegisterEvent#getRegistryKey() check",
                        "",
                        guardStmt.toString(),
                        RULE_REGISTRIES,
                    )
                }
                val callsGet = body.findAll(MethodCallExpr::class.java).any { it.nameAsString == "get" && it.arguments.isEmpty() }
                if (callsGet) {
                    val encMethod = body.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val subAnn = encMethod?.annotations?.firstOrNull {
                        it is com.github.javaparser.ast.expr.MarkerAnnotationExpr &&
                            (it.nameAsString == "SubscribeEvent" || it.nameAsString == "net.minecraftforge.eventbus.api.SubscribeEvent")
                    }
                    if (subAnn != null) {
                        val beforeAnn = subAnn.toString()
                        val newAnn = StaticJavaParser.parseAnnotation("@SubscribeEvent(priority = EventPriority.LOWEST)")
                        subAnn.replace(newAnn)
                        ctx.addImport("net.minecraftforge.eventbus.api.EventPriority")
                        ctx.record(
                            ctx.lineOf(newAnn),
                            "Run RegisterEvent handler calling .get() at LOWEST priority so registry entries exist",
                            beforeAnn,
                            newAnn.toString(),
                            RULE_REGISTRIES,
                        )
                    }
                }
                val beforeParam = regParam.toString()
                regParam.setType("RegisterEvent")
                ctx.addImport("net.minecraftforge.registries.RegisterEvent")
                ctx.record(ctx.lineOf(regParam), "Change RegistryEvent.Register parameter to RegisterEvent", beforeParam, regParam.toString(), RULE_REGISTRIES)
            }
            return
        }

        val methodNode: com.github.javaparser.ast.Node =
            body.findAncestor(MethodDeclaration::class.java).orElse(null) ?: body
        val localVarNames = methodNode.findAll(VariableDeclarator::class.java).mapTo(HashSet()) { it.nameAsString }

        for (call in regCalls) {
            val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
            val stmtEndLine = stmt.end.map { it.line }.orElse(Int.MAX_VALUE)
            val before = stmt.toString()
            val registerLines = mutableListOf<String>()
            for (arg in call.arguments) {
                val (cleanExprRaw, extractedKey) = unwrapSetRegistryName(arg, ctx)
                val helperKey = extractedKey ?: resolveHelperRegistryKey(cleanExprRaw, ctx)
                val keyExpr = helperKey
                    ?: (cleanExprRaw as? NameExpr)?.let { ctx.extractedRegistryKeys[it.nameAsString] }
                    ?: (cleanExprRaw as? FieldAccessExpr)?.let { ctx.extractedRegistryKeys[it.nameAsString] }
                val cleanExpr = if (cleanExprRaw is AssignExpr && cleanExprRaw.target is NameExpr) {
                    val varName = (cleanExprRaw.target as NameExpr).nameAsString
                    val usedLater = varName !in localVarNames || methodNode.findAll(NameExpr::class.java).any { ne ->
                        ne.nameAsString == varName && ne.begin.map { it.line }.orElse(0) > stmtEndLine
                    }
                    if (!usedLater) cleanExprRaw.value else cleanExprRaw
                } else cleanExprRaw
                if (keyExpr != null) {
                    registerLines += "_regHelper.register($keyExpr, $cleanExpr);"
                } else {
                    val id = cleanExpr.toString().substringBefore('(').substringAfterLast('.').lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifEmpty { "entry" }
                    val modId = ctx.defaultModId ?: "minecraft"
                    ctx.addImport("net.minecraft.resources.ResourceLocation")
                    registerLines += "_regHelper.register(new ResourceLocation(\"$modId\", \"$id\"), $cleanExpr);"
                }
            }
            val blockBody = registerLines.joinToString(" ")
            val newStmt = StaticJavaParser.parseStatement("$eventName.register(ForgeRegistries.Keys.$keyConst, _regHelper -> { $blockBody });")
            stmt.replace(newStmt)
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
            ctx.addImport("net.minecraftforge.registries.RegisterEvent")
            ctx.record(ctx.lineOf(newStmt), "Migrate RegistryEvent.Register#register to RegisterEvent#register", before, newStmt.toString(), RULE_REGISTRIES)
        }

        val beforeParam = regParam.toString()
        regParam.setType("RegisterEvent")
        ctx.addImport("net.minecraftforge.registries.RegisterEvent")
        ctx.record(ctx.lineOf(regParam), "Change RegistryEvent.Register parameter to RegisterEvent", beforeParam, regParam.toString(), RULE_REGISTRIES)
    }

    private fun rewriteDeferredListRegistries(cu: CompilationUnit, ctx: FileRewriteContext) {
        val listFields = mutableMapOf<String, Pair<FieldDeclaration, VariableDeclarator>>()
        for (fd in cu.findAll(FieldDeclaration::class.java)) {
            for (v in fd.variables) {
                val t = v.type as? ClassOrInterfaceType ?: continue
                if (t.nameAsString == "List" && t.typeArguments.isPresent) {
                    listFields[v.nameAsString] = fd to v
                }
            }
        }
        if (listFields.isEmpty()) return

        for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
            val regParam = method.parameters.firstOrNull { isRegistryRegisterEventType(it.type) } ?: continue
            val typeCit = regParam.type as? ClassOrInterfaceType ?: continue
            val regGenericType = typeCit.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<')?.substringAfterLast('.')
            val keyConst = regGenericType?.let { REGISTRY_TYPE_TO_KEY[it] } ?: continue
            val eventName = regParam.nameAsString
            val body = method.body.orElse(null) ?: continue

            val forStmt = body.findAll(com.github.javaparser.ast.stmt.ForEachStmt::class.java).firstOrNull { fs ->
                val colName = fs.iterable.toString().substringAfterLast('.')
                val hasReg = fs.body.findAll(MethodCallExpr::class.java).any { mc ->
                    mc.nameAsString == "register" && mc.arguments.size == 1 &&
                        mc.arguments[0].toString() == fs.variable.variables.firstOrNull()?.nameAsString
                }
                colName in listFields && hasReg
            } ?: continue

            val fieldName = forStmt.iterable.toString().substringAfterLast('.')
            val (fd, v) = listFields[fieldName] ?: continue
            val elemType = (v.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.firstOrNull()?.clone() ?: continue

            // Find `<fieldName>.add(<arg>)` and match extracted registry keys
            var migratedAdds = 0
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "add" && mc.arguments.size == 1 &&
                    mc.scope.map { it.toString().substringAfterLast('.') == fieldName }.orElse(false)
                ) {
                    val elemArg = mc.arguments[0].toString()
                    val keyExpr = ctx.extractedRegistryKeys[elemArg]
                        ?: StaticJavaParser.parseExpression<Expression>("new ResourceLocation(\"${ctx.defaultModId ?: "minecraft"}\", \"${elemArg.lowercase()}\")")
                    val before = mc.toString()
                    mc.setName("put")
                    mc.setArguments(NodeList(keyExpr.clone(), mc.arguments[0].clone()))
                    ctx.addImport("net.minecraft.resources.ResourceLocation")
                    ctx.record(ctx.lineOf(mc), "Record key/value in $fieldName map instead of deferred List.add", before, mc.toString(), RULE_REGISTRIES)
                    migratedAdds++
                }
            }
            if (migratedAdds == 0) continue

            val beforeFd = fd.toString()
            v.setType(StaticJavaParser.parseClassOrInterfaceType("Map<ResourceLocation, $elemType>"))
            v.setInitializer(StaticJavaParser.parseExpression<Expression>("new LinkedHashMap<>()"))
            ctx.addImport("java.util.Map")
            ctx.addImport("java.util.LinkedHashMap")
            ctx.addImport("net.minecraft.resources.ResourceLocation")
            ctx.record(ctx.lineOf(fd), "Upgrade deferred registration List<$elemType> '$fieldName' to Map<ResourceLocation, $elemType>", beforeFd, fd.toString(), RULE_REGISTRIES)

            // Remove `IForgeRegistry<...> registry = event.getRegistry();` local if present
            body.findAll(ExpressionStmt::class.java).filter { es ->
                val s = es.toString()
                "getRegistry()" in s && eventName in s
            }.forEach { it.remove() }

            val beforeLoop = forStmt.toString()
            forStmt.replace(StaticJavaParser.parseStatement("$eventName.register(ForgeRegistries.Keys.$keyConst, _regHelper -> $fieldName.forEach(_regHelper::register));"))
            regParam.setType("RegisterEvent")
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
            ctx.addImport("net.minecraftforge.registries.RegisterEvent")
            ctx.removeImport("net.minecraftforge.registries.IForgeRegistry")
            ctx.record(ctx.lineOf(method), "Convert deferred-list RegistryEvent.Register to RegisterEvent.forEach", beforeLoop, method.nameAsString, RULE_REGISTRIES)
        }
    }

    private fun unwrapSetRegistryName(expr: Expression, ctx: FileRewriteContext): Pair<Expression, Expression?> {
        if (expr is AssignExpr) {
            val rhs = expr.value
            val (cleanRhs, key) = unwrapSetRegistryName(rhs, ctx)
            if (key != null) {
                val updatedAssign = expr.clone()
                updatedAssign.setValue(cleanRhs)
                return updatedAssign to key
            }
            return expr.clone() to null
        }
        if (expr is MethodCallExpr && expr.nameAsString == "setRegistryName") {
            val inner = expr.scope.orElse(null) ?: return expr to null
            val key = buildRegistryKeyExpr(expr.arguments, ctx)
            return inner.clone() to key
        }
        return expr.clone() to null
    }

    private fun resolveHelperRegistryKey(expr: Expression, ctx: FileRewriteContext): Expression? {
        val call = when (expr) {
            is AssignExpr -> expr.value as? MethodCallExpr
            is MethodCallExpr -> expr
            else -> null
        } ?: return null
        val helper = ctx.registryNameHelpers[call.nameAsString to call.arguments.size] ?: return null
        val paramSubst = LinkedHashMap<String, Expression>()
        for (i in helper.paramNames.indices) {
            if (i < call.arguments.size) {
                paramSubst[helper.paramNames[i]] = call.arguments[i].clone()
            }
        }
        val substitutedArgs = NodeList<Expression>()
        for (rawArg in helper.rawArgs) {
            val cloned = rawArg.clone()
            for (ne in cloned.findAll(NameExpr::class.java).toList()) {
                val replacement = paramSubst[ne.nameAsString] ?: continue
                if (ne == cloned) {
                    substitutedArgs.add(replacement.clone())
                } else {
                    ne.replace(replacement.clone())
                }
            }
            if (cloned !is NameExpr || cloned.nameAsString !in paramSubst) {
                substitutedArgs.add(cloned)
            }
        }
        return buildRegistryKeyExpr(substitutedArgs, ctx)
    }

    private fun buildRegistryKeyExpr(args: NodeList<Expression>, ctx: FileRewriteContext): Expression? {
        val defaultModId = ctx.defaultModId
        return when (args.size) {
            1 -> {
                val arg = args[0]
                if (arg is StringLiteralExpr) {
                    ctx.addImport("net.minecraft.resources.ResourceLocation")
                    val v = arg.value
                    if (':' in v) {
                        StaticJavaParser.parseExpression<Expression>("new ResourceLocation(\"${v}\")")
                    } else if (!defaultModId.isNullOrBlank()) {
                        StaticJavaParser.parseExpression<Expression>("new ResourceLocation(\"$defaultModId\", \"${v}\")")
                    } else {
                        StaticJavaParser.parseExpression<Expression>("new ResourceLocation(\"${v}\")")
                    }
                } else {
                    arg.clone()
                }
            }
            2 -> {
                ctx.addImport("net.minecraft.resources.ResourceLocation")
                StaticJavaParser.parseExpression<Expression>("new ResourceLocation(${args[0]}, ${args[1]})")
            }
            else -> null
        }
    }

    private fun isSourceMenuSubclass(fqn: String, ctx: FileRewriteContext, visited: MutableSet<String> = HashSet()): Boolean {
        if (!visited.add(fqn)) return false
        val targetIdx = ctx.sdkContext.targetIndex
        for (parent in ctx.sourceHierarchy[fqn].orEmpty()) {
            val mapped = mapClassFqn(parent, ctx)
            if (mapped == "net.minecraft.world.inventory.AbstractContainerMenu") return true
            if (targetIdx != null && targetIdx.resolveBinaryName(mapped)?.let { targetIdx.isSubtype(it, "net.minecraft.world.inventory.AbstractContainerMenu") } == true) return true
            if (isSourceMenuSubclass(parent, ctx, visited)) return true
        }
        return false
    }

    private fun inferForgeRegistryCollectionField(scopeFqn: String?, ctx: FileRewriteContext): String? {
        if (scopeFqn == null) return null
        val mapped = mapClassFqn(scopeFqn, ctx)
        val targetIndex = ctx.sdkContext.targetIndex
        val ancestors = targetIndex?.resolveBinaryName(mapped)?.let { targetIndex.ancestors(it) }
            ?: listOf(mapped)
        val simpleAncestors = ancestors.map { it.substringAfterLast('.').substringAfterLast('$') }
        for (a in simpleAncestors) {
            when (a) {
                "Block" -> return "BLOCKS"
                "Item" -> return "ITEMS"
                "EntityType" -> return "ENTITY_TYPES"
                "BlockEntityType" -> return "BLOCK_ENTITY_TYPES"
                "SoundEvent" -> return "SOUND_EVENTS"
                "MenuType" -> return "MENU_TYPES"
                "MobEffect" -> return "MOB_EFFECTS"
                "Enchantment" -> return "ENCHANTMENTS"
                "Potion" -> return "POTIONS"
                "Fluid" -> return "FLUIDS"
                "ParticleType" -> return "PARTICLE_TYPES"
                "RecipeSerializer" -> return "RECIPE_SERIALIZERS"
                "RecipeType" -> return "RECIPE_TYPES"
                "Biome" -> return "BIOMES"
                "Attribute" -> return "ATTRIBUTES"
                "VillagerProfession" -> return "VILLAGER_PROFESSIONS"
                "PoiType" -> return "POI_TYPES"
                "Feature" -> return "FEATURES"
                "PaintingVariant" -> return "PAINTING_VARIANTS"
            }
        }
        val simple = scopeFqn.substringAfterLast('.')
        return when {
            simple.endsWith("Block") -> "BLOCKS"
            simple.endsWith("Item") -> "ITEMS"
            else -> null
        }
    }

    // -------------------------------------------------------------------------
    // 4. BiomeLoadingEvent & BiomeDictionary -> Native Forge 1.19 BiomeModifier
    // -------------------------------------------------------------------------

    private fun rewriteBiomeModifiers(ctx: FileRewriteContext) {
        val cu = ctx.cu

        val hasBiomeLoading = cu.imports.any { "BiomeLoadingEvent" in it.nameAsString } ||
            cu.findAll(ClassOrInterfaceType::class.java).any {
                it.nameWithScope == "BiomeLoadingEvent" || it.nameWithScope.endsWith(".BiomeLoadingEvent")
            }
        if (!hasBiomeLoading) {
            rewriteBiomeDictionaryUsage(cu, ctx)
            return
        }

        val modId = ctx.defaultModId ?: "modporter"
        var modifierCounter = 0
        val removedListenerNames = linkedSetOf<String>()

        for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
            val eventParam = method.parameters.firstOrNull {
                val n = it.typeAsString.substringBefore('<')
                n == "BiomeLoadingEvent" || n.endsWith(".BiomeLoadingEvent")
            } ?: continue
            val enclosingCls = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val body = method.body.orElse(null) ?: continue
            val evName = eventParam.nameAsString

            // Multi-parameter helper method (e.g. tryPlaceFeature(BiomeLoadingEvent, ...)) -> rewrite signature in place
            if (method.parameters.size > 1) {
                val beforeSig = method.declarationAsString
                val paramIdx = method.parameters.indexOf(eventParam)
                val newParams = NodeList<Parameter>()
                for ((i, p) in method.parameters.withIndex()) {
                    if (i == paramIdx) {
                        newParams.add(Parameter(StaticJavaParser.parseType("Holder<Biome>"), "_bmBiome"))
                        newParams.add(Parameter(StaticJavaParser.parseType("ModifiableBiomeInfo.BiomeInfo.Builder"), "_bmBuilder"))
                    } else {
                        newParams.add(p)
                    }
                }
                method.setParameters(newParams)
                rewriteBiomeModifierBody(body, evName, ctx)
                ctx.addImport("net.minecraft.core.Holder")
                ctx.addImport("net.minecraft.world.level.biome.Biome")
                ctx.addImport("net.minecraftforge.common.world.ModifiableBiomeInfo")
                ctx.addImport("net.minecraft.tags.BiomeTags")
                ctx.addImport("net.minecraftforge.common.Tags")
                ctx.record(ctx.lineOf(method), "Rewrite BiomeLoadingEvent helper '${method.nameAsString}' to BiomeModifier parameters", beforeSig, method.declarationAsString, RULE_BIOME_MODIFIERS)
                continue
            }

            modifierCounter++
            val ownerTag = enclosingClassChainTag(enclosingCls)
            val baseName = "${ownerTag.lowercase()}_${method.nameAsString.lowercase()}_$modifierCounter"
                .replace(Regex("[^a-z0-9_]+"), "_").trim('_')
            val modifierClassName = "ModporterBiomeModifier_${ownerTag}_$modifierCounter"

            // Rewrite body references inside BiomeLoadingEvent handler -> BiomeModifier#modify(Holder<Biome> biome, Phase phase, ModifiableBiomeInfo.BiomeInfo.Builder builder)
            val clonedBody = body.clone()
            rewriteBiomeModifierBody(clonedBody, evName, ctx)

            // Prepend `if (phase != Phase.ADD) return;`
            val guardedStatements = NodeList<Statement>()
            guardedStatements.add(StaticJavaParser.parseStatement("if (phase != Phase.ADD) return;"))
            guardedStatements.addAll(clonedBody.statements)
            val modifyBody = BlockStmt(guardedStatements)

            // Replace old subscriber method with RegisterEvent registration of Codec.unit(...) + static final INSTANCE + nested BiomeModifier class
            val modifierClass = ClassOrInterfaceDeclaration(
                NodeList(Modifier.publicModifier(), Modifier.staticModifier()),
                false,
                modifierClassName,
            )
            modifierClass.addImplementedType("BiomeModifier")
            modifierClass.addFieldWithInitializer(
                modifierClassName,
                "INSTANCE",
                StaticJavaParser.parseExpression("new $modifierClassName()"),
                Modifier.Keyword.PUBLIC,
                Modifier.Keyword.STATIC,
                Modifier.Keyword.FINAL,
            )
            modifierClass.addFieldWithInitializer(
                "Codec<$modifierClassName>",
                "CODEC",
                StaticJavaParser.parseExpression("Codec.unit(INSTANCE)"),
                Modifier.Keyword.PUBLIC,
                Modifier.Keyword.STATIC,
                Modifier.Keyword.FINAL,
            )

            val modifyMethod = modifierClass.addMethod("modify", Modifier.Keyword.PUBLIC)
            modifyMethod.addAnnotation("Override")
            modifyMethod.addParameter("Holder<Biome>", "_bmBiome")
            modifyMethod.addParameter("Phase", "phase")
            modifyMethod.addParameter("ModifiableBiomeInfo.BiomeInfo.Builder", "_bmBuilder")
            modifyMethod.setBody(modifyBody)

            val codecMethod = modifierClass.addMethod("codec", Modifier.Keyword.PUBLIC)
            codecMethod.addAnnotation("Override")
            codecMethod.setType("Codec<? extends BiomeModifier>")
            codecMethod.setBody(BlockStmt(NodeList(ReturnStmt(NameExpr("CODEC")))))

            enclosingCls.addMember(modifierClass)

            // Convert old `@SubscribeEvent` BiomeLoadingEvent listener to a `Bus.MOD` `RegisterEvent` helper or remove its Forge-bus `@SubscribeEvent`
            val beforeMethod = method.toString()
            method.annotations.removeIf { it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent") }
            val regClassName = "ModporterBiomeModifierRegistrar_${ownerTag}_$modifierCounter"
            val regSubscriber = ClassOrInterfaceDeclaration(
                NodeList(Modifier.publicModifier(), Modifier.staticModifier()),
                false,
                regClassName,
            )
            regSubscriber.addAnnotation(
                StaticJavaParser.parseAnnotation("@Mod.EventBusSubscriber(modid = \"$modId\", bus = Mod.EventBusSubscriber.Bus.MOD)")
            )
            val regMethod = regSubscriber.addMethod("registerModifierSerializer", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
            regMethod.addAnnotation("SubscribeEvent")
            regMethod.addParameter("RegisterEvent", "event")
            regMethod.setBody(
                BlockStmt(
                    NodeList(
                        StaticJavaParser.parseStatement(
                            "event.register(ForgeRegistries.Keys.BIOME_MODIFIER_SERIALIZERS, _reg -> _reg.register(new ResourceLocation(\"$modId\", \"$baseName\"), $modifierClassName.CODEC));"
                        )
                    )
                )
            )
            enclosingCls.addMember(regSubscriber)
            removedListenerNames += method.nameAsString
            method.remove()

            ctx.sdkContext.recordGeneratedJson(
                ctx.project,
                Forge1182SdkContext.JsonEmission(
                    relPath = "data/$modId/forge/biome_modifier/$baseName.json",
                    jsonBody = "{\n  \"type\": \"$modId:$baseName\"\n}\n",
                    description = "Generate native Forge 1.19 BiomeModifier JSON for $modId:$baseName",
                ),
            )

            ctx.addImport("com.mojang.serialization.Codec")
            ctx.addImport("net.minecraft.core.Holder")
            ctx.addImport("net.minecraft.resources.ResourceLocation")
            ctx.addImport("net.minecraft.tags.BiomeTags")
            ctx.addImport("net.minecraft.world.level.biome.Biome")
            ctx.addImport("net.minecraftforge.common.Tags")
            ctx.addImport("net.minecraftforge.common.world.BiomeModifier")
            ctx.addImport("net.minecraftforge.common.world.ModifiableBiomeInfo")
            ctx.addImport("net.minecraftforge.eventbus.api.SubscribeEvent")
            ctx.addImport("net.minecraftforge.fml.common.Mod")
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
            ctx.addImport("net.minecraftforge.registries.RegisterEvent")
            ctx.record(
                ctx.lineOf(enclosingCls),
                "Lower BiomeLoadingEvent listener '${method.nameAsString}' to native Forge 1.19 BiomeModifier ($modId:$baseName)",
                beforeMethod,
                modifierClass.toString(),
                RULE_BIOME_MODIFIERS,
            )
        }

        if (removedListenerNames.isNotEmpty()) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "addListener" && mc.nameAsString != "addGenericListener") continue
                val referencesRemoved = mc.findAll(MethodReferenceExpr::class.java)
                    .any { it.identifier in removedListenerNames }
                if (referencesRemoved) {
                    val stmt = mc.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                    val before = stmt.toString()
                    stmt.remove()
                    ctx.record(ctx.lineOf(mc), "Remove obsolete BiomeLoadingEvent bus listener after BiomeModifier lowering", before, "", RULE_BIOME_MODIFIERS)
                }
            }
        }

        rewriteBiomeDictionaryUsage(cu, ctx)
        ctx.removeImport("net.minecraftforge.event.world.BiomeLoadingEvent")
        ctx.removeImport("net.minecraftforge.common.BiomeDictionary")
    }

    private fun rewriteBiomeDictionaryUsage(cu: CompilationUnit, ctx: FileRewriteContext) {
        val hasInheritedBiomeTagField = ctx.sourceBiomeTagCollectionFields.isNotEmpty() &&
            cu.findAll(TypeDeclaration::class.java).any { td ->
                val queue = ArrayDeque<String>()
                val seen = hashSetOf<String>()
                queue += typeFqn(cu, td)
                var hit = false
                while (queue.isNotEmpty() && !hit) {
                    val cur = queue.removeFirst()
                    if (!seen.add(cur)) continue
                    if (ctx.sourceBiomeTagCollectionFields.any { it.first == cur }) {
                        hit = true
                        break
                    }
                    ctx.sourceHierarchy[cur]?.forEach { queue += it }
                }
                hit
            }
        val usesBiomeDict = cu.imports.any { it.nameAsString == "net.minecraftforge.common.BiomeDictionary" } ||
            cu.findAll(ClassOrInterfaceType::class.java).any { "BiomeDictionary" in it.nameWithScope } ||
            hasInheritedBiomeTagField
        if (!usesBiomeDict) return

        // Rewrite `BiomeDictionary.Type::getType` method references before replacing `BiomeDictionary.Type`
        for (mr in cu.findAll(MethodReferenceExpr::class.java).toList()) {
            if (mr.identifier != "getType") continue
            val scStr = mr.scope.toString()
            if (scStr == "BiomeDictionary.Type" || scStr == "net.minecraftforge.common.BiomeDictionary.Type") {
                val before = mr.toString()
                val rep = StaticJavaParser.parseExpression<Expression>(
                    "_s -> TagKey.create(Registry.BIOME_REGISTRY, new ResourceLocation(\"forge\", (\"is_\" + _s).toLowerCase(Locale.ROOT).replace(\"is_is_\", \"is_\")))"
                )
                mr.replace(rep)
                ctx.addImport("net.minecraft.tags.TagKey")
                ctx.addImport("net.minecraft.core.Registry")
                ctx.addImport("net.minecraft.resources.ResourceLocation")
                ctx.addImport("java.util.Locale")
                ctx.record(ctx.lineOf(rep), "Replace BiomeDictionary.Type::getType with TagKey.create lambda", before, rep.toString(), RULE_BIOME_MODIFIERS)
            }
        }
        // Rewrite `x.getName()` on BiomeDictionary.Type / TagKey<Biome> (including forEach lambda params)
        val biomeTagVars = linkedSetOf<String>()
        for (vd in cu.findAll(VariableDeclarator::class.java)) {
            val t = vd.typeAsString
            if ("BiomeDictionary.Type" in t || "TagKey<Biome>" in t) biomeTagVars += vd.nameAsString
        }
        for (p in cu.findAll(Parameter::class.java)) {
            val t = p.typeAsString
            if ("BiomeDictionary.Type" in t || "TagKey<Biome>" in t) biomeTagVars += p.nameAsString
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getName" || mc.arguments.isNotEmpty()) continue
            val sc = mc.scope.orElse(null) as? NameExpr ?: continue
            val isDirect = sc.nameAsString in biomeTagVars
            val isForEachParam = if (!isDirect) {
                val lam = mc.findAncestor(LambdaExpr::class.java).orElse(null)
                val parentCall = lam?.parentNode?.orElse(null) as? MethodCallExpr
                val colScope = parentCall?.scope?.orElse(null) as? NameExpr
                val colName = colScope?.nameAsString
                val isInheritedBiomeTagCol = if (colName != null && colName !in biomeTagVars) {
                    val encCls = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                    if (encCls != null) {
                        val queue = ArrayDeque<String>()
                        val seen = hashSetOf<String>()
                        queue += typeFqn(cu, encCls)
                        var found = false
                        while (queue.isNotEmpty() && !found) {
                            val cur = queue.removeFirst()
                            if (!seen.add(cur)) continue
                            if ((cur to colName) in ctx.sourceBiomeTagCollectionFields) {
                                found = true
                                break
                            }
                            ctx.sourceHierarchy[cur]?.forEach { queue += it }
                        }
                        found
                    } else false
                } else false
                lam != null && lam.parameters.size == 1 && lam.parameters[0].nameAsString == sc.nameAsString &&
                    parentCall?.nameAsString == "forEach" && (colName in biomeTagVars || isInheritedBiomeTagCol)
            } else false
            if (!isDirect && !isForEachParam) continue
            val before = mc.toString()
            val rep = StaticJavaParser.parseExpression<Expression>("${sc.nameAsString}.location().getPath().replaceFirst(\"^is_\", \"\")")
            mc.replace(rep)
            ctx.record(ctx.lineOf(rep), "Replace BiomeDictionary.Type#getName() with TagKey location path", before, rep.toString(), RULE_BIOME_MODIFIERS)
        }

        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val raw = cit.nameWithScope.substringBefore('<')
            if (raw == "BiomeDictionary.Type" || raw == "net.minecraftforge.common.BiomeDictionary.Type") {
                val before = cit.toString()
                val tagType = StaticJavaParser.parseClassOrInterfaceType("TagKey<Biome>")
                cit.replace(tagType)
                ctx.addImport("net.minecraft.tags.TagKey")
                ctx.addImport("net.minecraft.world.level.biome.Biome")
                ctx.record(ctx.lineOf(tagType), "Replace BiomeDictionary.Type with TagKey<Biome>", before, tagType.toString(), RULE_BIOME_MODIFIERS)
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scStr = mc.scope.map { it.toString() }.orElse("")
            if (mc.nameAsString == "getType" && mc.arguments.size == 1 &&
                (scStr == "BiomeDictionary.Type" || scStr == "net.minecraftforge.common.BiomeDictionary.Type")
            ) {
                val before = mc.toString()
                val arg = mc.arguments[0]
                val replacement = StaticJavaParser.parseExpression<Expression>(
                    "TagKey.create(Registry.BIOME_REGISTRY, new ResourceLocation(\"forge\", (\"is_\" + $arg).toLowerCase(Locale.ROOT).replace(\"is_is_\", \"is_\")))"
                )
                mc.replace(replacement)
                ctx.addImport("net.minecraft.tags.TagKey")
                ctx.addImport("net.minecraft.core.Registry")
                ctx.addImport("net.minecraft.resources.ResourceLocation")
                ctx.addImport("java.util.Locale")
                ctx.record(ctx.lineOf(replacement), "Replace BiomeDictionary.Type.getType(...) with TagKey<Biome>", before, replacement.toString(), RULE_BIOME_MODIFIERS)
            } else if (mc.nameAsString == "getBiomes" && mc.arguments.size == 1 &&
                (scStr == "BiomeDictionary" || scStr == "net.minecraftforge.common.BiomeDictionary")
            ) {
                val before = mc.toString()
                val tagArg = mc.arguments[0]
                val replacement = StaticJavaParser.parseExpression<Expression>(
                    "BuiltinRegistries.BIOME.getTag($tagArg).stream().flatMap(HolderSet.Named::stream).map(h -> h.unwrapKey().orElse(null)).filter(Objects::nonNull).collect(Collectors.toSet())"
                )
                mc.replace(replacement)
                ctx.addImport("net.minecraft.data.BuiltinRegistries")
                ctx.addImport("net.minecraft.core.HolderSet")
                ctx.addImport("java.util.Objects")
                ctx.addImport("java.util.stream.Collectors")
                ctx.record(ctx.lineOf(replacement), "Replace BiomeDictionary.getBiomes(...) with BuiltinRegistries.BIOME.getTag(...) lookup", before, replacement.toString(), RULE_BIOME_MODIFIERS)
            } else if (mc.nameAsString == "getTypes" && mc.arguments.size == 1 &&
                (scStr == "BiomeDictionary" || scStr == "net.minecraftforge.common.BiomeDictionary")
            ) {
                val before = mc.toString()
                val keyArg = mc.arguments[0]
                val replacement = StaticJavaParser.parseExpression<Expression>(
                    "BuiltinRegistries.BIOME.getHolder($keyArg).stream().flatMap(Holder::tags).collect(Collectors.toSet())"
                )
                mc.replace(replacement)
                ctx.addImport("net.minecraft.data.BuiltinRegistries")
                ctx.addImport("net.minecraft.core.Holder")
                ctx.addImport("java.util.stream.Collectors")
                ctx.record(ctx.lineOf(replacement), "Replace BiomeDictionary.getTypes(...) with BuiltinRegistries.BIOME.getHolder(...).tags() lookup", before, replacement.toString(), RULE_BIOME_MODIFIERS)
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scStr = fa.scope.toString()
            if (scStr == "BiomeDictionary.Type" || scStr == "net.minecraftforge.common.BiomeDictionary.Type") {
                val tagExpr = BIOME_DICT_TYPE_TO_TAG[fa.nameAsString]
                    ?: "TagKey.create(Registry.BIOME_REGISTRY, new ResourceLocation(\"forge\", \"is_${fa.nameAsString.lowercase()}\"))"
                val before = fa.toString()
                val rep = StaticJavaParser.parseExpression<Expression>(tagExpr)
                fa.replace(rep)
                if (tagExpr.startsWith("Tags.")) ctx.addImport("net.minecraftforge.common.Tags")
                if (tagExpr.startsWith("BiomeTags.")) ctx.addImport("net.minecraft.tags.BiomeTags")
                if (tagExpr.startsWith("TagKey.")) {
                    ctx.addImport("net.minecraft.tags.TagKey")
                    ctx.addImport("net.minecraft.core.Registry")
                    ctx.addImport("net.minecraft.resources.ResourceLocation")
                }
                ctx.record(ctx.lineOf(rep), "Replace BiomeDictionary.Type.${fa.nameAsString} with $tagExpr", before, rep.toString(), RULE_BIOME_MODIFIERS)
            }
        }
        ctx.removeImport("net.minecraftforge.common.BiomeDictionary")
    }

    private fun rewriteBiomeModifierBody(body: BlockStmt, evName: String, ctx: FileRewriteContext) {
        // `event.getGeneration().addFeature(step, feature)` / `event.getGeneration()` / `event.getSpawns()`
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            val scStr = mc.scope.map { it.toString() }.orElse("")
            if (mc.nameAsString == "addFeature" && scStr == "$evName.getGeneration()") {
                mc.setScope(StaticJavaParser.parseExpression("_bmBuilder.getGenerationSettings()"))
            } else if (mc.nameAsString == "addSpawn" && scStr == "$evName.getSpawns()") {
                mc.setScope(StaticJavaParser.parseExpression("_bmBuilder.getMobSpawnSettings()"))
            } else if (mc.nameAsString == "getFeatures" && scStr == "$evName.getGeneration()") {
                mc.setScope(StaticJavaParser.parseExpression("_bmBuilder.getGenerationSettings()"))
            } else if (mc.nameAsString == "getSpawner" && scStr == "$evName.getSpawns()") {
                mc.setScope(StaticJavaParser.parseExpression("_bmBuilder.getMobSpawnSettings()"))
            } else if (mc.nameAsString == "getGeneration" && mc.arguments.isEmpty() && scStr == evName) {
                mc.replace(StaticJavaParser.parseExpression("_bmBuilder.getGenerationSettings()"))
            } else if (mc.nameAsString == "getSpawns" && mc.arguments.isEmpty() && scStr == evName) {
                mc.replace(StaticJavaParser.parseExpression("_bmBuilder.getMobSpawnSettings()"))
            } else if (mc.nameAsString == "getName" && mc.arguments.isEmpty() && scStr == evName) {
                mc.replace(StaticJavaParser.parseExpression("_bmBiome.unwrapKey().map(ResourceKey::location).orElse(null)"))
                ctx.addImport("net.minecraft.resources.ResourceKey")
            } else if (mc.nameAsString == "hasType" && mc.arguments.size == 2 &&
                (scStr == "BiomeDictionary" || scStr == "net.minecraftforge.common.BiomeDictionary")
            ) {
                val typeStr = mc.arguments[1].toString().substringAfterLast('.')
                val tagExpr = BIOME_DICT_TYPE_TO_TAG[typeStr] ?: "BiomeTags.IS_OVERWORLD"
                mc.replace(StaticJavaParser.parseExpression("_bmBiome.is($tagExpr)"))
                if (tagExpr.startsWith("Tags.")) ctx.addImport("net.minecraftforge.common.Tags")
                ctx.addImport("net.minecraft.tags.BiomeTags")
            } else if (mc.nameAsString == "getTypes" && mc.arguments.size == 1 &&
                (scStr == "BiomeDictionary" || scStr == "net.minecraftforge.common.BiomeDictionary")
            ) {
                mc.replace(StaticJavaParser.parseExpression("_bmBiome.tags().collect(Collectors.toSet())"))
                ctx.addImport("java.util.stream.Collectors")
            } else if (mc.arguments.any { it is NameExpr && it.nameAsString == evName }) {
                val newArgs = NodeList<Expression>()
                for (arg in mc.arguments) {
                    if (arg is NameExpr && arg.nameAsString == evName) {
                        newArgs.add(NameExpr("_bmBiome"))
                        newArgs.add(NameExpr("_bmBuilder"))
                    } else {
                        newArgs.add(arg.clone())
                    }
                }
                mc.setArguments(newArgs)
            }
        }
        // `event.getCategory() == Biome.BiomeCategory.X` or `!=`
        for (bin in body.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            val op = bin.operator
            if (op != com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS &&
                op != com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS
            ) continue
            val lStr = bin.left.toString()
            val rStr = bin.right.toString()
            val catExpr = when {
                lStr == "$evName.getCategory()" -> rStr
                rStr == "$evName.getCategory()" -> lStr
                else -> null
            } ?: continue
            val catName = catExpr.substringAfterLast('.')
            val tag = BIOME_CATEGORY_TO_TAG[catName] ?: "BiomeTags.IS_OVERWORLD"
            val baseCall = "_bmBiome.is($tag)"
            val replacement = if (op == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) "!$baseCall" else baseCall
            bin.replace(StaticJavaParser.parseExpression(replacement))
        }
    }

    // -------------------------------------------------------------------------
    // 5. Events, Event Packages & Client KeyMappings Setup
    // -------------------------------------------------------------------------

    private fun rewriteEventsAndClientSetup(ctx: FileRewriteContext) {
        val cu = ctx.cu

        // `OverlayRegistry.registerOverlayAbove/Top/Bottom(el, name, overlay)` -> `RegisterGuiOverlaysEvent`
        val overlayCalls = mutableListOf<Pair<String, NodeList<Expression>>>()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val scStr = mc.scope.map { it.toString() }.orElse("")
            if ((scStr == "OverlayRegistry" || scStr == "net.minecraftforge.client.gui.OverlayRegistry") &&
                mc.nameAsString in setOf("registerOverlayAbove", "registerOverlayBelow", "registerOverlayTop", "registerOverlayBottom")
            ) {
                val stmt = mc.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                val before = stmt.toString()
                overlayCalls += mc.nameAsString to NodeList(mc.arguments.map { it.clone() })
                stmt.remove()
                ctx.record(ctx.lineOf(mc), "Move OverlayRegistry.${mc.nameAsString} to RegisterGuiOverlaysEvent", before, "RegisterGuiOverlaysEvent", RULE_CLIENT_RENDERING)
            }
        }
        if (overlayCalls.isNotEmpty()) {
            val topCls = cu.types.firstOrNull { it is ClassOrInterfaceDeclaration } as? ClassOrInterfaceDeclaration
            if (topCls != null) {
                val modId = ctx.defaultModId ?: "modporter"
                val holder = ClassOrInterfaceDeclaration(
                    NodeList(Modifier.publicModifier(), Modifier.staticModifier()),
                    false,
                    "ModporterGuiOverlayRegistrar_${enclosingClassChainTag(topCls)}",
                )
                holder.addAnnotation(
                    StaticJavaParser.parseAnnotation("@Mod.EventBusSubscriber(modid = \"$modId\", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)")
                )
                val regMethod = holder.addMethod("registerGuiOverlays", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                regMethod.addAnnotation("SubscribeEvent")
                regMethod.addParameter("RegisterGuiOverlaysEvent", "event")
                val stmts = NodeList<Statement>()
                for ((mName, args) in overlayCalls) {
                    val targetMethod = when (mName) {
                        "registerOverlayAbove" -> "registerAbove"
                        "registerOverlayBelow" -> "registerBelow"
                        "registerOverlayTop" -> "registerAboveAll"
                        "registerOverlayBottom" -> "registerBelowAll"
                        else -> "registerAbove"
                    }
                    val idArgIdx = if (targetMethod == "registerAboveAll" || targetMethod == "registerBelowAll") 0 else 1
                    val renderedArgs = args.mapIndexed { idx, a ->
                        if (a is LambdaExpr && a.parameters.isNotEmpty()) {
                            val clonedLambda = a.clone()
                            val guiParam = clonedLambda.parameters[0].nameAsString
                            for (fa in clonedLambda.findAll(FieldAccessExpr::class.java).toList()) {
                                if (fa.scope.toString() == guiParam) {
                                    when (fa.nameAsString) {
                                        "right_height" -> fa.setName("rightHeight")
                                        "left_height" -> fa.setName("leftHeight")
                                        "minecraft" -> {
                                            fa.replace(StaticJavaParser.parseExpression<Expression>("Minecraft.getInstance()"))
                                            ctx.addImport("net.minecraft.client.Minecraft")
                                        }
                                    }
                                }
                            }
                            clonedLambda.toString()
                        } else {
                            var s = a.toString()
                            s = Regex("""(?:ForgeIngameGui|net\.minecraftforge\.client\.gui\.ForgeIngameGui)\.([A-Z_]+)_ELEMENT""")
                                .replace(s) { m ->
                                    val key = when (val elem = m.groupValues[1]) {
                                        "BOSS_HEALTH" -> "BOSS_EVENT_PROGRESS"
                                        else -> elem
                                    }
                                    "VanillaGuiOverlay.$key.id()"
                                }
                            if (idx == idArgIdx) {
                                if (a is StringLiteralExpr) {
                                    val cleanId = a.value.replace(Regex("^[^:]+:"), "").lowercase().replace(Regex("[^a-z0-9/._-]+"), "_").trim('_').ifEmpty { "overlay" }
                                    "\"$cleanId\""
                                } else {
                                    "($s).replaceFirst(\"^[^:]+:\", \"\").toLowerCase(java.util.Locale.ROOT).replaceAll(\"[^a-z0-9/._-]+\", \"_\")"
                                }
                            } else if (a is StringLiteralExpr) {
                                val cleanId = a.value.lowercase().replace(Regex("[^a-z0-9_.-]+"), "_").trim('_').ifEmpty { "overlay" }
                                "\"$cleanId\""
                            } else s
                        }
                    }
                    stmts += StaticJavaParser.parseStatement("event.$targetMethod(${renderedArgs.joinToString(", ")});")
                }
                regMethod.setBody(BlockStmt(stmts))
                topCls.addMember(holder)
                ctx.addImport("net.minecraftforge.api.distmarker.Dist")
                ctx.addImport("net.minecraftforge.client.event.RegisterGuiOverlaysEvent")
                ctx.addImport("net.minecraftforge.client.gui.overlay.VanillaGuiOverlay")
                ctx.addImport("net.minecraftforge.eventbus.api.SubscribeEvent")
                ctx.addImport("net.minecraftforge.fml.common.Mod")
            }
        }
        ctx.removeImport("net.minecraftforge.client.gui.OverlayRegistry")
        ctx.removeImport("net.minecraftforge.client.gui.ForgeIngameGui")

        // `Gui` / `ForgeIngameGui` field updates (`right_height` -> `rightHeight`, `left_height` -> `leftHeight`, `gui.minecraft` -> `Minecraft.getInstance()`)
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scFqn = resolveExprType(fa.scope, ctx)?.let { mapClassFqn(it, ctx) } ?: continue
            val isGuiType = scFqn == "net.minecraft.client.gui.Gui" ||
                scFqn == "net.minecraftforge.client.gui.overlay.ForgeGui" ||
                scFqn == "net.minecraftforge.client.gui.ForgeIngameGui"
            if (!isGuiType) continue
            when (fa.nameAsString) {
                "right_height" -> {
                    val before = fa.toString()
                    fa.setName("rightHeight")
                    fa.findAncestor(MethodDeclaration::class.java).ifPresent { md ->
                        md.parameters.filter { it.typeAsString.substringAfterLast('.') == "Gui" }.forEach { p ->
                            p.setType("ForgeGui")
                            ctx.addImport("net.minecraftforge.client.gui.overlay.ForgeGui")
                        }
                    }
                    ctx.record(ctx.lineOf(fa), "Update Gui.right_height -> ForgeGui.rightHeight", before, fa.toString(), RULE_CLIENT_RENDERING)
                }
                "left_height" -> {
                    val before = fa.toString()
                    fa.setName("leftHeight")
                    fa.findAncestor(MethodDeclaration::class.java).ifPresent { md ->
                        md.parameters.filter { it.typeAsString.substringAfterLast('.') == "Gui" }.forEach { p ->
                            p.setType("ForgeGui")
                            ctx.addImport("net.minecraftforge.client.gui.overlay.ForgeGui")
                        }
                    }
                    ctx.record(ctx.lineOf(fa), "Update Gui.left_height -> ForgeGui.leftHeight", before, fa.toString(), RULE_CLIENT_RENDERING)
                }
                "minecraft" -> {
                    val before = fa.toString()
                    fa.replace(StaticJavaParser.parseExpression<Expression>("Minecraft.getInstance()"))
                    ctx.addImport("net.minecraft.client.Minecraft")
                    ctx.record(ctx.lineOf(fa), "Replace protected Gui.minecraft with Minecraft.getInstance()", before, "Minecraft.getInstance()", RULE_CLIENT_RENDERING)
                }
            }
        }

        // `ClientRegistry.registerKeyBinding(kb)` -> `RegisterKeyMappingsEvent`
        val keyBindingExprs = mutableListOf<Expression>()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "registerKeyBinding" && mc.arguments.size == 1 &&
                mc.scope.map { it.toString() == "ClientRegistry" || it.toString() == "net.minecraftforge.client.ClientRegistry" }.orElse(false)
            ) {
                val kbExpr = mc.arguments[0].clone()
                val stmt = mc.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
                val before = stmt.toString()
                keyBindingExprs += kbExpr
                stmt.remove()
                ctx.record(ctx.lineOf(mc), "Move ClientRegistry.registerKeyBinding to RegisterKeyMappingsEvent", before, "RegisterKeyMappingsEvent#register($kbExpr)", RULE_EVENTS)
            }
        }
        if (keyBindingExprs.isNotEmpty()) {
            val topCls = cu.types.firstOrNull { it is ClassOrInterfaceDeclaration } as? ClassOrInterfaceDeclaration
            if (topCls != null) {
                val modId = ctx.defaultModId ?: "modporter"
                val holder = ClassOrInterfaceDeclaration(
                    NodeList(Modifier.publicModifier(), Modifier.staticModifier()),
                    false,
                    "ModporterKeyMappingSubscriber_${enclosingClassChainTag(topCls)}",
                )
                holder.addAnnotation(
                    StaticJavaParser.parseAnnotation("@Mod.EventBusSubscriber(modid = \"$modId\", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)")
                )
                val regMethod = holder.addMethod("onRegisterKeyMappings", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                regMethod.addAnnotation("SubscribeEvent")
                regMethod.addParameter("RegisterKeyMappingsEvent", "event")
                val stmts = NodeList<Statement>()
                for (expr in keyBindingExprs) {
                    stmts += StaticJavaParser.parseStatement("event.register($expr);")
                }
                regMethod.setBody(BlockStmt(stmts))
                topCls.addMember(holder)
                ctx.addImport("net.minecraftforge.api.distmarker.Dist")
                ctx.addImport("net.minecraftforge.client.event.RegisterKeyMappingsEvent")
                ctx.addImport("net.minecraftforge.eventbus.api.SubscribeEvent")
                ctx.addImport("net.minecraftforge.fml.common.Mod")
            }
        }
        ctx.removeImport("net.minecraftforge.client.ClientRegistry")

        // Event getter renames: PlayerEvent#getPlayer -> getEntity, LivingEvent#getEntityLiving -> getEntity,
        // LevelEvent/BlockEvent/EntityJoinLevelEvent#getWorld -> getLevel, LivingChangeTargetEvent#getTarget -> getNewTarget
        val targetIndex = ctx.sdkContext.targetIndex
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            val mName = mc.nameAsString
            if (mName !in setOf("getPlayer", "getEntityLiving", "getWorld", "getTarget", "getMatrixStack")) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = resolveExprType(scope, ctx) ?: continue
            val mapped = mapClassFqn(scopeFqn, ctx)
            val bin = targetIndex?.resolveBinaryName(mapped) ?: continue

            val newName = when (mName) {
                "getPlayer" -> if (targetIndex.findMethodByArity(bin, "getPlayer", 0).isEmpty() &&
                    targetIndex.findMethodByArity(bin, "getEntity", 0).isNotEmpty()
                ) "getEntity" else null
                "getEntityLiving" -> if (targetIndex.findMethodByArity(bin, "getEntityLiving", 0).isEmpty() &&
                    targetIndex.findMethodByArity(bin, "getEntity", 0).isNotEmpty()
                ) "getEntity" else null
                "getWorld" -> if (targetIndex.findMethodByArity(bin, "getWorld", 0).isEmpty() &&
                    targetIndex.findMethodByArity(bin, "getLevel", 0).isNotEmpty()
                ) "getLevel" else null
                "getTarget" -> if (targetIndex.isSubtype(bin, "net.minecraftforge.event.entity.living.LivingChangeTargetEvent")) "getNewTarget" else null
                "getMatrixStack" -> if (targetIndex.findMethodByArity(bin, "getMatrixStack", 0).isEmpty() &&
                    targetIndex.findMethodByArity(bin, "getPoseStack", 0).isNotEmpty()
                ) "getPoseStack" else null
                else -> null
            }
            if (newName != null) {
                val before = mc.toString()
                mc.setName(newName)
                ctx.record(ctx.lineOf(mc), "Update Forge 1.19 event accessor $mName() -> $newName()", before, mc.toString(), RULE_EVENTS)
            }
        }

        // `TickEvent.WorldTickEvent.world` -> `.level`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "world") {
                val scFqn = resolveExprType(fa.scope, ctx)?.let { mapClassFqn(it, ctx) } ?: continue
                if (scFqn == "net.minecraftforge.event.TickEvent.LevelTickEvent" ||
                    scFqn == "net.minecraftforge.event.TickEvent.WorldTickEvent"
                ) {
                    val before = fa.toString()
                    fa.setName("level")
                    ctx.record(ctx.lineOf(fa), "Update TickEvent.LevelTickEvent.world -> .level", before, fa.toString(), RULE_EVENTS)
                }
            }
        }
    }

    private fun rewriteGlobalLootModifiers(ctx: FileRewriteContext) {
        val cu = ctx.cu
        val hasGlmSerializer = cu.imports.any { it.nameAsString == "net.minecraftforge.common.loot.GlobalLootModifierSerializer" } ||
            cu.findAll(ClassOrInterfaceType::class.java).any { "GlobalLootModifierSerializer" in it.nameWithScope }
        val extendsLootModifierClasses = cu.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            cls.extendedTypes.any { it.nameWithScope.substringBefore('<').endsWith("LootModifier") }
        }
        for (cls in extendsLootModifierClasses) {
            val modName = cls.nameAsString
            for (md in cls.methods) {
                if (md.nameAsString == "doApply" && md.parameters.size == 2) {
                    val p0 = md.parameters[0]
                    if (p0.typeAsString == "List<ItemStack>" || p0.typeAsString == "java.util.List<ItemStack>") {
                        val before = p0.toString()
                        p0.setType("ObjectArrayList<ItemStack>")
                        ctx.addImport("it.unimi.dsi.fastutil.objects.ObjectArrayList")
                        ctx.record(ctx.lineOf(p0), "Update LootModifier#doApply first parameter to ObjectArrayList<ItemStack>", before, p0.toString(), RULE_GAMEPLAY_API)
                    }
                    val retStr = md.typeAsString
                    if (retStr == "List<ItemStack>" || retStr == "java.util.List<ItemStack>") {
                        val before = md.declarationAsString
                        md.setType("ObjectArrayList<ItemStack>")
                        ctx.addImport("it.unimi.dsi.fastutil.objects.ObjectArrayList")
                        ctx.record(ctx.lineOf(md), "Update LootModifier#doApply return type to ObjectArrayList<ItemStack>", before, md.declarationAsString, RULE_GAMEPLAY_API)
                    }
                }
            }
            val serializerCls = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull { inner ->
                inner.extendedTypes.any { it.nameWithScope.substringBefore('<').endsWith("GlobalLootModifierSerializer") } ||
                    (inner.nameAsString == "Serializer" && inner.methods.any { it.nameAsString == "read" && it.parameters.size == 3 })
            } ?: continue
            val readMethod = serializerCls.methods.firstOrNull { it.nameAsString == "read" && it.parameters.size == 3 } ?: continue
            val retOce = readMethod.findAll(ObjectCreationExpr::class.java).firstOrNull { it.type.nameAsString == modName } ?: continue
            val ctor = cls.constructors.firstOrNull { it.parameters.size == retOce.arguments.size }
            val extraFields = mutableListOf<String>()
            var canLower = true
            for (k in 1 until retOce.arguments.size) {
                val argExpr = retOce.arguments[k]
                val paramName = ctor?.parameters?.getOrNull(k)?.nameAsString
                val assignedField = if (paramName != null) {
                    ctor.body.findAll(AssignExpr::class.java).firstOrNull {
                        it.value is NameExpr && (it.value as NameExpr).nameAsString == paramName
                    }?.target?.toString()?.removePrefix("this.")
                } else null
                if (assignedField == null) {
                    canLower = false
                    break
                }
                val codecPart = extractGsonCodecField(argExpr)
                if (codecPart == null) {
                    canLower = false
                    break
                }
                extraFields += ".and($codecPart.forGetter(m -> m.$assignedField))"
            }
            if (!canLower) continue
            val codecChain = if (extraFields.isEmpty()) {
                "codecStart(inst)"
            } else {
                "codecStart(inst)${extraFields.joinToString("")}"
            }
            val beforeSer = serializerCls.toString()
            serializerCls.remove()
            if (cls.fields.none { it.variables.any { v -> v.nameAsString == "CODEC" } }) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        "public static final com.mojang.serialization.Codec<$modName> CODEC = com.mojang.serialization.codecs.RecordCodecBuilder.create(inst -> $codecChain.apply(inst, $modName::new));"
                    )
                )
            }
            if (cls.methods.none { it.nameAsString == "codec" && it.parameters.isEmpty() }) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        "@Override public com.mojang.serialization.Codec<? extends net.minecraftforge.common.loot.IGlobalLootModifier> codec() { return CODEC; }"
                    )
                )
            }
            ctx.record(ctx.lineOf(cls), "Lower GlobalLootModifierSerializer in $modName to RecordCodecBuilder CODEC + codec()", beforeSer, "CODEC", RULE_GAMEPLAY_API)
        }
        if (hasGlmSerializer) {
            ctx.removeImport("net.minecraftforge.common.loot.GlobalLootModifierSerializer")
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
            if ("GLOBAL_LOOT_MODIFIER_SERIALIZERS" !in mc.arguments[0].toString()) continue
            val bodyNode = mc.arguments[1]
            for (oce in bodyNode.findAll(ObjectCreationExpr::class.java).toList()) {
                val rawType = oce.type.nameWithScope
                if (rawType.endsWith(".Serializer") && oce.arguments.isEmpty()) {
                    val owner = rawType.substringBeforeLast('.')
                    val before = oce.toString()
                    val rep = StaticJavaParser.parseExpression<Expression>("$owner.CODEC")
                    oce.replace(rep)
                    ctx.record(ctx.lineOf(rep), "Replace new $rawType() with $owner.CODEC in GLOBAL_LOOT_MODIFIER_SERIALIZERS registration", before, rep.toString(), RULE_GAMEPLAY_API)
                }
            }
        }
    }

    private fun extractGsonCodecField(expr: Expression): String? {
        if (expr is ObjectCreationExpr && expr.arguments.size == 1 &&
            (expr.type.nameAsString == "ResourceLocation" || expr.type.nameWithScope == "net.minecraft.resources.ResourceLocation")
        ) {
            val inner = expr.arguments[0] as? MethodCallExpr ?: return null
            if (inner.nameAsString == "getAsString" && inner.arguments.size == 2 &&
                inner.scope.map { it.toString() == "GsonHelper" || it.toString().endsWith(".GsonHelper") }.orElse(false)
            ) {
                val key = inner.arguments[1]
                return "net.minecraft.resources.ResourceLocation.CODEC.fieldOf($key)"
            }
        }
        if (expr is MethodCallExpr && expr.arguments.size == 2 &&
            expr.scope.map { it.toString() == "GsonHelper" || it.toString().endsWith(".GsonHelper") }.orElse(false)
        ) {
            val key = expr.arguments[1]
            return when (expr.nameAsString) {
                "getAsString" -> "com.mojang.serialization.Codec.STRING.fieldOf($key)"
                "getAsInt" -> "com.mojang.serialization.Codec.INT.fieldOf($key)"
                "getAsFloat" -> "com.mojang.serialization.Codec.FLOAT.fieldOf($key)"
                "getAsDouble" -> "com.mojang.serialization.Codec.DOUBLE.fieldOf($key)"
                "getAsBoolean" -> "com.mojang.serialization.Codec.BOOL.fieldOf($key)"
                else -> null
            }
        }
        return null
    }

    // -------------------------------------------------------------------------
    // 6. Client Rendering, Models, Fluids, Loot, Items & Commands
    // -------------------------------------------------------------------------

    private fun rewriteClientAndGameplayApis(ctx: FileRewriteContext) {
        val cu = ctx.cu

        // `NetworkHooks.openGui(...)` -> `NetworkHooks.openScreen(...)`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "openGui") {
                val scStr = mc.scope.map { it.toString() }.orElse("")
                val resolvedSc = if (scStr.isNotEmpty()) resolveTypeNameAtNode(scStr, mc, ctx) else null
                if (resolvedSc == "net.minecraftforge.network.NetworkHooks" ||
                    scStr == "net.minecraftforge.network.NetworkHooks"
                ) {
                    val before = mc.toString()
                    mc.setName("openScreen")
                    ctx.record(ctx.lineOf(mc), "Rename NetworkHooks.openGui to NetworkHooks.openScreen", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            }
        }

        // `getContainerItem` / `hasContainerItem` -> `getCraftingRemainingItem` / `hasCraftingRemainingItem`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "getContainerItem" || mc.nameAsString == "hasContainerItem") {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                val mapped = scFqn?.let { mapClassFqn(it, ctx) }
                val isItemOrStack = mapped == "net.minecraft.world.item.ItemStack" ||
                    (mapped != null && ctx.sdkContext.targetIndex?.resolveBinaryName(mapped)?.let {
                        ctx.sdkContext.targetIndex?.isSubtype(it, "net.minecraft.world.item.Item") == true
                    } == true) ||
                    mc.scope.isEmpty
                if (isItemOrStack) {
                    val before = mc.toString()
                    mc.setName(if (mc.nameAsString == "getContainerItem") "getCraftingRemainingItem" else "hasCraftingRemainingItem")
                    ctx.record(ctx.lineOf(mc), "Update 1.19 Item container method to crafting remaining item", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            }
        }
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            if (md.nameAsString == "getContainerItem" || md.nameAsString == "hasContainerItem") {
                val cls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                val clsParents = cls.extendedTypes.mapNotNull { resolveTypeFqn(it, ctx) }
                val isItemSubclass = clsParents.any { p ->
                    val bin = ctx.sdkContext.targetIndex?.resolveBinaryName(mapClassFqn(p, ctx))
                    bin != null && ctx.sdkContext.targetIndex?.isSubtype(bin, "net.minecraft.world.item.Item") == true
                }
                if (isItemSubclass || md.annotations.any { it.nameAsString == "Override" }) {
                    val before = md.declarationAsString
                    md.setName(if (md.nameAsString == "getContainerItem") "getCraftingRemainingItem" else "hasCraftingRemainingItem")
                    ctx.record(ctx.lineOf(md), "Rename Item override getContainerItem/hasContainerItem", before, md.declarationAsString, RULE_GAMEPLAY_API)
                }
            }
        }

        // `new ModelDataMap.Builder()` / `new ModelData.Builder()` -> `ModelData.builder()`
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val raw = oce.type.nameWithScope.substringBefore('<')
            if (raw != "ModelDataMap.Builder" && raw != "ModelData.Builder" &&
                raw != "net.minecraftforge.client.model.data.ModelDataMap.Builder" &&
                raw != "net.minecraftforge.client.model.data.ModelData.Builder"
            ) continue
            if (oce.arguments.isNotEmpty() || oce.anonymousClassBody.isPresent) continue
            val outerRaw = raw.substringBeforeLast('.')
            val outerResolved = resolveTypeNameInFile(outerRaw.substringAfterLast('.'), ctx) ?: outerRaw
            val isProvenModelData = outerResolved == "net.minecraftforge.client.model.data.ModelDataMap" ||
                outerResolved == "net.minecraftforge.client.model.data.ModelData"
            if (!isProvenModelData) continue
            val before = oce.toString()
            val replacement = StaticJavaParser.parseExpression<Expression>("ModelData.builder()")
            oce.replace(replacement)
            ctx.addImport("net.minecraftforge.client.model.data.ModelData")
            ctx.record(ctx.lineOf(replacement), "Replace $raw() constructor with ModelData.builder()", before, "ModelData.builder()", RULE_CLIENT_RENDERING)
        }

        // Concrete AbstractContainerMenu subclasses must implement abstract quickMoveStack(Player, int) in 1.19.2
        val targetIdxMenu = ctx.sdkContext.targetIndex
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.isAbstract) continue
            if (cls.methods.any { it.nameAsString == "quickMoveStack" && it.parameters.size == 2 }) continue
            val extendsMenu = cls.extendedTypes.any { ext ->
                val rawFqn = resolveTypeFqn(ext, ctx)?.substringBefore('<') ?: return@any false
                val mapped = mapClassFqn(rawFqn, ctx)
                mapped == "net.minecraft.world.inventory.AbstractContainerMenu" ||
                    (targetIdxMenu != null && targetIdxMenu.resolveBinaryName(mapped)?.let { targetIdxMenu.isSubtype(it, "net.minecraft.world.inventory.AbstractContainerMenu") } == true) ||
                    isSourceMenuSubclass(rawFqn, ctx)
            }
            if (!extendsMenu) continue
            val methodDecl = StaticJavaParser.parseBodyDeclaration(
                """
                @Override
                public net.minecraft.world.item.ItemStack quickMoveStack(net.minecraft.world.entity.player.Player player, int index) {
                    return net.minecraft.world.item.ItemStack.EMPTY;
                }
                """.trimIndent()
            )
            cls.addMember(methodDecl)
            ctx.record(ctx.lineOf(cls), "Implement required AbstractContainerMenu#quickMoveStack(Player, int) returning ItemStack.EMPTY", cls.nameAsString, "quickMoveStack", RULE_GAMEPLAY_API)
        }

        // `EmptyModelData.INSTANCE` -> `ModelData.EMPTY`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scStr = fa.scope.toString()
            val resolvedSc = resolveTypeNameAtNode(scStr, fa, ctx)
            if (fa.nameAsString == "INSTANCE" &&
                resolvedSc == "net.minecraftforge.client.model.data.EmptyModelData"
            ) {
                val before = fa.toString()
                val mdRef = qualifyTypeRef("net.minecraftforge.client.model.data.ModelData", fa, ctx, expressionContext = true)
                fa.replace(StaticJavaParser.parseExpression("$mdRef.EMPTY"))
                ctx.record(ctx.lineOf(fa), "Replace EmptyModelData.INSTANCE with $mdRef.EMPTY", before, "$mdRef.EMPTY", RULE_CLIENT_RENDERING)
            }
            if (fa.nameAsString == "DUMMY" &&
                resolvedSc == "net.minecraftforge.client.IItemRenderProperties"
            ) {
                val before = fa.toString()
                val extRef = qualifyTypeRef("net.minecraftforge.client.extensions.common.IClientItemExtensions", fa, ctx, expressionContext = true)
                fa.replace(StaticJavaParser.parseExpression("$extRef.DEFAULT"))
                ctx.record(ctx.lineOf(fa), "Replace IItemRenderProperties.DUMMY with $extRef.DEFAULT", before, "$extRef.DEFAULT", RULE_CLIENT_RENDERING)
            }
        }

        // `RenderProperties.get(...)` -> `IClientItemExtensions.of(...)`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "get" &&
                mc.scope.map { resolveTypeNameAtNode(it.toString(), mc, ctx) == "net.minecraftforge.client.RenderProperties" }.orElse(false)
            ) {
                val before = mc.toString()
                val extRef = qualifyTypeRef("net.minecraftforge.client.extensions.common.IClientItemExtensions", mc, ctx, expressionContext = true)
                mc.setScope(StaticJavaParser.parseExpression(extRef))
                mc.setName("of")
                ctx.record(ctx.lineOf(mc), "Replace RenderProperties.get(...) with $extRef.of(...)", before, mc.toString(), RULE_CLIENT_RENDERING)
            }
            if (mc.nameAsString == "getItemStackRenderer" && mc.arguments.isEmpty()) {
                val before = mc.toString()
                mc.setName("getCustomRenderer")
                ctx.record(ctx.lineOf(mc), "Rename getItemStackRenderer() to getCustomRenderer()", before, mc.toString(), RULE_CLIENT_RENDERING)
            }
        }
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            if (md.nameAsString == "getItemStackRenderer" && md.parameters.isEmpty()) {
                val before = md.declarationAsString
                md.setName("getCustomRenderer")
                ctx.record(ctx.lineOf(md), "Rename override getItemStackRenderer() to getCustomRenderer()", before, md.declarationAsString, RULE_CLIENT_RENDERING)
            }
        }
        // `new QuadTransformer(arg)` -> `QuadTransformers.applying(arg)`, `QuadTransformer` -> `IQuadTransformer`, `.processMany(` -> `.process(`
        val quadTransformerVars = linkedSetOf<String>()
        for (vd in cu.findAll(VariableDeclarator::class.java)) {
            val init = vd.initializer.orElse(null)
            val initIsQuad = init is ObjectCreationExpr && (
                init.type.nameWithScope == "QuadTransformer" ||
                    init.type.nameWithScope == "net.minecraftforge.client.model.QuadTransformer"
                )
            val typeIsQuad = vd.typeAsString.substringBefore('<').let {
                it == "QuadTransformer" || it == "net.minecraftforge.client.model.QuadTransformer" ||
                    it == "IQuadTransformer" || it == "net.minecraftforge.client.model.IQuadTransformer"
            }
            if (initIsQuad || typeIsQuad) quadTransformerVars += vd.nameAsString
        }
        val hadQuadTransformerImport = ctx.impMap.values.any { it == "net.minecraftforge.client.model.QuadTransformer" }
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val raw = oce.type.nameWithScope.substringBefore('<')
            val isProvenQuad = raw == "net.minecraftforge.client.model.QuadTransformer" ||
                (raw == "QuadTransformer" && hadQuadTransformerImport)
            if (!isProvenQuad || oce.arguments.size != 1 || oce.anonymousClassBody.isPresent) continue
            val before = oce.toString()
            val arg = oce.arguments[0].clone()
            val replacement = StaticJavaParser.parseExpression<Expression>("QuadTransformers.applying($arg)")
            oce.replace(replacement)
            ctx.addImport("net.minecraftforge.client.model.QuadTransformers")
            ctx.removeImport("net.minecraftforge.client.model.QuadTransformer")
            ctx.record(ctx.lineOf(replacement), "Replace new QuadTransformer(...) with QuadTransformers.applying(...)", before, replacement.toString(), RULE_CLIENT_RENDERING)
        }
        for (cit in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val raw = cit.nameWithScope.substringBefore('<')
            val isProvenQuad = raw == "net.minecraftforge.client.model.QuadTransformer" ||
                (raw == "QuadTransformer" && hadQuadTransformerImport)
            if (!isProvenQuad) continue
            val before = cit.toString()
            cit.replace(StaticJavaParser.parseClassOrInterfaceType("IQuadTransformer"))
            ctx.addImport("net.minecraftforge.client.model.IQuadTransformer")
            ctx.removeImport("net.minecraftforge.client.model.QuadTransformer")
            ctx.record(ctx.lineOf(cit), "Replace QuadTransformer type with IQuadTransformer", before, "IQuadTransformer", RULE_CLIENT_RENDERING)
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "processMany" && mc.arguments.size == 1) {
                val sc = mc.scope.orElse(null)
                val scName = (sc as? NameExpr)?.nameAsString
                val scFqn = sc?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                val isQuadReceiver = (scName != null && scName in quadTransformerVars) ||
                    scFqn == "net.minecraftforge.client.model.QuadTransformer" ||
                    scFqn == "net.minecraftforge.client.model.IQuadTransformer"
                if (isQuadReceiver) {
                    val before = mc.toString()
                    mc.setName("process")
                    ctx.record(ctx.lineOf(mc), "Rename QuadTransformer#processMany to IQuadTransformer#process", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
            if (mc.nameAsString == "getModelRegistry" && mc.arguments.isEmpty()) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                val isModelBake = scFqn == "net.minecraftforge.client.event.ModelBakeEvent" ||
                    scFqn == "net.minecraftforge.client.event.ModelEvent.BakingCompleted" ||
                    scFqn == "net.minecraftforge.client.event.ModelEvent\$BakingCompleted"
                if (isModelBake) {
                    val before = mc.toString()
                    mc.setName("getModels")
                    ctx.record(ctx.lineOf(mc), "Rename ModelEvent.BakingCompleted#getModelRegistry() to getModels()", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
            if (mc.nameAsString == "getData" && mc.arguments.size == 1) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                val isModelData = scFqn == "net.minecraftforge.client.model.data.IModelData" ||
                    scFqn == "net.minecraftforge.client.model.data.ModelData" ||
                    scFqn == "net.minecraftforge.client.model.data.ModelDataMap"
                if (isModelData) {
                    val before = mc.toString()
                    mc.setName("get")
                    ctx.record(ctx.lineOf(mc), "Rename ModelData#getData(...) to get(...)", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
        }

        // `ForgeModelBakery.addSpecialModel(rl)` -> `<RegisterAdditional>.register(rl)`
        var rewroteSpecialModel = false
        val registerAdditionalNames = setOf(
            "ModelRegistryEvent",
            "RegisterAdditional",
            "ModelEvent.RegisterAdditional",
            "net.minecraftforge.client.event.ModelEvent.RegisterAdditional",
        )
        fun rewriteSpecialModelCallsIn(params: NodeList<Parameter>, body: com.github.javaparser.ast.Node) {
            val evParam = params.firstOrNull { p ->
                (p.type as? ClassOrInterfaceType)?.nameWithScope?.substringBefore('<') in registerAdditionalNames
            } ?: return
            for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "addSpecialModel" || mc.arguments.size != 1) continue
                val scStr = mc.scope.map { it.toString() }.orElse("")
                val resolvedSc = if (scStr.isNotEmpty()) resolveTypeNameAtNode(scStr, mc, ctx) else null
                if (resolvedSc != "net.minecraftforge.client.model.ForgeModelBakery") continue
                val before = mc.toString()
                mc.setScope(NameExpr(evParam.nameAsString))
                mc.setName("register")
                rewroteSpecialModel = true
                ctx.record(ctx.lineOf(mc), "Migrate ForgeModelBakery.addSpecialModel to ModelEvent.RegisterAdditional#register", before, mc.toString(), RULE_CLIENT_RENDERING)
            }
        }
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            md.body.ifPresent { rewriteSpecialModelCallsIn(md.parameters, it) }
        }
        for (le in cu.findAll(LambdaExpr::class.java)) {
            rewriteSpecialModelCallsIn(le.parameters, le.body)
        }
        if (rewroteSpecialModel &&
            cu.findAll(NameExpr::class.java).none { it.nameAsString == "ForgeModelBakery" } &&
            cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ForgeModelBakery" }
        ) {
            ctx.removeImport("net.minecraftforge.client.model.ForgeModelBakery")
        }

        // `BakedModel.getQuads(BlockState, Direction, Random, ModelData)` -> `RandomSource` + `@Nullable RenderType`
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            if (md.nameAsString == "getQuads" && md.parameters.size == 4) {
                val p3Name = md.parameters[3].typeAsString.substringBefore('<')
                if (p3Name == "IModelData" || p3Name == "ModelData") {
                    if (isJavaUtilRandomType(md.parameters[2].type, ctx)) {
                        val beforeRand = md.parameters[2].toString()
                        md.parameters[2].setType("RandomSource")
                        ctx.addImport("net.minecraft.util.RandomSource")
                        ctx.record(ctx.lineOf(md.parameters[2]), "Update BakedModel#getQuads Random parameter to RandomSource", beforeRand, md.parameters[2].toString(), RULE_RANDOM_SOURCE)
                    }
                    val before = md.declarationAsString
                    val hasRenderTypeLocal = md.body.map { b ->
                        b.findAll(VariableDeclarator::class.java).any { it.nameAsString == "renderType" }
                    }.orElse(false)
                    val rtParamName = if (hasRenderTypeLocal) "_modporterRenderType" else "renderType"
                    md.addParameter("RenderType", rtParamName)
                    ctx.addImport("net.minecraft.client.renderer.RenderType")
                    ctx.record(ctx.lineOf(md), "Add RenderType parameter to BakedModel#getQuads override", before, md.declarationAsString, RULE_CLIENT_RENDERING)
                }
            }
        }

        // `ItemBlockRenderTypes.canRenderInLayer(state, layer)` -> `ItemBlockRenderTypes.getRenderLayers(state).contains(layer)`
        val targetIdxForRender = ctx.sdkContext.targetIndex
        if (targetIdxForRender != null &&
            targetIdxForRender.findMethodByArity("net.minecraft.client.renderer.ItemBlockRenderTypes", "getRenderLayers", 1).isNotEmpty() &&
            targetIdxForRender.findMethodByArity("net.minecraft.client.renderer.ItemBlockRenderTypes", "canRenderInLayer", 2).isEmpty()
        ) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "canRenderInLayer" || mc.arguments.size != 2) continue
                val scStr = mc.scope.map { it.toString() }.orElse("")
                val resolvedSc = if (scStr.isNotEmpty()) resolveTypeNameAtNode(scStr, mc, ctx) else null
                if (resolvedSc != "net.minecraft.client.renderer.ItemBlockRenderTypes") continue
                val before = mc.toString()
                val arg0 = mc.arguments[0]
                val arg1 = mc.arguments[1]
                val replacement = if (resolveExprType(arg0, ctx) == "net.minecraft.world.level.material.FluidState") {
                    StaticJavaParser.parseExpression<Expression>("($scStr.getRenderLayer($arg0) == $arg1)")
                } else {
                    StaticJavaParser.parseExpression<Expression>("$scStr.getRenderLayers($arg0).contains($arg1)")
                }
                mc.replace(replacement)
                ctx.record(ctx.lineOf(replacement), "Migrate ItemBlockRenderTypes.canRenderInLayer to getRenderLayers(...).contains(...)", before, replacement.toString(), RULE_CLIENT_RENDERING)
            }
        }
        // Rewrite `MinecraftForgeClient.getRenderType()` by threading the enclosing/caller RenderType param
        val hadMfcImport = ctx.impMap.values.any { it == "net.minecraftforge.client.MinecraftForgeClient" }
        fun isMfcGetRenderType(mc: MethodCallExpr): Boolean {
            if (mc.nameAsString != "getRenderType" || mc.arguments.isNotEmpty()) return false
            val scStr = mc.scope.map { it.toString() }.orElse("")
            return scStr == "net.minecraftforge.client.MinecraftForgeClient" ||
                (scStr == "MinecraftForgeClient" && hadMfcImport)
        }
        fun renderTypeParamName(m: MethodDeclaration): String? =
            m.parameters.firstOrNull { p ->
                val t = p.typeAsString.substringBefore('<')
                t == "RenderType" || t == "net.minecraft.client.renderer.RenderType"
            }?.nameAsString
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val helpersWithMfc = cls.methods.filter { m ->
                m.body.map { b -> b.findAll(MethodCallExpr::class.java).any { isMfcGetRenderType(it) } }.orElse(false)
            }
            for (m in helpersWithMfc) {
                val directRt = renderTypeParamName(m)
                if (directRt != null) {
                    for (mc in m.findAll(MethodCallExpr::class.java).toList()) {
                        if (!isMfcGetRenderType(mc)) continue
                        val before = mc.toString()
                        val rep = NameExpr(directRt)
                        mc.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Replace MinecraftForgeClient.getRenderType() with method RenderType parameter", before, directRt, RULE_CLIENT_RENDERING)
                    }
                    continue
                }
                if (!m.isPrivate) continue
                val callSites = cls.findAll(MethodCallExpr::class.java).filter { cs ->
                    cs.nameAsString == m.nameAsString && cs.arguments.size == m.parameters.size &&
                        (cs.scope.isEmpty || cs.scope.get().toString() == "this")
                }
                if (callSites.isEmpty()) continue
                val callerRtBySite = callSites.map { cs ->
                    val enclosing = cs.findAncestor(MethodDeclaration::class.java).orElse(null)
                    enclosing?.let { renderTypeParamName(it) }
                }
                if (callerRtBySite.any { it == null }) continue
                val rtName = "_modporterRenderType"
                m.addParameter("RenderType", rtName)
                ctx.addImport("net.minecraft.client.renderer.RenderType")
                for ((cs, callerRt) in callSites.zip(callerRtBySite)) {
                    cs.addArgument(NameExpr(callerRt!!))
                }
                for (mc in m.findAll(MethodCallExpr::class.java).toList()) {
                    if (!isMfcGetRenderType(mc)) continue
                    val before = mc.toString()
                    val rep = NameExpr(rtName)
                    mc.replace(rep)
                    ctx.record(ctx.lineOf(rep), "Thread RenderType parameter into private helper '${m.nameAsString}' replacing MinecraftForgeClient.getRenderType()", before, rtName, RULE_CLIENT_RENDERING)
                }
            }
        }
        ctx.removeImport("net.minecraftforge.client.MinecraftForgeClient")
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "getQuads" && mc.arguments.size == 4) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) } ?: continue
                val bin = ctx.sdkContext.targetIndex?.resolveBinaryName(mapClassFqn(scFqn, ctx)) ?: continue
                if (ctx.sdkContext.targetIndex?.isSubtype(bin, "net.minecraft.client.resources.model.BakedModel") == true) {
                    val before = mc.toString()
                    mc.addArgument(StaticJavaParser.parseExpression("null"))
                    ctx.record(ctx.lineOf(mc), "Pass trailing null RenderType to BakedModel#getQuads", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
        }

        // `GatherDataEvent` boolean helpers (`includeServer()`, `includeClient()`) remain valid; `ExistingFileHelper` remains valid.
        // `Fluid.getAttributes()` -> `getFluidType()`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "getAttributes" && mc.arguments.isEmpty()) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) } ?: continue
                val bin = ctx.sdkContext.targetIndex?.resolveBinaryName(mapClassFqn(scFqn, ctx)) ?: continue
                if (ctx.sdkContext.targetIndex?.isSubtype(bin, "net.minecraft.world.level.material.Fluid") == true) {
                    val before = mc.toString()
                    mc.setName("getFluidType")
                    ctx.record(ctx.lineOf(mc), "Update Fluid#getAttributes() to getFluidType()", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            }
        }

        // `Entity#getBrightness()` -> `Entity#getLightLevelDependentMagicValue()`
        val targetIdxForEntity = ctx.sdkContext.targetIndex
        if (targetIdxForEntity != null &&
            targetIdxForEntity.findMethodByArity("net.minecraft.world.entity.Entity", "getLightLevelDependentMagicValue", 0).isNotEmpty() &&
            targetIdxForEntity.findMethodByArity("net.minecraft.world.entity.Entity", "getBrightness", 0).isEmpty()
        ) {
            fun isEntityTypeFqn(rawFqn: String?): Boolean {
                if (rawFqn == null) return false
                val visited = linkedSetOf<String>()
                val queue = ArrayDeque<String>()
                queue.addLast(rawFqn)
                while (queue.isNotEmpty()) {
                    val cur = queue.removeFirst()
                    if (!visited.add(cur)) continue
                    val mapped = mapClassFqn(cur, ctx)
                    val bin = targetIdxForEntity.resolveBinaryName(mapped)
                    if (bin != null && targetIdxForEntity.isSubtype(bin, "net.minecraft.world.entity.Entity")) {
                        return true
                    }
                    ctx.sourceHierarchy[cur]?.forEach { queue.addLast(it) }
                    if (cur !in ctx.sourceHierarchy) {
                        val simple = cur.substringAfterLast('.')
                        ctx.sourceHierarchy.keys.firstOrNull { it.endsWith(".$simple") }?.let { k ->
                            ctx.sourceHierarchy[k]?.forEach { queue.addLast(it) }
                        }
                    }
                }
                return false
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getBrightness" || mc.arguments.isNotEmpty()) continue
                val scopeExpr = mc.scope.orElse(null)
                val isEntityReceiver = if (scopeExpr != null) {
                    isEntityTypeFqn(resolveExprType(scopeExpr, ctx))
                } else {
                    val encCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    encCls != null && isSubtypeOfSdk(encCls, "net.minecraft.world.entity.Entity", ctx)
                }
                if (isEntityReceiver) {
                    val before = mc.toString()
                    mc.setName("getLightLevelDependentMagicValue")
                    ctx.record(ctx.lineOf(mc), "Rename Entity#getBrightness() to getLightLevelDependentMagicValue()", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            }
        }

        // `GlobalLootModifierSerializer` handled by rewriteGlobalLootModifiers()

        // IForgeBlock#getToolModifiedState 6-arg -> 4-arg UseOnContext
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            if (md.nameAsString == "getToolModifiedState" && md.parameters.size == 6) {
                val p0Type = md.parameters[0].typeAsString.substringBefore('<').substringAfterLast('.')
                val p1Type = md.parameters[1].typeAsString.substringBefore('<').substringAfterLast('.')
                val p5Type = md.parameters[5].typeAsString.substringBefore('<').substringAfterLast('.')
                if (p0Type == "BlockState" && (p1Type == "Level" || p1Type == "World") && p5Type == "ToolAction") {
                    val stateParam = md.parameters[0].nameAsString
                    val levelParam = md.parameters[1].nameAsString
                    val posParam = md.parameters[2].nameAsString
                    val playerParam = md.parameters[3].nameAsString
                    val stackParam = md.parameters[4].nameAsString
                    val actionParam = md.parameters[5].nameAsString
                    val before = md.declarationAsString
                    val newParams = NodeList(
                        Parameter(md.parameters[0].type.clone(), stateParam),
                        Parameter(StaticJavaParser.parseType("UseOnContext"), "context"),
                        Parameter(md.parameters[5].type.clone(), actionParam),
                        Parameter(StaticJavaParser.parseType("boolean"), "simulate"),
                    )
                    md.setParameters(newParams)
                    md.body.ifPresent { body ->
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "getToolModifiedState" && mc.arguments.size == 6 && mc.scope.map { it is SuperExpr }.orElse(false)) {
                                mc.setArguments(NodeList(NameExpr(stateParam), NameExpr("context"), NameExpr(actionParam), NameExpr("simulate")))
                            }
                        }
                        for (ne in body.findAll(NameExpr::class.java).toList()) {
                            val repExpr = when (ne.nameAsString) {
                                levelParam -> "context.getLevel()"
                                posParam -> "context.getClickedPos()"
                                playerParam -> "context.getPlayer()"
                                stackParam -> "context.getItemInHand()"
                                else -> null
                            } ?: continue
                            ne.replace(StaticJavaParser.parseExpression<Expression>(repExpr))
                        }
                    }
                    ctx.addImport("net.minecraft.world.item.context.UseOnContext")
                    ctx.record(ctx.lineOf(md), "Migrate IForgeBlock#getToolModifiedState 6-arg override to 4-arg UseOnContext", before, md.declarationAsString, RULE_GAMEPLAY_API)
                }
            }
            // IClientItemExtensions#getArmorModel -> getHumanoidArmorModel
            if (md.nameAsString == "getArmorModel" && md.parameters.size == 4) {
                val encOce = md.findAncestor(ObjectCreationExpr::class.java).orElse(null)
                val encCls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val isClientExt = (encOce != null && encOce.type.nameWithScope.substringAfterLast('.') in setOf("IClientItemExtensions", "IItemRenderProperties")) ||
                    (encCls != null && encCls.implementedTypes.any { it.nameWithScope.substringAfterLast('.') in setOf("IClientItemExtensions", "IItemRenderProperties") })
                if (isClientExt) {
                    val before = md.declarationAsString
                    md.setName("getHumanoidArmorModel")
                    ctx.record(ctx.lineOf(md), "Rename IClientItemExtensions#getArmorModel to getHumanoidArmorModel", before, md.declarationAsString, RULE_CLIENT_RENDERING)
                }
            }
        }

        val overlayMap = mapOf(
            "ALL" to "HOTBAR",
            "HOTBAR" to "HOTBAR",
            "CROSSHAIRS" to "CROSSHAIR",
            "BOSSINFO" to "BOSS_EVENT_PROGRESS",
            "HEALTH" to "PLAYER_HEALTH",
            "ARMOR" to "ARMOR_LEVEL",
            "FOOD" to "FOOD_LEVEL",
            "HEALTHMOUNT" to "MOUNT_HEALTH",
            "AIR" to "AIR_LEVEL",
            "JUMPBAR" to "JUMP_BAR",
            "EXPERIENCE" to "EXPERIENCE_BAR",
            "DEBUG" to "DEBUG_TEXT",
            "FPS_GRAPH" to "FPS_GRAPH",
            "POTION_ICONS" to "POTION_ICONS",
            "SUBTITLES" to "SUBTITLES",
            "TEXT" to "TITLE_TEXT",
            "CHAT" to "CHAT_PANEL",
            "PLAYER_LIST" to "PLAYER_LIST",
            "PORTAL" to "PORTAL",
            "HELMET" to "HELMET",
            "VIGNETTE" to "VIGNETTE",
        )
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scStr = fa.scope.toString()
            if (scStr.endsWith("ElementType") && ("RenderGuiOverlayEvent" in scStr || "RenderGameOverlayEvent" in scStr)) {
                val mapped = overlayMap[fa.nameAsString] ?: continue
                val before = fa.toString()
                val rep = StaticJavaParser.parseExpression<Expression>("VanillaGuiOverlay.$mapped.type()")
                fa.replace(rep)
                ctx.addImport("net.minecraftforge.client.gui.overlay.VanillaGuiOverlay")
                ctx.record(ctx.lineOf(rep), "Replace $before with VanillaGuiOverlay.$mapped.type()", before, rep.toString(), RULE_CLIENT_RENDERING)
            }
        }
        val targetIdxApi = ctx.sdkContext.targetIndex
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "withInitial" && mc.arguments.size == 2) {
                fun isModelDataBuilder(expr: Expression): Boolean {
                    val t = resolveExprType(expr, ctx)?.substringBefore('<')
                    if (t != null && ("ModelData.Builder" in t || "ModelData\$Builder" in t || "ModelDataMap.Builder" in t || "ModelDataMap\$Builder" in t)) return true
                    if (expr is MethodCallExpr) {
                        val sc = expr.scope.orElse(null) ?: return false
                        if (expr.nameAsString == "builder" && expr.arguments.isEmpty()) {
                            val scStr = sc.toString()
                            if (scStr == "ModelData" || scStr == "ModelDataMap" ||
                                scStr == "net.minecraftforge.client.model.data.ModelData" ||
                                scStr == "net.minecraftforge.client.model.data.ModelDataMap"
                            ) return true
                        }
                        if ((expr.nameAsString == "withInitial" || expr.nameAsString == "with") && expr.arguments.size == 2) {
                            return isModelDataBuilder(sc)
                        }
                    }
                    return false
                }
                if (mc.scope.map { isModelDataBuilder(it) }.orElse(false)) {
                    val before = mc.toString()
                    mc.setName("with")
                    ctx.record(ctx.lineOf(mc), "Rename ModelData.Builder#withInitial to with", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
            if (mc.nameAsString == "getPartialTicks" && mc.arguments.isEmpty()) {
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                if (scType != null && ("RenderHighlightEvent" in scType || "DrawSelectionEvent" in scType || "RenderGuiOverlayEvent" in scType || "RenderGameOverlayEvent" in scType)) {
                    val before = mc.toString()
                    mc.setName("getPartialTick")
                    ctx.record(ctx.lineOf(mc), "Rename getPartialTicks() to getPartialTick()", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
            if (mc.nameAsString == "getType" && mc.arguments.isEmpty()) {
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                if (scType != null && ("RenderGuiOverlayEvent" in scType || "RenderGameOverlayEvent" in scType)) {
                    val before = mc.toString()
                    mc.setName("getOverlay")
                    ctx.record(ctx.lineOf(mc), "Rename RenderGuiOverlayEvent#getType() to getOverlay()", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
            if (mc.nameAsString == "renderSingleBlock" && mc.arguments.size == 6) {
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                if (scType == "net.minecraft.client.renderer.block.BlockRenderDispatcher") {
                    val before = mc.toString()
                    mc.addArgument(StaticJavaParser.parseExpression("null"))
                    ctx.record(ctx.lineOf(mc), "Pass trailing null RenderType to BlockRenderDispatcher#renderSingleBlock", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
            if (mc.nameAsString == "putBulkData" && mc.arguments.size == 8) {
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                val bin = scType?.let { targetIdxApi?.resolveBinaryName(mapClassFqn(it, ctx)) }
                if (bin != null && targetIdxApi?.isSubtype(bin, "com.mojang.blaze3d.vertex.VertexConsumer") == true) {
                    val before = mc.toString()
                    mc.addArgument(StaticJavaParser.parseExpression("false"))
                    ctx.record(ctx.lineOf(mc), "Pass trailing false readExistingColor to VertexConsumer#putBulkData", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            }
            if (mc.nameAsString == "matchesBlock" &&
                mc.scope.map { it.toString() == "BlockPredicate" || it.toString().endsWith(".BlockPredicate") }.orElse(false)
            ) {
                val before = mc.toString()
                if (mc.arguments.size == 2) {
                    val blockArg = mc.arguments[0].clone()
                    val posArg = mc.arguments[1].clone()
                    mc.setName("matchesBlocks")
                    mc.setArguments(NodeList(posArg, blockArg))
                } else if (mc.arguments.size == 1) {
                    mc.setName("matchesBlocks")
                }
                ctx.record(ctx.lineOf(mc), "Replace BlockPredicate.matchesBlock with matchesBlocks", before, mc.toString(), RULE_GAMEPLAY_API)
            }
            if (targetIdxApi != null && mc.arguments.isNotEmpty()) {
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                if (scType != null && ctx.sdkContext.isCatalogPackage(scType)) {
                    val bin = targetIdxApi.resolveBinaryName(scType)
                    if (bin != null) {
                        val methodSig = targetIdxApi.findMethodByArity(bin, mc.nameAsString, mc.arguments.size)
                            .firstOrNull { it.signature != null }?.signature
                        if (methodSig != null && "Ljava/util/Map<Ljava/lang/String;L" in methodSig) {
                            val mapWrapperRegex = Regex("""^Ljava/util/Map<Ljava/lang/String;L([A-Za-z0-9_$/]+)(?:<[^>]*>)?;>;$""")
                            val paramSigs = parseGenericSigParams(methodSig)
                            for ((idx, pSig) in paramSigs.withIndex()) {
                                val wm = mapWrapperRegex.matchEntire(pSig) ?: continue
                                val wrapperInternal = wm.groupValues[1]
                                val wrapperBin = wrapperInternal.replace('/', '.')
                                if (!ctx.sdkContext.isCatalogPackage(wrapperBin)) continue
                                val wrapperSimple = wrapperBin.substringAfterLast('.').substringAfterLast('$')
                                val wrapperPkg = wrapperBin.substringBeforeLast('.')
                                val factories = targetIdxApi.findStaticFactoriesInPackage(
                                    wrapperPkg,
                                    "(Ljava/lang/Class;Ljava/lang/Object;)L$wrapperInternal;",
                                )
                                if (factories.size != 1) continue
                                val factory = factories.single()
                                val factorySimple = factory.owner.substringAfterLast('.').substringAfterLast('$')
                                val arg = mc.arguments[idx]
                                val argType = resolveExprType(arg, ctx)
                                if (argType != null && "Map" in argType && wrapperSimple !in argType) {
                                    val before = arg.toString()
                                    val wrapped = StaticJavaParser.parseExpression<Expression>(
                                        "$arg.entrySet().stream().collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey, _e -> $factorySimple.${factory.name}(_e.getValue().getClass(), _e.getValue())))"
                                    )
                                    arg.replace(wrapped)
                                    ctx.addImport(factory.owner.replace('$', '.'))
                                    ctx.record(ctx.lineOf(wrapped), "Adapt Map<String, Object> to Map<String, $wrapperSimple<?>> via $factorySimple.${factory.name}", before, wrapped.toString(), RULE_CATALOG_APIS)
                                }
                            }
                        }
                    }
                }
            }
        }

        val modIdForArgs = ctx.defaultModId ?: "modporter"
        var argTypeCounter = 0
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "register" || mc.arguments.size != 3) continue
            if (!mc.scope.map { it.toString() == "ArgumentTypes" || it.toString() == "net.minecraft.commands.synchronization.ArgumentTypes" }.orElse(false)) continue
            val stmt = mc.findAncestor(ExpressionStmt::class.java).orElse(null) ?: continue
            val encCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val serOce = mc.arguments[2] as? ObjectCreationExpr ?: continue
            if (!serOce.type.nameAsString.endsWith("EmptyArgumentSerializer") || serOce.arguments.size != 1) continue
            argTypeCounter++
            val idArg = mc.arguments[0].clone()
            val clsArg = mc.arguments[1].clone()
            val supArg = serOce.arguments[0].clone()
            val helperClsName = "ModporterArgumentTypes_${encCls.nameAsString}_$argTypeCounter"
            val before = stmt.toString()
            val helperDecl = StaticJavaParser.parseBodyDeclaration(
                """
                @Mod.EventBusSubscriber(modid = "$modIdForArgs", bus = Mod.EventBusSubscriber.Bus.MOD)
                public static final class $helperClsName {
                    @SubscribeEvent
                    public static void registerArgumentTypes(RegisterEvent event) {
                        event.register(ForgeRegistries.Keys.COMMAND_ARGUMENT_TYPES, _reg -> _reg.register(new ResourceLocation($idArg), ArgumentTypeInfos.registerByClass($clsArg, SingletonArgumentInfo.contextFree($supArg))));
                    }
                }
                """.trimIndent()
            )
            encCls.addMember(helperDecl)
            stmt.remove()
            ctx.addImport("net.minecraft.commands.synchronization.ArgumentTypeInfos")
            ctx.addImport("net.minecraft.commands.synchronization.SingletonArgumentInfo")
            ctx.addImport("net.minecraft.resources.ResourceLocation")
            ctx.addImport("net.minecraftforge.eventbus.api.SubscribeEvent")
            ctx.addImport("net.minecraftforge.fml.common.Mod")
            ctx.addImport("net.minecraftforge.registries.ForgeRegistries")
            ctx.addImport("net.minecraftforge.registries.RegisterEvent")
            ctx.removeImport("net.minecraft.commands.synchronization.ArgumentTypes")
            ctx.removeImport("net.minecraft.commands.synchronization.EmptyArgumentSerializer")
            ctx.record(ctx.lineOf(encCls), "Lower ArgumentTypes.register(...) to RegisterEvent(COMMAND_ARGUMENT_TYPES)", before, helperClsName, RULE_REGISTRIES)
        }

        // `LocationPredicate.inFeature(...)` -> `LocationPredicate.inStructure(...)`
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "nextFloat" && mc.arguments.size == 1) {
                val scExprRaw = mc.scope.orElse(null)
                // Prefer the live AST declaration type over cached pre-rewrite symbol-solver results
                // because rewriteRandomSource() may have promoted a java.util.Random local/field in place.
                val liveDeclType = when (scExprRaw) {
                    is NameExpr -> {
                        val name = scExprRaw.nameAsString
                        val encMethod = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val encCls = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                        val paramCit = encMethod?.parameters?.firstOrNull { it.nameAsString == name }?.type as? ClassOrInterfaceType
                        val localCit = encMethod?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == name }?.type as? ClassOrInterfaceType
                        val fieldCit = encCls?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == name }?.type as? ClassOrInterfaceType
                        (paramCit ?: localCit ?: fieldCit)?.let { resolveTypeFqn(it, ctx)?.substringBefore('<')?.trim() }
                    }
                    is FieldAccessExpr -> {
                        val encCls = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                        if (scExprRaw.scope is ThisExpr) {
                            (encCls?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == scExprRaw.nameAsString }?.type as? ClassOrInterfaceType)
                                ?.let { resolveTypeFqn(it, ctx)?.substringBefore('<')?.trim() }
                        } else null
                    }
                    else -> null
                }
                val scTypeRaw = liveDeclType ?: scExprRaw?.let { resolveExprType(it, ctx)?.substringBefore('<')?.trim() }
                val scType = if (scTypeRaw == null) null
                else if ('.' in scTypeRaw) scTypeRaw
                else resolveTypeNameAtNode(scTypeRaw, scExprRaw!!, ctx)
                val isMcRandomSource = scType in MC_RANDOM_SOURCE_FQNS || (
                    scType != null &&
                        ctx.sdkContext.targetIndex?.resolveBinaryName(mapClassFqn(scType, ctx))?.let {
                            ctx.sdkContext.targetIndex?.isSubtype(it, "net.minecraft.util.RandomSource") == true
                        } == true
                    )
                if (isMcRandomSource) {
                    val before = mc.toString()
                    val scExpr = mc.scope.get().clone()
                    val bound = mc.arguments[0].clone()
                    val rep = StaticJavaParser.parseExpression<Expression>("($scExpr.nextFloat() * ($bound))")
                    mc.replace(rep)
                    ctx.record(ctx.lineOf(rep), "Adapt Java 17 Random#nextFloat(bound) to RandomSource#nextFloat() * bound", before, rep.toString(), RULE_RANDOM_SOURCE)
                    continue
                }
            }
            if (mc.nameAsString == "hasResource" && mc.arguments.size == 1) {
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                val bin = scType?.let { targetIdxApi?.resolveBinaryName(mapClassFqn(it, ctx)) }
                val isRm = scType == "net.minecraft.server.packs.resources.ResourceManager" ||
                    scType == "net.minecraft.server.packs.resources.ResourceProvider" ||
                    (bin != null && targetIdxApi?.isSubtype(bin, "net.minecraft.server.packs.resources.ResourceProvider") == true)
                if (isRm) {
                    val before = mc.toString()
                    val scExpr = mc.scope.get().clone()
                    val arg0 = mc.arguments[0].clone()
                    val rep = StaticJavaParser.parseExpression<Expression>("$scExpr.getResource($arg0).isPresent()")
                    mc.replace(rep)
                    ctx.record(ctx.lineOf(rep), "Replace ResourceManager#hasResource with getResource().isPresent()", before, rep.toString(), RULE_GAMEPLAY_API)
                    continue
                }
            }
            if (mc.nameAsString == "getInputStream" && mc.arguments.isEmpty()) {
                val scCall = mc.scope.orElse(null) as? MethodCallExpr
                if (scCall != null && scCall.nameAsString == "getResource" && scCall.arguments.size == 1) {
                    val rmType = scCall.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                    val bin = rmType?.let { targetIdxApi?.resolveBinaryName(mapClassFqn(it, ctx)) }
                    val isRm = rmType == "net.minecraft.server.packs.resources.ResourceManager" ||
                        rmType == "net.minecraft.server.packs.resources.ResourceProvider" ||
                        (bin != null && targetIdxApi?.isSubtype(bin, "net.minecraft.server.packs.resources.ResourceProvider") == true)
                    if (isRm) {
                        val before = mc.toString()
                        val rmExpr = scCall.scope.get().clone()
                        val arg0 = scCall.arguments[0].clone()
                        val rep = StaticJavaParser.parseExpression<Expression>("$rmExpr.getResource($arg0).orElseThrow().open()")
                        mc.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Replace ResourceManager#getResource().getInputStream() with getResource().orElseThrow().open()", before, rep.toString(), RULE_GAMEPLAY_API)
                        continue
                    }
                }
            }
            if (mc.nameAsString == "listResources" && mc.arguments.size == 2) {
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx)?.substringBefore('<') }
                val bin = scType?.let { targetIdxApi?.resolveBinaryName(mapClassFqn(it, ctx)) }
                val isRm = scType == "net.minecraft.server.packs.resources.ResourceManager" ||
                    (bin != null && targetIdxApi?.isSubtype(bin, "net.minecraft.server.packs.resources.ResourceManager") == true)
                if (isRm) {
                    val pred = mc.arguments[1] as? LambdaExpr
                    if (pred != null && pred.parameters.size == 1) {
                        val pName = pred.parameters[0].nameAsString
                        val stringMethods = setOf("endsWith", "startsWith", "contains", "equals", "equalsIgnoreCase", "matches", "indexOf", "lastIndexOf")
                        for (inner in pred.body.findAll(MethodCallExpr::class.java).toList()) {
                            val isc = inner.scope.orElse(null) as? NameExpr ?: continue
                            if (isc.nameAsString == pName && inner.nameAsString in stringMethods) {
                                val before = inner.toString()
                                inner.setScope(StaticJavaParser.parseExpression("$pName.getPath()"))
                                ctx.record(ctx.lineOf(inner), "Adapt ResourceManager#listResources predicate parameter from String to ResourceLocation#getPath()", before, inner.toString(), RULE_GAMEPLAY_API)
                            }
                        }
                    }
                    val parent = mc.parentNode.orElse(null)
                    val expectsCollection = (parent is ForEachStmt && parent.iterable === mc) ||
                        (parent is VariableDeclarator && parent.typeAsString.let { it.startsWith("Collection<") || it.startsWith("List<") || it.startsWith("Set<") })
                    if (expectsCollection) {
                        val before = mc.toString()
                        val keySetCall = StaticJavaParser.parseExpression<Expression>("$before.keySet()")
                        mc.replace(keySetCall)
                        ctx.record(ctx.lineOf(keySetCall), "Append .keySet() to ResourceManager#listResources() for ResourceLocation iteration", before, keySetCall.toString(), RULE_GAMEPLAY_API)
                        continue
                    }
                }
            }
            if (mc.nameAsString == "inFeature" &&
                mc.scope.map {
                    resolveTypeNameAtNode(it.toString(), mc, ctx) == "net.minecraft.advancements.critereon.LocationPredicate"
                }.orElse(false)
            ) {
                val before = mc.toString()
                mc.setName("inStructure")
                ctx.record(ctx.lineOf(mc), "Rename LocationPredicate.inFeature to LocationPredicate.inStructure", before, mc.toString(), RULE_GAMEPLAY_API)
            } else if (mc.nameAsString == "findNearestMapFeature") {
                val before = mc.toString()
                mc.setName("findNearestMapStructure")
                ctx.record(ctx.lineOf(mc), "Rename ChunkGenerator#findNearestMapFeature to findNearestMapStructure", before, mc.toString(), RULE_GAMEPLAY_API)
            } else if (mc.nameAsString == "generateFeatures" && mc.arguments.isEmpty()) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                if (scFqn == "net.minecraft.world.level.levelgen.WorldGenSettings" ||
                    mc.scope.map { "worldGenSettings" in it.toString() }.orElse(false)
                ) {
                    val before = mc.toString()
                    mc.setName("generateStructures")
                    ctx.record(ctx.lineOf(mc), "Rename WorldGenSettings#generateFeatures to generateStructures", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            } else if (mc.nameAsString in setOf("getBaseHeight", "getFirstOccupiedHeight", "getFirstFreeHeight") &&
                mc.arguments.size == 4
            ) {
                val enclosingMethod = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                val genCtxParam = enclosingMethod?.parameters?.firstOrNull {
                    it.typeAsString.substringBefore('<').endsWith("GenerationContext")
                }?.nameAsString
                if (genCtxParam != null) {
                    val before = mc.toString()
                    mc.addArgument(StaticJavaParser.parseExpression<Expression>("$genCtxParam.randomState()"))
                    ctx.record(ctx.lineOf(mc), "Pass RandomState to ChunkGenerator#${mc.nameAsString}", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            } else if (mc.nameAsString == "getItemInHandRenderer" && mc.arguments.isEmpty()) {
                val sc = mc.scope.orElse(null)
                val scStr = sc?.toString()
                if (scStr == "Minecraft.getInstance()" ||
                    scStr == "net.minecraft.client.Minecraft.getInstance()" ||
                    resolveExprType(sc ?: continue, ctx) == "net.minecraft.client.Minecraft"
                ) {
                    val before = mc.toString()
                    mc.setScope(StaticJavaParser.parseExpression<Expression>("$scStr.getEntityRenderDispatcher()"))
                    ctx.record(ctx.lineOf(mc), "Route Minecraft#getItemInHandRenderer through getEntityRenderDispatcher()", before, mc.toString(), RULE_CLIENT_RENDERING)
                }
            } else if (mc.nameAsString == "addProvider" && mc.arguments.size == 1) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                if (scFqn == "net.minecraft.data.DataGenerator" || scFqn == "DataGenerator") {
                    val before = mc.toString()
                    val arg0 = mc.arguments[0].clone()
                    mc.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>("true"), arg0))
                    ctx.record(ctx.lineOf(mc), "Pass boolean run flag to DataGenerator#addProvider(boolean, DataProvider)", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            }
        }

        // `ICondition#test()` -> `ICondition#test(ICondition.IContext context)`
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!isSubtypeOfSdk(cls, "net.minecraftforge.common.crafting.conditions.ICondition", ctx)) continue
            for (md in cls.methods) {
                if (md.nameAsString == "test" && md.parameters.isEmpty()) {
                    val before = md.declarationAsString
                    md.addParameter("ICondition.IContext", "context")
                    md.body.ifPresent { body ->
                        for (innerCall in body.findAll(MethodCallExpr::class.java)) {
                            if (innerCall.nameAsString == "test" && innerCall.arguments.isEmpty()) {
                                val scFqn = innerCall.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                                if (scFqn == "net.minecraftforge.common.crafting.conditions.ICondition") {
                                    innerCall.addArgument(NameExpr("context"))
                                }
                            }
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Update ICondition#test() to test(ICondition.IContext)", before, md.declarationAsString, RULE_GAMEPLAY_API)
                }
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "test" && mc.arguments.isEmpty()) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                if (scFqn == "net.minecraftforge.common.crafting.conditions.ICondition") {
                    val inIContextTest = mc.findAncestor(MethodDeclaration::class.java)
                        .map { m -> m.nameAsString == "test" && m.parameters.any { "IContext" in it.typeAsString } }
                        .orElse(false)
                    val ctxExpr = if (inIContextTest) "context" else "ICondition.IContext.EMPTY"
                    val before = mc.toString()
                    mc.addArgument(StaticJavaParser.parseExpression<Expression>(ctxExpr))
                    ctx.addImport("net.minecraftforge.common.crafting.conditions.ICondition")
                    ctx.record(ctx.lineOf(mc), "Pass ICondition.IContext to ICondition#test", before, mc.toString(), RULE_GAMEPLAY_API)
                }
            }
        }

        // `Biome.getBiomeCategory(holder)` comparisons -> `holder.is(BiomeTags/Tags.Biomes)`
        val biomeCatVars = linkedMapOf<String, Expression>()
        for (vd in cu.findAll(VariableDeclarator::class.java).toList()) {
            val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (init.nameAsString == "getBiomeCategory" && init.arguments.size == 1 &&
                init.scope.map { it.toString().substringAfterLast('.') == "Biome" }.orElse(false)
            ) {
                biomeCatVars[vd.nameAsString] = init.arguments[0].clone()
                vd.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                    val before = stmt.toString()
                    stmt.remove()
                    ctx.record(ctx.lineOf(vd), "Inline removed Biome.getBiomeCategory local variable '${vd.nameAsString}'", before, "", RULE_GAMEPLAY_API)
                }
            }
        }
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            val op = bin.operator
            if (op != com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS &&
                op != com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS
            ) continue
            fun extractCat(e: Expression): String? {
                val s = e.toString()
                return if ("BiomeCategory." in s) s.substringAfterLast('.') else null
            }
            fun extractHolder(e: Expression): Expression? {
                if (e is NameExpr && e.nameAsString in biomeCatVars) return biomeCatVars[e.nameAsString]
                if (e is MethodCallExpr && e.nameAsString == "getBiomeCategory" && e.arguments.size == 1) return e.arguments[0]
                return null
            }
            val (holder, catName) = (extractHolder(bin.left) to extractCat(bin.right)).takeIf { it.first != null && it.second != null }
                ?: (extractHolder(bin.right) to extractCat(bin.left)).takeIf { it.first != null && it.second != null }
                ?: continue
            val tag = BIOME_CATEGORY_TO_TAG[catName!!] ?: "BiomeTags.IS_OVERWORLD"
            val before = bin.toString()
            val callStr = "$holder.is($tag)"
            val rep = StaticJavaParser.parseExpression<Expression>(if (op == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) "!$callStr" else callStr)
            bin.replace(rep)
            if (tag.startsWith("Tags.")) ctx.addImport("net.minecraftforge.common.Tags")
            if (tag.startsWith("BiomeTags.")) ctx.addImport("net.minecraft.tags.BiomeTags")
            ctx.record(ctx.lineOf(rep), "Replace Biome.BiomeCategory.$catName check with biome.is($tag)", before, rep.toString(), RULE_GAMEPLAY_API)
        }

        // `new ItemInHandLayer<>(this)` -> `new ItemInHandLayer<>(this, ctx.getItemInHandRenderer())`
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val tName = oce.type.nameWithScope.substringBefore('<')
            if ((tName == "ItemInHandLayer" || tName.endsWith(".ItemInHandLayer")) && oce.arguments.size == 1) {
                val enclosingCtor = oce.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                val ctxParam = enclosingCtor?.parameters?.firstOrNull {
                    it.typeAsString.substringBefore('<').endsWith("Context")
                }?.nameAsString
                val rendererArg = if (ctxParam != null) {
                    "$ctxParam.getItemInHandRenderer()"
                } else {
                    ctx.addImport("net.minecraft.client.Minecraft")
                    "Minecraft.getInstance().getEntityRenderDispatcher().getItemInHandRenderer()"
                }
                val before = oce.toString()
                oce.addArgument(StaticJavaParser.parseExpression<Expression>(rendererArg))
                ctx.record(ctx.lineOf(oce), "Pass ItemInHandRenderer to ItemInHandLayer constructor", before, oce.toString(), RULE_CLIENT_RENDERING)
            } else if ((tName == "AbstractTickableSoundInstance" || tName == "AbstractSoundInstance") && oce.arguments.size == 2) {
                val before = oce.toString()
                oce.addArgument(StaticJavaParser.parseExpression<Expression>("SoundInstance.createUnseededRandom()"))
                ctx.addImport("net.minecraft.client.resources.sounds.SoundInstance")
                ctx.record(ctx.lineOf(oce), "Pass SoundInstance.createUnseededRandom() to $tName", before, oce.toString(), RULE_CLIENT_RENDERING)
            }
        }

        // `super(sound, source)` in AbstractTickableSoundInstance / AbstractSoundInstance subclasses
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isSoundInstance = cls.extendedTypes.any {
                val n = it.nameWithScope.substringBefore('<')
                n == "AbstractTickableSoundInstance" || n == "AbstractSoundInstance" ||
                    n.endsWith(".AbstractTickableSoundInstance") || n.endsWith(".AbstractSoundInstance")
            }
            if (!isSoundInstance) continue
            for (ctor in cls.constructors) {
                val superStmt = ctor.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)
                    .firstOrNull { !it.isThis && it.arguments.size == 2 } ?: continue
                val before = superStmt.toString()
                superStmt.addArgument(StaticJavaParser.parseExpression<Expression>("SoundInstance.createUnseededRandom()"))
                ctx.addImport("net.minecraft.client.resources.sounds.SoundInstance")
                ctx.record(ctx.lineOf(superStmt), "Pass SoundInstance.createUnseededRandom() to sound instance super()", before, superStmt.toString(), RULE_CLIENT_RENDERING)
            }
        }

        // `Mob#populateDefaultEquipmentSlots(DifficultyInstance)` / `populateDefaultEquipmentEnchantments(DifficultyInstance)`
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            if (md.nameAsString !in setOf("populateDefaultEquipmentSlots", "populateDefaultEquipmentEnchantments") ||
                md.parameters.size != 1
            ) continue
            val p0Name = md.parameters[0].typeAsString.substringBefore('<').substringAfterLast('.')
            if (p0Name != "DifficultyInstance") continue
            val cls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (!isSubtypeOfSdk(cls, "net.minecraft.world.entity.Mob", ctx)) continue
            val before = md.declarationAsString
            md.parameters.addFirst(StaticJavaParser.parseParameter("RandomSource randomSource"))
            ctx.addImport("net.minecraft.util.RandomSource")
            md.body.ifPresent { body ->
                for (scCall in body.findAll(MethodCallExpr::class.java)) {
                    if (scCall.nameAsString == md.nameAsString &&
                        scCall.arguments.size == 1 &&
                        scCall.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                    ) {
                        val arg0 = scCall.arguments[0].clone()
                        scCall.setArguments(NodeList(NameExpr("randomSource"), arg0))
                    }
                }
            }
            ctx.record(ctx.lineOf(md), "Prepend RandomSource parameter to Mob#${md.nameAsString}", before, md.declarationAsString, RULE_RANDOM_SOURCE)
        }
        // 1-arg `this.populateDefaultEquipment*(diff)` / `super.populateDefaultEquipment*(diff)` call sites inside Mob subclasses
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString !in setOf("populateDefaultEquipmentSlots", "populateDefaultEquipmentEnchantments") ||
                mc.arguments.size != 1
            ) continue
            val cls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (!isSubtypeOfSdk(cls, "net.minecraft.world.entity.Mob", ctx)) continue
            val scopeExpr = mc.scope.orElse(null)
            if (scopeExpr != null && scopeExpr !is com.github.javaparser.ast.expr.ThisExpr && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) continue
            val enclosingMd = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
            val rsParam = enclosingMd?.parameters?.firstOrNull {
                it.typeAsString.substringAfterLast('.') == "RandomSource"
            }?.nameAsString ?: "this.getRandom()"
            val before = mc.toString()
            val arg0 = mc.arguments[0].clone()
            mc.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>(rsParam), arg0))
            ctx.record(ctx.lineOf(mc), "Prepend RandomSource to Mob#${mc.nameAsString} call", before, mc.toString(), RULE_RANDOM_SOURCE)
        }

        // Forge 1.18.1 `BlockEntity#save(CompoundTag)` -> 1.18.2/1.19.2 `protected void saveAdditional(CompoundTag)`
        val targetIndex = ctx.sdkContext.targetIndex
        if (targetIndex != null &&
            targetIndex.findMethodByArity("net.minecraft.world.level.block.entity.BlockEntity", "save", 1).isEmpty() &&
            targetIndex.findMethodByArity("net.minecraft.world.level.block.entity.BlockEntity", "saveAdditional", 1).any { it.returnType == "V" }
        ) {
            for (md in cu.findAll(MethodDeclaration::class.java)) {
                if (md.nameAsString != "save" || md.parameters.size != 1) continue
                val pType = md.parameters[0].typeAsString.substringAfterLast('.')
                val rType = md.typeAsString.substringAfterLast('.')
                if (pType != "CompoundTag" || rType != "CompoundTag") continue
                val cls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                if (!isSubtypeOfSdk(cls, "net.minecraft.world.level.block.entity.BlockEntity", ctx)) continue
                val before = md.declarationAsString
                val paramName = md.parameters[0].nameAsString
                md.setName("saveAdditional")
                md.setType(VoidType())
                md.annotations.removeIf {
                    val n = it.nameAsString.substringAfterLast('.')
                    n == "Nonnull" || n == "NotNull"
                }
                val body = md.body.orElse(null)
                if (body != null) {
                    for (mc in body.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString == "save" && mc.arguments.size == 1 &&
                            mc.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                        ) {
                            mc.setName("saveAdditional")
                        }
                    }
                    for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                        val retExpr = ret.expression.orElse(null)
                        if (retExpr == null || retExpr.toString() == paramName) {
                            ret.remove()
                        } else {
                            ret.removeExpression()
                        }
                    }
                }
                ctx.record(ctx.lineOf(md), "Migrate 1.18.1 BlockEntity#save(CompoundTag) to void saveAdditional(CompoundTag)", before, md.declarationAsString, RULE_GAMEPLAY_API)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6b. JEI 9 -> JEI 11 API Migration (bytecode-verified against targetIndex)
    // -------------------------------------------------------------------------

    private fun rewriteJei9To11(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val hasJei11Category = targetIndex.findMethodByArity("mezz.jei.api.recipe.category.IRecipeCategory", "getRecipeType", 0).isNotEmpty() &&
            targetIndex.findMethodByArity("mezz.jei.api.recipe.category.IRecipeCategory", "setIngredients", 2).isEmpty()
        if (!hasJei11Category) return
        val cu = ctx.cu

        // VanillaTypes.ITEM -> VanillaTypes.ITEM_STACK
        if (targetIndex.findField("mezz.jei.api.constants.VanillaTypes", "ITEM_STACK") != null &&
            targetIndex.findField("mezz.jei.api.constants.VanillaTypes", "ITEM") == null
        ) {
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "ITEM") continue
                val sc = fa.scope.toString()
                val isVanillaTypes = sc == "mezz.jei.api.constants.VanillaTypes" ||
                    (sc == "VanillaTypes" && ctx.impMap["VanillaTypes"] == "mezz.jei.api.constants.VanillaTypes")
                if (!isVanillaTypes) continue
                val before = fa.toString()
                fa.setName("ITEM_STACK")
                ctx.record(ctx.lineOf(fa), "Migrate JEI 9 VanillaTypes.ITEM -> VanillaTypes.ITEM_STACK", before, fa.toString(), RULE_CATALOG_APIS)
            }
        }

        // IGuiHelper#createDrawableIngredient(ItemStack) -> createDrawableItemStack(ItemStack)
        val hasCreateDrawableItemStack = targetIndex.findMethodByArity("mezz.jei.api.helpers.IGuiHelper", "createDrawableItemStack", 1).isNotEmpty()
        val hasOneArgItemStackDrawable = targetIndex.findMethodByArity("mezz.jei.api.helpers.IGuiHelper", "createDrawableIngredient", 1)
            .any { it.desc.startsWith("(Lnet/minecraft/world/item/ItemStack;)") }
        if (hasCreateDrawableItemStack && !hasOneArgItemStackDrawable) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "createDrawableIngredient" || mc.arguments.size != 1) continue
                val scType = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) } ?: continue
                if (scType != "mezz.jei.api.helpers.IGuiHelper") continue
                val before = mc.toString()
                mc.setName("createDrawableItemStack")
                ctx.record(ctx.lineOf(mc), "Migrate JEI 9 IGuiHelper#createDrawableIngredient(stack) -> createDrawableItemStack(stack)", before, mc.toString(), RULE_CATALOG_APIS)
            }
        }

        // IRecipeCategory<T> migration (including indirect subclasses)
        val jeiCategoryGetUidRemoved = targetIndex.findMethodByArity("mezz.jei.api.recipe.category.IRecipeCategory", "getUid", 0).isEmpty()
        val jeiCategorySetRecipeAbstract = targetIndex.findMethodByArity("mezz.jei.api.recipe.category.IRecipeCategory", "setRecipe", 3).any { it.isAbstract }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val clsFqn = typeFqn(cu, cls)
            val isCatSubtype = isSubtypeOfSdk(cls, "mezz.jei.api.recipe.category.IRecipeCategory", ctx)
            val catType = cls.implementedTypes.firstOrNull {
                val n = it.nameWithScope.substringBefore('<')
                n == "IRecipeCategory" || n.endsWith(".IRecipeCategory")
            }
            val getUidMethod = cls.methods.firstOrNull { it.nameAsString == "getUid" && it.parameters.isEmpty() }
            val getRecipeClassMethod = cls.methods.firstOrNull { it.nameAsString == "getRecipeClass" && it.parameters.isEmpty() }
            val hasGetRecipeType = cls.methods.any { it.nameAsString == "getRecipeType" && it.parameters.isEmpty() }
            if (isCatSubtype && jeiCategoryGetUidRemoved) {
                if (getUidMethod != null && getUidMethod.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }) {
                    ctx.record(ctx.lineOf(getUidMethod), "Strip removed @Override on JEI 11 IRecipeCategory#getUid()", "@Override getUid()", "getUid()", RULE_CATALOG_APIS)
                }
                if (getRecipeClassMethod != null && getRecipeClassMethod.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }) {
                    ctx.record(ctx.lineOf(getRecipeClassMethod), "Strip removed @Override on JEI 11 IRecipeCategory#getRecipeClass()", "@Override getRecipeClass()", "getRecipeClass()", RULE_CATALOG_APIS)
                }
            }
            if (isCatSubtype && jeiCategorySetRecipeAbstract) {
                val ancestorHasSetRecipe = run {
                    val seen = LinkedHashSet<String>()
                    val queue = ArrayDeque(ctx.sourceHierarchy[clsFqn].orEmpty())
                    var found = false
                    while (queue.isNotEmpty() && !found) {
                        val anc = queue.removeFirst()
                        if (!seen.add(anc)) continue
                        if (anc.endsWith(".IRecipeCategory") || anc == "IRecipeCategory") continue
                        if (anc in ctx.sourceClassFqns) {
                            if (ctx.sourceMethodReturnTypes.containsKey(anc to "setRecipe")) {
                                found = true
                            } else {
                                queue.addAll(ctx.sourceHierarchy[anc].orEmpty())
                            }
                        }
                    }
                    found
                }
                if (!ancestorHasSetRecipe) {
                    for (md in cls.methods.filter { it.nameAsString == "setRecipe" && it.parameters.size == 3 }) {
                        val body = md.body.orElse(null) ?: continue
                        for (es in body.findAll(ExpressionStmt::class.java).toList()) {
                            val mc = es.expression as? MethodCallExpr ?: continue
                            if (mc.nameAsString == "setRecipe" && mc.scope.map { it is SuperExpr }.orElse(false)) {
                                val before = es.toString().trim()
                                es.remove()
                                ctx.record(ctx.lineOf(md), "Remove super.setRecipe(...) targeting abstract JEI 11 IRecipeCategory#setRecipe", before, "", RULE_CATALOG_APIS)
                            }
                        }
                    }
                }
            }
            val recipeType = catType?.typeArguments?.orElse(null)?.firstOrNull()?.clone() ?: continue
            if (getUidMethod != null && getRecipeClassMethod != null && !hasGetRecipeType) {
                getUidMethod.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                getRecipeClassMethod.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                val recipeTypeMethod = StaticJavaParser.parseMethodDeclaration(
                    "@Override public RecipeType<${recipeType}> getRecipeType() { return new RecipeType<>(this.getUid(), this.getRecipeClass()); }"
                )
                cls.addMember(recipeTypeMethod)
                ctx.addImport("mezz.jei.api.recipe.RecipeType")
                ctx.record(ctx.lineOf(getUidMethod), "Synthesize JEI 11 IRecipeCategory#getRecipeType()", "getUid()/getRecipeClass()", recipeTypeMethod.declarationAsString, RULE_CATALOG_APIS)
            }

            val legacySetIngredients = cls.methods.firstOrNull {
                it.nameAsString == "setIngredients" && it.parameters.size == 2 &&
                    it.parameters[1].typeAsString.substringAfterLast('.') == "IIngredients"
            }
            val legacySetRecipe = cls.methods.firstOrNull {
                it.nameAsString == "setRecipe" && it.parameters.size == 3 &&
                    it.parameters[0].typeAsString.substringAfterLast('.') == "IRecipeLayout" &&
                    it.parameters[2].typeAsString.substringAfterLast('.') == "IIngredients"
            }
            if (legacySetRecipe != null) {
                val beforeSetRecipe = legacySetRecipe.declarationAsString
                legacySetIngredients?.annotations?.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                legacySetIngredients?.setName("_modporterLegacySetIngredients")
                legacySetIngredients?.parameters?.get(1)?.setType("_ModporterJeiCompat.Ingredients")
                legacySetRecipe.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                legacySetRecipe.setName("_modporterLegacySetRecipe")
                legacySetRecipe.parameters[0].setType("_ModporterJeiCompat.Layout")
                legacySetRecipe.parameters[2].setType("_ModporterJeiCompat.Ingredients")
                for (cit in legacySetRecipe.findAll(ClassOrInterfaceType::class.java).toList()) {
                    when (cit.nameAsString) {
                        "IGuiItemStackGroup" -> { cit.removeScope(); cit.setName("_ModporterJeiCompat.ItemStackGroup") }
                        "IRecipeLayout" -> { cit.removeScope(); cit.setName("_ModporterJeiCompat.Layout") }
                        "IIngredients" -> { cit.removeScope(); cit.setName("_ModporterJeiCompat.Ingredients") }
                    }
                }
                legacySetIngredients?.let { m ->
                    for (cit in m.findAll(ClassOrInterfaceType::class.java).toList()) {
                        if (cit.nameAsString == "IIngredients") { cit.removeScope(); cit.setName("_ModporterJeiCompat.Ingredients") }
                    }
                }
                ctx.removeImport("mezz.jei.api.gui.IRecipeLayout")
                ctx.removeImport("mezz.jei.api.gui.ingredient.IGuiItemStackGroup")
                ctx.removeImport("mezz.jei.api.ingredients.IIngredients")
                ctx.addImport("mezz.jei.api.gui.builder.IRecipeLayoutBuilder")
                ctx.addImport("mezz.jei.api.recipe.IFocusGroup")
                ctx.addImport("mezz.jei.api.recipe.RecipeIngredientRole")
                ctx.addImport("mezz.jei.api.ingredients.IIngredientType")
                ctx.addImport("net.minecraft.world.item.ItemStack")
                val delegateIngredients = if (legacySetIngredients != null) "this._modporterLegacySetIngredients(_recipe, _ingredients);" else ""
                val newSetRecipe = StaticJavaParser.parseMethodDeclaration(
                    """
                    @Override
                    public void setRecipe(IRecipeLayoutBuilder _builder, $recipeType _recipe, IFocusGroup _focuses) {
                        _ModporterJeiCompat.Ingredients _ingredients = new _ModporterJeiCompat.Ingredients();
                        $delegateIngredients
                        _ModporterJeiCompat.Layout _layout = new _ModporterJeiCompat.Layout();
                        this._modporterLegacySetRecipe(_layout, _recipe, _ingredients);
                        _layout.applyTo(_builder);
                    }
                    """.trimIndent()
                )
                cls.addMember(newSetRecipe)
                val compatDecl = StaticJavaParser.parseBodyDeclaration(
                    """
                    private static final class _ModporterJeiCompat {
                        static final class Ingredients {
                            final java.util.List<java.util.List<ItemStack>> inputs = new java.util.ArrayList<>();
                            final java.util.List<java.util.List<ItemStack>> outputs = new java.util.ArrayList<>();
                            <T> void setInput(IIngredientType<T> type, T input) {
                                if (input instanceof ItemStack) inputs.add(java.util.List.of((ItemStack) input));
                            }
                            <T> void setInputs(IIngredientType<T> type, java.util.List<T> list) {
                                for (T el : list) { if (el instanceof ItemStack) inputs.add(java.util.List.of((ItemStack) el)); }
                            }
                            <T> void setInputLists(IIngredientType<T> type, java.util.List<java.util.List<T>> lists) {
                                for (java.util.List<T> l : lists) {
                                    java.util.List<ItemStack> row = new java.util.ArrayList<>();
                                    for (T el : l) { if (el instanceof ItemStack) row.add((ItemStack) el); }
                                    inputs.add(row);
                                }
                            }
                            <T> void setOutput(IIngredientType<T> type, T output) {
                                if (output instanceof ItemStack) outputs.add(java.util.List.of((ItemStack) output));
                            }
                            <T> void setOutputs(IIngredientType<T> type, java.util.List<T> list) {
                                for (T el : list) { if (el instanceof ItemStack) outputs.add(java.util.List.of((ItemStack) el)); }
                            }
                            <T> void setOutputLists(IIngredientType<T> type, java.util.List<java.util.List<T>> lists) {
                                for (java.util.List<T> l : lists) {
                                    java.util.List<ItemStack> row = new java.util.ArrayList<>();
                                    for (T el : l) { if (el instanceof ItemStack) row.add((ItemStack) el); }
                                    outputs.add(row);
                                }
                            }
                            @SuppressWarnings("unchecked")
                            <T> java.util.List<java.util.List<T>> getInputs(IIngredientType<T> type) {
                                return (java.util.List<java.util.List<T>>) (Object) inputs;
                            }
                            @SuppressWarnings("unchecked")
                            <T> java.util.List<java.util.List<T>> getOutputs(IIngredientType<T> type) {
                                return (java.util.List<java.util.List<T>>) (Object) outputs;
                            }
                        }
                        static final class Slot {
                            final boolean isInput;
                            final int x;
                            final int y;
                            final java.util.List<ItemStack> stacks = new java.util.ArrayList<>();
                            Slot(boolean isInput, int x, int y) { this.isInput = isInput; this.x = x; this.y = y; }
                        }
                        static final class ItemStackGroup {
                            final java.util.Map<Integer, Slot> slots = new java.util.LinkedHashMap<>();
                            void init(int index, boolean isInput, int x, int y) {
                                slots.put(index, new Slot(isInput, x, y));
                            }
                            void set(Ingredients ingredients) {
                                int inIdx = 0;
                                int outIdx = 0;
                                for (Slot slot : slots.values()) {
                                    if (slot.isInput) {
                                        if (inIdx < ingredients.inputs.size()) {
                                            slot.stacks.clear();
                                            slot.stacks.addAll(ingredients.inputs.get(inIdx++));
                                        }
                                    } else if (outIdx < ingredients.outputs.size()) {
                                        slot.stacks.clear();
                                        slot.stacks.addAll(ingredients.outputs.get(outIdx++));
                                    }
                                }
                            }
                            void set(int index, ItemStack stack) {
                                Slot slot = slots.get(index);
                                if (slot != null) { slot.stacks.clear(); slot.stacks.add(stack); }
                            }
                            void set(int index, java.util.List<ItemStack> stacks) {
                                Slot slot = slots.get(index);
                                if (slot != null) { slot.stacks.clear(); slot.stacks.addAll(stacks); }
                            }
                        }
                        static final class Layout {
                            final ItemStackGroup itemStacks = new ItemStackGroup();
                            ItemStackGroup getItemStacks() { return itemStacks; }
                            void applyTo(IRecipeLayoutBuilder builder) {
                                for (Slot slot : itemStacks.slots.values()) {
                                    RecipeIngredientRole role = slot.isInput ? RecipeIngredientRole.INPUT : RecipeIngredientRole.OUTPUT;
                                    builder.addSlot(role, slot.x, slot.y).addItemStacks(slot.stacks);
                                }
                            }
                        }
                    }
                    """.trimIndent()
                )
                cls.addMember(compatDecl)
                ctx.record(ctx.lineOf(legacySetRecipe), "Adapt JEI 9 IRecipeCategory setRecipe/setIngredients to JEI 11 IRecipeLayoutBuilder", beforeSetRecipe, newSetRecipe.declarationAsString, RULE_CATALOG_APIS)
            }
        }

        // IRecipeTransferInfo<C, R> JEI 9 -> JEI 11 migration
        if (targetIndex.findMethodByArity("mezz.jei.api.recipe.transfer.IRecipeTransferInfo", "getMenuType", 0).isNotEmpty()) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                val transferType = cls.implementedTypes.firstOrNull {
                    val n = it.nameWithScope.substringBefore('<')
                    n == "IRecipeTransferInfo" || n.endsWith(".IRecipeTransferInfo")
                } ?: continue
                if (targetIndex.findMethodByArity("mezz.jei.api.recipe.transfer.IRecipeTransferInfo", "getRecipeClass", 0).isEmpty()) {
                    cls.methods.firstOrNull { it.nameAsString == "getRecipeClass" && it.parameters.isEmpty() }?.let { m ->
                        if (m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }) {
                            ctx.record(ctx.lineOf(m), "Strip removed @Override on JEI 11 IRecipeTransferInfo#getRecipeClass()", "@Override getRecipeClass()", "getRecipeClass()", RULE_CATALOG_APIS)
                        }
                    }
                }
                if (targetIndex.findMethodByArity("mezz.jei.api.recipe.transfer.IRecipeTransferInfo", "getRecipeCategoryUid", 0).isEmpty()) {
                    cls.methods.firstOrNull { it.nameAsString == "getRecipeCategoryUid" && it.parameters.isEmpty() }?.let { m ->
                        if (m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }) {
                            ctx.record(ctx.lineOf(m), "Strip removed @Override on JEI 11 IRecipeTransferInfo#getRecipeCategoryUid()", "@Override getRecipeCategoryUid()", "getRecipeCategoryUid()", RULE_CATALOG_APIS)
                        }
                    }
                }
                if (cls.methods.none { it.nameAsString == "getMenuType" && it.parameters.isEmpty() }) {
                    val containerArg = transferType.typeArguments.orElse(null)?.firstOrNull()?.toString() ?: "net.minecraft.world.inventory.AbstractContainerMenu"
                    val getMenuTypeMethod = StaticJavaParser.parseMethodDeclaration(
                        "@Override public java.util.Optional<net.minecraft.world.inventory.MenuType<$containerArg>> getMenuType() { return java.util.Optional.empty(); }"
                    )
                    cls.addMember(getMenuTypeMethod)
                    ctx.record(ctx.lineOf(cls), "Synthesize JEI 11 IRecipeTransferInfo#getMenuType()", "IRecipeTransferInfo", getMenuTypeMethod.declarationAsString, RULE_CATALOG_APIS)
                }
            }
        }

        // IModPlugin: addRecipeCatalyst(stack, uid) & addRecipes(collection, uid)
        if (ctx.jeiCategoryRecipeTypes.isNotEmpty()) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                val isJeiPlugin = cls.implementedTypes.any {
                    val n = it.nameWithScope.substringBefore('<')
                    n == "IModPlugin" || n.endsWith(".IModPlugin")
                } || cls.annotations.any { it.nameAsString == "JeiPlugin" || it.nameAsString.endsWith(".JeiPlugin") }
                if (!isJeiPlugin) continue
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.arguments.size != 2) continue
                    val uidStr = mc.arguments[1].toString().trim()
                    val recipeFqn = ctx.jeiCategoryRecipeTypes[uidStr] ?: continue
                    val recipeSimple = recipeFqn.substringAfterLast('.').replace('$', '.')
                    when (mc.nameAsString) {
                        "addRecipeCatalyst" -> {
                            val before = mc.toString()
                            mc.setArgument(1, StaticJavaParser.parseExpression("new RecipeType<>($uidStr, $recipeSimple.class)"))
                            ctx.addImport("mezz.jei.api.recipe.RecipeType")
                            ctx.addImport(recipeFqn.replace('$', '.'))
                            ctx.record(ctx.lineOf(mc), "Migrate JEI 9 addRecipeCatalyst(stack, uid) to JEI 11 RecipeType", before, mc.toString(), RULE_CATALOG_APIS)
                        }
                        "addRecipes" -> {
                            val before = mc.toString()
                            val colExpr = mc.arguments[0].clone()
                            mc.setArgument(0, StaticJavaParser.parseExpression("new RecipeType<>($uidStr, $recipeSimple.class)"))
                            mc.setArgument(1, StaticJavaParser.parseExpression("new java.util.ArrayList<>($colExpr)"))
                            ctx.addImport("mezz.jei.api.recipe.RecipeType")
                            ctx.addImport(recipeFqn.replace('$', '.'))
                            ctx.record(ctx.lineOf(mc), "Migrate JEI 9 addRecipes(collection, uid) to JEI 11 addRecipes(RecipeType, list)", before, mc.toString(), RULE_CATALOG_APIS)
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6c. Direct Registry.register(Registry.RECIPE_TYPE, ...) -> RegisterEvent
    // -------------------------------------------------------------------------

    private fun rewriteRecipeTypeDirectRegistration(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        if (targetIndex.findField("net.minecraftforge.registries.ForgeRegistries\$Keys", "RECIPE_TYPES") == null) return
        val cu = ctx.cu
        val helperAdded = LinkedHashSet<TypeDeclaration<*>>()
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "register" || mc.arguments.size != 3) continue
            val sc = mc.scope.orElse(null)?.toString() ?: continue
            if (sc != "Registry" && sc != "net.minecraft.core.Registry") continue
            val arg0 = mc.arguments[0].toString().trim()
            if (arg0 != "Registry.RECIPE_TYPE" && arg0 != "net.minecraft.core.Registry.RECIPE_TYPE") continue
            val owner = mc.findAncestor(TypeDeclaration::class.java)
                .filter { it is ClassOrInterfaceDeclaration || it is EnumDeclaration }
                .orElse(null) ?: continue
            val before = mc.toString()
            val idArg = mc.arguments[1].clone()
            val wrappedId = if (idArg is StringLiteralExpr) {
                StaticJavaParser.parseExpression<Expression>("new net.minecraft.resources.ResourceLocation($idArg)")
            } else idArg
            val valArg = mc.arguments[2].clone()
            val replacement = MethodCallExpr(null, "_modporterRegisterRecipeType", NodeList(wrappedId, valArg))
            mc.replace(replacement)
            if (helperAdded.add(owner)) {
                val helper = StaticJavaParser.parseMethodDeclaration(
                    """
                    private static <T extends net.minecraft.world.item.crafting.RecipeType<?>> T _modporterRegisterRecipeType(
                        net.minecraft.resources.ResourceLocation _id, T _value
                    ) {
                        net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().addListener(
                            (net.minecraftforge.registries.RegisterEvent _e) ->
                                _e.register(net.minecraftforge.registries.ForgeRegistries.Keys.RECIPE_TYPES, _h -> _h.register(_id, _value))
                        );
                        return _value;
                    }
                    """.trimIndent()
                )
                owner.addMember(helper)
            }
            ctx.record(ctx.lineOf(replacement), "Migrate direct Registry.register(Registry.RECIPE_TYPE, ...) to RegisterEvent", before, replacement.toString(), RULE_REGISTRIES)
        }
    }

    // -------------------------------------------------------------------------
    // 6d. AE2 11 -> AE2 12 API Migration (bytecode-verified against targetIndex)
    // -------------------------------------------------------------------------

    private fun rewriteAe211To12(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        if (!targetIndex.has("appeng.core.AppEng")) return
        val cu = ctx.cu

        // ICraftingService#submitJob -> ICraftingSubmitResult#link()
        val submitJobReturnsResult = targetIndex.findMethodByArity("appeng.api.networking.crafting.ICraftingService", "submitJob", 5)
            .any { it.returnType == "Lappeng/api/networking/crafting/ICraftingSubmitResult;" }
        if (submitJobReturnsResult) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "submitJob" || mc.arguments.size != 5) continue
                val scopeExpr = mc.scope.orElse(null) ?: continue
                val isCraftingService = (scopeExpr is MethodCallExpr && scopeExpr.nameAsString == "getCraftingService") ||
                    resolveExprType(scopeExpr, ctx) == "appeng.api.networking.crafting.ICraftingService"
                if (!isCraftingService) continue
                val parent = mc.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === mc &&
                    parent.nameAsString in setOf("link", "successful", "errorCode", "errorDetail")
                ) continue
                val before = mc.toString()
                val linked = MethodCallExpr(mc.clone(), "link")
                mc.replace(linked)
                ctx.record(ctx.lineOf(linked), "Unwrap AE2 12 ICraftingService#submitJob() via .link()", before, linked.toString(), RULE_CATALOG_APIS)
            }
        }

        // Removed ore constants -> cluster equivalents
        if (targetIndex.findField("appeng.core.definitions.AEBlocks", "QUARTZ_ORE") == null &&
            targetIndex.findField("appeng.core.definitions.AEBlocks", "QUARTZ_CLUSTER") != null
        ) {
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "QUARTZ_ORE") continue
                val sc = fa.scope.toString()
                if (sc == "AEBlocks" && ctx.impMap["AEBlocks"] == "appeng.core.definitions.AEBlocks" || sc == "appeng.core.definitions.AEBlocks") {
                    val before = fa.toString()
                    fa.setName("QUARTZ_CLUSTER")
                    ctx.record(ctx.lineOf(fa), "Migrate removed AEBlocks.QUARTZ_ORE -> AEBlocks.QUARTZ_CLUSTER", before, fa.toString(), RULE_CATALOG_APIS)
                }
            }
        }
        if (targetIndex.findField("appeng.datagen.providers.tags.ConventionTags", "CERTUS_QUARTZ_ORE") == null &&
            targetIndex.findField("appeng.datagen.providers.tags.ConventionTags", "CLUSTERS") != null
        ) {
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "CERTUS_QUARTZ_ORE") continue
                val sc = fa.scope.toString()
                if (sc == "ConventionTags" && ctx.impMap["ConventionTags"] == "appeng.datagen.providers.tags.ConventionTags" || sc == "appeng.datagen.providers.tags.ConventionTags") {
                    val before = fa.toString()
                    fa.setName("CLUSTERS")
                    ctx.record(ctx.lineOf(fa), "Migrate removed ConventionTags.CERTUS_QUARTZ_ORE -> ConventionTags.CLUSTERS", before, fa.toString(), RULE_CATALOG_APIS)
                }
            }
        }

        // Removed AEConfig#isInWorldCrystalGrowthEnabled()
        if (targetIndex.has("appeng.core.AEConfig") &&
            targetIndex.findMethodByArity("appeng.core.AEConfig", "isInWorldCrystalGrowthEnabled", 0).isEmpty()
        ) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "isInWorldCrystalGrowthEnabled" || !mc.arguments.isEmpty()) continue
                val sc = mc.scope.orElse(null) ?: continue
                val isAeConfig = (sc is MethodCallExpr && sc.nameAsString == "instance" &&
                    (sc.scope.orElse(null)?.toString() == "AEConfig" || sc.scope.orElse(null)?.toString() == "appeng.core.AEConfig")) ||
                    resolveExprType(sc, ctx) == "appeng.core.AEConfig"
                if (!isAeConfig) continue
                val before = mc.toString()
                val rep = StaticJavaParser.parseExpression<Expression>("true")
                mc.replace(rep)
                ctx.record(ctx.lineOf(rep), "Replace removed AEConfig#isInWorldCrystalGrowthEnabled() with true", before, "true", RULE_CATALOG_APIS)
            }
        }

        // ThrowingInWaterCategory / ThrowingInWaterDisplay -> TransformCategory / TransformRecipe
        val transformCtors = targetIndex.constructors("appeng.recipes.transform.TransformRecipe")
        val has4ArgTransformCtor = transformCtors.any { it.arity == 4 }
        val has5ArgItemIntTransformCtor = transformCtors.any { it.arity == 5 && ";I" in it.params }
        val hasTransformReplacement = !targetIndex.has("appeng.integration.modules.jei.throwinginwater.ThrowingInWaterCategory") &&
            targetIndex.has("appeng.integration.modules.jei.TransformCategory") &&
            targetIndex.has("appeng.recipes.transform.TransformRecipe") &&
            targetIndex.has("appeng.recipes.transform.TransformCircumstance") &&
            (has4ArgTransformCtor || has5ArgItemIntTransformCtor)
        if (hasTransformReplacement) {
            var replacedTransform = false
            for (imp in cu.imports.toList()) {
                if (imp.nameAsString == "appeng.integration.modules.jei.throwinginwater.ThrowingInWaterCategory") {
                    ctx.record(ctx.lineOf(imp), "Remap ThrowingInWaterCategory import to TransformCategory", imp.toString().trim(), "import appeng.integration.modules.jei.TransformCategory;", RULE_CATALOG_APIS)
                    imp.setName("appeng.integration.modules.jei.TransformCategory")
                    ctx.impMap.remove("ThrowingInWaterCategory")
                    ctx.impMap["TransformCategory"] = "appeng.integration.modules.jei.TransformCategory"
                    replacedTransform = true
                } else if (imp.nameAsString == "appeng.integration.modules.jei.throwinginwater.ThrowingInWaterDisplay") {
                    ctx.record(ctx.lineOf(imp), "Remap ThrowingInWaterDisplay import to TransformRecipe", imp.toString().trim(), "import appeng.recipes.transform.TransformRecipe;", RULE_CATALOG_APIS)
                    imp.setName("appeng.recipes.transform.TransformRecipe")
                    ctx.impMap.remove("ThrowingInWaterDisplay")
                    ctx.impMap["TransformRecipe"] = "appeng.recipes.transform.TransformRecipe"
                    replacedTransform = true
                }
            }
            if (replacedTransform) {
                var transformCounter = 0
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    val tName = oce.type.nameAsString
                    if (tName == "ThrowingInWaterDisplay" && oce.arguments.size in 2..3) {
                        val before = oce.toString()
                        val ingExpr = oce.arguments[0].clone()
                        val outExpr = oce.arguments[1].clone()
                        val idx = transformCounter++
                        val replacementCode = if (has4ArgTransformCtor) {
                            "new TransformRecipe(new ResourceLocation(\"ae2\", \"in_world_transform_$idx\"), NonNullList.of(Ingredient.EMPTY, ($ingExpr).toArray(new Ingredient[0])), $outExpr, TransformCircumstance.fluid(FluidTags.WATER))"
                        } else if (outExpr is ObjectCreationExpr && outExpr.type.nameAsString == "ItemStack" && outExpr.arguments.size == 1) {
                            val itemArg = outExpr.arguments[0].clone()
                            "new TransformRecipe(new ResourceLocation(\"ae2\", \"in_world_transform_$idx\"), NonNullList.of(Ingredient.EMPTY, ($ingExpr).toArray(new Ingredient[0])), ($itemArg).asItem(), 1, TransformCircumstance.fluid(FluidTags.WATER))"
                        } else if (outExpr is ObjectCreationExpr && outExpr.type.nameAsString == "ItemStack" && outExpr.arguments.size == 2) {
                            val itemArg = outExpr.arguments[0].clone()
                            val countArg = outExpr.arguments[1].clone()
                            "new TransformRecipe(new ResourceLocation(\"ae2\", \"in_world_transform_$idx\"), NonNullList.of(Ingredient.EMPTY, ($ingExpr).toArray(new Ingredient[0])), ($itemArg).asItem(), ($countArg), TransformCircumstance.fluid(FluidTags.WATER))"
                        } else {
                            "((java.util.function.BiFunction<NonNullList<Ingredient>, net.minecraft.world.item.ItemStack, TransformRecipe>) ((_mpIng, _mpOut) -> new TransformRecipe(new ResourceLocation(\"ae2\", \"in_world_transform_$idx\"), _mpIng, _mpOut.getItem(), _mpOut.getCount(), TransformCircumstance.fluid(FluidTags.WATER)))).apply(NonNullList.of(Ingredient.EMPTY, ($ingExpr).toArray(new Ingredient[0])), $outExpr)"
                        }
                        val newExpr = StaticJavaParser.parseExpression<Expression>(replacementCode)
                        oce.replace(newExpr)
                        ctx.addImport("appeng.recipes.transform.TransformRecipe")
                        ctx.addImport("appeng.recipes.transform.TransformCircumstance")
                        ctx.addImport("net.minecraft.core.NonNullList")
                        ctx.addImport("net.minecraft.world.item.crafting.Ingredient")
                        ctx.addImport("net.minecraft.tags.FluidTags")
                        ctx.addImport("net.minecraft.resources.ResourceLocation")
                        ctx.record(ctx.lineOf(newExpr), "Migrate AE2 11 ThrowingInWaterDisplay to AE2 12 TransformRecipe", before, newExpr.toString(), RULE_CATALOG_APIS)
                    }
                }
                for (cit in cu.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).toList()) {
                    when (cit.nameAsString) {
                        "ThrowingInWaterDisplay" -> { cit.setName("TransformRecipe"); ctx.modified = true }
                        "ThrowingInWaterCategory" -> { cit.setName("TransformCategory"); ctx.modified = true }
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.scope.toString() == "ThrowingInWaterCategory") {
                        fa.setScope(NameExpr("TransformCategory"))
                        ctx.modified = true
                    }
                }
            }
        }

        // Removed InitItemModelsProperties.GROWTH_PREDICATE_ID
        if (targetIndex.findField("appeng.init.client.InitItemModelsProperties", "GROWTH_PREDICATE_ID") == null) {
            val hadStaticImport = cu.imports.any {
                it.isStatic && it.nameAsString == "appeng.init.client.InitItemModelsProperties.GROWTH_PREDICATE_ID"
            }
            if (hadStaticImport) {
                ctx.removeImport("appeng.init.client.InitItemModelsProperties.GROWTH_PREDICATE_ID")
                for (ne in cu.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString == "GROWTH_PREDICATE_ID") {
                        val before = ne.toString()
                        val rep = StaticJavaParser.parseExpression<Expression>("new net.minecraft.resources.ResourceLocation(\"ae2\", \"growth\")")
                        ne.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Replace removed static InitItemModelsProperties.GROWTH_PREDICATE_ID", before, rep.toString(), RULE_CATALOG_APIS)
                    }
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "GROWTH_PREDICATE_ID") {
                    val sc = fa.scope.toString()
                    if (sc == "InitItemModelsProperties" || sc == "appeng.init.client.InitItemModelsProperties") {
                        val before = fa.toString()
                        val rep = StaticJavaParser.parseExpression<Expression>("new net.minecraft.resources.ResourceLocation(\"ae2\", \"growth\")")
                        fa.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Replace removed InitItemModelsProperties.GROWTH_PREDICATE_ID", before, rep.toString(), RULE_CATALOG_APIS)
                    }
                }
            }
            val stillUsesInitItemModels = cu.findAll(NameExpr::class.java).any { it.nameAsString == "InitItemModelsProperties" } ||
                cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().endsWith("InitItemModelsProperties") }
            if (!stillUsesInitItemModels) {
                ctx.removeImport("appeng.init.client.InitItemModelsProperties")
            }
        }

        // Removed appeng.items.misc.CrystalSeedItem -> AEBaseItem growth subclass
        if (!targetIndex.has("appeng.items.misc.CrystalSeedItem") && targetIndex.has("appeng.items.AEBaseItem")) {
            val importedCrystalSeed = cu.imports.any { it.nameAsString == "appeng.items.misc.CrystalSeedItem" }
            if (importedCrystalSeed) {
                ctx.removeImport("appeng.items.misc.CrystalSeedItem")
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.scope.toString() == "CrystalSeedItem" && fa.nameAsString == "GROWTH_TICKS_REQUIRED") {
                        val before = fa.toString()
                        val rep = StaticJavaParser.parseExpression<Expression>("600")
                        fa.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Replace removed CrystalSeedItem.GROWTH_TICKS_REQUIRED with 600", before, "600", RULE_CATALOG_APIS)
                    }
                }
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "getGrowthTicks" && mc.arguments.size == 1 && mc.scope.map { it.toString() == "CrystalSeedItem" }.orElse(false)) {
                        val before = mc.toString()
                        val stackExpr = mc.arguments[0].clone()
                        val rep = if (stackExpr is NameExpr) {
                            StaticJavaParser.parseExpression<Expression>("($stackExpr.hasTag() ? $stackExpr.getTag().getInt(\"progress\") : 0)")
                        } else {
                            val helperName = ensureCrystalGrowthHelper(mc, ctx)
                            if (helperName == null) {
                                ctx.errors += "${ctx.file}:${ctx.lineOf(mc)}: Cannot prove single-evaluation rewrite for $mc: no enclosing type host for helper"
                                continue
                            }
                            MethodCallExpr(null, helperName, NodeList(stackExpr))
                        }
                        mc.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Replace removed CrystalSeedItem.getGrowthTicks(stack)", before, rep.toString(), RULE_CATALOG_APIS)
                    }
                }
                for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                    if (oce.type.nameAsString == "CrystalSeedItem" && oce.arguments.size == 2) {
                        val before = oce.toString()
                        val propsExpr = oce.arguments[0].clone()
                        val grownExpr = oce.arguments[1].clone()
                        val rep = StaticJavaParser.parseExpression<Expression>(
                            """
                            new appeng.items.AEBaseItem($propsExpr) {
                                @Override
                                public boolean onEntityItemUpdate(net.minecraft.world.item.ItemStack stack, net.minecraft.world.entity.item.ItemEntity entity) {
                                    if (!entity.level.isClientSide && entity.isInWater()) {
                                        net.minecraft.nbt.CompoundTag tag = stack.getOrCreateTag();
                                        int progress = tag.getInt("progress") + 1;
                                        if (progress >= 600) {
                                            entity.setItem(new net.minecraft.world.item.ItemStack($grownExpr, stack.getCount()));
                                        } else {
                                            tag.putInt("progress", progress);
                                        }
                                    }
                                    return false;
                                }
                            }
                            """.trimIndent()
                        )
                        oce.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Replace removed CrystalSeedItem instantiation with AEBaseItem water-growth subclass", before, "new appeng.items.AEBaseItem(...) { ... }", RULE_CATALOG_APIS)
                    }
                }
            }
        }

        // Removed appeng.entity.SingularityEntity in @Mixin(SingularityEntity.class) -> @Mixin(ItemEntity.class)
        if (!targetIndex.has("appeng.entity.SingularityEntity")) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                val mixinAnn = cls.annotations.firstOrNull { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") } ?: continue
                val targetsSingularity = when (mixinAnn) {
                    is SingleMemberAnnotationExpr -> {
                        val mv = mixinAnn.memberValue
                        (mv is ClassExpr && mv.type.asString().substringAfterLast('.') == "SingularityEntity") ||
                            (mv is ArrayInitializerExpr && mv.values.any { it is ClassExpr && it.type.asString().substringAfterLast('.') == "SingularityEntity" })
                    }
                    is NormalAnnotationExpr -> mixinAnn.pairs.any { pair ->
                        pair.nameAsString == "value" && pair.value.toString().contains("SingularityEntity.class")
                    }
                    else -> false
                }
                if (!targetsSingularity) continue
                val beforeAnn = mixinAnn.toString()
                for (ce in mixinAnn.findAll(ClassExpr::class.java).toList()) {
                    if (ce.type.asString().substringAfterLast('.') == "SingularityEntity") {
                        ce.setType("ItemEntity")
                    }
                }
                ctx.removeImport("appeng.entity.SingularityEntity")
                ctx.addImport("net.minecraft.world.entity.item.ItemEntity")
                ctx.record(ctx.lineOf(mixinAnn), "Retarget removed AE2 SingularityEntity mixin to ItemEntity", beforeAnn, mixinAnn.toString(), RULE_CATALOG_APIS)

                val extendsAeBaseItemEntity = cls.extendedTypes.any { it.nameAsString == "AEBaseItemEntity" }
                if (extendsAeBaseItemEntity) {
                    cls.setAbstract(true)
                    cls.extendedTypes.firstOrNull { it.nameAsString == "AEBaseItemEntity" }?.setName("Entity")
                    ctx.removeImport("appeng.entity.AEBaseItemEntity")
                    ctx.addImport("net.minecraft.world.entity.Entity")
                    for (ctor in cls.constructors) {
                        for (p in ctor.parameters) {
                            if ("AEBaseItemEntity" in p.typeAsString) {
                                p.setType("EntityType<?>")
                            }
                        }
                    }
                    val callsGetItem = cls.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getItem" && it.arguments.isEmpty() && !it.scope.isPresent }
                    val hasGetItem = cls.methods.any { it.nameAsString == "getItem" && it.parameters.isEmpty() }
                    if (callsGetItem && !hasGetItem) {
                        cls.addMember(StaticJavaParser.parseMethodDeclaration("@org.spongepowered.asm.mixin.Shadow public abstract net.minecraft.world.item.ItemStack getItem();"))
                    }
                    for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString == "getCheckedEntitiesWithinAABBExcludingEntity" && mc.arguments.size == 1) {
                            val before = mc.toString()
                            val regionExpr = mc.arguments[0].clone()
                            val rep = StaticJavaParser.parseExpression<Expression>("this.level.getEntities(this, $regionExpr)")
                            mc.replace(rep)
                            ctx.record(ctx.lineOf(rep), "Replace removed AEBaseItemEntity#getCheckedEntitiesWithinAABBExcludingEntity", before, rep.toString(), RULE_CATALOG_APIS)
                        }
                    }
                }
                val tickMethod = cls.methods.firstOrNull { it.nameAsString == "tick" && it.parameters.isEmpty() && it.type.isVoidType }
                if (tickMethod != null) {
                    val body = tickMethod.body.orElse(null)
                    if (body != null) {
                        val superIdx = body.statements.indexOfFirst { st ->
                            st is ExpressionStmt && st.expression is MethodCallExpr &&
                                (st.expression as MethodCallExpr).let { it.nameAsString == "tick" && it.scope.map { s -> s is SuperExpr }.orElse(false) }
                        }
                        if (superIdx >= 0) {
                            val beforeTick = tickMethod.declarationAsString
                            val tailStmts = body.statements.drop(superIdx + 1).map { it.clone() }
                            tickMethod.annotations.clear()
                            tickMethod.addAnnotation(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.injection.Inject(method = \"tick\", at = @org.spongepowered.asm.mixin.injection.At(\"TAIL\"))"))
                            tickMethod.setModifiers(Modifier.Keyword.PRIVATE)
                            tickMethod.setName("_modporter\$onTick")
                            tickMethod.setParameters(NodeList(Parameter(StaticJavaParser.parseClassOrInterfaceType("org.spongepowered.asm.mixin.injection.callback.CallbackInfo"), "_ci")))
                            val newBody = BlockStmt()
                            for (st in tailStmts) newBody.addStatement(st)
                            tickMethod.setBody(newBody)
                            ctx.record(ctx.lineOf(tickMethod), "Convert tick() override in retargeted ItemEntity mixin to @Inject(TAIL)", beforeTick, tickMethod.declarationAsString, RULE_CATALOG_APIS)
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6e. KubeJS 1802 (v5) -> KubeJS 1902 (v6) API Migration
    // -------------------------------------------------------------------------

    private fun rewriteKubeJs5To6(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val hasOldHandlers = targetIndex.has("dev.latvian.mods.kubejs.recipe.RegisterRecipeHandlersEvent")
        val isKubeJs61 = !hasOldHandlers &&
            targetIndex.has("dev.latvian.mods.kubejs.recipe.schema.RegisterRecipeSchemasEvent") &&
            targetIndex.has("dev.latvian.mods.kubejs.recipe.schema.RecipeSchema")
        val isKubeJs60 = !isKubeJs61 && !hasOldHandlers &&
            targetIndex.has("dev.latvian.mods.kubejs.recipe.RegisterRecipeTypesEvent")
        if (!isKubeJs61 && !isKubeJs60) return
        val cu = ctx.cu

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val extendsKubeJsPlugin = cls.extendedTypes.any {
                val n = it.nameWithScope.substringBefore('<')
                n == "KubeJSPlugin" || n.endsWith(".KubeJSPlugin")
            }
            if (extendsKubeJsPlugin) {
                val addRecipes = cls.methods.firstOrNull {
                    it.nameAsString == "addRecipes" && it.parameters.size == 1 &&
                        it.parameters[0].typeAsString.substringAfterLast('.') == "RegisterRecipeHandlersEvent"
                }
                if (addRecipes != null) {
                    val before = addRecipes.declarationAsString
                    val paramName = addRecipes.parameters[0].nameAsString
                    ctx.removeImport("dev.latvian.mods.kubejs.recipe.RegisterRecipeHandlersEvent")
                    if (isKubeJs61) {
                        addRecipes.setName("registerRecipeSchemas")
                        addRecipes.parameters[0].setType("RegisterRecipeSchemasEvent")
                        ctx.addImport("dev.latvian.mods.kubejs.recipe.schema.RegisterRecipeSchemasEvent")
                        ctx.addImport("dev.latvian.mods.kubejs.recipe.schema.RecipeSchema")
                        for (mc in addRecipes.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString != "register" || mc.arguments.size != 2) continue
                            if (!mc.scope.map { it.toString() == paramName }.orElse(false)) continue
                            val factoryExpr = mc.arguments[1].clone()
                            val recipeClassSimple = when (factoryExpr) {
                                is LambdaExpr -> factoryExpr.findAll(ObjectCreationExpr::class.java).firstOrNull()?.type?.nameAsString
                                is MethodReferenceExpr -> if (factoryExpr.identifier == "new") factoryExpr.scope.toString().substringAfterLast('.') else null
                                else -> null
                            } ?: continue
                            val wrapped = StaticJavaParser.parseExpression<Expression>("new RecipeSchema($recipeClassSimple.class, $factoryExpr)")
                            mc.setArgument(1, wrapped)
                        }
                        ctx.record(ctx.lineOf(addRecipes), "Migrate KubeJS 5 addRecipes(RegisterRecipeHandlersEvent) to KubeJS 6 registerRecipeSchemas", before, addRecipes.declarationAsString, RULE_CATALOG_APIS)
                    } else {
                        addRecipes.setName("registerRecipeTypes")
                        addRecipes.parameters[0].setType("RegisterRecipeTypesEvent")
                        ctx.addImport("dev.latvian.mods.kubejs.recipe.RegisterRecipeTypesEvent")
                        ctx.record(ctx.lineOf(addRecipes), "Migrate KubeJS 5 addRecipes(RegisterRecipeHandlersEvent) to KubeJS 6.0 registerRecipeTypes", before, addRecipes.declarationAsString, RULE_CATALOG_APIS)
                    }
                }
            }

            val extendsRecipeJs = cls.extendedTypes.any {
                val n = it.nameWithScope.substringBefore('<')
                n == "RecipeJS" || n.endsWith(".RecipeJS")
            }
            if (extendsRecipeJs) {
                if (isKubeJs60) {
                    cls.methods.firstOrNull {
                        it.nameAsString == "create" && it.parameters.size == 1 && it.parameters[0].typeAsString.substringAfterLast('.') == "ListJS"
                    }?.let { m ->
                        val beforeParam = m.parameters[0].toString()
                        m.parameters[0].setType("RecipeArguments")
                        ctx.addImport("dev.latvian.mods.kubejs.recipe.RecipeArguments")
                        ctx.record(ctx.lineOf(m), "Migrate KubeJS 6.0 RecipeJS#create(ListJS) parameter to RecipeArguments", beforeParam, m.parameters[0].toString(), RULE_CATALOG_APIS)
                    }

                    val bodyNames = cls.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                    val calledNames = cls.findAll(MethodCallExpr::class.java).map { it.nameAsString }.toSet()
                    val existingFields = cls.fields.flatMap { f -> f.variables.map { it.nameAsString } }.toMutableSet()
                    val existingMethods = cls.methods.map { it.nameAsString }.toSet()

                    if ("outputItems" in bodyNames && "outputItems" !in existingFields) {
                        cls.addMember(StaticJavaParser.parseBodyDeclaration("protected final java.util.List<net.minecraft.world.item.ItemStack> outputItems = new java.util.ArrayList<>();"))
                        existingFields += "outputItems"
                        ctx.modified = true
                    }
                    if ("inputItems" in bodyNames && "inputItems" !in existingFields) {
                        cls.addMember(StaticJavaParser.parseBodyDeclaration("protected final java.util.List<net.minecraft.world.item.crafting.Ingredient> inputItems = new java.util.ArrayList<>();"))
                        existingFields += "inputItems"
                        ctx.modified = true
                    }
                    if ("serializeOutputs" in bodyNames && "serializeOutputs" !in existingFields &&
                        targetIndex.findField("dev.latvian.mods.kubejs.recipe.RecipeJS", "serializeOutputs") == null
                    ) {
                        cls.addMember(StaticJavaParser.parseBodyDeclaration("protected boolean serializeOutputs = true;"))
                        existingFields += "serializeOutputs"
                        ctx.modified = true
                    }
                    if ("serializeInputs" in bodyNames && "serializeInputs" !in existingFields &&
                        targetIndex.findField("dev.latvian.mods.kubejs.recipe.RecipeJS", "serializeInputs") == null
                    ) {
                        cls.addMember(StaticJavaParser.parseBodyDeclaration("protected boolean serializeInputs = true;"))
                        existingFields += "serializeInputs"
                        ctx.modified = true
                    }
                    if ("parseResultItem" in calledNames && "parseResultItem" !in existingMethods) {
                        cls.addMember(StaticJavaParser.parseMethodDeclaration(
                            "protected net.minecraft.world.item.ItemStack parseResultItem(Object _el) { return this.parseItemOutput(_el); }"
                        ))
                        ctx.modified = true
                    }
                    if ("parseIngredientItemList" in calledNames && "parseIngredientItemList" !in existingMethods) {
                        cls.addMember(StaticJavaParser.parseMethodDeclaration(
                            "protected java.util.List<net.minecraft.world.item.crafting.Ingredient> parseIngredientItemList(Object _el) { return this.parseItemInputList(_el); }"
                        ))
                        ctx.modified = true
                    }

                    val inputItemLambdaParams = LinkedHashSet<String>()
                    for (mc in cls.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString in setOf("map", "forEach") && mc.arguments.size == 1) {
                            val lambda = mc.arguments[0] as? LambdaExpr ?: continue
                            val scopeStr = mc.scope.orElse(null)?.toString().orEmpty()
                            if (scopeStr == "inputItems" || scopeStr.startsWith("inputItems.")) {
                                lambda.parameters.firstOrNull()?.let { inputItemLambdaParams += it.nameAsString }
                            }
                        }
                    }
                    for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                        val sc = mc.scope.orElse(null) ?: continue
                        val scStr = sc.toString()
                        if (mc.nameAsString == "getItemStack" && mc.arguments.isEmpty() && scStr.startsWith("outputItems.get(")) {
                            val before = mc.toString()
                            val rep = sc.clone()
                            mc.replace(rep)
                            ctx.record(ctx.lineOf(rep), "Unwrap KubeJS 6.0 ItemStack output element getItemStack()", before, rep.toString(), RULE_CATALOG_APIS)
                        } else if (mc.nameAsString == "createVanillaIngredient" && mc.arguments.isEmpty() && scStr in inputItemLambdaParams) {
                            val before = mc.toString()
                            val rep = StaticJavaParser.parseExpression<Expression>(
                                "($scStr instanceof dev.latvian.mods.kubejs.item.ingredient.IngredientStack ? ((dev.latvian.mods.kubejs.item.ingredient.IngredientStack) $scStr).getIngredient() : $scStr)"
                            )
                            mc.replace(rep)
                            ctx.record(ctx.lineOf(rep), "Migrate KubeJS 5 Ingredient#createVanillaIngredient() to KubeJS 6.0 IngredientStack", before, rep.toString(), RULE_CATALOG_APIS)
                        } else if (mc.nameAsString == "getCount" && mc.arguments.isEmpty() && scStr in inputItemLambdaParams) {
                            val before = mc.toString()
                            val rep = StaticJavaParser.parseExpression<Expression>(
                                "($scStr instanceof dev.latvian.mods.kubejs.item.ingredient.IngredientStack ? ((dev.latvian.mods.kubejs.item.ingredient.IngredientStack) $scStr).getCount() : 1)"
                            )
                            mc.replace(rep)
                            ctx.record(ctx.lineOf(rep), "Migrate KubeJS 5 Ingredient#getCount() to KubeJS 6.0 IngredientStack", before, rep.toString(), RULE_CATALOG_APIS)
                        }
                    }

                    if (!cls.isAbstract && targetIndex.has("dev.latvian.mods.kubejs.recipe.IngredientMatch")) {
                        val hasIn = "inputItems" in existingFields
                        val hasOut = "outputItems" in existingFields
                        if ("hasInput" !in existingMethods) {
                            val body = if (hasIn) {
                                "{ for (net.minecraft.world.item.crafting.Ingredient _ing : inputItems) { if (_match.contains(_ing)) return true; } return false; }"
                            } else {
                                "{ return false; }"
                            }
                            cls.addMember(StaticJavaParser.parseMethodDeclaration(
                                "@Override public boolean hasInput(dev.latvian.mods.kubejs.recipe.IngredientMatch _match) $body"
                            ))
                            ctx.modified = true
                        }
                        if ("replaceInput" !in existingMethods) {
                            val body = if (hasIn) {
                                "{ boolean _changed = false; for (int _i = 0; _i < inputItems.size(); _i++) { net.minecraft.world.item.crafting.Ingredient _cur = inputItems.get(_i); if (_match.contains(_cur)) { inputItems.set(_i, _transformer.transform(this, _match, _cur, _with)); _changed = true; } } return _changed; }"
                            } else {
                                "{ return false; }"
                            }
                            cls.addMember(StaticJavaParser.parseMethodDeclaration(
                                "@Override public boolean replaceInput(dev.latvian.mods.kubejs.recipe.IngredientMatch _match, net.minecraft.world.item.crafting.Ingredient _with, dev.latvian.mods.kubejs.recipe.ItemInputTransformer _transformer) $body"
                            ))
                            ctx.modified = true
                        }
                        if ("hasOutput" !in existingMethods) {
                            val body = if (hasOut) {
                                "{ for (net.minecraft.world.item.ItemStack _stack : outputItems) { if (_match.contains(_stack)) return true; } return false; }"
                            } else {
                                "{ return false; }"
                            }
                            cls.addMember(StaticJavaParser.parseMethodDeclaration(
                                "@Override public boolean hasOutput(dev.latvian.mods.kubejs.recipe.IngredientMatch _match) $body"
                            ))
                            ctx.modified = true
                        }
                        if ("replaceOutput" !in existingMethods) {
                            val body = if (hasOut) {
                                "{ boolean _changed = false; for (int _i = 0; _i < outputItems.size(); _i++) { net.minecraft.world.item.ItemStack _cur = outputItems.get(_i); if (_match.contains(_cur)) { outputItems.set(_i, _transformer.transform(this, _match, _cur, _with)); _changed = true; } } return _changed; }"
                            } else {
                                "{ return false; }"
                            }
                            cls.addMember(StaticJavaParser.parseMethodDeclaration(
                                "@Override public boolean replaceOutput(dev.latvian.mods.kubejs.recipe.IngredientMatch _match, net.minecraft.world.item.ItemStack _with, dev.latvian.mods.kubejs.recipe.ItemOutputTransformer _transformer) $body"
                            ))
                            ctx.modified = true
                        }
                    }
                    continue
                }

                val listJsIsInterface = targetIndex.classes["dev.latvian.mods.kubejs.util.ListJS"]?.isInterface == true
                cls.methods.firstOrNull {
                    it.nameAsString == "create" && it.parameters.size == 1 && it.parameters[0].typeAsString.substringAfterLast('.') == "ListJS"
                }?.let { m ->
                    if (m.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }) {
                        ctx.record(ctx.lineOf(m), "Strip removed @Override on KubeJS 6 RecipeJS#create(ListJS)", "@Override create(ListJS)", "create(ListJS)", RULE_CATALOG_APIS)
                    }
                    if (listJsIsInterface) {
                        val beforeParam = m.parameters[0].toString()
                        m.parameters[0].setType("java.util.List<?>")
                        ctx.record(ctx.lineOf(m), "Migrate KubeJS 6 RecipeJS#create(ListJS) parameter to java.util.List<?>", beforeParam, m.parameters[0].toString(), RULE_CATALOG_APIS)
                    }
                }
                cls.methods.firstOrNull {
                    it.nameAsString == "deserialize" && it.parameters.isEmpty()
                }?.let { m ->
                    val before = m.declarationAsString
                    m.setParameters(NodeList(Parameter(com.github.javaparser.ast.type.PrimitiveType.booleanType(), "_merge")))
                    ctx.record(ctx.lineOf(m), "Upgrade KubeJS 5 RecipeJS#deserialize() to deserialize(boolean)", before, m.declarationAsString, RULE_CATALOG_APIS)
                }

                val bodyNames = cls.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                val calledNames = cls.findAll(MethodCallExpr::class.java).map { it.nameAsString }.toSet()
                val existingFields = cls.fields.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()
                val existingMethods = cls.methods.map { it.nameAsString }.toSet()
                if ("outputItems" in bodyNames && "outputItems" !in existingFields) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("protected final java.util.List<dev.latvian.mods.kubejs.item.OutputItem> outputItems = new java.util.ArrayList<>();"))
                    ctx.modified = true
                }
                if ("inputItems" in bodyNames && "inputItems" !in existingFields) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("protected final java.util.List<dev.latvian.mods.kubejs.item.InputItem> inputItems = new java.util.ArrayList<>();"))
                    ctx.modified = true
                }
                if ("serializeOutputs" in bodyNames && "serializeOutputs" !in existingFields) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("protected boolean serializeOutputs = true;"))
                    ctx.modified = true
                }
                if ("serializeInputs" in bodyNames && "serializeInputs" !in existingFields) {
                    cls.addMember(StaticJavaParser.parseBodyDeclaration("protected boolean serializeInputs = true;"))
                    ctx.modified = true
                }
                if ("parseResultItem" in calledNames && "parseResultItem" !in existingMethods) {
                    cls.addMember(StaticJavaParser.parseMethodDeclaration(
                        "protected dev.latvian.mods.kubejs.item.OutputItem parseResultItem(com.google.gson.JsonElement _el) { return this.readOutputItem(_el); }"
                    ))
                    ctx.modified = true
                }
                if ("parseIngredientItemList" in calledNames && "parseIngredientItemList" !in existingMethods) {
                    cls.addMember(StaticJavaParser.parseMethodDeclaration(
                        """
                        protected java.util.List<dev.latvian.mods.kubejs.item.InputItem> parseIngredientItemList(com.google.gson.JsonElement _el) {
                            java.util.List<dev.latvian.mods.kubejs.item.InputItem> _list = new java.util.ArrayList<>();
                            if (_el instanceof com.google.gson.JsonArray) {
                                for (com.google.gson.JsonElement _child : (com.google.gson.JsonArray) _el) {
                                    _list.add(this.readInputItem(_child));
                                }
                            } else if (_el != null) {
                                _list.add(this.readInputItem(_el));
                            }
                            return _list;
                        }
                        """.trimIndent()
                    ))
                    ctx.modified = true
                }

                // ItemStackJS.of(...) -> OutputItem.of(...), IngredientJS.of(...) -> InputItem.of(...)
                var usedOutputOf = false
                var usedInputOf = false
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "of" && mc.arguments.size == 1) {
                        val sc = mc.scope.orElse(null)?.toString()
                        if (sc == "ItemStackJS") {
                            val before = mc.toString()
                            mc.setScope(StaticJavaParser.parseExpression("dev.latvian.mods.kubejs.item.OutputItem"))
                            usedOutputOf = true
                            ctx.record(ctx.lineOf(mc), "Migrate KubeJS 5 ItemStackJS.of(...) to OutputItem.of(...)", before, mc.toString(), RULE_CATALOG_APIS)
                        } else if (sc == "IngredientJS") {
                            val before = mc.toString()
                            mc.setScope(StaticJavaParser.parseExpression("dev.latvian.mods.kubejs.item.InputItem"))
                            usedInputOf = true
                            ctx.record(ctx.lineOf(mc), "Migrate KubeJS 5 IngredientJS.of(...) to InputItem.of(...)", before, mc.toString(), RULE_CATALOG_APIS)
                        }
                    }
                }
                val inputItemLambdaParams = LinkedHashSet<String>()
                for (mc in cls.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString in setOf("map", "forEach") && mc.arguments.size == 1) {
                        val lambda = mc.arguments[0] as? LambdaExpr ?: continue
                        val scopeStr = mc.scope.orElse(null)?.toString().orEmpty()
                        if (scopeStr == "inputItems" || scopeStr.startsWith("inputItems.")) {
                            lambda.parameters.firstOrNull()?.let { inputItemLambdaParams += it.nameAsString }
                        }
                    }
                }
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null) ?: continue
                    val scStr = sc.toString()
                    if (mc.nameAsString == "getItemStack" && mc.arguments.isEmpty() &&
                        (scStr.startsWith("outputItems.get("))
                    ) {
                        val before = mc.toString()
                        val rep = FieldAccessExpr(sc.clone(), "item")
                        mc.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Migrate KubeJS 5 OutputItem#getItemStack() to .item", before, rep.toString(), RULE_CATALOG_APIS)
                    } else if (mc.nameAsString == "createVanillaIngredient" && mc.arguments.isEmpty() && scStr in inputItemLambdaParams) {
                        val before = mc.toString()
                        val rep = FieldAccessExpr(sc.clone(), "ingredient")
                        mc.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Migrate KubeJS 5 InputItem#createVanillaIngredient() to .ingredient", before, rep.toString(), RULE_CATALOG_APIS)
                    } else if (mc.nameAsString == "getCount" && mc.arguments.isEmpty() && scStr in inputItemLambdaParams) {
                        val before = mc.toString()
                        val rep = FieldAccessExpr(sc.clone(), "count")
                        mc.replace(rep)
                        ctx.record(ctx.lineOf(rep), "Migrate KubeJS 5 InputItem#getCount() to .count", before, rep.toString(), RULE_CATALOG_APIS)
                    }
                }
                if (usedOutputOf && cls.findAll(NameExpr::class.java).none { it.nameAsString == "ItemStackJS" }) {
                    ctx.removeImport("dev.latvian.mods.kubejs.item.ItemStackJS")
                }
                if (usedInputOf && cls.findAll(NameExpr::class.java).none { it.nameAsString == "IngredientJS" }) {
                    ctx.removeImport("dev.latvian.mods.kubejs.item.ingredient.IngredientJS")
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 7. Mappings & Port-Catalog Class/Field/Method Rewrites + Access Transformers
    // -------------------------------------------------------------------------

    private fun rewriteClassAndMemberMappings(ctx: FileRewriteContext) {
        val cu = ctx.cu
        val targetIndex = ctx.sdkContext.targetIndex
        val mappings = ctx.sdkContext.mappings

        // 7a. Rewrite imports via EXTRA_CLASS_RENAMES -> mappings.classRenames -> --port-catalog
        val origImpMap = HashMap(ctx.impMap)
        for (imp in cu.imports.toList()) {
            if (imp.isAsterisk) continue
            val orig = imp.nameAsString
            if (orig in ctx.importsToRemove) continue
            var mapped = mapClassFqn(orig, ctx)
            if (mapped == orig && ctx.sdkContext.isCatalogPackage(orig) && targetIndex != null && !targetIndex.has(orig)) {
                val origSimple = orig.substringAfterLast('.')
                val origPkg = orig.substringBeforeLast('.', "")
                if (origPkg.isNotEmpty()) {
                    val staticMethods = cu.findAll(MethodCallExpr::class.java)
                        .filter { mc -> mc.scope.map { it is NameExpr && it.nameAsString == origSimple }.orElse(false) }
                        .map { it.nameAsString to it.arguments.size }
                        .toSet()
                    val staticFields = cu.findAll(FieldAccessExpr::class.java)
                        .filter { fa -> fa.scope is NameExpr && (fa.scope as NameExpr).nameAsString == origSimple }
                        .map { it.nameAsString }
                        .toSet()
                    if (staticMethods.isNotEmpty() || staticFields.isNotEmpty()) {
                        val pkgPrefix = "$origPkg."
                        val matches = targetIndex.classes.keys.filter { cand ->
                            cand.startsWith(pkgPrefix) &&
                                '.' !in cand.substring(pkgPrefix.length) &&
                                '$' !in cand &&
                                staticMethods.all { (mName, arity) ->
                                    targetIndex.findMethodByArity(cand, mName, arity).any { it.isStatic && it.isVisible }
                                } &&
                                staticFields.all { fName ->
                                    targetIndex.findField(cand, fName)?.let { it.isStatic && it.isVisible } == true
                                }
                        }
                        if (matches.size == 1) {
                            mapped = matches.single().replace('$', '.')
                        }
                    }
                }
            }
            if (mapped != orig) {
                val before = imp.toString().trim()
                imp.setName(mapped)
                val rule = if (ctx.sdkContext.isCatalogPackage(orig)) RULE_CATALOG_APIS else RULE_SDK_MAPPINGS
                ctx.record(ctx.lineOf(imp), "Remap import $orig -> $mapped", before, imp.toString().trim(), rule)
                val origSimple = orig.substringAfterLast('.')
                ctx.remappedSimpleTypes[origSimple] = mapped
                ctx.impMap.remove(origSimple)
                ctx.impMap[mapped.substringAfterLast('.')] = mapped
            }
        }

        // 7b. Rewrite ClassOrInterfaceType names when class renamed (longest/innermost-first so
        // nested renames like DrawSelectionEvent.HighlightBlock -> RenderHighlightEvent.Block fire
        // before their outer scope DrawSelectionEvent is rewritten).
        val handledScopeNodes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val orderedCits = cu.findAll(ClassOrInterfaceType::class.java).sortedByDescending { it.nameWithScope.length }
        for (cit in orderedCits) {
            if (cit in handledScopeNodes) continue
            val raw = cit.nameWithScope
            val remappedFromImport = ctx.remappedSimpleTypes[raw]
            val origNestedCandidate = if ('.' in raw) {
                val first = raw.substringBefore('.')
                origImpMap[first]?.let { "$it.${raw.substringAfter('.')}" }
            } else null
            val fqn = origNestedCandidate ?: resolveTypeFqn(cit, ctx) ?: remappedFromImport
            val candidate = fqn ?: raw
            val mapped = remappedFromImport ?: mapClassFqn(candidate, ctx)
            if (remappedFromImport != null || mapped != candidate) {
                val oldScope = cit.scope.orElse(null)
                val before = cit.toString()
                val mappedDots = mapped.replace('$', '.')
                val newSimple = mappedDots.substringAfterLast('.')
                val mappedPkg = mappedDots.substringBeforeLast('.')
                val hasNestedTarget = '$' in mapped ||
                    (targetIndex != null && targetIndex.resolveBinaryName(mappedDots)?.contains('$') == true) ||
                    mappedPkg.substringAfterLast('.').firstOrNull()?.isUpperCase() == true
                if (hasNestedTarget && '.' in raw) {
                    val outerRef = qualifyTypeRef(mappedPkg, cit, ctx, expressionContext = false)
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType(outerRef))
                    cit.setName(newSimple)
                    if (oldScope != null) {
                        var walk: ClassOrInterfaceType? = oldScope
                        while (walk != null) {
                            handledScopeNodes += walk
                            walk = walk.scope.orElse(null)
                        }
                    }
                    val rule = if (ctx.sdkContext.isCatalogPackage(candidate)) RULE_CATALOG_APIS else RULE_SDK_MAPPINGS
                    ctx.record(ctx.lineOf(cit), "Update renamed nested type $before -> ${cit.nameWithScope}", before, cit.toString(), rule)
                } else {
                    val hasForeignScope = '.' in raw && !raw.startsWith(mappedPkg)
                    if (hasForeignScope) {
                        cit.removeScope()
                    }
                    if (mapped == "net.minecraft.world.level.levelgen.structure.Structure") {
                        cit.removeTypeArguments()
                    }
                    if (cit.nameAsString != newSimple || hasForeignScope) {
                        val targetRef = qualifyTypeRef(mappedDots, cit, ctx, expressionContext = false)
                        if ('.' in targetRef && cit.nameWithScope != targetRef) {
                            val replacement = StaticJavaParser.parseClassOrInterfaceType(targetRef)
                            cit.typeArguments.ifPresent { replacement.setTypeArguments(NodeList(it.map { a -> a.clone() })) }
                            cit.replace(replacement)
                            val rule = if (ctx.sdkContext.isCatalogPackage(candidate)) RULE_CATALOG_APIS else RULE_SDK_MAPPINGS
                            ctx.record(ctx.lineOf(replacement), "Update renamed type $before -> $targetRef", before, replacement.toString(), rule)
                        } else if (cit.nameAsString != newSimple || before != cit.toString()) {
                            cit.setName(targetRef)
                            val rule = if (ctx.sdkContext.isCatalogPackage(candidate)) RULE_CATALOG_APIS else RULE_SDK_MAPPINGS
                            ctx.record(ctx.lineOf(cit), "Update renamed type $before -> $targetRef", before, cit.toString(), rule)
                        }
                    }
                }
            } else if (targetIndex != null && fqn != null && fqn !in ctx.sourceClassFqns) {
                // Check mappings.classRenames by direct binary lookup
                val direct = EXTRA_CLASS_RENAMES[fqn] ?: mappings.classRenames[fqn]
                if (direct != null && direct != fqn) {
                    val dotDirect = direct.replace('$', '.')
                    val targetRef = qualifyTypeRef(dotDirect, cit, ctx, expressionContext = false)
                    val before = cit.toString()
                    if ('.' in targetRef) {
                        val replacement = StaticJavaParser.parseClassOrInterfaceType(targetRef)
                        cit.typeArguments.ifPresent { replacement.setTypeArguments(NodeList(it.map { a -> a.clone() })) }
                        cit.replace(replacement)
                        ctx.record(ctx.lineOf(replacement), "Update mapped type $before -> $targetRef", before, replacement.toString(), RULE_SDK_MAPPINGS)
                    } else {
                        cit.removeScope()
                        cit.setName(targetRef)
                        ctx.record(ctx.lineOf(cit), "Update mapped type $before -> $targetRef", before, cit.toString(), RULE_SDK_MAPPINGS)
                    }
                }
            }
        }

        // 7b-2. Rewrite static class qualifier NameExprs for imported renamed classes
        if (ctx.remappedSimpleTypes.isNotEmpty()) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                val mapped = ctx.remappedSimpleTypes[ne.nameAsString] ?: continue
                val parent = ne.parentNode.orElse(null)
                val isStaticScope = (parent is FieldAccessExpr && parent.scope === ne) ||
                    (parent is MethodCallExpr && parent.scope.orElse(null) === ne) ||
                    (parent is MethodReferenceExpr && parent.scope === ne)
                if (!isStaticScope) continue
                val newSimple = mapped.substringAfterLast('.').substringAfterLast('$')
                if (newSimple == ne.nameAsString) continue
                val enclosingMethod = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
                val shadowed = enclosingMethod != null && (
                    enclosingMethod.parameters.any { it.nameAsString == ne.nameAsString } ||
                        enclosingMethod.findAll(VariableDeclarator::class.java).any { it.nameAsString == ne.nameAsString }
                    )
                if (shadowed) continue
                val targetRef = qualifyTypeRef(mapped.replace('$', '.'), ne, ctx, expressionContext = true)
                val before = ne.nameAsString
                if ('.' in targetRef) {
                    ne.replace(StaticJavaParser.parseExpression(targetRef))
                } else {
                    ne.setName(targetRef)
                }
                ctx.record(ctx.lineOf(ne), "Update static reference to renamed class $before -> $targetRef", before, targetRef, RULE_SDK_MAPPINGS)
            }
        }

        // 7c. Field & method renames from `mappings` + AT emission for inaccessible MC/Forge members
        if (targetIndex != null) {
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scFqn = resolveExprType(fa.scope, ctx)?.let { mapClassFqn(it, ctx) } ?: continue
                val bin = targetIndex.resolveBinaryName(scFqn) ?: continue
                val renamed = mappings.mapField(bin, fa.nameAsString, targetIndex)
                if (renamed != null && renamed.mojName != fa.nameAsString) {
                    val before = fa.toString()
                    fa.setName(renamed.mojName)
                    ctx.record(ctx.lineOf(fa), "Rename mapped field ${before.substringAfterLast('.')} -> ${renamed.mojName}", before, fa.toString(), RULE_SDK_MAPPINGS)
                }
                val mem = targetIndex.findField(bin, fa.nameAsString)
                if (mem != null && !mem.isPublic && mem.owner.startsWith("net.minecraft.") &&
                    !isMemberAccessible(fa, fa.scope, mem, ctx, targetIndex)
                ) {
                    val srg = mappings.srgField(mem.owner, mem.name, targetIndex) ?: mem.name
                    ctx.sdkContext.recordAtEntry(ctx.project, "public ${mem.owner} $srg # ${mem.name}")
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scFqn = mc.scope.orElse(null)?.let { resolveExprType(it, ctx) }?.let { mapClassFqn(it, ctx) } ?: continue
                val bin = targetIndex.resolveBinaryName(scFqn) ?: continue
                if (targetIndex.findMethodByArity(bin, mc.nameAsString, mc.arguments.size).isEmpty()) {
                    val mapped = mappings.mapMethod(bin, mc.nameAsString, mc.arguments.size, targetIndex).firstOrNull()
                    if (mapped != null && mapped.mojName != mc.nameAsString) {
                        val before = mc.toString()
                        mc.setName(mapped.mojName)
                        ctx.record(ctx.lineOf(mc), "Rename mapped method ${before} -> ${mc.nameAsString}", before, mc.toString(), RULE_SDK_MAPPINGS)
                    }
                }
                val candidates = targetIndex.findMethodByArity(bin, mc.nameAsString, mc.arguments.size)
                val mem = if (candidates.any { it.isPublic }) null else candidates.firstOrNull()
                if (mem != null && !mem.isPublic && mem.owner.startsWith("net.minecraft.") &&
                    !isMemberAccessible(mc, mc.scope.orElse(null), mem, ctx, targetIndex)
                ) {
                    val srg = mappings.srgMethod(mem.owner, mem.name, mem.desc, targetIndex) ?: mem.name
                    ctx.sdkContext.recordAtEntry(ctx.project, "public ${mem.owner} $srg${mem.desc} # ${mem.name}")
                }
            }
        }
    }

    private fun isMemberAccessible(
        node: com.github.javaparser.ast.Node,
        scope: Expression?,
        mem: Forge1182SdkIndex.Member,
        ctx: FileRewriteContext,
        targetIndex: Forge1182SdkIndex,
    ): Boolean {
        if (mem.isPublic) return true
        val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val ownerPkg = mem.owner.substringBeforeLast('.', "")
        if (!mem.isPrivate && pkg == ownerPkg) return true
        if (mem.isProtected) {
            if (scope == null || scope is com.github.javaparser.ast.expr.SuperExpr || scope is com.github.javaparser.ast.expr.ThisExpr) {
                return true
            }
            val enclosingCls = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (enclosingCls != null) {
                val isSubclass = collectSdkSuperBins(enclosingCls, ctx, targetIndex).any { bin ->
                    targetIndex.isSubtype(bin, mem.owner)
                }
                if (isSubclass) {
                    val scFqn = resolveExprType(scope, ctx)?.let { targetIndex.resolveBinaryName(mapClassFqn(it, ctx)) }
                    val enclFqn = typeFqn(ctx.cu, enclosingCls)
                    if (scFqn == null || scFqn == enclFqn || targetIndex.isSubtype(scFqn, enclFqn)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun enclosingClassChainTag(cls: ClassOrInterfaceDeclaration): String {
        val chain = mutableListOf<String>()
        var cur: com.github.javaparser.ast.Node? = cls
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                chain += cur.nameAsString
            }
            cur = cur.parentNode.orElse(null)
        }
        return chain.asReversed().joinToString("_").replace(Regex("[^A-Za-z0-9_]+"), "_").trim('_')
            .ifEmpty { "Generated" }
    }

    // -------------------------------------------------------------------------
    // 8. Client-only Dist.CLIENT Isolation in Common Classes
    // -------------------------------------------------------------------------

    private fun isClientOnlyFqn(fqn: String, cu: CompilationUnit): Boolean {
        val clean = fqn.substringBefore('<').trim()
        if (clean.isEmpty()) return false
        if (clean.startsWith("net.minecraft.client.")) return true
        if (clean.startsWith("com.mojang.blaze3d.")) return true
        if (clean.startsWith("net.minecraftforge.client.") && !clean.startsWith("net.minecraftforge.client.extensions.common.")) {
            return true
        }
        if (".datagen." in clean || clean.endsWith(".datagen")) return false
        if (".client." in clean || clean.endsWith(".client")) return true
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        if (".datagen." !in pkg && (".client." in pkg || pkg.endsWith(".client"))) {
            return clean.startsWith("$pkg.")
        }
        return false
    }

    private fun resolveTypeFqnAny(t: Type, ctx: FileRewriteContext): String? =
        (t as? ClassOrInterfaceType)?.let { resolveTypeFqn(it, ctx) }

    private fun isClientOnlyEvent(paramType: Type, ctx: FileRewriteContext): Boolean {
        val fqn = resolveTypeFqnAny(paramType, ctx) ?: paramType.asString().substringBefore('<').trim()
        return fqn.startsWith("net.minecraftforge.client.event.") ||
            fqn == "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent" ||
            fqn.startsWith("net.minecraft.client.")
    }

    private fun isClientOnlySubscriberAnnotation(ann: AnnotationExpr): Boolean {
        val valueExpr: Expression = when (ann) {
            is MarkerAnnotationExpr -> return false
            is SingleMemberAnnotationExpr -> ann.memberValue
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value ?: return false
            else -> return false
        }
        val text = valueExpr.toString()
        return "CLIENT" in text && "DEDICATED_SERVER" !in text
    }

    private fun isClassClientOnly(cls: ClassOrInterfaceDeclaration, cu: CompilationUnit, ctx: FileRewriteContext): Boolean {
        var cur: com.github.javaparser.ast.Node? = cls
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                val n = cur.nameAsString
                if (n.startsWith("ModporterClientHooks_") || n.startsWith("ModporterClientEvents_")) return true
                for (ann in cur.annotations) {
                    val annName = ann.nameAsString
                    if (annName == "OnlyIn" || annName.endsWith(".OnlyIn")) {
                        if ("CLIENT" in ann.toString()) return true
                    }
                    if (annName == "EventBusSubscriber" || annName.endsWith(".EventBusSubscriber")) {
                        if (isClientOnlySubscriberAnnotation(ann)) return true
                    }
                    if (annName == "Mixin" || annName.endsWith(".Mixin")) return true
                }
                for (ext in cur.extendedTypes + cur.implementedTypes) {
                    val fqn = resolveTypeFqn(ext, ctx) ?: ext.nameWithScope
                    if (isClientOnlyFqn(fqn, cu)) return true
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        if (".datagen." in pkg || pkg.endsWith(".datagen")) return true
        if (".client." in pkg || pkg.endsWith(".client")) return true
        val targetIndex = ctx.sdkContext.targetIndex ?: return false
        return collectSdkSuperBins(cls, ctx, targetIndex).any { bin ->
            targetIndex.isSubtype(bin, "net.minecraft.data.DataProvider") ||
                isClientOnlyFqn(bin.replace('$', '.'), cu)
        }
    }

    private fun containsClientOnlyTypeRef(node: com.github.javaparser.ast.Node, ctx: FileRewriteContext): Boolean {
        val cu = ctx.cu
        for (cit in node.findAll(ClassOrInterfaceType::class.java)) {
            val raw = cit.nameWithScope.substringBefore('<')
            val fqn = resolveTypeFqn(cit, ctx) ?: ctx.impMap[raw] ?: raw
            if (isClientOnlyFqn(fqn, cu)) return true
        }
        for (oce in node.findAll(ObjectCreationExpr::class.java)) {
            val raw = oce.type.nameWithScope.substringBefore('<')
            val fqn = resolveTypeFqn(oce.type, ctx) ?: ctx.impMap[raw] ?: raw
            if (isClientOnlyFqn(fqn, cu)) return true
        }
        for (mre in node.findAll(MethodReferenceExpr::class.java)) {
            val sc = mre.scope
            val fqn = when (sc) {
                is TypeExpr -> (sc.type as? ClassOrInterfaceType)?.let { resolveTypeFqn(it, ctx) ?: ctx.impMap[it.nameWithScope] ?: it.nameWithScope }
                is NameExpr -> ctx.impMap[sc.nameAsString] ?: if (sc.nameAsString.firstOrNull()?.isUpperCase() == true) resolveTypeNameInFile(sc.nameAsString, ctx) else null
                else -> null
            }
            if (fqn != null && isClientOnlyFqn(fqn, cu)) return true
        }
        for (fa in node.findAll(FieldAccessExpr::class.java)) {
            val sc = fa.scope
            if (sc is NameExpr && (sc.nameAsString in ctx.impMap || sc.nameAsString.firstOrNull()?.isUpperCase() == true)) {
                val fqn = ctx.impMap[sc.nameAsString] ?: resolveTypeNameInFile(sc.nameAsString, ctx)
                if (fqn != null && isClientOnlyFqn(fqn, cu)) return true
            }
        }
        for (mc in node.findAll(MethodCallExpr::class.java)) {
            val sc = mc.scope.orElse(null)
            if (sc is NameExpr && (sc.nameAsString in ctx.impMap || sc.nameAsString.firstOrNull()?.isUpperCase() == true)) {
                val fqn = ctx.impMap[sc.nameAsString] ?: resolveTypeNameInFile(sc.nameAsString, ctx)
                if (fqn != null && isClientOnlyFqn(fqn, cu)) return true
            }
        }
        return false
    }

    private fun resolveTypeNameInFile(simpleOrQual: String, ctx: FileRewriteContext): String? {
        ctx.impMap[simpleOrQual]?.let { return it }
        val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val pkgCand = if (pkg.isNotEmpty()) "$pkg.$simpleOrQual" else simpleOrQual
        if (pkgCand in ctx.sourceClassFqns) return pkgCand
        if (simpleOrQual in ctx.sourceClassFqns) return simpleOrQual
        return null
    }

    private fun hasSubscribeEvent(m: MethodDeclaration): Boolean =
        m.annotations.any { it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent") }

    private fun isolateClientOnlyCode(ctx: FileRewriteContext) {
        val cu = ctx.cu

        // Part 1: Scope or extract client-only `@SubscribeEvent` handlers inside `@Mod.EventBusSubscriber` classes
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if (cls.isInterface || isClassClientOnly(cls, cu, ctx)) continue
            val subAnn = cls.annotations.firstOrNull {
                it.nameAsString == "EventBusSubscriber" || it.nameAsString.endsWith(".EventBusSubscriber")
            } ?: continue
            if (isClientOnlySubscriberAnnotation(subAnn)) continue

            val directMethods = cls.methods.filter { it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === cls }
            val allSubs = directMethods.filter { it.isStatic && hasSubscribeEvent(it) }
            val clientSubs = allSubs.filter { m ->
                (m.parameters.size == 1 && isClientOnlyEvent(m.parameters[0].type, ctx)) ||
                    containsClientOnlyTypeRef(m, ctx)
            }
            if (clientSubs.isEmpty()) continue

            val hasCommonStaticFieldInit = cls.fields.filter { it.isStatic }.any { fd ->
                val fType = fd.commonType
                val fFqn = resolveTypeFqnAny(fType, ctx) ?: fType.asString().substringBefore('<').trim()
                if (isClientOnlyFqn(fFqn, cu)) return@any false
                fd.variables.any { v ->
                    v.initializer.map { init ->
                        init.findAll(MethodCallExpr::class.java).isNotEmpty() ||
                            init.findAll(ObjectCreationExpr::class.java).isNotEmpty()
                    }.orElse(false)
                }
            }
            val isModEntry = cls.annotations.any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") }

            if (clientSubs.size == allSubs.size && !hasCommonStaticFieldInit && !isModEntry) {
                val beforeAnn = subAnn.toString()
                val modIdFallback = "\"${ctx.defaultModId ?: "modporter"}\""
                val pairs = NodeList<MemberValuePair>()
                when (subAnn) {
                    is NormalAnnotationExpr -> {
                        for (p in subAnn.pairs) {
                            if (p.nameAsString != "value") pairs += p.clone()
                        }
                    }
                    is SingleMemberAnnotationExpr -> {
                        pairs += MemberValuePair("modid", subAnn.memberValue.clone())
                    }
                }
                if (pairs.none { it.nameAsString == "modid" }) {
                    pairs += MemberValuePair("modid", StaticJavaParser.parseExpression(modIdFallback))
                }
                pairs += MemberValuePair("value", StaticJavaParser.parseExpression("Dist.CLIENT"))
                val replacement = NormalAnnotationExpr(subAnn.name.clone(), pairs)
                subAnn.replace(replacement)
                ctx.addImport("net.minecraftforge.api.distmarker.Dist")
                ctx.record(ctx.lineOf(replacement), "Add value = Dist.CLIENT to client-only @EventBusSubscriber on ${cls.nameAsString}", beforeAnn, replacement.toString(), RULE_CLIENT_RENDERING)
            } else {
                val modidExpr = when (subAnn) {
                    is NormalAnnotationExpr -> subAnn.pairs.firstOrNull { it.nameAsString == "modid" }?.value?.toString()
                    is SingleMemberAnnotationExpr -> subAnn.memberValue.toString()
                    else -> null
                } ?: "\"${ctx.defaultModId ?: "modporter"}\""
                val busExpr = (subAnn as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "bus" }?.value?.toString()
                    ?: "Mod.EventBusSubscriber.Bus.FORGE"
                val nestedName = "ModporterClientEvents_${enclosingClassChainTag(cls)}"
                val nestedCls = ClassOrInterfaceDeclaration(
                    NodeList(Modifier.publicModifier(), Modifier.staticModifier()),
                    false,
                    nestedName,
                )
                nestedCls.addAnnotation(
                    StaticJavaParser.parseAnnotation("@Mod.EventBusSubscriber(modid = $modidExpr, bus = $busExpr, value = Dist.CLIENT)")
                )
                for (m in clientSubs) {
                    val beforeM = m.toString()
                    nestedCls.addMember(m.clone())
                    m.remove()
                    ctx.record(ctx.lineOf(cls), "Extract client-only @SubscribeEvent '${m.nameAsString}' from ${cls.nameAsString} into $nestedName", beforeM, nestedName, RULE_CLIENT_RENDERING)
                }
                cls.addMember(nestedCls)
                ctx.addImport("net.minecraftforge.api.distmarker.Dist")
                ctx.addImport("net.minecraftforge.fml.common.Mod")
            }
        }

        // Part 2: Statement-level isolation of client-only expressions in common classes via ModporterClientHooks_<Owner>
        val staticImportSymbols = cu.imports.filter { it.isStatic }.map { imp ->
            if (imp.isAsterisk) imp.nameAsString else imp.nameAsString.substringAfterLast('.')
        }.toSet()
        val hasWildcardStaticImport = cu.imports.any { it.isStatic && it.isAsterisk }

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if (cls.isInterface || cls.typeParameters.isEmpty().not() || isClassClientOnly(cls, cu, ctx)) continue
            val ownerTag = enclosingClassChainTag(cls)
            val hookClassName = "ModporterClientHooks_$ownerTag"
            var hookClass = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull { it.nameAsString == hookClassName }
            var hookCounter = hookClass?.methods?.size ?: 0

            val staticFieldsOnCls = cls.fields.filter { it.isStatic }.flatMap { fd -> fd.variables.map { it.nameAsString } }.toSet()
            val instanceFieldsOnCls = cls.fields.filter { !it.isStatic }.flatMap { fd -> fd.variables.map { it.nameAsString } }.toSet()
            val staticMethodsOnCls = cls.methods.filter { it.isStatic }.map { it.nameAsString }.toSet()
            val instanceMethodsOnCls = cls.methods.filter { !it.isStatic }.map { it.nameAsString }.toSet()
            val targetIndex = ctx.sdkContext.targetIndex
            val superBins = if (targetIndex != null) collectSdkSuperBins(cls, ctx, targetIndex) else emptyList()

            val callables: List<com.github.javaparser.ast.body.CallableDeclaration<*>> =
                (cls.methods.filter { it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === cls } +
                    cls.constructors.filter { it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === cls })

            for (callable in callables) {
                if (callable.thrownExceptions.isNotEmpty()) continue
                val paramClient = callable.parameters.any { p ->
                    val fqn = resolveTypeFqnAny(p.type, ctx) ?: p.typeAsString.substringBefore('<').trim()
                    isClientOnlyFqn(fqn, cu)
                }
                if (paramClient) continue
                if (callable is MethodDeclaration) {
                    val retFqn = resolveTypeFqnAny(callable.type, ctx) ?: callable.typeAsString.substringBefore('<').trim()
                    if (isClientOnlyFqn(retFqn, cu)) continue
                }
                val body = when (callable) {
                    is MethodDeclaration -> callable.body.orElse(null)
                    is ConstructorDeclaration -> callable.body
                    else -> null
                } ?: continue

                val candidateStmts = mutableListOf<ExpressionStmt>()
                collectIsolatableExpressionStmts(body, cls, callable, ctx, candidateStmts)
                if (candidateStmts.isEmpty()) continue

                val isStaticCallable = callable is MethodDeclaration && callable.isStatic
                for (stmt in candidateStmts) {
                    if (!isSafeToIsolateStmt(stmt)) continue
                    val scopeVars = collectInScopeVariables(stmt, callable)
                    val mutatedNames = collectMutatedVarNames(stmt)
                    val boundInsideStmt = collectBoundNamesInside(stmt)

                    val capturedOrder = linkedMapOf<String, Type>()
                    val unqualifiedInstanceFieldRefs = mutableListOf<NameExpr>()
                    var abortStmt = false

                    for (ne in stmt.findAll(NameExpr::class.java)) {
                        val name = ne.nameAsString
                        if (name in boundInsideStmt) continue
                        val outerType = scopeVars[name]
                        if (outerType != null) {
                            if (name in mutatedNames) {
                                abortStmt = true
                                break
                            }
                            if (outerType is UnknownType || outerType is VarType) {
                                val resolvedFqn = resolveExprType(ne, ctx)
                                if (resolvedFqn == null || isClientOnlyFqn(resolvedFqn, cu)) {
                                    abortStmt = true
                                    break
                                }
                                capturedOrder[name] = StaticJavaParser.parseType(resolvedFqn.substringAfterLast('.'))
                            } else {
                                val fqn = resolveTypeFqnAny(outerType, ctx) ?: outerType.asString().substringBefore('<').trim()
                                if (isClientOnlyFqn(fqn, cu)) {
                                    abortStmt = true
                                    break
                                }
                                capturedOrder[name] = outerType.clone()
                            }
                            continue
                        }
                        if (name in staticFieldsOnCls || name in ctx.impMap ||
                            resolveTypeNameInFile(name, ctx) != null || name in staticImportSymbols ||
                            hasWildcardStaticImport || name.firstOrNull()?.isUpperCase() == true
                        ) {
                            continue
                        }
                        val isInstField = !isStaticCallable && (
                            name in instanceFieldsOnCls ||
                                (targetIndex != null && superBins.any { bin -> targetIndex.findField(bin, name)?.let { !it.isStatic } == true })
                            )
                        if (isInstField) {
                            unqualifiedInstanceFieldRefs += ne
                            continue
                        }
                        val isSuperStaticField = targetIndex != null && superBins.any { bin -> targetIndex.findField(bin, name)?.isStatic == true }
                        if (isSuperStaticField) continue
                        abortStmt = true
                        break
                    }
                    if (abortStmt) continue

                    val unqualifiedInstanceCalls = mutableListOf<MethodCallExpr>()
                    for (mc in stmt.findAll(MethodCallExpr::class.java)) {
                        if (mc.scope.isPresent) continue
                        val mName = mc.nameAsString
                        if (mName in staticMethodsOnCls || mName in staticImportSymbols || hasWildcardStaticImport) continue
                        val isInstMethod = !isStaticCallable && (
                            mName in instanceMethodsOnCls ||
                                (targetIndex != null && superBins.any { bin -> targetIndex.findMethodByArity(bin, mName, mc.arguments.size).any { !it.isStatic } })
                            )
                        if (isInstMethod) {
                            unqualifiedInstanceCalls += mc
                            continue
                        }
                        abortStmt = true
                        break
                    }
                    if (abortStmt) continue

                    val before = stmt.toString()
                    val clonedStmt = stmt.clone()
                    val callArgs = mutableListOf<Expression>()
                    val hookMethod = MethodDeclaration(NodeList(Modifier.privateModifier(), Modifier.staticModifier()), VoidType(), "hook_${++hookCounter}")
                    if (!isStaticCallable) {
                        val selfParamName = "_self"
                        hookMethod.addParameter(cls.nameAsString, selfParamName)
                        callArgs += ThisExpr()
                        for (te in clonedStmt.findAll(ThisExpr::class.java).toList()) {
                            val typeName = te.typeName.map { it.asString() }.orElse(null)
                            if (typeName == null || typeName == cls.nameAsString) {
                                te.replace(NameExpr(selfParamName))
                            }
                        }
                        val clonedBound = collectBoundNamesInside(clonedStmt)
                        if (unqualifiedInstanceFieldRefs.isNotEmpty() || unqualifiedInstanceCalls.isNotEmpty()) {
                            for (ne in clonedStmt.findAll(NameExpr::class.java).toList()) {
                                val n = ne.nameAsString
                                if (n in clonedBound || n in scopeVars || n in staticFieldsOnCls ||
                                    n in ctx.impMap || resolveTypeNameInFile(n, ctx) != null ||
                                    n in staticImportSymbols || n.firstOrNull()?.isUpperCase() == true
                                ) continue
                                if (n in instanceFieldsOnCls || (targetIndex != null && superBins.any { bin -> targetIndex.findField(bin, n)?.let { !it.isStatic } == true })) {
                                    ne.replace(FieldAccessExpr(NameExpr(selfParamName), n))
                                }
                            }
                            for (mc in clonedStmt.findAll(MethodCallExpr::class.java).toList()) {
                                if (mc.scope.isPresent) continue
                                val mName = mc.nameAsString
                                if (mName in staticMethodsOnCls || mName in staticImportSymbols) continue
                                if (mName in instanceMethodsOnCls || (targetIndex != null && superBins.any { bin -> targetIndex.findMethodByArity(bin, mName, mc.arguments.size).any { !it.isStatic } })) {
                                    mc.setScope(NameExpr(selfParamName))
                                }
                            }
                        }
                        for (mref in clonedStmt.findAll(MethodReferenceExpr::class.java).toList()) {
                            val n = when (val refScope = mref.scope) {
                                is NameExpr -> refScope.nameAsString
                                is com.github.javaparser.ast.expr.TypeExpr -> refScope.type.asString()
                                else -> continue
                            }
                            if ('.' in n || n in clonedBound || n in scopeVars || n in staticFieldsOnCls ||
                                n in ctx.impMap || resolveTypeNameInFile(n, ctx) != null ||
                                n in staticImportSymbols || n.firstOrNull()?.isUpperCase() == true
                            ) continue
                            if (n in instanceFieldsOnCls || (targetIndex != null && superBins.any { bin -> targetIndex.findField(bin, n)?.let { !it.isStatic } == true })) {
                                mref.setScope(FieldAccessExpr(NameExpr(selfParamName), n))
                            }
                        }
                        for (assign in clonedStmt.findAll(AssignExpr::class.java)) {
                            val tgt = assign.target
                            if (tgt is FieldAccessExpr && tgt.scope.toString() == selfParamName) {
                                val fName = tgt.nameAsString
                                for (fd in cls.fields) {
                                    if (!fd.isStatic && fd.isFinal && fd.variables.any { it.nameAsString == fName }) {
                                        fd.setFinal(false)
                                    }
                                }
                            }
                        }
                    }
                    for ((vName, vType) in capturedOrder) {
                        hookMethod.addParameter(vType, vName)
                        callArgs += NameExpr(vName)
                    }
                    hookMethod.setBody(BlockStmt(NodeList(clonedStmt)))

                    if (hookClass == null) {
                        hookClass = ClassOrInterfaceDeclaration(
                            NodeList(Modifier.privateModifier(), Modifier.staticModifier(), Modifier.finalModifier()),
                            false,
                            hookClassName,
                        )
                        cls.addMember(hookClass)
                    }
                    hookClass.addMember(hookMethod)

                    val argStr = callArgs.joinToString(", ") { it.toString() }
                    val replacement = StaticJavaParser.parseStatement(
                        "DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> $hookClassName.${hookMethod.nameAsString}($argStr));"
                    )
                    stmt.replace(replacement)
                    ctx.addImport("net.minecraftforge.api.distmarker.Dist")
                    ctx.addImport("net.minecraftforge.fml.DistExecutor")
                    ctx.record(ctx.lineOf(replacement), "Isolate client-only statement in ${cls.nameAsString} into $hookClassName.${hookMethod.nameAsString}", before, replacement.toString(), RULE_CLIENT_RENDERING)
                }
            }
        }
    }

    private fun collectIsolatableExpressionStmts(
        node: com.github.javaparser.ast.Node,
        ownerCls: ClassOrInterfaceDeclaration,
        ownerCallable: com.github.javaparser.ast.body.CallableDeclaration<*>,
        ctx: FileRewriteContext,
        out: MutableList<ExpressionStmt>,
    ) {
        if (node is ClassOrInterfaceDeclaration && node !== ownerCls) return
        if (node is ObjectCreationExpr && node.anonymousClassBody.isPresent) return
        if (node is MethodCallExpr) {
            val sc = node.scope.map { it.toString() }.orElse("")
            if (sc == "DistExecutor" || sc == "net.minecraftforge.fml.DistExecutor") return
        }
        if (node is ExpressionStmt && node.parentNode.orElse(null) !is LambdaExpr) {
            if (containsClientOnlyTypeRef(node, ctx)) {
                out += node
                return
            }
        }
        for (child in node.childNodes.toList()) {
            collectIsolatableExpressionStmts(child, ownerCls, ownerCallable, ctx, out)
        }
    }

    private fun isSafeToIsolateStmt(stmt: ExpressionStmt): Boolean {
        if (stmt.findAll(SuperExpr::class.java).isNotEmpty()) return false
        if (stmt.findAll(ReturnStmt::class.java).isNotEmpty()) return false
        if (stmt.findAll(BreakStmt::class.java).isNotEmpty()) return false
        if (stmt.findAll(ContinueStmt::class.java).isNotEmpty()) return false
        if (stmt.findAll(ThrowStmt::class.java).isNotEmpty()) return false
        if (stmt.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return false
        if (stmt.expression is VariableDeclarationExpr) return false
        if (stmt.findAll(VariableDeclarationExpr::class.java).isNotEmpty()) return false
        return true
    }

    private fun collectInScopeVariables(
        stmt: ExpressionStmt,
        callable: com.github.javaparser.ast.body.CallableDeclaration<*>,
    ): Map<String, Type> {
        val result = linkedMapOf<String, Type>()
        for (p in callable.parameters) {
            result[p.nameAsString] = p.type
        }
        var cur: com.github.javaparser.ast.Node? = stmt
        while (cur != null && cur !== callable) {
            val parent = cur.parentNode.orElse(null)
            when (parent) {
                is BlockStmt -> {
                    for (sibling in parent.statements) {
                        if (sibling === cur) break
                        if (sibling is ExpressionStmt) {
                            val vde = sibling.expression as? VariableDeclarationExpr ?: continue
                            for (v in vde.variables) {
                                result[v.nameAsString] = v.type
                            }
                        }
                    }
                }
                is ForEachStmt -> {
                    if (parent.body === cur) {
                        for (v in parent.variable.variables) {
                            result[v.nameAsString] = v.type
                        }
                    }
                }
                is ForStmt -> {
                    for (init in parent.initialization) {
                        if (init is VariableDeclarationExpr) {
                            for (v in init.variables) {
                                result[v.nameAsString] = v.type
                            }
                        }
                    }
                }
                is CatchClause -> {
                    if (parent.body === cur) {
                        val p = parent.parameter
                        result[p.nameAsString] = p.type
                    }
                }
            }
            cur = parent
        }
        return result
    }

    private fun collectMutatedVarNames(node: com.github.javaparser.ast.Node): Set<String> {
        val mutated = hashSetOf<String>()
        for (a in node.findAll(AssignExpr::class.java)) {
            (a.target as? NameExpr)?.let { mutated += it.nameAsString }
        }
        for (u in node.findAll(UnaryExpr::class.java)) {
            if (u.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)) {
                (u.expression as? NameExpr)?.let { mutated += it.nameAsString }
            }
        }
        return mutated
    }

    private fun collectBoundNamesInside(node: com.github.javaparser.ast.Node): Set<String> {
        val bound = hashSetOf<String>()
        node.findAll(VariableDeclarator::class.java).forEach { bound += it.nameAsString }
        node.findAll(LambdaExpr::class.java).forEach { l -> l.parameters.forEach { bound += it.nameAsString } }
        node.findAll(CatchClause::class.java).forEach { c -> bound += c.parameter.nameAsString }
        return bound
    }

    fun finalizeImports(ctx: FileRewriteContext) {
        val cu = ctx.cu
        if (ctx.importsToRemove.isNotEmpty()) {
            val existing = cu.imports.toList()
            for (imp in existing) {
                val name = imp.nameAsString
                val simple = name.substringAfterLast('.')
                val unconditionallyRemoved = name in COMPONENT_REMOVED_FQNS
                val stillReferenced = !unconditionallyRemoved && simpleNameReferencedInCode(cu, simple)
                if (name in ctx.importsToRemove && !stillReferenced) {
                    imp.remove()
                    ctx.modified = true
                }
            }
        }

        // Remove `java.util.Random` only if `Random` simple name is no longer referenced
        cu.imports.firstOrNull { !it.isAsterisk && it.nameAsString == "java.util.Random" }?.let { imp ->
            if (!simpleNameReferencedInCode(cu, "Random")) {
                imp.remove()
                ctx.modified = true
            }
        }

        if (ctx.importsToAdd.isNotEmpty()) {
            val present = cu.imports.mapTo(HashSet()) { it.nameAsString }
            val presentSimples = cu.imports.filter { !it.isAsterisk && !it.isStatic }
                .mapTo(HashSet()) { it.nameAsString.substringAfterLast('.') }
            val topLevelSimples = cu.types.mapTo(HashSet()) { it.nameAsString }
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (fqn in ctx.importsToAdd.sorted()) {
                if (fqn in present) continue
                val impPkg = fqn.substringBeforeLast('.', "")
                if (impPkg == pkg) continue
                val simple = fqn.substringAfterLast('.')
                if (simple in presentSimples) continue
                if (simple in topLevelSimples) continue
                if (pkg.isNotEmpty() && "$pkg.$simple" in ctx.sourceClassFqns) continue
                cu.addImport(fqn)
                present += fqn
                presentSimples += simple
                ctx.modified = true
            }
        }
    }

    private fun simpleNameReferencedInCode(cu: CompilationUnit, simple: String): Boolean {
        if (cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }) return true
        if (cu.findAll(NameExpr::class.java).any { it.nameAsString == simple }) return true
        if (cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == simple }) return true
        if (cu.findAll(MethodReferenceExpr::class.java).any { it.scope.toString() == simple }) return true
        return false
    }
}
