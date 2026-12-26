package com.modporter.core.transforms.structural

import com.modporter.core.transforms.text.SrgSourceRemapper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Wave5MixinMigrationsTest {
    private val pass = StructuralRefactorPass()

    @Test
    fun `srg remapper qualifies unique overloaded mixin injector selectors without breaking bare non-mixin strings`() {
        val mixinSrc = """
            package com.example.mixin;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            @Mixin(Level.class)
            public abstract class GuardLevelMixin {
                @Inject(method = "m_7731_", at = @At("HEAD"), cancellable = true)
                private void guardThree(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<Boolean> cir) {}

                @Inject(method = "m_6933_", at = @At("HEAD"), cancellable = true)
                private void guardFour(BlockPos pos, BlockState state, int flags, int recursion, CallbackInfoReturnable<Boolean> cir) {}
            }
        """.trimIndent()
        val remapped = SrgSourceRemapper.remapSource(mixinSrc, "GuardLevelMixin.java")
        assertTrue(remapped.errors.isEmpty(), remapped.errors.joinToString("\n"))
        assertTrue(
            remapped.content.contains("""method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z""""),
            remapped.content
        )
        assertTrue(
            remapped.content.contains("""method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z""""),
            remapped.content
        )

        val nonOverloadedOrChanged = """
            package com.example.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(Object.class)
            public abstract class OtherMixin {
                @Inject(method = "m_6227_", at = @At("HEAD"))
                private void onUse() {}
            }
        """.trimIndent()
        val otherRemapped = SrgSourceRemapper.remapSource(nonOverloadedOrChanged, "OtherMixin.java")
        assertTrue(otherRemapped.content.contains("""method = "use""""), otherRemapped.content)
    }

    @Test
    fun `library class relocations update mixin target string literals and descriptors without touching comments`() {
        val src = """
            package com.example.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            // keep comment com.github.tartaricacid.touhoulittlemaid.network.message.OpenMaidGuiMessage
            @Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.network.message.OpenMaidGuiMessage")
            public abstract class PacketMixin {
            }
        """.trimIndent()
        val migrated = LibraryClassRelocations.migrate(src)
        assertTrue(
            migrated.contains("""@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.network.message.OpenMaidGuiPackage")"""),
            migrated
        )
        assertTrue(
            migrated.contains("// keep comment com.github.tartaricacid.touhoulittlemaid.network.message.OpenMaidGuiMessage"),
            migrated
        )
    }

    @Test
    fun `rewrites legacy ForgeConfigSpec and BlockPathTypes descriptors and deduplicates method arrays`() {
        val src = """
            package com.example.mixin;
            import net.minecraft.network.syncher.SynchedEntityData;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.Redirect;
            @Mixin(SynchedEntityData.class)
            public abstract class DescriptorMixin {
                @Inject(method = {
                        "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V",
                        "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V",
                        "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V",
                        "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V"
                }, at = @At("HEAD"))
                private void hook() {}

                @Redirect(method = "foo", at = @At(value = "INVOKE",
                        target = "Lnet/neoforged/neoforge/common/ForgeConfigSpec${'$'}IntValue;get()Ljava/lang/Object;"))
                private Object cfg(Object v) { return v; }
            }
        """.trimIndent()
        val out = pass.applyWave5MixinMigrations(src)
        assertTrue(out.contains("Lnet/neoforged/neoforge/common/ModConfigSpec${'$'}IntValue;get()Ljava/lang/Object;"), out)
        val countOne = Regex("""set\(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;\)V""").findAll(out).count()
        assertEquals(1, countOne, out)
    }

    @Test
    fun `disambiguates overloaded vanilla and generic Behavior bridge selectors while skipping zero-param handlers`() {
        val src = """
            package com.example.mixin;
            import com.example.SampleEntity;
            import com.example.SampleTask;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            @Mixin(LivingEntity.class)
            public abstract class SwingMixin {
                @Inject(method = "swing", at = @At("HEAD"))
                private void onSwing(InteractionHand hand, CallbackInfo ci) {}
            }
        """.trimIndent()
        val out = pass.applyWave5MixinMigrations(src)
        assertTrue(out.contains("""method = "swing(Lnet/minecraft/world/InteractionHand;)V""""), out)

        val behaviorSrc = """
            package com.example.mixin;
            import com.example.SampleEntity;
            import com.example.SampleTask;
            import net.minecraft.server.level.ServerLevel;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            @Mixin(SampleTask.class)
            public abstract class TaskMixin {
                @Inject(method = "checkExtraStartConditions", at = @At("HEAD"))
                private void check(ServerLevel level, SampleEntity entity, CallbackInfoReturnable<Boolean> cir) {}

                @Inject(method = "start", at = @At("TAIL"))
                private void onStart(ServerLevel level, SampleEntity entity, long gameTime, CallbackInfo ci) {}
            }
        """.trimIndent()
        val behaviorOut = pass.applyWave5MixinMigrations(behaviorSrc)
        assertTrue(
            behaviorOut.contains("""method = "checkExtraStartConditions(Lnet/minecraft/server/level/ServerLevel;Lcom/example/SampleEntity;)Z""""),
            behaviorOut
        )
        assertTrue(
            behaviorOut.contains("""method = "start(Lnet/minecraft/server/level/ServerLevel;Lcom/example/SampleEntity;J)V""""),
            behaviorOut
        )

        val zeroParamSrc = """
            package com.example.mixin;
            import net.minecraft.server.level.ChunkMap;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(ChunkMap.class)
            public abstract class TickMixin {
                @Inject(method = "tick", at = @At("TAIL"))
                private void onTick(CallbackInfo ci) {}
            }
        """.trimIndent()
        val zeroParamOut = pass.applyWave5MixinMigrations(zeroParamSrc)
        assertTrue(zeroParamOut.contains("""method = "tick""""), zeroParamOut)
    }

    @Test
    fun `migrates NodeEvaluator getBlockPathType to getPathType with shadowed mob`() {
        val src = """
            package com.example.mixin;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.pathfinder.FlyNodeEvaluator;
            import net.minecraft.world.level.pathfinder.PathType;
            import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            @Mixin({WalkNodeEvaluator.class, FlyNodeEvaluator.class})
            public abstract class DangerPathMixin {
                @Inject(method = "getBlockPathType(Lnet/minecraft/world/level/BlockGetter;IIILnet/minecraft/world/entity/Mob;)"
                        + "Lnet/minecraft/world/level/pathfinder/BlockPathTypes;",
                        at = @At("RETURN"), cancellable = true)
                private void avoid(BlockGetter level, int x, int y, int z, Mob mob,
                                   CallbackInfoReturnable<PathType> cir) {
                    if (mob != null && level != null) {
                        cir.setReturnValue(PathType.BLOCKED);
                    }
                }
            }
        """.trimIndent()
        val out = pass.applyWave5MixinMigrations(src)
        assertTrue(out.contains("""method = "getPathType(Lnet/minecraft/world/level/pathfinder/PathfindingContext;III)Lnet/minecraft/world/level/pathfinder/PathType;""""), out)
        assertTrue(out.contains("public abstract class DangerPathMixin extends net.minecraft.world.level.pathfinder.NodeEvaluator"), out)
        assertFalse(out.contains("@org.spongepowered.asm.mixin.Shadow"), out)
        assertTrue(out.contains("net.minecraft.world.level.pathfinder.PathfindingContext modporterPathCtx"), out)
        assertTrue(out.contains("net.minecraft.world.level.BlockGetter level = modporterPathCtx.level();"), out)
        assertTrue(out.contains("net.minecraft.world.entity.Mob mob = this.mob;"), out)
        assertFalse(out.contains("BlockPathTypes"), out)
    }

    @Test
    fun `migrates isBed Entity parameter and Block use to useItemOn with fail-closed checks`() {
        val bedSrc = """
            package com.example.mixin;
            import com.example.CustomBedBlock;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.BlockHitResult;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            @Mixin(CustomBedBlock.class)
            public abstract class BedMixin {
                @Inject(method = "isBed", at = @At("HEAD"), cancellable = true)
                private void checkBed(BlockState state, BlockGetter level, BlockPos pos, Entity entity,
                                      CallbackInfoReturnable<Boolean> cir) {
                    if (entity instanceof Player) cir.setReturnValue(true);
                }

                @Inject(method = "use", at = @At("HEAD"), cancellable = true)
                private void onUse(BlockState state, Level level, BlockPos pos, Player player,
                                   InteractionHand hand, BlockHitResult hit,
                                   CallbackInfoReturnable<InteractionResult> cir) {
                    if (player.getItemInHand(hand).isEmpty()) {
                        cir.setReturnValue(InteractionResult.SUCCESS);
                    }
                }
            }
        """.trimIndent()
        val out = pass.applyWave5MixinMigrations(bedSrc)
        assertTrue(out.contains("net.minecraft.world.entity.LivingEntity entity"), out)
        assertTrue(out.contains("""method = "useItemOn""""), out)
        assertTrue(out.contains("net.minecraft.world.item.ItemStack modporterUseStack, BlockState state"), out)
        assertTrue(out.contains("CallbackInfoReturnable<net.minecraft.world.ItemInteractionResult> cir"), out)
        assertTrue(out.contains("net.minecraft.world.ItemInteractionResult.SUCCESS"), out)

        // Negative: unmappable cir use leaves use untouched
        val unsafeUse = bedSrc.replace("cir.setReturnValue(InteractionResult.SUCCESS);", "cir.cancel();")
        val unsafeOut = pass.applyWave5MixinMigrations(unsafeUse)
        assertTrue(unsafeOut.contains("""method = "use""""), unsafeOut)
        assertFalse(unsafeOut.contains("useItemOn"), unsafeOut)
    }

    @Test
    fun `migrates Item legacy food mixins to cached DataComponentMap overlay and widens setupRotations`() {
        val foodSrc = """
            package com.example.mixin;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.Item;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            @Mixin(Item.class)
            public abstract class EdibleCakeMixin {
                private static final FoodProperties FOOD = new FoodProperties.Builder().nutrition(4).saturationModifier(0.5f).build();

                @Inject(method = "isEdible", at = @At("HEAD"), cancellable = true)
                private void edible(CallbackInfoReturnable<Boolean> cir) {
                    cir.setReturnValue(true);
                }

                @Inject(method = "getFoodProperties", at = @At("HEAD"), cancellable = true)
                private void props(CallbackInfoReturnable<FoodProperties> cir) {
                    cir.setReturnValue(FOOD);
                }
            }
        """.trimIndent()
        val out = pass.applyWave5MixinMigrations(foodSrc)
        assertFalse(out.contains("""method = "isEdible""""), out)
        assertFalse(out.contains("""method = "getFoodProperties""""), out)
        assertFalse(out.contains("components()Lnet/minecraft/core/component/DataComponentMap;"), out)
        assertTrue(out.contains("public net.minecraft.world.food.FoodProperties getFoodProperties("), out)
        assertTrue(out.contains("""method = "getUseAnimation(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/UseAnim;""""), out)
        assertTrue(out.contains("modporter\$legacyIsEdible()"), out)
        assertTrue(out.contains("modporter\$legacyFoodProperties()"), out)
        assertTrue(out.contains("stack.get(net.minecraft.core.component.DataComponents.FOOD)"), out)

        val rendererSrc = """
            package com.example.mixin;
            import com.example.CustomGeoRenderer;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(CustomGeoRenderer.class)
            public abstract class TiltMixin {
                @Inject(method = "setupRotations", at = @At("RETURN"), require = 0)
                private void tilt(LivingEntity entity, PoseStack poseStack, float ageInTicks,
                                  float rotationYaw, float partialTicks, CallbackInfo ci) {}
            }
        """.trimIndent()
        val rotOut = pass.applyWave5MixinMigrations(rendererSrc)
        assertTrue(rotOut.contains("float partialTicks, float modporterScale, CallbackInfo ci"), rotOut)
    }

    @Test
    fun `rewrites subclass SynchedEntityData defineId owner from superclass to declaring subclass`() {
        val positive = """
            package com.example.entity;
            import com.other.ExternalMob;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.EntityDataSerializers;
            import net.minecraft.network.syncher.SynchedEntityData;

            public class SubMob extends ExternalMob {
                private static final EntityDataAccessor<Boolean> DATA_FLAG =
                        SynchedEntityData.defineId(ExternalMob.class, EntityDataSerializers.BOOLEAN);
                private static final EntityDataAccessor<Boolean> DATA_UNRELATED =
                        SynchedEntityData.defineId(OtherMob.class, EntityDataSerializers.BOOLEAN);
                private static final EntityDataAccessor<Boolean> DATA_NOT_DEFINED =
                        SynchedEntityData.defineId(ExternalMob.class, EntityDataSerializers.BOOLEAN);
                private static final EntityDataAccessor<Boolean> DATA_ALREADY_OWNED =
                        SynchedEntityData.defineId(SubMob.class, EntityDataSerializers.BOOLEAN);

                @Override
                protected void defineSynchedData(SynchedEntityData.Builder builder) {
                    super.defineSynchedData(builder);
                    builder.define(DATA_FLAG, false);
                    builder.define(DATA_UNRELATED, false);
                    builder.define(DATA_ALREADY_OWNED, false);
                }
            }
        """.trimIndent()
        val out = migrateSubclassSynchedDataDefineIdOwners(positive, JavaInheritanceIndex.EMPTY)
        assertTrue(out.contains("DATA_FLAG =\n            SynchedEntityData.defineId(SubMob.class, EntityDataSerializers.BOOLEAN);"), out)
        assertTrue(out.contains("SynchedEntityData.defineId(OtherMob.class, EntityDataSerializers.BOOLEAN)"), out)
        assertTrue(out.contains("DATA_NOT_DEFINED =\n            SynchedEntityData.defineId(ExternalMob.class, EntityDataSerializers.BOOLEAN);"), out)
        assertTrue(out.contains("DATA_ALREADY_OWNED =\n            SynchedEntityData.defineId(SubMob.class, EntityDataSerializers.BOOLEAN);"), out)
    }
}
