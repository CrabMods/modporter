package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeNamedResourceContractsTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java")
    private val key = "forge-named-constant-resource-factory"
    private val sound = "forge-named-stock-sound-location"
    private val text = """
        package example;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.sounds.SoundEvents;
        public class Values {
            private static final String SPACE = "minecraft";
            public static String first() {
                return SoundEvents.AMBIENT_CAVE.getRegistryName()
                    .toString();
            }
            public ResourceLocation create() {
                return new ResourceLocation(Values.SPACE, /* retain */ "sounds/options");
            }
            public static final ResourceLocation CONSTANT =
                new net.minecraft.resources.ResourceLocation(SPACE, "sounds/button");
        }
    """.trimIndent().replace("\n", "\r\n")
    private fun write(value: String = text, file: Path = root.resolve("example/Values.java")): Path {
        Files.createDirectories(file.parent)
        return Files.writeString(file, value)
    }
    private fun pass(swapped: Boolean = false): ForgeNamedResourceContracts {
        val old = System.getProperty("modporter.test.namedResourceOldManifest")
        val target = System.getProperty("modporter.test.namedResourceTargetManifest")
        assumeTrue(old != null && target != null, "Both complete named Forge compiler manifests are required")
        val cp = listOf(requireNotNull(old), requireNotNull(target))
        val files = if (swapped) cp.reversed() else cp
        return ForgeNamedResourceContracts(files.flatMap {
            listOf(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(it)))), it)
        }.joinToString("\t"))
    }
    @Test fun evidenceIsNotInferredFromSourceOrAnotherProfile() {
        val p = write()
        for (candidate in listOf(ForgeNamedResourceContracts("missing"), ForgeNamedResourceContracts("", true))) {
            assertEquals(setOf(key, sound), candidate.registeredRuleIds)
            val result = candidate.apply(project)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
            assertEquals(text, Files.readString(p))
        }
    }
    @Test fun oneFileStillHasThreeIndependentlyReportedSitesAndOneAtomicImage() {
        val p = write()
        val generated = write("{}", project.resolve("src/generated/resources/assets/samples/models/one.json"))
        val pass = pass()
        val dry = pass.analyze(project)
        assertTrue(dry.refusals.isEmpty(), dry.refusals.toString())
        assertEquals(listOf(sound, key, key), dry.acceptedMatches)
        assertEquals(dry.acceptedMatches, dry.changes.map { it.ruleId })
        assertEquals(text, Files.readString(p))
        val actual = pass.apply(project)
        assertEquals(dry.changes, actual.changes)
        assertEquals(dry.acceptedMatches, actual.acceptedMatches)
        val factory = "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("
        assertEquals(text.replace("new ResourceLocation(", factory)
            .replace("new net.minecraft.resources.ResourceLocation(", factory)
            .replace("getRegistryName()", "getLocation()"), Files.readString(p))
        assertEquals("{}", Files.readString(generated))
        val post = pass.analyze(project)
        assertTrue(post.refusals.isEmpty() && post.changes.isEmpty())
    }
    @Test fun wrongReleaseAndGeneratedSourcesCannotBeCompilerInputs() {
        val p = write()
        assertTrue(pass(swapped = true).apply(project).refusals.isNotEmpty())
        write("class Decoy {}", project.resolve("src/generated/resources/assets/tests/Decoy.java"))
        assertTrue(pass().apply(project).refusals.isNotEmpty())
        assertEquals(text, Files.readString(p))
    }
    @Test fun unaccountedConstructorHoldsOtherFileAndStockSound() {
        val p = write()
        val pass = pass()
        val other = root.resolve("example/Other.java")
        for (expression in listOf(
            "new ResourceLocation(((Other)null).SPACE, \"slot\")",
            "new ResourceLocation(System.getProperty(\"space\"), \"slot\")",
            "new ResourceLocation(\"UPPER\", \"slot\")",
            "new /* important */ ResourceLocation(\"abc\", \"slot\")",
            "new ResourceLocation(\"abc\", \"slot\") {}"
        )) {
            val source = """
                package example;
                import net.minecraft.resources.ResourceLocation;
                class Other {
                    static final String SPACE = "other";
                    ResourceLocation key() { return $expression; }
                }
            """.trimIndent()
            write(source, other)
            val result = pass.apply(project)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), expression)
            assertEquals(source, Files.readString(other))
            assertEquals(text, Files.readString(p))
        }
    }
    @Test fun targetSpellingCaptureStillFailsOnRebinding() {
        val before = text.replace("class Values {", "class Values { private static final Object net = new Object();")
        val p = write(before)
        val result = pass().apply(project)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(before, Files.readString(p))
    }
    @Test fun nonStockOwnerAndNonStringResultAreNotEquivalent() {
        val source = """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            class Holder {
                ResourceLocation raw() { return SoundEvents.AMBIENT_CAVE.getRegistryName(); }
                String caller(SoundEvent value) { return value.getRegistryName().toString(); }
                String alias() { SoundEvent s = SoundEvents.AMBIENT_CAVE; return s.getRegistryName().toString(); }
                ResourceLocation dynamic(String id) { return new ResourceLocation(id); }
            }
        """.trimIndent()
        val p = write(source)
        val result = pass().apply(project)
        assertTrue(result.refusals.isEmpty() && result.changes.isEmpty())
        assertEquals(source, Files.readString(p))
    }
    @Test fun platformLookalikesAreNotJavaEvidence() {
        val p = write()
        write("package net.minecraft.extra; final class Other {}", root.resolve("net/minecraft/extra/Other.java"))
        val result = pass().apply(project)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(text, Files.readString(p))
    }
}
