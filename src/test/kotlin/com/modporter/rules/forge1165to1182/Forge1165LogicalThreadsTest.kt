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

class Forge1165LogicalThreadsTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("project")
    private val old = "net.minecraftforge.fml.common.thread"
    private val target = "net.minecraftforge.fml.util.thread"
    private val profile = Forge1165EffectiveSidePass.logicalThreadProfile
    private val launch = """
        package work;
        import $old.SidedThreadGroups;
        import $old.EffectiveSide;
        import net.minecraftforge.fml.LogicalSide;
        public final class Launch {
            public static void enqueue(Runnable notified) {
                SidedThreadGroups.SERVER.newThread(() -> {
                    if (EffectiveSide.get() == LogicalSide.SERVER) notified.run();
                }).start();
            }
        }
    """.trimIndent()
    private val guard = """
        package ctrl;
        public final class Gate {
            public static boolean open(boolean enabled) {
                return enabled && net.minecraftforge.fml.LogicalSide.CLIENT != $old.EffectiveSide.get();
            }
        }
    """.trimIndent()
    private fun write(name: String, code: String): Path {
        val path = project.resolve("src/main/java/$name.java")
        Files.createDirectories(path.parent)
        return Files.writeString(path, code)
    }
    private fun migrate(id: String = profile, dry: Boolean = false) = run {
        val files = listOf("old", "target").map { System.getProperty("modporter.effectiveSide.$it") }
        assumeTrue(files.all { it != null }, "Supply pinned Forge universal and FMLCore inputs")
        val mark = Files.writeString(root.resolve("input.marker"), (listOf(id) + files + "").joinToString("\n"))
        val route = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2"))
        MigrationEngine.run(project, MigrationEngine.context(route, allowExperimental = true),
            PipelineOptions(offline = true, routeRuleInputs = mark), dryRun = dry)
    }
    @Test fun sourceAndTargetMustAgreeOnFactoryAndBothIdentityDirections() {
        val first = write("work/Launch", launch)
        val second = write("ctrl/Gate", guard)
        val check = migrate(dry = true)
        assertEquals(2, check.totalChanges)
        assertEquals(launch, Files.readString(first))
        assertEquals(guard, Files.readString(second))
        val result = migrate()
        assertEquals(0, result.totalSkipped + result.totalErrors)
        assertEquals(2, result.totalChanges)
        assertEquals(List(3) { profile }, result.passResults.flatMap { it.acceptedMatches })
        assertEquals(launch.replace("import $old.SidedThreadGroups;", "").replace("import $old.EffectiveSide;", "")
            .replace("SidedThreadGroups.SERVER", "$target.SidedThreadGroups.SERVER")
            .replace("EffectiveSide.get()", "$target.EffectiveSide.get()"), Files.readString(first))
        assertEquals(guard.replace(old, target), Files.readString(second))
        val repeat = migrate()
        assertEquals(0, repeat.totalChanges + repeat.totalErrors + repeat.totalSkipped)
    }
    @Test fun threadOrGroupEscapeBlocksEveryFile() {
        val guardFile = write("ctrl/Gate", guard)
        val fresh = "SidedThreadGroups.SERVER.newThread(() -> {}).start();"
        for (unsafe in listOf(
            "Thread t = SidedThreadGroups.SERVER.newThread(() -> {}); t.start();",
            "ThreadGroup g = SidedThreadGroups.CLIENT;",
            "SidedThreadGroups.CLIENT.newThread(notified).start();",
            "SidedThreadGroups.CLIENT.newThread(notified::run).start();",
            "SidedThreadGroups.CLIENT.newThread(null).start();",
            "SidedThreadGroups alias = null; alias.SERVER.newThread(() -> {}).start();",
            "Object side = EffectiveSide.get();",
            "LogicalSide alias = null; if (EffectiveSide.get() == alias.CLIENT) notified.run();",
            "LogicalSide alias = LogicalSide.CLIENT; if (alias == EffectiveSide.get()) notified.run();",
            "String type = \"$old.SidedThreadGroup\";"
        )) {
            val code = launch.replaceRange(launch.indexOf("SidedThreadGroups.SERVER"), launch.indexOf(".start();") + ".start();".length,
                "$fresh $unsafe")
            val file = write("work/Launch", code)
            val result = migrate()
            assertEquals(0, result.totalChanges, unsafe)
            assertTrue(result.passResults.flatMap { it.refusals }.any { it.ruleId == profile }, unsafe)
            assertEquals(code, Files.readString(file))
            assertEquals(guard, Files.readString(guardFile))
        }
    }
    @Test fun observingTheRuntimeGroupInAnotherFileHoldsEveryLaunch() {
        val first = write("work/Launch", launch)
        val second = write("ctrl/Gate", guard)
        for (body in listOf(
            "return String.valueOf(Thread.currentThread().getThreadGroup());",
            "java.util.function.Function<Thread, ThreadGroup> f = Thread::getThreadGroup; return f.apply(t);",
            "return g.getParent();",
            "return g.enumerate(new ThreadGroup[12]);",
            "g.list(); return null;",
        )) {
            val text = "package audit; class Report { Object read(Thread t, ThreadGroup g) { $body } }"
            val reporter = write("audit/Report", text)
            val result = migrate()
            assertEquals(0, result.totalChanges, body)
            assertTrue(result.passResults.flatMap { it.refusals }.any {
                it.ruleId == profile && "Thread-group inspection" in it.reason
            }, body)
            assertEquals(launch, Files.readString(first))
            assertEquals(guard, Files.readString(second))
            assertEquals(text, Files.readString(reporter))
        }
    }

    @Test fun unrelatedGroupObserverNamesDoNotBlockTypedLaunches() {
        val start = write("work/Launch", launch)
        val text = """
            package audit;
            class Report {
                String getThreadGroup() { return "static label"; }
                String list() { return getThreadGroup(); }
                String getParent() { return list(); }
            }
        """.trimIndent()
        val reporter = write("audit/Report", text)
        val result = migrate()
        assertEquals(1, result.totalChanges)
        assertEquals(0, result.totalSkipped + result.totalErrors)
        assertTrue(Files.readString(start).contains("$target.SidedThreadGroups.SERVER.newThread"))
        assertEquals(text, Files.readString(reporter))
    }

    @Test fun unrelatedFactoryAndSideNamesAreNotMigrated() {
        val file = write("ctrl/Gate", guard)
        val code = """
            package local;
            public final class Names {
                static final class SidedThreadGroups { static final ThreadGroup SERVER = new ThreadGroup("SERVER"); }
                static final class EffectiveSide { static boolean get() { return true; } }
                String name() { return EffectiveSide.get() ? SidedThreadGroups.SERVER.getName() : "CLIENT"; }
            }
        """.trimIndent()
        val other = write("local/Names", code)
        val result = migrate()
        assertEquals(0, result.totalSkipped + result.totalErrors)
        assertEquals(1, result.totalChanges)
        assertEquals(guard.replace(old, target), Files.readString(file))
        assertEquals(code, Files.readString(other))
    }
    @Test fun narrowerProfileStillRejectsNewContracts() {
        val first = write("work/Launch", launch)
        val second = write("ctrl/Gate", guard)
        val result = migrate(Forge1165EffectiveSidePass.profile)
        assertEquals(0, result.totalChanges)
        assertTrue(result.totalSkipped > 0)
        assertEquals(launch, Files.readString(first))
        assertEquals(guard, Files.readString(second))
    }
}
