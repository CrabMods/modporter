package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192WorldOwnerProofTest {
    @TempDir lateinit var dir: Path
    private val rule = Forge1192EntityLevelAccess
    private val reader = """
        package preview;
        import net.minecraft.world.entity.player.Player;
        class Preview {
            Object get(Object target, boolean render, boolean cached) {
                if (!(target instanceof Player player)) return null;
                if (render) {
                    if (!cached) return query(player, player /* keep */ .level());
                }
                return null;
            }
            boolean present(Object target) {
                if (!(target instanceof Player selected) || selected.level() == null) return false;
                return selected.level() != null;
            }
            void capture(Object target) {
                if (target instanceof Player player && player.level() != null) {
                    receive(() -> player.level());
                }
            }
        }
    """.trimIndent()

    private fun source(path: String, body: String): Path =
        dir.resolve("src/$path").also { it.parent.createDirectories(); it.writeText(body) }

    @Test fun preserveNestedGuardAndCallback() {
        val raw = reader.replace("    ", "\t").replace("\n", "\r\n")
        val path = source("main/java/preview/Preview.java", raw)
        val dry = rule.analyze(dir)
        assertEquals(5, dry.changeCount)
        assertEquals(0, dry.errorCount)
        assertEquals(raw, path.readText())
        assertEquals(dry, rule.apply(dir))
        assertEquals(raw.replace(".level()", ".getLevel()"), path.readText())
        assertEquals(0, rule.apply(dir).changeCount)
    }

    @Test fun sameFqnOrEncodedDeclarationElsewhereHoldsEveryEdit() {
        val readerPath = source("main/java/preview/Preview.java", reader)
        val unaffected = source("main/java/preview/Before.java", """
            package preview;
            import net.minecraft.world.entity.Entity;
            class Before { Object fetch(Entity e) { return e.level(); } }
        """.trimIndent())
        val original = unaffected.readText()
        val path = source("generated/java/outside/Other.java", "")
        for (pkg in listOf("net.minecraft", "n\\u0065t.minecraft")) {
            val shadow = "package $pkg.world.entity.player; class Player { String level() { return null; } }"
            path.writeText(shadow)
            val dry = rule.analyze(dir)
            assertEquals(dry, rule.apply(dir))
            assertEquals(0, dry.changeCount)
            assertTrue(dry.refusals.single().reason.contains("net.minecraft.world.entity.player.Player"))
            assertEquals(reader, readerPath.readText())
            assertEquals(original, unaffected.readText())
            assertEquals(shadow, path.readText())
        }
    }

    @Test fun inheritedTypeFromClassOrInterfaceWinsOverImportedPlayer() {
        for (base in listOf("extends Base", "implements Alias")) {
            val body = reader.replace("class Preview", "class Preview $base")
            val path = source("main/java/preview/Preview.java", body)
            val dry = rule.analyze(dir)
            assertEquals(dry, rule.apply(dir))
            assertEquals(1, dry.refusals.size)
            assertEquals(0, dry.changeCount)
            assertEquals(body, path.readText())
        }
    }

    @Test fun replacedOuterEventClassInvalidatesInheritedMemberDescriptor() {
        val raw = """
            package preview;
            import net.minecraftforge.event.TickEvent;
            class Read { Object get(TickEvent.PlayerTickEvent e) { return e.player.level(); } }
        """.trimIndent()
        val path = source("main/java/preview/Read.java", raw)
        source("main/java/foreign/TickEvent.java", """
            package net.minecraftforge.event;
            public class TickEvent { public static class PlayerTickEvent { public Other player; } }
        """.trimIndent())
        assertEquals(1, rule.apply(dir).refusals.size)
        assertEquals(raw, path.readText())
    }

    @Test fun invalidArmAndForeignPatternDoNotBindNativePlayer() {
        val raw = """
            package preview;
            import net.minecraft.world.entity.player.Player;
            class WrongArm {
                Foreign player;
                void f(Object target, boolean enabled) {
                    if (enabled || target instanceof Player player) receive(player.level());
                    if (!(target instanceof Player player)) note();
                    receive(player.level());
                }
            }
        """.trimIndent()
        val file = source("main/java/preview/WrongArm.java", raw)
        val foreign = reader.replace("net.minecraft.world.entity.player", "other")
        val other = source("main/java/preview/Preview.java", foreign)
        assertEquals(0, rule.apply(dir).changeCount)
        assertEquals(raw, file.readText())
        assertEquals(foreign, other.readText())
    }
    @Test fun virtualOverrideInASeparateDirectIndirectOrAnonymousPlayerHoldsTheCallGraph() {
        val path = source("main/java/preview/Preview.java", reader)
        for (extra in listOf(
            "abstract class Override extends Player { public Level level() { return extra; } }",
            "abstract class Override extends Another { public Level getLevel() { return extra; } } " +
                "abstract class Another extends Player {}",
            "class Other { Object x = new Player() { public Level level() { return extra; } }; }",
        )) {
            source("main/java/preview/Parent.java", "package preview; $extra")
            val dry = rule.analyze(dir)
            assertEquals(dry, rule.apply(dir))
            assertTrue(dry.refusals.single().reason.contains("override"))
            assertEquals(reader, path.readText())
        }
        source("main/java/preview/Parent.java", "package preview; class Panel extends Widget { int getLevel() { return 1; } }")
        assertEquals(5, rule.apply(dir).changeCount)
    }

    @Test fun javacDiscardsIgnorableCodepointsInEitherThePackageOrTheType() {
        val caller = source("main/java/preview/Preview.java", reader)
        val shadow = source("main/java/disguised/Player.java", "")
        for (text in listOf(
            "package n\u200Bet.minecraft.world.entity.player; class Player {}",
            "package n\\u200Bet.minecraft.world.entity.player; class Player {}",
            "package net.minecraft.world.entity.player; class Play\u200Ber {}",
        )) {
            shadow.writeText(text)
            val dry = rule.analyze(dir)
            assertEquals(dry, rule.apply(dir))
            assertEquals(1, dry.refusals.size)
            assertEquals(reader, caller.readText())
        }
    }
}
