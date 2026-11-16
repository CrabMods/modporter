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

class Neo2612PlayerInputContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }
    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/blaze3d/platform/Window.java" to "package com.mojang.blaze3d.platform; public class Window { public long getWindow() { return 0; } }",
            "com/mojang/blaze3d/platform/InputConstants.java" to "package com.mojang.blaze3d.platform; public class InputConstants { public static boolean isKeyDown(long handle, int key) { return false; } public static Object getKey(int key, int scan) { return null; } }",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public class Direction { public Object getNormal() { return null; } }",
            "net/minecraft/world/entity/player/Inventory.java" to "package net.minecraft.world.entity.player; public class Inventory { public java.util.List<Object> offhand; }",
            "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player { public void displayClientMessage(String text, boolean overlay) {} }",
            "net/neoforged/neoforge/event/level/BlockEvent.java" to "package net.neoforged.neoforge.event.level; public class BlockEvent { public static class BreakEvent {} }"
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
    @Test fun `window lookup message destination and eager offhand copies preserve evaluation count`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Calls.java", """
            package example;
            import com.mojang.blaze3d.platform.*;
            import net.minecraft.core.Direction;
            import net.minecraft.world.entity.player.*;
            import net.neoforged.neoforge.event.level.BlockEvent;
            class Calls {
                Window window() { return null; }
                Inventory inventory() { return null; }
                Player player() { return null; }
                String message() { return "value"; }
                void run(Direction face) {
                    InputConstants.isKeyDown(window().getWindow(), 2);
                    InputConstants.getKey(2, -1);
                    face.getNormal();
                    player().displayClientMessage(message(), true);
                    player().displayClientMessage(message(), false);
                    new java.util.ArrayList<>(inventory().offhand);
                    new java.util.ArrayList<>().addAll(inventory().offhand);
                    BlockEvent.BreakEvent event = new BlockEvent.BreakEvent();
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("isKeyDown(window(), 2)"), output)
        assertTrue(output.contains("getKey(new net.minecraft.client.input.KeyEvent(2, -1, 0))"), output)
        assertTrue(output.contains("face.getUnitVec3i()"), output)
        assertTrue(output.contains("player().sendOverlayMessage(message())"), output)
        assertTrue(output.contains("player().sendSystemMessage(message())"), output)
        assertEquals(2, Regex("singletonList\\(inventory\\(\\).getItem").findAll(output).count())
        assertEquals(2, Regex("net.neoforged.neoforge.event.level.block.BreakBlockEvent").findAll(output).count())
    }
    @Test fun `escaping mutable offhand view aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Escape.java", """
            package example;
            import net.minecraft.world.entity.player.Inventory;
            class Escape { Object view(Inventory inventory) { return inventory.offhand; } }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "eager snapshot contract" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }
}
