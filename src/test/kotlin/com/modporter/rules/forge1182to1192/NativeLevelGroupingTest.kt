package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeLevelGroupingTest {
    private fun sample(expr: String) = """
        package sample;
        import java.util.Random;
        import net.minecraft.world.level.Level;

        public final class Whorl {
            public static int leaves(Level level) {
                final Random saved = $expr;
                return saved.nextInt(31);
            }
        }
    """.trimIndent()

    private fun verify(root: Path, source: String, migrate: Boolean, skip: String? = null) {
        val file = root.resolve("src/main/java/sample/Whorl.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        val pass = BlockTickRandomSource()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(file))
        assertEquals(if (migrate) 1 else 0, preview.changeCount)
        if (skip == null) assertTrue(preview.skipped.isEmpty())
        else assertTrue(preview.skipped.single().contains(skip))
        assertEquals(preview, pass.apply(root))
        val expected = if (migrate) source.replace("Random saved", "net.minecraft.util.RandomSource saved") else source
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.analyze(root).changeCount)
    }

    @Test fun ungroupedLevelStillMigrates(@TempDir root: Path) {
        verify(root, sample("level.getRandom()"), true)
    }

    @Test fun groupedInitializer(@TempDir root: Path) {
        verify(root, sample("(level.getRandom())"), true)
    }

    @Test fun groupedReceiver(@TempDir root: Path) {
        verify(root, sample("(level).getRandom()"), true)
    }

    @Test fun nestedGroupingAndCommentsArePreserved(@TempDir root: Path) {
        verify(root, sample("(( /* getter */ ((level)).getRandom() ))"), true)
    }

    @Test fun homonymousOwnerIsNotVanilla(@TempDir root: Path) {
        val source = sample("(level).getRandom()")
            .replace("import net.minecraft.world.level.Level;", "class Level { Random getRandom() { return new Random(); } }")
        verify(root, source, false)
    }

    @Test fun authoredLevelInMainIsNotVanilla(@TempDir root: Path) {
        val file = root.resolve("src/main/java/net/minecraft/world/level/Level.java")
        Files.createDirectories(file.parent)
        val source = "package net.minecraft.world.level; public class Level { " +
            "public java.util.Random getRandom() { return new java.util.Random(); } }"
        Files.writeString(file, source)
        for (expr in listOf("level.getRandom()", "(level.getRandom())", "(level).getRandom()")) {
            verify(root, sample(expr), false)
        }
        assertEquals(source, Files.readString(file))
    }

    @Test fun generatedLevelOverridesImportSpelling(@TempDir root: Path) {
        val file = root.resolve("src/generated/java/net/minecraft/world/level/Level.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "package net.minecraft.world.level; public class Level {}")
        verify(root, sample("(level).getRandom()"), false)
    }

    @Test fun unprovenInventoryDoesNotAdmitGrouping(@TempDir root: Path) {
        val file = root.resolve("src/generated/java/sample/Incomplete.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "package sample; class Incomplete {")
        verify(root, sample("(level.getRandom())"), false)
        verify(root, sample("level.getRandom()"), true)
    }

    @Test fun inheritedNestedLevelCannotProveTheReceiver(@TempDir root: Path) {
        val source = sample("(level).getRandom()").replace("class Whorl {", "class Whorl extends Parent {")
        val parent = root.resolve("src/main/java/sample/Parent.java")
        Files.createDirectories(parent.parent)
        Files.writeString(parent, "package sample; class Parent { static class Level { " +
            "java.util.Random getRandom() { return new java.util.Random(); } } }")
        verify(root, source, false)
    }

    @Test fun onlyTheFullyQualifiedOwnerConflicts(@TempDir root: Path) {
        val local = root.resolve("src/main/java/others/Level.java")
        Files.createDirectories(local.parent)
        Files.writeString(local, "package others; class Level {}")
        verify(root, sample("(level).getRandom()"), true)
    }

    @Test fun aCastDoesNotProveProducerOwnership(@TempDir root: Path) {
        verify(root, sample("((Level) level).getRandom()").replace("Level level", "Object level"), false)
    }

    @Test fun noNewLootProducerShape(@TempDir root: Path) {
        val source = sample("(level.getRandom())")
            .replace("net.minecraft.world.level.Level", "net.minecraft.world.level.storage.loot.LootContext")
            .replace("Level level", "LootContext level")
        verify(root, source, false)
    }

    @Test fun groupedInputStillRequiresSupportedDraws(@TempDir root: Path) {
        val source = sample("(level).getRandom()").replace("saved.nextInt(31)", "(int) saved.nextGaussian()")
        verify(root, source, false, "unsupported native getRandom result usage")
    }

    @Test fun groupedInputStillRequiresAPositiveBound(@TempDir root: Path) {
        verify(root, sample("(level.getRandom())").replace("nextInt(31)", "nextInt(0)"), false, "bound not proved positive")
    }
}
