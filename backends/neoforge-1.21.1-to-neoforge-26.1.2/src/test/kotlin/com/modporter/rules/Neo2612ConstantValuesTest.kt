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

class Neo2612ConstantValuesTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            // 1.21.1 values: UPDATE_NONE and UPDATE_INVISIBLE are both 4.
            "net/minecraft/world/level/block/Block.java" to """
                package net.minecraft.world.level.block;
                public class Block { public static final int UPDATE_CLIENTS = 2; public static final int UPDATE_INVISIBLE = 4; public static final int UPDATE_NONE = 4; }
            """.trimIndent(),
            "net/minecraft/world/level/block/BaseEntityBlock.java" to "package net.minecraft.world.level.block; public abstract class BaseEntityBlock extends Block {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public abstract class Level { public boolean setBlock(Object pos, Object state, int flags) { return true; } }"
        ).forEach { (path, value) -> put(api, path, value) }
        return source to api
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `a constant whose value changed keeps its 1_21_1 value through every reference form`() {
        val (source, api) = fixture()
        val subclass = put(source, "src/main/java/example/Pot.java", """
            package example;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            class Pot extends net.minecraft.world.level.block.BaseEntityBlock {
                static final int QUIET = Block.UPDATE_NONE | Block.UPDATE_CLIENTS;
                void quiet(Level level, Object pos, Object state) {
                    level.setBlock(pos, state, UPDATE_NONE);
                    level.setBlock(pos, state, net.minecraft.world.level.block.BaseEntityBlock.UPDATE_NONE);
                    level.setBlock(pos, state, net.minecraft.world.level.block.Block.UPDATE_NONE);
                }
            }
        """.trimIndent())
        val imported = put(source, "src/main/java/example/Flags.java", """
            package example;
            import static net.minecraft.world.level.block.Block.UPDATE_NONE;
            class Flags { int flags(int mode) { switch (mode) { case UPDATE_NONE: return UPDATE_NONE; default: return 0; } } }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pot = subclass.readText()
        assertTrue(pot.contains("static final int QUIET = Block.UPDATE_INVISIBLE | Block.UPDATE_CLIENTS;"), pot)
        // Unqualified (inherited), subclass-qualified and owner-qualified references all read Block.UPDATE_INVISIBLE (4).
        assertEquals(3, Regex(Regex.escape("level.setBlock(pos, state, net.minecraft.world.level.block.Block.UPDATE_INVISIBLE);")).findAll(pot).count(), pot)
        assertFalse(pot.contains("UPDATE_NONE"), pot)
        val flags = imported.readText()
        assertFalse(flags.contains("UPDATE_NONE"), flags)
        assertTrue(flags.contains("case net.minecraft.world.level.block.Block.UPDATE_INVISIBLE:"), flags)
        assertTrue(flags.contains("return net.minecraft.world.level.block.Block.UPDATE_INVISIBLE;"), flags)
    }

    @Test fun `a changed constant read through an instance aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Reader.java", """
            package example;
            class Reader { net.minecraft.world.level.block.Block block() { return null; } int flags() { return block().UPDATE_NONE; } }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "read through an instance expression" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }
}
