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
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612HandSlotsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun pass(source: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun verify(source: Path, api: Path, name: String) {
        val classes = temp.resolve(name).createDirectories()
        val files = listOf(source.resolve("src/main/java"), api).flatMap { root -> Files.walk(root).use { stream -> stream.filter { it.extension == "java" }.toList() } }
        val diagnostics = java.io.ByteArrayOutputStream()
        val args = listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, *args.toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader -> loader.loadClass("example.Probe").getMethod("verify").invoke(null) }
    }

    @Test fun `hand slot calls and references keep null results and expression qualifier order in compiled output`() {
        val source = temp.resolve("source").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND, OFF_HAND }")
        put(api, "net/minecraft/world/entity/EquipmentSlot.java", "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND, OFFHAND }")
        val living = put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity {
                public static EquipmentSlot getSlotForHand(net.minecraft.world.InteractionHand hand) {
                    return hand == net.minecraft.world.InteractionHand.MAIN_HAND ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND;
                }
            }
        """)
        val file = put(source, "src/main/java/example/Probe.java", """
            package example;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.EquipmentSlot;
            import net.minecraft.world.entity.LivingEntity;
            import static net.minecraft.world.entity.LivingEntity.getSlotForHand;
            public class Probe extends LivingEntity {
                static String order = "";
                static LivingEntity qualifier() { order += "q"; return null; }
                static InteractionHand argument() { order += "a"; return null; }
                EquipmentSlot viaSuper(InteractionHand hand) { return super.getSlotForHand(hand); }
                public static void verify() {
                    if (LivingEntity.getSlotForHand(InteractionHand.MAIN_HAND) != EquipmentSlot.MAINHAND) throw new AssertionError("main");
                    if (LivingEntity.getSlotForHand(InteractionHand.OFF_HAND) != EquipmentSlot.OFFHAND) throw new AssertionError("off");
                    if (getSlotForHand(null) != EquipmentSlot.OFFHAND) throw new AssertionError("null");
                    if (Probe.getSlotForHand(null) != EquipmentSlot.OFFHAND) throw new AssertionError("inherited");
                    if (new Probe().viaSuper(null) != EquipmentSlot.OFFHAND) throw new AssertionError("super");
                    java.util.function.Function<InteractionHand, EquipmentSlot> ref = LivingEntity::getSlotForHand;
                    java.util.function.Function<InteractionHand, EquipmentSlot> inherited = Probe::getSlotForHand;
                    if (ref.apply(null) != EquipmentSlot.OFFHAND || inherited.apply(InteractionHand.MAIN_HAND) != EquipmentSlot.MAINHAND) throw new AssertionError("reference");
                    if (qualifier().getSlotForHand(argument()) != EquipmentSlot.OFFHAND || !order.equals("qa")) throw new AssertionError("evaluation:" + order);
                    if (Other.getSlotForHand(null) != 19) throw new AssertionError("unrelated");
                }
            }
            class Other { static int getSlotForHand(InteractionHand hand) { return 19; } }
        """)
        verify(source, api, "source-classes")
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = file.readText()
        com.github.javaparser.StaticJavaParser.parse(text)
        assertFalse(text.contains("import static net.minecraft.world.entity.LivingEntity.getSlotForHand;"), text)
        assertTrue(text.contains("LegacyHandSlots.getSlotForHand(qualifier(), argument())"), text)
        assertTrue(text.contains("Other.getSlotForHand(null)"), text)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyHandSlots.java").readText().contains("SPDX-License-Identifier: Apache-2.0"))
        living.writeText("package net.minecraft.world.entity; public class LivingEntity {}")
        verify(source, api, "target-classes")
    }
}
