package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 isSolidRender(BlockGetter, BlockPos) is 26.1.2 isSolidRender() for states read from a live level. */
class Neo2612SolidRenderTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    private fun run(api: Path, source: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `level state occlusion reads drop their level and position with a note and other reads fail closed`() {
        val api = temp.resolve("api")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos { public BlockPos above() { return this; } }")
        put(api, "net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter { net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos); }")
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader extends BlockGetter {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public abstract class Level implements LevelReader {}")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public abstract class BlockBehaviour {
                public abstract static class BlockStateBase {
                    public boolean isSolidRender(net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) { return true; }
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState extends BlockBehaviour.BlockStateBase {}")
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/world/level/block/BushBlock.java", """
            package net.minecraft.world.level.block;
            public class BushBlock {
                protected boolean mayPlaceOn(net.minecraft.world.level.block.state.BlockState state,
                    net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) { return false; }
            }
        """.trimIndent())
        val plant = put(source, "src/main/java/example/Plant.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.BushBlock;
            import net.minecraft.world.level.block.state.BlockState;
            class Plant extends BushBlock {
                @Override protected boolean mayPlaceOn(BlockState floor, BlockGetter world, BlockPos below) {
                    return floor.isSolidRender(world, below);
                }
                public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
                    BlockState floor = level.getBlockState(pos);
                    return this.mayPlaceOn(floor, level, pos);
                }
            }
        """.trimIndent())
        val unsafe = put(source, "src/main/java/example/LoosePlant.java",
            plant.readText().replace("class Plant", "class LoosePlant").replace("mayPlaceOn(floor, level, pos)", "mayPlaceOn(state, level, pos)"))
        val accepted = put(source, "src/main/java/example/Mirror.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            class Mirror {
                boolean direct(Level level, BlockPos pos) { return level.getBlockState(pos.above()).isSolidRender(level, pos); }
                boolean local(Level level, BlockPos pos) {
                    BlockState state = level.getBlockState(pos);
                    return state.isSolidRender(level, pos);
                }
            }
        """.trimIndent())
        val refused = put(source, "src/main/java/example/Loose.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            class Loose {
                boolean anyState(BlockState state, Level level, BlockPos pos) { return state.isSolidRender(level, pos); }
            }
        """.trimIndent())
        val getter = put(source, "src/main/java/example/Getter.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            class Getter {
                boolean anyGetter(BlockGetter getter, BlockPos pos) { return getter.getBlockState(pos).isSolidRender(getter, pos); }
            }
        """.trimIndent())
        val effect = put(source, "src/main/java/example/Effect.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            class Effect {
                boolean moved(Level level, BlockPos pos) { return level.getBlockState(pos).isSolidRender(level, pos.above()); }
            }
        """.trimIndent())
        val first = run(api, source)
        assertTrue(first.errors.any { "Loose.java" in it && "not read from a live level" in it }, first.errors.joinToString())
        assertTrue(first.errors.any { "Getter.java" in it && "not a live level" in it }, first.errors.joinToString())
        assertTrue(first.errors.any { "Effect.java" in it && "not a plain name" in it }, first.errors.joinToString())
        assertTrue(first.errors.any { "LoosePlant.java" in it && "not a live level" in it }, first.errors.joinToString())
        refused.deleteExisting(); getter.deleteExisting(); effect.deleteExisting(); unsafe.deleteExisting()
        val result = run(api, source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = accepted.readText()
        assertTrue(text.contains("return level.getBlockState(pos.above()).isSolidRender();"), text)
        assertTrue(text.contains("return state.isSolidRender();"), text)
        val notes = result.notes.filter { it.section == "Block occlusion reads" }
        assertContains(plant.readText(), "return floor.isSolidRender();")
        assertEquals(3, notes.size, notes.joinToString())
        assertEquals(2, notes.count { "src/main/java/example/Mirror.java:" in it.text })
        assertTrue(notes.all { "platform semantics" in it.text }, notes.joinToString())
    }

    @Test fun `this field level occlusion read succeeds while foreign field read refuses`() {
        val api = temp.resolve("field-api")
        val source = temp.resolve("field-src").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/world/level/BlockGetter.java", """
            package net.minecraft.world.level;
            public interface BlockGetter { net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos); }
        """.trimIndent())
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader extends BlockGetter {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public abstract class Level implements LevelReader {}")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public abstract class BlockBehaviour {
                public abstract static class BlockStateBase {
                    public boolean isSolidRender(net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) { return true; }
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/state/BlockState.java", """
            package net.minecraft.world.level.block.state;
            public class BlockState extends BlockBehaviour.BlockStateBase {}
        """.trimIndent())
        val nav = put(source, "src/main/java/example/Nav.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            class Nav {
                Level level;
                boolean ok(BlockPos pos) { return this.level.getBlockState(pos).isSolidRender(this.level, pos); }
            }
        """.trimIndent())
        val accepted = run(api, source)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(nav.readText().contains("return this.level.getBlockState(pos).isSolidRender();"), nav.readText())

        put(source, "src/main/java/example/Foreign.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            class Foreign {
                Level level;
                boolean bad(Foreign other, BlockPos pos) { return other.level.getBlockState(pos).isSolidRender(other.level, pos); }
            }
        """.trimIndent())
        val refused = run(api, source)
        assertTrue(refused.errors.any { "Foreign.java" in it }, refused.errors.joinToString())
    }

    @Test fun `repeatable pure BlockPos offset and dead BushBlock mayPlaceOn pass while unsafe subclass refuses`() {
        val api = temp.resolve("h21-api")
        put(api, "net/minecraft/core/BlockPos.java", """
            package net.minecraft.core;
            public class BlockPos {
                public BlockPos offset(int x, int y, int z) { return this; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter { net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos); }")
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader extends BlockGetter {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public abstract class Level implements LevelReader {}")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public abstract class BlockBehaviour {
                public abstract static class BlockStateBase {
                    public boolean isSolidRender(net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) { return true; }
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState extends BlockBehaviour.BlockStateBase {}")
        put(api, "net/minecraft/world/level/block/VegetationBlock.java", """
            package net.minecraft.world.level.block;
            public class VegetationBlock {}
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/BushBlock.java", """
            package net.minecraft.world.level.block;
            public class BushBlock {
                protected boolean mayPlaceOn(net.minecraft.world.level.block.state.BlockState state,
                    net.minecraft.world.level.BlockGetter level, net.minecraft.core.BlockPos pos) { return false; }
            }
        """.trimIndent())
        val source = temp.resolve("h21-src").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val feature = put(source, "src/main/java/example/Portal.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            class Portal {
                boolean scan(Level level, BlockPos pos, int i, int s) {
                    return level.getBlockState(pos.offset(i, -s, 0)).isSolidRender(level, pos.offset(i, -s, 0));
                }
            }
        """.trimIndent())
        val deadPlant = put(source, "src/main/java/example/Mushroom.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.BushBlock;
            import net.minecraft.world.level.block.state.BlockState;
            class Mushroom extends BushBlock {
                protected boolean mayPlaceOn(BlockState floor, BlockGetter world, BlockPos below) {
                    return floor.isSolidRender(world, below);
                }
                public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
                    return true;
                }
            }
        """.trimIndent())
        put(source, "src/main/java/example/WallMushroom.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.state.BlockState;
            class WallMushroom extends Mushroom {
                public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
                    return false;
                }
            }
        """.trimIndent())
        val badMismatch = put(source, "src/main/java/example/Mismatch.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            class Mismatch {
                boolean scan(Level level, BlockPos pos) {
                    return level.getBlockState(pos).isSolidRender(level, pos.offset(1, 0, 0));
                }
            }
        """.trimIndent())
        val badSub = put(source, "src/main/java/example/BadSub.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.state.BlockState;
            class BadSub extends Mushroom {
                public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
                    return this.mayPlaceOn(state, level, pos);
                }
            }
        """.trimIndent())
        val refused = run(api, source)
        assertTrue(refused.errors.any { "Mismatch.java" in it && "not a plain name" in it }, refused.errors.joinToString())
        assertTrue(refused.errors.any { "BadSub.java" in it || "Mushroom.java" in it }, refused.errors.joinToString())
        badMismatch.deleteExisting(); badSub.deleteExisting()

        val ok = run(api, source)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())
        assertContains(feature.readText(), "level.getBlockState(pos.offset(i, -s, 0)).isSolidRender();")
        assertContains(deadPlant.readText(), "return floor.isSolidRender();")
    }
}
