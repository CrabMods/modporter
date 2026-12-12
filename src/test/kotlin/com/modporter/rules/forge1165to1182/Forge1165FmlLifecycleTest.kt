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

class Forge1165FmlLifecycleTest {
    @TempDir lateinit var root: Path
    private val oldSide = "net.minecraftforge.fml.common.thread.EffectiveSide"
    private val oldMarker = "net.minecraftforge.fml.event.lifecycle.IModBusEvent"
    private val targetSide = "net.minecraftforge.fml.util.thread.EffectiveSide"
    private val targetMarker = "net.minecraftforge.fml.event.IModBusEvent"
    private val profile = Forge1165FmlLifecyclePass.profile
    private val payload = """
        package example;
        import net.minecraftforge.eventbus.api.Event;
        import $oldMarker;
        import $oldSide;
        public final class Ping extends Event implements IModBusEvent {
            public final boolean local = EffectiveSide.get().isClient();
        }
    """.trimIndent()
    private val hook = """
        package independent;
        public final class Notify {
            public static boolean shouldSend(boolean active) { return active && $oldSide.get().isServer(); }
        }
    """.trimIndent()

    private fun write(path: String, body: String): Path {
        val file = root.resolve("src/main/java").resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, body)
    }

    private fun apply(analyze: Boolean = false) = run {
        val parts = listOf("old", "target", "oldBus", "targetBus").map { System.getProperty("modporter.modBus.$it") }
        assumeTrue(parts.all { it != null }, "Supply both pinned FML and EventBus pairs")
        val mark = Files.writeString(root.resolve("input.marker"), (listOf(profile) + parts + "").joinToString("\n"))
        val route = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        val ctx = MigrationEngine.context(route, allowExperimental = true)
        MigrationEngine.run(root, ctx, PipelineOptions(offline = true, routeRuleInputs = mark), dryRun = analyze)
    }

    @Test fun bothOwnerMovesInOneUnitShareOnePhysicalWrite() {
        val event = write("example/Ping.java", payload)
        val consumer = write("independent/Notify.java", hook)
        val preview = apply(true)
        assertEquals(2, preview.totalChanges)
        assertEquals(payload, Files.readString(event))
        assertEquals(hook, Files.readString(consumer))
        val result = apply()
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(2, result.totalChanges)
        assertEquals(List(3) { profile }, result.passResults.flatMap { it.acceptedMatches })
        assertEquals(payload.replace("import $oldMarker;", "").replace("import $oldSide;", "")
            .replace("implements IModBusEvent", "implements $targetMarker")
            .replace("EffectiveSide.get()", "$targetSide.get()"), Files.readString(event))
        assertEquals(hook.replace(oldSide, targetSide), Files.readString(consumer))
        val second = apply()
        assertEquals(0, second.totalChanges + second.totalSkipped + second.totalErrors)
    }

    @Test fun unsafeEventBlocksAnOtherwiseValidSideGuard() {
        val unsafe = payload.replace("public final class", "public class")
        val event = write("example/Ping.java", unsafe)
        val consumer = write("independent/Notify.java", hook)
        val result = apply()
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == profile })
        assertEquals(unsafe, Files.readString(event))
        assertEquals(hook, Files.readString(consumer))
    }

    @Test fun leakedSideValueBlocksAnOtherwiseValidEvent() {
        val unsafe = hook.replace("return active &&", "Object untracked = $oldSide.get(); return active &&")
        val event = write("example/Ping.java", payload)
        val consumer = write("independent/Notify.java", unsafe)
        val result = apply()
        assertEquals(0, result.totalChanges)
        assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == profile })
        assertEquals(payload, Files.readString(event))
        assertEquals(unsafe, Files.readString(consumer))
    }

    @Test fun dynamicClassLookupInADifferentUnitBlocksTheWholeTransaction() {
        val event = write("example/Ping.java", payload)
        val consumer = write("independent/Notify.java", hook)
        for (lookup in listOf(
            "return Class.forName(name);",
            "return Class.forName(name, false, getClass().getClassLoader());",
            "return getClass().getClassLoader().loadClass(name);",
            "Resolver lookup = Class::forName; return lookup.resolve(name);",
            "Resolver lookup = getClass().getClassLoader()::loadClass; return lookup.resolve(name);",
            "return java.lang.invoke.MethodType.fromMethodDescriptorString(name, getClass().getClassLoader());",
        )) {
            val text = """
                package extra;
                public final class Probe {
                    interface Resolver { Class<?> resolve(String name) throws Exception; }
                    Object find(String suffix) throws Exception {
                        String name = String.join(".", "net","minecraftforge","fml","common","thread",suffix);
                        $lookup
                    }
                }
            """.trimIndent()
            val probe = write("extra/Probe.java", text)
            val result = apply()
            assertEquals(0, result.totalChanges)
            assertTrue(result.passResults.flatMap { it.refusals }
                .any { it.ruleId == profile && "Dynamic class lookup" in it.reason })
            assertEquals(payload, Files.readString(event))
            assertEquals(hook, Files.readString(consumer))
            assertEquals(text, Files.readString(probe))
        }
    }

    @Test fun inspectingTheRuntimeMarkerStopsBothOwners() {
        val event = write("example/Ping.java", payload)
        val consumer = write("independent/Notify.java", hook)
        for (body in listOf(
            "return example.Ping.class.getInterfaces();",
            "return type.getGenericInterfaces();",
            "return type.getAnnotatedInterfaces();",
            "java.util.function.Function<Class<?>, Class<?>[]> f = Class::getInterfaces; return f.apply(type);",
        )) {
            val text = "package extra; class Audit { Object read(Class<?> type) { $body } }"
            val probe = write("extra/Audit.java", text)
            val result = apply()
            assertEquals(0, result.totalChanges, body)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == profile && "Runtime interface inspection" in it.reason
            }, body)
            assertEquals(payload, Files.readString(event))
            assertEquals(hook, Files.readString(consumer))
            assertEquals(text, Files.readString(probe))
        }
    }

    @Test fun unrelatedInterfaceInspectorDoesNotObserveStockMetadata() {
        write("example/Ping.java", payload)
        write("independent/Notify.java", hook)
        val text = "package extra; class Labels { String getInterfaces() { return \"names\"; } String show() { return getInterfaces(); } }"
        val file = write("extra/Labels.java", text)
        val result = apply()
        assertEquals(2, result.totalChanges)
        assertEquals(0, result.totalSkipped + result.totalErrors)
        assertEquals(text, Files.readString(file))
    }

    @Test fun sameSpellingOnAnUnrelatedOwnerDoesNotChangeTheRule() {
        write("example/Ping.java", payload)
        write("independent/Notify.java", hook)
        val helper = """
            package extra;
            public final class Alias {
                String forName(String key) { return key; }
                String loadClass(String key) { return forName(key); }
                String call() { return loadClass("log-tag"); }
            }
        """.trimIndent()
        val file = write("extra/Alias.java", helper)
        val result = apply()
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(2, result.totalChanges)
        assertEquals(helper, Files.readString(file))
    }
}
