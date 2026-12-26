package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacyDynamicItemAttributes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyDynamicItemAttributesTest {
    @TempDir lateinit var temp: Path

    @Test fun `marks Item subclass overriding getDefaultAttributeModifiers and is idempotent`() {
        val project = temp.resolve("mod-a").createDirectories()
        val swordFile = project.resolve("src/main/java/example/ExampleSword.java")
        swordFile.parent.createDirectories()
        swordFile.writeText(
            """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.SwordItem;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class ExampleSword extends SwordItem {
                @Override
                public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
                    return super.getDefaultAttributeModifiers(stack);
                }
            }
            """.trimIndent()
        )
        val unrelatedFile = project.resolve("src/main/java/example/Other.java")
        unrelatedFile.writeText(
            """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class Other {
                public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
                    return null;
                }
            }
            """.trimIndent()
        )

        val first = LegacyDynamicItemAttributes.migrate(project, "example", { "com.modporter.generated.example.compat" }, dryRun = false)
        assertTrue(first.gates.isEmpty(), first.gates.toString())
        assertEquals(2, first.changes.size)
        val updatedSword = swordFile.readText()
        assertContains(updatedSword, "implements com.modporter.generated.example.compat.LegacyDynamicItemAttributes.Provider")
        assertFalse(unrelatedFile.readText().contains("LegacyDynamicItemAttributes"))
        val helperText = project.resolve("src/main/java/com/modporter/generated/example/compat/LegacyDynamicItemAttributes.java").readText()
        assertContains(helperText, "ItemAttributeModifierEvent")
        assertContains(helperText, "event.replaceModifier(")

        // Second run must be a no-op.
        val second = LegacyDynamicItemAttributes.migrate(project, "example", { "com.modporter.generated.example.compat" }, dryRun = false)
        assertTrue(second.changes.isEmpty(), "Expected idempotent no-op on second run")
    }
}
