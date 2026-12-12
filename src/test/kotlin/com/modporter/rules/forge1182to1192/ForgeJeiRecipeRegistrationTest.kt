package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeJeiRecipeRegistrationTest {
    @TempDir lateinit var project: Path
    private val folder get() = project.resolve("src/main/java/example")
    private val identity = "forge-typed-jei-closed-recipe-identity"
    private val alias = "forge-typed-jei-ingredient-base-token"
    private val recipe = "forge-typed-jei-closed-recipe-registration"
    private val factory = "forge-typed-static-resource-key-factory"

    private val display = """
        package example;
        import mezz.jei.api.recipe.category.IRecipeCategory;
        import mezz.jei.api.recipe.IFocusGroup;
        import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
        import mezz.jei.api.gui.drawable.IDrawable;
        import net.minecraft.network.chat.Component;
        import net.minecraft.resources.ResourceLocation;
        @SuppressWarnings({"deprecation","removal"})
        final class Display implements IRecipeCategory<String> {
            static final ResourceLocation ID = new ResourceLocation("unit", /* retain */ "names");
            @Override public ResourceLocation getUid() { return ID; }
            @Override public Class<String> getRecipeClass() { return String.class; }
            public int getWidth() { return 64; }
            public int getHeight() { return 32; }
            @Override public IDrawable getIcon() { return null; }
            @Override public IDrawable getBackground() { return null; }
            @Override public Component getTitle() { return null; }
            @Override public void setRecipe(IRecipeLayoutBuilder builder, String recipe, IFocusGroup focus) {
                builder.addInvisibleIngredients(mezz.jei.api.recipe.RecipeIngredientRole.INPUT);
                var original = mezz.jei.api.constants.VanillaTypes.ITEM;
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val producer = """
        package example;
        import java.util.List;
        final class Data {
            static int count;
            static String next() { return "N" + ++count; }
            static List<String> values() { return List.of(next(),next()); }
            static List<String> more() { return List.copyOf(values()); }
        }
    """.trimIndent()
    private val plugin = """
        package example;
        import mezz.jei.api.JeiPlugin;
        import mezz.jei.api.IModPlugin;
        import mezz.jei.api.registration.IRecipeRegistration;
        import mezz.jei.api.registration.IRecipeCategoryRegistration;
        import net.minecraft.resources.ResourceLocation;

        @JeiPlugin
        public final class Entry implements IModPlugin {
            @Override public ResourceLocation getPluginUid() { return Display.ID; }
            @Override public void registerCategories(IRecipeCategoryRegistration input) {
                input.addRecipeCategories(new Display());
            }
            @Override public void registerRecipes(IRecipeRegistration listener) {
                listener.addRecipes(Data.values(), Display.ID);
                listener./* here */addRecipes(Data.more(), Display.ID);
            }
        }
    """.trimIndent()
    private fun install(view: String = display, source: String = producer, listener: String = plugin): Map<Path,String> {
        Files.createDirectories(folder)
        val files = mapOf("Display.java" to view, "Data.java" to source, "Entry.java" to listener)
        return files.mapKeys { folder.resolve(it.key) }.also { it.forEach { (p,v) -> Files.writeString(p,v) } }
    }
    private fun hash(p: Path) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
    private fun pass(): ForgeJeiRecipeIdentity {
        val old = System.getProperty("modporter.test.jeiIngredientsOldManifest")
        val target = System.getProperty("modporter.test.jeiIngredientsTargetManifest")
        assumeTrue(old != null && target != null, "Official JEI compiler manifests are required")
        val evidence = listOf(hash(Path.of(old)), old, hash(Path.of(target)), target).joinToString("\t")
        return ForgeJeiRecipeIdentity(evidence, includeTokens = true, includeRecipes = true)
    }
    private fun assertHeld(engine: ForgeJeiRecipeIdentity, files: Map<Path,String>) {
        val result = engine.apply(project)
        assertTrue(result.refusals.isNotEmpty())
        assertTrue(result.changes.isEmpty())
        assertTrue(result.acceptedMatches.isEmpty())
        files.forEach { (p,v) -> assertEquals(v,Files.readString(p)) }
    }

    @Test fun cannotAccidentallySelectTheCombinedProof() {
        val before = install()
        val disabled = ForgeJeiRecipeIdentity("", includeTokens = true)
        assertFalse(disabled.registeredRuleIds.contains(recipe))
        assertFalse(disabled.registeredRuleIds.contains(factory))
        assertHeld(ForgeJeiRecipeIdentity("", includeRecipes = true), before)
        assertHeld(ForgeJeiRecipeIdentity("", includeTokens = true, conflict = true, includeRecipes = true), before)
    }
    @Test fun sameFileKeysAreRetainedWithTheCategoryAndPublicationOrder() {
        val engine = pass()
        val before = install()
        val dry = engine.analyze(project)
        assertTrue(dry.refusals.isEmpty(), dry.refusals.toString())
        assertEquals(listOf(alias, identity, factory, recipe, recipe).sorted(),dry.acceptedMatches.sorted())
        before.forEach { (p,v) -> assertEquals(v,Files.readString(p)) }
        val actual = engine.apply(project)
        assertEquals(2,actual.changes.size)
        assertEquals(dry.acceptedMatches,actual.acceptedMatches)
        val result = Files.readString(folder.resolve("Entry.java"))
        assertTrue(result.contains("final var modporter\$recipes = Data.values();"))
        assertTrue(result.indexOf("Data.values()") < result.indexOf("new mezz.jei.api.recipe.RecipeType"))
        assertTrue(result.contains("listener./* here */addRecipes(new mezz.jei.api.recipe.RecipeType<>(Display.ID, java.lang.String.class), modporter\$recipes);"))
        val view = Files.readString(folder.resolve("Display.java"))
        assertTrue(view.contains("ResourceLocation.fromNamespaceAndPath(\"unit\", /* retain */ \"names\")"))
        assertTrue(view.contains("builder.addInvisibleIngredients"))
        assertTrue(view.contains("VanillaTypes.ITEM_STACK"))
        assertFalse(view.replace("\r\n", "").contains('\n'))
        assertEquals(producer,Files.readString(folder.resolve("Data.java")))
    }
    @Test fun targetNativeChecksCannotBeInferredFromAnOldCategory() {
        val engine = pass()
        for (view in listOf(
            display.replace("return 64;", "return 0;"),
            display.replace("public int getHeight() { return 32; }", ""),
            display.replace("return ID;", "Data.count++; return ID;"),
            display.replace("public int getWidth()", "public boolean isHandled(String value) {Data.count++; return true;} public int getWidth()"),
            display.replace("static final ResourceLocation", "static ResourceLocation"),
            display.replace("new ResourceLocation(", "new /* lost */ ResourceLocation(")
        )) assertHeld(engine, install(view = view))
    }
    @Test fun unknownListOrRegistrationWithholdsEveryRelatedFile() {
        val engine = pass()
        for (source in listOf(
            producer.replace("List<String> values()", "List<CharSequence> values()").replace("return List.copyOf(values());", "return List.of();"),
            producer.replace("return List.of(next(),next());", "return new java.util.ArrayList<>(List.of(next(),next()));")
        )) assertHeld(engine, install(source = source))
        for (listener in listOf(
            plugin.replace("public final class", "public class"),
            plugin.replace("listener.addRecipes(", "if (Data.count == 0) listener.addRecipes("),
            plugin.replace("Data.values(), Display.ID", "Data.values(), ((Display)null).ID"),
            plugin.replace("new Display()", "new Display(),new Display()"),
            plugin.replace("listener.addRecipes(", "/* modporter\$recipes */ listener.addRecipes(")
        )) assertHeld(engine, install(listener = listener))
    }
}

