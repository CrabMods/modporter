package com.modporter.rules.forge1122to1165

/** Native registry adapters. Ingredient payloads retain the original JSON predicate on the wire. */
internal object Forge1122DataFactories {
    fun render(pkg: String, ns: String, drops: Boolean, ingredients: Map<String, String>, hasRegistrar: Boolean): String {
        require(ns.matches(Regex("[a-z0-9_.-]+")))
        val factories = ingredients.entries.sortedBy { it.key }.joinToString("\n") { (key, type) ->
            require(key.matches(Regex("[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*")))
            require(type.matches(Regex("[a-zA-Z_][a-zA-Z_0-9]*(?:[.][a-zA-Z_][a-zA-Z_0-9]*)+")))
            """            new RecipeAdapter("$key", new $type()).register();"""
        }
        return """package $pkg;

import com.google.gson.*;
import net.minecraft.util.ResourceLocation;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.network.PacketBuffer;
import net.minecraft.loot.*;
import net.minecraftforge.common.crafting.IIngredientSerializer;

@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = "$ns", bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD)
public final class ModporterLegacyData {
    private ModporterLegacyData() {}

    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void setup(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
${if (drops) """            SelfDrop.register();""" else ""}
${if (ingredients.isNotEmpty() && hasRegistrar) """            ModporterModBusRegistrations.visitRegisteredEntities(ModporterLegacyWorldCompat::bindEntityClass);""" else ""}
$factories
        });
    }
${if (drops) """
    // A blockstate file does not imply an independently registered item with that name.
    // Resolve the actual BlockItem at drop time, as in the legacy default block drop.
    private static final class SelfDrop extends StandaloneLootEntry {
        private static LootPoolEntryType type;
        private SelfDrop() {
            super(1, 0, new net.minecraft.loot.conditions.ILootCondition[0], new net.minecraft.loot.functions.ILootFunction[0]);
        }
        @Override public LootPoolEntryType func_230420_a_() { return type; }
        @Override protected void func_216154_a(java.util.function.Consumer<ItemStack> consumer, LootContext context) {
            net.minecraft.block.BlockState state = context.get(LootParameters.BLOCK_STATE);
            if (state == null) throw new IllegalArgumentException("Missing block state for self drop");
            net.minecraft.item.Item item = state.getBlock().asItem();
            if (item != net.minecraft.item.Items.AIR) consumer.accept(new ItemStack(item));
        }
        static void register() {
            type = net.minecraft.util.registry.Registry.register(net.minecraft.util.registry.Registry.LOOT_POOL_ENTRY_TYPE,
                new ResourceLocation("$ns", "modporter/self"), new LootPoolEntryType(new ILootSerializer<SelfDrop>() {
                    @Override public SelfDrop deserialize(JsonObject data, JsonDeserializationContext context) {
                        for (java.util.Map.Entry<String, JsonElement> field : data.entrySet()) {
                            if (!"type".equals(field.getKey())) throw new JsonSyntaxException("Unexpected self drop field " + field.getKey());
                        }
                        return new SelfDrop();
                    }
                    @Override public void serialize(JsonObject data, SelfDrop drop, JsonSerializationContext context) {}
                }));
        }
    }
""" else ""}
${if (ingredients.isEmpty()) "" else """
    private static final class RecipeAdapter implements IIngredientSerializer<BoundIngredient> {
        private final ResourceLocation id;
        private final ModporterLegacyWorldCompat.IIngredientFactory factory;
        RecipeAdapter(String path, ModporterLegacyWorldCompat.IIngredientFactory factory) {
            this.id = new ResourceLocation("$ns", path);
            this.factory = factory;
        }
        void register() { net.minecraftforge.common.crafting.CraftingHelper.register(id, this); }
        @Override public BoundIngredient parse(JsonObject json) {
            if (!id.toString().equals(json.get("type").getAsString())) throw new JsonSyntaxException("Wrong ingredient serializer");
            String payload = json.toString();
            Ingredient delegate = factory.parse(new ModporterLegacyWorldCompat.JsonContext(id.getNamespace()), json);
            return new BoundIngredient(this, delegate, payload);
        }
        @Override public BoundIngredient parse(PacketBuffer buffer) {
            return parse(new JsonParser().parse(buffer.readString(32767)).getAsJsonObject());
        }
        @Override public void write(PacketBuffer buffer, BoundIngredient value) {
            if (value.adapter != this) throw new IllegalArgumentException("Wrong ingredient owner");
            buffer.writeString(value.payload);
        }
    }

    private static final class BoundIngredient extends Ingredient {
        final RecipeAdapter adapter;
        final Ingredient delegate;
        final String payload;
        BoundIngredient(RecipeAdapter adapter, Ingredient delegate, String payload) {
            super(java.util.Arrays.stream(delegate.getMatchingStacks()).map(Ingredient.SingleItemList::new));
            this.adapter = adapter;
            this.delegate = delegate;
            this.payload = payload;
        }
        @Override public boolean test(ItemStack stack) { return delegate.test(stack); }
        @Override public boolean isSimple() { return false; }
        @Override public IIngredientSerializer<BoundIngredient> getSerializer() { return adapter; }
        @Override public JsonElement serialize() { return new JsonParser().parse(payload); }
    }
"""}
}
"""
    }
}
