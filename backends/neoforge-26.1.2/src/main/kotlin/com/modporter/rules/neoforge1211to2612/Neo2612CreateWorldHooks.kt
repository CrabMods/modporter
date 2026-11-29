package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver

/** World-bound hooks of the exact Create input that moved to native 26.1.2 signatures. */
internal class Neo2612CreateWorldHooks(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()
        actions += Neo2612CreateVirtualWorlds.plan(unit, owner)
        val calls = unit.findAll(MethodCallExpr::class.java)
        val debugImport = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == DEBUG }
        if (debugImport != null) {
            val statements = calls.filter {
                it.scope.orElse(null)?.toString() == "DebugPackets" && it.nameAsString in EMPTY_DEBUG_CALLS
            }.map { call ->
                val method = Neo2612Resolution.method(call, types)
                val statement = call.parentNode.orElse(null) as? ExpressionStmt
                require(method.declaringType().qualifiedName == DEBUG && method.isStatic && call.arguments.size == 2 &&
                    call.arguments.all(::localRead) && statement?.parentNode?.orElse(null) is BlockStmt) {
                    "Create debug notification has an unproven evaluation: $call"
                }
                requireNotNull(statement)
            }
            if (statements.isNotEmpty()) actions += {
                statements.forEach { check(it.remove()) }
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "DebugPackets" }) debugImport.remove()
            }
        }
        when (owner.nameAsString) {
            "ContraptionMatrices" -> {
                val clear = owner.getMethodsByName("clearStack").single().findAll(MethodCallExpr::class.java).single {
                    it.nameAsString == "clear" && it.scope.orElse(null)?.toString() == "ms" && it.arguments.isEmpty()
                }
                require(clear.resolve().declaringType().qualifiedName == "com.mojang.blaze3d.vertex.PoseStack")
                actions += { clear.setName("isEmpty") }
            }
            "AllSoundEvents" -> {
                val location = calls.single { it.nameAsString == "getLocation" && it.scope.orElse(null)?.toString() == "event.event().get()" }
                require(Neo2612Resolution.method(location, types).declaringType().qualifiedName == "net.minecraft.sounds.SoundEvent")
                actions += { location.setName("location") }
            }
            "CuckooClockBlockEntity" -> {
                val event = owner.findAll(FieldAccessExpr::class.java).single {
                    it.nameAsString == "PIG_AMBIENT" && it.scope.toString() == "SoundEvents"
                }
                val play = event.parentNode.orElseThrow() as MethodCallExpr
                require(play.nameAsString == "playSound" && play.getArgument(0) === event)
                actions += {
                    play.setArgument(0, StaticJavaParser.parseExpression(
                        "SoundEvents.PIG_SOUNDS.get(net.minecraft.world.entity.animal.pig.PigSoundVariants.SoundSet.CLASSIC)" +
                            ".adultSounds().ambientSound().value()"))
                }
            }
            "ItemRequirement" -> {
                val equipment = calls.single { it.nameAsString == "getAllSlots" && it.scope.orElse(null)?.toString() == "armorStand" }
                require(equipment.arguments.isEmpty())
                actions += {
                    val slots = listOf("MAINHAND", "OFFHAND", "FEET", "LEGS", "CHEST", "HEAD")
                        .joinToString(", ") { "net.minecraft.world.entity.EquipmentSlot.$it" }
                    check(equipment.replace(StaticJavaParser.parseExpression(
                        "java.util.stream.Stream.of($slots).map(armorStand::getItemBySlot)")))
                }
            }
            "NoGravMagicalDohickyItem" -> {
                val flash = owner.findAll(FieldAccessExpr::class.java).single {
                    it.nameAsString == "FLASH" && it.scope.toString() == "ParticleTypes"
                }
                val spawn = flash.parentNode.orElseThrow() as MethodCallExpr
                require(spawn.nameAsString == "addParticle" && spawn.getArgument(0) === flash)
                actions += {
                    spawn.setArgument(0, StaticJavaParser.parseExpression(
                        "net.minecraft.core.particles.ColorParticleOption.create(ParticleTypes.FLASH, 0xFFFFFFFF)"))
                }
            }
            "ShadowSteelItem" -> {
                val drop = owner.getMethodsByName("onCreated").single().findAll(FieldAccessExpr::class.java).single {
                    it.nameAsString == "fallDistance" && it.scope.toString() == "entity"
                }
                require(drop.resolve().asField().type.describe() == "float")
                actions += { check(drop.replace(StaticJavaParser.parseExpression("((float) entity.fallDistance)"))) }
            }
            "BlockHelper" -> {
                val section = owner.getMethodsByName("placeRailWithoutUpdate").single().findAll(ObjectCreationExpr::class.java)
                    .single { it.type.nameAsString == "LevelChunkSection" }
                require(section.arguments.single().toString() == "world.registryAccess().registryOrThrow(Registries.BIOME)")
                actions += {
                    section.setArgument(0, StaticJavaParser.parseExpression(
                        "net.minecraft.world.level.chunk.PalettedContainerFactory.create(world.registryAccess())"))
                }
            }
            "StationPeripheral" -> {
                val listTypes = owner.getMethodsByName("fromNBTTag").single().findAll(ClassOrInterfaceType::class.java)
                    .filter { it.nameAsString == "CollectionTag" }
                require(listTypes.size == 2 && listTypes.all { it.toString() == "CollectionTag<?>" })
                actions += { listTypes.forEach { check(it.replace(StaticJavaParser.parseClassOrInterfaceType("CollectionTag"))) } }
            }
            "DynamicTree" -> {
                val entries = owner.findAll(FieldAccessExpr::class.java).filter {
                    it.scope.toString() == "stackPos" && it.nameAsString in setOf("pos", "stack")
                }
                require(entries.map { it.nameAsString }.toSet() == setOf("pos", "stack") && entries.size == 2)
                actions += { entries.forEach { check(it.replace(MethodCallExpr(it.scope.clone(), it.nameAsString))) } }
            }
            "CardboardArmorHandler" -> {
                val anger = owner.findAll(VariableDeclarator::class.java).single {
                    it.nameAsString == "uuid" && it.initializer.orElse(null)?.toString() == "nMob.getPersistentAngerTarget()"
                }
                val block = anger.findAncestor(BlockStmt::class.java).orElseThrow()
                val target = block.findAll(MethodCallExpr::class.java).single { it.toString() == "sl.getEntity(uuid)" }
                val guard = block.findAll(NameExpr::class.java).single {
                    it.nameAsString == "uuid" && it.parentNode.orElse(null)?.toString() == "uuid != null"
                }
                require(anger.typeAsString == "UUID")
                actions += {
                    anger.setType("net.minecraft.world.entity.EntityReference<LivingEntity>").setName("angerTarget")
                    guard.setName("angerTarget")
                    target.setArgument(0, StaticJavaParser.parseExpression("angerTarget.getUUID()"))
                    unit.imports.removeIf { it.nameAsString == "java.util.UUID" }
                }
            }
            "ClientEvents" -> {
                val anchor = owner.findAll(FieldAccessExpr::class.java).single {
                    it.toString() == "VanillaGuiLayers.EXPERIENCE_BAR"
                }
                val register = anchor.parentNode.orElseThrow() as MethodCallExpr
                require(register.nameAsString == "registerAbove" && register.getArgument(0) === anchor &&
                    register.getArgument(2).toString() == "TrainHUD.OVERLAY")
                // The contextual bar now extracts the experience progress layer.
                actions += { anchor.setName("CONTEXTUAL_INFO_BAR") }
            }
            "DivingHelmetItem" -> {
                val level = owner.getMethodsByName("getEnchantmentLevel").single()
                val stack = level.getParameter(0)
                require(stack.type.resolve().describe() == "net.minecraft.world.item.ItemStack")
                actions += { stack.setType("net.minecraft.world.item.ItemInstance") }
            }
            "ColorAttribute" -> {
                val starType = "net.minecraft.world.item.FireworkStarItem"
                val star = owner.findAll(InstanceOfExpr::class.java).single { it.type.resolve().describe() == starType }
                require(star.expression.toString() == "stack.getItem()")
                actions += {
                    check(star.replace(StaticJavaParser.parseExpression("stack.getItem() == net.minecraft.world.item.Items.FIREWORK_STAR")))
                    unit.imports.removeIf { it.nameAsString == starType }
                }
            }
            "PaletteBlockPartial" -> {
                val factory = owner.getMethodsByName("create").single().findAll(MethodCallExpr::class.java).single {
                    it.nameAsString == "createBlock" && it.arguments.map(Any::toString) == listOf("block")
                }
                val variants = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>()
                    .filter { it.nameAsString in setOf("Stairs", "Slab", "Wall") }
                require(variants.size == 3)
                val constructors = variants.map { it.getMethodsByName("createBlock").single() }
                val signature = owner.getMethodsByName("createBlock").single()
                require(signature.isAbstract && (constructors + signature).all {
                    it.parameters.singleOrNull()?.typeAsString == "Supplier<? extends Block>"
                })
                fun copy(method: MethodDeclaration) = method.findAll(MethodCallExpr::class.java).single {
                    it.nameAsString == "ofFullCopy" && it.arguments.map(Any::toString) == listOf("block.get()")
                }
                constructors.forEach { copy(it) }
                actions += {
                    factory.addArgument(StaticJavaParser.parseExpression(
                        "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BLOCK, Create.asResource(blockName))"))
                    (constructors + signature).forEach { it.addParameter("net.minecraft.resources.ResourceKey<Block>", "modporterBlockId") }
                    // The source registrations give each variant its own ID and loot table. The copied target
                    // properties may already contain the base block's explicit loot key from Registrate.
                    for (method in constructors) {
                        val properties = copy(method)
                        val identified = MethodCallExpr(properties.clone(), "setId").addArgument("modporterBlockId")
                        val loot = MethodCallExpr(identified, "overrideLootTable").addArgument(StaticJavaParser.parseExpression<MethodCallExpr>(
                            "java.util.Optional.of(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LOOT_TABLE, " +
                                "modporterBlockId.identifier().withPrefix(\"blocks/\")))"
                        ))
                        check(properties.replace(loot))
                    }
                }
            }
            "AnalogLeverBlock" -> {
                val call = owner.getMethodsByName("getShape").single().findAll(MethodCallExpr::class.java).single {
                    it.nameAsString == "modporter\$invokeGetShape"
                }
                require(call.arguments.map(Any::toString) == listOf("state", "worldIn", "pos", "context"))
                // The native lever's cached shapes require its own state; the shape ignores POWERED.
                actions += { call.setArgument(0, StaticJavaParser.parseExpression(
                    "Blocks.LEVER.defaultBlockState().setValue(FACE, state.getValue(FACE)).setValue(FACING, state.getValue(FACING))")) }
            }
            "CameraMixin" -> {
                val callback = owner.getMethodsByName("create\$modifyCameraOffset").single()
                val inject = callback.getAnnotationByName("ModifyArg").orElseThrow().asNormalAnnotationExpr()
                val method = inject.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr()
                val at = inject.pairs.single { it.nameAsString == "at" }.value.asNormalAnnotationExpr()
                require(method.asString() == "setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V" &&
                    at.pairs.single { it.nameAsString == "target" }.value.asStringLiteralExpr().asString() ==
                        "Lnet/minecraft/client/Camera;getMaxZoom(F)F")
                // The detached camera still clips the modified zoom, now in alignWithEntity.
                actions += { method.setValue("alignWithEntity(F)V") }
            }
            "GameRendererMixin" -> {
                val mixin = owner.getAnnotationByName("Mixin").orElseThrow().asSingleMemberAnnotationExpr()
                val target = mixin.memberValue.asClassExpr()
                val callback = owner.getMethodsByName("create\$bigShapePick").single()
                val inject = callback.getAnnotationByName("Inject").orElseThrow().asNormalAnnotationExpr()
                require(target.typeAsString == "GameRenderer" &&
                    inject.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr().asString() == "pick(F)V" &&
                    inject.pairs.single { it.nameAsString == "at" }.value.toString() == "@At(\"TAIL\")")
                // Minecraft now owns the pick update used by both rendering and the client tick.
                actions += {
                    check(target.replace(StaticJavaParser.parseExpression<ClassExpr>("net.minecraft.client.Minecraft.class")))
                    unit.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.GameRenderer" }
                }
            }
            "SchematicHandler" -> {
                val constructor = owner.constructors.single()
                val assignment = constructor.findAll(AssignExpr::class.java).single {
                    it.target.toString() == "selectionScreen"
                }
                val initial = assignment.value.asObjectCreationExpr()
                require(initial.type.nameAsString == "ToolSelectionScreen" &&
                    initial.arguments.map(Any::toString) == listOf("ImmutableList.of(ToolType.DEPLOY)", "this::equip"))
                val references = owner.findAll(NameExpr::class.java).filter { it.nameAsString == "selectionScreen" }
                val reads = references.filter { reference ->
                    (reference.parentNode.orElse(null) as? AssignExpr)?.target !== reference
                }
                require(references.size == 14 && reads.size == 10)
                val statement = assignment.parentNode.orElseThrow() as ExpressionStmt
                val lazy = StaticJavaParser.parseMethodDeclaration("""
                    private ToolSelectionScreen modporterToolSelectionScreen() {
                        if (selectionScreen == null) {
                            selectionScreen = $initial;
                        }
                        return selectionScreen;
                    }
                """.trimIndent())
                actions += {
                    check(statement.remove())
                    reads.forEach { check(it.replace(MethodCallExpr("modporterToolSelectionScreen"))) }
                    owner.addMember(lazy)
                }
            }
            "SmithingMenuMixin" -> {
                val callback = owner.getMethodsByName("create\$preventUnbreakingOnBacktanks").single()
                val inject = callback.getAnnotationByName("ModifyExpressionValue").orElseThrow().asNormalAnnotationExpr()
                val method = inject.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr()
                val at = inject.pairs.single { it.nameAsString == "at" }.value.asNormalAnnotationExpr()
                val target = at.pairs.single { it.nameAsString == "target" }.value.asStringLiteralExpr()
                val old = "Lnet/minecraft/world/item/crafting/SmithingRecipe;assemble(Lnet/minecraft/world/item/crafting/RecipeInput;" +
                    "Lnet/minecraft/core/HolderLookup\$Provider;)Lnet/minecraft/world/item/ItemStack;"
                require(method.asString() == "createResult" && target.asString() == old && callback.typeAsString == "ItemStack")
                // The recipe-present branch still filters the assembled stack before publishing the result slot.
                actions += {
                    method.setValue("lambda\$createResult\$0(Lnet/minecraft/world/item/crafting/SmithingRecipeInput;" +
                        "Lnet/minecraft/world/item/crafting/RecipeHolder;)V")
                    target.setValue(old.replace("Lnet/minecraft/core/HolderLookup\$Provider;", ""))
                }
            }
            "LootingEnchantFunctionMixin" -> {
                val field = owner.getFieldByName("value").orElseThrow()
                val count = field.variables.single()
                val callback = owner.getMethodsByName("create\$crushingWheelsHaveLooting").single()
                val read = callback.findAll(FieldAccessExpr::class.java).single { it.toString() == "this.value" }
                val inject = callback.getAnnotationByName("Inject").orElseThrow().asNormalAnnotationExpr()
                val method = inject.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr()
                require(count.typeAsString == "NumberProvider" && field.getAnnotationByName("Shadow").isPresent &&
                    method.asString() == "run" && inject.pairs.single { it.nameAsString == "at" }.value.toString() == "@At(\"TAIL\")")
                val run = "run(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/storage/loot/LootContext;)Lnet/minecraft/world/item/ItemStack;"
                actions += {
                    count.setName("count")
                    read.setName("count")
                    method.setValue(run)
                    // Attackerless crush loot reached TAIL in 1.21.1; 26.1.2 returns it at the zero-level check.
                    owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                        @Inject(method = "$run", at = @At(value = "RETURN", ordinal = 0))
                        private void create${'$'}attackerlessCrushingLoot(ItemStack stack, LootContext context, CallbackInfoReturnable<ItemStack> cir) {
                            if (!(context.getOptionalParameter(LootContextParams.ATTACKING_ENTITY) instanceof net.minecraft.world.entity.LivingEntity)) {
                                create${'$'}crushingWheelsHaveLooting(stack, context, cir);
                            }
                        }
                    """.trimIndent()))
                }
            }
            "ModporterLegacyLootingEnchantmentHelperMixin" -> {
                val callback = owner.getMethodsByName("modporter\$suppressNativeLootingEquipmentEffect").single()
                val inject = callback.getAnnotationByName("WrapOperation").orElseThrow().asNormalAnnotationExpr()
                val method = inject.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr()
                val at = inject.pairs.single { it.nameAsString == "at" }.value.asNormalAnnotationExpr()
                val old = "processEquipmentDropChance(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;" +
                    "Lnet/minecraft/world/damagesource/DamageSource;F)F"
                require(method.asString() == old && callback.parameters.last().typeAsString == "float" &&
                    at.pairs.single { it.nameAsString == "ordinal" }.value.asIntegerLiteralExpr().value == "1")
                // The slot-aware overload owns the same victim and attacker iterations in that order.
                actions += {
                    method.setValue(old.replace("F)F", "FLnet/minecraft/world/entity/EquipmentSlot;)F"))
                    callback.addParameter("net.minecraft.world.entity.EquipmentSlot", "equipmentSlot")
                }
            }
            "EntityContraptionInteractionMixin" -> {
                val callback = owner.getMethodsByName("create\$contraptionStepSounds").single()
                require(callback.parameters.map { it.typeAsString } == listOf("MoverType", "Vec3", "CallbackInfo") &&
                    callback.parameters.take(2).none { reads(callback, it.nameAsString) })
                val inject = callback.getAnnotationByName("Inject").orElseThrow().asNormalAnnotationExpr()
                val selector = inject.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr()
                val at = inject.pairs.single { it.nameAsString == "at" }.value.asNormalAnnotationExpr()
                require(selector.asString() == "move" &&
                    at.pairs.single { it.nameAsString == "target" }.value.asStringLiteralExpr().asString() ==
                        "Lnet/minecraft/world/level/block/state/BlockState;isAir()Z" &&
                    at.pairs.single { it.nameAsString == "ordinal" }.value.asIntegerLiteralExpr().value == "0")
                // Entity.move now delegates movement emission to the helper with the same first air check.
                actions += {
                    selector.setValue("applyMovementEmissionAndPlaySound(Lnet/minecraft/world/entity/Entity\$MovementEmission;" +
                        "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V")
                    callback.getParameter(0).setType("Entity.MovementEmission").setName("emission")
                    callback.parameters.add(2, StaticJavaParser.parseParameter("BlockPos effectPos"))
                    callback.parameters.add(3, StaticJavaParser.parseParameter("BlockState effectState"))
                }
            }
            "LavaSwimmingMixin" -> {
                val callback = owner.getMethodsByName("create\$onLavaTravel").single()
                require(callback.parameters.map { it.typeAsString } == listOf("Vec3", "CallbackInfo"))
                val injection = callback.getAnnotationByName("Inject").orElseThrow().asNormalAnnotationExpr()
                val selector = injection.pairs.single { it.nameAsString == "method" }.value.asStringLiteralExpr()
                val slice = injection.pairs.single { it.nameAsString == "slice" }
                val from = slice.value.asNormalAnnotationExpr().pairs.single { it.nameAsString == "from" }
                    .value.asNormalAnnotationExpr()
                val at = injection.pairs.single { it.nameAsString == "at" }.value.asNormalAnnotationExpr()
                val callTarget = at.pairs.single { it.nameAsString == "target" }.value.asStringLiteralExpr()
                require(selector.asString() == "travel(Lnet/minecraft/world/phys/Vec3;)V" &&
                    from.pairs.single { it.nameAsString == "target" }.value.asStringLiteralExpr().asString() ==
                        "Lnet/minecraft/world/entity/LivingEntity;isInLava()Z" &&
                    callTarget.asString() == "Lnet/minecraft/world/entity/LivingEntity;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V" &&
                    at.pairs.single { it.nameAsString == "shift" }.value.toString() == "Shift.AFTER" &&
                    at.pairs.single { it.nameAsString == "ordinal" }.value.asIntegerLiteralExpr().value == "0")
                // 26.1.2 extracts the lava branch with the same move, friction and gravity order.
                actions += {
                    selector.setValue("travelInLava(Lnet/minecraft/world/phys/Vec3;DZD)V")
                    check(injection.pairs.remove(slice))
                    callback.parameters.addAll(1, listOf("double baseGravity", "boolean isFalling", "double oldY")
                        .map(StaticJavaParser::parseParameter))
                    unit.imports.removeIf { it.nameAsString == "org.spongepowered.asm.mixin.injection.Slice" }
                }
            }
            "MilkEffectHandler" -> {
                val cure = calls.single { it.nameAsString == "removeEffectsCuredBy" }
                require(cure.scope.orElseThrow().toString() == "entity" &&
                    cure.arguments.single().toString() == "EffectCures.MILK" &&
                    Neo2612Resolution.method(cure, types).declaringType().qualifiedName == "net.minecraft.world.entity.LivingEntity")
                // The audited 1.21.1 runtime has the default milk cure. 26.1.2 milk uses this removal hook.
                actions += {
                    cure.setName("removeAllEffects").arguments.clear()
                    unit.imports.removeIf { it.nameAsString == "net.neoforged.neoforge.common.EffectCures" }
                }
            }
            "AbstractContraptionEntity" -> {
                val reset = calls.single { it.nameAsString == "lerpTo" && it.scope.orElse(null)?.toString() == "living" }
                require(reset.arguments.size == 6 && reset.arguments.all { it.isIntegerLiteralExpr && it.asIntegerLiteralExpr().value == "0" } &&
                    Neo2612Resolution.method(reset, types).declaringType().qualifiedName == "net.minecraft.world.entity.LivingEntity") {
                    "Create's contraption passenger interpolation reset changed"
                }
                // A zero-step 1.21.1 LivingEntity lerp left the entity in place and cleared the pending movement.
                actions += { check(reset.replace(StaticJavaParser.parseExpression("living.getInterpolation().cancel()"))) }
            }
            "CartAssemblerBlock" -> {
                val method = owner.getMethodsByName("neighborChanged").single()
                val oldOrigin = method.getParameter(4)
                val inherited = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "neighborChanged" }
                require(inherited.scope.orElse(null) is SuperExpr && inherited.getArgument(4).toString() == oldOrigin.nameAsString &&
                    method.findAll(NameExpr::class.java).count { it.nameAsString == oldOrigin.nameAsString } == 1 &&
                    Neo2612Resolution.method(inherited, types).declaringType().qualifiedName == "net.minecraft.world.level.block.BaseRailBlock") {
                    "Create's cart rail now consumes the source neighbor position"
                }
                // Both BaseRailBlock callbacks ignore this contextual parameter during support and power checks.
                actions += {
                    oldOrigin.annotations.removeIf { it.nameAsString == "Nonnull" }
                    oldOrigin.setType("net.minecraft.world.level.redstone.@org.jspecify.annotations.Nullable Orientation").setName("orientation")
                    inherited.setArgument(4, NameExpr("orientation"))
                }
            }
            "SlidingDoorBlockEntity" -> {
                val notice = calls.single { it.nameAsString == "handleNeighborChanged" }
                require(notice.scope.orElseThrow().toString() == "blockState" &&
                    notice.arguments.map { it.toString() } == listOf("level", "worldPosition", "Blocks.AIR", "worldPosition", "false")) {
                    "Create's direct sliding-door update changed"
                }
                // The five registered sliding door blocks all use the same origin-independent callback.
                actions += { notice.setArgument(3, NullLiteralExpr()) }
            }
            "GantryShaftBlock" -> {
                val notice = calls.single { it.nameAsString == "neighborChanged" }
                val method = owner.getMethodsByName("neighborChanged").single()
                require(notice.scope.isEmpty && notice.arguments.map { it.toString() } ==
                    listOf("world.getBlockState(pos)", "world", "pos", "state.getBlock()", "pos", "false") &&
                    !reads(method, method.getParameter(4).nameAsString)) { "Create's gantry self update depends on the old origin" }
                actions += { notice.setArgument(4, NullLiteralExpr()) }
            }
            "BlueprintEntity", "PackageEntity" -> {
                val method = owner.getMethodsByName("getPickedResult").single()
                val ignored = method.parameters.single()
                require(ignored.typeAsString == "HitResult" && !reads(method, ignored.nameAsString) &&
                    owner.getMethodsByName("getPickResult").isEmpty())
                actions += { method.setName("getPickResult").parameters.clear() }
            }
            "ToolboxHandlerClient" -> {
                val call = calls.single { it.nameAsString == "getPickedResult" }
                require(Neo2612Resolution.method(call, types).declaringType().qualifiedName ==
                    "net.neoforged.neoforge.common.extensions.IEntityExtension" && localRead(call.arguments.single()))
                actions += { call.setName("getPickResult").arguments.clear() }
            }
            "PotatoCannonItem", "ZapperItem" -> {
                val method = owner.getMethodsByName("onEntitySwing").single()
                require(method.parameters.map { it.typeAsString } == listOf("ItemStack", "LivingEntity") &&
                    method.body.orElseThrow().statements.single().toString() == "return true;")
                actions += { method.addParameter("net.minecraft.world.InteractionHand", "modporterHand") }
            }
            "FluidPipeBlock", "TableClothBlock", "MetalLadderBlock" -> {
                val method = owner.getMethodsByName("getOcclusionShape").single()
                require(method.parameters.map { it.typeAsString } == listOf("BlockState", "BlockGetter", "BlockPos") &&
                    method.parameters.drop(1).none { reads(method, it.nameAsString) } &&
                    method.findAll(MethodCallExpr::class.java).none { it.nameAsString == "getOcclusionShape" })
                actions += {
                    method.parameters.removeLast()
                    method.parameters.removeLast()
                }
            }
            "TableClothBlockEntity" -> {
                val call = calls.single { it.nameAsString == "getOcclusionShape" }
                require(call.arguments.map { it.toString() } == listOf("level", "relativePos.below()") &&
                    call.scope.orElseThrow().toString() == "level.getBlockState(relativePos.below())")
                // The adjacent state's native occlusion is now precomputed; its position still selects the same state.
                actions += { call.arguments.clear() }
            }
            "FakeTrackBlock" -> {
                val path = owner.getMethodsByName("getBlockPathType").single().body.orElseThrow().statements.single()
                    .asReturnStmt().expression.orElseThrow().asFieldAccessExpr()
                require(path.scope.toString() == "PathType" && path.nameAsString == "DAMAGE_OTHER")
                // The damaging node and its neighbor classification retain the old -1/8 malus pair.
                actions += { path.setName("DAMAGING") }
            }
            "CobbleGenLevel" -> {
                val ignored = owner.getMethodsByName("levelEvent").single { it.parameters.size == 4 }
                require(ignored.getParameter(0).typeAsString == "Player" && ignored.body.orElseThrow().statements.isEmpty())
                actions += {
                    ignored.getParameter(0).setType("net.minecraft.world.entity.Entity")
                    unit.imports.removeIf { it.nameAsString == "net.minecraft.world.entity.player.Player" }
                }
            }
            "ChromaticCompoundItem" -> {
                val light = calls.single {
                    it.nameAsString == "getLightBlock" && it.scope.orElse(null)?.toString() == "state"
                }
                require(light.arguments.map(Any::toString) == listOf("world", "testPos"))
                // The scan selects the world state at testPos before reading its native light attenuation.
                actions += { light.setName("getLightDampening"); light.arguments.clear() }
            }
            "BlankSailBlockItem" -> {
                val undo = owner.getMethodsByName("removeFromBlockToItemMap").single()
                require(undo.parameters.map { it.nameAsString } == listOf("blockToItemMap", "item") &&
                    owner.getMethodsByName("registerBlocks").size == 1)
                val body = undo.body.orElseThrow()
                require(body.statements.first().toString() == "super.removeFromBlockToItemMap(blockToItemMap, item);")
                val annotation = undo.annotations.single { it.nameAsString == "Override" }
                // NeoForge removed the registry replacement hook. Keep this public operation available
                // and keep the dyed entries in the normal virtual registration hook.
                actions += {
                    check(annotation.remove())
                    body.statements[0] = StaticJavaParser.parseStatement("blockToItemMap.remove(getBlock());")
                }
            }
            "SchematicExport" -> {
                val fill = owner.getMethodsByName("saveSchematic").single().findAll(MethodCallExpr::class.java)
                    .single { it.nameAsString == "fillFromWorld" && it.scope.orElse(null)?.toString() == "structure" }
                require(fill.arguments.map(Any::toString) == listOf("level", "origin", "bounds", "true", "Blocks.AIR"))
                actions += { fill.setArgument(4, StaticJavaParser.parseExpression("java.util.List.of(Blocks.AIR)")) }
            }
            "TestFluids" -> {
                val stream = owner.getMethodsByName("waterwheelMaterials").single().findAll(MethodCallExpr::class.java)
                    .single { it.nameAsString == "stream" &&
                        it.scope.orElse(null)?.toString() == "BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.PLANKS)" }
                require(stream.arguments.isEmpty())
                // An absent 1.21.1 tag yielded an empty named set; keep its empty iteration.
                actions += { check(stream.replace(StaticJavaParser.parseExpression(
                    "BuiltInRegistries.BLOCK.get(BlockTags.PLANKS).stream().flatMap(net.minecraft.core.HolderSet.Named::stream)"))) }
            }
            "TestMisc" -> {
                val shear = owner.getMethodsByName("shearing").single().findAll(MethodCallExpr::class.java)
                    .single { it.nameAsString == "shear" && it.scope.orElse(null)?.toString() == "sheep" }
                require(shear.arguments.map(Any::toString) == listOf("SoundSource.NEUTRAL"))
                // This is direct shearing with no item. The target's built-in loot table still
                // produces one to three wool drops of the sheep's color without a tool predicate.
                actions += {
                    shear.arguments.addFirst(StaticJavaParser.parseExpression("helper.getLevel()"))
                    shear.addArgument(StaticJavaParser.parseExpression("net.minecraft.world.item.ItemStack.EMPTY"))
                }
            }
            "AllItemAttributeTypes" -> {
                val fuel = owner.findAll(MethodReferenceExpr::class.java).single {
                    it.identifier == "isFuel" && it.scope.toString() == "AbstractFurnaceBlockEntity"
                }
                val registration = fuel.parentNode.orElse(null) as? MethodCallExpr
                require(registration?.nameAsString == "singleton" && registration.arguments.size == 2 &&
                    registration.getArgument(0).asStringLiteralExpr().asString() == "furnace_fuel" && registration.getArgument(1) === fuel)
                // 1.21.1 isFuel called the stack's NeoForge burn-time hook with a null recipe type.
                actions += {
                    check(fuel.replace(StaticJavaParser.parseExpression("(stack, level) -> stack.getBurnTime(null, level.fuelValues()) > 0")))
                    unit.imports.removeIf { it.nameAsString == "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity" }
                }
            }
            "BlazeBurnerBlockEntity" -> {
                val fuel = calls.single { it.nameAsString == "getBurnTime" }
                require(fuel.scope.orElseThrow().toString() == "itemStack" && fuel.arguments.single().isNullLiteralExpr)
                actions += { fuel.addArgument(StaticJavaParser.parseExpression("level.fuelValues()")) }
            }
            "Train" -> {
                val method = owner.getMethodsByName("burnFuel").single()
                val fuel = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getBurnTime" }
                require(method.parameters.isEmpty() && fuel.scope.orElseThrow().toString() == "stack" &&
                    fuel.arguments.single().isNullLiteralExpr)
                actions += {
                    method.addParameter("net.minecraft.world.level.block.entity.FuelValues", "modporterFuelValues")
                    fuel.addArgument(NameExpr("modporterFuelValues"))
                }
            }
            "Navigation", "CarriageContraptionEntity" -> {
                val call = calls.single { it.nameAsString == "burnFuel" }
                val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
                val world = if (owner.nameAsString == "Navigation") "level" else "level()"
                require(call.arguments.isEmpty() && if (world == "level") {
                    method.nameAsString == "tick" && method.parameters.single().typeAsString == "Level"
                } else {
                    method.nameAsString == "control" && call.scope.orElseThrow().toString() == "carriage.train"
                })
                actions += { call.addArgument(StaticJavaParser.parseExpression("$world.fuelValues()")) }
            }
            "AddedByAttribute" -> {
                val creators = calls.filter { it.nameAsString == "getCreatorModId" }
                require(creators.size == 2)
                for (creator in creators) {
                    val method = creator.findAncestor(MethodDeclaration::class.java).orElseThrow()
                    val world = method.parameters.single { it.typeAsString == "Level" }.nameAsString
                    require(creator.arguments.single().toString() == "stack")
                    actions += { creator.arguments.addFirst(StaticJavaParser.parseExpression("$world.registryAccess()")) }
                }
            }
        }
        return actions
    }

    private fun reads(method: MethodDeclaration, name: String): Boolean =
        method.findAll(NameExpr::class.java).any { it.nameAsString == name }

    private fun localRead(expression: com.github.javaparser.ast.expr.Expression): Boolean {
        val name = expression as? NameExpr ?: return false
        val declaration = runCatching { name.resolve() }.getOrNull() ?: return false
        return declaration.isParameter || declaration.isVariable
    }

    private companion object {
        const val DEBUG = "net.minecraft.network.protocol.game.DebugPackets"
        // NeoForge 21.1.230 DebugPackets.java (8bb9cbdfe85a42db5d9cee5d6aae84280c6ca81b930c482beae73e1617f54708).
        // sendNeighborsUpdatePacket is empty; sendPoiAddedPacket delegates to the empty sendVillageSectionsPacket.
        val EMPTY_DEBUG_CALLS = setOf("sendNeighborsUpdatePacket", "sendPoiAddedPacket")
    }
}
