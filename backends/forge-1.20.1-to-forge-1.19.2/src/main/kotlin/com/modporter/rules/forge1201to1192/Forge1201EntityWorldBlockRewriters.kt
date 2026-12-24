package com.modporter.rules.forge1201to1192

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * SDK-verified Forge 1.20.1 -> 1.19.2 rewrites for:
 *  - Entity.level() -> Entity.level (field)
 *  - ServerPlayer.serverLevel() -> ServerPlayer.getLevel()
 *  - Entity.onGround() -> Entity.isOnGround()
 *  - Entity.killedEntity(ServerLevel, LivingEntity) -> wasKilled(...)
 *  - BlockPos.containing(x, y, z) -> new BlockPos(x, y, z)
 *  - SoundEvent.createVariableRangeEvent(rl) -> new SoundEvent(rl)
 *  - SoundEvent.createFixedRangeEvent(rl, range) -> new SoundEvent(rl, range)
 *  - SoundEvent.DIRECT_CODEC -> SoundEvent.CODEC
 *  - BuiltInRegistries.* -> Registry.* / BuiltinRegistries.* (verified against target 1.19.2 SDK)
 *  - RegisterParticleProvidersEvent.registerSpriteSet / registerSpecial -> register
 *  - BlockBehaviour.Properties.of() + .mapColor(...) (refuses ambiguous cases without guessing)
 *  - ItemStack.copyWithCount(n)
 *  - Component.translatableWithFallback(key, fallback, ...) -> guarded fallback helper
 */
internal object Forge1201EntityWorldBlockRewriters {
    const val RULE_ENTITY_LEVEL = "forge1201-1192.entity-level"
    const val RULE_ENTITY_GROUND = "forge1201-1192.entity-on-ground"
    const val RULE_BLOCKPOS_CONTAINING = "forge1201-1192.blockpos-containing"
    const val RULE_SOUND_FACTORY = "forge1201-1192.sound-factory"
    const val RULE_REGISTRY_OWNER = "forge1201-1192.registry-owner"
    const val RULE_PARTICLE_REGISTER = "forge1201-1192.particle-register"
    const val RULE_BLOCK_PROPERTIES = "forge1201-1192.block-properties"
    const val RULE_BLOCKSTATE_MATERIAL = "forge1201-1192.blockstate-material"
    const val RULE_CREATIVE_TAB = "forge1201-1192.creative-tab"
    const val RULE_RECIPE_SIGNATURE = "forge1201-1192.recipe-registry-access"

    private const val BLOCK_STATE_FQN = "net.minecraft.world.level.block.state.BlockState"
    private const val BLOCK_STATE_BASE_FQN = "net.minecraft.world.level.block.state.BlockBehaviour\$BlockStateBase"
    private const val CAN_BE_REPLACED_HELPER = "modporter\$canBeReplaced"
    private const val CAN_BE_REPLACED_HELPER_SOURCE = """
    private static boolean $CAN_BE_REPLACED_HELPER(net.minecraft.world.level.block.state.BlockState state) {
        if (!state.getMaterial().isReplaceable()) return false;
        net.minecraft.world.level.block.Block block = state.getBlock();
        return block != net.minecraft.world.level.block.Blocks.LILAC
            && block != net.minecraft.world.level.block.Blocks.PEONY
            && block != net.minecraft.world.level.block.Blocks.ROSE_BUSH
            && block != net.minecraft.world.level.block.Blocks.SUNFLOWER;
    }
    """

    private const val RECIPE_FQN = "net.minecraft.world.item.crafting.Recipe"
    private const val REGISTRY_ACCESS_FQN = "net.minecraft.core.RegistryAccess"

    private const val ENTITY_FQN = "net.minecraft.world.entity.Entity"
    private const val SERVER_PLAYER_FQN = "net.minecraft.server.level.ServerPlayer"
    private const val SOUND_EVENT_FQN = "net.minecraft.sounds.SoundEvent"
    private const val BLOCK_POS_FQN = "net.minecraft.core.BlockPos"
    private const val BUILTIN_REGISTRIES_1201 = "net.minecraft.core.registries.BuiltInRegistries"
    private const val REGISTRIES_1201 = "net.minecraft.core.registries.Registries"
    private const val CORE_REGISTRY_1192 = "net.minecraft.core.Registry"
    private const val DATA_BUILTIN_1192 = "net.minecraft.data.BuiltinRegistries"
    private const val PARTICLE_EVENT_FQN = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
    private const val DAMAGE_SOURCE_FQN = "net.minecraft.world.damagesource.DamageSource"
    private const val DAMAGE_TYPES_1201 = "net.minecraft.world.damagesource.DamageTypes"
    private const val CLIENT_GAME_PACKET_LISTENER = "net.minecraft.network.protocol.game.ClientGamePacketListener"
    private const val MATERIAL_1192 = "net.minecraft.world.level.material.Material"
    private const val MATERIAL_COLOR_1192 = "net.minecraft.world.level.material.MaterialColor"
    private const val MAP_COLOR_1201 = "net.minecraft.world.level.material.MapColor"
    private const val PUSH_REACTION_FQN = "net.minecraft.world.level.material.PushReaction"
    private const val DYE_COLOR_FQN = "net.minecraft.world.item.DyeColor"
    private const val SOUND_TYPE_FQN = "net.minecraft.world.level.block.SoundType"
    private const val NOTE_BLOCK_INSTRUMENT_FQN = "net.minecraft.world.level.block.state.properties.NoteBlockInstrument"
    private const val LIQUID_BLOCK_FQN = "net.minecraft.world.level.block.LiquidBlock"
    private const val MAP_COLOR_HELPER = "modporter\$mapColor"
    private const val MAP_COLOR_HELPER_SOURCE = """
    private static net.minecraft.world.level.block.state.BlockBehaviour.Properties $MAP_COLOR_HELPER(
            net.minecraft.world.level.block.state.BlockBehaviour.Properties props,
            java.util.function.Function<net.minecraft.world.level.block.state.BlockState, net.minecraft.world.level.material.MaterialColor> colorFn) {
        props.materialColor = colorFn;
        return props;
    }
    """
    private const val PROPERTIES_MATERIAL_COLOR_AT = "public net.minecraft.world.level.block.state.BlockBehaviour\$Properties f_60883_ # materialColor"
    private const val PROPERTIES_MATERIAL_AT = "public net.minecraft.world.level.block.state.BlockBehaviour\$Properties f_60882_ # material"
    private const val FORCE_SOLID_HELPER = "modporter\$forceSolid"
    private const val FORCE_SOLID_HELPER_SOURCE = """
    private static net.minecraft.world.level.block.state.BlockBehaviour.Properties $FORCE_SOLID_HELPER(
            net.minecraft.world.level.block.state.BlockBehaviour.Properties props, boolean solid) {
        net.minecraft.world.level.material.Material m = props.material;
        props.material = new net.minecraft.world.level.material.Material(
            m.getColor(), m.isLiquid(), solid, m.blocksMotion(), m.isSolidBlocking(),
            m.isFlammable(), m.isReplaceable(), m.getPushReaction());
        return props;
    }
    """

    private const val INDIRECT_DAMAGE_HELPER = "modporter\$isIndirectDamage"

    private val VERIFIED_DAMAGE_SOURCE_SINGLETONS = setOf(
        "IN_FIRE", "ON_FIRE", "LAVA", "DROWN", "STARVE", "CACTUS", "FALL",
        "OUT_OF_WORLD", "GENERIC", "MAGIC", "FALLING_BLOCK", "FALLING_STALACTITE",
        "LIGHTNING_BOLT", "HOT_FLOOR", "CRAMMING", "IN_WALL", "FLY_INTO_WALL",
        "WITHER", "ANVIL", "DRAGON_BREATH", "DRY_OUT", "SWEET_BERRY_BUSH",
        "FREEZE", "SONIC_BOOM",
    )

    private val VERIFIED_DAMAGE_SOURCES_ZERO_ARG = mapOf(
        "inFire" to "IN_FIRE",
        "lightningBolt" to "LIGHTNING_BOLT",
        "onFire" to "ON_FIRE",
        "lava" to "LAVA",
        "hotFloor" to "HOT_FLOOR",
        "inWall" to "IN_WALL",
        "cramming" to "CRAMMING",
        "drown" to "DROWN",
        "starve" to "STARVE",
        "cactus" to "CACTUS",
        "fall" to "FALL",
        "flyIntoWall" to "FLY_INTO_WALL",
        "fellOutOfWorld" to "OUT_OF_WORLD",
        "generic" to "GENERIC",
        "magic" to "MAGIC",
        "wither" to "WITHER",
        "dragonBreath" to "DRAGON_BREATH",
        "dryOut" to "DRY_OUT",
        "sweetBerryBush" to "SWEET_BERRY_BUSH",
        "freeze" to "FREEZE",
        "stalagmite" to "STALAGMITE",
        "anvil" to "ANVIL",
        "fallingBlock" to "FALLING_BLOCK",
        "fallingStalactite" to "FALLING_STALACTITE",
    )

    private val VERIFIED_DAMAGE_SOURCES_FACTORY = setOf(
        "mobAttack", "playerAttack", "arrow", "trident", "thrown", "indirectMagic",
        "thorns", "explosion", "sonicBoom", "sting", "fireworks", "fireball",
        "witherSkull", "badRespawnPointExplosion",
    )

    private const val ITEM_ENTITY_FQN = "net.minecraft.world.entity.item.ItemEntity"
    private const val ITEM_OWNER_HELPER = "modporter\$getItemOwner"
    private const val ITEM_OWNER_HELPER_SOURCE = """
    private static net.minecraft.world.entity.Entity $ITEM_OWNER_HELPER(net.minecraft.world.entity.item.ItemEntity item) {
        if (item == null) return null;
        java.util.UUID id = item.getThrower();
        if (id != null && item.level instanceof net.minecraft.server.level.ServerLevel) {
            return ((net.minecraft.server.level.ServerLevel) item.level).getEntity(id);
        }
        return null;
    }
    """

    private val PROVEN_LEVEL_METHODS = setOf(
        "damageSources", "broadcastEntityEvent", "getBlockState", "getFluidState",
        "getBlockEntity", "getGameTime", "getPlayerByUUID", "playSound",
        "addFreshEntity", "setBlock", "setBlockAndUpdate", "dimension",
    )

    private val PROVEN_LEVEL_PARAM_TYPES = setOf("Level", "LevelAccessor", "LevelReader", "BlockGetter", "ServerLevel")

    private fun isProvenUnresolvedLevelContext(call: MethodCallExpr, unit: CompilationUnit): Boolean {
        val parent = call.parentNode.orElse(null)
        if (parent is MethodCallExpr && parent.scope.orElse(null) === call && parent.nameAsString in PROVEN_LEVEL_METHODS) {
            return true
        }
        if (parent is FieldAccessExpr && parent.scope === call && parent.nameAsString == "isClientSide") {
            return true
        }
        if (parent is MethodCallExpr && parent.arguments.any { it === call }) {
            val argIdx = parent.arguments.indexOfFirst { it === call }
            if (argIdx >= 0) {
                val matchedLocal = unit.findAll(MethodDeclaration::class.java).any { md ->
                    md.nameAsString == parent.nameAsString && md.parameters.size == parent.arguments.size &&
                        md.parameters[argIdx].typeAsString.substringBefore('<').substringAfterLast('.') in PROVEN_LEVEL_PARAM_TYPES
                }
                if (matchedLocal) return true
            }
        }
        if (parent is VariableDeclarator && parent.initializer.orElse(null) === call &&
            parent.typeAsString.substringBefore('<').substringAfterLast('.') in PROVEN_LEVEL_PARAM_TYPES
        ) {
            return true
        }
        if (parent is com.github.javaparser.ast.stmt.ReturnStmt && parent.expression.orElse(null) === call) {
            val enc = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (enc != null && enc.typeAsString.substringBefore('<').substringAfterLast('.') in PROVEN_LEVEL_PARAM_TYPES) {
                return true
            }
        }
        return false
    }

    // SDK-verified non-trivial 1:1 ResourceKey renames from Registries (1.20.1) -> Registry (1.19.2)
    private val VERIFIED_REGISTRIES_RENAMES = mapOf(
        "LOOT_CONDITION_TYPE" to "LOOT_ITEM_REGISTRY",
        "LOOT_FUNCTION_TYPE" to "LOOT_FUNCTION_REGISTRY",
        "LOOT_NBT_PROVIDER_TYPE" to "LOOT_NBT_PROVIDER_REGISTRY",
        "LOOT_NUMBER_PROVIDER_TYPE" to "LOOT_NUMBER_PROVIDER_REGISTRY",
        "LOOT_POOL_ENTRY_TYPE" to "LOOT_ENTRY_REGISTRY",
        "LOOT_SCORE_PROVIDER_TYPE" to "LOOT_SCORE_PROVIDER_REGISTRY",
        "MATERIAL_CONDITION" to "CONDITION_REGISTRY",
        "MATERIAL_RULE" to "RULE_REGISTRY",
        "NOISE_SETTINGS" to "NOISE_GENERATOR_SETTINGS_REGISTRY",
        "PLACEMENT_MODIFIER_TYPE" to "PLACEMENT_MODIFIER_REGISTRY",
        "STRUCTURE_PLACEMENT" to "STRUCTURE_PLACEMENT_TYPE_REGISTRY",
    )

    // SDK-verified non-trivial 1:1 Registry renames from BuiltInRegistries (1.20.1) -> Registry (1.19.2)
    private val VERIFIED_BUILTIN_REGISTRIES_RENAMES = mapOf(
        "BLOCKSTATE_PROVIDER_TYPE" to "BLOCKSTATE_PROVIDER_TYPES",
        "BLOCK_PREDICATE_TYPE" to "BLOCK_PREDICATE_TYPES",
        "DENSITY_FUNCTION_TYPE" to "DENSITY_FUNCTION_TYPES",
        "FEATURE_SIZE_TYPE" to "FEATURE_SIZE_TYPES",
        "FLOAT_PROVIDER_TYPE" to "FLOAT_PROVIDER_TYPES",
        "FOLIAGE_PLACER_TYPE" to "FOLIAGE_PLACER_TYPES",
        "HEIGHT_PROVIDER_TYPE" to "HEIGHT_PROVIDER_TYPES",
        "INT_PROVIDER_TYPE" to "INT_PROVIDER_TYPES",
        "MATERIAL_CONDITION" to "CONDITION",
        "MATERIAL_RULE" to "RULE",
        "PLACEMENT_MODIFIER_TYPE" to "PLACEMENT_MODIFIERS",
        "ROOT_PLACER_TYPE" to "ROOT_PLACER_TYPES",
        "STRUCTURE_PLACEMENT" to "STRUCTURE_PLACEMENT_TYPE",
        "STRUCTURE_TYPE" to "STRUCTURE_TYPES",
        "TREE_DECORATOR_TYPE" to "TREE_DECORATOR_TYPES",
        "TRUNK_PLACER_TYPE" to "TRUNK_PLACER_TYPES",
    )

    private val INDIRECT_DAMAGE_HELPER_SOURCE = """
    private static boolean $INDIRECT_DAMAGE_HELPER(net.minecraft.world.damagesource.DamageSource s) {
        return s.getEntity() != s.getDirectEntity();
    }
    """.trimIndent()

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
    )

    private fun resolveRefTypeFqn(expr: com.github.javaparser.ast.expr.Expression): String? = runCatching {
        val t = expr.calculateResolvedType()
        if (t.isReferenceType) t.asReferenceType().qualifiedName else null
    }.getOrNull()

    private fun isRefTypeSubtype(t: com.github.javaparser.resolution.types.ResolvedType, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean {
        if (!t.isReferenceType) return false
        val rt = t.asReferenceType()
        if (rt.qualifiedName == ancestor) return true
        if (sdkIndex?.isSubtype(rt.qualifiedName, ancestor) == true) return true
        return runCatching { rt.allAncestors.any { it.qualifiedName == ancestor } }.getOrDefault(false)
    }

    private fun isExprSubtype(expr: Expression, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean =
        runCatching { isRefTypeSubtype(expr.calculateResolvedType(), ancestor, sdkIndex) }.getOrDefault(false)

    private fun isClassSubtype(cls: ClassOrInterfaceDeclaration, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean =
        runCatching {
            val resolved = cls.resolve()
            if (resolved.qualifiedName == ancestor) return@runCatching true
            if (sdkIndex?.isSubtype(resolved.qualifiedName, ancestor) == true) return@runCatching true
            resolved.allAncestors.any { it.qualifiedName == ancestor }
        }.getOrDefault(false)

    private fun isSubtype(fqn: String, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean {
        if (fqn == ancestor) return true
        return sdkIndex?.isSubtype(fqn, ancestor) == true
    }

    private fun isEnclosingClassSubtype(node: com.github.javaparser.ast.Node, ancestor: String, sdkIndex: Forge1201BackportSdkIndex?): Boolean {
        val cls = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return isClassSubtype(cls, ancestor, sdkIndex)
    }

    private fun isShadowed(unit: CompilationUnit, simpleName: String): Boolean =
        unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString == simpleName }

    private fun resolveEnclosingEntityFqn(node: com.github.javaparser.ast.Node): String? {
        val cls = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        return runCatching { cls.resolve().qualifiedName }.getOrNull()
    }

    private fun hasImport(unit: CompilationUnit, fqn: String): Boolean =
        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }

    private fun ensureImport(unit: CompilationUnit, fqn: String) {
        if (!hasImport(unit, fqn)) {
            unit.addImport(fqn)
        }
    }

    fun rewrite(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext,
        project: Path? = null,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): RewriteOutcome {
        val srcIdx = sdkContext.sourceIndex
        val dstIdx = sdkContext.targetIndex
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var changed = false

        // 1. SoundEvent factories & DIRECT_CODEC
        if (hasImport(unit, SOUND_EVENT_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.sounds" } ||
            unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == SOUND_EVENT_FQN } ||
            unit.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null)?.toString() == SOUND_EVENT_FQN }
        ) {
            val soundCalls = unit.findAll(MethodCallExpr::class.java).filter {
                val scope = it.scope.orElse(null)
                ((scope is NameExpr && scope.nameAsString == "SoundEvent") || scope?.toString() == SOUND_EVENT_FQN) &&
                    ((it.nameAsString == "createVariableRangeEvent" && it.arguments.size == 1) ||
                        (it.nameAsString == "createFixedRangeEvent" && it.arguments.size == 2))
            }
            val soundCodecRefs = unit.findAll(FieldAccessExpr::class.java).filter {
                it.nameAsString == "DIRECT_CODEC" &&
                    ((it.scope is NameExpr && (it.scope as NameExpr).nameAsString == "SoundEvent") || it.scope.toString() == SOUND_EVENT_FQN)
            }
            for (call in soundCalls) {
                val ownership = Forge1201NameResolution.classifyStaticCallOwnership(call, SOUND_EVENT_FQN, unit, file, projectTypeIndex)
                if (ownership == Forge1201NameResolution.StaticCallOwnership.PROVEN_UNRELATED) continue
                if (ownership == Forge1201NameResolution.StaticCallOwnership.AMBIGUOUS) {
                    refusals += RuleRefusal(RULE_SOUND_FACTORY, file, call.begin.map { it.line }.orElse(1),
                        "SoundEvent is shadowed ambiguously by a project declaration; refusing SoundEvent factory rewrite")
                    continue
                }
                val isFqn = call.scope.orElse(null)?.toString() == SOUND_EVENT_FQN
                val targetType = if (isFqn || Forge1201NameResolution.isLexicallyShadowedAt(call, "SoundEvent", needExpr = false)) {
                    if (!Forge1201NameResolution.canUseFqnRoot(file, unit, "net", needExprPosition = false, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex)) {
                        refusals += RuleRefusal(RULE_SOUND_FACTORY, file, call.begin.map { it.line }.orElse(1),
                            "SoundEvent and package root 'net' are both shadowed; refusing SoundEvent factory rewrite")
                        continue
                    }
                    SOUND_EVENT_FQN
                } else "SoundEvent"
                val clonedArgs = NodeList(call.arguments.map { it.clone() })
                val creation = ObjectCreationExpr(null, Forge1201NameResolution.parseTypeNode(targetType), clonedArgs)
                val oldName = call.nameAsString
                call.replace(creation)
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Rewrite SoundEvent.$oldName -> new $targetType",
                    "SoundEvent.$oldName", "new $targetType", Confidence.HIGH, RULE_SOUND_FACTORY)
                changed = true
            }
            for (fa in soundCodecRefs) {
                val isFqn = fa.scope.toString() == SOUND_EVENT_FQN
                if (!isFqn && isShadowed(unit, "SoundEvent")) {
                    refusals += RuleRefusal(RULE_SOUND_FACTORY, file, fa.begin.map { it.line }.orElse(1),
                        "SoundEvent is shadowed by a project declaration; refusing SoundEvent.DIRECT_CODEC rewrite")
                    continue
                }
                fa.setName("CODEC")
                changes += Change(file, fa.begin.map { it.line }.orElse(1),
                    "Rewrite SoundEvent.DIRECT_CODEC -> SoundEvent.CODEC",
                    "SoundEvent.DIRECT_CODEC", "SoundEvent.CODEC", Confidence.HIGH, RULE_SOUND_FACTORY)
                changed = true
            }
        }

        // 1b. Fail-closed refusal for 1.20-only SoundType constants absent on Forge 1.19.2
        val hasSoundTypeOwner = hasImport(unit, SOUND_TYPE_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.level.block" }
        if ((hasSoundTypeOwner || unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == SOUND_TYPE_FQN }) &&
            !isShadowed(unit, "SoundType")
        ) {
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val scopeText = fa.scope.toString()
                val owned = (hasSoundTypeOwner && fa.scope is NameExpr && scopeText == "SoundType") ||
                    scopeText == SOUND_TYPE_FQN
                if (!owned) continue
                val field = fa.nameAsString
                if (srcIdx?.visibleField(SOUND_TYPE_FQN, field) != null &&
                    dstIdx?.visibleField(SOUND_TYPE_FQN, field) == null
                ) {
                    refusals += RuleRefusal(
                        RULE_BLOCK_PROPERTIES,
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "SoundType.$field has no Forge 1.19.2 equivalent (1.20-only sound events)",
                    )
                }
            }
        }

        // 1b2. Fail-closed refusal for 1.20-only Biomes constants absent on Forge 1.19.2
        val biomesFqn = "net.minecraft.world.level.biome.Biomes"
        val hasBiomesOwner = hasImport(unit, biomesFqn) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.level.biome" }
        if ((hasBiomesOwner || unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == biomesFqn }) &&
            !isShadowed(unit, "Biomes")
        ) {
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val scopeText = fa.scope.toString()
                val owned = (hasBiomesOwner && fa.scope is NameExpr && scopeText == "Biomes") || scopeText == biomesFqn
                if (!owned) continue
                val field = fa.nameAsString
                if (srcIdx?.visibleField(biomesFqn, field) != null &&
                    dstIdx?.visibleField(biomesFqn, field) == null
                ) {
                    refusals += RuleRefusal(
                        RULE_REGISTRY_OWNER,
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "Biomes.$field has no Forge 1.19.2 equivalent (1.20-only biome)",
                    )
                }
            }
        }

        // 1c. new ClientboundSoundPacket(Holder<SoundEvent>, ...) -> SoundEvent (unwrap Holder.direct or call .value())
        val soundPacketFqn = "net.minecraft.network.protocol.game.ClientboundSoundPacket"
        val hasSoundPacketOwner = hasImport(unit, soundPacketFqn) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.network.protocol.game" }
        if ((hasSoundPacketOwner || unit.findAll(ObjectCreationExpr::class.java).any { it.typeAsString == soundPacketFqn }) &&
            !isShadowed(unit, "ClientboundSoundPacket")
        ) {
            for (oce in unit.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size != 8) continue
                val rawType = oce.type.toString()
                val isSoundPacket = (rawType == "ClientboundSoundPacket" && hasSoundPacketOwner) || rawType == soundPacketFqn
                if (!isSoundPacket) continue
                val arg0 = oce.getArgument(0)
                val line = oce.begin.map { it.line }.orElse(1)
                if (arg0 is MethodCallExpr && arg0.nameAsString == "direct" && arg0.arguments.size == 1 &&
                    arg0.scope.orElse(null)?.toString() in setOf("Holder", "net.minecraft.core.Holder")
                ) {
                    oce.setArgument(0, arg0.getArgument(0).clone())
                    changes += Change(file, line,
                        "Unwrap Holder.direct(...) in ClientboundSoundPacket constructor for Forge 1.19.2",
                        "ClientboundSoundPacket(Holder.direct(...), ...)", "ClientboundSoundPacket(SoundEvent, ...)",
                        Confidence.HIGH, RULE_SOUND_FACTORY)
                    changed = true
                    continue
                }
                val resolvedArg0 = resolveRefTypeFqn(arg0)
                if (resolvedArg0 == SOUND_EVENT_FQN) continue
                val looksLikeHolderCall = arg0 is MethodCallExpr && (
                    (arg0.nameAsString in setOf("get", "orElseThrow") && arg0.arguments.isEmpty() &&
                        (arg0.scope.orElse(null) as? MethodCallExpr)?.nameAsString == "getHolder") ||
                        arg0.nameAsString == "wrapAsHolder"
                    )
                if (resolvedArg0 == "net.minecraft.core.Holder" || looksLikeHolderCall) {
                    val recv = if (arg0 is NameExpr || arg0 is FieldAccessExpr || arg0 is MethodCallExpr) arg0.clone()
                    else com.github.javaparser.ast.expr.EnclosedExpr(arg0.clone())
                    oce.setArgument(0, MethodCallExpr(recv, "value"))
                    changes += Change(file, line,
                        "Unwrap Holder<SoundEvent>.value() in ClientboundSoundPacket constructor for Forge 1.19.2",
                        "ClientboundSoundPacket(Holder<SoundEvent>, ...)", "ClientboundSoundPacket(holder.value(), ...)",
                        Confidence.HIGH, RULE_SOUND_FACTORY)
                    changed = true
                }
            }
        }

        // 1d. ItemTags.VILLAGER_PLANTABLE_SEEDS -> ItemTags.create(...) + vanilla-equivalent tag JSON emission
        val itemTagsFqn = "net.minecraft.tags.ItemTags"
        val hasItemTagsOwner = hasImport(unit, itemTagsFqn) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.tags" }
        val villagerSeedsAbsentIn1192 =
            (srcIdx == null || srcIdx.visibleField(itemTagsFqn, "VILLAGER_PLANTABLE_SEEDS") != null) &&
                (dstIdx == null || dstIdx.visibleField(itemTagsFqn, "VILLAGER_PLANTABLE_SEEDS") == null)
        if (villagerSeedsAbsentIn1192 &&
            (hasItemTagsOwner || unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == itemTagsFqn }) &&
            !isShadowed(unit, "ItemTags")
        ) {
            var emittedSeedsTag = false
            for (fa in unit.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "VILLAGER_PLANTABLE_SEEDS") continue
                val scopeText = fa.scope.toString()
                val owned = (hasItemTagsOwner && fa.scope is NameExpr && scopeText == "ItemTags") || scopeText == itemTagsFqn
                if (!owned) continue
                val replacement = com.github.javaparser.StaticJavaParser.parseExpression<Expression>(
                    """net.minecraft.tags.ItemTags.create(new net.minecraft.resources.ResourceLocation("minecraft", "villager_plantable_seeds"))"""
                )
                fa.replace(replacement)
                changes += Change(file, fa.begin.map { it.line }.orElse(1),
                    "Lower ItemTags.VILLAGER_PLANTABLE_SEEDS to ItemTags.create(...) + vanilla 1.19.2 tag JSON",
                    "ItemTags.VILLAGER_PLANTABLE_SEEDS",
                    "ItemTags.create(new ResourceLocation(\"minecraft\", \"villager_plantable_seeds\"))",
                    Confidence.HIGH, RULE_REGISTRY_OWNER)
                emittedSeedsTag = true
                changed = true
            }
            if (emittedSeedsTag && project != null) {
                sdkContext.recordGeneratedJson(
                    project,
                    Forge1201BackportSdkContext.JsonEmission(
                        relPath = "data/minecraft/tags/items/villager_plantable_seeds.json",
                        jsonBody = "{\n  \"replace\": false,\n  \"values\": [\n    \"minecraft:wheat_seeds\",\n    \"minecraft:potato\",\n    \"minecraft:carrot\",\n    \"minecraft:beetroot_seeds\"\n  ]\n}\n",
                        description = "Emit 1.19.2-equivalent minecraft:villager_plantable_seeds item tag matching Villager.hasFarmSeeds()",
                    ),
                )
            }
        }

        // 2. BlockPos.containing(x, y, z) -> new BlockPos(x, y, z) and BlockPos.containing(vec) -> new BlockPos(vec)
        val hasBlockPosOwner = hasImport(unit, BLOCK_POS_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.core" } ||
            unit.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null)?.toString() == BLOCK_POS_FQN }
        if (hasBlockPosOwner) {
            val posCalls = unit.findAll(MethodCallExpr::class.java).filter {
                val scope = it.scope.orElse(null)
                it.nameAsString == "containing" &&
                    ((scope is NameExpr && scope.nameAsString == "BlockPos") || scope?.toString() == BLOCK_POS_FQN) &&
                    (it.arguments.size == 1 || it.arguments.size == 3)
            }
            for (call in posCalls) {
                val ownership = Forge1201NameResolution.classifyStaticCallOwnership(
                    call, BLOCK_POS_FQN, unit, file, projectTypeIndex,
                )
                if (ownership == Forge1201NameResolution.StaticCallOwnership.PROVEN_UNRELATED) continue
                val line = call.begin.map { it.line }.orElse(1)
                if (ownership == Forge1201NameResolution.StaticCallOwnership.AMBIGUOUS) {
                    refusals += RuleRefusal(RULE_BLOCKPOS_CONTAINING, file, line,
                        "BlockPos is shadowed ambiguously by a project declaration; refusing BlockPos.containing rewrite")
                    continue
                }
                val isFqn = call.scope.orElse(null)?.toString() == BLOCK_POS_FQN
                val targetType = if (isFqn || Forge1201NameResolution.isLexicallyShadowedAt(call, "BlockPos", needExpr = false)) {
                    if (!Forge1201NameResolution.canUseFqnRoot(file, unit, "net", needExprPosition = false, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex)) {
                        refusals += RuleRefusal(RULE_BLOCKPOS_CONTAINING, file, line,
                            "BlockPos and package root 'net' are both shadowed; refusing BlockPos.containing rewrite")
                        continue
                    }
                    BLOCK_POS_FQN
                } else {
                    "BlockPos"
                }
                val clonedArgs = NodeList(call.arguments.map { it.clone() })
                val creation = ObjectCreationExpr(null, Forge1201NameResolution.parseTypeNode(targetType), clonedArgs)
                call.replace(creation)
                changes += Change(file, line,
                    "Rewrite BlockPos.containing -> new $targetType",
                    "BlockPos.containing", "new $targetType", Confidence.HIGH, RULE_BLOCKPOS_CONTAINING)
                changed = true
            }
        }

        // 3. Entity.level() -> entity.level, ServerPlayer.serverLevel() -> getLevel(), Entity.onGround() -> isOnGround(),
        //    Entity.setMaxUpStep(v) -> maxUpStep = v, Entity.maxUpStep() -> maxUpStep,
        //    @Override killedEntity -> wasKilled, @Override getAddEntityPacket() -> Packet<?>,
        //    @Override positionRider(Entity, Entity.MoveFunction) -> positionRider(Entity) when MoveFunction unused.
        val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
        var needsItemOwnerHelper = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val name = call.nameAsString
            if (name !in setOf("level", "serverLevel", "onGround", "killedEntity", "setMaxUpStep", "maxUpStep", "getBlockReach", "getOwner")) continue
            val scopeOpt = call.scope
            val isEntity = if (scopeOpt.isPresent) {
                isExprSubtype(scopeOpt.get(), ENTITY_FQN, srcIdx)
            } else {
                isEnclosingClassSubtype(call, ENTITY_FQN, srcIdx)
            }
            val isServerPlayer = if (scopeOpt.isPresent) {
                isExprSubtype(scopeOpt.get(), SERVER_PLAYER_FQN, srcIdx)
            } else {
                isEnclosingClassSubtype(call, SERVER_PLAYER_FQN, srcIdx)
            }
            when (name) {
                "level" -> if (call.arguments.isEmpty() && (isEntity || (scopeOpt.isPresent && resolveRefTypeFqn(scopeOpt.get()) == null && isProvenUnresolvedLevelContext(call, unit)))) {
                    val replacement = FieldAccessExpr(scopeOpt.orElseGet { ThisExpr() }.clone(), "level")
                    call.replace(replacement)
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite Entity.level() -> .level", ".level()", ".level", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
                "getBlockReach" -> if (call.arguments.isEmpty() && scopeOpt.isPresent &&
                    (isExprSubtype(scopeOpt.get(), "net.minecraft.world.entity.player.Player", srcIdx) ||
                        isExprSubtype(scopeOpt.get(), "net.minecraftforge.common.extensions.IForgePlayer", srcIdx))
                ) {
                    call.setName("getReachDistance")
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite Player.getBlockReach() -> getReachDistance()", "getBlockReach()", "getReachDistance()", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
                "getOwner" -> if (call.arguments.isEmpty() && scopeOpt.isPresent &&
                    isExprSubtype(scopeOpt.get(), ITEM_ENTITY_FQN, srcIdx)
                ) {
                    if (primaryClass == null) {
                        refusals += RuleRefusal(RULE_ENTITY_LEVEL, file, call.begin.map { it.line }.orElse(1),
                            "ItemEntity.getOwner() helper requires a top-level class")
                    } else {
                        call.replace(MethodCallExpr(null, ITEM_OWNER_HELPER, NodeList(scopeOpt.get().clone())))
                        needsItemOwnerHelper = true
                        changes += Change(file, call.begin.map { it.line }.orElse(1),
                            "Rewrite ItemEntity.getOwner() -> ServerLevel lookup via getThrower()",
                            "getOwner()", ITEM_OWNER_HELPER, Confidence.HIGH, RULE_ENTITY_LEVEL)
                        changed = true
                    }
                }
                "serverLevel" -> if (call.arguments.isEmpty() && isServerPlayer) {
                    call.setName("getLevel")
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite ServerPlayer.serverLevel() -> getLevel()", "serverLevel()", "getLevel()", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
                "onGround" -> if (call.arguments.isEmpty() && isEntity) {
                    call.setName("isOnGround")
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite Entity.onGround() -> isOnGround()", "onGround()", "isOnGround()", Confidence.HIGH, RULE_ENTITY_GROUND)
                    changed = true
                }
                "killedEntity" -> if (call.arguments.size == 2 && isEntity) {
                    call.setName("wasKilled")
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite Entity.killedEntity -> wasKilled", "killedEntity", "wasKilled", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
                "setMaxUpStep" -> if (call.arguments.size == 1 && isEntity) {
                    val parent = call.parentNode.orElse(null)
                    if (parent is ExpressionStmt) {
                        val field = FieldAccessExpr(scopeOpt.orElseGet { ThisExpr() }.clone(), "maxUpStep")
                        call.replace(AssignExpr(field, call.getArgument(0).clone(), AssignExpr.Operator.ASSIGN))
                        changes += Change(file, call.begin.map { it.line }.orElse(1),
                            "Rewrite Entity.setMaxUpStep(v) -> .maxUpStep = v", "setMaxUpStep", "maxUpStep =", Confidence.HIGH, RULE_ENTITY_LEVEL)
                        changed = true
                    } else {
                        refusals += RuleRefusal(RULE_ENTITY_LEVEL, file, call.begin.map { it.line }.orElse(1),
                            "Non-statement Entity.setMaxUpStep call cannot be lowered to field assignment")
                    }
                }
                "maxUpStep" -> if (call.arguments.isEmpty() && isEntity) {
                    val replacement = FieldAccessExpr(scopeOpt.orElseGet { ThisExpr() }.clone(), "maxUpStep")
                    call.replace(replacement)
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite Entity.maxUpStep() -> .maxUpStep", ".maxUpStep()", ".maxUpStep", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
            }
        }
        if (needsItemOwnerHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == ITEM_OWNER_HELPER }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(ITEM_OWNER_HELPER_SOURCE.trimIndent()))
        }
        for (mr in unit.findAll(MethodReferenceExpr::class.java).toList()) {
            if (mr.identifier == "onGround") {
                val scopeText = mr.scope.toString()
                val ownerFqn = runCatching {
                    val t = mr.scope.calculateResolvedType()
                    if (t.isReferenceType) t.asReferenceType().qualifiedName else null
                }.getOrNull() ?: if (scopeText == "Entity" && hasImport(unit, ENTITY_FQN)) ENTITY_FQN else null
                if (ownerFqn != null && isSubtype(ownerFqn, ENTITY_FQN, srcIdx)) {
                    mr.setIdentifier("isOnGround")
                    changes += Change(file, mr.begin.map { it.line }.orElse(1),
                        "Rewrite Entity::onGround -> Entity::isOnGround", "Entity::onGround", "Entity::isOnGround", Confidence.HIGH, RULE_ENTITY_GROUND)
                    changed = true
                }
            }
        }
        var changedPacketReturn = false
        for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
            val hasOverride = md.annotations.any { it.nameAsString == "Override" }
            if (md.nameAsString == "killedEntity" && md.parameters.size == 2 && hasOverride) {
                if (isEnclosingClassSubtype(md, ENTITY_FQN, srcIdx)) {
                    md.setName("wasKilled")
                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                        "Rewrite @Override killedEntity -> wasKilled", "killedEntity", "wasKilled", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
            } else if (md.nameAsString == "getAddEntityPacket" && md.parameters.isEmpty() && hasOverride) {
                val retType = md.type as? ClassOrInterfaceType
                val typeArg = retType?.typeArguments?.orElse(null)?.singleOrNull() as? ClassOrInterfaceType
                if (retType != null && retType.nameAsString == "Packet" && typeArg?.nameAsString == "ClientGamePacketListener" &&
                    isEnclosingClassSubtype(md, ENTITY_FQN, srcIdx)
                ) {
                    retType.setTypeArguments(NodeList(WildcardType()))
                    changedPacketReturn = true
                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                        "Lower Entity.getAddEntityPacket() return type Packet<ClientGamePacketListener> -> Packet<?>",
                        "Packet<ClientGamePacketListener>", "Packet<?>", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
            } else if (md.nameAsString == "positionRider" && md.parameters.size == 2) {
                val p1Type = md.parameters[1].typeAsString
                if ((p1Type == "Entity.MoveFunction" || p1Type == "MoveFunction") &&
                    isEnclosingClassSubtype(md, ENTITY_FQN, srcIdx)
                ) {
                    val mfName = md.parameters[1].nameAsString
                    val p0Name = md.parameters[0].nameAsString
                    val body = md.body.orElse(null)
                    if (body != null) {
                        val superCalls = body.findAll(MethodCallExpr::class.java).filter {
                            it.nameAsString == "positionRider" && it.arguments.size == 2 &&
                                it.scope.orElse(null)?.toString() == "super" &&
                                it.getArgument(1).toString() == mfName
                        }
                        val acceptCalls = body.findAll(MethodCallExpr::class.java).filter {
                            it.nameAsString == "accept" && it.arguments.size == 4 &&
                                it.scope.orElse(null)?.toString() == mfName
                        }
                        val allowedNodes = buildSet<com.github.javaparser.ast.Node> {
                            superCalls.forEach { add(it.getArgument(1)) }
                            acceptCalls.forEach { sc -> sc.scope.ifPresent { add(it) } }
                        }
                        val otherUses = body.findAll(NameExpr::class.java).any { ne ->
                            ne.nameAsString == mfName && ne !in allowedNodes
                        }
                        if (otherUses) {
                            refusals += RuleRefusal(RULE_ENTITY_LEVEL, file, md.begin.map { it.line }.orElse(1),
                                "Entity.positionRider(Entity, MoveFunction) uses MoveFunction parameter; cannot lower automatically")
                        } else {
                            superCalls.forEach { sc -> sc.setArguments(NodeList(sc.getArgument(0).clone())) }
                            acceptCalls.forEach { ac ->
                                val target = ac.getArgument(0).clone()
                                ac.replace(
                                    MethodCallExpr(
                                        target,
                                        "setPos",
                                        NodeList(ac.getArgument(1).clone(), ac.getArgument(2).clone(), ac.getArgument(3).clone()),
                                    )
                                )
                            }
                            md.parameters.removeAt(1)
                            md.setProtected(false)
                            md.setPublic(true)
                            changes += Change(file, md.begin.map { it.line }.orElse(1),
                                "Lower Entity.positionRider($p0Name, $mfName) -> public void positionRider($p0Name)",
                                "positionRider(Entity, Entity.MoveFunction)", "positionRider(Entity)", Confidence.HIGH, RULE_ENTITY_LEVEL)
                            changed = true
                        }
                    }
                }
            }
        }
        if (changedPacketReturn &&
            unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ClientGamePacketListener" } &&
            unit.findAll(NameExpr::class.java).none { it.nameAsString == "ClientGamePacketListener" }
        ) {
            unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == CLIENT_GAME_PACKET_LISTENER }.forEach { it.remove() }
        }

        // 3b. DamageSource.is(DamageTypes.<CONST>) -> (source == DamageSource.<CONST>),
        //     DamageSource.isIndirect() -> (source.getEntity() != source.getDirectEntity()),
        //     and <level>.damageSources().<method>(...) -> DamageSource.<CONST / method>(...)
        val hasDamageTypesImport = hasImport(unit, DAMAGE_TYPES_1201)
        val hasDamageSourceImport = hasImport(unit, DAMAGE_SOURCE_FQN)
        val damageSourcePlan = Forge1201NameResolution.planTargetType(
            file, unit, DAMAGE_SOURCE_FQN, needExprPosition = true,
            sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        var needsDamageSourceImport = false
        var needsIndirectHelper = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val scope = call.scope.orElse(null) ?: continue
            val name = call.nameAsString
            if (scope is MethodCallExpr && scope.nameAsString == "damageSources" && scope.arguments.isEmpty()) {
                val line = call.begin.map { it.line }.orElse(1)
                val singleton = if (call.arguments.isEmpty()) VERIFIED_DAMAGE_SOURCES_ZERO_ARG[name] else null
                when {
                    (singleton != null && (dstIdx == null || dstIdx.visibleField(DAMAGE_SOURCE_FQN, singleton) != null)) ||
                        (name in VERIFIED_DAMAGE_SOURCES_FACTORY && call.arguments.isNotEmpty()) -> {
                        if (damageSourcePlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                            refusals += RuleRefusal(RULE_ENTITY_LEVEL, file, line,
                                damageSourcePlan.reason ?: "DamageSource is shadowed")
                            continue
                        }
                        val dsExpr = Forge1201NameResolution.parseExprNode(damageSourcePlan.refText)
                        if (damageSourcePlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsDamageSourceImport = true
                        if (singleton != null) {
                            call.replace(FieldAccessExpr(dsExpr, singleton))
                            changes += Change(file, line,
                                "Rewrite damageSources().$name() -> ${damageSourcePlan.refText}.$singleton",
                                "damageSources().$name()", "${damageSourcePlan.refText}.$singleton", Confidence.HIGH, RULE_ENTITY_LEVEL)
                        } else {
                            call.replace(MethodCallExpr(dsExpr, name, NodeList(call.arguments.map { it.clone() })))
                            changes += Change(file, line,
                                "Rewrite damageSources().$name(...) -> ${damageSourcePlan.refText}.$name(...)",
                                "damageSources().$name", "${damageSourcePlan.refText}.$name", Confidence.HIGH, RULE_ENTITY_LEVEL)
                        }
                        changed = true
                    }
                    else -> {
                        refusals += RuleRefusal(RULE_ENTITY_LEVEL, file, line,
                            "damageSources().$name(...) has no verified 1.19.2 DamageSource equivalent")
                    }
                }
                continue
            }
            if (name == "is" && call.arguments.size == 1) {
                val arg = call.getArgument(0) as? FieldAccessExpr ?: continue
                val argScopeText = arg.scope.toString()
                val isDamageTypesOwner = (argScopeText == "DamageTypes" && hasDamageTypesImport) || argScopeText == DAMAGE_TYPES_1201
                if (!isDamageTypesOwner) continue
                if (!isExprSubtype(scope, DAMAGE_SOURCE_FQN, srcIdx) && !hasDamageSourceImport) continue
                val constName = arg.nameAsString
                val line = call.begin.map { it.line }.orElse(1)
                val targetExists = dstIdx == null || dstIdx.visibleField(DAMAGE_SOURCE_FQN, constName) != null
                if (constName in VERIFIED_DAMAGE_SOURCE_SINGLETONS && targetExists) {
                    if (damageSourcePlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                        refusals += RuleRefusal(RULE_ENTITY_LEVEL, file, line,
                            damageSourcePlan.reason ?: "DamageSource is shadowed")
                        continue
                    }
                    val dsExpr = Forge1201NameResolution.parseExprNode(damageSourcePlan.refText)
                    if (damageSourcePlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsDamageSourceImport = true
                    val eq = BinaryExpr(scope.clone(), FieldAccessExpr(dsExpr, constName), BinaryExpr.Operator.EQUALS)
                    call.replace(EnclosedExpr(eq))
                    changes += Change(file, line,
                        "Rewrite DamageSource.is(DamageTypes.$constName) -> (source == ${damageSourcePlan.refText}.$constName)",
                        "is(DamageTypes.$constName)", "== ${damageSourcePlan.refText}.$constName", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                } else {
                    refusals += RuleRefusal(RULE_ENTITY_LEVEL, file, line,
                        "DamageTypes.$constName has no verified singleton constant on Forge 1.19.2 DamageSource")
                }
            } else if (name == "isIndirect" && call.arguments.isEmpty()) {
                if (!isExprSubtype(scope, DAMAGE_SOURCE_FQN, srcIdx)) continue
                val line = call.begin.map { it.line }.orElse(1)
                if (scope is NameExpr) {
                    val neq = BinaryExpr(
                        MethodCallExpr(scope.clone(), "getEntity"),
                        MethodCallExpr(scope.clone(), "getDirectEntity"),
                        BinaryExpr.Operator.NOT_EQUALS,
                    )
                    call.replace(EnclosedExpr(neq))
                    changes += Change(file, line,
                        "Rewrite DamageSource.isIndirect() -> (source.getEntity() != source.getDirectEntity())",
                        "isIndirect()", "getEntity() != getDirectEntity()", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                } else if (primaryClass != null) {
                    call.replace(MethodCallExpr(null, INDIRECT_DAMAGE_HELPER, NodeList(scope.clone())))
                    needsIndirectHelper = true
                    changes += Change(file, line,
                        "Rewrite DamageSource.isIndirect() -> single-eval helper",
                        "isIndirect()", INDIRECT_DAMAGE_HELPER, Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
            }
        }
        if (needsIndirectHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == INDIRECT_DAMAGE_HELPER }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(INDIRECT_DAMAGE_HELPER_SOURCE))
        }
        if (needsDamageSourceImport) ensureImport(unit, DAMAGE_SOURCE_FQN)
        if (hasDamageTypesImport &&
            unit.findAll(NameExpr::class.java).none { it.nameAsString == "DamageTypes" } &&
            unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "DamageTypes" }
        ) {
            unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == DAMAGE_TYPES_1201 }.forEach { it.remove() }
            changed = true
        }

        // 3b2. LiquidBlock lazy constructor: Forge 1.19.2 registers BLOCK before FLUID, so
        //      super(supplier.get(), props) throws Registry Object not present during RegisterEvent.
        //      Lower directly to LiquidBlock(Supplier<? extends FlowingFluid>, Properties).
        for (stmt in unit.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
            if (stmt.isThis || stmt.arguments.size != 2) continue
            val ownerCls = stmt.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val extendsLiquidBlock = (ownerCls.extendedTypes.any { it.nameAsString == "LiquidBlock" } &&
                (hasImport(unit, LIQUID_BLOCK_FQN) || unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.level.block" })) ||
                isClassSubtype(ownerCls, LIQUID_BLOCK_FQN, srcIdx)
            if (!extendsLiquidBlock) continue
            val arg0 = stmt.getArgument(0) as? MethodCallExpr ?: continue
            if (arg0.nameAsString != "get" || !arg0.arguments.isEmpty()) continue
            val supplierExpr = arg0.scope.orElse(null) ?: continue
            val resolvedSupplier = resolveRefTypeFqn(supplierExpr)
            val ctor = stmt.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
            val matchingParamType = if (supplierExpr is NameExpr) {
                ctor?.parameters?.firstOrNull { it.nameAsString == supplierExpr.nameAsString }?.typeAsString
            } else null
            val isSupplier = (resolvedSupplier != null && (
                resolvedSupplier == "java.util.function.Supplier" ||
                    resolvedSupplier.endsWith(".RegistryObject") ||
                    isSubtype(resolvedSupplier, "java.util.function.Supplier", srcIdx)
                )) || (matchingParamType != null && (
                matchingParamType.startsWith("Supplier<") || matchingParamType == "Supplier" ||
                    matchingParamType.startsWith("java.util.function.Supplier") ||
                    matchingParamType.startsWith("RegistryObject<") ||
                    matchingParamType.contains(".RegistryObject<")
                ))
            if (!isSupplier) continue
            stmt.setArgument(0, supplierExpr.clone())
            changes += Change(
                file, stmt.begin.map { it.line }.orElse(1),
                "Pass lazy fluid Supplier directly to LiquidBlock super(...) for 1.19.2 registry order",
                "super(${arg0}, ...)", "super(${supplierExpr}, ...)", Confidence.HIGH, RULE_BLOCK_PROPERTIES,
            )
            changed = true
        }

        // 3c. Exact 1.20.1 BlockBehaviour.Properties.of() -> 1.19.2 Properties.of(new Material(...))
        changed = rewriteBlockProperties(file, unit, sdkContext, project, primaryClass, changes, refusals, projectTypeIndex) || changed

        // 3c2. ForgeConfigSpec.Builder.defineListAllowEmpty(String key, defaultVal, validator)
        //      -> defineListAllowEmpty(java.util.List.of(key), () -> defaultVal, validator) (1.19.2 only has List<String>, Supplier<List>, Predicate)
        // 3c3. NbtUtils.readBlockState(level.holderLookup(Registry.BLOCK_REGISTRY), tag) -> NbtUtils.readBlockState(tag)
        val hasNbtUtilsImport = hasImport(unit, "net.minecraft.nbt.NbtUtils") ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.nbt" }
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "readBlockState" || call.arguments.size != 2) continue
            val scopeText = call.scope.orElse(null)?.toString() ?: continue
            val owned = (scopeText == "NbtUtils" && hasNbtUtilsImport) || scopeText == "net.minecraft.nbt.NbtUtils"
            if (!owned) continue
            val arg0 = call.getArgument(0) as? MethodCallExpr ?: continue
            if (arg0.nameAsString != "holderLookup" || arg0.arguments.size != 1) continue
            call.setArguments(NodeList(call.getArgument(1).clone()))
            changes += Change(
                file, call.begin.map { it.line }.orElse(1),
                "Lower 2-arg NbtUtils.readBlockState(holderLookup, tag) -> 1-arg NbtUtils.readBlockState(tag)",
                "NbtUtils.readBlockState(lookup, tag)", "NbtUtils.readBlockState(tag)",
                Confidence.HIGH, RULE_ENTITY_LEVEL,
            )
            changed = true
        }
        val hasConfigSpecOwner = hasImport(unit, "net.minecraftforge.common.ForgeConfigSpec") ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraftforge.common" }
        if (hasConfigSpecOwner) {
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "defineListAllowEmpty" || call.arguments.size != 3) continue
                val arg0 = call.getArgument(0)
                val isStringPath = arg0 is com.github.javaparser.ast.expr.StringLiteralExpr ||
                    resolveRefTypeFqn(arg0) == "java.lang.String"
                if (!isStringPath) continue
                val arg1 = call.getArgument(1)
                val defaultSupplier = if (arg1 is LambdaExpr || arg1 is MethodReferenceExpr ||
                    resolveRefTypeFqn(arg1) == "java.util.function.Supplier"
                ) {
                    arg1.clone()
                } else {
                    LambdaExpr(NodeList(), arg1.clone())
                }
                call.setArgument(0, MethodCallExpr(NameExpr("java.util.List"), "of", NodeList(arg0.clone())))
                call.setArgument(1, defaultSupplier)
                changes += Change(
                    file, call.begin.map { it.line }.orElse(1),
                    "Lower ForgeConfigSpec.Builder.defineListAllowEmpty(String, ...) -> (List.of(key), () -> default, validator)",
                    "defineListAllowEmpty(String, ...)", "defineListAllowEmpty(List.of(...), () -> ...)",
                    Confidence.HIGH, RULE_ENTITY_LEVEL,
                )
                changed = true
            }
        }

        // 3d. ClientboundSetEntityDataPacket(id, Objects.requireNonNullElse(entityData.packDirty(), List.of()))
        //     or ClientboundSetEntityDataPacket(id, entityData.packDirty()) -> (id, entityData, false)
        if (hasImport(unit, "net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket")) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java).toList()) {
                if (creation.type.nameAsString != "ClientboundSetEntityDataPacket" || creation.arguments.size != 2) continue
                val arg1 = creation.getArgument(1)
                val packCall = when {
                    arg1 is MethodCallExpr && arg1.nameAsString == "packDirty" && arg1.arguments.isEmpty() -> arg1
                    arg1 is MethodCallExpr && arg1.nameAsString == "requireNonNullElse" && arg1.arguments.size == 2 -> {
                        val inner = arg1.getArgument(0) as? MethodCallExpr
                        val fallback = arg1.getArgument(1) as? MethodCallExpr
                        if (inner?.nameAsString == "packDirty" && inner.arguments.isEmpty() &&
                            fallback?.nameAsString == "of" && fallback.arguments.isEmpty() &&
                            fallback.scope.orElse(null)?.toString() in setOf("List", "java.util.List", "Collections", "java.util.Collections")
                        ) inner else null
                    }
                    else -> null
                } ?: continue
                val dataExpr = packCall.scope.orElse(null) ?: continue
                creation.setArguments(NodeList(creation.getArgument(0).clone(), dataExpr.clone(), BooleanLiteralExpr(false)))
                changes += Change(file, creation.begin.map { it.line }.orElse(1),
                    "Lower ClientboundSetEntityDataPacket(id, packDirty()) -> (id, entityData, false)",
                    "ClientboundSetEntityDataPacket(id, packDirty)", "ClientboundSetEntityDataPacket(id, entityData, false)",
                    Confidence.HIGH, RULE_ENTITY_LEVEL)
                changed = true
            }
        }

        // 4. BuiltInRegistries.* -> Registry.* / BuiltinRegistries.* verified against 1.19.2 SDK
        run {
            val hasBuiltinImport = hasImport(unit, BUILTIN_REGISTRIES_1201)
            val fieldAccesses = unit.findAll(FieldAccessExpr::class.java).filter {
                val scopeText = it.scope.toString()
                (hasBuiltinImport && it.scope is NameExpr && scopeText == "BuiltInRegistries") ||
                    scopeText == BUILTIN_REGISTRIES_1201
            }
            val simpleRefs = fieldAccesses.filter { it.scope is NameExpr && it.scope.toString() == "BuiltInRegistries" }
            val brAnalysis = if (hasBuiltinImport) {
                Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = BUILTIN_REGISTRIES_1201,
                    hasExplicitImport = true, hasWildcardImport = false,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
            } else null
            if (hasBuiltinImport && brAnalysis != null && !brAnalysis.hasAmbiguity && !brAnalysis.hasMcRefs &&
                (brAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "BuiltInRegistries"))
            ) {
                val brImp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == BUILTIN_REGISTRIES_1201 }
                if (brImp != null) {
                    brImp.remove()
                    changes += Change(file, brImp.begin.map { it.line }.orElse(1),
                        "Remove unused 1.20.1 SDK import $BUILTIN_REGISTRIES_1201 (all references bind to project declarations)",
                        BUILTIN_REGISTRIES_1201, "(removed)", Confidence.HIGH, RULE_REGISTRY_OWNER)
                    changed = true
                }
            } else if (simpleRefs.isNotEmpty() && (brAnalysis?.hasAmbiguity == true || (brAnalysis == null && isShadowed(unit, "BuiltInRegistries")))) {
                val ambMsg = brAnalysis?.ambiguousNodes?.firstOrNull()?.second
                    ?: "BuiltInRegistries is shadowed by a project declaration; refusing owner rewrite"
                refusals += RuleRefusal(RULE_REGISTRY_OWNER, file, simpleRefs.first().begin.map { it.line }.orElse(1), ambMsg)
            } else {
                val registryPlan = Forge1201NameResolution.planTargetType(
                    file, unit, CORE_REGISTRY_1192, needExprPosition = true,
                    srcSimpleBeingReplaced = "BuiltInRegistries", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                val builtinDataPlan = Forge1201NameResolution.planTargetType(
                    file, unit, DATA_BUILTIN_1192, needExprPosition = true,
                    srcSimpleBeingReplaced = "BuiltInRegistries", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                var needsCoreRegistry = false
                var needsDataBuiltin = false
                var unresolved = false
                for (fa in fieldAccesses) {
                    val isFqn = fa.scope.toString() == BUILTIN_REGISTRIES_1201
                    val fieldName = fa.nameAsString
                    val targetField = VERIFIED_BUILTIN_REGISTRIES_RENAMES[fieldName] ?: fieldName
                    val inCore = dstIdx?.visibleField(CORE_REGISTRY_1192, targetField) != null
                    val inData = dstIdx?.visibleField(DATA_BUILTIN_1192, fieldName) != null
                    when {
                        inCore -> {
                            val targetRef = if (isFqn) CORE_REGISTRY_1192 else {
                                if (registryPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                                    unresolved = true
                                    refusals += RuleRefusal(RULE_REGISTRY_OWNER, file, fa.begin.map { it.line }.orElse(1),
                                        registryPlan.reason ?: "Registry is shadowed")
                                    continue
                                }
                                if (registryPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsCoreRegistry = true
                                registryPlan.refText
                            }
                            fa.setScope(Forge1201NameResolution.parseExprNode(targetRef))
                            if (targetField != fieldName) fa.setName(targetField)
                            changes += Change(file, fa.begin.map { it.line }.orElse(1),
                                "Map BuiltInRegistries.$fieldName -> $targetRef.$targetField",
                                "BuiltInRegistries.$fieldName", "$targetRef.$targetField", Confidence.HIGH, RULE_REGISTRY_OWNER)
                            changed = true
                        }
                        inData -> {
                            val targetRef = if (isFqn) DATA_BUILTIN_1192 else {
                                if (builtinDataPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                                    unresolved = true
                                    refusals += RuleRefusal(RULE_REGISTRY_OWNER, file, fa.begin.map { it.line }.orElse(1),
                                        builtinDataPlan.reason ?: "BuiltinRegistries is shadowed")
                                    continue
                                }
                                if (builtinDataPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsDataBuiltin = true
                                builtinDataPlan.refText
                            }
                            fa.setScope(Forge1201NameResolution.parseExprNode(targetRef))
                            changes += Change(file, fa.begin.map { it.line }.orElse(1),
                                "Map BuiltInRegistries.$fieldName -> $targetRef.$fieldName",
                                "BuiltInRegistries.$fieldName", "$targetRef.$fieldName", Confidence.HIGH, RULE_REGISTRY_OWNER)
                            changed = true
                        }
                        else -> {
                            unresolved = true
                            refusals += RuleRefusal(RULE_REGISTRY_OWNER, file, fa.begin.map { it.line }.orElse(1),
                                "BuiltInRegistries.$fieldName has no verified owner in Forge 1.19.2 SDK")
                        }
                    }
                }
                if (needsCoreRegistry) ensureImport(unit, CORE_REGISTRY_1192)
                if (needsDataBuiltin) ensureImport(unit, DATA_BUILTIN_1192)
                if (hasBuiltinImport && !unresolved && unit.findAll(NameExpr::class.java).none { it.nameAsString == "BuiltInRegistries" }) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == BUILTIN_REGISTRIES_1201 }.forEach { it.remove() }
                    changed = true
                }
            }
        }

        // 5. Registries.* -> Registry.*_REGISTRY verified against 1.19.2 SDK
        run {
            val hasRegistriesImport = hasImport(unit, REGISTRIES_1201)
            val fieldAccesses = unit.findAll(FieldAccessExpr::class.java).filter {
                val scopeText = it.scope.toString()
                (hasRegistriesImport && it.scope is NameExpr && scopeText == "Registries") ||
                    scopeText == REGISTRIES_1201
            }
            val simpleRefs = fieldAccesses.filter { it.scope is NameExpr && it.scope.toString() == "Registries" }
            val regAnalysis = if (hasRegistriesImport) {
                Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = REGISTRIES_1201,
                    hasExplicitImport = true, hasWildcardImport = false,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
            } else null
            if (hasRegistriesImport && regAnalysis != null && !regAnalysis.hasAmbiguity && !regAnalysis.hasMcRefs &&
                (regAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "Registries"))
            ) {
                val regImp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == REGISTRIES_1201 }
                if (regImp != null) {
                    regImp.remove()
                    changes += Change(file, regImp.begin.map { it.line }.orElse(1),
                        "Remove unused 1.20.1 SDK import $REGISTRIES_1201 (all references bind to project declarations)",
                        REGISTRIES_1201, "(removed)", Confidence.HIGH, RULE_REGISTRY_OWNER)
                    changed = true
                }
            } else if (simpleRefs.isNotEmpty() && (regAnalysis?.hasAmbiguity == true || (regAnalysis == null && isShadowed(unit, "Registries")))) {
                val ambMsg = regAnalysis?.ambiguousNodes?.firstOrNull()?.second
                    ?: "Registries is shadowed by a project declaration; refusing owner rewrite"
                refusals += RuleRefusal(RULE_REGISTRY_OWNER, file, simpleRefs.first().begin.map { it.line }.orElse(1), ambMsg)
            } else {
                val registryPlan = Forge1201NameResolution.planTargetType(
                    file, unit, CORE_REGISTRY_1192, needExprPosition = true,
                    srcSimpleBeingReplaced = "Registries", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                var needsCoreRegistry = false
                var unresolved = false
                for (fa in fieldAccesses) {
                    val isFqn = fa.scope.toString() == REGISTRIES_1201
                    val fieldName = fa.nameAsString
                    val candidateName = VERIFIED_REGISTRIES_RENAMES[fieldName] ?: "${fieldName}_REGISTRY"
                    if (dstIdx?.visibleField(CORE_REGISTRY_1192, candidateName) != null) {
                        val targetRef = if (isFqn) CORE_REGISTRY_1192 else {
                            if (registryPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                                unresolved = true
                                refusals += RuleRefusal(RULE_REGISTRY_OWNER, file, fa.begin.map { it.line }.orElse(1),
                                    registryPlan.reason ?: "Registry is shadowed")
                                continue
                            }
                            if (registryPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsCoreRegistry = true
                            registryPlan.refText
                        }
                        fa.setScope(Forge1201NameResolution.parseExprNode(targetRef))
                        fa.setName(candidateName)
                        changes += Change(file, fa.begin.map { it.line }.orElse(1),
                            "Map Registries.$fieldName -> $targetRef.$candidateName",
                            "Registries.$fieldName", "$targetRef.$candidateName", Confidence.HIGH, RULE_REGISTRY_OWNER)
                        changed = true
                    } else {
                        unresolved = true
                        refusals += RuleRefusal(RULE_REGISTRY_OWNER, file, fa.begin.map { it.line }.orElse(1),
                            "Registries.$fieldName has no verified constant in Forge 1.19.2 Registry")
                    }
                }
                if (needsCoreRegistry) ensureImport(unit, CORE_REGISTRY_1192)
                if (hasRegistriesImport && !unresolved && unit.findAll(NameExpr::class.java).none { it.nameAsString == "Registries" }) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == REGISTRIES_1201 }.forEach { it.remove() }
                    changed = true
                }
            }
        }

        // 6. RegisterParticleProvidersEvent.registerSpriteSet / registerSpecial -> register
        if (hasImport(unit, PARTICLE_EVENT_FQN)) {
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString !in setOf("registerSpriteSet", "registerSpecial") || call.arguments.size != 2) continue
                val scope = call.scope.orElse(null) ?: continue
                val ownerFqn = resolveRefTypeFqn(scope)
                if (ownerFqn != null && isSubtype(ownerFqn, PARTICLE_EVENT_FQN, srcIdx)) {
                    val oldName = call.nameAsString
                    call.setName("register")
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Rewrite RegisterParticleProvidersEvent.$oldName -> register",
                        oldName, "register", Confidence.HIGH, RULE_PARTICLE_REGISTER)
                    changed = true
                }
            }
        }

        // 6b. Dual-SDK-proven zero-arg BlockState material-backed predicates (932/932 vanilla parity)
        //     - isSolid()       -> getMaterial().isSolid()        (0/932 diffs)
        //     - liquid()        -> getMaterial().isLiquid()
        //     - blocksMotion()  -> getMaterial().blocksMotion()
        //     - ignitedByLava() -> getMaterial().isFlammable()
        //     - canBeReplaced() -> modporter$canBeReplaced(state) (guards 4/932 DoublePlant tall-flower diffs)
        var needsCanBeReplacedHelper = false
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (call.arguments.isNotEmpty()) continue
            val mName = call.nameAsString
            if (mName !in setOf("isSolid", "liquid", "blocksMotion", "ignitedByLava", "canBeReplaced")) continue
            val scope = call.scope.orElse(null) ?: continue
            val isBlockState = isExprSubtype(scope, BLOCK_STATE_FQN, srcIdx) ||
                isExprSubtype(scope, BLOCK_STATE_BASE_FQN, srcIdx)
            if (!isBlockState) continue
            val line = call.begin.map { it.line }.orElse(1)
            when (mName) {
                "isSolid", "liquid", "blocksMotion", "ignitedByLava" -> {
                    val matMethod = when (mName) {
                        "isSolid" -> "isSolid"
                        "liquid" -> "isLiquid"
                        "blocksMotion" -> "blocksMotion"
                        else -> "isFlammable"
                    }
                    val matCall = MethodCallExpr(scope.clone(), "getMaterial")
                    call.replace(MethodCallExpr(matCall, matMethod))
                    changes += Change(
                        file, line,
                        "Rewrite BlockState.$mName() -> getMaterial().$matMethod()",
                        "$mName()", "getMaterial().$matMethod()", Confidence.HIGH, RULE_BLOCKSTATE_MATERIAL,
                    )
                    changed = true
                }
                "canBeReplaced" -> {
                    if (primaryClass == null) {
                        refusals += RuleRefusal(
                            RULE_BLOCKSTATE_MATERIAL, file, line,
                            "BlockState.canBeReplaced() helper requires a top-level class",
                        )
                    } else {
                        call.replace(MethodCallExpr(null, CAN_BE_REPLACED_HELPER, NodeList(scope.clone())))
                        needsCanBeReplacedHelper = true
                        changes += Change(
                            file, line,
                            "Rewrite BlockState.canBeReplaced() -> tall-flower-guarded helper",
                            "canBeReplaced()", CAN_BE_REPLACED_HELPER, Confidence.HIGH, RULE_BLOCKSTATE_MATERIAL,
                        )
                        changed = true
                    }
                }
            }
        }
        if (needsCanBeReplacedHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == CAN_BE_REPLACED_HELPER }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(CAN_BE_REPLACED_HELPER_SOURCE.trimIndent()))
        }

        // 7. Recipe.assemble(container, registryAccess) -> assemble(container)
        //    Recipe.getResultItem(registryAccess) -> getResultItem()
        //    and @Override assemble / getResultItem parameter lowering when RegistryAccess is unused.
        fun isRegistryAccessArg(expr: Expression): Boolean =
            isExprSubtype(expr, REGISTRY_ACCESS_FQN, srcIdx) ||
                (expr is MethodCallExpr && expr.nameAsString == "registryAccess" && expr.arguments.isEmpty())
        for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
            val mName = call.nameAsString
            if (mName != "assemble" && mName != "getResultItem") continue
            val isRecipeReceiver = if (call.scope.isPresent) {
                isExprSubtype(call.scope.get(), RECIPE_FQN, srcIdx)
            } else {
                isEnclosingClassSubtype(call, RECIPE_FQN, srcIdx)
            }
            if (!isRecipeReceiver) continue
            if (mName == "assemble" && call.arguments.size == 2 && isRegistryAccessArg(call.getArgument(1))) {
                call.setArguments(NodeList(call.getArgument(0).clone()))
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Drop RegistryAccess from Recipe.assemble(container, registryAccess)",
                    "assemble(container, registryAccess)", "assemble(container)", Confidence.HIGH, RULE_RECIPE_SIGNATURE)
                changed = true
            } else if (mName == "getResultItem" && call.arguments.size == 1 && isRegistryAccessArg(call.getArgument(0))) {
                call.setArguments(NodeList())
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Drop RegistryAccess from Recipe.getResultItem(registryAccess)",
                    "getResultItem(registryAccess)", "getResultItem()", Confidence.HIGH, RULE_RECIPE_SIGNATURE)
                changed = true
            }
        }
        for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
            if (md.annotations.none { it.nameAsString == "Override" }) continue
            if (!isEnclosingClassSubtype(md, RECIPE_FQN, srcIdx)) continue
            val dropIdx = when {
                md.nameAsString == "assemble" && md.parameters.size == 2 && md.parameters[1].typeAsString.endsWith("RegistryAccess") -> 1
                md.nameAsString == "getResultItem" && md.parameters.size == 1 && md.parameters[0].typeAsString.endsWith("RegistryAccess") -> 0
                else -> continue
            }
            val paramName = md.parameters[dropIdx].nameAsString
            val body = md.body.orElse(null) ?: continue
            val paramUsed = body.findAll(NameExpr::class.java).any { it.nameAsString == paramName }
            if (paramUsed) {
                refusals += RuleRefusal(RULE_RECIPE_SIGNATURE, file, md.begin.map { it.line }.orElse(1),
                    "Recipe.${md.nameAsString} uses RegistryAccess parameter '$paramName'; cannot lower automatically")
            } else {
                md.parameters.removeAt(dropIdx)
                changes += Change(file, md.begin.map { it.line }.orElse(1),
                    "Lower @Override Recipe.${md.nameAsString} by removing unused RegistryAccess parameter",
                    "${md.nameAsString}(..., RegistryAccess)", md.nameAsString, Confidence.HIGH, RULE_RECIPE_SIGNATURE)
                changed = true
            }
        }

        // 7b. @Override BonemealableBlock.isValidBonemealTarget(LevelReader, ...) -> BlockGetter
        //     and @Override FlowingFluid.getNewLiquid(Level, ...) -> LevelReader
        var changedBonemealParam = false
        var changedFlowingParam = false
        val levelOnlyMutators = setOf("setBlock", "setBlockAndUpdate", "addFreshEntity", "playSound", "scheduleTick", "removeBlock", "destroyBlock", "broadcastEntityEvent")
        for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
            if (md.annotations.none { it.nameAsString == "Override" }) continue
            val ownerCls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (md.nameAsString == "isValidBonemealTarget" && md.parameters.size == 4 &&
                md.parameters[0].typeAsString.substringAfterLast('.') == "LevelReader" &&
                (ownerCls.implementedTypes.any { it.nameAsString == "BonemealableBlock" } ||
                    isClassSubtype(ownerCls, "net.minecraft.world.level.block.BonemealableBlock", srcIdx))
            ) {
                val p0Name = md.parameters[0].nameAsString
                val body = md.body.orElse(null)
                val safeUse = body == null || body.findAll(MethodCallExpr::class.java).all { mc ->
                    mc.scope.orElse(null)?.toString() != p0Name || mc.nameAsString in setOf("getBlockState", "getFluidState", "getBlockEntity")
                }
                if (safeUse) {
                    md.parameters[0].setType("BlockGetter")
                    changedBonemealParam = true
                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                        "Lower BonemealableBlock.isValidBonemealTarget(LevelReader, ...) -> BlockGetter",
                        "LevelReader", "BlockGetter", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
            } else if (md.nameAsString == "getNewLiquid" && md.parameters.size == 3 &&
                md.parameters[0].typeAsString.substringAfterLast('.') == "Level" &&
                (ownerCls.extendedTypes.any { it.nameAsString in setOf("FlowingFluid", "ForgeFlowingFluid") } ||
                    isClassSubtype(ownerCls, "net.minecraft.world.level.material.FlowingFluid", srcIdx))
            ) {
                val p0Name = md.parameters[0].nameAsString
                val body = md.body.orElse(null)
                val hasMutator = body != null && body.findAll(MethodCallExpr::class.java).any { mc ->
                    mc.scope.orElse(null)?.toString() == p0Name && mc.nameAsString in levelOnlyMutators
                }
                if (!hasMutator) {
                    md.parameters[0].setType("LevelReader")
                    changedFlowingParam = true
                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                        "Lower FlowingFluid.getNewLiquid(Level, ...) -> LevelReader",
                        "Level", "LevelReader", Confidence.HIGH, RULE_ENTITY_LEVEL)
                    changed = true
                }
            }
        }
        if (changedBonemealParam) {
            ensureImport(unit, "net.minecraft.world.level.BlockGetter")
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "LevelReader" } &&
                unit.findAll(NameExpr::class.java).none { it.nameAsString == "LevelReader" }
            ) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.level.LevelReader" }.forEach { it.remove() }
            }
        }
        if (changedFlowingParam) {
            ensureImport(unit, "net.minecraft.world.level.LevelReader")
        }

        if (!changed) return RewriteOutcome(refusals = refusals)
        return RewriteOutcome(updatedSource = unit.toString(), changes = changes, refusals = refusals)
    }

    private fun rewriteBlockProperties(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext,
        project: Path?,
        primaryClass: ClassOrInterfaceDeclaration?,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): Boolean {
        val hasBlockPropsContext = hasImport(unit, "net.minecraft.world.level.block.state.BlockBehaviour") ||
            hasImport(unit, "net.minecraft.world.level.block.state.BlockBehaviour.Properties") ||
            hasImport(unit, "net.minecraft.world.level.block.Block") ||
            hasImport(unit, "net.minecraft.world.level.block.Block.Properties") ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString in setOf("net.minecraft.world.level.block", "net.minecraft.world.level.block.state") } ||
            unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
                cls.extendedTypes.any { it.nameAsString in setOf("Block", "BlockBehaviour") } ||
                    isClassSubtype(cls, "net.minecraft.world.level.block.state.BlockBehaviour", sdkContext.sourceIndex)
            }
        if (!hasBlockPropsContext) return false

        var changed = false
        var needsMaterial = false
        var needsPushReaction = false
        var needsMaterialColor = false
        var needsMapColorHelper = false
        var needsForceSolidHelper = false
        var strippedInstrument = false
        val materialPlan = Forge1201NameResolution.planTargetType(
            file, unit, MATERIAL_1192, needExprPosition = true, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val materialColorPlan = Forge1201NameResolution.planTargetType(
            file, unit, MATERIAL_COLOR_1192, needExprPosition = true, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val pushReactionPlan = Forge1201NameResolution.planTargetType(
            file, unit, PUSH_REACTION_FQN, needExprPosition = true, sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
        )
        val handledMapColors = mutableSetOf<MethodCallExpr>()
        val handledForceSolid = mutableSetOf<MethodCallExpr>()
        val hasInstrumentOwner = hasImport(unit, NOTE_BLOCK_INSTRUMENT_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.level.block.state.properties" }

        for (ofCall in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (ofCall.nameAsString != "of" || !ofCall.arguments.isEmpty()) continue
            val scopeText = ofCall.scope.orElse(null)?.toString() ?: continue
            val looksLikeProps = scopeText == "Properties" || scopeText.endsWith(".Properties")
            if (!looksLikeProps) continue
            val line = ofCall.begin.map { it.line }.orElse(1)

            val chain = mutableListOf<MethodCallExpr>()
            var cur: com.github.javaparser.ast.Node? = ofCall.parentNode.orElse(null)
            var prev: com.github.javaparser.ast.Node = ofCall
            while (cur is MethodCallExpr && cur.scope.orElse(null) === prev) {
                chain += cur
                prev = cur
                cur = cur.parentNode.orElse(null)
            }

            var liquid = false
            var solid = true
            var explicitForceSolidOn = false
            var blocksMotion = true
            var solidBlocking = true
            var flammable = false
            var replaceable = false
            var pushReactionExpr: Expression? = null
            var mapColorArg: Expression? = null
            val instrumentCalls = mutableListOf<MethodCallExpr>()
            val toStrip = mutableListOf<MethodCallExpr>()

            for (mc in chain) {
                when (mc.nameAsString) {
                    "liquid" -> if (mc.arguments.isEmpty()) { liquid = true; toStrip += mc }
                    "replaceable" -> if (mc.arguments.isEmpty()) { replaceable = true; toStrip += mc }
                    "ignitedByLava" -> if (mc.arguments.isEmpty()) { flammable = true; toStrip += mc }
                    "forceSolidOn" -> if (mc.arguments.isEmpty()) { solid = true; explicitForceSolidOn = true; toStrip += mc; handledForceSolid += mc }
                    "forceSolidOff" -> if (mc.arguments.isEmpty()) { solid = false; toStrip += mc; handledForceSolid += mc }
                    "pushReaction" -> if (mc.arguments.size == 1) { pushReactionExpr = mc.getArgument(0).clone(); toStrip += mc }
                    "mapColor" -> if (mc.arguments.size == 1) { mapColorArg = mc.getArgument(0).clone(); toStrip += mc; handledMapColors += mc }
                    "instrument" -> instrumentCalls += mc
                    "noCollission" -> if (mc.arguments.isEmpty()) { blocksMotion = false; if (!explicitForceSolidOn) solid = false }
                    "noOcclusion" -> if (mc.arguments.isEmpty()) { solidBlocking = false }
                }
            }

            val isNormalPushReaction = pushReactionExpr == null ||
                (pushReactionExpr is FieldAccessExpr && pushReactionExpr.nameAsString == "NORMAL")
            var instrumentMaterialSingleton: String? = null
            if (instrumentCalls.isNotEmpty()) {
                val instCall = instrumentCalls.singleOrNull()
                val instArg = instCall?.takeIf { it.arguments.size == 1 }?.getArgument(0) as? FieldAccessExpr
                val instScope = instArg?.scope?.toString()
                val instOwned = instArg != null && !isShadowed(unit, "NoteBlockInstrument") &&
                    ((hasInstrumentOwner && instArg.scope is NameExpr && instScope == "NoteBlockInstrument") ||
                        instScope == NOTE_BLOCK_INSTRUMENT_FQN)
                val instName = if (instOwned) instArg?.nameAsString else null
                val matched = when (instName) {
                    "HARP" -> "" // empty string signals exact `new Material(...)` (guaranteed HARP in 1.19.2 byState)
                    "HAT" -> if (!liquid && solid && blocksMotion && !solidBlocking && !flammable && !replaceable && isNormalPushReaction) "GLASS" else null
                    "BASEDRUM" -> if (!liquid && solid && blocksMotion && !flammable && !replaceable && isNormalPushReaction) "STONE" else null
                    "SNARE" -> if (!liquid && solid && blocksMotion && solidBlocking && !flammable && !replaceable && isNormalPushReaction) "SAND" else null
                    "BASS" -> if (!liquid && solid && blocksMotion && solidBlocking && !replaceable && isNormalPushReaction) {
                        if (flammable) "WOOD" else "NETHER_WOOD"
                    } else null
                    else -> null
                }
                if (matched == null || instCall == null) {
                    refusals += RuleRefusal(
                        RULE_BLOCK_PROPERTIES,
                        file,
                        line,
                        "BlockBehaviour.Properties.instrument(...) has no 1.19.2 NoteBlockInstrument equivalent",
                    )
                    continue
                }
                if (matched.isNotEmpty()) {
                    instrumentMaterialSingleton = matched
                }
                toStrip += instCall
                strippedInstrument = true
            }

            val isColorField = mapColorArg is FieldAccessExpr &&
                (mapColorArg.scope.toString() == "MapColor" || mapColorArg.scope.toString() == "MaterialColor" ||
                    mapColorArg.scope.toString() == MAP_COLOR_1201 || mapColorArg.scope.toString() == MATERIAL_COLOR_1192)
            val isColorType = mapColorArg != null && !isColorField && runCatching {
                val fqn = resolveRefTypeFqn(mapColorArg)
                fqn == MAP_COLOR_1201 || fqn == MATERIAL_COLOR_1192
            }.getOrDefault(false)

            val newOfArgs = NodeList<Expression>()
            if (materialPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line, materialPlan.reason ?: "Material is shadowed")
                continue
            }
            if (instrumentMaterialSingleton != null) {
                val matScope = Forge1201NameResolution.parseExprNode(materialPlan.refText)
                newOfArgs.add(FieldAccessExpr(matScope, instrumentMaterialSingleton))
                when {
                    isColorField -> {
                        if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                            refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line, materialColorPlan.reason ?: "MaterialColor is shadowed")
                            continue
                        }
                        val fa = mapColorArg as FieldAccessExpr
                        newOfArgs.add(FieldAccessExpr(Forge1201NameResolution.parseExprNode(materialColorPlan.refText), fa.nameAsString))
                        if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsMaterialColor = true
                    }
                    mapColorArg != null -> {
                        newOfArgs.add(mapColorArg)
                    }
                    instrumentMaterialSingleton != "GLASS" -> {
                        if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                            refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line, materialColorPlan.reason ?: "MaterialColor is shadowed")
                            continue
                        }
                        newOfArgs.add(FieldAccessExpr(Forge1201NameResolution.parseExprNode(materialColorPlan.refText), "NONE"))
                        if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsMaterialColor = true
                    }
                }
            } else {
                val matColorExpr: Expression
                val extraOfArg: Expression?
                if (isColorField) {
                    if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                        refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line, materialColorPlan.reason ?: "MaterialColor is shadowed")
                        continue
                    }
                    val fa = mapColorArg as FieldAccessExpr
                    matColorExpr = FieldAccessExpr(Forge1201NameResolution.parseExprNode(materialColorPlan.refText), fa.nameAsString)
                    extraOfArg = null
                    if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsMaterialColor = true
                } else if (isColorType && mapColorArg != null) {
                    matColorExpr = mapColorArg
                    extraOfArg = null
                } else if (mapColorArg != null) {
                    if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                        refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line, materialColorPlan.reason ?: "MaterialColor is shadowed")
                        continue
                    }
                    matColorExpr = FieldAccessExpr(Forge1201NameResolution.parseExprNode(materialColorPlan.refText), "NONE")
                    extraOfArg = mapColorArg
                    if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsMaterialColor = true
                } else {
                    if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                        refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line, materialColorPlan.reason ?: "MaterialColor is shadowed")
                        continue
                    }
                    matColorExpr = FieldAccessExpr(Forge1201NameResolution.parseExprNode(materialColorPlan.refText), "NONE")
                    extraOfArg = null
                    if (materialColorPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsMaterialColor = true
                }

                val prExpr: Expression
                if (pushReactionExpr != null) {
                    prExpr = pushReactionExpr
                } else {
                    if (pushReactionPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                        refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line, pushReactionPlan.reason ?: "PushReaction is shadowed")
                        continue
                    }
                    if (pushReactionPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsPushReaction = true
                    prExpr = FieldAccessExpr(Forge1201NameResolution.parseExprNode(pushReactionPlan.refText), "NORMAL")
                }

                val materialCreation = ObjectCreationExpr(
                    null,
                    Forge1201NameResolution.parseTypeNode(materialPlan.refText),
                    NodeList(
                        matColorExpr,
                        BooleanLiteralExpr(liquid),
                        BooleanLiteralExpr(solid),
                        BooleanLiteralExpr(blocksMotion),
                        BooleanLiteralExpr(solidBlocking),
                        BooleanLiteralExpr(flammable),
                        BooleanLiteralExpr(replaceable),
                        prExpr,
                    ),
                )
                newOfArgs.add(materialCreation)
                if (extraOfArg != null) newOfArgs.add(extraOfArg)
            }
            ofCall.setArguments(newOfArgs)

            for (strip in toStrip) {
                val s = strip.scope.orElse(null) ?: continue
                strip.removeScope()
                strip.replace(s)
            }

            if (materialPlan.mode == Forge1201NameResolution.TargetRefMode.USE_SIMPLE) needsMaterial = true
            val targetDesc = if (instrumentMaterialSingleton != null) "Properties.of(Material.$instrumentMaterialSingleton)" else "Properties.of(new Material(...))"
            changes += Change(file, line,
                "Lower BlockBehaviour.Properties.of() -> exact 1.19.2 $targetDesc",
                "Properties.of()", targetDesc, Confidence.HIGH, RULE_BLOCK_PROPERTIES)
            changed = true
        }

        if (strippedInstrument) {
            val stillUsesInstrument = unit.findAll(NameExpr::class.java).any { it.nameAsString == "NoteBlockInstrument" } ||
                unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "NoteBlockInstrument" }
            if (!stillUsesInstrument) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == NOTE_BLOCK_INSTRUMENT_FQN }.forEach { it.remove() }
            }
        }

        val propVarNames = buildSet {
            for (p in unit.findAll(Parameter::class.java)) {
                val t = p.typeAsString.substringAfterLast('.')
                if (t == "Properties") add(p.nameAsString)
            }
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                val t = v.typeAsString.substringAfterLast('.')
                if (t == "Properties") add(v.nameAsString)
            }
        }
        for (mc in unit.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "mapColor" || mc.arguments.size != 1 || mc in handledMapColors) continue
            val scope = mc.scope.orElse(null) ?: continue
            val looksLikeProps = "Properties" in scope.toString() ||
                (scope is NameExpr && scope.nameAsString in propVarNames) ||
                isExprSubtype(scope, "net.minecraft.world.level.block.state.BlockBehaviour\$Properties", null)
            if (!looksLikeProps) continue
            val arg = mc.getArgument(0)
            val line = mc.begin.map { it.line }.orElse(1)
            val isColor = (arg is FieldAccessExpr &&
                (arg.scope.toString() == "MapColor" || arg.scope.toString() == "MaterialColor" ||
                    arg.scope.toString() == MAP_COLOR_1201 || arg.scope.toString() == MATERIAL_COLOR_1192)) ||
                runCatching {
                    val fqn = resolveRefTypeFqn(arg)
                    fqn == MAP_COLOR_1201 || fqn == MATERIAL_COLOR_1192
                }.getOrDefault(false)
            val isDyeColor = (arg is FieldAccessExpr &&
                (arg.scope.toString() == "DyeColor" || arg.scope.toString() == DYE_COLOR_FQN)) ||
                runCatching { resolveRefTypeFqn(arg) == DYE_COLOR_FQN }.getOrDefault(false)
            val isColorFn = arg is LambdaExpr || arg is MethodReferenceExpr ||
                runCatching { resolveRefTypeFqn(arg) == "java.util.function.Function" }.getOrDefault(false)
            when {
                isColor -> {
                    mc.setName("color")
                    changes += Change(file, line,
                        "Rewrite BlockBehaviour.Properties.mapColor -> color", "mapColor", "color", Confidence.HIGH, RULE_BLOCK_PROPERTIES)
                    changed = true
                }
                isDyeColor -> {
                    mc.setName("color")
                    mc.setArgument(0, MethodCallExpr(arg.clone(), "getMaterialColor"))
                    changes += Change(file, line,
                        "Rewrite BlockBehaviour.Properties.mapColor(DyeColor) -> color(dye.getMaterialColor())",
                        "mapColor(DyeColor)", "color(DyeColor.getMaterialColor())", Confidence.HIGH, RULE_BLOCK_PROPERTIES)
                    changed = true
                }
                isColorFn && primaryClass != null -> {
                    if (project != null) {
                        sdkContext.recordAtEntry(project, PROPERTIES_MATERIAL_COLOR_AT)
                    }
                    mc.replace(MethodCallExpr(null, MAP_COLOR_HELPER, NodeList(scope.clone(), arg.clone())))
                    needsMapColorHelper = true
                    changes += Change(file, line,
                        "Lower standalone BlockBehaviour.Properties.mapColor(Function) -> AT-backed helper",
                        "mapColor(Function)", MAP_COLOR_HELPER, Confidence.HIGH, RULE_BLOCK_PROPERTIES)
                    changed = true
                }
                else -> {
                    refusals += RuleRefusal(RULE_BLOCK_PROPERTIES, file, line,
                        "BlockBehaviour.Properties.mapColor(...) argument is not a MaterialColor on Forge 1.19.2")
                }
            }
        }

        for (mc in unit.findAll(MethodCallExpr::class.java).toList()) {
            val nm = mc.nameAsString
            if (nm !in setOf("forceSolidOn", "forceSolidOff") || !mc.arguments.isEmpty() || mc in handledForceSolid) continue
            val scope = mc.scope.orElse(null) ?: continue
            val looksLikeProps = "Properties" in scope.toString() ||
                (scope is NameExpr && scope.nameAsString in propVarNames) ||
                isExprSubtype(scope, "net.minecraft.world.level.block.state.BlockBehaviour\$Properties", null)
            if (!looksLikeProps || primaryClass == null) continue
            if (project != null) {
                sdkContext.recordAtEntry(project, PROPERTIES_MATERIAL_AT)
            }
            val solidBool = BooleanLiteralExpr(nm == "forceSolidOn")
            mc.replace(MethodCallExpr(null, FORCE_SOLID_HELPER, NodeList(scope.clone(), solidBool)))
            needsForceSolidHelper = true
            changes += Change(
                file, mc.begin.map { it.line }.orElse(1),
                "Lower standalone BlockBehaviour.Properties.$nm() -> AT-backed Material copy helper",
                "$nm()", "$FORCE_SOLID_HELPER(props, $solidBool)", Confidence.HIGH, RULE_BLOCK_PROPERTIES,
            )
            changed = true
        }

        if (needsForceSolidHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == FORCE_SOLID_HELPER }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(FORCE_SOLID_HELPER_SOURCE.trimIndent()))
        }
        if (needsMapColorHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == MAP_COLOR_HELPER }) {
            primaryClass.addMember(com.github.javaparser.StaticJavaParser.parseMethodDeclaration(MAP_COLOR_HELPER_SOURCE.trimIndent()))
        }
        if (needsMaterial) ensureImport(unit, MATERIAL_1192)
        if (needsPushReaction) ensureImport(unit, PUSH_REACTION_FQN)
        if (needsMaterialColor) ensureImport(unit, MATERIAL_COLOR_1192)
        return changed
    }
}
