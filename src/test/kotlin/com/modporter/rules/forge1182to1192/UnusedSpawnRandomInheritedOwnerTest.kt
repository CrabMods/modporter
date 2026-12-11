package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class UnusedSpawnRandomInheritedOwnerTest {
    @TempDir lateinit var project: Path

    @Test fun inheritedRegistrationExpressionIsNotAStockBinding() {
        support()
        val original = original(" extends outside.RegisterOwner")
        val caller = write("caller/Use.java", original)
        val pass = UnusedSpawnRandom()
        for (result in listOf(pass.analyze(project), pass.apply(project))) {
            assertEquals(0, result.changeCount)
            assertTrue(result.skipped.single().contains("inherited registration value"))
        }
        assertEquals(original, caller.readText())
    }

    @Test fun unrelatedStockRegistrationWithoutInheritanceKeepsTheAdapter() {
        support()
        val caller = write("caller/Use.java", original(""))
        val result = UnusedSpawnRandom().apply(project)
        assertEquals(1, result.changeCount)
        assertTrue(result.skipped.isEmpty())
        assertTrue(caller.readText().contains("(java.util.Random) null"))
    }

    private fun original(extendsClause: String) = """
        package caller;
        import hooks.Probe;
        import net.minecraft.world.entity.SpawnPlacements;
        public final class Use$extendsClause {
            public static void install() { SpawnPlacements.register(null, null, null, Probe::eligible); }
        }
    """.trimIndent()

    private fun support() {
        write("hooks/Probe.java", """
            package hooks;
            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.MobSpawnType;
            import net.minecraft.world.level.LevelAccessor;
            public final class Probe {
                public static boolean eligible(EntityType<?> t, LevelAccessor level, MobSpawnType reason, BlockPos pos, Random rnd) {
                    return t != null;
                }
            }
        """.trimIndent())
        write("outside/RegisterOwner.java", """
            package outside;
            public class RegisterOwner {
                protected static final Registry SpawnPlacements = new Registry();
                public static final class Registry {
                    public void register(Object a, Object b, Object c, Predicate p) {}
                }
                public interface Predicate {
                    boolean test(net.minecraft.world.entity.EntityType<?> t, net.minecraft.world.level.LevelAccessor level,
                                 net.minecraft.world.entity.MobSpawnType reason, net.minecraft.core.BlockPos pos, java.util.Random rand);
                }
            }
        """.trimIndent())
    }

    private fun write(relative: String, input: String): Path {
        val file = project.resolve("src/main/java").resolve(relative)
        file.parent.createDirectories()
        file.writeText(input)
        return file
    }
}
