package com.modporter.core.transforms.structural

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Wave4Forge1201ApiRegressionTest {
    private val pass = StructuralRefactorPass()

    @Test
    fun `render gui partial tick does not touch render living event`() {
        val source = """
            package example;
            import net.neoforged.neoforge.client.event.RenderGuiEvent;
            import net.neoforged.neoforge.client.event.RenderLivingEvent;
            class ClientHook {
                void onGui(RenderGuiEvent.Post event) {
                    float dt = event.getPartialTick();
                }
                void onLiving(RenderLivingEvent.Pre<?, ?> event) {
                    float dt = event.getPartialTick();
                }
            }
        """.trimIndent()
        val out = pass.migrateRenderGuiPartialTick(source)
        assertTrue(out.contains("void onGui(RenderGuiEvent.Post event) {\n    float dt = event.getPartialTick().getGameTimeDeltaPartialTick(false);") ||
            out.contains("onGui(RenderGuiEvent.Post event) {\n        float dt = event.getPartialTick().getGameTimeDeltaPartialTick(false);"), out)
        assertTrue(out.contains("onLiving(RenderLivingEvent.Pre<?, ?> event) {\n        float dt = event.getPartialTick();"), out)
    }

    @Test
    fun `area effect cloud potion contents and fixed color preserve effects`() {
        val source = """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.entity.AreaEffectCloud;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.alchemy.PotionContents;
            class CloudUtil {
                void spawn(AreaEffectCloud cloud, ItemStack stack, java.util.List<MobEffectInstance> fx, int color) {
                    if (!fx.isEmpty()) {
                        for (MobEffectInstance e : fx) {
                            cloud.addEffect(new MobEffectInstance(e));
                        }
                        cloud.setFixedColor(color);
                    } else {
                        cloud.setPotion(stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY).potion().map(Holder::value).orElse(null));
                    }
                }
            }
        """.trimIndent()
        val step1 = pass.migrateAreaEffectCloudSetPotionContents(source)
        assertTrue(step1.contains("cloud.setPotionContents(stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY));"), step1)
        val step2 = pass.migrateAreaEffectCloudSetFixedColor(step1)
        val setIdx = step2.indexOf("setPotionContents(new net.minecraft.world.item.alchemy.PotionContents(")
        val loopIdx = step2.indexOf("for (MobEffectInstance e : fx)")
        assertTrue(setIdx in 0 until loopIdx, step2)
        assertFalse(step2.contains("setFixedColor"), step2)
    }

    @Test
    fun `library class relocation updates simple name when originally imported`() {
        val source = """
            package example;
            import com.github.tartaricacid.touhoulittlemaid.network.message.SyncBaubleMessage;
            class Helper {
                Object make(int id) {
                    return SyncBaubleMessage.fullSync(id, null);
                }
            }
        """.trimIndent()
        val out = LibraryClassRelocations.migrate(source)
        assertTrue(out.contains("import com.github.tartaricacid.touhoulittlemaid.network.message.SyncBaublePackage;"), out)
        assertTrue(out.contains("return SyncBaublePackage.fullSync(id, null);"), out)
        assertFalse(out.contains("SyncBaubleMessage"), out)
    }

    @Test
    fun `networking handles fqn context supplier, flow check, dimension method ref, and package prefix`() {
        val packetSrc = """
            package example;
            import net.minecraft.network.FriendlyByteBuf;
            import net.neoforged.neoforge.network.NetworkDirection;
            class Net {
                static class Msg {
                    static void encode(Msg m, FriendlyByteBuf b) {}
                    static Msg decode(FriendlyByteBuf b) { return new Msg(); }
                    static void handle(Msg m, java.util.function.Supplier<net.neoforged.neoforge.network.NetworkEvent.Context> ctx) {
                        if (ctx.flow() != NetworkDirection.PLAY_TO_CLIENT) {
                            return;
                        }
                    }
                }
            }
        """.trimIndent()
        val pkt = NestedSimpleChannelPacketInfo(
            file = java.nio.file.Path.of("Net.java"),
            packageName = "example",
            ownerClassName = "Net",
            packetClassName = "Msg",
            bufferType = "FriendlyByteBuf",
            handlerExpression = "Msg::handle",
            direction = "playToClient",
            registrationText = "",
            idVariable = null
        )
        val migrated = pass.migrateNestedSimpleChannelPacketSource(packetSrc, pkt, "\"example\"")
        assertTrue(migrated.contains("static void handle(Msg m, IPayloadContext ctx)"), migrated)
        val cleaned = pass.cleanupLegacyPayloadContextReferences(migrated, pkt.toPacketClassInfo("\"example\""), mutableListOf())
        assertFalse(cleaned.contains("PLAY_TO_CLIENT"), cleaned)

        val caller = """
            package example;
            class Caller {
                void send(net.minecraft.server.level.ServerLevel level, Object pkt) {
                    example.Net.CHANNEL.send(PacketDistributor.DIMENSION.with(level::dimension), pkt);
                    example.Net.CHANNEL.sendToServer(pkt);
                }
            }
        """.trimIndent()
        val sent = pass.rewriteSimpleChannelSendCallsInText(caller, setOf("Net.CHANNEL"))
        assertTrue(sent.contains("PacketDistributor.sendToPlayersInDimension(level, pkt);"), sent)
        assertTrue(sent.contains("PacketDistributor.sendToServer((net.minecraft.network.protocol.common.custom.CustomPacketPayload) pkt);"), sent)
        assertFalse(sent.contains("example.PacketDistributor"), sent)
    }

    @Test
    fun `wave 4 covers combat rules, damage bonus, mobtype, enchantment maps, and recipe overrides`() {
        val src = """
            package example;
            import java.util.Map;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.damagesource.CombatRules;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.MobType;
            import net.minecraft.world.inventory.CraftingContainer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.CraftingRecipe;
            import net.minecraft.world.item.enchantment.Enchantment;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            import net.minecraft.world.item.enchantment.Enchantments;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
            import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
            class CombatSample implements CraftingRecipe {
                float hit(LivingEntity target, DamageSource source, ItemStack weapon, float dmg) {
                    float bonus = EnchantmentHelper.getDamageBonus(weapon, target.getMobType());
                    int prot = EnchantmentHelper.getDamageProtection(target.getArmorSlots(), source);
                    boolean undef = target.getMobType() == MobType.UNDEFINED;
                    return CombatRules.getDamageAfterAbsorb(dmg + bonus + prot + (undef ? 1 : 0), 4.0F, 1.0F);
                }
                void strip(ItemStack stack) {
                    Map<Enchantment, Integer> ench = EnchantmentHelper.getEnchantmentsForCrafting(stack);
                    Enchantment loyalty = Enchantments.LOYALTY;
                    if (!ench.isEmpty() && ench.containsKey(loyalty)) {
                        ench.remove(loyalty);
                        EnchantmentHelper.setEnchantments(ench, stack);
                    }
                }
                void onImpact(ProjectileImpactEvent e) {
                    e.setImpactResult(ProjectileImpactEvent.ImpactResult.STOP_AT_CURRENT_NO_DAMAGE);
                }
                void onDamage(LivingDamageEvent.Pre e) {
                    if (e.isCanceled() || e.getNewDamage() <= 0.0F) return;
                }
                public boolean matches(CraftingContainer inv, Level level) { return inv.getContainerSize() > 0; }
                public ItemStack assemble(CraftingContainer inv, RegistryAccess access) { return ItemStack.EMPTY; }
                public ItemStack getResultItem(RegistryAccess access) { return ItemStack.EMPTY; }
                public boolean canCraftInDimensions(int w, int h) { return true; }
                public net.minecraft.world.item.crafting.RecipeSerializer<?> getSerializer() { return null; }
                public CraftingBookCategory category() { return CraftingBookCategory.MISC; }
            }
        """.trimIndent()
        val out = pass.migrateMutableCraftingEnchantmentsAndKeyHelpers(pass.applyWave4Forge1201Migrations(src))
        assertTrue(out.contains("EnchantmentHelper.modifyDamage(modporterSl, weapon, target"), out)
        assertTrue(out.contains("EnchantmentHelper.getDamageProtection(modporterSl, target, source)"), out)
        assertTrue(out.contains("EntityTypeTags.UNDEAD"), out)
        assertTrue(out.contains("CombatRules.getDamageAfterAbsorb(target,"), out)
        assertTrue(out.contains("ItemEnchantments.Mutable ench"), out)
        assertTrue(out.contains("EnchantmentHelper.setEnchantments(stack, ench.toImmutable())"), out)
        assertTrue(out.contains("e.setCanceled(true)"), out)
        assertFalse(out.contains("e.isCanceled()"), out)
        assertTrue(out.contains("CraftingInput inv"), out)
        assertTrue(out.contains("inv.size()"), out)
        assertTrue(out.contains("HolderLookup.Provider access"), out)
    }

    @Test
    fun `wave 4 covers book access, record subclass, tag keys, explosion, cooking, and capabilities`() {
        val book = """
            package example;
            import net.minecraft.client.gui.screens.inventory.BookViewScreen;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.chat.FormattedText;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.WrittenBookItem;
            class BookUtil {
                void open(ItemStack stack, CompoundTag tag) {
                    BookViewScreen.BookAccess access;
                    if (tag != null && WrittenBookItem.makeSureTagIsValid(tag)) {
                        access = new BookViewScreen.WrittenBookAccess(stack);
                    } else {
                        access = new BookViewScreen.BookAccess() {
                            @Override
                            public int getPageCount() { return 1; }
                            @Override
                            public FormattedText getPageRaw(int page) { return FormattedText.of("empty"); }
                        };
                    }
                }
            }
        """.trimIndent()
        val bookOut = pass.applyWave4Forge1201Migrations(book)
        assertTrue(bookOut.contains("stack.has(net.minecraft.core.component.DataComponents.WRITTEN_BOOK_CONTENT)"), bookOut)
        assertTrue(bookOut.contains("BookViewScreen.BookAccess.fromItem(stack)"), bookOut)
        assertTrue(bookOut.contains("BookViewScreen.BookAccess(java.util.List.of(net.minecraft.network.chat.Component.literal(\"empty\")))"), bookOut)

        val disc = """
            package example;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.RecordItem;
            public final class MusicDisc extends RecordItem {
                public MusicDisc() { super(15, SoundEvents.ENDERMAN_TELEPORT, new Item.Properties(), 100); }
                @Override
                public SoundEvent getSound() { return SoundEvents.ENDERMAN_TELEPORT; }
            }
        """.trimIndent()
        val discOut = pass.applyWave4Forge1201Migrations(disc)
        assertTrue(discOut.contains("extends Item"), discOut)
        assertTrue(discOut.contains("super(new Item.Properties())"), discOut)
        assertFalse(discOut.contains("@Override"), discOut)

        val misc = """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.nbt.ListTag;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.Container;
            import net.minecraft.world.SimpleContainer;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CampfireCookingRecipe;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.Explosion;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.registries.tags.ITagManager;
            class Misc {
                void tagAndData(ItemStack box, ListTag list, Explosion ex, Block block, BlockState st, Level level, BlockPos pos) {
                    box.getOrCreateTagElement("root").put("items", list);
                    var ds = ex.getDamageSource();
                    block.neighborChanged(st, level, pos, block, pos, false);
                    ITagManager<Item> tags = BuiltInRegistries.ITEM.tags();
                    if (tags == null) { return; }
                    var key = tags.createTagKey(ResourceLocation.parse("c:ingots"));
                    Container probe = new SimpleContainer(1);
                    probe.setItem(0, box);
                    var opt = level.getRecipeManager().getRecipeFor(RecipeType.CAMPFIRE_COOKING, probe, level);
                    for (CampfireCookingRecipe r : level.getRecipeManager().getAllRecipesFor(RecipeType.CAMPFIRE_COOKING)) {}
                }
            }
        """.trimIndent()
        val miscOut = pass.applyWave4Forge1201Migrations(misc)
        assertTrue(miscOut.contains("CustomData.update("), miscOut)
        assertTrue(miscOut.contains("Explosion.getDefaultDamageSource("), miscOut)
        assertTrue(miscOut.contains("st.handleNeighborChanged(level, pos, block, pos, false)"), miscOut)
        assertTrue(miscOut.contains("TagKey.create(net.minecraft.core.registries.Registries.ITEM, ResourceLocation.parse(\"c:ingots\"))"), miscOut)
        assertTrue(miscOut.contains("new net.minecraft.world.item.crafting.SingleRecipeInput(box)"), miscOut)
        assertTrue(miscOut.contains("RecipeHolder<CampfireCookingRecipe>"), miscOut)

        val unchanged = "package example; class Clean { int add(int a, int b) { return a + b; } }"
        assertEquals(unchanged, pass.applyWave4Forge1201Migrations(unchanged))
    }

    @Test
    fun `wave 4b fixes inferModAccess, base event cancellation, comment-guarded imports, fqn container, object send, and caps`() {
        val extId = """
            package com.example.feature;
            import com.otherlib.api.SomeLib;
            class Use {
                void run() { var x = SomeLib.ID; }
            }
        """.trimIndent()
        assertEquals(null, pass.inferModAccess(extId))

        val samePkgId = """
            package com.example.feature;
            import com.example.ExampleMod;
            class Use {
                void run() { var x = ExampleMod.ID; }
            }
        """.trimIndent()
        assertEquals("ExampleMod.ID", pass.inferModAccess(samePkgId)?.modIdExpression)

        val eventSrc = """
            package example;
            import net.neoforged.bus.api.Event;
            class Ev {
                void onAny(Event event) {
                    if (event.isCanceled()) {
                        event.setCanceled(false);
                    }
                }
            }
        """.trimIndent()
        val evOut = pass.applyWave4Forge1201Migrations(eventSrc)
        assertTrue(evOut.contains("modporterCeCheck"), evOut)
        assertTrue(evOut.contains("modporterCeSet"), evOut)

        val discWithComment = """
            package example;
            import net.minecraft.sounds.SoundEvents;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.RecordItem;
            /** Mentions RecordItem in Javadoc */
            public final class Disc extends RecordItem {
                public Disc() { super(15, SoundEvents.ENDERMAN_TELEPORT, new Item.Properties(), 100); }
            }
        """.trimIndent()
        assertFalse(pass.applyWave4Forge1201Migrations(discWithComment).contains("import net.minecraft.world.item.RecordItem;"))

        val sendObj = """
            package example;
            import net.neoforged.neoforge.network.PacketDistributor;
            class Scr {
                private static void send(Object pkt) {
                    PacketDistributor.sendToServer(pkt);
                }
            }
        """.trimIndent()
        assertTrue(pass.applyWave4Forge1201Migrations(sendObj).contains("(net.minecraft.network.protocol.common.custom.CustomPacketPayload) pkt"))

        val fqnProbe = """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.level.Level;
            class Cook {
                boolean has(Level level, ItemStack stack) {
                    net.minecraft.world.Container probe = new net.minecraft.world.SimpleContainer(1);
                    probe.setItem(0, stack);
                    return level.getRecipeManager().getRecipeFor(RecipeType.CAMPFIRE_COOKING, probe, level).isPresent();
                }
            }
        """.trimIndent()
        assertTrue(pass.applyWave4Forge1201Migrations(fqnProbe).contains("new net.minecraft.world.item.crafting.SingleRecipeInput(stack)"))

        val caps = """
            package example;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import com.modporter.generated.example.compat.LazyOptional;
            import com.modporter.generated.example.compat.Capability;
            class CapUse {
                void run(ItemStack stack, Player player, Object[] api) {
                    Object a = stack.getCapability(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK, null);
                    Object b = player.getCapability((com.modporter.generated.example.compat.Capability<?>) api[4], null);
                }
            }
        """.trimIndent()
        val capsOut = pass.applyWave4Forge1201Migrations(caps)
        assertTrue(capsOut.contains("Capabilities.ItemHandler.ITEM"), capsOut)
        assertTrue(capsOut.contains("EntityCapability modporterCap"), capsOut)

        val unrenamedCompat = """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            class CapLegacy {
                void run(ServerPlayer owner, Object[] api) {
                    Object lazy = owner.getCapability((com.modporter.compat.Capability<?>) api[4], null);
                }
            }
        """.trimIndent()
        assertTrue(pass.applyWave4Forge1201Migrations(unrenamedCompat).contains("EntityCapability modporterCap"))

        val preBuildSystemCap = """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            class CapPreBuild {
                void run(ServerPlayer owner, Object[] api) {
                    Object lazy = owner.getCapability((net.neoforged.neoforge.capabilities.Capability<?>) api[4], null);
                    Object data = ((net.neoforged.neoforge.common.util.LazyOptional<?>) lazy).orElse(null);
                }
            }
        """.trimIndent()
        val preBuildOut = pass.applyWave4Forge1201Migrations(preBuildSystemCap)
        assertTrue(preBuildOut.contains("EntityCapability modporterCap"), preBuildOut)
        assertTrue(preBuildOut.contains("com.modporter.compat.LazyOptional.ofNullable(owner.getCapability(modporterCap, null))"), preBuildOut)
    }

    @Test
    fun `residual crafting enchantment map wraps Enchantments keys and holder collections stay intact`() {
        val pass = StructuralRefactorPass()
        val withLevel = """
            package example;
            import java.util.Map;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.enchantment.Enchantment;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            import net.minecraft.world.item.enchantment.Enchantments;
            import net.minecraft.world.level.Level;
            class WithLevel {
                void boost(ItemStack stack, Level level) {
                    Map<Enchantment, Integer> ench = EnchantmentHelper.getEnchantmentsForCrafting(stack);
                    ench.put(Enchantments.FORTUNE, 3);
                    EnchantmentHelper.setEnchantments(ench, stack);
                }
            }
        """.trimIndent()
        val levelOut = pass.migrateMutableCraftingEnchantmentsAndKeyHelpers(
            pass.migrateEnchantmentHolderCollections(
                pass.migrateLegacyItemEnchantmentsMutableMaps(pass.applyWave4Forge1201Migrations(withLevel))
            )
        )
        assertTrue(levelOut.contains("ItemEnchantments.Mutable ench"), levelOut)
        assertTrue(levelOut.contains(".getOrThrow(Enchantments.FORTUNE)"), levelOut)
        assertFalse(levelOut.contains(".set(Enchantments.FORTUNE,"), levelOut)

        val standalone = """
            package example;
            import java.util.Map;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.enchantment.Enchantment;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            import net.minecraft.world.item.enchantment.Enchantments;
            class NoLevel {
                void boost(ItemStack stack) {
                    Map<Enchantment, Integer> ench = EnchantmentHelper.getEnchantmentsForCrafting(stack);
                    ench.put(Enchantments.FORTUNE, 3);
                    if (ench.containsKey(Enchantments.SILK_TOUCH)) {
                        ench.remove(Enchantments.SILK_TOUCH);
                    }
                    EnchantmentHelper.setEnchantments(ench, stack);
                }
            }
        """.trimIndent()
        val standaloneOut = pass.migrateMutableCraftingEnchantmentsAndKeyHelpers(standalone)
        assertTrue(standaloneOut.contains("CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).getOrThrow(Enchantments.FORTUNE)"), standaloneOut)
        assertTrue(standaloneOut.contains("CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).getOrThrow(Enchantments.SILK_TOUCH)"), standaloneOut)
        assertFalse(standaloneOut.contains(".set(Enchantments.FORTUNE,"), standaloneOut)
    }
}
