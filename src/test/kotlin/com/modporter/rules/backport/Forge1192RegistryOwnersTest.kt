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

    @Test fun `preserves sound registry lookup and holder key ownership`() {
        java.parent.createDirectories()
        val sound = java.parent.resolve("Audio.java")
        sound.writeText("""
            package example;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            class Audio {
                void read(ResourceLocation id) {
                    SoundEvent value = BuiltInRegistries.SOUND_EVENT.get(id);
                    BuiltInRegistries.SOUND_EVENT.getResourceKey(value)
                        .ifPresent(key -> BuiltInRegistries.SOUND_EVENT.getHolderOrThrow(key));
                }
            }
        """.trimIndent())
        val tag = java.parent.resolve("Sounds.java")
        tag.writeText("""
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.tags.TagKey;
            class Sounds {
                TagKey<SoundEvent> tag(ResourceLocation id) {
                    return TagKey.create(Registries.SOUND_EVENT, id);
                }
            }
        """.trimIndent())
        val result = Forge1192RegistryOwners.apply(dir)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(4, result.changes.size)
        assertContains(sound.readText(), "Registry.SOUND_EVENT.get(id)")
        assertContains(sound.readText(), "Registry.SOUND_EVENT.getResourceKey(value)")
        assertContains(sound.readText(), "Registry.SOUND_EVENT.getHolderOrThrow(key)")
        assertContains(tag.readText(), "TagKey.create(Registry.SOUND_EVENT_REGISTRY, id)")
        val second = Forge1192RegistryOwners.apply(dir)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }
    @Test
    fun `holds whole registry traversal and leaves every file in this pass byte-identical`() {
        val setup = dir.resolve("src/main/java/example")
        setup.createDirectories()
        val safe = setup.resolve("ALeaf.java")
        safe.writeText("""
            package example;
            import net.minecraft.core.registries.BuiltInRegistries;
            class ALeaf { Object run() { return BuiltInRegistries.SOUND_EVENT; } }
        """.trimIndent())
        val leafBefore = safe.readText()
        val scope = setup.resolve("ZRoot.java")
        for ((prefix, expression) in listOf(
            "import net.minecraft.core.registries.BuiltInRegistries;" to "BuiltInRegistries.REGISTRY.keySet()",
            "" to "net.minecraft.core.registries.BuiltInRegistries.REGISTRY",
            "import static net.minecraft.core.registries.BuiltInRegistries.REGISTRY;" to "REGISTRY.keySet()",
        )) {
            scope.writeText("package example;\n$prefix\nclass ZRoot { Object run() { return $expression; } }")
            val before = scope.readText()
            val analyzed = Forge1192RegistryOwners.analyze(dir)
            val applied = Forge1192RegistryOwners.apply(dir)
            assertTrue(applied.changes.isEmpty())
            assertEquals(analyzed.errors, applied.errors)
            assertContains(applied.errors.single(), "native root membership differs")
            assertEquals(before, scope.readText())
            assertEquals(leafBefore, safe.readText())
        }
    }

}
