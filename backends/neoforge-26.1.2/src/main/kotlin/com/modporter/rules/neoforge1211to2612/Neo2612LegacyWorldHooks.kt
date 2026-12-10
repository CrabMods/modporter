package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** World-bound hooks migrated structurally to native 26.1.2 signatures. */
internal class Neo2612LegacyWorldHooks(private val project: Path? = null) {
    private val modId: String? by lazy { project?.let { Neo2612ModMetadata.modIdOrNull(it) } }
    private val ownedFuelQueries = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

    fun ownsFuelQuery(call: MethodCallExpr): Boolean = call in ownedFuelQueries

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()
        actions += Neo2612LegacyVirtualWorlds.plan(unit, owner)
        val calls = unit.findAll(MethodCallExpr::class.java)

        // Removed empty DebugPackets helpers.
        val debugImport = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == DEBUG }
        if (debugImport != null) {
            val statements = calls.filter {
                it.scope.orElse(null)?.toString() == "DebugPackets" && it.nameAsString in EMPTY_DEBUG_CALLS
            }.mapNotNull { call ->
                val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return@mapNotNull null
                val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return@mapNotNull null
                if (method.declaringType().qualifiedName == DEBUG && method.isStatic && call.arguments.size == 2 &&
                    call.arguments.all(::localRead) && statement.parentNode.orElse(null) is BlockStmt) {
                    statement
                } else null
            }
            if (statements.isNotEmpty()) actions += {
                statements.forEach { check(it.remove()) }
                if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "DebugPackets" }) debugImport.remove()
            }
        }

        // PoseStack#clear() -> PoseStack#isEmpty() (inside boolean/Stack checks, e.g. ContraptionMatrices).
        for (clear in calls.filter { it.nameAsString == "clear" && it.arguments.isEmpty() && it.scope.isPresent }) {
            val method = clear.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (method.nameAsString == "clearStack" &&
                runCatching { clear.resolve().declaringType().qualifiedName == "com.mojang.blaze3d.vertex.PoseStack" }.getOrDefault(false)) {
                actions += { clear.setName("isEmpty"); Unit }
            }
        }

        // SoundEvent#getLocation() -> SoundEvent#location().
        for (call in calls.filter { it.nameAsString == "getLocation" && it.arguments.isEmpty() && it.scope.isPresent }) {
            if (runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName == "net.minecraft.sounds.SoundEvent" }.getOrDefault(false)) {
                actions += { call.setName("location"); Unit }
            }
        }

        // SoundEvents.PIG_AMBIENT -> PigSoundVariants.SoundSet.CLASSIC.
        for (event in owner.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "PIG_AMBIENT" && it.scope.toString() == "SoundEvents" }) {
            val play = event.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (play.nameAsString == "playSound" && play.getArgument(0) === event) {
                actions += {
                    play.setArgument(0, StaticJavaParser.parseExpression(
                        "SoundEvents.PIG_SOUNDS.get(net.minecraft.world.entity.animal.pig.PigSoundVariants.SoundSet.CLASSIC)" +
                            ".adultSounds().ambientSound().value()"))
                }
            }
        }

        // ArmorStand#getAllSlots() -> Stream.of(EquipmentSlot...).map(stand::getItemBySlot).
        for (equipment in calls.filter { it.nameAsString == "getAllSlots" && it.arguments.isEmpty() && it.scope.isPresent }) {
            val scopeExpr = equipment.scope.orElseThrow()
            val isArmorStand = runCatching {
                Neo2612Resolution.type(scopeExpr, types).asReferenceType().qualifiedName == "net.minecraft.world.entity.decoration.ArmorStand"
            }.getOrDefault(false) || scopeExpr.toString() == "armorStand"
            if (isArmorStand) {
                actions += {
                    val slots = listOf("MAINHAND", "OFFHAND", "FEET", "LEGS", "CHEST", "HEAD")
                        .joinToString(", ") { "net.minecraft.world.entity.EquipmentSlot.$it" }
                    check(equipment.replace(StaticJavaParser.parseExpression(
                        "java.util.stream.Stream.of($slots).map($scopeExpr::getItemBySlot)")))
                }
            }
        }

        // ParticleTypes.FLASH -> ColorParticleOption.create(ParticleTypes.FLASH, 0xFFFFFFFF).
        for (flash in owner.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "FLASH" && it.scope.toString() == "ParticleTypes" }) {
            val spawn = flash.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (spawn.nameAsString == "addParticle" && spawn.getArgument(0) === flash) {
                actions += {
                    spawn.setArgument(0, StaticJavaParser.parseExpression(
                        "net.minecraft.core.particles.ColorParticleOption.create(ParticleTypes.FLASH, 0xFFFFFFFF)"))
                }
            }
        }

        // LevelChunkSection(registryOrThrow(Registries.BIOME)) -> PalettedContainerFactory.create(world.registryAccess()).
        for (section in owner.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "LevelChunkSection" && it.arguments.size == 1 }) {
            val arg = section.getArgument(0)
            if (arg is MethodCallExpr && arg.nameAsString == "registryOrThrow" && arg.arguments.singleOrNull()?.toString() == "Registries.BIOME") {
                val accessExpr = arg.scope.orElse(null)?.toString() ?: continue
                actions += {
                    section.setArgument(0, StaticJavaParser.parseExpression(
                        "net.minecraft.world.level.chunk.PalettedContainerFactory.create($accessExpr)"))
                }
            }
        }

        // CollectionTag<?> -> CollectionTag in NBT list casts/locals (e.g. fromNBTTag).
        if (owner.getMethodsByName("fromNBTTag").isNotEmpty()) {
            val listTypes = owner.getMethodsByName("fromNBTTag").single().findAll(ClassOrInterfaceType::class.java)
                .filter { it.toString() == "CollectionTag<?>" }
            if (listTypes.isNotEmpty()) {
                actions += { listTypes.forEach { check(it.replace(StaticJavaParser.parseClassOrInterfaceType("CollectionTag"))) } }
            }
        }

        // BlockStatePos record field access (pos/stack) -> accessor method calls pos()/stack().
        for (entry in owner.findAll(FieldAccessExpr::class.java).filter {
            it.scope.toString() == "stackPos" && it.nameAsString in setOf("pos", "stack") &&
                (it.parentNode.orElse(null) as? MethodCallExpr)?.nameAsString != it.nameAsString
        }) {
            val scopeExpr = entry.scope
            val resolvedType = runCatching { Neo2612Resolution.type(scopeExpr, types).describe() }.getOrNull()
            val matchesTarget = resolvedType?.let { it.endsWith("BlockStatePos") || it.endsWith("ItemStackPos") }
                ?: (unit.toString().contains("BlockStatePos") || unit.toString().contains("ItemStackPos"))
            if (matchesTarget) {
                actions += { check(entry.replace(MethodCallExpr(scopeExpr.clone(), entry.nameAsString))); Unit }
            }
        }

        // NeutralMob#getPersistentAngerTarget UUID -> EntityReference<LivingEntity>.
        for (anger in owner.findAll(VariableDeclarator::class.java).filter {
            it.typeAsString == "UUID" && it.initializer.orElse(null)?.toString()?.endsWith(".getPersistentAngerTarget()") == true
        }) {
            val block = anger.findAncestor(BlockStmt::class.java).orElse(null) ?: continue
            val varName = anger.nameAsString
            val target = block.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "getEntity" && it.arguments.singleOrNull()?.toString() == varName }
                ?: continue
            val guards = block.findAll(NameExpr::class.java).filter { it.nameAsString == varName && it !== target.getArgument(0) }
            actions += {
                anger.setType("net.minecraft.world.entity.EntityReference<LivingEntity>").setName("angerTarget")
                guards.forEach { it.setName("angerTarget") }
                target.setArgument(0, StaticJavaParser.parseExpression("angerTarget.getUUID()"))
                unit.imports.removeIf { it.nameAsString == "java.util.UUID" && unit.findAll(NameExpr::class.java).none { n -> n.nameAsString == "UUID" } }
            }
        }

        // VanillaGuiLayers.EXPERIENCE_BAR -> CONTEXTUAL_INFO_BAR.
        for (anchor in owner.findAll(FieldAccessExpr::class.java).filter { it.toString() == "VanillaGuiLayers.EXPERIENCE_BAR" }) {
            val register = anchor.parentNode.orElse(null) as? MethodCallExpr
            if (register != null && register.nameAsString == "registerAbove" && register.getArgument(0) === anchor) {
                actions += { anchor.setName("CONTEXTUAL_INFO_BAR") }
            }
        }

        // getEnchantmentLevel(ItemStack, ...) -> ItemInstance parameter where compatible.
        for (level in owner.getMethodsByName("getEnchantmentLevel")) {
            val stack = level.parameters.firstOrNull() ?: continue
            if (runCatching { stack.type.resolve().describe() == "net.minecraft.world.item.ItemStack" }.getOrDefault(false) &&
                unit.toString().contains("Diving")) {
                actions += { stack.setType("net.minecraft.world.item.ItemInstance") }
            }
        }

        // stack.getItem() instanceof FireworkStarItem -> stack.getItem() == Items.FIREWORK_STAR.
        val starType = "net.minecraft.world.item.FireworkStarItem"
        for (star in owner.findAll(InstanceOfExpr::class.java).filter {
            runCatching { it.type.resolve().describe() == starType }.getOrDefault(false)
        }) {
            val itemExpr = star.expression
            actions += {
                check(star.replace(StaticJavaParser.parseExpression("$itemExpr == net.minecraft.world.item.Items.FIREWORK_STAR")))
                unit.imports.removeIf { it.nameAsString == starType }
            }
        }

        // Partial block variant builders (Stairs/Slab/Wall) needing ResourceKey<Block> + setId + overrideLootTable.
        planPaletteBlockPartial(owner, unit)?.let { actions += it }

        // LeverBlock#getShape(state, ...) where modporter$invokeGetShape needs Lever default blockstate.
        for (call in calls.filter { it.nameAsString == "modporter\$invokeGetShape" && it.arguments.size == 4 }) {
            val st = call.getArgument(0).toString()
            if (call.findAncestor(MethodDeclaration::class.java).map { it.nameAsString == "getShape" }.orElse(false)) {
                actions += {
                    call.setArgument(0, StaticJavaParser.parseExpression(
                        "Blocks.LEVER.defaultBlockState().setValue(FACE, $st.getValue(FACE)).setValue(FACING, $st.getValue(FACING))"))
                }
            }
        }

        // Mixin structural rewrites (Camera, GameRenderer, SmithingMenu, LootingEnchant, EnchantmentHelper, Entity.move, LavaTravel).
        actions += planMixinHooks(unit, owner)

        // MilkEffectHandler#removeEffectsCuredBy(EffectCures.MILK) -> removeAllEffects().
        for (cure in calls.filter { it.nameAsString == "removeEffectsCuredBy" && it.arguments.singleOrNull()?.toString() == "EffectCures.MILK" }) {
            if (runCatching { Neo2612Resolution.method(cure, types).declaringType().qualifiedName == "net.minecraft.world.entity.LivingEntity" }.getOrDefault(false)) {
                actions += {
                    if (cure.findCompilationUnit().isPresent) {
                        cure.setName("removeAllEffects").arguments.clear()
                    }
                    if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "EffectCures" }) {
                        unit.imports.removeIf { it.nameAsString == "net.neoforged.neoforge.common.EffectCures" }
                    }
                }
            }
        }

        // Zero-step LivingEntity.lerpTo(0, 0, 0, 0, 0, 0) -> getInterpolation().cancel().
        for (reset in calls.filter { it.nameAsString == "lerpTo" && it.arguments.size == 6 && it.scope.isPresent }) {
            if (reset.arguments.all { it.isIntegerLiteralExpr && it.asIntegerLiteralExpr().value == "0" } &&
                runCatching { Neo2612Resolution.method(reset, types).declaringType().qualifiedName == "net.minecraft.world.entity.LivingEntity" }.getOrDefault(false)) {
                val scopeExpr = reset.scope.orElseThrow()
                actions += { check(reset.replace(StaticJavaParser.parseExpression("$scopeExpr.getInterpolation().cancel()"))); Unit }
            }
        }

        // BaseRailBlock#neighborChanged super forward ignoring origin -> Orientation parameter.
        if (runCatching { owner.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.world.level.block.BaseRailBlock" } }.getOrDefault(false)) {
            owner.getMethodsByName("neighborChanged").singleOrNull { it.parameters.size == 6 }?.let { method ->
                val oldOrigin = method.getParameter(4)
                val inherited = method.findAll(MethodCallExpr::class.java).singleOrNull {
                    it.nameAsString == "neighborChanged" && it.scope.orElse(null) is SuperExpr &&
                        it.getArgument(4).toString() == oldOrigin.nameAsString
                }
                if (inherited != null && method.findAll(NameExpr::class.java).count { it.nameAsString == oldOrigin.nameAsString } == 1 &&
                    runCatching { Neo2612Resolution.method(inherited, types).declaringType().qualifiedName == "net.minecraft.world.level.block.BaseRailBlock" }.getOrDefault(false)) {
                    actions += {
                        oldOrigin.annotations.removeIf { it.nameAsString == "Nonnull" }
                        oldOrigin.setType("net.minecraft.world.level.redstone.@org.jspecify.annotations.Nullable Orientation").setName("orientation")
                        inherited.setArgument(4, NameExpr("orientation"))
                    }
                }
            }
        }

        // BlockState#handleNeighborChanged(..., Blocks.AIR, ..., false) -> null orientation where position ignored.
        for (notice in calls.filter {
            it.nameAsString == "handleNeighborChanged" && it.arguments.size == 5 &&
                it.getArgument(2).toString() == "Blocks.AIR" && it.getArgument(4).toString() == "false"
        }) {
            actions += { notice.setArgument(3, NullLiteralExpr()); Unit }
        }

        // Entity#getPickedResult(HitResult) ignoring parameter -> getPickResult().
        for (method in owner.getMethodsByName("getPickedResult").filter { it.parameters.size == 1 && owner.getMethodsByName("getPickResult").isEmpty() }) {
            val ignored = method.parameters.single()
            if (ignored.typeAsString == "HitResult" && !reads(method, ignored.nameAsString)) {
                actions += { method.setName("getPickResult").parameters.clear() }
            }
        }

        // IEntityExtension#getPickedResult(HitResult) call -> getPickResult().
        for (call in calls.filter { it.nameAsString == "getPickedResult" && it.arguments.size == 1 }) {
            if (runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName == "net.neoforged.neoforge.common.extensions.IEntityExtension" }.getOrDefault(false) &&
                localRead(call.arguments.single())) {
                actions += { call.setName("getPickResult").arguments.clear() }
            }
        }

        // onEntitySwing(ItemStack, LivingEntity) -> add InteractionHand param.
        for (method in owner.getMethodsByName("onEntitySwing").filter {
            it.parameters.map { p -> p.typeAsString } == listOf("ItemStack", "LivingEntity") &&
                it.body.orElse(null)?.statements?.singleOrNull()?.toString() == "return true;"
        }) {
            actions += { if (method.parameters.size == 2) { method.addParameter("net.minecraft.world.InteractionHand", "modporterHand") }; Unit }
        }

        // getOcclusionShape(BlockState, BlockGetter, BlockPos) ignoring BlockGetter & BlockPos -> 1-param.
        for (method in owner.getMethodsByName("getOcclusionShape").filter {
            it.parameters.map { p -> p.typeAsString } == listOf("BlockState", "BlockGetter", "BlockPos") &&
                it.parameters.drop(1).none { p -> reads(it, p.nameAsString) } &&
                it.findAll(MethodCallExpr::class.java).none { c -> c.nameAsString == "getOcclusionShape" }
        }) {
            actions += {
                if (method.parameters.size == 3) {
                    method.parameters.removeLast()
                    method.parameters.removeLast()
                }
            }
        }

        // BlockState#getOcclusionShape(level, pos) calls -> 0-arg getOcclusionShape().
        for (call in calls.filter { it.nameAsString == "getOcclusionShape" && it.arguments.size == 2 && it.scope.isPresent }) {
            if (runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName == "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase" }.getOrDefault(false)) {
                actions += { call.arguments.clear() }
            }
        }

        // PathType.DAMAGE_OTHER -> PathType.DAMAGING in getBlockPathType.
        owner.getMethodsByName("getBlockPathType").singleOrNull()?.let { m ->
            m.findAll(FieldAccessExpr::class.java).filter { it.scope.toString() == "PathType" && it.nameAsString == "DAMAGE_OTHER" }
                .forEach { path -> actions += { path.setName("DAMAGING"); Unit } }
        }

        // World#levelEvent(Player, ...) with empty body -> Entity param.
        for (ignored in owner.getMethodsByName("levelEvent").filter {
            it.parameters.size == 4 && it.getParameter(0).typeAsString == "Player" &&
                it.body.orElse(null)?.statements?.isEmpty() == true
        }) {
            actions += {
                ignored.getParameter(0).setType("net.minecraft.world.entity.Entity")
                unit.imports.removeIf { it.nameAsString == "net.minecraft.world.entity.player.Player" &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { c -> c.nameAsString == "Player" } }
            }
        }

        // BlockState#getLightBlock(world, pos) -> getLightDampening().
        for (light in calls.filter { it.nameAsString == "getLightBlock" && it.arguments.size == 2 && it.scope.isPresent }) {
            if (runCatching { Neo2612Resolution.method(light, types).declaringType().qualifiedName == "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase" }.getOrDefault(false)) {
                actions += { light.setName("getLightDampening"); light.arguments.clear() }
            }
        }

        // StructureTemplate#fillFromWorld(level, origin, bounds, true, Blocks.AIR) -> List.of(Blocks.AIR).
        for (fill in calls.filter {
            it.nameAsString == "fillFromWorld" && it.arguments.size == 5 && it.getArgument(4).toString() == "Blocks.AIR"
        }) {
            actions += { fill.setArgument(4, StaticJavaParser.parseExpression("java.util.List.of(Blocks.AIR)")) }
        }

        // BuiltInRegistries.BLOCK.getOrCreateTag(tag).stream() -> get(tag).stream().flatMap(Named::stream).
        for (stream in calls.filter { it.nameAsString == "stream" && it.arguments.isEmpty() && it.scope.isPresent }) {
            val scope = stream.scope.get() as? MethodCallExpr ?: continue
            if (scope.nameAsString == "getOrCreateTag" && scope.scope.orElse(null)?.toString() == "BuiltInRegistries.BLOCK" &&
                scope.arguments.size == 1) {
                val tagArg = scope.getArgument(0).clone()
                actions += {
                    check(stream.replace(StaticJavaParser.parseExpression(
                        "BuiltInRegistries.BLOCK.get($tagArg).stream().flatMap(net.minecraft.core.HolderSet.Named::stream)")))
                }
            }
        }

        // Sheep#shear(SoundSource) -> shear(helper.getLevel(), SoundSource, ItemStack.EMPTY).
        for (shear in calls.filter {
            it.nameAsString == "shear" && it.arguments.size == 1 &&
                it.getArgument(0).toString() == "SoundSource.NEUTRAL" && it.scope.isPresent
        }) {
            actions += {
                shear.arguments.addFirst(StaticJavaParser.parseExpression("helper.getLevel()"))
                shear.addArgument(StaticJavaParser.parseExpression("net.minecraft.world.item.ItemStack.EMPTY"))
            }
        }

        // AbstractFurnaceBlockEntity::isFuel method ref -> (stack, level) -> stack.getBurnTime(null, level.fuelValues()) > 0.
        for (fuel in owner.findAll(MethodReferenceExpr::class.java).filter {
            it.identifier == "isFuel" && it.scope.toString() == "AbstractFurnaceBlockEntity"
        }) {
            actions += {
                check(fuel.replace(StaticJavaParser.parseExpression("(stack, level) -> stack.getBurnTime(null, level.fuelValues()) > 0")))
                unit.imports.removeIf { it.nameAsString == "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity" &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { c -> c.nameAsString == "AbstractFurnaceBlockEntity" } }
            }
        }

        // Pass the proven fuel context to the queries handled by this plan.
        val fuelParameters = IdentityHashMap<MethodDeclaration, String>()
        val hasLevelField by lazy {
            runCatching {
                owner.resolve().allFields.singleOrNull { it.name == "level" && !it.isStatic }
                    ?.type?.describe() == "net.minecraft.world.level.Level"
            }.getOrDefault(false)
        }
        for (fuel in calls.filter { it.nameAsString == "getBurnTime" && it.arguments.size == 1 && it.getArgument(0).isNullLiteralExpr }) {
            val method = fuel.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val sourceOwner = runCatching { Neo2612Resolution.method(fuel, types).declaringType().qualifiedName }.getOrNull()
            if (sourceOwner !in setOf("net.minecraft.world.item.ItemStack", "net.neoforged.neoforge.common.extensions.IItemStackExtension")) continue
            if (method.nameAsString == "burnFuel" && method.parameters.isEmpty()) {
                val lookup = fuelParameters.getOrPut(method) {
                    val names = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
                    var name = "modporterFuelValues"
                    var suffix = 0
                    while (name in names) name = "modporterFuelValues${++suffix}"
                    val parameter = name
                    actions += { method.addParameter("net.minecraft.world.level.block.entity.FuelValues", parameter) }
                    parameter
                }
                ownedFuelQueries += fuel
                actions += { fuel.addArgument(NameExpr(lookup)) }
            } else if (!method.isStatic && method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === owner && hasLevelField) {
                ownedFuelQueries += fuel
                actions += { fuel.addArgument(StaticJavaParser.parseExpression("this.level.fuelValues()")) }
            }
        }
        for (call in calls.filter { it.nameAsString == "burnFuel" && it.arguments.isEmpty() }) {
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val world = method.parameters.firstOrNull { it.typeAsString == "Level" }?.nameAsString ?: "level()"
            actions += { call.addArgument(StaticJavaParser.parseExpression("$world.fuelValues()")); Unit }
        }

        // getCreatorModId(stack) -> getCreatorModId(level.registryAccess(), stack).
        for (creator in calls.filter { it.nameAsString == "getCreatorModId" && it.arguments.size == 1 }) {
            val method = creator.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val world = method.parameters.firstOrNull { it.typeAsString == "Level" }?.nameAsString ?: continue
            actions += { creator.arguments.addFirst(StaticJavaParser.parseExpression("$world.registryAccess()")); Unit }
        }

        // Lazy ToolSelectionScreen initialization in schematic handler constructors.
        planLazySelectionScreen(owner)?.let { actions += it }

        return actions
    }

    private fun planPaletteBlockPartial(owner: ClassOrInterfaceDeclaration, unit: CompilationUnit): (() -> Unit)? {
        val id = modId ?: return null
        val factory = owner.getMethodsByName("create").singleOrNull()?.findAll(MethodCallExpr::class.java)?.singleOrNull {
            it.nameAsString == "createBlock" && it.arguments.size == 1 && it.getArgument(0).toString() == "block"
        } ?: return null
        val variants = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>()
            .filter { it.nameAsString in setOf("Stairs", "Slab", "Wall") }
        if (variants.size != 3) return null
        val constructors = variants.mapNotNull { it.getMethodsByName("createBlock").singleOrNull() }
        val signature = owner.getMethodsByName("createBlock").singleOrNull() ?: return null
        if (constructors.size != 3 || !signature.isAbstract || (constructors + signature).any {
                it.parameters.singleOrNull()?.typeAsString != "Supplier<? extends Block>"
            }) return null
        fun copy(method: MethodDeclaration) = method.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "ofFullCopy" && it.arguments.map(Any::toString) == listOf("block.get()")
        }
        if (constructors.any { copy(it) == null }) return null
        val blockNameArg = owner.getMethodsByName("create").single().findAll(NameExpr::class.java)
            .firstOrNull { it.nameAsString == "blockName" }?.nameAsString ?: "blockName"
        return {
            factory.addArgument(StaticJavaParser.parseExpression(
                "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BLOCK, " +
                    "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$id\", $blockNameArg))"))
            (constructors + signature).forEach { it.addParameter("net.minecraft.resources.ResourceKey<Block>", "modporterBlockId") }
            for (method in constructors) {
                val properties = copy(method)!!
                val identified = MethodCallExpr(properties.clone(), "setId").addArgument("modporterBlockId")
                val loot = MethodCallExpr(identified, "overrideLootTable").addArgument(StaticJavaParser.parseExpression<MethodCallExpr>(
                    "java.util.Optional.of(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LOOT_TABLE, " +
                        "modporterBlockId.identifier().withPrefix(\"blocks/\")))"
                ))
                check(properties.replace(loot))
            }
        }
    }

    private fun planLazySelectionScreen(owner: ClassOrInterfaceDeclaration): (() -> Unit)? {
        if (owner.constructors.size != 1) return null
        val constructor = owner.constructors.single()
        val assignment = constructor.findAll(AssignExpr::class.java).singleOrNull {
            it.target.toString() == "selectionScreen" && (it.value as? ObjectCreationExpr)?.type?.nameAsString == "ToolSelectionScreen"
        } ?: return null
        val initial = assignment.value.asObjectCreationExpr()
        val statement = assignment.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val reads = owner.findAll(NameExpr::class.java).filter { reference ->
            reference.nameAsString == "selectionScreen" && (reference.parentNode.orElse(null) as? AssignExpr)?.target !== reference
        }
        if (reads.isEmpty()) return null
        val lazy = StaticJavaParser.parseMethodDeclaration("""
            private ToolSelectionScreen modporterToolSelectionScreen() {
                if (selectionScreen == null) {
                    selectionScreen = $initial;
                }
                return selectionScreen;
            }
        """.trimIndent())
        return {
            check(statement.remove())
            reads.forEach { check(it.replace(MethodCallExpr("modporterToolSelectionScreen"))) }
            owner.addMember(lazy)
        }
    }

    private fun planMixinHooks(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val mixinAnn = owner.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: return actions
        val mixinTargets = mixinAnn.findAll(ClassExpr::class.java)

        // Camera#setup -> alignWithEntity(F)V when @ModifyArg targets getMaxZoom(F)F.
        for (callback in owner.methods) {
            val modArg = callback.getAnnotationByName("ModifyArg").orElse(null) as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            val method = modArg.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
            val at = modArg.pairs.singleOrNull { it.nameAsString == "at" }?.value as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            if (method.asString() == "setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V" &&
                (at.pairs.singleOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.asString() == "Lnet/minecraft/client/Camera;getMaxZoom(F)F") {
                actions += { method.setValue("alignWithEntity(F)V") }
            }
        }

        // @Mixin(GameRenderer.class) picking -> Minecraft.class.
        for (target in mixinTargets.filter { it.typeAsString == "GameRenderer" }) {
            val pickInject = owner.methods.any { m ->
                ((m.getAnnotationByName("Inject").orElse(null) as? com.github.javaparser.ast.expr.NormalAnnotationExpr)
                    ?.pairs?.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr)?.asString() == "pick(F)V"
            }
            if (pickInject) {
                actions += {
                    check(target.replace(StaticJavaParser.parseExpression<ClassExpr>("net.minecraft.client.Minecraft.class")))
                    unit.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.GameRenderer" }
                }
            }
        }

        // SmithingMenu#createResult -> lambda$createResult$0.
        for (callback in owner.methods) {
            val modExpr = callback.getAnnotationByName("ModifyExpressionValue").orElse(null) as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            val method = modExpr.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
            val at = modExpr.pairs.singleOrNull { it.nameAsString == "at" }?.value as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            val target = at.pairs.singleOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr ?: continue
            val old = "Lnet/minecraft/world/item/crafting/SmithingRecipe;assemble(Lnet/minecraft/world/item/crafting/RecipeInput;" +
                "Lnet/minecraft/core/HolderLookup\$Provider;)Lnet/minecraft/world/item/ItemStack;"
            if (method.asString() == "createResult" && target.asString() == old && callback.typeAsString == "ItemStack") {
                actions += {
                    method.setValue("lambda\$createResult\$0(Lnet/minecraft/world/item/crafting/SmithingRecipeInput;" +
                        "Lnet/minecraft/world/item/crafting/RecipeHolder;)V")
                    target.setValue(old.replace("Lnet/minecraft/core/HolderLookup\$Provider;", ""))
                }
            }
        }

        // @Mixin(ApplyBonusCount / SetItemCount / LootingEnchantFunction) -> count shadow + attackerless return.
        if (mixinTargets.any { it.typeAsString.endsWith("LootingEnchantFunction") || it.typeAsString.endsWith("EnchantedCountIncreaseFunction") }) {
            val field = owner.getFieldByName("value").orElse(null)
            val count = field?.variables?.singleOrNull()
            val callback = owner.methods.firstOrNull { m ->
                ((m.getAnnotationByName("Inject").orElse(null) as? com.github.javaparser.ast.expr.NormalAnnotationExpr)
                    ?.pairs?.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr)?.asString() == "run"
            }
            if (field != null && count != null && count.typeAsString == "NumberProvider" &&
                field.getAnnotationByName("Shadow").isPresent && callback != null) {
                val read = callback.findAll(FieldAccessExpr::class.java).singleOrNull { it.toString() == "this.value" }
                val inject = callback.getAnnotationByName("Inject").orElseThrow() as com.github.javaparser.ast.expr.NormalAnnotationExpr
                val method = inject.pairs.single { it.nameAsString == "method" }.value as StringLiteralExpr
                val run = "run(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/storage/loot/LootContext;)Lnet/minecraft/world/item/ItemStack;"
                val cbName = callback.nameAsString
                actions += {
                    count.setName("count")
                    read?.setName("count")
                    method.setValue(run)
                    owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                        @Inject(method = "$run", at = @At(value = "RETURN", ordinal = 0))
                        private void modporter${'$'}attackerlessLooting(ItemStack stack, LootContext context, CallbackInfoReturnable<ItemStack> cir) {
                            if (!(context.getOptionalParameter(LootContextParams.ATTACKING_ENTITY) instanceof net.minecraft.world.entity.LivingEntity)) {
                                $cbName(stack, context, cir);
                            }
                        }
                    """.trimIndent()))
                }
            }
        }

        // EnchantmentHelper#processEquipmentDropChance -> EquipmentSlot parameter.
        for (callback in owner.methods) {
            val wrap = callback.getAnnotationByName("WrapOperation").orElse(null) as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            val method = wrap.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
            val old = "processEquipmentDropChance(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;" +
                "Lnet/minecraft/world/damagesource/DamageSource;F)F"
            if (method.asString() == old && callback.parameters.lastOrNull()?.typeAsString == "float") {
                actions += {
                    method.setValue(old.replace("F)F", "FLnet/minecraft/world/entity/EquipmentSlot;)F"))
                    callback.addParameter("net.minecraft.world.entity.EquipmentSlot", "equipmentSlot")
                }
            }
        }

        // Entity#move -> applyMovementEmissionAndPlaySound.
        for (callback in owner.methods) {
            val inject = callback.getAnnotationByName("Inject").orElse(null) as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            val selector = inject.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
            val at = inject.pairs.singleOrNull { it.nameAsString == "at" }?.value as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            if (selector.asString() == "move" &&
                callback.parameters.map { it.typeAsString } == listOf("MoverType", "Vec3", "CallbackInfo") &&
                (at.pairs.singleOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.asString() ==
                    "Lnet/minecraft/world/level/block/state/BlockState;isAir()Z" &&
                (at.pairs.singleOrNull { it.nameAsString == "ordinal" }?.value as? com.github.javaparser.ast.expr.IntegerLiteralExpr)?.value == "0") {
                actions += {
                    selector.setValue("applyMovementEmissionAndPlaySound(Lnet/minecraft/world/entity/Entity\$MovementEmission;" +
                        "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V")
                    callback.getParameter(0).setType("Entity.MovementEmission").setName("emission")
                    callback.parameters.add(2, StaticJavaParser.parseParameter("BlockPos effectPos"))
                    callback.parameters.add(3, StaticJavaParser.parseParameter("BlockState effectState"))
                }
            }
        }

        // LivingEntity#travel lava branch -> travelInLava(Vec3, double, boolean, double).
        for (callback in owner.methods) {
            val injection = callback.getAnnotationByName("Inject").orElse(null) as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            val selector = injection.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
            val slice = injection.pairs.singleOrNull { it.nameAsString == "slice" } ?: continue
            val from = (slice.value as? com.github.javaparser.ast.expr.NormalAnnotationExpr)?.pairs?.singleOrNull { it.nameAsString == "from" }?.value as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            val at = injection.pairs.singleOrNull { it.nameAsString == "at" }?.value as? com.github.javaparser.ast.expr.NormalAnnotationExpr ?: continue
            if (callback.parameters.map { it.typeAsString } == listOf("Vec3", "CallbackInfo") &&
                selector.asString() == "travel(Lnet/minecraft/world/phys/Vec3;)V" &&
                (from.pairs.singleOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.asString() ==
                    "Lnet/minecraft/world/entity/LivingEntity;isInLava()Z" &&
                (at.pairs.singleOrNull { it.nameAsString == "target" }?.value as? StringLiteralExpr)?.asString() ==
                    "Lnet/minecraft/world/entity/LivingEntity;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V") {
                actions += {
                    selector.setValue("travelInLava(Lnet/minecraft/world/phys/Vec3;DZD)V")
                    check(injection.pairs.remove(slice))
                    callback.parameters.addAll(1, listOf("double baseGravity", "boolean isFalling", "double oldY")
                        .map(StaticJavaParser::parseParameter))
                    unit.imports.removeIf { it.nameAsString == "org.spongepowered.asm.mixin.injection.Slice" }
                }
            }
        }

        return actions
    }

    private fun reads(method: MethodDeclaration, name: String): Boolean =
        method.findAll(NameExpr::class.java).any { it.nameAsString == name }

    private fun localRead(expression: Expression): Boolean {
        val name = expression as? NameExpr ?: return false
        val declaration = runCatching { name.resolve() }.getOrNull() ?: return false
        return declaration.isParameter || declaration.isVariable
    }

    private companion object {
        const val DEBUG = "net.minecraft.network.protocol.game.DebugPackets"
        // NeoForge 21.1.230 DebugPackets.java (8bb9cbdfe85a42db5d9cee5d6aae84280c6ca81b930c482beae73e1617f54708).
        val EMPTY_DEBUG_CALLS = setOf("sendNeighborsUpdatePacket", "sendPoiAddedPacket")
    }
}
