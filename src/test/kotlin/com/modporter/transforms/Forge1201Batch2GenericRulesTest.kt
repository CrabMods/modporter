package com.modporter.transforms

import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.build.BuildSystemPass
import com.modporter.core.transforms.structural.DeferredHolderOptionalCalls
import com.modporter.core.transforms.structural.LegacyItemDamageCallbackMigration
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.mapping.MappingDatabase
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1201Batch2GenericRulesTest {
    @TempDir lateinit var directory: Path

    private fun writeJava(relPath: String, content: String): Path {
        val file = directory.resolve("src/main/java/$relPath")
        file.parent.createDirectories()
        file.writeText(content.trimIndent())
        return file
    }

    @Test
    fun `BuildSystemPass removes ForgeGradle fg repository from exclusiveContent while keeping comments and other repos`() {
        directory.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.20.1
            forge_version=47.2.0
            mod_id=examplemod
            """.trimIndent()
        )
        val buildGradle = directory.resolve("build.gradle")
        buildGradle.writeText(
            """
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
            }
            repositories {
                exclusiveContent {
                    forRepository {
                        maven { url = "https://api.modrinth.com/maven" }
                    }
                    // forRepositories(fg.repository)
                    forRepositories(fg.repository)
                    forRepositories(mavenCentral(), fg.repository)
                    forRepositories fg.repository
                    forRepositories(mavenLocal())
                    filter { includeGroup "maven.modrinth" }
                }
            }
            dependencies {
                minecraft "net.minecraftforge:forge:1.20.1-47.2.0"
            }
            """.trimIndent()
        )

        val result = BuildSystemPass(offlineMode = true).apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val migrated = buildGradle.readText()
        assertTrue(migrated.contains("// forRepositories(fg.repository)"), migrated)
        assertTrue(migrated.contains("forRepositories(mavenCentral())"), migrated)
        assertTrue(migrated.contains("forRepositories(mavenLocal())"), migrated)
        assertFalse(Regex("""(?m)^[ \t]*forRepositories\s*\(\s*fg\.repository\s*\)""").containsMatchIn(migrated), migrated)
        assertFalse(Regex("""(?m)^[ \t]*forRepositories\s+fg\.repository""").containsMatchIn(migrated), migrated)
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.build.remove-fg-repository" })
    }

    @Test
    fun `LegacyItemDamageCallbackMigration migrates unused and entity-accept callbacks on Item subclasses`() {
        val unusedFile = writeJava(
            "example/LegacyTomeItem.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class LegacyTomeItem extends Item {
                public LegacyTomeItem(Properties props) { super(props); }
                @Override
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    return 0;
                }
            }
            """
        )
        val acceptFile = writeJava(
            "example/BreakAwareItem.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.SwordItem;
            import net.minecraft.world.item.Tier;
            import net.minecraft.world.item.ItemStack;
            public class BreakAwareItem extends SwordItem {
                public BreakAwareItem(Tier tier, Properties props) { super(tier, props); }
                @Override
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    if (amount > 10) {
                        onBroken.accept(entity);
                        return 0;
                    }
                    return super.damageItem(stack, amount, entity, onBroken);
                }
            }
            """
        )
        val unrelatedFile = writeJava(
            "example/UnrelatedHelper.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class UnrelatedHelper {
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    return 0;
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(unusedFile.readText().contains("Consumer<Item> onBroken"), unusedFile.readText())
        val acceptText = acceptFile.readText()
        assertTrue(acceptText.contains("Consumer<Item> onBroken"), acceptText)
        assertTrue(acceptText.contains("onBroken.accept(stack.getItem())"), acceptText)
        assertTrue(acceptText.contains("import net.minecraft.world.item.Item;"), acceptText)
        assertTrue(unrelatedFile.readText().contains("Consumer<T> onBroken"), unrelatedFile.readText())
        assertTrue(result.changes.any { it.ruleId == LegacyItemDamageCallbackMigration.RULE_ID })
    }

    @Test
    fun `LegacyItemDamageCallbackMigration explicitly refuses non-lossless callback uses`() {
        val refusingFile = writeJava(
            "example/RefusedCallbackItem.java",
            """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class RefusedCallbackItem extends Item {
                public RefusedCallbackItem(Properties props) { super(props); }
                private <T extends LivingEntity> void defer(Consumer<T> callback) {}
                @Override
                public <T extends LivingEntity> int damageItem(ItemStack stack, int amount, T entity, Consumer<T> onBroken) {
                    defer(onBroken);
                    return amount;
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(
            result.errors.any { it.contains("[NON_LOSSLESS_FEATURE]") && it.contains("RefusedCallbackItem.java") },
            result.errors.joinToString("\n")
        )
        assertTrue(refusingFile.readText().contains("Consumer<T> onBroken"), refusingFile.readText())
    }

    @Test
    fun `DeferredHolderOptionalCalls migrates proven DeferredHolder receivers and leaves Optional or shadowed names intact`() {
        writeJava(
            "example/ModItems.java",
            """
            package example;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredBlock;
            import net.minecraft.world.level.block.Block;
            public class ModItems {
                public static final DeferredHolder<Item, Item> TOME = null;
                public static final DeferredBlock<Block> PEDESTAL = null;
            }
            """
        )
        val consumerFile = writeJava(
            "example/HolderUsers.java",
            """
            package example;
            import java.util.Optional;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class HolderUsers {
                public static final DeferredHolder<Item, Item> LOCAL_TOME = null;
                public void useHolders(Optional<Item> opt, Object unknown) {
                    LOCAL_TOME.ifPresent(item -> {});
                    if (LOCAL_TOME.isPresent()) {
                        ModItems.TOME.orElse(null);
                        ModItems.PEDESTAL.map(Object::toString);
                    }
                    opt.ifPresent(item -> {});
                    if (opt.isPresent()) {}
                    Optional<String> LOCAL_TOME = Optional.empty();
                    LOCAL_TOME.ifPresent(s -> {});
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = consumerFile.readText()
        assertTrue(text.contains("LOCAL_TOME.asOptional().ifPresent(item -> {})"), text)
        assertTrue(text.contains("if (LOCAL_TOME.isBound())"), text)
        assertTrue(text.contains("ModItems.TOME.asOptional().orElse(null)"), text)
        assertTrue(text.contains("ModItems.PEDESTAL.asOptional().map(Object::toString)"), text)
        assertTrue(text.contains("opt.ifPresent(item -> {})"), text)
        assertTrue(text.contains("if (opt.isPresent())"), text)
        assertTrue(text.contains("Optional<String> LOCAL_TOME = Optional.empty();\n        LOCAL_TOME.ifPresent(s -> {})") ||
            Regex("""Optional<String>\s+LOCAL_TOME\s*=\s*Optional\.empty\(\);\s*LOCAL_TOME\.ifPresent\(s -> \{\}\);""").containsMatchIn(text), text)
        assertTrue(result.changes.any { it.ruleId == DeferredHolderOptionalCalls.RULE_ID })
    }

    @Test
    fun `SelectionListConstructorTransformer preserves computed height parameter and rewrites legacy bounds getters`() {
        val listFile = writeJava(
            "example/SearchList.java",
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class SearchList extends ObjectSelectionList<SearchList.Entry> {
                public SearchList(Minecraft mc, int x, int y, int width, int height, int slotHeight) {
                    super(mc, width, height, y, y + height, slotHeight);
                    setLeftPos(x);
                }
                protected int barX() { return getLeft() + getWidth(); }
                protected int topY() { return getTop(); }
                public static class Entry extends ObjectSelectionList.Entry<Entry> {}
            }
            """
        )
        val shadowedFile = writeJava(
            "example/ShadowedList.java",
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class ShadowedList extends ObjectSelectionList<ShadowedList.Entry> {
                public ShadowedList(Minecraft mc, int width, int height, int top, int bottom, int slotHeight) {
                    super(mc, width, height, top, bottom, slotHeight);
                }
                public int getLeft() { return 42; }
                public int readLeft() { return getLeft(); }
                public static class Entry extends ObjectSelectionList.Entry<Entry> {}
            }
            """
        )

        val result = AstTransformPass(MappingDatabase.loadDefault()).apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val listText = listFile.readText()
        assertTrue(listText.contains("int x, int y, int width, int height, int slotHeight"), listText)
        assertTrue(listText.contains("super(mc, width, height, y, slotHeight);"), listText)
        assertTrue(listText.contains("setX(x);"), listText)
        assertTrue(listText.contains("return getX() + getWidth();"), listText)
        assertTrue(listText.contains("return getY();"), listText)
        assertFalse(listText.contains("setLeftPos"), listText)
        assertFalse(listText.contains("getLeft()"), listText)
        assertFalse(listText.contains("getTop()"), listText)
        assertTrue(result.changes.any { it.ruleId == "forge-1.20.1-to-neoforge-1.21.1.ast.selection-list-widget-bounds" })

        val shadowedText = shadowedFile.readText()
        assertTrue(shadowedText.contains("return getLeft();"), shadowedText)
        assertFalse(shadowedText.contains("int bottom"), shadowedText)
    }

    @Test
    fun `SimpleChannel resolves same-class and same-package modid, instance handlers, write encoders, and sender cast precedence`() {
        val mainMod = writeJava(
            "example/CompassMod.java",
            """
            package example;
            import example.net.SearchPacket;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
            @Mod(CompassMod.MODID)
            public class CompassMod {
                public static final String MODID = "compassmod";
                public static SimpleChannel network;
                public CompassMod(IEventBus modEventBus, ModContainer modContainer) {
                    modEventBus.addListener(this::setup);
                }
                private void setup(FMLCommonSetupEvent event) {
                    network = NetworkRegistry.newSimpleChannel(ResourceLocation.fromNamespaceAndPath(CompassMod.MODID, "main"), () -> "1", s -> true, s -> true);
                    network.registerMessage(0, SearchPacket.class, SearchPacket::toBytes, SearchPacket::new, SearchPacket::handle);
                }
            }
            """
        )
        val packet = writeJava(
            "example/net/SearchPacket.java",
            """
            package example.net;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.server.level.ServerPlayer;
            import net.neoforged.neoforge.network.handling.IPayloadContext;
            public class SearchPacket {
                public SearchPacket() {}
                public SearchPacket(FriendlyByteBuf buf) {}
                public void write(FriendlyByteBuf buf) {}
                public void handle(IPayloadContext ctx) {
                    ctx.enqueueWork(() -> {
                        var pos = (ServerPlayer) ctx.player().blockPosition();
                        ((NetworkEvent.Context) ctx.get()).enqueueWork(() -> {
                            ServerPlayer sender = ((NetworkEvent.Context) ctx.get()).getSender();
                        });
                    });
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))

        val modNetwork = directory.resolve("src/main/java/example/net/ModNetwork.java")
        assertTrue(modNetwork.exists(), "ModNetwork.java should be generated")
        val modNetworkText = modNetwork.readText()
        assertTrue(modNetworkText.contains("event.registrar(example.CompassMod.MODID)"), modNetworkText)
        assertTrue(modNetworkText.contains("(payload, context) -> payload.handle(context)"), modNetworkText)

        val packetText = packet.readText()
        assertTrue(packetText.contains("implements CustomPacketPayload"), packetText)
        assertTrue(packetText.contains("packet.write(buf)"), packetText)
        assertTrue(packetText.contains("((ServerPlayer) ctx.player()).blockPosition()"), packetText)
        assertFalse(packetText.contains("NetworkEvent.Context"), packetText)

        val mainText = mainMod.readText()
        assertTrue(mainText.contains("ModNetwork::register"), mainText)
        assertFalse(mainText.contains("SimpleChannel"), mainText)
        assertFalse(mainText.contains("registerMessage"), mainText)
    }

    @Test
    fun `VanillaGuiOverlay maps BOSS_EVENT_PROGRESS and other 1-to-1 Forge layers to VanillaGuiLayers`() {
        val clientFile = writeJava(
            "example/ClientOverlay.java",
            """
            package example;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
            import net.neoforged.neoforge.client.gui.overlay.VanillaGuiOverlay;
            @EventBusSubscriber(modid = "example")
            public class ClientOverlay {
                @SubscribeEvent
                public static void registerOverlay(RegisterGuiLayersEvent event) {
                    event.registerAbove(VanillaGuiOverlay.BOSS_EVENT_PROGRESS.id(), "hud_boss", (gui, g, pt, w, h) -> {});
                    event.registerBelow(VanillaGuiOverlay.JUMP_BAR.id(), "hud_jump", (gui, g, pt, w, h) -> {});
                    event.registerAbove(VanillaGuiOverlay.POTION_ICONS.id(), "hud_fx", (gui, g, pt, w, h) -> {});
                }
            }
            """
        )

        val result = StructuralRefactorPass().apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val text = clientFile.readText()
        assertTrue(text.contains("VanillaGuiLayers.BOSS_OVERLAY"), text)
        assertTrue(text.contains("VanillaGuiLayers.JUMP_METER"), text)
        assertTrue(text.contains("VanillaGuiLayers.EFFECTS"), text)
        assertFalse(text.contains("VanillaGuiOverlay"), text)
    }
}
