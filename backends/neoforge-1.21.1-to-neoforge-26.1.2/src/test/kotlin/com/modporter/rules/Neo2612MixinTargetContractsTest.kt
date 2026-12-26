package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612MixinTargetContracts
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612MixinTargetContractsTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val root: Path,
        val units: Map<String, CompilationUnit>,
        val solver: CombinedTypeSolver,
        val parser: JavaParser
    )

    private fun project(name: String, sources: Map<String, String>, extraApi: Map<String, String> = emptyMap()): Fixture {
        val root = temp.resolve(name)
        val apiRoot = root.resolve("api")
        val srcRoot = root.resolve("src/main/java")
        root.resolve("src/main/resources/META-INF").createDirectories()
        root.resolve("src/main/resources/META-INF/neoforge.mods.toml").writeText("""
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="sample"
            version="1.0"
        """.trimIndent() + "\n")
        for ((rel, text) in stubApi() + extraApi) {
            apiRoot.resolve(rel).also { it.parent.createDirectories() }.writeText(text.trimIndent() + "\n")
        }
        val files = linkedMapOf<String, Path>()
        for ((rel, text) in sources) {
            val file = srcRoot.resolve(rel).also { it.parent.createDirectories() }
            file.writeText(text.trimIndent() + "\n")
            files[rel] = file
        }
        val solver = CombinedTypeSolver(
            ReflectionTypeSolver(),
            JavaParserTypeSolver(apiRoot),
            JavaParserTypeSolver(srcRoot)
        )
        val parser = JavaParser(
            ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(JavaSymbolSolver(solver))
        )
        val units = files.mapValues { (_, path) ->
            val res = parser.parse(path)
            assertTrue(res.isSuccessful, "Parse failed for $path: ${res.problems}")
            res.result.orElseThrow()
        }
        return Fixture(root, units, solver, parser)
    }

    private fun apply(fixture: Fixture, mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()): Pair<Map<String, String>, Neo2612MixinTargetContracts> {
        val rule = Neo2612MixinTargetContracts(fixture.root, fixture.units.values.toList(), fixture.solver, mixins)
        fixture.units.values.forEach { unit -> rule.plan(unit).forEach { it() } }
        val targetParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val printed = fixture.units.mapValues { (_, unit) ->
            Neo2612PrintedSource.printVerified(unit, targetParser, true) { unit.toString() }.source
        }
        return printed to rule
    }

    @Test
    fun `migrates descriptionId accessors, propagatesSkylightDown invoker, RegistryDataLoader, GameRenderer, and StructureTemplate mixins without reflection`() {
        val fixture = project(
            "positive-mixins",
            mapOf(
                "fixture/AccessorBlock.java" to """
                    package fixture;
                    import net.minecraft.world.level.block.Block;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(Block.class)
                    public interface AccessorBlock {
                        @Accessor("descriptionId")
                        void sample${'$'}setDescriptionId(String id);
                    }
                """,
                "fixture/AccessorItem.java" to """
                    package fixture;
                    import net.minecraft.world.item.Item;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(Item.class)
                    public interface AccessorItem {
                        @Accessor("descriptionId")
                        void sample${'$'}setDescriptionId(String id);
                    }
                """,
                "fixture/InvokerBlockBehaviour.java" to """
                    package fixture;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.level.BlockGetter;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    import net.minecraft.world.level.block.state.BlockState;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Invoker;
                    @Mixin(BlockBehaviour.class)
                    public interface InvokerBlockBehaviour {
                        @Invoker("propagatesSkylightDown")
                        boolean sample${'$'}propagatesSkylightDown(BlockState state, BlockGetter getter, BlockPos pos);
                    }
                """,
                "fixture/BlockCaller.java" to """
                    package fixture;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.level.BlockGetter;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class BlockCaller {
                        public static boolean check(Object block, BlockState state, BlockGetter getter, BlockPos pos) {
                            return ((InvokerBlockBehaviour) block).sample${'$'}propagatesSkylightDown(state, getter, pos);
                        }
                    }
                """,
                "fixture/RegistryDataLoaderMixin.java" to """
                    package fixture;
                    import com.mojang.serialization.Decoder;
                    import java.util.Map;
                    import net.minecraft.core.WritableRegistry;
                    import net.minecraft.resources.RegistryDataLoader;
                    import net.minecraft.resources.RegistryOps;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.server.packs.resources.ResourceManager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(RegistryDataLoader.class)
                    public class RegistryDataLoaderMixin {
                        @Inject(method = "loadContentsFromManager", at = @At("RETURN"))
                        private static <E> void onLoad(ResourceManager manager, RegistryOps.RegistryInfoLookup lookup, WritableRegistry<E> registry, Decoder<E> decoder, Map<ResourceKey<?>, Exception> failed, CallbackInfo ci) {
                            registry.toString();
                        }
                    }
                """,
                "fixture/GameRenderMixin.java" to """
                    package fixture;
                    import net.minecraft.client.DeltaTracker;
                    import net.minecraft.client.renderer.GameRenderer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(GameRenderer.class)
                    public class GameRenderMixin {
                        @Inject(method = "render", at = @At(target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", value = "INVOKE", shift = At.Shift.AFTER))
                        private void onRender(DeltaTracker tracker, boolean renderLevel, CallbackInfo ci) {}
                    }
                """,
                "fixture/StructureTemplateMixin.java" to """
                    package fixture;
                    import net.minecraft.world.level.ServerLevelAccessor;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    @Mixin(StructureTemplate.class)
                    public class StructureTemplateMixin {
                        @ModifyVariable(
                            method = "placeInWorld(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/util/RandomSource;I)Z",
                            at = @At(value = "FIELD", target = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate${'$'}StructureBlockInfo;nbt:Lnet/minecraft/nbt/CompoundTag;", ordinal = 0),
                            index = 22
                        )
                        private BlockState capture(BlockState state, ServerLevelAccessor accessor) {
                            return state;
                        }
                    }
                """
            )
        )
        val mixins = Neo2612GeneratedMixins()
        val (printed, _) = apply(fixture, mixins)

        val blockAcc = printed.getValue("fixture/AccessorBlock.java")
        assertContains(blockAcc, "@Mixin(net.minecraft.world.level.block.state.BlockBehaviour.class)")
        assertContains(blockAcc, "@org.spongepowered.asm.mixin.Mutable")

        val itemAcc = printed.getValue("fixture/AccessorItem.java")
        assertContains(itemAcc, "@org.spongepowered.asm.mixin.Mutable")

        val invoker = printed.getValue("fixture/InvokerBlockBehaviour.java")
        assertContains(invoker, "sample${'$'}propagatesSkylightDown(BlockState state)")
        assertFalse(invoker.contains("BlockGetter getter"))
        assertContains(printed.getValue("fixture/BlockCaller.java"), "sample${'$'}propagatesSkylightDown(state)")

        val regMixin = printed.getValue("fixture/RegistryDataLoaderMixin.java")
        assertContains(regMixin, "@Mixin(net.minecraft.resources.ResourceManagerRegistryLoadTask.class)")
        assertContains(regMixin, "modporter${'$'}onLoadContentsFromManager")
        assertContains(regMixin, "modporterFuture.thenRun")
        assertContains(regMixin, "@org.spongepowered.asm.mixin.Unique")
        assertEquals(2, mixins.registered(fixture.root).size)
        for (src in mixins.javaSources(fixture.root).values) {
            assertFalse(src.contains("java.lang.reflect"), "Generated mixin must not use reflection")
            assertFalse(src.contains("Class.forName"), "Generated mixin must not use reflection")
            assertFalse(src.contains("setAccessible"), "Generated mixin must not use reflection")
        }

        val gameRender = printed.getValue("fixture/GameRenderMixin.java")
        assertContains(gameRender, "Lnet/minecraft/util/profiling/ProfilerFiller;push(Ljava/lang/String;)V")
        assertContains(gameRender, "ordinal = 2")

        val structTpl = printed.getValue("fixture/StructureTemplateMixin.java")
        assertContains(structTpl, "index = 24")
        assertFalse(structTpl.contains("index = 22"))
    }

    @Test
    fun `refuses mixed Block accessor and unsupported RegistryDataLoader injections fail-closed`() {
        val mixedBlock = project(
            "negative-mixed-block",
            mapOf(
                "fixture/MixedBlockAccessor.java" to """
                    package fixture;
                    import net.minecraft.world.level.block.Block;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(Block.class)
                    public interface MixedBlockAccessor {
                        @Accessor("descriptionId")
                        void setDescriptionId(String id);
                        @Accessor("defaultBlockState")
                        Object getDefaultBlockState();
                    }
                """
            )
        )
        val err1 = assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(mixedBlock.root, mixedBlock.units.values.toList(), mixedBlock.solver, Neo2612GeneratedMixins())
        }
        assertContains(err1.message.orEmpty(), "mixes @Accessor(\"descriptionId\")")

        val badReg = project(
            "negative-bad-reg",
            mapOf(
                "fixture/BadRegistryMixin.java" to """
                    package fixture;
                    import com.mojang.serialization.Decoder;
                    import java.util.Map;
                    import net.minecraft.core.WritableRegistry;
                    import net.minecraft.resources.RegistryDataLoader;
                    import net.minecraft.resources.RegistryOps;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.server.packs.resources.ResourceManager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(RegistryDataLoader.class)
                    public class BadRegistryMixin {
                        @Inject(method = "loadContentsFromManager", at = @At("HEAD"))
                        private static <E> void onLoadHead(ResourceManager manager, RegistryOps.RegistryInfoLookup lookup, WritableRegistry<E> registry, Decoder<E> decoder, Map<ResourceKey<?>, Exception> failed, CallbackInfo ci) {}
                    }
                """
            )
        )
        val err2 = assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(badReg.root, badReg.units.values.toList(), badReg.solver, Neo2612GeneratedMixins())
        }
        assertContains(err2.message.orEmpty(), "only proven for @At(\"RETURN\")")
    }

    private fun stubApi(): Map<String, String> = mapOf(
        "org/spongepowered/asm/mixin/Mixin.java" to """
            package org.spongepowered.asm.mixin;
            public @interface Mixin { Class<?>[] value() default {}; }
        """,
        "org/spongepowered/asm/mixin/Mutable.java" to """
            package org.spongepowered.asm.mixin;
            public @interface Mutable {}
        """,
        "org/spongepowered/asm/mixin/Unique.java" to """
            package org.spongepowered.asm.mixin;
            public @interface Unique {}
        """,
        "org/spongepowered/asm/mixin/gen/Accessor.java" to """
            package org.spongepowered.asm.mixin.gen;
            public @interface Accessor { String value() default ""; }
        """,
        "org/spongepowered/asm/mixin/gen/Invoker.java" to """
            package org.spongepowered.asm.mixin.gen;
            public @interface Invoker { String value() default ""; }
        """,
        "org/spongepowered/asm/mixin/injection/At.java" to """
            package org.spongepowered.asm.mixin.injection;
            public @interface At {
                String value();
                String target() default "";
                int ordinal() default -1;
                Shift shift() default Shift.NONE;
                enum Shift { NONE, BEFORE, AFTER, BY }
            }
        """,
        "org/spongepowered/asm/mixin/injection/Inject.java" to """
            package org.spongepowered.asm.mixin.injection;
            public @interface Inject {
                String[] method();
                At[] at();
                boolean cancellable() default false;
            }
        """,
        "org/spongepowered/asm/mixin/injection/ModifyVariable.java" to """
            package org.spongepowered.asm.mixin.injection;
            public @interface ModifyVariable {
                String[] method();
                At at();
                int index() default -1;
            }
        """,
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to """
            package org.spongepowered.asm.mixin.injection.callback;
            public class CallbackInfo { public CallbackInfo(String name, boolean cancellable) {} }
        """,
        "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
            package net.minecraft.world.level.block.state;
            public abstract class BlockBehaviour {}
        """,
        "net/minecraft/world/level/block/Block.java" to """
            package net.minecraft.world.level.block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            public class Block extends BlockBehaviour {}
        """,
        "net/minecraft/world/level/block/state/BlockState.java" to """
            package net.minecraft.world.level.block.state;
            public class BlockState {}
        """,
        "net/minecraft/world/level/BlockGetter.java" to """
            package net.minecraft.world.level;
            public interface BlockGetter {}
        """,
        "net/minecraft/world/level/ServerLevelAccessor.java" to """
            package net.minecraft.world.level;
            public interface ServerLevelAccessor {}
        """,
        "net/minecraft/core/BlockPos.java" to """
            package net.minecraft.core;
            public class BlockPos {}
        """,
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            public class Item {}
        """,
        "net/minecraft/resources/RegistryDataLoader.java" to """
            package net.minecraft.resources;
            public class RegistryDataLoader {}
        """,
        "net/minecraft/resources/RegistryOps.java" to """
            package net.minecraft.resources;
            public class RegistryOps { public interface RegistryInfoLookup {} }
        """,
        "net/minecraft/resources/ResourceKey.java" to """
            package net.minecraft.resources;
            public class ResourceKey<T> {}
        """,
        "net/minecraft/core/WritableRegistry.java" to """
            package net.minecraft.core;
            public interface WritableRegistry<T> {}
        """,
        "com/mojang/serialization/Decoder.java" to """
            package com.mojang.serialization;
            public interface Decoder<A> {}
        """,
        "net/minecraft/server/packs/resources/ResourceManager.java" to """
            package net.minecraft.server.packs.resources;
            public interface ResourceManager {}
        """,
        "net/minecraft/client/DeltaTracker.java" to """
            package net.minecraft.client;
            public interface DeltaTracker {}
        """,
        "net/minecraft/client/renderer/GameRenderer.java" to """
            package net.minecraft.client.renderer;
            public class GameRenderer {}
        """,
        "net/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate.java" to """
            package net.minecraft.world.level.levelgen.structure.templatesystem;
            public class StructureTemplate {}
        """,
        "net/minecraft/client/renderer/block/BlockRenderDispatcher.java" to """
            package net.minecraft.client.renderer.block;
            public class BlockRenderDispatcher {}
        """,
        "net/minecraft/world/level/BlockAndTintGetter.java" to """
            package net.minecraft.world.level;
            public interface BlockAndTintGetter extends BlockGetter {}
        """,
        "com/mojang/blaze3d/vertex/PoseStack.java" to """
            package com.mojang.blaze3d.vertex;
            public class PoseStack {}
        """,
        "com/mojang/blaze3d/vertex/VertexConsumer.java" to """
            package com.mojang.blaze3d.vertex;
            public interface VertexConsumer {}
        """
    )

    @Test
    fun `BlockRenderDispatcher renderBreakingTexture mixin migrates to LevelRenderer extractBlockDestroyAnimation and refuses PoseStack reads`() {
        val unitRel = "com/example/HideBreakMixin.java"
        val p = project(
            "brd-ok",
            mapOf(
                unitRel to """
                    package com.example;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import com.mojang.blaze3d.vertex.VertexConsumer;
                    import net.minecraft.client.renderer.block.BlockRenderDispatcher;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.level.BlockAndTintGetter;
                    import net.minecraft.world.level.block.state.BlockState;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(BlockRenderDispatcher.class)
                    public class HideBreakMixin {
                        @Inject(
                            method = "renderBreakingTexture(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V",
                            at = @At("HEAD"),
                            cancellable = true
                        )
                        private void hide(BlockState state, BlockPos pos, BlockAndTintGetter level, PoseStack poseStack, VertexConsumer consumer, CallbackInfo ci) {
                            if (level != null && state != null && pos != null) {
                                ci.cancel();
                            }
                        }
                    }
                """
            )
        )
        val (printed, _) = apply(p)
        val out = printed.getValue(unitRel)
        assertContains(out, "@Mixin(net.minecraft.client.renderer.LevelRenderer.class)")
        assertContains(out, "@org.spongepowered.asm.mixin.Shadow")
        assertContains(out, "private net.minecraft.client.multiplayer.ClientLevel level;")
        assertContains(out, "method = \"extractBlockDestroyAnimation(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V\"")
        assertContains(out, "modporterRenderState.blockBreakingRenderStates.removeIf(")
        assertContains(out, "modporterBreakState.blockState()")
        assertContains(out, "modporterBreakState.blockPos()")
        assertContains(out, "return true;")
        assertFalse("BlockRenderDispatcher" in out, out)
        assertFalse("PoseStack" in out, out)

        val bad = project(
            "brd-bad",
            mapOf(
                unitRel to """
                    package com.example;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import com.mojang.blaze3d.vertex.VertexConsumer;
                    import net.minecraft.client.renderer.block.BlockRenderDispatcher;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.level.BlockAndTintGetter;
                    import net.minecraft.world.level.block.state.BlockState;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(BlockRenderDispatcher.class)
                    public class HideBreakMixin {
                        @Inject(method = "renderBreakingTexture(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V", at = @At("HEAD"), cancellable = true)
                        private void hide(BlockState state, BlockPos pos, BlockAndTintGetter level, PoseStack poseStack, VertexConsumer consumer, CallbackInfo ci) {
                            poseStack.toString();
                            ci.cancel();
                        }
                    }
                """
            )
        )
        val err = assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(bad.root, bad.units.values.toList(), bad.solver, Neo2612GeneratedMixins())
        }
        assertContains(err.message.orEmpty(), "PoseStack/VertexConsumer/ModelData")
    }

    @Test
    fun `TrunkPlacer setDirtAt mixin migrates to placeBelowTrunkBlock with WorldGenLevel and refuses parameter reassignment`() {
        val extraApi = mapOf(
            "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource {}",
            "net/minecraft/world/level/LevelSimulatedReader.java" to "package net.minecraft.world.level; public interface LevelSimulatedReader {}",
            "net/minecraft/world/level/WorldGenLevel.java" to "package net.minecraft.world.level; public interface WorldGenLevel extends LevelSimulatedReader {}",
            "net/minecraft/world/level/levelgen/feature/configurations/TreeConfiguration.java" to "package net.minecraft.world.level.levelgen.feature.configurations; public class TreeConfiguration {}",
            "net/minecraft/world/level/levelgen/feature/trunkplacers/TrunkPlacer.java" to "package net.minecraft.world.level.levelgen.feature.trunkplacers; public abstract class TrunkPlacer {}"
        )
        val unitRel = "com/example/TreeDirtMixin.java"
        val p = project(
            "trunk-ok",
            mapOf(
                unitRel to """
                    package com.example;
                    import java.util.function.BiConsumer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.util.RandomSource;
                    import net.minecraft.world.level.LevelSimulatedReader;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
                    import net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(TrunkPlacer.class)
                    public class TreeDirtMixin {
                        @Inject(at = @At("HEAD"), method = "setDirtAt", cancellable = true)
                        private static void named(LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> setter, RandomSource random, BlockPos pos, TreeConfiguration config, CallbackInfo ci) {
                            ci.cancel();
                        }
                        @Inject(at = @At("HEAD"), method = "setDirtAt(Lnet/minecraft/world/level/LevelSimulatedReader;Ljava/util/function/BiConsumer;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/feature/configurations/TreeConfiguration;)V", cancellable = true)
                        private static void desc(LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> setter, RandomSource random, BlockPos pos, TreeConfiguration config, CallbackInfo ci) {
                            ci.cancel();
                        }
                    }
                """
            ),
            extraApi
        )
        val (printed, _) = apply(p)
        val out = printed.getValue(unitRel)
        assertContains(out, "method = \"placeBelowTrunkBlock\"")
        assertContains(out, "method = \"placeBelowTrunkBlock(Lnet/minecraft/world/level/WorldGenLevel;Ljava/util/function/BiConsumer;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/feature/configurations/TreeConfiguration;)V\"")
        assertContains(out, "net.minecraft.world.level.WorldGenLevel level")

        val bad = project(
            "trunk-bad",
            mapOf(
                unitRel to """
                    package com.example;
                    import java.util.function.BiConsumer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.util.RandomSource;
                    import net.minecraft.world.level.LevelSimulatedReader;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
                    import net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(TrunkPlacer.class)
                    public class TreeDirtMixin {
                        @Inject(at = @At("HEAD"), method = "setDirtAt", cancellable = true)
                        private static void badAssign(LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> setter, RandomSource random, BlockPos pos, TreeConfiguration config, CallbackInfo ci) {
                            level = null;
                            ci.cancel();
                        }
                    }
                """
            ),
            extraApi
        )
        val err = assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(bad.root, bad.units.values.toList(), bad.solver, Neo2612GeneratedMixins())
        }
        assertContains(err.message.orEmpty(), "reassigns LevelSimulatedReader parameter")

        val unrelated = project(
            "trunk-unrelated",
            mapOf(
                unitRel to """
                    package com.example;
                    import java.util.function.BiConsumer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.util.RandomSource;
                    import net.minecraft.world.level.LevelSimulatedReader;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(OtherClass.class)
                    public class TreeDirtMixin {
                        @Inject(at = @At("HEAD"), method = "setDirtAt", cancellable = true)
                        private static void named(LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> setter, RandomSource random, BlockPos pos, TreeConfiguration config, CallbackInfo ci) {
                            ci.cancel();
                        }
                    }
                """
            ),
            extraApi + ("com/example/OtherClass.java" to "package com.example; public class OtherClass {}")
        )
        val (unrelatedOut, _) = apply(unrelated)
        val unrelatedText = unrelatedOut.getValue(unitRel)
        assertContains(unrelatedText, "method = \"setDirtAt\"")
        assertFalse(unrelatedText.contains("placeBelowTrunkBlock"))
        assertFalse(unrelatedText.contains("WorldGenLevel"))

        val shadowed = project(
            "trunk-shadowed",
            mapOf(
                unitRel to """
                    package com.example;
                    import java.util.function.BiConsumer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.util.RandomSource;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
                    import net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(TrunkPlacer.class)
                    public class TreeDirtMixin {
                        @Inject(at = @At("HEAD"), method = "setDirtAt", cancellable = true)
                        private static void shadowed(com.example.LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> setter, RandomSource random, BlockPos pos, TreeConfiguration config, CallbackInfo ci) {
                            ci.cancel();
                        }
                    }
                """,
                "com/example/LevelSimulatedReader.java" to "package com.example; public interface LevelSimulatedReader {}"
            ),
            extraApi
        )
        val shadowedErr = assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(shadowed.root, shadowed.units.values.toList(), shadowed.solver, Neo2612GeneratedMixins())
        }
        assertContains(shadowedErr.message.orEmpty(), "parameter 0 must be LevelSimulatedReader or WorldGenLevel")
    }

    @Test
    fun `V3818_3 ModifyArg on DSL optionalFields migrates to optionalFieldsLazy with Map-Pair adapter and refuses non-array signature`() {
        val extraApi = mapOf(
            "org/spongepowered/asm/mixin/injection/ModifyArg.java" to "package org.spongepowered.asm.mixin.injection; public @interface ModifyArg { String[] method(); At at(); }",
            "com/llamalad7/mixinextras/sugar/Local.java" to "package com.llamalad7.mixinextras.sugar; public @interface Local { boolean argsOnly() default false; }",
            "com/mojang/datafixers/schemas/Schema.java" to "package com.mojang.datafixers.schemas; public class Schema {}",
            "com/mojang/datafixers/types/templates/TypeTemplate.java" to "package com.mojang.datafixers.types.templates; public interface TypeTemplate {}",
            "com/mojang/datafixers/util/Pair.java" to "package com.mojang.datafixers.util; public class Pair<F, S> { public F getFirst() { return null; } public S getSecond() { return null; } public static <F, S> Pair<F, S> of(F f, S s) { return null; } }",
            "net/minecraft/util/datafix/schemas/V3818_3.java" to "package net.minecraft.util.datafix.schemas; public class V3818_3 {}"
        )
        val unitRel = "com/example/V3818Mixin.java"
        val p = project(
            "v3818-ok",
            mapOf(
                unitRel to """
                    package com.example;
                    import com.llamalad7.mixinextras.sugar.Local;
                    import com.mojang.datafixers.schemas.Schema;
                    import com.mojang.datafixers.types.templates.TypeTemplate;
                    import com.mojang.datafixers.util.Pair;
                    import net.minecraft.util.datafix.schemas.V3818_3;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(V3818_3.class)
                    public class V3818Mixin {
                        @ModifyArg(
                            method = "lambda${'$'}registerTypes${'$'}0",
                            at = @At(value = "INVOKE", target = "Lcom/mojang/datafixers/DSL;optionalFields([Lcom/mojang/datafixers/util/Pair;)Lcom/mojang/datafixers/types/templates/TypeTemplate;")
                        )
                        private static Pair<String, TypeTemplate>[] addExtra(Pair<String, TypeTemplate>[] components, @Local(argsOnly = true) Schema schema) {
                            return components;
                        }
                    }
                """
            ),
            extraApi
        )
        val (printed, _) = apply(p)
        val out = printed.getValue(unitRel)
        assertContains(out, "target = \"Lcom/mojang/datafixers/DSL;optionalFieldsLazy(Ljava/util/Map;)Lcom/mojang/datafixers/types/templates/TypeTemplate;\"")
        assertContains(out, "java.util.Map<java.lang.String, java.util.function.Supplier<com.mojang.datafixers.types.templates.TypeTemplate>>")
        assertContains(out, "java.util.LinkedHashMap<java.lang.String, java.util.function.Supplier<com.mojang.datafixers.types.templates.TypeTemplate>>")
        assertContains(out, "@Local(argsOnly = true) Schema schema")

        val bad = project(
            "v3818-bad",
            mapOf(
                unitRel to """
                    package com.example;
                    import net.minecraft.util.datafix.schemas.V3818_3;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(V3818_3.class)
                    public class V3818Mixin {
                        @ModifyArg(
                            method = "lambda${'$'}registerTypes${'$'}0",
                            at = @At(value = "INVOKE", target = "Lcom/mojang/datafixers/DSL;optionalFields([Lcom/mojang/datafixers/util/Pair;)Lcom/mojang/datafixers/types/templates/TypeTemplate;")
                        )
                        private static Object badSig(Object single) {
                            return single;
                        }
                    }
                """
            ),
            extraApi
        )
        val err = assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(bad.root, bad.units.values.toList(), bad.solver, Neo2612GeneratedMixins())
        }
        assertContains(err.message.orEmpty(), "must take and return Pair<String, TypeTemplate>[]")

        val unrelated = project(
            "v3818-unrelated",
            mapOf(
                unitRel to """
                    package com.example;
                    import com.mojang.datafixers.types.templates.TypeTemplate;
                    import com.mojang.datafixers.util.Pair;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(OtherSchema.class)
                    public class V3818Mixin {
                        @ModifyArg(
                            method = "lambda${'$'}registerTypes${'$'}0",
                            at = @At(value = "INVOKE", target = "Lcom/mojang/datafixers/DSL;optionalFields([Lcom/mojang/datafixers/util/Pair;)Lcom/mojang/datafixers/types/templates/TypeTemplate;")
                        )
                        private static Pair<String, TypeTemplate>[] addExtra(Pair<String, TypeTemplate>[] components) {
                            return components;
                        }
                    }
                """
            ),
            extraApi + ("com/example/OtherSchema.java" to "package com.example; public class OtherSchema {}")
        )
        val (unrelatedOut, _) = apply(unrelated)
        val unrelatedText = unrelatedOut.getValue(unitRel)
        assertContains(unrelatedText, "DSL;optionalFields([Lcom/mojang/datafixers/util/Pair;)Lcom/mojang/datafixers/types/templates/TypeTemplate;")
        assertFalse(unrelatedText.contains("optionalFieldsLazy"))

        val shadowed = project(
            "v3818-shadowed",
            mapOf(
                unitRel to """
                    package com.example;
                    import com.mojang.datafixers.types.templates.TypeTemplate;
                    import net.minecraft.util.datafix.schemas.V3818_3;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin(V3818_3.class)
                    public class V3818Mixin {
                        @ModifyArg(
                            method = "lambda${'$'}registerTypes${'$'}0",
                            at = @At(value = "INVOKE", target = "Lcom/mojang/datafixers/DSL;optionalFields([Lcom/mojang/datafixers/util/Pair;)Lcom/mojang/datafixers/types/templates/TypeTemplate;")
                        )
                        private static com.example.Pair<String, TypeTemplate>[] shadowedPair(com.example.Pair<String, TypeTemplate>[] components) {
                            return components;
                        }
                    }
                """,
                "com/example/Pair.java" to "package com.example; public class Pair<F, S> {}"
            ),
            extraApi
        )
        val shadowedErr = assertFailsWith<IllegalArgumentException> {
            Neo2612MixinTargetContracts(shadowed.root, shadowed.units.values.toList(), shadowed.solver, Neo2612GeneratedMixins())
        }
        assertContains(shadowedErr.message.orEmpty(), "must take and return Pair<String, TypeTemplate>[]")
    }
}
