package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeStockJeiDrawableTest {
    @TempDir lateinit var root: Path
    private val category = """
        package example;
        import mezz.jei.api.recipe.category.IRecipeCategory;
        import mezz.jei.api.gui.drawable.IDrawable;
        import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
        import mezz.jei.api.recipe.IFocusGroup;
        import mezz.jei.api.helpers.IGuiHelper;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.network.chat.Component;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.minecraft.world.level.block.Blocks;
        import net.minecraft.world.level.block.Block;
        import net.minecraftforge.registries.RegistryObject;

        class Group implements IRecipeCategory<String> {
            private final IDrawable icon;
            public Group(IGuiHelper helper) {
                this.icon = helper.createDrawableIngredient(/* before */ new ItemStack(/* in */ Items.STONE));
            }
            @Override public ResourceLocation getUid() { return new ResourceLocation("map", "test"); }
            @Override public Class<String> getRecipeClass() { return String.class; }
            @Override public Component getTitle() { return null; }
            @Override public IDrawable getBackground() { return null; }
            @Override public IDrawable getIcon() { return icon; }
            public int getWidth() { return 18; }
            public int getHeight() { return 25; }
            @Override public void setRecipe(IRecipeLayoutBuilder b, String value, IFocusGroup f) {}
        }
        class Owners { static volatile RegistryObject<Block> source; }
    """.trimIndent().replace("\n","\r\n")
    private val plugin = """
        package example;
        import mezz.jei.api.IModPlugin;
        import mezz.jei.api.JeiPlugin;
        import mezz.jei.api.registration.IRecipeCategoryRegistration;
        import net.minecraft.resources.ResourceLocation;

        @JeiPlugin
        public class Viewer implements IModPlugin {
            @Override public ResourceLocation getPluginUid() { return new ResourceLocation("map","owner"); }
            @Override public void registerCategories(IRecipeCategoryRegistration reg) {
                reg.addRecipeCategories(new Group(reg.getJeiHelpers().getGuiHelper()));
            }
        }
    """.trimIndent()
    private fun rule(): ForgeNamedResourceContracts {
        fun role(name: String): String {
            val value = System.getProperty("modporter.test." + name + "Manifest")
            assumeTrue(value != null, "All three selected release manifests required")
            val path = Path.of(requireNotNull(value))
            val hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
            return HexFormat.of().formatHex(hash) + "\t" + path
        }
        val pair = role("namedJeiCategoryOld") + "\t" + role("namedJeiCategoryTarget")
        return ForgeNamedResourceContracts(pair, categories = true,
            original = role("originalNamedJei"), drawables = true)
    }
    private fun checkGraph(input: String, entry: String = plugin, expect: Boolean = false) {
        val path = Files.createDirectories(root.resolve("src/main/java/example"))
        val one = Files.writeString(path.resolve("Group.java"), input)
        val two = Files.writeString(path.resolve("Viewer.java"), entry)
        val lane = rule()
        val dry = lane.analyze(root)
        assertEquals(input, Files.readString(one))
        assertEquals(entry, Files.readString(two))
        val actual = lane.apply(root)
        assertEquals(dry.changes, actual.changes)
        if (!expect) {
            assertTrue(actual.acceptedMatches.isEmpty() && actual.changes.isEmpty(), actual.toString())
            assertEquals(1, actual.refusals.size)
            assertEquals(input, Files.readString(one))
            assertEquals(entry, Files.readString(two))
            return
        }
        assertTrue(actual.refusals.isEmpty() && actual.skipped.isEmpty(), actual.toString())
        assertEquals(1, actual.acceptedMatches.count { it == "forge-stock-jei-fresh-stack-drawable" })
        val output = Files.readString(one)
        assertTrue("final var modporter\$drawableStack = new ItemStack(/* in */" in output)
        assertTrue("/* before */ mezz.jei.api.constants.VanillaTypes.ITEM_STACK, modporter\$drawableStack" in output)
        assertEquals(2, output.split("new ItemStack(").size)
        assertFalse(output.replace("\r\n","").contains('\n'))
    }
    @Test fun directFreshItemGetsOneTypedSlot() = checkGraph(category, expect = true)
    @Test fun directBlockKeepsItsConstructor() = checkGraph(category.replace("Items.STONE", "Blocks.CLAY"), expect = true)
    @Test fun mutableHolderStillReadExactlyOnce() =
        checkGraph(category.replace("Items.STONE", "Owners.source.get()"), expect = true)
    @Test fun publishedConstructorIsNotClosed() = checkGraph(category.replace("class Group", "public final class Group"))
    @Test fun anIndependentParameterIsNotTheStockHelper() =
        checkGraph(category.replace("this.icon =", "helper = null; this.icon ="))
    @Test fun preservedHelperCastsAreNotAuthority() =
        checkGraph(category.replace("helper.createDrawableIngredient", "((IGuiHelper)helper).createDrawableIngredient"))
    @Test fun heldStackCouldHaveAnotherTypeOrRuntimeOwner() =
        checkGraph(category.replace("new ItemStack(/* in */ Items.STONE)", "ItemStack.EMPTY"))
    @Test fun aDifferentConstructorOverloadStaysUnchanged() =
        checkGraph(category.replace("Items.STONE", "Items.STONE, 3"))
    @Test fun pluginAnnotationCannotBeInvented() = checkGraph(category, plugin.replace("@JeiPlugin",""))
    @Test fun directExternalCreationBlocksBothFiles() =
        checkGraph(category + "\r\nclass Other { Object value = new Group(null); }")
    @Test fun additionalReceiverPublicationIsNotTheSameContract() =
        checkGraph(category, plugin.replace("reg.getJeiHelpers().getGuiHelper()", "null"))
    @Test fun anotherCallToTheRegistrationIsNotThePublisher() =
        checkGraph(category, plugin + "\nclass Other { void run(Viewer v) { v.registerCategories(null); } }")
    @Test fun anIndirectIconGetterIsUnproven() =
        checkGraph(category.replace("return icon;", "return java.util.Objects.requireNonNull(icon);"))
}
