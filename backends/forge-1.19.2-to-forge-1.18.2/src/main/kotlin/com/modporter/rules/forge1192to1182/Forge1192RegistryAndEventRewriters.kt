package com.modporter.rules.forge1192to1182

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_AMBIGUOUS_TARGET
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_MISSING_TARGET_SDK
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_NON_LOSSLESS_FEATURE
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_UNSUPPORTED_LOADER_API
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.isSubtypeOf
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.isTypeShadowed
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.isValueShadowed
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.lineOf
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.matchesTypeRef
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.refusal
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.resolveExprTypeFqn
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.targetTypeRef
import java.nio.file.Path

/**
 * SDK-verified Forge 1.19.2 -> Forge 1.18.2 registry and event rewriters:
 * - ForgeRegistries & ForgeRegistries.Keys field renames (+ explicit refusals for 1.19-only registries)
 * - Provable RegisterEvent -> RegistryEvent.Register<T> lowering (+ explicit refusal for non-lossless shapes)
 * - Provable MissingMappingsEvent -> RegistryEvent.MissingMappings<T> lowering
 * - RegisterColorHandlersEvent.{Block,Item}#register -> getBlockColors()/getItemColors().register
 * - RegisterParticleProvidersEvent#register -> Minecraft.getInstance().particleEngine.register
 * - Forge event accessor inverse renames (getEntity -> getPlayer/getEntityLiving, getLevel -> getWorld, etc.)
 */
internal object Forge1192RegistryAndEventRewriters {
    const val RULE_FORGE_REGISTRIES_FIELDS = "forge1192-1182.registries.forge-registries-fields"
    const val RULE_REGISTER_EVENT = "forge1192-1182.registries.register-event"
    const val RULE_MISSING_MAPPINGS = "forge1192-1182.registries.missing-mappings"
    const val RULE_COLOR_HANDLERS = "forge1192-1182.events.color-handlers"
    const val RULE_PARTICLE_PROVIDERS = "forge1192-1182.events.particle-providers"
    const val RULE_EVENT_ACCESSORS = "forge1192-1182.events.accessors"
    const val RULE_FORGE_CAPABILITIES = "forge1192-1182.capabilities.forge-capabilities"

    val ALL_RULE_IDS = setOf(
        RULE_FORGE_REGISTRIES_FIELDS,
        RULE_REGISTER_EVENT,
        RULE_MISSING_MAPPINGS,
        RULE_COLOR_HANDLERS,
        RULE_PARTICLE_PROVIDERS,
        RULE_EVENT_ACCESSORS,
        RULE_FORGE_CAPABILITIES,
    )

    private const val FORGE_CAPABILITIES_FQN = "net.minecraftforge.common.capabilities.ForgeCapabilities"
    private val FORGE_CAPABILITY_MAP = mapOf(
        "ITEM_HANDLER" to ("net.minecraftforge.items.CapabilityItemHandler" to "ITEM_HANDLER_CAPABILITY"),
        "FLUID_HANDLER" to ("net.minecraftforge.fluids.capability.CapabilityFluidHandler" to "FLUID_HANDLER_CAPABILITY"),
        "FLUID_HANDLER_ITEM" to ("net.minecraftforge.fluids.capability.CapabilityFluidHandler" to "FLUID_HANDLER_ITEM_CAPABILITY"),
        "ENERGY" to ("net.minecraftforge.energy.CapabilityEnergy" to "ENERGY"),
    )

    private const val FORGE_REGISTRIES_FQN = "net.minecraftforge.registries.ForgeRegistries"
    private const val REGISTER_EVENT_FQN = "net.minecraftforge.registries.RegisterEvent"
    private const val MISSING_MAPPINGS_FQN = "net.minecraftforge.registries.MissingMappingsEvent"
    private const val REGISTRY_EVENT_FQN = "net.minecraftforge.event.RegistryEvent"
    private const val MC_REGISTRY_FQN = "net.minecraft.core.Registry"
    private const val RESOURCE_LOCATION_FQN = "net.minecraft.resources.ResourceLocation"
    private const val MOD_LOADING_CONTEXT_FQN = "net.minecraftforge.fml.ModLoadingContext"

    private val MC_REGISTRY_KEY_ALIASES = mapOf(
        "BLOCK_REGISTRY" to "BLOCKS",
        "ITEM_REGISTRY" to "ITEMS",
        "FLUID_REGISTRY" to "FLUIDS",
        "MOB_EFFECT_REGISTRY" to "MOB_EFFECTS",
        "SOUND_EVENT_REGISTRY" to "SOUND_EVENTS",
        "POTION_REGISTRY" to "POTIONS",
        "ENCHANTMENT_REGISTRY" to "ENCHANTMENTS",
        "ENTITY_TYPE_REGISTRY" to "ENTITY_TYPES",
        "BLOCK_ENTITY_TYPE_REGISTRY" to "BLOCK_ENTITY_TYPES",
        "PARTICLE_TYPE_REGISTRY" to "PARTICLE_TYPES",
        "MENU_REGISTRY" to "MENU_TYPES",
        "RECIPE_SERIALIZER_REGISTRY" to "RECIPE_SERIALIZERS",
        "ATTRIBUTE_REGISTRY" to "ATTRIBUTES",
        "STAT_TYPE_REGISTRY" to "STAT_TYPES",
        "VILLAGER_PROFESSION_REGISTRY" to "VILLAGER_PROFESSIONS",
        "POINT_OF_INTEREST_TYPE_REGISTRY" to "POI_TYPES",
        "FEATURE_REGISTRY" to "FEATURES",
        "BIOME_REGISTRY" to "BIOMES",
    )

    private val FORGE_REGISTRIES_FIELD_RENAMES = mapOf(
        "ENTITY_TYPES" to "ENTITIES",
        "BLOCK_ENTITY_TYPES" to "BLOCK_ENTITIES",
        "MENU_TYPES" to "CONTAINERS",
        "VILLAGER_PROFESSIONS" to "PROFESSIONS",
    )

    private val FORGE_REGISTRIES_KEYS_RENAMES = mapOf(
        "MENU_TYPES" to "CONTAINER_TYPES",
    )

    private val UNSUPPORTED_FORGE_REGISTRIES_FIELDS = mapOf(
        "COMMAND_ARGUMENT_TYPES" to "ForgeRegistries.COMMAND_ARGUMENT_TYPES was added in Forge 1.19 (1.18.2 uses ArgumentTypes.register)",
        "FLUID_TYPES" to "ForgeRegistries.FLUID_TYPES (FluidType API) was added in Forge 1.19 and has no lossless 1.18.2 auto-lowering",
        "BIOME_MODIFIER_SERIALIZERS" to "Forge 1.19 BiomeModifier registries have no 1.18.2 equivalent",
        "STRUCTURE_MODIFIER_SERIALIZERS" to "Forge 1.19 StructureModifier registries have no 1.18.2 equivalent",
        "HOLDER_SET_TYPES" to "Forge 1.19 HolderSetType registry has no 1.18.2 equivalent",
        "BIOME_MODIFIERS_BUILTIN" to "Forge 1.19 BiomeModifier registries have no 1.18.2 equivalent",
        "STRUCTURE_MODIFIERS_BUILTIN" to "Forge 1.19 StructureModifier registries have no 1.18.2 equivalent",
        "BIOME_MODIFIERS" to "Forge 1.19 BiomeModifier registries have no 1.18.2 equivalent",
        "STRUCTURE_MODIFIERS" to "Forge 1.19 StructureModifier registries have no 1.18.2 equivalent",
        "GLOBAL_LOOT_MODIFIER_SERIALIZERS" to "Forge 1.19 Codec-based GLOBAL_LOOT_MODIFIER_SERIALIZERS has no lossless 1.18.2 auto-lowering",
        "ENTITY_DATA_SERIALIZERS" to "Forge 1.19 ENTITY_DATA_SERIALIZERS differs in entry wrapper type from 1.18.2 DATA_SERIALIZERS",
        "PAINTING_VARIANTS" to "Forge 1.19 PaintingVariant registry differs from 1.18.2 Motive",
    )

    private data class RegistryEntryTypeSpec(
        val typeText: String,
        val importFqn: String,
    )

    private val STANDARD_1182_REGISTRY_KEYS = mapOf(
        "BLOCKS" to RegistryEntryTypeSpec("Block", "net.minecraft.world.level.block.Block"),
        "ITEMS" to RegistryEntryTypeSpec("Item", "net.minecraft.world.item.Item"),
        "FLUIDS" to RegistryEntryTypeSpec("Fluid", "net.minecraft.world.level.material.Fluid"),
        "MOB_EFFECTS" to RegistryEntryTypeSpec("MobEffect", "net.minecraft.world.effect.MobEffect"),
        "SOUND_EVENTS" to RegistryEntryTypeSpec("SoundEvent", "net.minecraft.sounds.SoundEvent"),
        "POTIONS" to RegistryEntryTypeSpec("Potion", "net.minecraft.world.item.alchemy.Potion"),
        "ENCHANTMENTS" to RegistryEntryTypeSpec("Enchantment", "net.minecraft.world.item.enchantment.Enchantment"),
        "ENTITY_TYPES" to RegistryEntryTypeSpec("EntityType<?>", "net.minecraft.world.entity.EntityType"),
        "BLOCK_ENTITY_TYPES" to RegistryEntryTypeSpec("BlockEntityType<?>", "net.minecraft.world.level.block.entity.BlockEntityType"),
        "PARTICLE_TYPES" to RegistryEntryTypeSpec("ParticleType<?>", "net.minecraft.core.particles.ParticleType"),
        "MENU_TYPES" to RegistryEntryTypeSpec("MenuType<?>", "net.minecraft.world.inventory.MenuType"),
        "CONTAINER_TYPES" to RegistryEntryTypeSpec("MenuType<?>", "net.minecraft.world.inventory.MenuType"),
        "RECIPE_SERIALIZERS" to RegistryEntryTypeSpec("RecipeSerializer<?>", "net.minecraft.world.item.crafting.RecipeSerializer"),
        "ATTRIBUTES" to RegistryEntryTypeSpec("Attribute", "net.minecraft.world.entity.ai.attributes.Attribute"),
        "STAT_TYPES" to RegistryEntryTypeSpec("StatType<?>", "net.minecraft.stats.StatType"),
        "VILLAGER_PROFESSIONS" to RegistryEntryTypeSpec("VillagerProfession", "net.minecraft.world.entity.npc.VillagerProfession"),
        "POI_TYPES" to RegistryEntryTypeSpec("PoiType", "net.minecraft.world.entity.ai.village.poi.PoiType"),
        "FEATURES" to RegistryEntryTypeSpec("Feature<?>", "net.minecraft.world.level.levelgen.feature.Feature"),
        "BIOMES" to RegistryEntryTypeSpec("Biome", "net.minecraft.world.level.biome.Biome"),
    )

    private val LEVEL_EVENT_FQNS = setOf(
        "net.minecraftforge.event.level.LevelEvent",
        "net.minecraftforge.event.level.BlockEvent",
        "net.minecraftforge.event.level.ChunkEvent",
        "net.minecraftforge.event.level.ChunkDataEvent",
        "net.minecraftforge.event.level.ChunkWatchEvent",
        "net.minecraftforge.event.level.ExplosionEvent",
        "net.minecraftforge.event.level.NoteBlockEvent",
        "net.minecraftforge.event.level.PistonEvent",
        "net.minecraftforge.event.level.SaplingGrowTreeEvent",
        "net.minecraftforge.event.level.SleepFinishedTimeEvent",
        "net.minecraftforge.event.entity.EntityJoinLevelEvent",
        "net.minecraftforge.event.entity.EntityLeaveLevelEvent",
        "net.minecraftforge.event.world.WorldEvent",
        "net.minecraftforge.event.world.BlockEvent",
        "net.minecraftforge.event.world.ChunkEvent",
        "net.minecraftforge.event.world.ChunkDataEvent",
        "net.minecraftforge.event.world.ChunkWatchEvent",
        "net.minecraftforge.event.world.ExplosionEvent",
        "net.minecraftforge.event.world.NoteBlockEvent",
        "net.minecraftforge.event.world.PistonEvent",
        "net.minecraftforge.event.world.SaplingGrowTreeEvent",
        "net.minecraftforge.event.world.SleepFinishedTimeEvent",
        "net.minecraftforge.event.entity.EntityJoinWorldEvent",
        "net.minecraftforge.event.entity.EntityLeaveWorldEvent",
        "net.minecraftforge.event.village.VillageSiegeEvent",
        "net.minecraftforge.event.entity.living.LivingSpawnEvent",
        "net.minecraftforge.event.entity.living.LivingSpawnEvent.CheckSpawn",
        "net.minecraftforge.event.entity.living.LivingSpawnEvent.SpecialSpawn",
        "net.minecraftforge.event.entity.living.LivingSpawnEvent.AllowDespawn",
        "net.minecraftforge.event.PlayLevelSoundEvent",
        "net.minecraftforge.event.PlayLevelSoundEvent.AtEntity",
        "net.minecraftforge.event.PlayLevelSoundEvent.AtPosition",
    )

    private const val VANILLA_GUI_OVERLAY_FQN = "net.minecraftforge.client.gui.overlay.VanillaGuiOverlay"
    private const val FORGE_INGAME_GUI_FQN = "net.minecraftforge.client.gui.ForgeIngameGui"

    // 100% SDK-verified 1:1 mapping: Forge 1.19.2 VanillaGuiOverlay.<X>.type()/id() -> Forge 1.18.2 ForgeIngameGui.<Y>
    internal val OVERLAY_TO_INGAME_ELEMENT = mapOf(
        "VIGNETTE" to "VIGNETTE_ELEMENT",
        "SPYGLASS" to "SPYGLASS_ELEMENT",
        "HELMET" to "HELMET_ELEMENT",
        "FROSTBITE" to "FROSTBITE_ELEMENT",
        "PORTAL" to "PORTAL_ELEMENT",
        "HOTBAR" to "HOTBAR_ELEMENT",
        "CROSSHAIR" to "CROSSHAIR_ELEMENT",
        "BOSS_EVENT_PROGRESS" to "BOSS_HEALTH_ELEMENT",
        "PLAYER_HEALTH" to "PLAYER_HEALTH_ELEMENT",
        "ARMOR_LEVEL" to "ARMOR_LEVEL_ELEMENT",
        "FOOD_LEVEL" to "FOOD_LEVEL_ELEMENT",
        "MOUNT_HEALTH" to "MOUNT_HEALTH_ELEMENT",
        "AIR_LEVEL" to "AIR_LEVEL_ELEMENT",
        "JUMP_BAR" to "JUMP_BAR_ELEMENT",
        "EXPERIENCE_BAR" to "EXPERIENCE_BAR_ELEMENT",
        "ITEM_NAME" to "ITEM_NAME_ELEMENT",
        "SLEEP_FADE" to "SLEEP_FADE_ELEMENT",
        "DEBUG_TEXT" to "HUD_TEXT_ELEMENT",
        "FPS_GRAPH" to "FPS_GRAPH_ELEMENT",
        "POTION_ICONS" to "POTION_ICONS_ELEMENT",
        "RECORD_OVERLAY" to "RECORD_OVERLAY_ELEMENT",
        "SUBTITLES" to "SUBTITLES_ELEMENT",
        "TITLE_TEXT" to "TITLE_TEXT_ELEMENT",
        "SCOREBOARD" to "SCOREBOARD_ELEMENT",
        "CHAT_PANEL" to "CHAT_PANEL_ELEMENT",
        "PLAYER_LIST" to "PLAYER_LIST_ELEMENT",
    )

    fun rewrite(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        rewriteRegisterEvents(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals)
        rewriteRecipeSerializerRegistryEntry(file, cu, explicitImports, wildcardPackages, neededImports, changes, refusals)
        rewriteMissingMappingsEvents(file, cu, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals)
        rewriteForgeRegistriesFields(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, changes, refusals)
        rewriteForgeCapabilities(file, cu, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals)
        rewriteColorAndParticleEvents(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, changes)
        rewriteEventAccessors(file, cu, sdkContext, explicitImports, wildcardPackages, neededImports, removableImports, changes, refusals)
    }

    private fun rewriteForgeRegistriesFields(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val hasForgeRegistriesImport = explicitImports["ForgeRegistries"] == FORGE_REGISTRIES_FQN ||
            "net.minecraftforge.registries" in wildcardPackages
        val targetIndex = sdkContext.targetIndex

        // 1. Static imports of ForgeRegistries.<FIELD> or ForgeRegistries.Keys.<FIELD>
        val renamedStaticFields = linkedMapOf<String, String>()
        for (imp in cu.imports.toList()) {
            if (!imp.isStatic || imp.isAsterisk) continue
            val impName = imp.nameAsString
            when {
                impName.startsWith("$FORGE_REGISTRIES_FQN.Keys.") -> {
                    val field = impName.substringAfterLast('.')
                    val mapped = FORGE_REGISTRIES_KEYS_RENAMES[field]
                    val unsupported = UNSUPPORTED_FORGE_REGISTRIES_FIELDS[field]
                    when {
                        mapped != null -> {
                            val before = imp.toString().trim()
                            imp.setName("$FORGE_REGISTRIES_FQN.Keys.$mapped")
                            renamedStaticFields[field] = mapped
                            changes += Change(file, lineOf(imp), "Update static import ForgeRegistries.Keys.$field -> $mapped", before, imp.toString().trim(), Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
                        }
                        field == "RECIPE_TYPES" -> {
                            val before = imp.toString().trim()
                            imp.setName("$MC_REGISTRY_FQN.RECIPE_TYPE_REGISTRY")
                            renamedStaticFields[field] = "RECIPE_TYPE_REGISTRY"
                            changes += Change(file, lineOf(imp), "Update static import ForgeRegistries.Keys.RECIPE_TYPES -> Registry.RECIPE_TYPE_REGISTRY", before, imp.toString().trim(), Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
                        }
                        unsupported != null -> {
                            refusals += refusal(RULE_FORGE_REGISTRIES_FIELDS, file, imp, CAT_MISSING_TARGET_SDK, unsupported)
                        }
                    }
                }
                impName.startsWith("$FORGE_REGISTRIES_FQN.") -> {
                    val field = impName.substringAfterLast('.')
                    val mapped = FORGE_REGISTRIES_FIELD_RENAMES[field]
                    val unsupported = UNSUPPORTED_FORGE_REGISTRIES_FIELDS[field]
                    when {
                        mapped != null -> {
                            val before = imp.toString().trim()
                            imp.setName("$FORGE_REGISTRIES_FQN.$mapped")
                            renamedStaticFields[field] = mapped
                            changes += Change(file, lineOf(imp), "Update static import ForgeRegistries.$field -> $mapped", before, imp.toString().trim(), Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
                        }
                        unsupported != null -> {
                            refusals += refusal(RULE_FORGE_REGISTRIES_FIELDS, file, imp, CAT_MISSING_TARGET_SDK, unsupported)
                        }
                    }
                }
            }
        }
        if (renamedStaticFields.isNotEmpty()) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                val mapped = renamedStaticFields[ne.nameAsString] ?: continue
                if (isValueShadowed(ne, ne.nameAsString)) continue
                val before = ne.nameAsString
                ne.setName(mapped)
                changes += Change(file, lineOf(ne), "Update statically imported ForgeRegistries.$before -> $mapped", before, mapped, Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
            }
        }

        // 2. Qualified ForgeRegistries.<FIELD> and ForgeRegistries.Keys.<FIELD> field accesses
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scStr = fa.scope.toString()
            val isDirectFr = scStr == FORGE_REGISTRIES_FQN ||
                (scStr == "ForgeRegistries" && hasForgeRegistriesImport && !isTypeShadowed(fa, "ForgeRegistries"))
            val isKeysFr = scStr == "$FORGE_REGISTRIES_FQN.Keys" ||
                (scStr == "ForgeRegistries.Keys" && hasForgeRegistriesImport && !isTypeShadowed(fa, "ForgeRegistries"))
            if (!isDirectFr && !isKeysFr) continue

            val fieldName = fa.nameAsString
            if (isKeysFr) {
                val mapped = FORGE_REGISTRIES_KEYS_RENAMES[fieldName]
                if (mapped != null) {
                    if (targetIndex != null && targetIndex.findField("$FORGE_REGISTRIES_FQN\$Keys", mapped) == null) continue
                    val before = fa.toString()
                    fa.setName(mapped)
                    changes += Change(file, lineOf(fa), "Rename ForgeRegistries.Keys.$fieldName -> $mapped", before, fa.toString(), Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
                    continue
                }
                if (fieldName == "RECIPE_TYPES") {
                    val before = fa.toString()
                    val regRef = targetTypeRef(cu, MC_REGISTRY_FQN, neededImports)
                    val rep = StaticJavaParser.parseExpression<Expression>("$regRef.RECIPE_TYPE_REGISTRY")
                    fa.replace(rep)
                    changes += Change(file, lineOf(rep), "Rewrite ForgeRegistries.Keys.RECIPE_TYPES to $regRef.RECIPE_TYPE_REGISTRY", before, rep.toString(), Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
                    continue
                }
                val unsupported = UNSUPPORTED_FORGE_REGISTRIES_FIELDS[fieldName]
                if (unsupported != null) {
                    refusals += refusal(RULE_FORGE_REGISTRIES_FIELDS, file, fa, CAT_MISSING_TARGET_SDK, unsupported)
                }
            } else {
                val mapped = FORGE_REGISTRIES_FIELD_RENAMES[fieldName]
                if (mapped != null) {
                    if (targetIndex != null && targetIndex.findField(FORGE_REGISTRIES_FQN, mapped) == null) continue
                    val before = fa.toString()
                    fa.setName(mapped)
                    changes += Change(file, lineOf(fa), "Rename ForgeRegistries.$fieldName -> $mapped", before, fa.toString(), Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
                    continue
                }
                if (fieldName == "RECIPE_TYPES") {
                    val parentCall = fa.parentNode.orElse(null) as? MethodCallExpr
                    val isDeferredCreate = parentCall != null && parentCall.nameAsString == "create" &&
                        parentCall.arguments.size == 2 && parentCall.arguments[0] === fa &&
                        parentCall.scope.map { it.toString().substringAfterLast('.') == "DeferredRegister" }.orElse(false)
                    if (isDeferredCreate) {
                        val before = fa.toString()
                        val regRef = targetTypeRef(cu, MC_REGISTRY_FQN, neededImports)
                        val rep = StaticJavaParser.parseExpression<Expression>("$regRef.RECIPE_TYPE_REGISTRY")
                        fa.replace(rep)
                        changes += Change(file, lineOf(rep), "Rewrite DeferredRegister.create(ForgeRegistries.RECIPE_TYPES, ...) to $regRef.RECIPE_TYPE_REGISTRY", before, rep.toString(), Confidence.HIGH, RULE_FORGE_REGISTRIES_FIELDS)
                    } else {
                        refusals += refusal(RULE_FORGE_REGISTRIES_FIELDS, file, fa, CAT_MISSING_TARGET_SDK, "ForgeRegistries.RECIPE_TYPES does not exist in Forge 1.18.2 (use Registry.RECIPE_TYPE)")
                    }
                    continue
                }
                val unsupported = UNSUPPORTED_FORGE_REGISTRIES_FIELDS[fieldName]
                if (unsupported != null) {
                    refusals += refusal(RULE_FORGE_REGISTRIES_FIELDS, file, fa, CAT_MISSING_TARGET_SDK, unsupported)
                }
            }
        }
    }

    private fun rewriteRegisterEvents(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val hasRegisterEventImport = explicitImports["RegisterEvent"] == REGISTER_EVENT_FQN ||
            "net.minecraftforge.registries" in wildcardPackages
        val hasRegisterEventFqn = cu.findAll(ClassOrInterfaceType::class.java)
            .any { it.nameWithScope.substringBefore('<') == REGISTER_EVENT_FQN }
        if (!hasRegisterEventImport && !hasRegisterEventFqn) return

        val methodsUsingRegisterEvent = cu.findAll(MethodDeclaration::class.java).filter { md ->
            md.parameters.any { p ->
                matchesTypeRef(p.typeAsString, REGISTER_EVENT_FQN, explicitImports, wildcardPackages)
            }
        }
        val helperMethodSpecs = linkedMapOf<String, Pair<MethodDeclaration, Int>>()
        val helperTypeNodes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
        for (md in cu.findAll(MethodDeclaration::class.java)) {
            if (md in methodsUsingRegisterEvent) continue
            val helperIdx = md.parameters.indexOfFirst { p ->
                matchesTypeRef(p.typeAsString.substringBefore('<'), "$REGISTER_EVENT_FQN\$RegisterHelper", explicitImports, wildcardPackages)
            }
            if (helperIdx >= 0) {
                val p = md.parameters[helperIdx]
                val pName = p.nameAsString
                val body = md.body.orElse(null)
                val refs = body?.findAll(NameExpr::class.java)?.filter { it.nameAsString == pName }.orEmpty()
                val allDirectRegister = body != null && refs.isNotEmpty() && refs.all { ne ->
                    val parentCall = ne.parentNode.orElse(null) as? MethodCallExpr
                    parentCall != null && parentCall.scope.orElse(null) === ne &&
                        parentCall.nameAsString == "register" && parentCall.arguments.size == 2
                }
                if (allDirectRegister) {
                    helperMethodSpecs[md.nameAsString] = md to helperIdx
                    for (t in p.findAll(ClassOrInterfaceType::class.java)) {
                        helperTypeNodes += t
                    }
                }
            }
        }
        val otherRefs = cu.findAll(ClassOrInterfaceType::class.java).filter { cit ->
            cit !in helperTypeNodes &&
                matchesTypeRef(cit.nameWithScope, REGISTER_EVENT_FQN, explicitImports, wildcardPackages) &&
                cit.findAncestor(MethodDeclaration::class.java).orElse(null) !in methodsUsingRegisterEvent
        }
        if (methodsUsingRegisterEvent.isEmpty() || otherRefs.isNotEmpty()) {
            val anchor = otherRefs.firstOrNull() ?: cu.imports.firstOrNull { it.nameAsString == REGISTER_EVENT_FQN }
            refusals += refusal(
                RULE_REGISTER_EVENT, file, anchor, CAT_UNSUPPORTED_LOADER_API,
                "net.minecraftforge.registries.RegisterEvent: RegisterEvent without a provable @SubscribeEvent handler has no lossless 1.18.2 auto-lowering",
            )
            return
        }

        // Pre-verify helper methods that accept RegisterEvent.RegisterHelper<T>
        val verifiedHelpers = linkedMapOf<String, Pair<MethodDeclaration, Int>>()
        val loweredHelperReplacements = mutableListOf<() -> Unit>()
        for ((hName, pair) in helperMethodSpecs) {
            val (hMd, hIdx) = pair
            val hParam = hMd.parameters[hIdx]
            val hParamName = hParam.nameAsString
            val hOwnerCls = hMd.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val hModIdExpr = hOwnerCls?.let { extractSubscriberModIdExpr(it) }
            val hBody = hMd.body.orElse(null) ?: continue
            val callsToRewrite = mutableListOf<Triple<MethodCallExpr, String, String>>()
            var helperOk = true
            for (ne in hBody.findAll(NameExpr::class.java).filter { it.nameAsString == hParamName }) {
                val call = ne.parentNode.orElse(null) as? MethodCallExpr
                if (call == null || call.scope.orElse(null) !== ne || call.nameAsString != "register" || call.arguments.size != 2) {
                    helperOk = false
                    break
                }
                val rlExpr = buildResourceLocationExpr(
                    call.arguments[0], hModIdExpr, cu, explicitImports, wildcardPackages, sdkContext, neededImports,
                )
                if (rlExpr == null) {
                    refusals += refusal(
                        RULE_REGISTER_EVENT, file, call.arguments[0], CAT_AMBIGUOUS_TARGET,
                        "Cannot prove ResourceLocation namespace for RegisterHelper key '${call.arguments[0]}'",
                    )
                    helperOk = false
                    break
                }
                val valText = wrapForMemberCall(call.arguments[1])
                callsToRewrite += Triple(call, rlExpr, valText)
            }
            if (!helperOk) continue
            verifiedHelpers[hName] = pair
            loweredHelperReplacements += {
                val iForgeRegRef = targetTypeRef(cu, "net.minecraftforge.registries.IForgeRegistry", neededImports)
                val oldType = hParam.type
                val typeArgs = (oldType as? ClassOrInterfaceType)?.typeArguments?.orElse(null)
                val newType = StaticJavaParser.parseClassOrInterfaceType(iForgeRegRef)
                if (typeArgs != null) {
                    newType.setTypeArguments(NodeList(typeArgs.map { it.clone() }))
                }
                val beforeDecl = hMd.declarationAsString
                hParam.setType(newType)
                for ((call, rlExpr, valText) in callsToRewrite) {
                    call.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>("$valText.setRegistryName($rlExpr)")))
                }
                changes += Change(
                    file, lineOf(hMd),
                    "Lower RegisterEvent.RegisterHelper parameter in helper '${hMd.nameAsString}' to $iForgeRegRef",
                    beforeDecl, hMd.declarationAsString, Confidence.HIGH, RULE_REGISTER_EVENT,
                )
            }
        }

        var allLowered = true
        for (md in methodsUsingRegisterEvent.toList()) {
            val hasSubscribe = md.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }
            val addListenerCalls = if (!hasSubscribe) findAddListenerCallsForMethod(cu, md) else emptyList()
            if ((!hasSubscribe && addListenerCalls.isEmpty()) || md.parameters.size != 1) {
                refusals += refusal(
                    RULE_REGISTER_EVENT, file, md, CAT_NON_LOSSLESS_FEATURE,
                    "RegisterEvent method '${md.nameAsString}' is not a single-parameter @SubscribeEvent or addListener handler",
                )
                allLowered = false
                continue
            }
            val body = md.body.orElse(null)
            val ownerCls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (body == null || ownerCls == null || body.statements.isEmpty()) {
                refusals += refusal(
                    RULE_REGISTER_EVENT, file, md, CAT_NON_LOSSLESS_FEATURE,
                    "RegisterEvent method '${md.nameAsString}' has no lowerable registration statements",
                )
                allLowered = false
                continue
            }

            val evParam = md.parameters[0]
            val evName = evParam.nameAsString
            val modIdExpr = extractSubscriberModIdExpr(ownerCls)

            data class LoweredBlock(val keyName: String, val spec: RegistryEntryTypeSpec, val stmts: NodeList<Statement>)
            val loweredBlocks = mutableListOf<LoweredBlock>()
            var guardedKeyName: String? = null
            val pendingSetupStmts = mutableListOf<Statement>()
            var methodOk = true

            fun lowerRegisterCall(call: MethodCallExpr): Pair<Pair<String, RegistryEntryTypeSpec>, NodeList<Statement>>? {
                val keyName = extractForgeRegistryKeyName(call.arguments[0], explicitImports, wildcardPackages)
                val spec = keyName?.let { STANDARD_1182_REGISTRY_KEYS[it] }
                if (keyName == null || spec == null) {
                    refusals += refusal(
                        RULE_REGISTER_EVENT, file, call.arguments[0], CAT_MISSING_TARGET_SDK,
                        "RegisterEvent registry key '${call.arguments[0]}' has no lossless 1.18.2 RegistryEvent.Register<T> target",
                    )
                    return null
                }
                val outStmts = NodeList<Statement>()
                if (call.arguments.size == 2) {
                    val lambda = call.arguments[1] as? LambdaExpr
                    if (lambda == null || lambda.parameters.size != 1) {
                        refusals += refusal(
                            RULE_REGISTER_EVENT, file, call.arguments[1], CAT_NON_LOSSLESS_FEATURE,
                            "RegisterEvent registration helper '${call.arguments[1]}' must be a single-parameter lambda",
                        )
                        return null
                    }
                    val helperParam = lambda.parameters[0].nameAsString
                    val lambdaStmts = when (val lb = lambda.body) {
                        is BlockStmt -> lb.statements.toList()
                        else -> listOf(lb)
                    }
                    if (lambdaStmts.isEmpty()) {
                        refusals += refusal(RULE_REGISTER_EVENT, file, lambda, CAT_NON_LOSSLESS_FEATURE, "Empty RegisterEvent helper lambda")
                        return null
                    }
                    for (ls in lambdaStmts) {
                        val clonedStmt = ls.clone()
                        var stmtFailed = false
                        for (innerCall in clonedStmt.findAll(MethodCallExpr::class.java).toList()) {
                            if (innerCall.nameAsString == "register" &&
                                innerCall.scope.map { it.toString() }.orElse("") == helperParam &&
                                innerCall.arguments.size == 2
                            ) {
                                val rlExpr = buildResourceLocationExpr(
                                    innerCall.arguments[0], modIdExpr, cu, explicitImports, wildcardPackages, sdkContext, neededImports,
                                )
                                if (rlExpr == null) {
                                    refusals += refusal(
                                        RULE_REGISTER_EVENT, file, innerCall.arguments[0], CAT_AMBIGUOUS_TARGET,
                                        "Cannot prove ResourceLocation namespace for RegisterEvent key '${innerCall.arguments[0]}'",
                                    )
                                    stmtFailed = true
                                    break
                                }
                                val valText = wrapForMemberCall(innerCall.arguments[1])
                                innerCall.replace(StaticJavaParser.parseExpression<Expression>("$evName.getRegistry().register($valText.setRegistryName($rlExpr))"))
                            }
                        }
                        if (stmtFailed) return null

                        for (ne in clonedStmt.findAll(NameExpr::class.java).toList()) {
                            if (ne.nameAsString != helperParam) continue
                            val parentCall = ne.parentNode.orElse(null) as? MethodCallExpr
                            val helperSpec = parentCall?.let { verifiedHelpers[it.nameAsString] }
                            if (parentCall != null && helperSpec != null) {
                                val argIdx = parentCall.arguments.indexOfFirst { it === ne }
                                if (argIdx == helperSpec.second) {
                                    ne.replace(StaticJavaParser.parseExpression<Expression>("$evName.getRegistry()"))
                                }
                            }
                        }

                        val remainingRefs = clonedStmt.findAll(NameExpr::class.java).any { it.nameAsString == helperParam }
                        if (!remainingRefs) {
                            outStmts += clonedStmt
                            continue
                        }
                        refusals += refusal(
                            RULE_REGISTER_EVENT, file, ls, CAT_NON_LOSSLESS_FEATURE,
                            "Unsupported statement inside RegisterEvent helper lambda: ${ls.toString().trim()}",
                        )
                        return null
                    }
                } else {
                    val rlExpr = buildResourceLocationExpr(
                        call.arguments[1], modIdExpr, cu, explicitImports, wildcardPackages, sdkContext, neededImports,
                    )
                    val sup = call.arguments[2] as? LambdaExpr
                    val supExpr = if (sup != null && sup.parameters.isEmpty()) {
                        (sup.body as? ExpressionStmt)?.expression
                    } else null
                    if (rlExpr == null || supExpr == null) {
                        refusals += refusal(
                            RULE_REGISTER_EVENT, file, call, CAT_NON_LOSSLESS_FEATURE,
                            "3-arg RegisterEvent.register(...) requires a provable key and pure supplier expression",
                        )
                        return null
                    }
                    val valText = wrapForMemberCall(supExpr)
                    outStmts += StaticJavaParser.parseStatement("$evName.getRegistry().register($valText.setRegistryName($rlExpr));")
                }
                return (keyName to spec) to outStmts
            }

            for (stmt in body.statements) {
                // Support leading guard emitted by forward route: if (!ev.getRegistryKey().equals(KEY)) return;
                val guardKey = extractNegatedRegistryKeyReturnGuard(stmt, evName, explicitImports, wildcardPackages)
                if (guardKey != null && loweredBlocks.isEmpty() && pendingSetupStmts.isEmpty() && guardedKeyName == null) {
                    if (STANDARD_1182_REGISTRY_KEYS[guardKey] == null) {
                        refusals += refusal(
                            RULE_REGISTER_EVENT, file, stmt, CAT_MISSING_TARGET_SDK,
                            "RegisterEvent registry key guard '$guardKey' has no lossless 1.18.2 RegistryEvent.Register<T> target",
                        )
                        methodOk = false
                        break
                    }
                    guardedKeyName = guardKey
                    continue
                }

                val exprStmt = stmt as? ExpressionStmt
                val call = exprStmt?.expression as? MethodCallExpr
                val isDirectRegCall = call != null && call.nameAsString == "register" &&
                    call.scope.map { it.toString() }.orElse("") == evName &&
                    call.arguments.size in 2..3
                if (isDirectRegCall) {
                    val lowered = lowerRegisterCall(call!!)
                    if (lowered == null) {
                        methodOk = false
                        break
                    }
                    val (keySpec, outStmts) = lowered
                    val (keyName, spec) = keySpec
                    if (guardedKeyName != null && keyName != guardedKeyName) {
                        refusals += refusal(
                            RULE_REGISTER_EVENT, file, call, CAT_NON_LOSSLESS_FEATURE,
                            "RegisterEvent key '$keyName' conflicts with leading registry guard '$guardedKeyName'",
                        )
                        methodOk = false
                        break
                    }
                    val existing = loweredBlocks.firstOrNull { it.keyName == keyName }
                    if (existing != null) {
                        for (s in pendingSetupStmts) existing.stmts += s.clone()
                        pendingSetupStmts.clear()
                        existing.stmts.addAll(outStmts)
                    } else {
                        val combined = NodeList<Statement>()
                        for (s in pendingSetupStmts) combined += s.clone()
                        pendingSetupStmts.clear()
                        combined.addAll(outStmts)
                        loweredBlocks += LoweredBlock(keyName, spec, combined)
                    }
                    continue
                }

                // Allow non-event setup statements (e.g. itemX = new MyItem(...);) when scoped to a single registry handler
                val referencesEvent = stmt.findAll(NameExpr::class.java).any { it.nameAsString == evName }
                if (!referencesEvent) {
                    pendingSetupStmts += stmt
                    continue
                }

                refusals += refusal(
                    RULE_REGISTER_EVENT, file, stmt, CAT_NON_LOSSLESS_FEATURE,
                    "RegisterEvent body statement '${stmt.toString().trim()}' is not a direct $evName.register(ForgeRegistries.Keys.<KEY>, ...) call",
                )
                methodOk = false
                break
            }

            if (methodOk && pendingSetupStmts.isNotEmpty()) {
                if (loweredBlocks.size == 1) {
                    for (s in pendingSetupStmts) loweredBlocks[0].stmts += s.clone()
                    pendingSetupStmts.clear()
                } else if (loweredBlocks.isEmpty() && guardedKeyName != null) {
                    val spec = STANDARD_1182_REGISTRY_KEYS[guardedKeyName]
                    if (spec != null) {
                        val combined = NodeList<Statement>()
                        for (s in pendingSetupStmts) combined += s.clone()
                        pendingSetupStmts.clear()
                        loweredBlocks += LoweredBlock(guardedKeyName, spec, combined)
                    } else {
                        methodOk = false
                    }
                } else {
                    refusals += refusal(
                        RULE_REGISTER_EVENT, file, pendingSetupStmts.first(), CAT_NON_LOSSLESS_FEATURE,
                        "RegisterEvent setup statement cannot be unambiguously assigned across ${loweredBlocks.size} registries",
                    )
                    methodOk = false
                }
            }

            if (methodOk && !hasSubscribe && loweredBlocks.size > 1) {
                refusals += refusal(
                    RULE_REGISTER_EVENT, file, md, CAT_NON_LOSSLESS_FEATURE,
                    "Multi-registry RegisterEvent handler '${md.nameAsString}' registered via addListener cannot be split automatically",
                )
                methodOk = false
            }

            if (!methodOk || loweredBlocks.isEmpty()) {
                allLowered = false
                continue
            }

            val regEventRef = targetTypeRef(cu, REGISTRY_EVENT_FQN, neededImports)
            val first = loweredBlocks.first()
            val firstTypeRef = renderRegistryTypeArg(cu, first.spec, neededImports)
            val beforeDecl = md.declarationAsString
            evParam.setType(StaticJavaParser.parseType("$regEventRef.Register<$firstTypeRef>"))
            md.setBody(BlockStmt(first.stmts))
            changes += Change(
                file, lineOf(md),
                "Lower RegisterEvent(${first.keyName}) handler to $regEventRef.Register<$firstTypeRef>",
                beforeDecl, md.declarationAsString, Confidence.HIGH, RULE_REGISTER_EVENT,
            )

            if (!hasSubscribe) {
                val rawClassRef = targetTypeRef(cu, first.spec.importFqn, neededImports)
                for (addCall in addListenerCalls) {
                    val beforeAdd = addCall.toString()
                    addCall.setName("addGenericListener")
                    addCall.arguments.add(0, StaticJavaParser.parseExpression("$rawClassRef.class"))
                    changes += Change(
                        file, lineOf(addCall),
                        "Rewrite addListener to addGenericListener($rawClassRef.class, ...) for RegistryEvent.Register",
                        beforeAdd, addCall.toString(), Confidence.HIGH, RULE_REGISTER_EVENT,
                    )
                }
            }

            for ((idx, extra) in loweredBlocks.drop(1).withIndex()) {
                val extraTypeRef = renderRegistryTypeArg(cu, extra.spec, neededImports)
                val sibling = MethodDeclaration(
                    NodeList(md.modifiers.map { it.clone() }),
                    md.type.clone(),
                    "${md.nameAsString}_${extra.keyName.lowercase()}_${idx + 1}",
                )
                for (ann in md.annotations) sibling.addAnnotation(ann.clone())
                sibling.addParameter(StaticJavaParser.parseType("$regEventRef.Register<$extraTypeRef>"), evName)
                sibling.setBody(BlockStmt(extra.stmts))
                ownerCls.addMember(sibling)
                changes += Change(
                    file, lineOf(md),
                    "Split multi-registry RegisterEvent(${extra.keyName}) into sibling $regEventRef.Register<$extraTypeRef> handler",
                    "RegisterEvent(${extra.keyName})", sibling.declarationAsString, Confidence.HIGH, RULE_REGISTER_EVENT,
                )
            }
        }

        if (allLowered) {
            for (applyHelper in loweredHelperReplacements) applyHelper()
            removableImports += REGISTER_EVENT_FQN
        }
    }

    private fun rewriteRecipeSerializerRegistryEntry(
        file: Path,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val recipeSerFqn = "net.minecraft.world.item.crafting.RecipeSerializer"
        val forgeEntryFqn = "net.minecraftforge.registries.ForgeRegistryEntry"
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val implsRecipeSer = cls.implementedTypes.any {
                matchesTypeRef(it.nameWithScope.substringBefore('<'), recipeSerFqn, explicitImports, wildcardPackages)
            }
            if (!implsRecipeSer) continue
            val alreadyImplementsEntry = cls.methods.any { it.nameAsString == "getRegistryType" && it.parameters.isEmpty() }
            if (alreadyImplementsEntry) continue
            val alreadyExtendsEntry = cls.extendedTypes.any {
                it.nameWithScope.substringBefore('<').substringAfterLast('.') == "ForgeRegistryEntry"
            }
            if (alreadyExtendsEntry) continue
            if (cls.extendedTypes.isNotEmpty()) {
                refusals += refusal(
                    RULE_REGISTER_EVENT, file, cls, CAT_NON_LOSSLESS_FEATURE,
                    "Class '${cls.nameAsString}' implements RecipeSerializer while already extending '${cls.extendedTypes[0]}'; Forge 1.18.2 RecipeSerializer requires IForgeRegistryEntry",
                )
                continue
            }
            val before = cls.nameAsString
            val entryRef = targetTypeRef(cu, forgeEntryFqn, neededImports)
            val serRef = targetTypeRef(cu, recipeSerFqn, neededImports)
            cls.addExtendedType(StaticJavaParser.parseClassOrInterfaceType("$entryRef<$serRef<?>>"))
            changes += Change(
                file, lineOf(cls),
                "Extend $entryRef<$serRef<?>> on RecipeSerializer implementation for Forge 1.18.2 IForgeRegistryEntry",
                "class $before implements RecipeSerializer", "class $before extends $entryRef<$serRef<?>> implements RecipeSerializer",
                Confidence.HIGH, RULE_REGISTER_EVENT,
            )
        }
    }

    private fun rewriteMissingMappingsEvents(
        file: Path,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val hasImport = explicitImports["MissingMappingsEvent"] == MISSING_MAPPINGS_FQN ||
            "net.minecraftforge.registries" in wildcardPackages
        val hasFqn = cu.findAll(ClassOrInterfaceType::class.java)
            .any { it.nameWithScope.substringBefore('<').startsWith(MISSING_MAPPINGS_FQN) }
        if (!hasImport && !hasFqn) return

        val handlerMethods = cu.findAll(MethodDeclaration::class.java).filter { md ->
            md.parameters.any { p ->
                matchesTypeRef(p.typeAsString, MISSING_MAPPINGS_FQN, explicitImports, wildcardPackages)
            }
        }
        if (handlerMethods.isEmpty()) {
            val anchor = cu.imports.firstOrNull { it.nameAsString == MISSING_MAPPINGS_FQN }
            refusals += refusal(
                RULE_MISSING_MAPPINGS, file, anchor, CAT_NON_LOSSLESS_FEATURE,
                "MissingMappingsEvent usage outside a @SubscribeEvent handler cannot be lowered losslessly to RegistryEvent.MissingMappings<T>",
            )
            return
        }

        var allLowered = true
        for (md in handlerMethods.toList()) {
            val hasSubscribe = md.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }
            val body = md.body.orElse(null)
            val ownerCls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (!hasSubscribe || md.parameters.size != 1 || body == null || ownerCls == null || body.statements.isEmpty()) {
                refusals += refusal(
                    RULE_MISSING_MAPPINGS, file, md, CAT_NON_LOSSLESS_FEATURE,
                    "MissingMappingsEvent method '${md.nameAsString}' is not a single-parameter @SubscribeEvent handler",
                )
                allLowered = false
                continue
            }
            val evParam = md.parameters[0]
            val evName = evParam.nameAsString

            data class LoweredLoop(val keyName: String, val spec: RegistryEntryTypeSpec, val loopStmt: Statement)
            val loops = mutableListOf<LoweredLoop>()
            var ok = true

            for (stmt in body.statements) {
                val loop = stmt as? ForEachStmt
                val iterCall = loop?.iterable as? MethodCallExpr
                val forEachCall = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                val forEachSrc = if (forEachCall != null && forEachCall.nameAsString == "forEach" && forEachCall.arguments.size == 1 && forEachCall.arguments[0] is LambdaExpr) {
                    forEachCall.scope.orElse(null) as? MethodCallExpr
                } else null

                if (loop != null && iterCall != null &&
                    iterCall.scope.map { it.toString() }.orElse("") == evName &&
                    iterCall.nameAsString in setOf("getAllMappings", "getMappings") &&
                    iterCall.arguments.isNotEmpty()
                ) {
                    val keyName = extractForgeRegistryKeyName(iterCall.arguments[0], explicitImports, wildcardPackages)
                    val spec = keyName?.let { STANDARD_1182_REGISTRY_KEYS[it] }
                    if (keyName == null || spec == null) {
                        refusals += refusal(
                            RULE_MISSING_MAPPINGS, file, iterCall.arguments[0], CAT_MISSING_TARGET_SDK,
                            "MissingMappingsEvent registry key '${iterCall.arguments[0]}' has no 1.18.2 RegistryEvent.MissingMappings<T> target",
                        )
                        ok = false
                        break
                    }
                    val clonedLoop = loop.clone()
                    val clonedCall = clonedLoop.iterable as MethodCallExpr
                    clonedCall.setArguments(NodeList(clonedCall.arguments.drop(1).map { it.clone() }))

                    val regEventRef = targetTypeRef(cu, REGISTRY_EVENT_FQN, neededImports)
                    val typeArgRef = renderRegistryTypeArg(cu, spec, neededImports)
                    val loopVar = clonedLoop.variable.variables.firstOrNull()
                    if (loopVar != null) {
                        val vName = loopVar.nameAsString
                        clonedLoop.variable.setAllTypes(StaticJavaParser.parseType("$regEventRef.MissingMappings.Mapping<$typeArgRef>"))
                        rewriteMappingGetKeyToField(clonedLoop.body, vName)
                    }
                    loops += LoweredLoop(keyName, spec, clonedLoop)
                } else if (forEachCall != null && forEachSrc != null &&
                    forEachSrc.scope.map { it.toString() }.orElse("") == evName &&
                    forEachSrc.nameAsString in setOf("getAllMappings", "getMappings") &&
                    forEachSrc.arguments.isNotEmpty()
                ) {
                    val keyName = extractForgeRegistryKeyName(forEachSrc.arguments[0], explicitImports, wildcardPackages)
                    val spec = keyName?.let { STANDARD_1182_REGISTRY_KEYS[it] }
                    if (keyName == null || spec == null) {
                        refusals += refusal(
                            RULE_MISSING_MAPPINGS, file, forEachSrc.arguments[0], CAT_MISSING_TARGET_SDK,
                            "MissingMappingsEvent registry key '${forEachSrc.arguments[0]}' has no 1.18.2 RegistryEvent.MissingMappings<T> target",
                        )
                        ok = false
                        break
                    }
                    val clonedStmt = stmt.clone()
                    val clonedFe = clonedStmt.expression as MethodCallExpr
                    val clonedSrc = clonedFe.scope.get() as MethodCallExpr
                    clonedSrc.setArguments(NodeList(clonedSrc.arguments.drop(1).map { it.clone() }))
                    val lambda = clonedFe.arguments[0] as LambdaExpr
                    if (lambda.parameters.size == 1) {
                        rewriteMappingGetKeyToField(lambda.body, lambda.parameters[0].nameAsString)
                    }
                    loops += LoweredLoop(keyName, spec, clonedStmt)
                } else {
                    refusals += refusal(
                        RULE_MISSING_MAPPINGS, file, stmt, CAT_NON_LOSSLESS_FEATURE,
                        "MissingMappingsEvent body statement '${stmt.toString().trim()}' is not a direct for-each or .forEach over $evName.getAllMappings(key) / getMappings(key, modid)",
                    )
                    ok = false
                    break
                }
            }

            if (!ok || loops.isEmpty()) {
                allLowered = false
                continue
            }

            val regEventRef = targetTypeRef(cu, REGISTRY_EVENT_FQN, neededImports)
            val first = loops.first()
            val firstTypeRef = renderRegistryTypeArg(cu, first.spec, neededImports)
            val beforeDecl = md.declarationAsString
            evParam.setType(StaticJavaParser.parseType("$regEventRef.MissingMappings<$firstTypeRef>"))
            md.setBody(BlockStmt(NodeList(first.loopStmt)))
            changes += Change(
                file, lineOf(md),
                "Lower MissingMappingsEvent(${first.keyName}) to $regEventRef.MissingMappings<$firstTypeRef>",
                beforeDecl, md.declarationAsString, Confidence.HIGH, RULE_MISSING_MAPPINGS,
            )

            for ((idx, extra) in loops.drop(1).withIndex()) {
                val extraTypeRef = renderRegistryTypeArg(cu, extra.spec, neededImports)
                val sibling = MethodDeclaration(
                    NodeList(md.modifiers.map { it.clone() }),
                    md.type.clone(),
                    "${md.nameAsString}_${extra.keyName.lowercase()}_${idx + 1}",
                )
                for (ann in md.annotations) sibling.addAnnotation(ann.clone())
                sibling.addParameter(StaticJavaParser.parseType("$regEventRef.MissingMappings<$extraTypeRef>"), evName)
                sibling.setBody(BlockStmt(NodeList(extra.loopStmt)))
                ownerCls.addMember(sibling)
                changes += Change(
                    file, lineOf(md),
                    "Split MissingMappingsEvent(${extra.keyName}) loop into sibling $regEventRef.MissingMappings<$extraTypeRef> handler",
                    "MissingMappingsEvent(${extra.keyName})", sibling.declarationAsString, Confidence.HIGH, RULE_MISSING_MAPPINGS,
                )
            }
        }

        if (allLowered) {
            removableImports += MISSING_MAPPINGS_FQN
            removableImports += "$MISSING_MAPPINGS_FQN.Mapping"
        }
    }

    private fun rewriteForgeCapabilities(
        file: Path,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val hasCapImport = explicitImports["ForgeCapabilities"] == FORGE_CAPABILITIES_FQN ||
            "net.minecraftforge.common.capabilities" in wildcardPackages
        var anyRef = false
        var allRewritten = true

        // Static imports of ForgeCapabilities.<FIELD>
        val staticMap = linkedMapOf<String, Pair<String, String>>()
        for (imp in cu.imports.toList()) {
            if (!imp.isStatic || imp.isAsterisk) continue
            if (!imp.nameAsString.startsWith("$FORGE_CAPABILITIES_FQN.")) continue
            anyRef = true
            val fld = imp.nameAsString.substringAfterLast('.')
            val mapped = FORGE_CAPABILITY_MAP[fld]
            if (mapped == null) {
                refusals += refusal(RULE_FORGE_CAPABILITIES, file, imp, CAT_MISSING_TARGET_SDK, "ForgeCapabilities.$fld has no 1.18.2 capability mapping")
                allRewritten = false
                continue
            }
            val before = imp.toString().trim()
            imp.setName("${mapped.first}.${mapped.second}")
            staticMap[fld] = mapped
            changes += Change(file, lineOf(imp), "Rewrite static import ForgeCapabilities.$fld to ${mapped.first}.${mapped.second}", before, imp.toString().trim(), Confidence.HIGH, RULE_FORGE_CAPABILITIES)
        }
        if (staticMap.isNotEmpty()) {
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                val mapped = staticMap[ne.nameAsString] ?: continue
                if (isValueShadowed(ne, ne.nameAsString)) continue
                val before = ne.nameAsString
                ne.setName(mapped.second)
                changes += Change(file, lineOf(ne), "Rewrite statically imported ForgeCapabilities.$before to ${mapped.second}", before, mapped.second, Confidence.HIGH, RULE_FORGE_CAPABILITIES)
            }
        }

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scStr = fa.scope.toString()
            val isFc = scStr == FORGE_CAPABILITIES_FQN ||
                (scStr == "ForgeCapabilities" && hasCapImport && !isTypeShadowed(fa, "ForgeCapabilities"))
            if (!isFc) continue
            anyRef = true
            val fld = fa.nameAsString
            val mapped = FORGE_CAPABILITY_MAP[fld]
            if (mapped == null) {
                refusals += refusal(RULE_FORGE_CAPABILITIES, file, fa, CAT_MISSING_TARGET_SDK, "ForgeCapabilities.$fld has no 1.18.2 capability mapping")
                allRewritten = false
                continue
            }
            val before = fa.toString()
            val ownerRef = targetTypeRef(cu, mapped.first, neededImports)
            val rep = StaticJavaParser.parseExpression<Expression>("$ownerRef.${mapped.second}")
            fa.replace(rep)
            changes += Change(file, lineOf(rep), "Rewrite ForgeCapabilities.$fld to $ownerRef.${mapped.second}", before, rep.toString(), Confidence.HIGH, RULE_FORGE_CAPABILITIES)
        }

        if (anyRef && allRewritten) {
            removableImports += FORGE_CAPABILITIES_FQN
        }
    }

    private fun rewriteColorAndParticleEvents(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "register" || mc.arguments.isEmpty()) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext) ?: continue
            val norm = scopeFqn.replace('$', '.')
            when (norm) {
                "net.minecraftforge.client.event.RegisterColorHandlersEvent.Block",
                "net.minecraftforge.client.event.ColorHandlerEvent.Block" -> {
                    val before = mc.toString()
                    val getterCall = MethodCallExpr(scope.clone(), "getBlockColors")
                    mc.setScope(getterCall)
                    changes += Change(
                        file, lineOf(mc),
                        "Rewrite RegisterColorHandlersEvent.Block#register(...) to getBlockColors().register(...)",
                        before, mc.toString(), Confidence.HIGH, RULE_COLOR_HANDLERS,
                    )
                }
                "net.minecraftforge.client.event.RegisterColorHandlersEvent.Item",
                "net.minecraftforge.client.event.ColorHandlerEvent.Item" -> {
                    val before = mc.toString()
                    val getterCall = MethodCallExpr(scope.clone(), "getItemColors")
                    mc.setScope(getterCall)
                    changes += Change(
                        file, lineOf(mc),
                        "Rewrite RegisterColorHandlersEvent.Item#register(...) to getItemColors().register(...)",
                        before, mc.toString(), Confidence.HIGH, RULE_COLOR_HANDLERS,
                    )
                }
                "net.minecraftforge.client.event.RegisterParticleProvidersEvent",
                "net.minecraftforge.client.event.ParticleFactoryRegisterEvent" -> {
                    if (mc.arguments.size == 2) {
                        val before = mc.toString()
                        val mcRef = targetTypeRef(cu, "net.minecraft.client.Minecraft", neededImports)
                        mc.setScope(StaticJavaParser.parseExpression("$mcRef.getInstance().particleEngine"))
                        changes += Change(
                            file, lineOf(mc),
                            "Rewrite RegisterParticleProvidersEvent#register(...) to $mcRef.getInstance().particleEngine.register(...)",
                            before, mc.toString(), Confidence.HIGH, RULE_PARTICLE_PROVIDERS,
                        )
                    }
                }
            }
        }
    }

    private fun rewriteEventAccessors(
        file: Path,
        cu: CompilationUnit,
        sdkContext: Forge1192BackportSdkContext,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        neededImports: MutableSet<String>,
        removableImports: MutableSet<String>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val targetIndex = sdkContext.targetIndex
        var rewroteOverlay = false
        var failedOverlay = false

        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val mName = mc.nameAsString
            val scope = mc.scope.orElse(null) ?: continue

            // event.getOverlay().id().equals(VanillaGuiOverlay.<X>.id()) or symmetric -> event.getOverlay() == ForgeIngameGui.<Y>
            if (mName == "equals" && mc.arguments.size == 1) {
                fun extractOverlayExpr(e: Expression): Expression? {
                    val idCall = e as? MethodCallExpr ?: return null
                    if (idCall.nameAsString != "id" || idCall.arguments.isNotEmpty()) return null
                    val ovCall = idCall.scope.orElse(null) as? MethodCallExpr ?: return null
                    if (ovCall.nameAsString != "getOverlay" || ovCall.arguments.isNotEmpty()) return null
                    return ovCall
                }
                fun extractVgoIdKey(e: Expression): String? {
                    val idCall = e as? MethodCallExpr ?: return null
                    if (idCall.nameAsString != "id" || idCall.arguments.isNotEmpty()) return null
                    val fa = idCall.scope.orElse(null) as? FieldAccessExpr ?: return null
                    val outer = fa.scope.toString()
                    val isVgo = outer == VANILLA_GUI_OVERLAY_FQN ||
                        (outer == "VanillaGuiOverlay" &&
                            (explicitImports["VanillaGuiOverlay"] == VANILLA_GUI_OVERLAY_FQN ||
                                "net.minecraftforge.client.gui.overlay" in wildcardPackages))
                    return if (isVgo) fa.nameAsString else null
                }
                val ovLeft = extractOverlayExpr(scope)
                val vgoRight = extractVgoIdKey(mc.arguments[0])
                val ovRight = extractOverlayExpr(mc.arguments[0])
                val vgoLeft = extractVgoIdKey(scope)
                val ovExpr = if (ovLeft != null && vgoRight != null) ovLeft else if (ovRight != null && vgoLeft != null) ovRight else null
                val vgoKey = if (ovLeft != null && vgoRight != null) vgoRight else if (ovRight != null && vgoLeft != null) vgoLeft else null
                if (ovExpr != null && vgoKey != null) {
                    val mapped = OVERLAY_TO_INGAME_ELEMENT[vgoKey]
                    if (mapped != null) {
                        val figRef = targetTypeRef(cu, FORGE_INGAME_GUI_FQN, neededImports)
                        val parentUnary = mc.parentNode.orElse(null) as? UnaryExpr
                        if (parentUnary != null && parentUnary.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                            val before = parentUnary.toString()
                            val rep = StaticJavaParser.parseExpression<Expression>("$ovExpr != $figRef.$mapped")
                            parentUnary.replace(rep)
                            rewroteOverlay = true
                            changes += Change(file, lineOf(rep), "Rewrite !getOverlay().id().equals(VanillaGuiOverlay.$vgoKey.id()) to $ovExpr != $figRef.$mapped", before, rep.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS)
                        } else {
                            val before = mc.toString()
                            val rep = StaticJavaParser.parseExpression<Expression>("$ovExpr == $figRef.$mapped")
                            mc.replace(rep)
                            rewroteOverlay = true
                            changes += Change(file, lineOf(rep), "Rewrite getOverlay().id().equals(VanillaGuiOverlay.$vgoKey.id()) to $ovExpr == $figRef.$mapped", before, rep.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS)
                        }
                    } else {
                        failedOverlay = true
                        refusals += refusal(RULE_EVENT_ACCESSORS, file, mc, CAT_NON_LOSSLESS_FEATURE, "VanillaGuiOverlay.$vgoKey has no exact 1.18.2 ForgeIngameGui element mapping")
                    }
                    continue
                }
            }

            // VanillaGuiOverlay.<X>.type() -> ForgeIngameGui.<Y>_ELEMENT (matches RenderGameOverlayEvent.PreLayer/PostLayer#getOverlay())
            if (mName == "type" && mc.arguments.isEmpty() && scope is FieldAccessExpr) {
                val outerStr = scope.scope.toString()
                val isVgo = outerStr == VANILLA_GUI_OVERLAY_FQN ||
                    (outerStr == "VanillaGuiOverlay" &&
                        (explicitImports["VanillaGuiOverlay"] == VANILLA_GUI_OVERLAY_FQN ||
                            "net.minecraftforge.client.gui.overlay" in wildcardPackages))
                if (isVgo) {
                    val key = scope.nameAsString
                    val mapped = OVERLAY_TO_INGAME_ELEMENT[key]
                    if (mapped != null) {
                        val before = mc.toString()
                        val figRef = targetTypeRef(cu, FORGE_INGAME_GUI_FQN, neededImports)
                        val rep = StaticJavaParser.parseExpression<Expression>("$figRef.$mapped")
                        mc.replace(rep)
                        rewroteOverlay = true
                        changes += Change(file, lineOf(rep), "Rewrite VanillaGuiOverlay.$key.type() to $figRef.$mapped", before, rep.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS)
                    } else {
                        failedOverlay = true
                        refusals += refusal(RULE_EVENT_ACCESSORS, file, mc, CAT_NON_LOSSLESS_FEATURE, "VanillaGuiOverlay.$key has no exact 1.18.2 ForgeIngameGui element mapping")
                    }
                    continue
                }
            }

            if (mName == "setNewScreen" && mc.arguments.size == 1) {
                val scopeFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext)
                val norm = scopeFqn?.replace('$', '.')
                if (norm == "net.minecraftforge.client.event.ScreenEvent.Opening" ||
                    norm == "net.minecraftforge.client.event.ScreenOpenEvent"
                ) {
                    val before = mc.toString()
                    mc.setName("setScreen")
                    changes += Change(
                        file, lineOf(mc),
                        "Rewrite ScreenEvent.Opening#setNewScreen(...) to ScreenOpenEvent#setScreen(...)",
                        before, mc.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS,
                    )
                    continue
                }
            }

            if (mc.arguments.isNotEmpty()) continue
            if (mName !in setOf("getEntity", "getLevel", "getNewTarget", "getPartialTick", "getPoseStack", "getNewScreen", "getCurrentScreen")) continue

            val scopeFqn = resolveExprTypeFqn(scope, cu, explicitImports, wildcardPackages, sdkContext) ?: continue
            val mappedFqn = sdkContext.mappings.mapClassName(scopeFqn, targetIndex, dotInner = true)
            val normScope = scopeFqn.replace('$', '.')

            if (mName == "getCurrentScreen" && (normScope == "net.minecraftforge.client.event.ScreenEvent.Opening" || normScope == "net.minecraftforge.client.event.ScreenOpenEvent")) {
                val before = mc.toString()
                val mcRef = targetTypeRef(cu, "net.minecraft.client.Minecraft", neededImports)
                val rep = StaticJavaParser.parseExpression<Expression>("$mcRef.getInstance().screen")
                mc.replace(rep)
                changes += Change(
                    file, lineOf(rep),
                    "Rewrite ScreenEvent.Opening#getCurrentScreen() to $mcRef.getInstance().screen",
                    before, rep.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS,
                )
                continue
            }

            val newName = when (mName) {
                "getEntity" -> when {
                    isSubtypeOf(scopeFqn, "net.minecraftforge.event.entity.player.PlayerEvent", sdkContext) ||
                        isSubtypeOf(mappedFqn, "net.minecraftforge.event.entity.player.PlayerEvent", sdkContext) -> "getPlayer"
                    isSubtypeOf(scopeFqn, "net.minecraftforge.event.entity.living.LivingEvent", sdkContext) ||
                        isSubtypeOf(mappedFqn, "net.minecraftforge.event.entity.living.LivingEvent", sdkContext) -> "getEntityLiving"
                    else -> null
                }
                "getLevel" -> {
                    val isLevelEvent = LEVEL_EVENT_FQNS.any { base ->
                        isSubtypeOf(scopeFqn, base, sdkContext) || isSubtypeOf(mappedFqn, base, sdkContext)
                    }
                    if (isLevelEvent) {
                        if (targetIndex == null) {
                            "getWorld"
                        } else {
                            val bin = targetIndex.resolveBinaryName(mappedFqn)
                            if (bin != null && targetIndex.findMethodByArity(bin, "getLevel", 0).isEmpty() &&
                                targetIndex.findMethodByArity(bin, "getWorld", 0).isNotEmpty()
                            ) "getWorld" else null
                        }
                    } else null
                }
                "getNewTarget" -> if (
                    isSubtypeOf(scopeFqn, "net.minecraftforge.event.entity.living.LivingChangeTargetEvent", sdkContext) ||
                    isSubtypeOf(mappedFqn, "net.minecraftforge.event.entity.living.LivingSetAttackTargetEvent", sdkContext)
                ) "getTarget" else null
                "getPartialTick" -> if (
                    isSubtypeOf(scopeFqn, "net.minecraftforge.client.event.RenderGuiOverlayEvent", sdkContext) ||
                    isSubtypeOf(scopeFqn, "net.minecraftforge.client.event.RenderHighlightEvent", sdkContext) ||
                    isSubtypeOf(mappedFqn, "net.minecraftforge.client.event.RenderGameOverlayEvent", sdkContext) ||
                    isSubtypeOf(mappedFqn, "net.minecraftforge.client.event.DrawSelectionEvent", sdkContext)
                ) "getPartialTicks" else null
                "getPoseStack" -> if (
                    isSubtypeOf(scopeFqn, "net.minecraftforge.client.event.RenderGuiOverlayEvent", sdkContext) ||
                    isSubtypeOf(mappedFqn, "net.minecraftforge.client.event.RenderGameOverlayEvent", sdkContext)
                ) "getMatrixStack" else null
                "getNewScreen" -> if (
                    normScope == "net.minecraftforge.client.event.ScreenEvent.Opening" ||
                    normScope == "net.minecraftforge.client.event.ScreenOpenEvent"
                ) "getScreen" else null
                else -> null
            }
            if (newName != null) {
                val before = mc.toString()
                mc.setName(newName)
                changes += Change(
                    file, lineOf(mc),
                    "Rewrite Forge 1.19.2 event accessor $mName() to 1.18.2 $newName()",
                    before, mc.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS,
                )
            }
        }

        if (rewroteOverlay && !failedOverlay) {
            removableImports += VANILLA_GUI_OVERLAY_FQN
        }

        // TickEvent.LevelTickEvent.level -> .world and ForgeGui.{leftHeight,rightHeight} -> ForgeIngameGui.{left_height,right_height}
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fName = fa.nameAsString
            if (fName == "level") {
                val scFqn = resolveExprTypeFqn(fa.scope, cu, explicitImports, wildcardPackages, sdkContext) ?: continue
                val norm = scFqn.replace('$', '.')
                if (norm == "net.minecraftforge.event.TickEvent.LevelTickEvent" ||
                    norm == "net.minecraftforge.event.TickEvent.WorldTickEvent"
                ) {
                    val before = fa.toString()
                    fa.setName("world")
                    changes += Change(file, lineOf(fa), "Rewrite TickEvent.LevelTickEvent.level to .world", before, fa.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS)
                }
            } else if (fName == "leftHeight" || fName == "rightHeight") {
                val scFqn = resolveExprTypeFqn(fa.scope, cu, explicitImports, wildcardPackages, sdkContext) ?: continue
                val norm = scFqn.replace('$', '.')
                if (norm == "net.minecraftforge.client.gui.overlay.ForgeGui" ||
                    norm == "net.minecraftforge.client.gui.ForgeIngameGui"
                ) {
                    val before = fa.toString()
                    val mapped = if (fName == "leftHeight") "left_height" else "right_height"
                    fa.setName(mapped)
                    changes += Change(file, lineOf(fa), "Rewrite ForgeGui.$fName to ForgeIngameGui.$mapped", before, fa.toString(), Confidence.HIGH, RULE_EVENT_ACCESSORS)
                }
            }
        }
    }

    private fun extractSubscriberModIdExpr(cls: ClassOrInterfaceDeclaration): String? {
        for (ann in cls.annotations) {
            if (ann.nameAsString.endsWith("EventBusSubscriber") && ann is NormalAnnotationExpr) {
                for (pair in ann.pairs) {
                    if (pair.nameAsString == "modid") {
                        return pair.value.toString()
                    }
                }
            }
        }
        return null
    }

    private fun extractForgeRegistryKeyName(
        expr: Expression,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
    ): String? {
        val fa = expr as? FieldAccessExpr ?: return null
        val scStr = fa.scope.toString()
        val hasFr = explicitImports["ForgeRegistries"] == FORGE_REGISTRIES_FQN ||
            "net.minecraftforge.registries" in wildcardPackages
        if (scStr == "$FORGE_REGISTRIES_FQN.Keys" || (scStr == "ForgeRegistries.Keys" && hasFr)) {
            return fa.nameAsString
        }
        val hasReg = explicitImports["Registry"] == MC_REGISTRY_FQN ||
            "net.minecraft.core" in wildcardPackages
        if (scStr == MC_REGISTRY_FQN || (scStr == "Registry" && hasReg)) {
            return MC_REGISTRY_KEY_ALIASES[fa.nameAsString]
        }
        return null
    }

    private fun extractNegatedRegistryKeyReturnGuard(
        stmt: Statement,
        evName: String,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
    ): String? {
        val ifStmt = stmt as? IfStmt ?: return null
        if (ifStmt.elseStmt.isPresent) return null
        val thenIsReturn = when (val t = ifStmt.thenStmt) {
            is ReturnStmt -> t.expression.isEmpty
            is BlockStmt -> t.statements.size == 1 && (t.statements[0] as? ReturnStmt)?.expression?.isEmpty == true
            else -> false
        }
        if (!thenIsReturn) return null
        val cond = ifStmt.condition
        if (cond is UnaryExpr && cond.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            val eqCall = cond.expression as? MethodCallExpr ?: return null
            if (eqCall.nameAsString == "equals" && eqCall.arguments.size == 1) {
                val scCall = eqCall.scope.orElse(null) as? MethodCallExpr
                if (scCall != null && scCall.nameAsString == "getRegistryKey" && scCall.arguments.isEmpty() &&
                    scCall.scope.map { it.toString() }.orElse("") == evName
                ) {
                    return extractForgeRegistryKeyName(eqCall.arguments[0], explicitImports, wildcardPackages)
                }
            }
        } else if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.NOT_EQUALS) {
            val left = cond.left as? MethodCallExpr
            if (left != null && left.nameAsString == "getRegistryKey" && left.arguments.isEmpty() &&
                left.scope.map { it.toString() }.orElse("") == evName
            ) {
                return extractForgeRegistryKeyName(cond.right, explicitImports, wildcardPackages)
            }
        }
        return null
    }

    private fun findAddListenerCallsForMethod(cu: CompilationUnit, md: MethodDeclaration): List<MethodCallExpr> {
        val targetName = md.nameAsString
        val ownerName = md.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.nameAsString }.orElse(null)
        return cu.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "addListener" && call.arguments.any { arg ->
                arg is MethodReferenceExpr && arg.identifier == targetName &&
                    (arg.scope.toString() == "this" || arg.scope.toString() == ownerName || arg.scope.toString() == "$ownerName.this")
            }
        }
    }

    private fun rewriteMappingGetKeyToField(body: com.github.javaparser.ast.Node, vName: String) {
        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString == "getKey" && mc.arguments.isEmpty() &&
                mc.scope.map { it.toString() == vName }.orElse(false)
            ) {
                mc.replace(FieldAccessExpr(NameExpr(vName), "key"))
            }
        }
    }

    private fun buildResourceLocationExpr(
        keyArg: Expression,
        modIdExpr: String?,
        cu: CompilationUnit,
        explicitImports: Map<String, String>,
        wildcardPackages: Set<String>,
        sdkContext: Forge1192BackportSdkContext,
        neededImports: MutableSet<String>,
    ): String? {
        if (keyArg is StringLiteralExpr) {
            val rlRef = targetTypeRef(cu, RESOURCE_LOCATION_FQN, neededImports)
            return if (':' in keyArg.value) {
                "new $rlRef($keyArg)"
            } else if (modIdExpr != null) {
                "new $rlRef($modIdExpr, $keyArg)"
            } else {
                val mlcRef = targetTypeRef(cu, MOD_LOADING_CONTEXT_FQN, neededImports)
                "new $rlRef($mlcRef.get().getActiveNamespace(), $keyArg)"
            }
        }
        val argType = resolveExprTypeFqn(keyArg, cu, explicitImports, wildcardPackages, sdkContext)
        if (argType == RESOURCE_LOCATION_FQN ||
            (keyArg is ObjectCreationExpr && keyArg.type.nameAsString == "ResourceLocation") ||
            (keyArg is MethodCallExpr && keyArg.arguments.isEmpty() && keyArg.nameAsString == "getRegistryName") ||
            (keyArg is MethodCallExpr && keyArg.arguments.isEmpty() && keyArg.nameAsString == "location" &&
                (keyArg.scope.map { sc ->
                    (sc is MethodCallExpr && sc.nameAsString == "getKey" && sc.arguments.isEmpty()) ||
                        resolveExprTypeFqn(sc, cu, explicitImports, wildcardPackages, sdkContext) == "net.minecraft.resources.ResourceKey"
                }.orElse(false)))
        ) {
            return keyArg.toString()
        }
        if (argType == "java.lang.String") {
            val rlRef = targetTypeRef(cu, RESOURCE_LOCATION_FQN, neededImports)
            return if (modIdExpr != null) {
                "new $rlRef($modIdExpr, $keyArg)"
            } else {
                val mlcRef = targetTypeRef(cu, MOD_LOADING_CONTEXT_FQN, neededImports)
                "new $rlRef($mlcRef.get().getActiveNamespace(), $keyArg)"
            }
        }
        return null
    }

    private fun renderRegistryTypeArg(
        cu: CompilationUnit,
        spec: RegistryEntryTypeSpec,
        neededImports: MutableSet<String>,
    ): String {
        val ref = targetTypeRef(cu, spec.importFqn, neededImports)
        return if (spec.typeText.endsWith("<?>")) "$ref<?>" else ref
    }

    private fun wrapForMemberCall(expr: Expression): String = when (expr) {
        is NameExpr, is FieldAccessExpr, is MethodCallExpr -> expr.toString()
        else -> "($expr)"
    }
}
