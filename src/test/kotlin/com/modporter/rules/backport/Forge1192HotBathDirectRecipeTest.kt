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

class Forge1192HotBathDirectRecipeTest {
    @TempDir lateinit var project: Path

    @Test fun unrelatedDirectCraftingRecipeIsNotGuessedFromWildcardImports() {
        val file = project.resolve("src/main/java/example/CustomFluidCraftingRecipe.java")
        val source = """
            package example;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.item.crafting.*;
            class CustomFluidCraftingRecipe implements CraftingRecipe {
                public CraftingBookCategory category() { return CraftingBookCategory.MISC; }
            }
        """.trimIndent()
        file.parent.createDirectories()
        file.writeText(source)
        val result = Forge1192CustomRecipes.apply(project)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(source, file.readText())
    }

    @Test fun exactHotBathPathWithChangedBodyRefusesAnySilentConversion() {
        val file = project.resolve("src/main/java/com/crabmod/hotbath/custom_fluid/CustomFluidCraftingRecipe.java")
        val source = "package com.crabmod.hotbath.custom_fluid; class CustomFluidCraftingRecipe {}"
        file.parent.createDirectories()
        file.writeText(source)
        val dry = Forge1192CustomRecipes.analyze(project)
        assertTrue(dry.changes.isEmpty() && dry.errors.size == 1, dry.toString())
        assertContains(dry.errors.single(), "HotBath direct crafting recipe")
        assertEquals(dry, Forge1192CustomRecipes.apply(project))
        assertEquals(source, file.readText())
    }
}
