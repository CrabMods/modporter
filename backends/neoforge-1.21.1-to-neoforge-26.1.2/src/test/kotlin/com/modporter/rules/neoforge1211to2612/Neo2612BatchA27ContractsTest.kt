package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612BatchA27ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, text: String) =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(input: Path, api: Path): List<String> {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(input.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(input).errors
    }

    @Test
    fun `adapts RecipeBook menus components categories and qualifies colliding LegacyStateSwitchingButton`() {
        val input = temp.resolve("rb-input").createDirectories()
        val api = temp.resolve("rb-api").createDirectories()
        put(input, "gradle.properties", "mod_id=example\n")

        val stubs = mapOf(
            "net/minecraft/world/inventory/RecipeBookType.java" to "package net.minecraft.world.inventory; public enum RecipeBookType { CRAFTING, FURNACE }",
            "net/minecraft/world/entity/player/StackedContents.java" to "package net.minecraft.world.entity.player; public class StackedContents {}",
            "net/minecraft/world/item/crafting/RecipeInput.java" to "package net.minecraft.world.item.crafting; public interface RecipeInput {}",
            "net/minecraft/world/item/crafting/RecipeHolder.java" to "package net.minecraft.world.item.crafting; public record RecipeHolder<T>(T value) {}",
            "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<I extends RecipeInput> {}",
            "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T extends Recipe<?>> {}",
            "net/minecraft/world/inventory/RecipeBookMenu.java" to """
                package net.minecraft.world.inventory;
                import net.minecraft.world.entity.player.StackedContents;
                import net.minecraft.world.item.crafting.*;
                public abstract class RecipeBookMenu<I extends RecipeInput, R extends Recipe<I>> {
                    public java.util.List<Object> slots = new java.util.ArrayList<>();
                    public abstract void fillCraftSlotsStackedContents(StackedContents contents);
                    public abstract void clearCraftingContent();
                    public abstract boolean recipeMatches(RecipeHolder<R> recipe);
                    public abstract int getResultSlotIndex();
                    public abstract int getGridWidth();
                    public abstract int getGridHeight();
                    public abstract int getSize();
                }
            """,
            "net/minecraft/world/inventory/RecipeCraftingHolder.java" to """
                package net.minecraft.world.inventory;
                import net.minecraft.world.item.crafting.RecipeHolder;
                public interface RecipeCraftingHolder {
                    default void setRecipeUsed(net.minecraft.world.level.Level level, net.minecraft.server.level.ServerPlayer player, RecipeHolder<?> recipe) {}
                }
            """,
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; public class ServerPlayer {}",
            "net/minecraft/client/gui/components/StateSwitchingButton.java" to """
                package net.minecraft.client.gui.components;
                public class StateSwitchingButton {
                    public boolean active;
                    public StateSwitchingButton(int x, int y, int w, int h, boolean state) {}
                }
            """,
            "net/minecraft/client/gui/screens/recipebook/RecipeBookComponent.java" to "package net.minecraft.client.gui.screens.recipebook; public class RecipeBookComponent {}",
            "net/minecraft/client/gui/screens/recipebook/RecipeUpdateListener.java" to "package net.minecraft.client.gui.screens.recipebook; public interface RecipeUpdateListener { RecipeBookComponent getRecipeBookComponent(); }",
            "net/minecraft/client/RecipeBookCategories.java" to "package net.minecraft.client; public enum RecipeBookCategories { CRAFTING_MISC }",
            "net/neoforged/neoforge/client/event/RegisterRecipeBookCategoriesEvent.java" to """
                package net.neoforged.neoforge.client.event;
                import java.util.List;
                public class RegisterRecipeBookCategoriesEvent {
                    public void registerBookCategories(net.minecraft.world.inventory.RecipeBookType t, List<net.minecraft.client.RecipeBookCategories> c) {}
                }
            """
        )
        stubs.forEach { (rel, text) -> put(api, rel, text) }

        val menu = put(input, "src/main/java/example/ExampleMenu.java", """
            package example;
            import net.minecraft.world.entity.player.StackedContents;
            import net.minecraft.world.inventory.RecipeBookMenu;
            import net.minecraft.world.inventory.RecipeCraftingHolder;
            import net.minecraft.world.item.crafting.*;
            public class ExampleMenu extends RecipeBookMenu<RecipeInput, Recipe<RecipeInput>> implements RecipeCraftingHolder {
                @Override public void fillCraftSlotsStackedContents(StackedContents contents) {}
                @Override public void clearCraftingContent() {}
                @Override public boolean recipeMatches(RecipeHolder<Recipe<RecipeInput>> recipe) { return false; }
                @Override public int getResultSlotIndex() { return 0; }
                @Override public int getGridWidth() { return 1; }
                @Override public int getGridHeight() { return 1; }
                @Override public int getSize() { return 2; }
                public void finish(net.minecraft.world.level.Level level, net.minecraft.server.level.ServerPlayer sp, RecipeHolder<?> rh) {
                    setRecipeUsed(level, sp, rh);
                }
            }
        """)
        val button = put(input, "src/main/java/example/LegacyStateSwitchingButton.java", """
            package example;
            import net.minecraft.client.gui.components.StateSwitchingButton;
            public class LegacyStateSwitchingButton extends StateSwitchingButton {
                public LegacyStateSwitchingButton(int x, int y, int w, int h, boolean state) { super(x, y, w, h, state); }
                public static LegacyStateSwitchingButton wrap(StateSwitchingButton b) { return b instanceof LegacyStateSwitchingButton l ? l : null; }
            }
        """)
        val cats = put(input, "src/main/java/example/ExampleCats.java", """
            package example;
            import java.util.List;
            import net.minecraft.client.RecipeBookCategories;
            import net.neoforged.neoforge.client.event.RegisterRecipeBookCategoriesEvent;
            public class ExampleCats {
                public static final RecipeBookCategories CAT = RecipeBookCategories.valueOf("EX_CAT");
                public static void onReg(RegisterRecipeBookCategoriesEvent event) {
                    event.registerBookCategories(net.minecraft.world.inventory.RecipeBookType.FURNACE, List.of(CAT));
                }
            }
        """)
        val screen = put(input, "src/main/java/example/ExampleBookScreen.java", """
            package example;
            import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
            import net.minecraft.client.gui.screens.recipebook.RecipeUpdateListener;
            public class ExampleBookScreen implements RecipeUpdateListener {
                private final RecipeBookComponent book = new RecipeBookComponent();
                @Override public RecipeBookComponent getRecipeBookComponent() { return this.book; }
            }
        """)

        val errors = runPass(input, api)
        assertTrue(errors.isEmpty(), errors.joinToString())

        val menuText = menu.readText()
        assertContains(menuText, "extends RecipeBookMenu implements")
        assertContains(menuText, "fillCraftSlotsStackedContents(net.minecraft.world.entity.player.StackedItemContents contents)")
        assertContains(menuText, "public net.minecraft.world.inventory.RecipeBookMenu.PostPlaceAction handlePlacement(")
        assertContains(menuText, "setRecipeUsed(sp, rh)")

        val buttonText = button.readText()
        assertContains(buttonText, "extends com.modporter.generated.example.v2612.client.gui.LegacyStateSwitchingButton")
        assertContains(buttonText, "wrap(com.modporter.generated.example.v2612.client.gui.LegacyStateSwitchingButton b)")

        val catsText = cats.readText()
        assertContains(catsText, "LegacyRecipeBookCategories")
        assertContains(catsText, "LegacyRegisterRecipeBookCategoriesEvent")

        val screenText = screen.readText()
        assertContains(screenText, "implements LegacyRecipeBookHolder")
        assertContains(screenText, "LegacyRecipeBookComponent")
        assertTrue(input.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyStateSwitchingButton.java").exists())
        assertTrue(input.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyRecipeBookHolder.java").exists())
        assertTrue(input.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyRegisterRecipeBookCategoriesEvent.java").exists())
    }

    @Test
    fun `adapts AbstractCookingRecipe hierarchy and abstract Recipe placement ban hierarchy`() {
        val input = temp.resolve("recipe-input").createDirectories()
        val api = temp.resolve("recipe-api").createDirectories()
        put(input, "gradle.properties", "mod_id=example\n")

        val stubs = mapOf(
            "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<T> extends java.util.ArrayList<T> {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public Item getItem() { return null; } }",
            "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
            "net/minecraft/world/item/crafting/CookingBookCategory.java" to "package net.minecraft.world.item.crafting; public enum CookingBookCategory { MISC }",
            "net/minecraft/world/item/crafting/RecipeInput.java" to "package net.minecraft.world.item.crafting; public interface RecipeInput {}",
            "net/minecraft/world/item/crafting/SingleRecipeInput.java" to "package net.minecraft.world.item.crafting; public class SingleRecipeInput implements RecipeInput {}",
            "net/minecraft/world/item/crafting/RecipeSerializer.java" to "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T extends Recipe<?>> {}",
            "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T extends Recipe<?>> {}",
            "net/minecraft/world/item/crafting/Recipe.java" to """
                package net.minecraft.world.item.crafting;
                public interface Recipe<I extends RecipeInput> {
                    default boolean isSpecial() { return false; }
                    default String getGroup() { return ""; }
                    net.minecraft.world.item.ItemStack getResultItem(Object registries);
                    RecipeSerializer<? extends Recipe<I>> getSerializer();
                    RecipeType<? extends Recipe<I>> getType();
                }
            """,
            "net/minecraft/world/item/crafting/AbstractCookingRecipe.java" to """
                package net.minecraft.world.item.crafting;
                import net.minecraft.world.item.ItemStack;
                public abstract class AbstractCookingRecipe implements Recipe<SingleRecipeInput> {
                    protected final ItemStack result;
                    public AbstractCookingRecipe(RecipeType<?> type, String group, CookingBookCategory cat, Ingredient ing, ItemStack result, float exp, int time) {
                        this.result = result;
                    }
                    public String getGroup() { return ""; }
                    public float getExperience() { return 0F; }
                    public int getCookingTime() { return 10; }
                }
            """
        )
        stubs.forEach { (rel, text) -> put(api, rel, text) }

        val cookingBase = put(input, "src/main/java/example/BaseCooking.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;
            public abstract class BaseCooking extends AbstractCookingRecipe {
                public BaseCooking(RecipeType<?> type, String group, CookingBookCategory cat, Ingredient ing, ItemStack result, float exp, int time) {
                    super(type, group, cat, ing, result, exp, time);
                }
                public ItemStack peekResult() { return this.result; }
            }
        """)
        val cookingConcrete = put(input, "src/main/java/example/MyCooking.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;
            public class MyCooking extends BaseCooking {
                public MyCooking(RecipeType<?> type, String group, CookingBookCategory cat, Ingredient ing, ItemStack result, float exp, int time) {
                    super(type, group, cat, ing, result, exp, time);
                }
                @Override public RecipeSerializer<?> getSerializer() { return null; }
                @Override public RecipeType<?> getType() { return null; }
            }
        """)
        val banAbs = put(input, "src/main/java/example/AbstractBanRecipe.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            public abstract class AbstractBanRecipe<R extends RecipeInput> implements Recipe<R> {
                @Override public RecipeType<?> getType() { return null; }
            }
        """)
        val banConcrete = put(input, "src/main/java/example/ItemBanRecipe.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            public class ItemBanRecipe extends AbstractBanRecipe<SingleRecipeInput> {
                @Override public RecipeSerializer<?> getSerializer() { return null; }
            }
        """)

        val errors = runPass(input, api)
        assertTrue(errors.isEmpty(), errors.joinToString())

        val baseText = cookingBase.readText()
        assertContains(baseText, "new net.minecraft.world.item.crafting.Recipe.CommonInfo(true)")
        assertContains(baseText, "new net.minecraft.world.item.crafting.AbstractCookingRecipe.CookingBookInfo(")
        assertContains(baseText, "LegacyRecipeCompat.templateFromStack(result)")
        assertContains(baseText, "this.result().create()")

        val concreteText = cookingConcrete.readText()
        assertContains(concreteText, "protected net.minecraft.world.item.Item furnaceIcon()")
        assertContains(concreteText, "RecipeSerializer<? extends net.minecraft.world.item.crafting.AbstractCookingRecipe> getSerializer()")
        assertContains(concreteText, "RecipeType<? extends net.minecraft.world.item.crafting.AbstractCookingRecipe> getType()")

        val banAbsText = banAbs.readText()
        assertContains(banAbsText, "placementInfo()")
        assertContains(banAbsText, "RecipeType<? extends net.minecraft.world.item.crafting.Recipe<R>> getType()")
        assertContains(banConcrete.readText(), "RecipeSerializer<? extends net.minecraft.world.item.crafting.Recipe<net.minecraft.world.item.crafting.SingleRecipeInput>> getSerializer()")
    }

    @Test
    fun `adapts KeyMapping category LivingEntity getScale UserWhiteList and IModFile findResource`() {
        val input = temp.resolve("general-input").createDirectories()
        val api = temp.resolve("general-api").createDirectories()
        put(input, "gradle.properties", "mod_id=example\n")

        val stubs = mapOf(
            "com/mojang/authlib/GameProfile.java" to "package com.mojang.authlib; public class GameProfile {}",
            "net/neoforged/neoforgespi/locating/IModFile.java" to "package net.neoforged.neoforgespi.locating; public interface IModFile { java.nio.file.Path findResource(String... paths); }",
            "net/minecraft/client/KeyMapping.java" to """
                package net.minecraft.client;
                public class KeyMapping {
                    public static final String CATEGORY_MISC = "key.categories.misc";
                    public KeyMapping(String name, int key, String category) {}
                }
            """,
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity { public float getScale() { return 1.0F; } }",
            "net/minecraft/server/players/StoredUserEntry.java" to "package net.minecraft.server.players; public abstract class StoredUserEntry<T> {}",
            "net/minecraft/server/players/StoredUserList.java" to "package net.minecraft.server.players; public class StoredUserList<K, V extends StoredUserEntry<K>> {}",
            "net/minecraft/server/players/UserWhiteListEntry.java" to "package net.minecraft.server.players; public class UserWhiteListEntry extends StoredUserEntry<com.mojang.authlib.GameProfile> { public UserWhiteListEntry(com.mojang.authlib.GameProfile p) {} }",
            "net/minecraft/server/players/UserWhiteList.java" to "package net.minecraft.server.players; public class UserWhiteList extends StoredUserList<com.mojang.authlib.GameProfile, UserWhiteListEntry> { public UserWhiteList(java.io.File f) {} public boolean isWhiteListed(com.mojang.authlib.GameProfile p) { return false; } }",
            "net/neoforged/neoforge/event/entity/living/LivingShieldBlockEvent.java" to "package net.neoforged.neoforge.event.entity.living; public class LivingShieldBlockEvent { public boolean isCanceled() { return false; } public void setCanceled(boolean c) {} }"
        )
        stubs.forEach { (rel, text) -> put(api, rel, text) }

        val keys = put(input, "src/main/java/example/ExampleKeys.java", """
            package example;
            import net.minecraft.client.KeyMapping;
            public class ExampleKeys {
                public static final KeyMapping CUSTOM = new KeyMapping("k.a", 1, "key.example.cat");
                public static final KeyMapping VANILLA = new KeyMapping("k.b", 2, KeyMapping.CATEGORY_MISC);
            }
        """)
        val entity = put(input, "src/main/java/example/ScaledEntity.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            public class ScaledEntity extends LivingEntity {
                @Override public float getScale() { return super.getScale() * 2.0F; }
            }
        """)
        val whiteList = put(input, "src/main/java/example/WhiteListUse.java", """
            package example;
            import com.mojang.authlib.GameProfile;
            import net.minecraft.server.players.UserWhiteList;
            import net.minecraft.server.players.UserWhiteListEntry;
            public class WhiteListUse {
                private final UserWhiteList list = new UserWhiteList(new java.io.File("wl.json"));
                public boolean test(GameProfile profile) {
                    UserWhiteListEntry entry = new UserWhiteListEntry(profile);
                    return list.isWhiteListed(profile);
                }
            }
        """)
        val listener = put(input, "src/main/java/example/ShieldHandler.java", """
            package example;
            import net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent;
            public class ShieldHandler {
                public void handle(LivingShieldBlockEvent event) {
                    if (!event.isCanceled()) { event.setCanceled(true); }
                }
            }
        """)
        val res = put(input, "src/main/java/example/ModRes.java", """
            package example;
            import net.neoforged.neoforgespi.locating.IModFile;
            public class ModRes {
                public java.nio.file.Path get(IModFile modFile) { return modFile.findResource("packs/test"); }
            }
        """)

        val errors = runPass(input, api)
        assertTrue(errors.isEmpty(), errors.joinToString())

        val keysText = keys.readText()
        assertContains(keysText, "LegacyClientUiCompat.keyCategory(\"example\", \"key.example.cat\")")
        assertContains(keysText, "net.minecraft.client.KeyMapping.Category.MISC")
        assertFalse(keysText.contains("keyCategory(\"example\", net.minecraft.client.KeyMapping"))

        val entityText = entity.readText()
        assertContains(entityText, "protected float sanitizeScale(float modporterScale)")
        assertContains(entityText, "return modporterScale * 2.0F;")

        val wlText = whiteList.readText()
        assertContains(wlText, "new net.minecraft.server.notifications.EmptyNotificationService()")
        assertContains(wlText, "new UserWhiteListEntry(new net.minecraft.server.players.NameAndId(profile))")
        assertContains(wlText, "list.isWhiteListed(new net.minecraft.server.players.NameAndId(profile))")

        val listenerText = listener.readText()
        assertContains(listenerText, "(!event.getBlocked())")
        assertContains(listenerText, "event.setBlocked(!(true))")

        assertContains(res.readText(), "LegacyServerCompat.findModResource(modFile, \"packs/test\")")
    }
}
