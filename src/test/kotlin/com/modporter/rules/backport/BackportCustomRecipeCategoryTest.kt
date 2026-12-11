package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportCustomRecipeCategoryTest {
    @TempDir lateinit var root: Path

    private fun source() = """
        package sample;
        import net.minecraft.world.item.crafting.CustomRecipe;
        import net.minecraft.world.item.crafting.CraftingBookCategory;
        import net.minecraft.resources.Identifier;
        abstract class Sample extends CustomRecipe {
            private final CraftingBookCategory remembered;
            Sample(CraftingBookCategory actual) { super(); this.remembered = actual; }
            @Override public CraftingBookCategory category() { return this.remembered; }
            Identifier identity;
        }
    """.trimIndent()

    @Test fun nativeCategoryAndIdentifierAreOneExactSourceProjection() {
        val input = source().replace("\n", "\r\n")
        val file = root.resolve("src/main/java/sample/Sample.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, input)
        val plan = BackportIdentifierPass().analyze(root)
        assertTrue(plan.errors.isEmpty(), plan.errors.toString())
        assertEquals(input.replace("super();", "super(actual);").replace("Identifier", "ResourceLocation"),
            plan.changes.single().after)
        assertEquals(input, Files.readString(file))
    }

    @Test fun unprovedNativeCategoryAndWrongOwnerCannotTriggerTheEdit() {
        val file = root.resolve("src/main/java/sample/Sample.java")
        Files.createDirectories(file.parent)
        val uncertain = source().replace("this.remembered = actual;", "this.remembered = customize(actual);")
        Files.writeString(file, uncertain)
        val refused = BackportIdentifierPass().apply(root)
        assertTrue(refused.errors.any { "flow is not the exact supplied parameter" in it }, refused.errors.toString())
        assertEquals(uncertain, Files.readString(file))
        val unrelated = source().replace("net.minecraft.world.item.crafting.CustomRecipe", "other.CustomRecipe")
        Files.writeString(file, unrelated)
        val other = BackportIdentifierPass().analyze(root)
        assertTrue(other.errors.isEmpty(), other.errors.toString())
        assertEquals(unrelated.replace("Identifier", "ResourceLocation"), other.changes.single().after)
        assertEquals(unrelated, Files.readString(file))
    }
}
