package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeBlockHolderLookupTest {
    @TempDir lateinit var project: Path
    private val source = """
        package independent;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.block.Block;
        import net.minecraftforge.registries.ForgeRegistries;
        import java.util.Objects;
        final class Locator {
            static ResourceLocation name(ResourceLocation key) {
                Block target = ForgeRegistries.BLOCKS.getValue(key);
                return Objects.requireNonNull(target).getRegistryName(); // preserve
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val checked = "Objects.requireNonNull(target)"
    private val lookup = "ForgeRegistries.BLOCKS.getValue(key)"

    private fun role(part: String): String {
        val file = System.getProperty("modporter.test." + part + "Manifest")
        assumeTrue(file != null, "Requires each historical userdev and the target userdev")
        val bytes = Files.readAllBytes(Path.of(requireNotNull(file)))
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "\t" + file
    }
    private fun evidence() = listOf("originalNamed", "namedResourceOld", "namedResourceTarget")
        .joinToString("\t") { role(it) }

    private fun verify(text: String, accepted: Boolean = false, roles: String = evidence()) {
        val file = Files.createDirectories(project.resolve("src/main/java/independent")).resolve("Locator.java")
        Files.writeString(file, text)
        val pass = ForgeBlockHolderLookup(roles)
        val dry = pass.analyze(project)
        assertEquals(text, Files.readString(file))
        val applied = pass.apply(project)
        assertEquals(dry.changes, applied.changes)
        assertEquals(dry.refusals, applied.refusals)
        val actual = Files.readString(file)
        if (!accepted) {
            assertTrue(applied.errorCount > 0 && applied.changes.isEmpty())
            assertEquals(text, actual)
            return
        }
        assertEquals(0, applied.errorCount)
        assertEquals(listOf(ForgeBlockHolderLookup.rule), applied.acceptedMatches)
        val receiver = if (checked in text) checked else "target"
        assertEquals(text.replace(receiver + ".getRegistryName()",
            "net.minecraftforge.registries.ForgeRegistries.BLOCKS.getHolder(" + receiver +
                ").filter(net.minecraft.core.Holder::isBound).flatMap(net.minecraft.core.Holder::unwrapKey)" +
                ".map(net.minecraft.resources.ResourceKey::location).orElse(null)"), actual)
    }
    @Test fun checkedRead() = verify(source, true)
    @Test fun checkedOrigin() = verify(source.replace(checked, "target")
        .replace(lookup, "Objects.requireNonNull($lookup)"), true)
    @Test fun localAssignment() = verify(source.replace("Block target =", "Block target = null; target ="), true)
    @Test fun noDirectNullableRead() = verify(source.replace(checked, "target"))
    @Test fun parenthesesDoNotAssertNonNull() = verify(source.replace(checked, "(target)"))
    @Test fun noExplicitRegistryName() = verify(source.replace("return Objects",
        "target.setRegistryName(key); return Objects"))
    @Test fun noParameterOrUnregisteredInput() = verify(source.replace(lookup, "null"))
    @Test fun noInterveningMutation() = verify(source.replace("return Objects", "target = null; return Objects"))
    @Test fun noCommentLoss() = verify(source.replace(".getRegistryName", "/*keep*/.getRegistryName"))
    @Test fun noShadowedStockRoot() = verify(source.replace("Block target", "Object net = null; Block target"))
    @Test fun noDeferredRead() = verify(source.replace("return Objects",
        "java.util.function.Supplier<ResourceLocation> later = () -> Objects").replace(" // preserve", " return later.get();"))
    @Test fun noContextEffects() = verify(source.replace("return Objects",
        "return key == null ? null : Objects"))
    @Test fun targetErrorInProtectedMethodRefusesTransaction() = verify(source.replace(
        "Block target =", "int size = ForgeRegistries.ENTITIES.getValues().size(); Block target ="))
    @Test fun noWrongManifest() = verify(source, roles = role("namedResourceOld") + "\t" +
        role("namedResourceOld") + "\t" + role("namedResourceTarget"))
    @Test fun noDigestDrift() = verify(source, roles = "0".repeat(64) + evidence().substring(64))
}
