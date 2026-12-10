package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192NativeTagKeyOwnersTest {
    @TempDir lateinit var project: Path

    private fun add(name: String, text: String) = project.resolve("src/main/java/example/$name.java").also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    @Test fun mapsOnlyActualRegistryKeysAndReusesAnExistingRegistryImport() {
        val file = add("Tags", """
            package example;
            import net.minecraft.core.Registry;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.TagKey;
            class Tags {
                void f(ResourceLocation name) {
                    TagKey.create(Registries.FLUID, name);
                    TagKey.create(Registries.ENTITY_TYPE, name);
                }
            }
        """)
        val prior = file.readText()
        val dry = Forge1192RegistryOwners.analyze(project)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(prior, file.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(project))
        val actual = file.readText()
        assertContains(actual, "TagKey.create(Registry.FLUID_REGISTRY, name);")
        assertContains(actual, "TagKey.create(Registry.ENTITY_TYPE_REGISTRY, name);")
        assertEquals(1, actual.lines().count { it == "import net.minecraft.core.Registry;" })
        assertTrue("import net.minecraft.core.registries.Registries;" !in actual)
        assertTrue(Forge1192RegistryOwners.apply(project).changes.isEmpty())
    }

    @Test fun addsTheTargetImportAndDoesNotChangeTagArguments() {
        val file = add("WithoutRegistry", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class WithoutRegistry { void f() { TagKey.create(Registries.FLUID, lookup()); } }
        """)
        val prior = file.readText()
        val result = Forge1192RegistryOwners.apply(project)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(1, result.changes.size)
        assertEquals(prior.replace("net.minecraft.core.registries.Registries","net.minecraft.core.Registry")
            .replace("Registries.FLUID","Registry.FLUID_REGISTRY"), file.readText())
    }

    @Test fun leavesForeignShadowMixedOrNewRegistryOwnersUnchanged() {
        val foreign = add("WrongOwner", """
            package example;
            import unrelated.Registries;
            import net.minecraft.tags.TagKey;
            class WrongOwner { void f() { TagKey.create(Registries.FLUID, lookup()); } }
        """)
        val wrongKeyContext = add("OtherMethod", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class OtherMethod { void f() { anything(Registries.FLUID, lookup()); } }
        """)
        val wrongNativeField = add("Creative", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class Creative { void f() { TagKey.create(Registries.CREATIVE_MODE_TAB, lookup()); } }
        """)
        val shadowed = add("Shadow", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class Shadow { void f(Other Registries) { TagKey.create(Registries.FLUID, lookup()); } }
        """)
        val mixed = add("Mixed", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class Mixed { void f() {
                TagKey.create(Registries.FLUID, lookup());
                nativeKey(Registries.ENTITY_TYPE);
            } }
        """)
        val all = listOf(foreign, wrongKeyContext, wrongNativeField, shadowed, mixed)
        val before = all.map { it.readText() }
        val result = Forge1192RegistryOwners.apply(project)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, all.map { it.readText() })
    }
}
