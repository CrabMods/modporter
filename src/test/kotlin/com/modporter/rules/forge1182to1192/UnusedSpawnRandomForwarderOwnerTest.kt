package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class UnusedSpawnRandomForwarderOwnerTest {
    @TempDir lateinit var project: Path

    @Test fun genuineRegistrarDoesNotAuthorizeASeparateInheritedForwarder() {
        val registration = write("caller/Use.java", caller)
        write("outside/ForwarderOwner.java", """
            package outside;
            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.MobSpawnType;
            import net.minecraft.world.level.LevelAccessor;
            
            public class ForwarderOwner {
                protected static final AuthorGate Mob = new AuthorGate();
            
                public static final class AuthorGate {
                    public boolean checkMobSpawnRules(EntityType<?> e, LevelAccessor level, MobSpawnType reason, BlockPos pos, Random random) {
                        return random != null;
                    }
            
                    public boolean checkMobSpawnRules(EntityType<?> e, LevelAccessor level, MobSpawnType reason, BlockPos pos, Object other) {
                        return false;
                    }
                }
            }
        """.trimIndent())
        val probe = write("hooks/Probe.java", forwarder(" extends outside.ForwarderOwner"))
        val before = mapOf(registration to registration.readText(), probe to probe.readText())
        val pass = UnusedSpawnRandom()
        for (result in listOf(pass.analyze(project), pass.apply(project))) {
            assertEquals(0, result.changeCount)
            assertTrue(result.skipped.single().contains("Mob spawn forwarder"))
        }
        before.forEach { (file, text) -> assertEquals(text, file.readText()) }
    }

    @Test fun noInheritedForwarderKeepsTwoNativeEdits() {
        val registration = write("caller/Use.java", caller)
        val probe = write("hooks/Probe.java", forwarder(""))
        val result = UnusedSpawnRandom().apply(project)
        assertEquals(2, result.changeCount)
        assertTrue(result.skipped.isEmpty())
        assertTrue(registration.readText().contains("(java.util.Random) null"))
        assertTrue(probe.readText().contains("(net.minecraft.util.RandomSource) null"))
    }

    private val caller = """
        package caller;
        import hooks.Probe;
        import net.minecraft.world.entity.SpawnPlacements;
        public final class Use {
            public static void install() { SpawnPlacements.register(null, null, null, Probe::eligible); }
        }
    """.trimIndent()

    private fun forwarder(clause: String) = """
        package hooks;
        import java.util.Random;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.Mob;
        import net.minecraft.world.entity.MobSpawnType;
        import net.minecraft.world.level.LevelAccessor;
        public final class Probe$clause {
            public static boolean eligible(EntityType<? extends Mob> e, LevelAccessor level, MobSpawnType reason, BlockPos pos, Random rnd) {
                return Mob.checkMobSpawnRules(e, level, reason, pos, rnd);
            }
        }
    """.trimIndent()

    private fun write(relative: String, input: String): Path {
        val file = project.resolve("src/main/java").resolve(relative)
        file.parent.createDirectories()
        file.writeText(input)
        return file
    }
}
