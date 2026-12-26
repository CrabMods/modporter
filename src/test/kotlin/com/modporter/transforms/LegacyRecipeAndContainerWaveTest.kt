package com.modporter.transforms

import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.migrateDeferredHolderGenericsSource
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Generic tests for the recipe interface, menu, container input, crafting holder, codec, and block container rules. */
class LegacyRecipeAndContainerWaveTest {

    @TempDir
    lateinit var tempDir: Path

    private val srcDir: Path get() = tempDir.resolve("src/main/java/com/example")

    private fun java(relPath: String, content: String) {
        val target = srcDir.resolve(relPath)
        target.parent.createDirectories()
        target.writeText(content.trimIndent() + "\n")
    }

    private fun read(relPath: String): String = srcDir.resolve(relPath).readText()

    private fun compatDir(): Path = tempDir.resolve("src/main/java/com/modporter/generated/example/compat")

    private fun seedModMain() {
        java(
            "ExampleMod.java",
            """
            package com.example;

            import net.neoforged.fml.common.Mod;

            @Mod("example")
            public class ExampleMod {
            }
            """
        )
    }

    @Test
    fun `generic holder factory ignores declarations and returns in comments and literals`() {
        val source = """
            class Items {
                static DeferredRegister<Item> ITEMS;
                public static <T extends Item> DeferredHolder<Item, T> create(String id, Supplier<T> supplier) {
                    // DeferredHolder<Item, Item> shadow = ITEMS.register(id, supplier);
                    DeferredHolder<Item, Item> value = ITEMS.register(id, supplier);
                    String help = "return value;";
                    // return value;
                    return /* keep */ value;
                }
            }
        """.trimIndent()
        val out = StructuralRefactorPass().migrateDeferredHolderGenericsSource(source)
        assertTrue(out.contains("return (DeferredHolder<Item, T>) (DeferredHolder<?, ?>) /* keep */ value;"), out)
        assertTrue(out.contains("// return value;"), out)
        assertTrue(out.contains("String help = \"return value;\";"), out)
    }

    @Test
    fun `text pass guards getRecipeFor map value and migrates wildcard inventory RecipeHolder`() {
        seedModMain()
        java(
            "MenuHelper.java",
            """
            package com.example;

            import net.minecraft.world.inventory.*;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.item.crafting.CraftingRecipe;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.SimpleContainer;
            // import net.minecraft.world.inventory.RecipeCraftingHolder;

            public class MenuHelper implements RecipeHolder {
                @Override
                public void setRecipeUsed(Recipe<?> recipe) {
                }

                @Override
                public Recipe<?> getRecipeUsed() {
                    return null;
                }

                public CraftingRecipe findOrNull(Level level, CraftingContainer grid) {
                    return level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, grid, level).orElse(null);
                }

                public LazyOptional<CraftingRecipe> unrelatedLazy(Level level) {
                    return LazyOptional.of(() -> null);
                }
            }
            """
        )

        TextReplacementPass(MappingDatabase.loadDefault()).apply(tempDir)
        val out = read("MenuHelper.java")
        assertTrue(out.contains("implements RecipeCraftingHolder"), "Wildcard inventory import should migrate RecipeHolder to RecipeCraftingHolder:\n$out")
        assertTrue(out.lineSequence().any { it.trim() == "import net.minecraft.world.inventory.RecipeCraftingHolder;" }, out)
        assertFalse(out.contains(".orElse(null).map("), "Must never place .map(...) after .orElse(null):\n$out")
    }

    @Test
    fun `recipe subinterfaces and multi-slot implementations resolve SingleRecipeInput vs RecipeInput cleanly`() {
        seedModMain()
        java(
            "ISingleSlotRecipe.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.crafting.Recipe;

            public interface ISingleSlotRecipe extends Recipe<Container> {
            }
            """
        )
        java(
            "SingleSlotRecipe.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.Level;

            public class SingleSlotRecipe implements ISingleSlotRecipe {
                private final Ingredient ingredient;
                private final ItemStack output;

                public SingleSlotRecipe(Ingredient ingredient, ItemStack output) {
                    this.ingredient = ingredient;
                    this.output = output;
                }

                @Override
                public boolean matches(Container container, Level level) {
                    return ingredient.test(container.getItem(0));
                }

                @Override
                public ItemStack assemble(Container container, net.minecraft.core.HolderLookup.Provider access) {
                    return output.copy();
                }

                @Override
                public boolean canCraftInDimensions(int w, int h) { return true; }

                @Override
                public ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider access) { return output; }

                @Override
                public net.minecraft.world.item.crafting.RecipeSerializer<?> getSerializer() { return null; }

                @Override
                public net.minecraft.world.item.crafting.RecipeType<?> getType() { return null; }
            }
            """
        )
        java(
            "IMultiSlotRecipe.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.crafting.Recipe;

            public interface IMultiSlotRecipe extends Recipe<Container> {
            }
            """
        )
        java(
            "MultiSlotRecipe.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.level.Level;

            public class MultiSlotRecipe implements IMultiSlotRecipe {
                private final Ingredient primary;
                private final Ingredient secondary;

                public MultiSlotRecipe(Ingredient primary, Ingredient secondary) {
                    this.primary = primary;
                    this.secondary = secondary;
                }

                @Override
                public boolean matches(Container container, Level level) {
                    return container.getContainerSize() >= 2 &&
                        primary.test(container.getItem(0)) &&
                        secondary.test(container.getItem(1));
                }

                @Override
                public ItemStack assemble(Container container, net.minecraft.core.HolderLookup.Provider access) {
                    return ItemStack.EMPTY;
                }

                @Override
                public boolean canCraftInDimensions(int w, int h) { return true; }

                @Override
                public ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider access) { return ItemStack.EMPTY; }

                @Override
                public net.minecraft.world.item.crafting.RecipeSerializer<?> getSerializer() { return null; }

                @Override
                public net.minecraft.world.item.crafting.RecipeType<?> getType() { return null; }
            }
            """
        )
        java(
            "MutatingRecipe.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.level.Level;

            public abstract class MutatingRecipe implements Recipe<Container> {
                @Override
                public boolean matches(Container container, Level level) {
                    container.removeItemNoUpdate(0);
                    return false;
                }
            }
            """
        )

        StructuralRefactorPass().apply(tempDir)

        val singleIf = read("ISingleSlotRecipe.java")
        val singleImpl = read("SingleSlotRecipe.java")
        val multiIf = read("IMultiSlotRecipe.java")
        val multiImpl = read("MultiSlotRecipe.java")
        val mutating = read("MutatingRecipe.java")

        assertTrue(singleIf.contains("extends Recipe<SingleRecipeInput>"), singleIf)
        assertTrue(singleImpl.contains("public boolean matches(SingleRecipeInput container, Level level)"), singleImpl)
        assertTrue(singleImpl.contains("public ItemStack assemble(SingleRecipeInput container,"), singleImpl)

        assertTrue(multiIf.contains("extends Recipe<RecipeInput>"), multiIf)
        assertTrue(multiImpl.contains("public boolean matches(RecipeInput container, Level level)"), multiImpl)
        assertTrue(multiImpl.contains("container.size() >= 2"), multiImpl)

        assertTrue(mutating.contains("implements Recipe<Container>"), "Mutating recipe must stay untouched:\n$mutating")
    }

    @Test
    fun `recipe book menus and block entity recipe calls use matching RecipeInput adapters and RecipeHolder unwrapping`() {
        seedModMain()
        java(
            "CustomTypes.java",
            """
            package com.example;

            import net.minecraft.world.item.crafting.RecipeType;

            public class CustomTypes {
                public static RecipeType<DualInputRecipe> DUAL;
                public static RecipeType<SingleInputRecipe> SINGLE;
            }
            """
        )
        java(
            "SingleInputRecipe.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.level.Level;

            public abstract class SingleInputRecipe implements Recipe<Container> {
                @Override
                public boolean matches(Container inv, Level level) {
                    return !inv.getItem(0).isEmpty();
                }
            }
            """
        )
        java(
            "DualInputRecipe.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.level.Level;

            public abstract class DualInputRecipe implements Recipe<Container> {
                @Override
                public boolean matches(Container inv, Level level) {
                    return !inv.getItem(0).isEmpty() && !inv.getItem(1).isEmpty();
                }
            }
            """
        )
        java(
            "CrafterGridMenu.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.inventory.RecipeBookMenu;
            import net.minecraft.world.inventory.TransientCraftingContainer;
            import net.minecraft.world.item.crafting.Recipe;

            public abstract class CrafterGridMenu extends RecipeBookMenu<Container> {
                protected Container container;
                protected Player player;

                protected CrafterGridMenu(int id) { super(null, id); }

                public boolean recipeMatches(Recipe<? super Container> recipe) {
                    CraftingContainer grid = new TransientCraftingContainer(this, 3, 3);
                    return recipe.matches(grid, this.player.level());
                }
            }
            """
        )
        java(
            "DualMachineMenu.java",
            """
            package com.example;

            import net.minecraft.world.Container;
            import net.minecraft.world.inventory.RecipeBookMenu;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.Level;

            public abstract class DualMachineMenu extends RecipeBookMenu<Container> {
                protected Container container;
                protected Level level;
                protected RecipeType<? extends DualInputRecipe> recipeType = CustomTypes.DUAL;

                protected DualMachineMenu(int id) { super(null, id); }

                public boolean recipeMatches(Recipe<? super Container> r) {
                    return r.matches(this.container, this.level);
                }
            }
            """
        )
        java(
            "ProcessorBlockEntity.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.WorldlyContainer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeHolder;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import java.util.List;

            public abstract class ProcessorBlockEntity extends BlockEntity implements WorldlyContainer {
                private RecipeType<? extends DualInputRecipe> recipeType = CustomTypes.DUAL;

                protected ProcessorBlockEntity(BlockPos pos, BlockState state) { super(null, pos, state); }

                public void tickWork(Level level, boolean flag) {
                    Recipe<?> found = flag
                        ? level.getRecipeManager().getRecipeFor(CustomTypes.DUAL, this, level).orElse(null)
                        : null;
                    RecipeHolder<?> keepHolder = level.getRecipeManager().getRecipeFor(CustomTypes.SINGLE, this, level).orElse(null);
                    List<DualInputRecipe> all = level.getRecipeManager().getAllRecipesFor(CustomTypes.DUAL);
                    if (found != null) {
                        ItemStack out = ((Recipe<WorldlyContainer>) found).assemble(this, level.registryAccess());
                    }
                }
            }
            """
        )

        StructuralRefactorPass().apply(tempDir)

        val craftMenu = read("CrafterGridMenu.java")
        val dualMenu = read("DualMachineMenu.java")
        val blockEntity = read("ProcessorBlockEntity.java")

        assertTrue(craftMenu.contains("extends RecipeBookMenu<CraftingInput, CraftingRecipe>"), craftMenu)
        assertTrue(craftMenu.contains("public boolean recipeMatches(RecipeHolder<CraftingRecipe> recipe)"), craftMenu)
        assertTrue(craftMenu.contains("recipe.value().matches(grid.asCraftInput(), this.player.level())"), craftMenu)

        assertTrue(dualMenu.contains("extends RecipeBookMenu<RecipeInput, DualInputRecipe>"), dualMenu)
        assertTrue(dualMenu.contains("public boolean recipeMatches(RecipeHolder<DualInputRecipe> r)"), dualMenu)
        assertTrue(dualMenu.contains("r.value().matches(LegacyRecipeInputs.of(this.container), this.level)"), dualMenu)

        assertTrue(blockEntity.contains("getRecipeFor(CustomTypes.DUAL, LegacyRecipeInputs.of(this), level).map(RecipeHolder::value).orElse(null)"), blockEntity)
        assertTrue(blockEntity.contains("RecipeHolder<?> keepHolder = level.getRecipeManager().getRecipeFor(CustomTypes.SINGLE, LegacyRecipeInputs.single(this), level).orElse(null);"), blockEntity)
        assertTrue(blockEntity.contains("getAllRecipesFor(CustomTypes.DUAL).stream().map(RecipeHolder::value).toList();"), blockEntity)
        assertTrue(blockEntity.contains("((Recipe<RecipeInput>) found).assemble(LegacyRecipeInputs.of(this), level.registryAccess())"), blockEntity)
        assertTrue(compatDir().resolve("LegacyRecipeInputs.java").exists(), "LegacyRecipeInputs helper should be generated")
    }

    @Test
    fun `recipe crafting holder methods and generic deferred serializer holders are migrated cleanly`() {
        seedModMain()
        java(
            "SampleRecipe.java",
            """
            package com.example;

            import net.minecraft.world.item.crafting.RecipeSerializer;

            public class SampleRecipe {
                public static class SampleSerializer<T extends SampleRecipe> implements RecipeSerializer<SampleRecipe> {
                    @Override
                    public com.mojang.serialization.MapCodec<SampleRecipe> codec() { return null; }
                    @Override
                    public net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, SampleRecipe> streamCodec() { return null; }
                }
            }
            """
        )
        java(
            "SampleRegistry.java",
            """
            package com.example;

            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.neoforged.neoforge.registries.DeferredHolder;

            public class SampleRegistry {
                public static DeferredHolder<RecipeSerializer<?>, SampleRecipe.SampleSerializer> GENERIC;
                public static DeferredHolder<RecipeSerializer<?>, SampleRecipe.SampleSerializer<SampleRecipe>> ALREADY_TYPED;
            }
            """
        )
        java(
            "HolderEntity.java",
            """
            package com.example;

            import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
            import net.minecraft.core.BlockPos;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.inventory.RecipeCraftingHolder;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeHolder;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.Vec3;
            import javax.annotation.Nullable;
            import java.util.ArrayList;
            import java.util.List;

            public class HolderEntity extends BlockEntity implements RecipeCraftingHolder {
                private final Object2IntOpenHashMap<ResourceLocation> recipesUsed = new Object2IntOpenHashMap<>();

                public HolderEntity(BlockPos pos, BlockState state) { super(null, pos, state); }

                public void useRecipe(Recipe<?> recipe) {
                    this.setRecipeUsed(recipe);
                }

                @Override
                public void setRecipeUsed(@Nullable Recipe<?> recipe) {
                    if (recipe != null) {
                        this.recipesUsed.addTo(recipe.getId(), 1);
                    }
                }

                @Nullable
                @Override
                public Recipe<?> getRecipeUsed() {
                    return null;
                }

                public void awardUsedRecipesAndPopExperience(ServerPlayer player) {
                    List<Recipe<?>> list = this.getRecipesToAwardAndPopExperience(player.serverLevel(), player.position());
                    player.awardRecipes(list);
                }

                public List<Recipe<?>> getRecipesToAwardAndPopExperience(ServerLevel level, Vec3 pos) {
                    List<Recipe<?>> list = new ArrayList<>();
                    for (var entry : this.recipesUsed.object2IntEntrySet()) {
                        level.getRecipeManager().byKey(entry.getKey()).map(RecipeHolder::value).ifPresent(r -> list.add(r));
                    }
                    return list;
                }
            }
            """
        )

        StructuralRefactorPass().apply(tempDir)

        val reg = read("SampleRegistry.java")
        val holder = read("HolderEntity.java")

        assertTrue(reg.contains("DeferredHolder<RecipeSerializer<?>, SampleRecipe.SampleSerializer<SampleRecipe>> GENERIC"), reg)
        assertTrue(reg.contains("SampleRecipe.SampleSerializer<SampleRecipe>> ALREADY_TYPED"), reg)

        assertTrue(holder.contains("public void setRecipeUsed(@Nullable RecipeHolder<?> recipe)"), holder)
        assertTrue(holder.contains("recipe.id()"), holder)
        assertTrue(holder.contains("public void setRecipeUsed(@Nullable Recipe<?> recipe)"), "Internal Recipe<?> caller bridge should remain:\n$holder")
        assertTrue(holder.contains("public RecipeHolder<?> getRecipeUsed()"), holder)
        assertTrue(holder.contains("List<RecipeHolder<?>> list = this.getRecipesToAwardAndPopExperience"), holder)
        assertTrue(holder.contains("public List<RecipeHolder<?>> getRecipesToAwardAndPopExperience"), holder)
        assertFalse(holder.contains(".byKey(entry.getKey()).map(RecipeHolder::value)"), holder)
    }

    @Test
    fun `serializer codecs, wildcard recipe ids, container saveAllItems, base container items, and multi-param block codec`() {
        seedModMain()
        java(
            "CustomCodecSerializer.java",
            """
            package com.example;

            import com.google.gson.JsonObject;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.ShapedRecipe;

            public class CustomCodecSerializer implements RecipeSerializer<DummyRecipe> {
                public DummyRecipe fromJson(ResourceLocation id, JsonObject json) {
                    ItemStack out = ShapedRecipe.itemStackFromJson(json.getAsJsonObject("result"));
                    Ingredient ing = Ingredient.fromJson(json.get("ingredient"));
                    return new DummyRecipe(id, out, ing);
                }

                public void toNetwork(RegistryFriendlyByteBuf buf, DummyRecipe recipe) {
                    buf.writeItemStack(recipe.out, false);
                }

                public DummyRecipe fromNetwork(ResourceLocation id, RegistryFriendlyByteBuf buf) {
                    return null;
                }
            }
            """
        )
        java(
            "DummyRecipe.java",
            """
            package com.example;

            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;

            public class DummyRecipe implements Recipe<SingleRecipeInput> {
                public final ResourceLocation id;
                public final ItemStack out;
                public final Ingredient ing;
                public DummyRecipe(ResourceLocation id, ItemStack out, Ingredient ing) { this.id = id; this.out = out; this.ing = ing; }
                public ResourceLocation getId() { return id; }
                @Override public boolean matches(SingleRecipeInput i, net.minecraft.world.level.Level l) { return false; }
                @Override public ItemStack assemble(SingleRecipeInput i, net.minecraft.core.HolderLookup.Provider p) { return out; }
                @Override public boolean canCraftInDimensions(int w, int h) { return true; }
                @Override public ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider p) { return out; }
                @Override public RecipeSerializer<?> getSerializer() { return null; }
                @Override public RecipeType<?> getType() { return null; }
            }
            """
        )
        java(
            "WildcardRecipeIdUser.java",
            """
            package com.example;

            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.crafting.*;

            public class WildcardRecipeIdUser {
                public ResourceLocation readCookingId(AbstractCookingRecipe cooking) {
                    return cooking.getId();
                }
            }
            """
        )
        java(
            "DelegatedStorageBlockEntity.java",
            """
            package com.example;

            import net.minecraft.core.BlockPos;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.NonNullList;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.ContainerHelper;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public abstract class DelegatedStorageBlockEntity extends BaseContainerBlockEntity {
                protected DelegatedStorageBlockEntity(BlockPos pos, BlockState state) { super(null, pos, state); }

                @Override public int getContainerSize() { return 1; }
                @Override public ItemStack getItem(int slot) { return ItemStack.EMPTY; }
                @Override public void setItem(int slot, ItemStack stack) { }

                @Override
                public void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
                    ContainerHelper.saveAllItems(tag, NonNullList.withSize(1, ItemStack.EMPTY), false);
                }

                public void saveAlreadyMigrated(CompoundTag tag, HolderLookup.Provider registries) {
                    ContainerHelper.saveAllItems(tag, NonNullList.withSize(1, ItemStack.EMPTY), registries);
                }
            }
            """
        )
        java(
            "CustomWorkstationBlock.java",
            """
            package com.example;

            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import java.util.function.Supplier;

            public class CustomWorkstationBlock extends BaseEntityBlock {
                private Supplier<? extends RecipeType<?>> recipeType;

                public CustomWorkstationBlock(Supplier<? extends RecipeType<?>> typeSupplier, BlockBehaviour.Properties properties) {
                    super(properties);
                    recipeType = typeSupplier;
                }

                @Override
                public net.minecraft.world.level.block.entity.BlockEntity newBlockEntity(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                    return null;
                }
            }
            """
        )

        StructuralRefactorPass().apply(tempDir)

        val codec = read("CustomCodecSerializer.java")
        val idUser = read("WildcardRecipeIdUser.java")
        val storage = read("DelegatedStorageBlockEntity.java")
        val block = read("CustomWorkstationBlock.java")

        assertTrue(codec.contains("LegacyRecipeCodecs.itemStackFromJson("), codec)
        assertTrue(codec.contains("ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, recipe.out)"), codec)
        assertTrue(codec.contains("Ingredient.CODEC_NONEMPTY.parse(") || codec.contains("Ingredient.CODEC.parse("), codec)

        assertTrue(idUser.contains("LegacyRecipeIds.id(cooking)"), idUser)

        assertTrue(storage.contains("ContainerHelper.saveAllItems(tag, NonNullList.withSize(1, ItemStack.EMPTY), false, registries)"), storage)
        assertTrue(storage.contains("ContainerHelper.saveAllItems(tag, NonNullList.withSize(1, ItemStack.EMPTY), registries)"), storage)
        assertFalse(storage.contains("registries, registries"), storage)
        assertTrue(storage.contains("protected NonNullList<ItemStack> getItems()"), storage)
        assertTrue(storage.contains("protected void setItems(NonNullList<ItemStack> items)"), storage)

        assertTrue(block.contains("codec()"), block)
        assertTrue(block.contains("simpleCodec(properties -> new CustomWorkstationBlock(this.recipeType, properties))"), block)
    }
}
