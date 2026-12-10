package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1122StatePropertyCollisionTest {
    @TempDir lateinit var root: Path

    @Test fun sdkOwnerQualifiesOnlyNativePropertyBeforeAuthorProperty() {
        val sdk = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(!sdk.isNullOrBlank(), "Full native SDK test needs an authenticated Forge 2859 named ABI")
        val sources = Files.createDirectories(root.resolve("src/main/java"))
        Files.writeString(sources.resolve("Authored.java"), """
            class Authored { enum Property { SELECTABLE, SOLID } }
        """.trimIndent().replace("class Authored", "package sample; public class Authored")
            .replace("enum Property", "public enum Property"))
        val file = sources.resolve("Anchor.java")
        val input = """
            package sample;
            import sample.Authored.Property;
            import net.minecraft.block.state.IBlockState;
            import net.minecraft.block.properties.IProperty;
            class Anchor {
                Object author = Property.SOLID;
                IProperty<?> prop;
                Object make() { return new IProperty[] { prop }; }
                int own(Property arg) { return arg.ordinal(); }
                <T extends Comparable<T>> T get(IBlockState state, IProperty<T> key) {
                    return state.getValue(key);
                }
            }
        """.trimIndent()
        // SourceTypeSolver uses a package-to-path layout, as in both real originals.
        val pkg = Files.createDirectories(sources.resolve("sample"))
        Files.move(sources.resolve("Authored.java"), pkg.resolve("Authored.java"))
        val path = pkg.resolve(file.fileName)
        Files.writeString(path, input)
        val pass = Forge1122StatePropertiesPass(sdk)
        val dry = pass.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.errors.toString())
        assertTrue(dry.skipped.isEmpty(), dry.skipped.toString())
        assertEquals(input, Files.readString(path))
        val applied = pass.apply(root)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertEquals(1, applied.changeCount)
        val output = Files.readString(path)
        assertTrue("import sample.Authored.Property;" in output)
        assertTrue("Property.SOLID" in output)
        assertTrue("int own(Property arg)" in output)
        assertTrue("net.minecraft.state.Property<?> prop" in output)
        assertTrue("new net.minecraft.state.Property[]" in output)
        assertTrue("net.minecraft.state.Property<T> key" in output)
        assertTrue("state.get(key)" in output)
        assertFalse("import net.minecraft.state.Property;" in output)
        assertFalse("import net.minecraft.block.properties.IProperty;" in output)
    }
}
