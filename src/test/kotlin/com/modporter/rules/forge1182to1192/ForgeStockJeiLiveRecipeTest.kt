package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeStockJeiLiveRecipeTest {
    @TempDir lateinit var root: Path
    private val read = "Catalog.current()"
    private val sink = "recipes.addRecipes(Catalog.current(), Keys.CODE);"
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
    private fun verify(source: String = category, entry: String = plugin, ok: Boolean = false,
                       catalyst: Boolean = true, enabled: Boolean = true) {
        val dir = Files.createDirectories(root.resolve("src/main/java/example"))
        val first = Files.writeString(dir.resolve("Group.java"), source)
        val second = Files.writeString(dir.resolve("Viewer.java"), entry)
        val cp = role("namedJeiCategoryOld") + "\t" + role("namedJeiCategoryTarget")
        val pass = ForgeNamedResourceContracts(cp, categories = true, original = role("originalNamedJei"),
            drawables = true, catalysts = catalyst, liveLists = enabled)
        val plan = pass.analyze(root)
        assertEquals(source, Files.readString(first))
        assertEquals(entry, Files.readString(second))
        val result = pass.apply(root)
        assertEquals(plan.changes, result.changes)
        val id = "forge-stock-jei-live-recipe-list"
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
        val token = if ("class Ticket" in source) "example.Ticket" else "java.lang.String"
        val capture = "final var modporter\$recipes = Catalog.current();"
        val staged = "recipes.addRecipes(new mezz.jei.api.recipe.RecipeType<>(Keys.CODE, " + token +
            ".class), modporter\$recipes);"
        assertTrue(capture in text && staged in text && text.indexOf(capture) < text.indexOf(staged))
        val callbackBody = text.substringAfter("void registerRecipes(").substringBefore("void registerRecipeCatalysts(")
        assertEquals(2, callbackBody.split(read).size)
        assertEquals(entry.split(read).size, text.split(read).size)
        assertEquals(entry.substringAfterLast("class Reader {", ""), text.substringAfterLast("class Reader {", ""))
        assertFalse("copyOf" in text || text.replace("\r\n", "").contains('\n'))
        assertTrue("/* uid */ new mezz.jei.api.recipe.RecipeType<" in text)
        assertTrue("this.getUid(), this.getRecipeClass()" in Files.readString(first))
    }
    private val custom = category.replace("String", "Ticket") + "\r\nclass Ticket {}"
    private val supplied = plugin.replace("String", "Ticket")
    @Test fun captureBeforeKey() = verify(ok = true)
    @Test fun concreteIdentityPayload() = verify(custom, supplied, true)
    @Test fun anotherReader() = verify(entry = plugin +
        "\r\nclass Reader { int count(){ return (int) Catalog.current().stream().count(); } }", ok = true)
    @Test fun nestedWriter() = verify(custom, supplied.replace("values.add(x);", "").replace(
        "public static void clear()", "static class Job { final Ticket t; Job(Ticket x){t=x;} void run(){values.add(t);} } public static void clear()"), true)
    @Test fun noCatalystAuthority() = verify(catalyst = false)
    @Test fun noImplicitRewrite() = verify(enabled = false)
    @Test fun sameIdDifferentField() = verify(entry = plugin.replace(sink, sink.replace("CODE", "COPY")))
    @Test fun receiverAlias() = verify(entry = plugin.replace(sink, "var x=recipes; " + sink.replace("recipes.", "x.")))
    @Test fun evaluatedGetter() = verify(entry = plugin.replace(read, "new Catalog().current()"))
    @Test fun computedList() = verify(entry = plugin.replace(read, "java.util.List.copyOf(" + read + ")"))
    @Test fun getterCopy() = verify(entry = plugin.replace("return values;", "return java.util.List.copyOf(values);"))
    @Test fun covariantList() = verify(entry = plugin.replace("List<String> current", "List<? extends String> current"))
    @Test fun newListSubclass() = verify(entry = plugin.replace("ArrayList<>()", "ArrayList<String>() {}"))
    @Test fun unorderedOrUnstable() = verify(entry = plugin.replace("ArrayList<>()", "LinkedList<>()"))
    @Test fun mutableFieldIdentity() = verify(entry = plugin.replace("private static final", "private static"))
    @Test fun rawGetter() = verify(entry = plugin.replace("List<String> current", "List current"))
    @Test fun rawEscape() = verify(entry = plugin.replace("values.add(x);", "java.util.List raw=values; raw.add(7);"))
    @Test fun invalidRecipe() = verify(entry = plugin.replace("values.add(x);", "values.add(null);"))
    @Test fun getterEscape() = verify(entry = plugin + "\r\nclass R { Object v=Catalog.current(); }")
    @Test fun getterReference() = verify(entry = plugin +
        "\r\nclass R { java.util.function.Supplier<Object> v=Catalog::current; }")
    @Test fun callbackReference() = verify(entry = plugin +
        "\r\nclass R { java.util.function.Consumer<IRecipeRegistration> f=new Viewer()::registerRecipes; }")
    @Test fun annotatedSeparator() = verify(entry = plugin.replace(sink, sink.replace(", ", ", /* keep */ ")))
    @Test fun localCollision() = verify(entry = plugin.replace("class Viewer implements IModPlugin {",
        "class Viewer implements IModPlugin { Object modporter\$recipes;"))
    @Test fun handlerDiverges() = verify(category.replace("private final IDrawable icon;",
        "private final IDrawable icon; public boolean isHandled(String x){return true;}"))
    @Test fun derivedPayload() = verify(custom + "\r\nclass Extra extends Ticket {}", supplied)
    @Test fun overridingPayload() = verify(custom.replace("class Ticket {}", "class Ticket { public int hashCode(){return 3;} }"), supplied)
    @Test fun nonMatchingPayload() = verify(custom, plugin)
    @Test fun externalWriter() = verify(entry = plugin + "\r\nclass R { void run(){Catalog.current().add(null);} }")
}
