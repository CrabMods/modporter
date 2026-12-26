package com.modporter.rules

import com.github.javaparser.ast.body.MethodDeclaration
import com.modporter.rules.neoforge1211to2612.Neo2612MixinTargetMethods
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class Neo2612MixinTargetMethodsTest {
    @TempDir lateinit var temp: Path

    private fun source(descriptor: Boolean = false, targetShape: Boolean = false) = """
        package example;
        @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.level.block.SweetBerryBushBlock.class)
        abstract class SweetMixin {
            @org.spongepowered.asm.mixin.injection.Inject(method = "${if (descriptor) "entityInside(Lnet/minecraft/world/level/block/state/BlockState;)V" else "entityInside"}",
                at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
            private void caught(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.Level level,
                    net.minecraft.core.BlockPos pos, net.minecraft.world.entity.Entity entity,
                    ${if (targetShape) "net.minecraft.world.entity.InsideBlockEffectApplier effectApplier, boolean isPrecise," else ""}
                    org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
                int modporterArg4 = 0; int modporterArg5 = modporterArg4;
            }
        }
    """

    @Test fun `SweetBerryBush injector retains old parameters and body while inserting collision safe target arguments`() {
        val fixture = blockMigrationFixture(temp, "mixin", mapOf("example/SweetMixin.java" to source()))
        val unit = fixture.units.single()
        val method = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "caught" }
        val original = method.parameters.toList()
        val body = method.body.orElseThrow()
        val planner = Neo2612MixinTargetMethods()

        planner.plan(unit).forEach { it() }
        val printed = fixture.printed().single()
        assertPrintMatches(unit, printed)

        assertSame(body, method.body.orElseThrow())
        original.take(4).forEachIndexed { index, parameter -> assertSame(parameter, method.parameters[index]) }
        assertEquals("net.minecraft.world.entity.InsideBlockEffectApplier", method.parameters[4].typeAsString)
        assertEquals("modporterArg4_", method.parameters[4].nameAsString)
        assertEquals("boolean", method.parameters[5].typeAsString)
        assertEquals("modporterArg5_", method.parameters[5].nameAsString)
        assertSame(original[4], method.parameters[6])
        assertEquals(1, planner.notes().size)
        assertContains(planner.notes().single().text, "InsideBlockEffectApplier")

        val before = fixture.printed().single()
        val second = Neo2612MixinTargetMethods()
        assertTrue(second.plan(unit).isEmpty())
        assertTrue(second.notes().isEmpty())
        assertEquals(before, fixture.printed().single())
    }

    @Test fun `already target shaped injector remains byte stable`() {
        val fixture = blockMigrationFixture(temp, "target", mapOf("example/SweetMixin.java" to source(targetShape = true)))
        val before = fixture.printed().single()
        val planner = Neo2612MixinTargetMethods()
        assertTrue(planner.plan(fixture.units.single()).isEmpty())
        assertEquals(before, fixture.printed().single())
        assertTrue(planner.notes().isEmpty())
    }

    @Test fun `descriptor qualified injector refuses before mutation`() {
        val fixture = blockMigrationFixture(temp, "descriptor", mapOf("example/SweetMixin.java" to source(descriptor = true)))
        val before = fixture.printed().single()
        assertFailsWith<IllegalArgumentException> { Neo2612MixinTargetMethods().plan(fixture.units.single()) }
        assertEquals(before, fixture.printed().single())
    }

    @Test fun `living entity knockback and lava callbacks keep their invocation in the extracted methods`() {
        val fixture = blockMigrationFixture(temp, "living-hooks", mapOf(
            "com/llamalad7/mixinextras/injector/WrapWithCondition.java" to """
                package com.llamalad7.mixinextras.injector;
                import org.spongepowered.asm.mixin.injection.At;
                public @interface WrapWithCondition { String method(); At at(); }
            """.trimIndent(),
            "example/LivingMixin.java" to """
                package example;
                import com.llamalad7.mixinextras.injector.WrapWithCondition;
                import net.minecraft.world.entity.LivingEntity;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.Inject;
                import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                @Mixin(LivingEntity.class)
                abstract class LivingMixin {
                    @WrapWithCondition(method = "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
                    private boolean guard(LivingEntity entity, double power, double x, double z) {
                        return power > 0;
                    }
                    @Inject(method = "travel(Lnet/minecraft/world/phys/Vec3;)V",
                        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;getFluidJumpThreshold()D", shift = At.Shift.AFTER))
                    private void boost(CallbackInfo ci) {}
                }
            """.trimIndent()))
        val unit = fixture.units.single { it.primaryType.orElseThrow().nameAsString == "LivingMixin" }
        val planner = Neo2612MixinTargetMethods()

        planner.plan(unit).forEach { it() }

        val printed = fixture.printed().single { "abstract class LivingMixin" in it }
        assertPrintMatches(unit, printed)
        assertContains(printed, "hurtServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z")
        assertContains(printed, "return power > 0;")
        assertContains(printed, "travelInLava(Lnet/minecraft/world/phys/Vec3;DZD)V")
        assertContains(printed, "getFluidJumpThreshold()D")
        assertContains(printed, "shift = At.Shift.AFTER")
        assertTrue(Neo2612MixinTargetMethods().plan(unit).isEmpty())
    }

    @Test fun `creative slot redirect takes the new invocation receiver and keeps the original handler body`() {
        val fixture = blockMigrationFixture(temp, "creative", linkedMapOf(
            "net/minecraft/server/network/ServerGamePacketListenerImpl.java" to """
                package net.minecraft.server.network;
                public class ServerGamePacketListenerImpl {}
            """.trimIndent(),
            "net/minecraft/server/level/ServerPlayerGameMode.java" to """
                package net.minecraft.server.level;
                public class ServerPlayerGameMode { public boolean isCreative() { return false; } }
            """.trimIndent(),
            "example/CreativeMixin.java" to """
                package example;
                import net.minecraft.server.level.ServerPlayerGameMode;
                import net.minecraft.server.network.ServerGamePacketListenerImpl;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.Redirect;
                @Mixin(ServerGamePacketListenerImpl.class)
                class CreativeMixin {
                    @Redirect(method = "handleSetCreativeModeSlot", at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/server/level/ServerPlayerGameMode;isCreative()Z"))
                    private boolean redirect(final ServerPlayerGameMode gameMode) {
                        boolean modporterServerPlayer = false;
                        return gameMode.isCreative() || modporterServerPlayer;
                    }
                }
            """.trimIndent()
        ))
        val unit = fixture.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" }
        val planner = Neo2612MixinTargetMethods()
        planner.plan(unit).single().invoke()
        val printed = fixture.printed().single { "CreativeMixin" in it }
        assertPrintMatches(unit, printed)
        assertContains(printed, "ServerPlayer;hasInfiniteMaterials()Z")
        assertContains(printed, "ServerPlayer modporterServerPlayer_")
        assertContains(printed, "final net.minecraft.server.level.ServerPlayerGameMode gameMode = modporterServerPlayer_.gameMode;")
        assertContains(printed, "return gameMode.isCreative() || modporterServerPlayer;")
        assertTrue(Neo2612MixinTargetMethods().plan(unit).isEmpty())
    }

    @Test fun `creative item addition reads the original GameType through the target accessor`() {
        val fixture = blockMigrationFixture(temp, "creative-client", linkedMapOf(
            "net/minecraft/client/multiplayer/MultiPlayerGameMode.java" to """
                package net.minecraft.client.multiplayer;
                public class MultiPlayerGameMode {}
            """.trimIndent(),
            "net/minecraft/world/level/GameType.java" to """
                package net.minecraft.world.level;
                public enum GameType { SURVIVAL; public boolean isCreative() { return false; } }
            """.trimIndent(),
            "example/CreativeMixin.java" to """
                package example;
                import net.minecraft.client.multiplayer.MultiPlayerGameMode;
                import net.minecraft.world.level.GameType;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.Redirect;
                @Mixin(MultiPlayerGameMode.class)
                class CreativeMixin {
                    @Redirect(method = "handleCreativeModeItemAdd(Lnet/minecraft/world/item/ItemStack;I)V", at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/level/GameType;isCreative()Z"))
                    private boolean redirect(GameType gameMode) { return gameMode.isCreative(); }
                }
            """.trimIndent()
        ))
        val unit = fixture.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" }
        Neo2612MixinTargetMethods().plan(unit).single().invoke()
        val printed = fixture.printed().single { "CreativeMixin" in it }
        assertPrintMatches(unit, printed)
        assertContains(printed, "LocalPlayer;hasInfiniteMaterials()Z")
        assertContains(printed, "LocalPlayer modporterLocalPlayer")
        assertContains(printed.replace(Regex("\\s+"), ""), "gameMode=((net.minecraft.client.multiplayer.MultiPlayerGameMode)(Object)this).getPlayerMode();")
        assertContains(printed, "return gameMode.isCreative();")
    }

    @Test fun `FlowingFluid veto-only canPassThrough injector retargets to canMaybePassThrough and refuses unsafe shapes`() {
        val stubs = linkedMapOf(
            "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter {}",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP; }",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid {}",
            "net/minecraft/world/level/material/FluidState.java" to "package net.minecraft.world.level.material; public class FluidState {}",
            "net/minecraft/world/level/material/FlowingFluid.java" to "package net.minecraft.world.level.material; public abstract class FlowingFluid extends Fluid {}"
        )
        fun mixinSource(body: String = "if (dir == Direction.UP) return; cir.setReturnValue(false);") = """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.FlowingFluid;
            import net.minecraft.world.level.material.Fluid;
            import net.minecraft.world.level.material.FluidState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(FlowingFluid.class)
            public class SpreadMixin {
                @Inject(method = "canPassThrough(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/level/material/Fluid;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)Z", at = @At("HEAD"), cancellable = true)
                protected void blockSpread(BlockGetter level, Fluid fluid, BlockPos fromPos, BlockState fromState,
                        Direction dir, BlockPos toPos, BlockState toState, FluidState fluidState,
                        CallbackInfoReturnable<Boolean> cir) {
                    $body
                }
            }
        """.trimIndent()

        val fixture = blockMigrationFixture(temp, "flowing-ok", stubs + ("example/SpreadMixin.java" to mixinSource()))
        val unit = fixture.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" }
        val planner = Neo2612MixinTargetMethods()
        planner.plan(unit).single().invoke()
        val printed = fixture.printed().single { "SpreadMixin" in it }
        assertPrintMatches(unit, printed)
        assertContains(printed, "canMaybePassThrough(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/Direction;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)Z")
        assertTrue("Fluid fluid" !in printed, printed)
        assertTrue("import net.minecraft.world.level.material.Fluid;" !in printed, printed)
        assertEquals(1, planner.notes().size)
        // Idempotent rerun stays byte-stable.
        val rerun = Neo2612MixinTargetMethods()
        assertTrue(rerun.plan(unit).isEmpty())
        assertEquals(printed, fixture.printed().single { "SpreadMixin" in it })

        // Reading Fluid parameter refuses before mutating.
        val readFluid = blockMigrationFixture(temp, "flowing-read-fluid", stubs + ("example/SpreadMixin.java" to mixinSource("if (fluid != null) cir.setReturnValue(false);")))
        assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetMethods().plan(readFluid.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" })
        }
        // Returning true refuses before mutating.
        val returnTrue = blockMigrationFixture(temp, "flowing-true", stubs + ("example/SpreadMixin.java" to mixinSource("cir.setReturnValue(true);")))
        assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetMethods().plan(returnTrue.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" })
        }
    }

    private fun blockDropStubs(): Map<String, String> = linkedMapOf(
        "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
        "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel {}",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
        "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
        "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
        "net/minecraft/world/item/ItemInstance.java" to "package net.minecraft.world.item; public interface ItemInstance {}",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public final class ItemStack implements ItemInstance {}",
        "net/minecraft/world/level/block/Block.java" to """
            package net.minecraft.world.level.block;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemInstance;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class Block {
                public static List<ItemStack> getDrops(BlockState s, ServerLevel l, BlockPos p, BlockEntity be) { return List.of(); }
                public static List<ItemStack> getDrops(BlockState s, ServerLevel l, BlockPos p, BlockEntity be, Entity e, ItemInstance t) { return List.of(); }
            }
        """.trimIndent(),
        "org/spongepowered/asm/mixin/Shadow.java" to """
            package org.spongepowered.asm.mixin;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME)
            public @interface Shadow { String prefix() default "shadow${'$'}"; }
        """.trimIndent(),
        "org/spongepowered/asm/mixin/gen/Invoker.java" to """
            package org.spongepowered.asm.mixin.gen;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME)
            public @interface Invoker { String value() default ""; }
        """.trimIndent(),
        "org/spongepowered/asm/mixin/injection/Redirect.java" to """
            package org.spongepowered.asm.mixin.injection;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME)
            public @interface Redirect { String method(); At at(); }
        """.trimIndent()
    )

    @Test fun `Shadow 6-arg Block getDrops widens ItemStack parameter while keeping 4-arg overload and dropResources intact`() {
        val stubs = blockDropStubs()
        val fixture = blockMigrationFixture(temp, "shadow-getdrops", stubs + ("example/DropMixin.java" to """
            package example;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Block.class)
            public abstract class DropMixin {
                @Shadow
                public static List<ItemStack> getDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be) {
                    throw new AssertionError();
                }
                @Shadow
                public static List<ItemStack> getDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, ItemStack tool) {
                    throw new AssertionError();
                }
                @Inject(method = "dropResources(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
                private static void onDropResources(BlockState state, Level level, BlockPos pos, BlockEntity be, Entity entity, ItemStack tool, CallbackInfo ci) {
                    getDrops(state, (ServerLevel) level, pos, be, entity, tool);
                }
            }
        """.trimIndent()))
        val unit = fixture.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" }
        val planner = Neo2612MixinTargetMethods()
        planner.plan(unit).single().invoke()
        val printed = fixture.printed().single { "DropMixin" in it }
        assertPrintMatches(unit, printed)
        assertContains(printed, "net.minecraft.world.item.ItemInstance tool")
        assertContains(printed, "getDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be)")
        assertContains(printed, "Entity entity, ItemStack tool, CallbackInfo ci")
        assertEquals(1, planner.notes().size)

        val rerun = Neo2612MixinTargetMethods()
        assertTrue(rerun.plan(unit).isEmpty())
        assertTrue(rerun.notes().isEmpty())
        assertEquals(printed, fixture.printed().single { "DropMixin" in it })
    }

    @Test fun `Invoker 6-arg Block getDrops widens explicit descriptor and inferred method`() {
        val stubs = blockDropStubs()
        val fixture = blockMigrationFixture(temp, "invoker-getdrops", stubs + ("example/DropInvokerMixin.java" to """
            package example;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(Block.class)
            public interface DropInvokerMixin {
                @Invoker("getDrops(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;")
                static List<ItemStack> explicitDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, ItemStack tool) {
                    throw new AssertionError();
                }
                @Invoker
                static List<ItemStack> invokeGetDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, ItemStack tool) {
                    throw new AssertionError();
                }
            }
        """.trimIndent()))
        val unit = fixture.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" }
        val planner = Neo2612MixinTargetMethods()
        planner.plan(unit).forEach { it() }
        val printed = fixture.printed().single { "DropInvokerMixin" in it }
        assertPrintMatches(unit, printed)
        assertContains(printed, "Lnet/minecraft/world/item/ItemInstance;)Ljava/util/List;")
        assertContains(printed, "explicitDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, net.minecraft.world.item.ItemInstance tool)")
        assertContains(printed, "invokeGetDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, net.minecraft.world.item.ItemInstance tool)")
        assertEquals(2, planner.notes().size)

        val rerun = Neo2612MixinTargetMethods()
        assertTrue(rerun.plan(unit).isEmpty())
        assertEquals(printed, fixture.printed().single { "DropInvokerMixin" in it })
    }

    @Test fun `Inject 6-arg Block getDrops widens unused parameter and fails closed on unsafe shapes`() {
        val stubs = blockDropStubs()
        val okFixture = blockMigrationFixture(temp, "inject-getdrops-ok", stubs + ("example/DropInjectMixin.java" to """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(Block.class)
            public class DropInjectMixin {
                @Inject(method = "getDrops(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;", at = @At("HEAD"))
                private static void onGetDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, ItemStack tool, CallbackInfoReturnable<?> cir) {
                    if (pos == null) return;
                }
            }
        """.trimIndent()))
        val okUnit = okFixture.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" }
        Neo2612MixinTargetMethods().plan(okUnit).single().invoke()
        val printed = okFixture.printed().single { "DropInjectMixin" in it }
        assertPrintMatches(okUnit, printed)
        assertContains(printed, "Lnet/minecraft/world/item/ItemInstance;)Ljava/util/List;")
        assertContains(printed, "Entity entity, net.minecraft.world.item.ItemInstance tool, CallbackInfoReturnable<?> cir")
        assertTrue(Neo2612MixinTargetMethods().plan(okUnit).isEmpty())

        // Fails closed when @Inject reads widened parameter.
        val readParam = blockMigrationFixture(temp, "inject-getdrops-reads", stubs + ("example/DropInjectMixin.java" to """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(Block.class)
            public class DropInjectMixin {
                @Inject(method = "getDrops", at = @At("HEAD"))
                private static void onGetDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, ItemStack tool, CallbackInfoReturnable<?> cir) {
                    if (tool == null) return;
                }
            }
        """.trimIndent()))
        val readBefore = readParam.printed().single { "DropInjectMixin" in it }
        assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetMethods().plan(readParam.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" })
        }
        assertEquals(readBefore, readParam.printed().single { "DropInjectMixin" in it })

        // Fails closed on @Redirect targeting widened source descriptor.
        val redirectFixture = blockMigrationFixture(temp, "redirect-getdrops", stubs + ("example/DropRedirectMixin.java" to """
            package example;
            import net.minecraft.world.level.block.Block;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            @Mixin(Block.class)
            public class DropRedirectMixin {
                @Redirect(method = "getDrops(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;", at = @At("HEAD"))
                private void redirectDrops() {}
            }
        """.trimIndent()))
        assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetMethods().plan(redirectFixture.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" })
        }

        // Fails closed on multi-target @Mixin({Block.class, Object.class}).
        val multiTarget = blockMigrationFixture(temp, "shadow-multitarget", stubs + ("example/DropMixin.java" to """
            package example;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin({Block.class, Object.class})
            public abstract class DropMixin {
                @Shadow
                public static List<ItemStack> getDrops(BlockState state, ServerLevel level, BlockPos pos, BlockEntity be, Entity entity, ItemStack tool) {
                    throw new AssertionError();
                }
            }
        """.trimIndent()))
        assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetMethods().plan(multiTarget.units.single { it.packageDeclaration.orElseThrow().nameAsString == "example" })
        }
    }
}
