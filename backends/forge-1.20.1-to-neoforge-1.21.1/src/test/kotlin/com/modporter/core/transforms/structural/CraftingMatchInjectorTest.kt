package com.modporter.core.transforms.structural

import com.modporter.core.transforms.build.BuildSystemPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CraftingMatchInjectorTest {
    private val pass = StructuralRefactorPass()
    private val selector = "matches(Lnet/minecraft/world/inventory/CraftingContainer;Lnet/minecraft/world/level/Level;)Z"
    private val source = """
        package example;
        import net.minecraft.world.inventory.CraftingContainer;
        import net.minecraft.world.item.crafting.RepairItemRecipe;
        import net.minecraft.world.level.Level;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
        @Mixin(RepairItemRecipe.class)
        public class RecipeHook {
            @Inject(method = "$selector", at = @At("HEAD"), cancellable = true)
            public void check(CraftingContainer grid, Level world, CallbackInfoReturnable<Boolean> result) {
                result.setReturnValue(false);
                result.cancel();
            }
        }
    """.trimIndent()

    @Test
    fun movesTheExactSelectorAndItsUnusedArgumentTogether() {
        for (owner in listOf("RepairItemRecipe", "ShapedRecipe")) {
            val input = source.replace("RepairItemRecipe", owner)
            val expected = input.replace("inventory/CraftingContainer;", "item/crafting/CraftingInput;")
                .replace("CraftingContainer grid", "net.minecraft.world.item.crafting.CraftingInput grid")
            assertEquals(expected, pass.migrateMixinInjectorSignatures(input))
            assertEquals(expected, pass.migrateMixinInjectorSignatures(expected))
        }
    }

    @Test
    fun leavesUnrelatedOwnersOverloadsAndAnnotationsAlone() {
        for (input in listOf(
            source.replace("net.minecraft.world.item.crafting", "example.api"),
            source.replace("org.spongepowered.asm.mixin.injection.Inject", "example.api.Inject"),
            source.replace(selector, selector.replace(";)Z", ";I)Z")),
            source.replace("RepairItemRecipe.class", "{RepairItemRecipe.class, Other.class}")
        )) assertEquals(input, pass.migrateMixinInjectorSignatures(input))
    }

    @Test
    fun refusesUnsafeCapturesBeforeEditingTheProject(@TempDir root: Path) {
        val file = root.resolve("src/main/java/example").createDirectories().resolve("RecipeHook.java")
        val prepass = LegacyMigrationInventoryPrepass(BuildSystemPass())
        file.writeText(source)
        assertTrue(prepass.apply(root).errors.isEmpty())
        for (input in listOf(
            source.replace("result.cancel();", "log(grid.getItem(0));"),
            source.replace("HEAD", "RETURN"),
            source.replace("cancellable = true", "cancellable = false"),
            source.replace("Boolean>", "Integer>"),
            source.replace("public void", "public static void"),
            source.replace("net.minecraft.world.inventory", "example.api"),
            source.replace("result.cancel();", "check(null, world, result);")
        )) {
            file.writeText(input)
            assertEquals(input, pass.migrateMixinInjectorSignatures(input))
            for (run in listOf(prepass::analyze, prepass::apply)) {
                val result = run(root)
                assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
                assertContains(result.errors.single(), "CraftingContainer matches injector")
                assertEquals(input, file.readText())
            }
        }
    }
}
