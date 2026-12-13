package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class OrdinarySpawnOutputTest {
    private val caller = Path.of("src/main/java/demo/Registration.java")
    private val hook = Path.of("src/main/java/hooks/Choice.java")
    private val readOnly = setOf(OWNER_READ)
    private val writable = readOnly + OWNER_WRITE
    private val register = """
        package demo;
        import hooks.Choice;
        import net.minecraft.world.entity.SpawnPlacements;
        public class Registration {
            static void install() {
                SpawnPlacements.register(null, null, null, Choice::accept);
            }
        }
    """.trimIndent()
    private val callback = """
        package hooks;
        import java.util.Random;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.Mob;
        import net.minecraft.world.entity.MobSpawnType;
        import net.minecraft.world.level.LevelAccessor;
        public class Choice {
            public static boolean accept(EntityType<? extends Mob> mob, LevelAccessor level, MobSpawnType reason, BlockPos point, Random random) {
                return Mob.checkMobSpawnRules(mob, level, reason, point, random);
            }
        }
    """.trimIndent()
    private val withFormula = callback.replace("import java.util.Random;", """
        import java.util.Random;
        import net.minecraft.world.level.storage.loot.functions.ApplyBonusCount;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Redirect;
    """.trimIndent()) + "\n" + """
        @Mixin(ApplyBonusCount.class)
        abstract class EnchantmentBonus {
            @Redirect(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/loot/functions/ApplyBonusCount${'$'}Formula;calculateNewCount(Ljava/util/Random;II)I"))
            int apply(ApplyBonusCount.Formula f, Random r, int level, int count) {
                return f.calculateNewCount(r, level, count);
            }
        }
    """.trimIndent()

    private fun setup(root: Path, first: String = register, second: String = callback, lock: Boolean = true): Path {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val input = Files.createDirectory(root.resolve("input"))
        for ((file, text) in mapOf(caller to first, hook to second)) {
            val path = input.resolve(file)
            Files.createDirectories(path.parent)
            Files.writeString(path, text)
            Files.setPosixFilePermissions(path, if (lock) readOnly else writable)
        }
        return input
    }

    private fun steps(options: PipelineOptions) = Forge1182ToForge1192RulePackProvider().create(
        MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        ), allowExperimental = true), options
    )

    private fun key(path: Path) = checkNotNull(Files.readAttributes(path, BasicFileAttributes::class.java).fileKey())

    private fun sequential(root: Path, locked: Boolean) {
        if (locked) Files.newDirectoryStream(root).use { assumeTrue(it is SecureDirectoryStream<*>) }
        val original = setup(root, second = withFormula, lock = locked)
        Files.setPosixFilePermissions(original.resolve(caller), writable)
        val out = root.resolve("output")
        val options = PipelineOptions()
        val passes = steps(options)
        val first = passes.filterIsInstance<UnusedSpawnRandom>().single()
        val second = passes.filterIsInstance<ForgeLootFormulaRedirect>().single()
        assertTrue(first.order < second.order)
        val args = (0..4).map { "modporterSpawnArg$it" }
        val enrollment = register.replace("Choice::accept",
            "(${args.joinToString()}) -> Choice.accept(${args.take(4).joinToString()}, (java.util.Random) null)")
        val forward = withFormula.replace(", point, random);", ", point, (net.minecraft.util.RandomSource) null);")
        val final = forward
            .replace("calculateNewCount(Ljava/util/Random;", "calculateNewCount(Lnet/minecraft/util/RandomSource;")
            .replace("Formula f, Random r", "Formula f, net.minecraft.util.RandomSource r")
        fun compare(c: String, h: String) {
            assertEquals(register, Files.readString(original.resolve(caller)))
            assertEquals(withFormula, Files.readString(original.resolve(hook)))
            assertEquals(c, Files.readString(out.resolve(caller)))
            assertEquals(h, Files.readString(out.resolve(hook)))
            for (file in listOf(caller, hook)) {
                assertFalse(Files.isSameFile(original.resolve(file), out.resolve(file)))
                val expected = if (file == hook && locked) readOnly else writable
                for (dir in listOf(original, out)) assertEquals(expected, Files.getPosixFilePermissions(dir.resolve(file)))
            }
        }
        options.portOutput.copyForPort(original, out).use {
            val oldCaller = key(out.resolve(caller))
            val oldTarget = key(out.resolve(hook))
            val preview = first.analyze(out)
            assertEquals(2, preview.changeCount)
            compare(register, withFormula)
            assertEquals(preview, first.apply(out))
            compare(enrollment, forward)
            val installed = key(out.resolve(hook))
            if (locked) {
                assertNotEquals(oldCaller, key(out.resolve(caller)))
                assertNotEquals(oldTarget, installed)
            } else {
                assertEquals(oldCaller, key(out.resolve(caller)))
                assertEquals(oldTarget, installed)
            }
            val following = second.analyze(out)
            compare(enrollment, forward)
            assertEquals(2, following.changeCount)
            assertEquals(following, second.apply(out))
            assertEquals(installed, key(out.resolve(hook)))
            compare(enrollment, final)
        }
        compare(enrollment, final)
    }

    @Test fun secondRuleUsesTheNewReadOnlyCopy(@TempDir root: Path) =
        sequential(root, true)

    @Test fun sameTwoRulesKeepTheWritableOutput(@TempDir root: Path) =
        sequential(root, false)

    @Test fun aSingleRegistrationIsEditedInPlaceOnlyInTheCopy(@TempDir root: Path) {
        val simple = callback.replace("Mob.checkMobSpawnRules(mob, level, reason, point, random)", "mob != null")
        val src = setup(root, second = simple)
        val out = root.resolve("output")
        val options = PipelineOptions()
        options.portOutput.copyForPort(src, out).use {
            val prior = key(out.resolve(caller))
            val result = steps(options).filterIsInstance<UnusedSpawnRandom>().single().apply(out)
            assertEquals(1, result.changeCount)
            assertEquals(prior, key(out.resolve(caller)))
            assertTrue(Files.readString(out.resolve(caller)).contains("(java.util.Random) null"))
            assertEquals(simple, Files.readString(out.resolve(hook)))
        }
        assertEquals(register, Files.readString(src.resolve(caller)))
        assertEquals(readOnly, Files.getPosixFilePermissions(out.resolve(caller)))
    }

    @Test fun inheritedRegistrationRemainsUnchanged(@TempDir root: Path) {
        val source = register.replace("class Registration {", "class Registration extends Choice.Parent {")
        val support = callback.dropLast(1) + """
            public static class Parent {
                protected static final Registry SpawnPlacements = new Registry();
            }
            public interface Predicate {
                boolean test(EntityType<? extends Mob> type, LevelAccessor level, MobSpawnType reason, BlockPos point, Random random);
            }
            public static final class Registry {
                public void register(Object a, Object b, Object c, Predicate choice) {}
            }
        }
        """.trimIndent()
        val src = setup(root, source, support)
        val dest = root.resolve("output")
        val options = PipelineOptions()
        options.portOutput.copyForPort(src, dest).use {
            val pass = steps(options).filterIsInstance<UnusedSpawnRandom>().single()
            val result = pass.apply(dest)
            assertEquals(0, result.changeCount)
            assertTrue(result.skipped.single().contains("inherited registration value"))
        }
        for (dir in listOf(src, dest)) {
            assertEquals(source, Files.readString(dir.resolve(caller)))
            assertEquals(support, Files.readString(dir.resolve(hook)))
            for (file in listOf(caller, hook)) assertEquals(readOnly, Files.getPosixFilePermissions(dir.resolve(file)))
        }
    }

    @Test fun anOrdinaryPassWithoutACopyCannotGrantWriteAccess(@TempDir root: Path) {
        val src = setup(root)
        assumeFalse(Files.isWritable(src.resolve(caller)))
        val pass = steps(PipelineOptions()).filterIsInstance<UnusedSpawnRandom>().single()
        assertThrows(AccessDeniedException::class.java) { pass.apply(src) }
        assertEquals(register, Files.readString(src.resolve(caller)))
        assertEquals(callback, Files.readString(src.resolve(hook)))
        for (file in listOf(caller, hook)) assertEquals(readOnly, Files.getPosixFilePermissions(src.resolve(file)))
    }

    private fun abort(root: Path, throwDuringInstall: Boolean) {
        val src = setup(root)
        val out = root.resolve("output")
        val output = PipelineOptions().portOutput
        output.copyForPort(src, out).use {
            val changes = linkedMapOf(
                out.resolve(caller) to (register to "new caller"),
                out.resolve(hook) to (callback to "new callback"),
            )
            if (throwDuringInstall) {
                assertThrows(IOException::class.java) {
                    output.replaceCopiedGroup(out, changes) { throw IOException("cancelled") }
                }
            } else {
                // A no-op is not a verified installation.
                assertThrows(IllegalStateException::class.java) { output.replaceCopiedGroup(out, changes) {} }
            }
            for (file in listOf(caller, hook)) {
                assertThrows(IllegalStateException::class.java) { output.writeString(out.resolve(file), "unexpected") }
                assertEquals(readOnly, Files.getPosixFilePermissions(out.resolve(file)))
                assertEquals(Files.readString(src.resolve(file)), Files.readString(out.resolve(file)))
            }
        }
    }

    @Test fun installerFailureBlocksBothEdits(@TempDir root: Path) = abort(root, true)
    @Test fun incompleteVerificationBlocksBothEdits(@TempDir root: Path) = abort(root, false)
}
