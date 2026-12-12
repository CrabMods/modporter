package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165LogicalRelayTest {
    @TempDir lateinit var temp: Path
    private val project get() = temp.resolve("root")
    private val profile = Forge1165EffectiveSidePass.logicalRelayProfile
    private val old = "net.minecraftforge.fml.common.thread.EffectiveSide"
    private val new = "net.minecraftforge.fml.util.thread.EffectiveSide"
    private val source = """
        package services;
        import net.minecraftforge.fml.LogicalSide;
        import $old;
        public class Status {
            public static LogicalSide resolve() {
                return /* evaluate at call time */ EffectiveSide.get();
            }
            public static void when(LogicalSide requested, java.util.function.Supplier<Runnable> action) {
                if (requested == resolve()) action.get().run();
            }
        }
    """.trimIndent()
    private val consumer = """
        package app;
        import services.Status;
        public final class Probe {
            public static boolean now() { return Status.resolve().isClient(); }
        }
    """.trimIndent()
    private val other = """
        package ctrl;
        public final class Origin {
            public static net.minecraftforge.fml.LogicalSide current() { return $old.get(); }
        }
    """.trimIndent()

    private fun write(name: String, text: String): Path {
        val path = project.resolve("src/main/java/$name.java")
        Files.createDirectories(path.parent)
        return Files.writeString(path, text)
    }
    private fun run(id: String = profile, dry: Boolean = false) = kotlin.run {
        val parts = listOf("old", "target").map { System.getProperty("modporter.effectiveSide.$it") }
        assumeTrue(parts.all { it != null }, "Supply original Forge universal and native target FMLCore")
        val marker = Files.writeString(temp.resolve("roles"), (listOf(id) + parts + "").joinToString("\n"))
        val route = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        MigrationEngine.run(project, MigrationEngine.context(route, allowExperimental = true),
            PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = dry)
    }

    @Test fun relayPreservesPublicTypeBodyAndIndependentConsumer() {
        val first = write("services/Status", source)
        val second = write("ctrl/Origin", other)
        val caller = write("app/Probe", consumer)
        val preview = run(dry = true)
        assertEquals(2, preview.totalChanges)
        assertEquals(source, Files.readString(first))
        assertEquals(other, Files.readString(second))
        val result = run()
        assertEquals(0, result.totalSkipped + result.totalErrors)
        assertEquals(2, result.totalChanges)
        assertEquals(List(2) { profile }, result.passResults.flatMap { it.acceptedMatches })
        assertEquals(source.replace("import $old;", "").replace("EffectiveSide.get()", "$new.get()"), Files.readString(first))
        assertEquals(other.replace(old, new), Files.readString(second))
        assertEquals(consumer, Files.readString(caller))
        val again = run()
        assertEquals(0, again.totalChanges + again.totalErrors + again.totalSkipped)
    }

    @Test fun aRelayIsNotAnyPublicMethodReturningAnObject() {
        val valid = write("ctrl/Origin", other)
        val head = "public static LogicalSide resolve()"
        for (delta in listOf(
            source.replace(head, "public static Object resolve()"),
            source.replace(head, "public static synchronized LogicalSide resolve()"),
            source.replace(head, "public static <T> LogicalSide resolve()"),
            source.replace(head, "public static LogicalSide resolve() throws RuntimeException"),
            source.replace(head, "static LogicalSide resolve()"),
            source.replace("EffectiveSide.get();", "true ? EffectiveSide.get() : LogicalSide.CLIENT;"),
            source.replace("return /* evaluate at call time */", "LogicalSide value =").replace("get();", "get(); return value;"),
            source.replace("class Status", "class Status<T>"),
            source.replace("public class Status", "class Status"),
            source.replace(head, "public static LogicalSide resolve(int n)").replace("== resolve()", "== resolve(0)"),
            source.replace(head, "@Deprecated public static LogicalSide resolve()"),
        )) {
            val bad = write("services/Status", delta)
            val result = run()
            assertEquals(0, result.totalChanges, delta)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == profile }, delta)
            assertEquals(delta, Files.readString(bad))
            assertEquals(other, Files.readString(valid))
        }
    }

    @Test fun unsafeEscapeInAnotherFileAbortsBothRelays() {
        val first = write("services/Status", source)
        val second = write("ctrl/Origin", other)
        for (field in listOf(
            "Object saved = $old.get();",
            "java.util.function.Supplier<net.minecraftforge.fml.LogicalSide> reader = $old::get;",
            "Class<?> type = $old.class;"
        )) {
            val file = write("other/Holder", "package other; class Holder { $field }")
            val result = run()
            assertEquals(0, result.totalChanges)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == profile })
            assertEquals(source, Files.readString(first))
            assertEquals(other, Files.readString(second))
            assertTrue(Files.readString(file).contains(field))
        }
    }

    @Test fun narrowProfilesStillHoldForwardedValues() {
        val f = write("services/Status", source)
        for (id in listOf(Forge1165EffectiveSidePass.profile, Forge1165EffectiveSidePass.logicalThreadProfile)) {
            val result = run(id)
            assertEquals(0, result.totalChanges)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == id })
            assertEquals(source, Files.readString(f))
        }
    }
}
