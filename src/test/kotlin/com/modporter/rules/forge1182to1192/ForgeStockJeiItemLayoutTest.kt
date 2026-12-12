package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeStockJeiItemLayoutTest {
    @TempDir lateinit var root: Path
    private val category = """
        package example;
        import mezz.jei.api.recipe.category.IRecipeCategory;
        import mezz.jei.api.gui.drawable.IDrawable;
        import mezz.jei.api.gui.IRecipeLayout;
        import mezz.jei.api.gui.ingredient.IGuiItemStackGroup;
        import mezz.jei.api.ingredients.IIngredients;
        import mezz.jei.api.constants.VanillaTypes;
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
            public int getWidth() { return 80; }
            public int getHeight() { return 60; }
            @Override public void setIngredients(String recipe, IIngredients rows) {
                java.util.List<ItemStack> in = java.util.List.of(
                    new ItemStack(Items.APPLE), new ItemStack(Items.IRON_INGOT), new ItemStack(Items.STICK));
                net.minecraft.nbt.ListTag lore = new net.minecraft.nbt.ListTag();
                lore.add(net.minecraft.nbt.StringTag.valueOf(recipe));
                in.get(0).getOrCreateTagElement("display").put("Lore", lore);
                java.util.List<ItemStack> out = java.util.List.of(
                    new ItemStack(Items.COW_SPAWN_EGG), new ItemStack(Items.PIG_SPAWN_EGG), new ItemStack(Items.OAK_PLANKS));
                rows.setInputs(VanillaTypes.ITEM, in);
                rows.setOutputs(VanillaTypes.ITEM, out);
            }
            @Override public void setRecipe(IRecipeLayout page, String data, IIngredients rows) {
                IGuiItemStackGroup cells = page.getItemStacks();
                // Preserve display order and slot IDs.
                cells.init(4, true, 9, 27);
                cells.init(5, true, 29, 27);
                cells.init(6, true, 49, 27);
                cells.set(rows);
                cells.init(7, false, 9, 3);
                cells.set(7, new ItemStack(Items.OAK_PLANKS));
            }
        }
        class Keys {
            static { Timeline.record(2); }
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
        import mezz.jei.api.registration.IRecipeRegistration;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.minecraft.world.level.block.Blocks;

        class Timeline {
            static int value;
            static void record(int next) { value = 10 * value + next; }
        }
        class Catalog {
            private static final java.util.List<String> values = new java.util.ArrayList<>();
            static { Timeline.record(1); }
            public static java.util.List<String> current() { return values; }
            public static void add(String x) { values.add(x); }
            public static void remove(String x) { values.remove(x); }
            public static void clear() { values.clear(); }
        }

        @JeiPlugin
        public class Viewer implements IModPlugin {
            @Override public ResourceLocation getPluginUid() { return new ResourceLocation("viewer","id"); }
            @Override public void registerCategories(IRecipeCategoryRegistration r) {
                r.addRecipeCategories(new Group(r.getJeiHelpers().getGuiHelper()));
            }
            @Override public void registerRecipes(IRecipeRegistration recipes) {
                recipes.addRecipes(Catalog.current(), Keys.CODE);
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
    private val id = "forge-stock-jei-legacy-item-layout"
    private val firstSlot = "cells.init(4, true, 9, 27);"
    private val lastSlot = "cells.init(7, false, 9, 3);"
    private val firstIn = "rows.setInputs(VanillaTypes.ITEM, in);"

    @Test fun noImplicitProfile() {
        assertFalse(id in ForgeNamedResourceContracts("unused", liveLists = true).registeredRuleIds)
        assertTrue(id in ForgeNamedResourceContracts("unused", itemLayout = "bad").registeredRuleIds)
        val path = Files.createDirectories(root.resolve("src/main/java")).resolve("Plain.java")
        Files.writeString(path, "class Plain {}")
        val rejection = ForgeNamedResourceContracts("unused", itemLayout = "bad").apply(root)
        assertEquals(1, rejection.refusals.size)
        assertEquals("class Plain {}", Files.readString(path))
    }

    private fun verify(source: String = category, entry: String = plugin, ok: Boolean = false,
                       corrupt: Boolean = false, live: Boolean = true) {
        val dir = Files.createDirectories(root.resolve("src/main/java/example"))
        val first = Files.writeString(dir.resolve("Group.java"), source)
        val second = Files.writeString(dir.resolve("Viewer.java"), entry)
        val cp = role("namedJeiCategoryOld") + "\t" + role("namedJeiCategoryTarget")
        var runtime = role("legacyJeiItemRuntime")
        if (corrupt) runtime = "0".repeat(64) + runtime.substring(64)
        val pass = ForgeNamedResourceContracts(cp, categories = true, original = role("originalNamedJei"),
            drawables = true, catalysts = true, liveLists = live, itemLayout = runtime)
        val plan = pass.analyze(root)
        assertEquals(source, Files.readString(first))
        assertEquals(entry, Files.readString(second))
        val result = pass.apply(root)
        assertEquals(plan.changes, result.changes)
        if (!ok) {
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty(), result.toString())
            assertEquals(1, result.refusals.size, result.toString())
            assertEquals(source, Files.readString(first))
            assertEquals(entry, Files.readString(second))
            return
        }
        assertTrue(result.refusals.isEmpty() && result.skipped.isEmpty(), result.toString())
        assertEquals(10, result.acceptedMatches.count { it == id })
        val c = Files.readString(first)
        val p = Files.readString(second)
        assertTrue("new Group(r.getJeiHelpers())" in p && ".getGuiHelper()" !in p)
        assertTrue("this.modporter\$jeiCollect(data, rows);" in c)
        assertTrue("IIngredients" !in c && "IGuiItemStackGroup" !in c)
        assertTrue("IRecipeLayoutBuilder" in c && "LegacyItemLayout.Rows()" in c)
        assertTrue("rows.setInputs(" in c && "rows.setOutputs(" in c)
        assertTrue("cells.publishIfIndexing(rows)" in c && "cells.set(rows)" in c)
        assertTrue(c.indexOf("cells.publishIfIndexing") > c.indexOf("cells.init("))
        assertTrue(c.indexOf("cells.publishIfIndexing") < c.indexOf("cells.set("))
        assertTrue("/* icon */" in c && "// Preserve display order" in c)
        assertTrue("new ItemStack(Items.OAK_PLANKS)" in c)
        assertFalse(c.replace("\r\n", "").contains('\n'))
        assertTrue("/* uid */" in p)
    }

    private val loop by lazy {
        category.replace(category.substringAfter("// Preserve display order and slot IDs.\r\n").substringBefore("\r\n    }"), """
                cells.init(0, true, 9, 27);
                int count = rows.getInputs(VanillaTypes.ITEM).size();
                int j;
                final double pitch = 20.0;
                for (j = 0; j < count - 1; ++j) {
                    double x = pitch * (j + 1);
                    cells.init(j + 1, true, 9 + (int)x, 27);
                }
                cells.set(rows);
                cells.init(++j, false, 9, 3);
                cells.set(j, new ItemStack(Items.OAK_PLANKS));
        """.trimIndent().replace("\n", "\r\n        ").let { "        " + it })
    }

    @Test fun fixedSeries() = verify(ok = true)
    @Test fun nullableRowsKeepBothListsAndDisplayOrder() = verify(
        category.replace("java.util.List.of(", "java.util.Arrays.asList(")
            .replace("new ItemStack(Items.IRON_INGOT)", "(ItemStack)null")
            .replace("new ItemStack(Items.PIG_SPAWN_EGG)", "(ItemStack)null"),
        ok = true)
    @Test fun aContiguousRangeMayStartAfterTheFirstInput() =
        verify(category.replace(firstSlot, ""), ok = true)
    @Test fun invalidDigest() = verify(corrupt = true)
    @Test fun noLiveOwner() = verify(live = false)
    @Test fun groupEscape() = verify(category.replace(firstSlot, "Object leak=cells; " + firstSlot))
    @Test fun ingredientEscape() = verify(category.replace(firstIn, "Object leak=rows; " + firstIn))
    @Test fun layoutEscape() = verify(category.replace(firstSlot, "Object leak=page; " + firstSlot))
    @Test fun duplicateSlot() = verify(category.replace("cells.init(6,", "cells.init(5,"))
    @Test fun outputWouldOverwriteInput() = verify(category.replace("cells.set(7,", "cells.set(4,"))
    @Test fun deferredOutputInitializedTooEarly() = verify(category.replace(lastSlot, "")
        .replace("cells.set(rows);", lastSlot + " cells.set(rows);"))
    @Test fun displayEffectWouldLeakIntoIndex() =
        verify(category.replace(firstSlot, firstSlot.replace("9,", "Integer.parseInt(\"9\"),")))

    @Test fun repeatedPublication() = verify(category.replace(firstIn, firstIn + firstIn))
    @Test fun reassignedGroup() = verify(category.replace(firstSlot, "cells=page.getItemStacks(); " + firstSlot))
    @Test fun partialDisplay() = verify(category.replace("cells.set(rows);", "if (data != null) cells.set(rows);"))
    @Test fun listOverload() = verify(category.replace(
        "cells.set(7, new ItemStack(Items.OAK_PLANKS));",
        "cells.set(7, java.util.List.of(new ItemStack(Items.OAK_PLANKS)));"))
    @Test fun customIngredientCaller() = verify(category +
        "\r\nclass Extra { void call(Group v,IIngredients rows){v.setIngredients(\"\", rows);} }")
    @Test fun constructorTiming() = verify(category.replace(
        "private final IDrawable icon;", "private final IDrawable icon; Object eager=new Object();"))
    @Test fun preserveParameterComments() = verify(category.replace("IGuiHelper helper", "IGuiHelper /* comment */ helper"))
    @Test fun callerViaInterface() = verify(category +
        "\r\nclass Extra { void call(IRecipeCategory<String> v,IRecipeLayout p,IIngredients i){v.setRecipe(p,\"\",i);} }")
    @Test fun callbackReference() = verify(category +
        "\r\nclass Extra { java.util.function.BiConsumer<String,IIngredients> call(Group v){return v::setIngredients;} }")
    @Test fun helperCollision() = verify(category.replace("private final IDrawable icon;",
        "private final IDrawable icon; Object modporter\$jeiLayout;"))
    @Test fun observedDrawList() = verify(category.replace("private final IDrawable icon;",
        "private final IDrawable icon; public void draw(String data, mezz.jei.api.gui.ingredient.IRecipeSlotsView v," +
        "com.mojang.blaze3d.vertex.PoseStack p,double x,double y){v.getSlotViews();}"))
    @Test fun unprovedComputedLoop() = verify(loop.replace("j + 1, true", "j + 2, true"))
    @Test fun outputMisnumbered() = verify(loop.replace("++j, false", "j++, false"))
    @Test fun escapedLoopCounter() = verify(loop.replace("pitch * (j + 1)", "pitch * (++j + 1)"))
    @Test fun orderedCountedLayout() = verify(loop, ok = true)
}
