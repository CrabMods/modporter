package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeStockJeiCatalystTest {
    @TempDir lateinit var root: Path
    private val key = "Keys.CODE"
    private val ingredient = "new ItemStack(Items.STONE)"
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
                this.icon = helper.createDrawableIngredient(/* icon */ new ItemStack(Items.STONE));
            }
            @Override public ResourceLocation getUid() { return Keys.CODE; }
            @Override public Class<String> getRecipeClass() { return String.class; }
            @Override public Component getTitle() { return null; }
            @Override public IDrawable getBackground() { return null; }
            @Override public IDrawable getIcon() { return icon; }
            public int getWidth() { return 18; }
            public int getHeight() { return 25; }
            @Override public void setRecipe(IRecipeLayoutBuilder b, String value, IFocusGroup f) {}
        }
        class Keys {
            static final ResourceLocation CODE = new ResourceLocation("viewer","one");
            static final ResourceLocation COPY = new ResourceLocation("viewer","one");
            static RegistryObject<Block> holder;
        }
    """.trimIndent().replace("\n", "\r\n")
    private val plugin = """
        package example;
        import mezz.jei.api.IModPlugin;
        import mezz.jei.api.JeiPlugin;
        import mezz.jei.api.registration.IRecipeCategoryRegistration;
        import mezz.jei.api.registration.IRecipeCatalystRegistration;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.minecraft.world.level.block.Blocks;

        @JeiPlugin
        public class Viewer implements IModPlugin {
            @Override public ResourceLocation getPluginUid() { return new ResourceLocation("viewer","id"); }
            @Override public void registerCategories(IRecipeCategoryRegistration r) {
                r.addRecipeCategories(new Group(r.getJeiHelpers().getGuiHelper()));
            }
            @Override public void registerRecipeCatalysts(IRecipeCatalystRegistration sink) {
                sink.addRecipeCatalyst(new ItemStack(Items.STONE), /* uid */ Keys.CODE);
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private fun role(label: String): String {
        val input = System.getProperty("modporter.test." + label + "Manifest")
        assumeTrue(input != null, "The original, intermediate and target named JEI classpaths are required")
        val bytes = Files.readAllBytes(Path.of(requireNotNull(input)))
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "\t" + input
    }
    private fun verify(source: String = category, entry: String = plugin, ok: Boolean = false,
                       icons: Boolean = true, enabled: Boolean = true) {
        val dir = Files.createDirectories(root.resolve("src/main/java/example"))
        val first = Files.writeString(dir.resolve("Group.java"), source)
        val second = Files.writeString(dir.resolve("Viewer.java"), entry)
        val cp = role("namedJeiCategoryOld") + "\t" + role("namedJeiCategoryTarget")
        val pass = ForgeNamedResourceContracts(cp, categories = true, original = role("originalNamedJei"),
            drawables = icons, catalysts = enabled)
        val plan = pass.analyze(root)
        assertEquals(source, Files.readString(first))
        assertEquals(entry, Files.readString(second))
        val result = pass.apply(root)
        assertEquals(plan.changes, result.changes)
        val id = "forge-stock-jei-category-catalyst"
        if (!ok) {
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty(), result.toString())
            assertEquals(1, result.refusals.size, result.toString())
            assertEquals(source, Files.readString(first))
            assertEquals(entry, Files.readString(second))
            return
        }
        assertTrue(result.refusals.isEmpty() && result.skipped.isEmpty(), result.toString())
        assertEquals(1, result.acceptedMatches.count { it == id })
        val text = Files.readString(second)
        val token = "new mezz.jei.api.recipe.RecipeType<java.lang.String>(Keys.CODE, java.lang.String.class)"
        val input = entry.substringAfter("sink.addRecipeCatalyst(").substringBefore(");")
        assertEquals(input.replace(key, token), text.substringAfter("sink.addRecipeCatalyst(").substringBefore(");"))
        assertEquals(2, text.split("new ItemStack(").size)
        assertFalse(text.replace("\r\n","").contains('\n'))
        assertTrue("this.getUid(), this.getRecipeClass()" in Files.readString(first))
    }
    @Test fun stackAndCommentSurvive() = verify(ok = true)
    @Test fun independentBlock() = verify(category.replace("Items.STONE","Blocks.CLAY"),
        plugin.replace("Items.STONE","Blocks.CLAY"), true)
    @Test fun mutableHolderIsReadOnlyOnce() = verify(category.replace("Items.STONE","Keys.holder.get()"),
        plugin.replace("Items.STONE","Keys.holder.get()"), true)
    @Test fun inactiveParent() = verify(icons = false)
    @Test fun noImplicitRewrite() = verify(enabled = false)
    @Test fun anotherKeyWithSameContentsIsNotAuthority() = verify(entry = plugin.replace(key,"Keys.COPY"))
    @Test fun notAStaticFinalKey() = verify(category.replace("final ResourceLocation CODE","ResourceLocation CODE"))
    @Test fun dynamicUidGetter() = verify(category.replace("return Keys.CODE;", "return true ? Keys.CODE : Keys.COPY;"))
    @Test fun indirectClassLiteral() = verify(category.replace("return String.class;", "return true ? String.class : null;"))
    @Test fun differentStack() = verify(entry = plugin.replace("Items.STONE","Items.DIRT"))
    @Test fun airIsNotAValidCatalyst() = verify(category.replace("Items.STONE","Items.AIR"),
        plugin.replace("Items.STONE","Items.AIR"))
    @Test fun callbackCaller() = verify(entry = plugin + "\r\nclass More { void f(Viewer x) { x.registerRecipeCatalysts(null); } }")
    @Test fun subclass() = verify(entry = plugin + "\r\nclass Child extends Viewer {}")
    @Test fun extraKey() = verify(entry = plugin.replace(key,"Keys.CODE, Keys.COPY"))
    @Test fun holderMayEscape() = verify(entry = plugin.replace(ingredient, "ItemStack.EMPTY"))
    @Test fun setUpBeforeCall() = verify(entry = plugin.replace("sink.addRecipeCatalyst", "sink = null; sink.addRecipeCatalyst"))
    @Test fun evaluatedQualifier() = verify(entry = plugin.replace(key, "new Keys().CODE"))
    @Test fun authoredArray() = verify(entry = plugin.replace(key, "new ResourceLocation[]{Keys.CODE}"))
}
