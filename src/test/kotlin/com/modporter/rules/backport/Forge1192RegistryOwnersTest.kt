package com.modporter.rules.backport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Forge1192RegistryOwnersTest {
    @TempDir lateinit var dir: Path
    private val java get() = dir.resolve("src/main/java/example/Statistics.java")
    private val original = """
        package example;
        import net.minecraft.core.Registry;
        import net.minecraft.core.registries.BuiltInRegistries;
        class Statistics {
            void register() { Registry.register(BuiltInRegistries.CUSTOM_STAT, key(), key()); }
        }
    """.trimIndent()

    @Test fun `migrates only reviewed registry field and removes the replaced import`() {
        java.parent.createDirectories()
        java.writeText(original)
        val dry = Forge1192RegistryOwners.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(1, dry.changes.size)
        assertEquals(original, java.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(dir))
        assertContains(java.readText(), "Registry.register(Registry.CUSTOM_STAT, key(), key())")
        assertFalse(java.readText().contains("BuiltInRegistries"))
        val second = Forge1192RegistryOwners.apply(dir)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `rejects unknown and shadowed old owners without writing even another valid file`() {
        java.parent.createDirectories()
        java.writeText(original)
        val bad = java.parent.resolve("Unknown.java")
        for (input in listOf(original.replace("CUSTOM_STAT", "DYNAMIC_UNKNOWN"),
            original.replace("void register()", "void register(Object BuiltInRegistries)"),
            original.replace("void register()", "void register(BuiltInRegistries type)"))) {
            bad.writeText(input)
            val result = Forge1192RegistryOwners.apply(dir)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(input, bad.readText())
            assertEquals(original, java.readText())
        }
    }
}
