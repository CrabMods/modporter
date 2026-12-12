package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgePrivateBlockFlowTest {
    @TempDir lateinit var project: Path
    private val source = """
        package independent;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.level.block.Block;
        import net.minecraftforge.registries.ForgeRegistries;
        import java.util.Objects;
        final class Locator {
            static String format(ResourceLocation key) {
                return relay(true, Objects.requireNonNull(ForgeRegistries.BLOCKS.getValue(key)));
            }
            private static String relay(boolean flag, Block value) {
                return flag ? suffix(value) : Locator.suffix(value);
            }
            private static String suffix(Block input) {
                return String.format("id=%s", Objects.requireNonNull(input.getRegistryName()).getPath());
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val beforeRelay = "return relay(true,"
    private val branch = "return flag ? "
    private val getter = "input.getRegistryName()"
    private val producer = "Objects.requireNonNull(ForgeRegistries.BLOCKS.getValue(key))"
    private val privateBody = "private static String suffix(Block input)"
    private fun extra(text: String) = source.replace(privateBody, text + "\r\n    " + privateBody)

    private fun role(part: String): String {
        val file = System.getProperty("modporter.test." + part + "Manifest")
        assumeTrue(file != null, "Requires each historical userdev and the target userdev")
        val bytes = Files.readAllBytes(Path.of(requireNotNull(file)))
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "\t" + file
    }
    private fun evidence() = listOf("originalNamed", "namedResourceOld", "namedResourceTarget")
        .joinToString("\t") { role(it) }

    private fun verify(text: String, accept: Boolean = false, flow: Boolean = true) {
        val file = Files.createDirectories(project.resolve("src/main/java/independent")).resolve("Locator.java")
        Files.writeString(file, text)
        val pass = ForgeBlockHolderLookup(evidence(), flow)
        val dry = pass.analyze(project)
        assertEquals(text, Files.readString(file))
        val applied = pass.apply(project)
        assertEquals(dry.changes, applied.changes)
        assertEquals(dry.refusals, applied.refusals)
        val actual = Files.readString(file)
        if (!accept) {
            assertTrue(applied.errorCount > 0 && applied.changes.isEmpty())
            assertEquals(text, actual)
            return
        }
        assertEquals(0, applied.errorCount)
        assertEquals(listOf(ForgeBlockHolderLookup.flowRule), applied.acceptedMatches)
        assertEquals(text.replace(getter,
            "net.minecraftforge.registries.ForgeRegistries.BLOCKS.getHolder(input)" +
                ".filter(net.minecraft.core.Holder::isBound).flatMap(net.minecraft.core.Holder::unwrapKey)" +
                ".map(net.minecraft.resources.ResourceKey::location).orElse(null)"), actual)
    }

    @Test fun resolvedStockHomonymIsNotAPrivateCaller() = verify(source
        .replace("format(ResourceLocation", "entry(ResourceLocation").replace("suffix(", "format("), true)
    @Test fun twoEdgesOneArgumentSlot() = verify(source, true)
    @Test fun secondCheckedRoot() = verify(extra(
        "static String other(ResourceLocation key) { return suffix($producer); }").replace("getPath()", "getNamespace()"), true)
    @Test fun oldProfileStillRequiresALocal() = verify(source, flow = false)
    @Test fun noOpenCallee() = verify(source.replace(privateBody, privateBody.removePrefix("private ")))
    @Test fun noOpenIntermediary() = verify(source.replace("private static String relay", "public static String relay"))
    @Test fun noMixedRoot() = verify(extra("static String other(Block b) { return suffix(b); }"))
    @Test fun noUncheckedOrigin() = verify(source.replace(producer,"ForgeRegistries.BLOCKS.getValue(key)"))
    @Test fun noUnobservedOrigin() = verify(source.replace(beforeRelay + " " + producer + ");", "return null;"))
    @Test fun noRecursiveEvidence() = verify(source.replace("Locator.suffix(value)", "relay(true,value)"))
    @Test fun noLateCalls() = verify(extra("static java.util.function.Function<Block,String> f = Locator::suffix;"))
    @Test fun noCapture() = verify(extra(
        "static java.util.function.Supplier<String> later(Block block) { return () -> suffix(block); }"))
    @Test fun noNestmate() = verify(extra(
        "static class Inner { static String other(ResourceLocation key) { return suffix($producer); } }"))
    @Test fun noRebinding() = verify(source.replace(branch, "(value) = null; " + branch))
    @Test fun noLeafRebinding() = verify(source.replace("return String.format", "input = null; return String.format"))
    @Test fun noImplicitKeyConsumption() = verify(source.replace("Objects.requireNonNull($getter).getPath()", getter))
    @Test fun noValueQualifiedStatic() = verify(source.replace("Locator.suffix", "new Locator().suffix"))
    @Test fun noOverloadSet() = verify(extra("static String suffix(String other) { return other; }"))
    @Test fun noShadowedPackage() = verify(source.replace("return String.format", "String net = null; return String.format"))
    @Test fun noUnresolvedCaller() = verify(source.replace(beforeRelay,
        "int oldOnly = ForgeRegistries.ENTITIES.getValues().size(); " + beforeRelay))
    @Test fun noAnnotatedDispatch() = verify(source.replace(privateBody, "@Deprecated " + privateBody))
    @Test fun noCommentLoss() = verify(source.replace(getter, "input./*keep*/getRegistryName()"))
}
