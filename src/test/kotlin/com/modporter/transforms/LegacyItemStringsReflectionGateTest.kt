// SPDX-License-Identifier: Apache-2.0
package com.modporter.transforms

import com.modporter.core.transforms.build.BuildSystemPass
import com.modporter.core.transforms.structural.LegacyItemStrings
import com.modporter.core.transforms.structural.StructuralRefactorPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class LegacyItemStringsReflectionGateTest {
    @TempDir lateinit var temp: Path
    private val pkg = "com.modporter.generated.example.compat"
    private fun put(root: Path, path: String, text: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }
    private fun project(name: String): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "build.gradle", "plugins {\n    id 'net.minecraftforge.gradle' version '[6.0,6.2)'\n}\n")
        put(root, "gradle.properties", "mod_id=example\nminecraft_version=1.20.1\nforge_version=47.2.20\nmod_version=1.0\n")
        put(root, "src/main/java/example/Use.java", """
            package example;
            import net.minecraft.world.item.Item;
            class Use { String name(Item item) { return item.toString(); } }
        """)
    }
    private fun generate(root: Path): Path {
        LegacyItemStrings.migrate(StructuralRefactorPass(), root, { pkg }, false)
        return root.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemStrings.java")
    }
    private fun forbidden(root: Path) = BuildSystemPass().analyze(root).errors.filter { it.startsWith("Forbidden reflection") }

    @Test fun `the exact generated owner inspection passes the build guard without changing source`() {
        val root = project("reviewed"); val helper = generate(root); val before = helper.readText()
        assertTrue(LegacyItemStrings.reviewedOwnerInspectionOffset(root, helper, before) != null)
        val result = BuildSystemPass().analyze(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(before, helper.readText())
    }

    @Test fun `edited helper member extra lookup and changed owner binding retain forbidden reflection`() {
        val mutations: List<(String) -> String> = listOf(
            { it.replace("getMethod(\"toString\")", "getMethod(\"hashCode\")") },
            { it.replace("return type.getMethod(\"toString\")", "type.getMethod(\"hashCode\"); return type.getMethod(\"toString\")") },
            { it.replace("OWNER.get(item.getClass()) != Item.class", "OWNER.get(item.getClass()) == Item.class") }
        )
        mutations.forEachIndexed { index, mutation ->
            val root = project("edited-$index"); val helper = generate(root); val original = helper.readText(); val changed = mutation(original)
            assertNotEquals(original, changed)
            helper.writeText(changed)
            assertNull(LegacyItemStrings.reviewedOwnerInspectionOffset(root, helper, changed))
            assertTrue(forbidden(root).any { it.contains("getMethod") })
            assertEquals(changed, helper.readText())
        }
    }

    @Test fun `the same safe code at another package or mod owner is not a reflection exemption`() {
        val root = project("wrong-mod"); val helper = generate(root); val original = helper.readText()
        root.resolve("gradle.properties").writeText("mod_id=other\nminecraft_version=1.20.1\n")
        assertNull(LegacyItemStrings.reviewedOwnerInspectionOffset(root, helper, original))
        assertTrue(forbidden(root).any { it.contains("getMethod") })

        val copied = project("copied")
        val foreign = put(copied, "src/main/java/example/LegacyItemStrings.java", original.replace("package $pkg;", "package example;"))
        assertNull(LegacyItemStrings.reviewedOwnerInspectionOffset(copied, foreign, foreign.readText()))
        assertTrue(forbidden(copied).any { it.contains("getMethod") })
    }

    @Test fun `an arbitrary public toString owner query still fails the general guard`() {
        val root = project("arbitrary")
        put(root, "src/main/java/example/Foreign.java", """
            package example;
            class Foreign {
                Class<?> owner(Class<?> type) throws Exception { return type.getMethod("toString").getDeclaringClass(); }
            }
        """)
        assertTrue(forbidden(root).any { it.contains("Foreign.java") && it.contains("getMethod") })
    }
}
