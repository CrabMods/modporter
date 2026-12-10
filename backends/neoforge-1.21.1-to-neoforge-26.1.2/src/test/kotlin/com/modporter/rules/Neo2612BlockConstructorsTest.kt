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

/** Vanilla block constructors whose 26.1.2 signature or argument meaning changed (ChestBlock, LeavesBlock, PipeBlock). */
class Neo2612BlockConstructorsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/serialization/MapCodec.java" to "package com.mojang.serialization; public abstract class MapCodec<A> {}",
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
                package net.minecraft.world.level.block.state;
                public abstract class BlockBehaviour {
                    public static class Properties { public static Properties of() { return new Properties(); } }
                    public static <B extends net.minecraft.world.level.block.Block> com.mojang.serialization.MapCodec<B> simpleCodec(java.util.function.Function<Properties, B> factory) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/block/Block.java" to """
                package net.minecraft.world.level.block;
                public class Block extends net.minecraft.world.level.block.state.BlockBehaviour { public Block(Properties properties) {} }
            """.trimIndent(),
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "net/minecraft/world/level/block/entity/ChestBlockEntity.java" to "package net.minecraft.world.level.block.entity; public class ChestBlockEntity extends BlockEntity {}",
            "net/minecraft/world/level/block/entity/BlockEntityType.java" to "package net.minecraft.world.level.block.entity; public class BlockEntityType<T extends BlockEntity> {}",
            "net/minecraft/world/level/block/ChestBlock.java" to """
                package net.minecraft.world.level.block;
                import java.util.function.Supplier;
                import net.minecraft.world.level.block.entity.*;
                public class ChestBlock extends Block {
                    public ChestBlock(Properties properties, Supplier<BlockEntityType<? extends ChestBlockEntity>> type) { super(properties); } }
            """.trimIndent(),
            "net/minecraft/world/level/block/LeavesBlock.java" to """
                package net.minecraft.world.level.block;
                public class LeavesBlock extends Block {
                    public static final com.mojang.serialization.MapCodec<LeavesBlock> CODEC = null;
                    public LeavesBlock(Properties properties) { super(properties); }
                    public com.mojang.serialization.MapCodec<? extends LeavesBlock> codec() { return null; } }
            """.trimIndent(),
            "net/minecraft/world/level/block/PipeBlock.java" to """
                package net.minecraft.world.level.block;
                public class PipeBlock extends Block { public PipeBlock(float apothem, Properties properties) { super(properties); } }
            """.trimIndent(),
        ).forEach { (path, value) -> put(api, path, value) }
        put(source, "src/main/java/example/Types.java", """
            package example;
            import java.util.function.Supplier;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.entity.ChestBlockEntity;
            class Types { static Supplier<BlockEntityType<ChestBlockEntity>> CRATE; }
        """.trimIndent())
        return source to api
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private val properties = "import net.minecraft.world.level.block.state.BlockBehaviour.Properties;"

    @Test fun `a chest subclass passes the 1_21_1 chest sounds in the 26_1_2 constructor order`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Crate.java", """
            package example;
            $properties
            class Crate extends net.minecraft.world.level.block.ChestBlock {
                Crate(Properties properties) {
                    super(properties, Types.CRATE::get);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("super(Types.CRATE::get, net.minecraft.sounds.SoundEvents.CHEST_OPEN, net.minecraft.sounds.SoundEvents.CHEST_CLOSE, properties);"), output)
    }

    @Test fun `chest constructor arguments that would change their evaluation order abort every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Crate.java", """
            package example;
            $properties
            class Crate extends net.minecraft.world.level.block.ChestBlock {
                static Properties make() { return Properties.of(); }
                Crate() {
                    super(make(), Types.CRATE::get);
                }
            }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "ChestBlock constructor arguments would change their evaluation order" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    private val legacyLeaves = "com.modporter.generated.example.v2612.block.LegacyLeavesBlock"

    @Test fun `leaves subclasses, constructions, references and the codec take the generated 1_21_1 plain leaves`() {
        val (source, api) = fixture()
        val plain = put(source, "src/main/java/example/Leafy.java", """
            package example;
            $properties
            class Leafy extends net.minecraft.world.level.block.LeavesBlock {
                Leafy(Properties properties) {
                    super(properties);
                }
            }
        """.trimIndent())
        val coded = put(source, "src/main/java/example/Coded.java", """
            package example;
            $properties
            class Coded extends net.minecraft.world.level.block.LeavesBlock {
                Coded(Properties properties) {
                    super(properties);
                }

                @Override
                public com.mojang.serialization.MapCodec<? extends net.minecraft.world.level.block.LeavesBlock> codec() {
                    return null;
                }
            }
        """.trimIndent())
        val blocks = put(source, "src/main/java/example/Blocks.java", """
            package example;
            $properties
            import net.minecraft.world.level.block.LeavesBlock;
            class Blocks {
                static final net.minecraft.world.level.block.Block LEAVES = new LeavesBlock(Properties.of());
                static final java.util.function.Function<Properties, LeavesBlock> FACTORY = LeavesBlock::new;
                static final Object CODEC = LeavesBlock.CODEC;
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        for ((file, name) in listOf(plain to "Leafy", coded to "Coded")) {
            val output = file.readText()
            assertTrue(output.contains("class $name extends $legacyLeaves {"), output)
            // The 1.21.1 super(properties) is the generated plain leaves' constructor.
            assertTrue(output.contains("super(properties);"), output)
            assertFalse(output.contains("spawnFallingLeavesParticle"), output)
        }
        assertEquals(1, Regex("""codec\(\)""").findAll(coded.readText()).count(), coded.readText())
        val blocksOutput = blocks.readText()
        assertTrue(blocksOutput.contains("LEAVES = new $legacyLeaves(Properties.of());"), blocksOutput)
        assertTrue(blocksOutput.contains("FACTORY = $legacyLeaves::new;"), blocksOutput)
        assertTrue(blocksOutput.contains("CODEC = $legacyLeaves.CODEC;"), blocksOutput)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyLeavesBlock.java").readText()
        for (line in listOf("public class LegacyLeavesBlock extends LeavesBlock {",
            "public static final MapCodec<LegacyLeavesBlock> CODEC = simpleCodec(LegacyLeavesBlock::new);",
            "super(0.0F, properties);", "protected void spawnFallingLeavesParticle(Level level, BlockPos pos, RandomSource random) {")) {
            assertTrue(generated.contains(line), line + "\n" + generated)
        }
    }

    @Test fun `a pipe passes its 1_21_1 apothem as the 26_1_2 pixel width`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Pipe.java", """
            package example;
            $properties
            class Pipe extends net.minecraft.world.level.block.PipeBlock {
                Pipe(Properties properties) {
                    super(4 / 16f, properties);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("super((4 / 16f) * 32.0F, properties);"), file.readText())
    }

    @Test fun `a pipe apothem without exact 26_1_2 shapes and a constructor reference abort every Java edit`() {
        for ((body, reason) in listOf(
            "Pipe(Properties properties) { super(0.2f, properties); }" to "not a multiple of 1/512",
            "Pipe(Properties properties, float size) { super(size, properties); }" to "not a constant",
            "Pipe(Properties properties) { super(0.25f, properties); }\n    static Object factory() { return (java.util.function.BiFunction<Float, Properties, net.minecraft.world.level.block.PipeBlock>) net.minecraft.world.level.block.PipeBlock::new; }"
                to "constructor reference")) {
            val (source, api) = fixture()
            val file = put(source, "src/main/java/example/Pipe.java", """
                package example;
                $properties
                class Pipe extends net.minecraft.world.level.block.PipeBlock {
                    $body
                }
            """.trimIndent())
            val before = file.readText()
            val result = pass(source, api)
            assertTrue(result.errors.any { reason in it }, "$reason: " + result.errors.joinToString())
            assertEquals(before, file.readText())
            temp.resolve("input").toFile().deleteRecursively()
            temp.resolve("api").toFile().deleteRecursively()
        }
    }
}
