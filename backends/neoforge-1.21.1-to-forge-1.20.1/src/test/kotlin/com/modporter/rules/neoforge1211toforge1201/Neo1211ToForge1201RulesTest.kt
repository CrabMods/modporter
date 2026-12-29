package com.modporter.rules.neoforge1211toforge1201

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PipelineResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Neo1211ToForge1201RulesTest {
    @TempDir lateinit var tempDir: Path

    private val route = MigrationRoute(
        id = "neoforge-1.21.1-to-forge-1.20.1",
        from = "neoforge@1.21.1",
        to = "forge@1.20.1",
        rulePacks = listOf("neoforge1211-forge1201"),
        validationProfile = "forge-1.20.1-backport-strict",
        status = RouteStatus.EXPERIMENTAL
    )

    private fun context() = MigrationContext(
        route,
        PlatformProfiles.get(PlatformCoordinate("neoforge", "1.21.1")),
        PlatformProfiles.get(PlatformCoordinate("forge", "1.20.1")),
        allowExperimental = true
    )

    private fun runPipeline(files: Map<String, String>): Pair<Path, PipelineResult> {
        val project = Files.createTempDirectory(tempDir, "hop2-")
        for ((rel, text) in files) {
            val path = project.resolve(rel)
            Files.createDirectories(path.parent)
            path.writeText(text)
        }
        val passes = Neo1211ToForge1201RulePackProvider().create(context(), PipelineOptions(offline = true))
        val result = Pipeline(passes, dryRun = false, migrationContext = context()).run(project)
        return project to result
    }

    @Test
    fun `provider rejects wrong endpoints`() {
        val wrong = route.copy(id = "bad", from = "neoforge@26.1.2", to = "forge@1.20.1")
        val ctx = MigrationContext(
            wrong,
            PlatformProfiles.get(PlatformCoordinate("neoforge", "26.1.2")),
            PlatformProfiles.get(PlatformCoordinate("forge", "1.20.1")),
            allowExperimental = true
        )
        assertFailsWith<IllegalArgumentException> {
            Neo1211ToForge1201RulePackProvider().create(ctx, PipelineOptions(offline = true))
        }
    }

    @Test
    fun `end to end project migrates build metadata pack resources recipes and mod entry`() {
        val (project, res) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=examplemod\nmod_version=1.0.0\nmod_group_id=com.example.examplemod\n",
                "settings.gradle" to "rootProject.name = 'examplemod'\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                    neoForge { version = project.neo_version }
                """.trimIndent(),
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[mods]]
                    modId="examplemod"
                    version="1.0.0"
                    [[dependencies.examplemod]]
                    modId="neoforge"
                    type="required"
                    versionRange="[21.1,)"
                    [[dependencies.examplemod]]
                    modId="minecraft"
                    type="required"
                    versionRange="[1.21.1]"
                """.trimIndent(),
                "src/main/resources/pack.mcmeta" to """{"pack":{"description":"ex","pack_format":34,"supported_formats":{"min_inclusive":34,"max_inclusive":48}}}""",
                "src/main/resources/data/examplemod/recipe/r.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"id":"minecraft:torch","count":1}}""",
                "src/main/java/com/example/ExMod.java" to """
                    package com.example;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.common.extensions.IItemExtension;
                    import net.neoforged.neoforge.event.server.ServerStartingEvent;
                    @Mod("examplemod")
                    public class ExMod implements IItemExtension {
                        public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("examplemod", "x");
                        public ExMod(IEventBus bus) {
                            NeoForge.EVENT_BUS.addListener(this::onStart);
                        }
                        private void onStart(ServerStartingEvent e) {}
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("net.minecraftforge.gradle" in project.resolve("build.gradle").readText())
        assertTrue("minecraft_version=1.20.1" in project.resolve("gradle.properties").readText())
        assertTrue("forge_version=47.4.0" in project.resolve("gradle.properties").readText())
        assertFalse(Files.exists(project.resolve("src/main/resources/META-INF/neoforge.mods.toml")))
        val modsToml = project.resolve("src/main/resources/META-INF/mods.toml").readText()
        assertTrue("modId=\"forge\"" in modsToml && "mandatory=true" in modsToml && "[47,)" in modsToml, modsToml)
        assertTrue("\"pack_format\": 15" in project.resolve("src/main/resources/pack.mcmeta").readText())
        val recipe = project.resolve("src/main/resources/data/examplemod/recipes/r.json").readText()
        assertTrue("\"item\": \"minecraft:torch\"" in recipe, recipe)
        val java = project.resolve("src/main/java/com/example/ExMod.java").readText()
        assertTrue("IForgeItem" in java && "IItemExtension" !in java, java)
        assertTrue("MinecraftForge.EVENT_BUS" in java, java)
        assertTrue("new ResourceLocation(\"examplemod\", \"x\")" in java, java)
        assertTrue("FMLJavaModLoadingContext.get().getModEventBus()" in java, java)
    }

    @Test
    fun `rejects custom DataComponentType unproven DataComponents CustomPacketPayload and mixed event bus`() {
        val (_, dc) = runPipeline(
            mapOf(
                "src/main/java/com/example/Dc.java" to """
                    package com.example;
                    import net.minecraft.core.component.DataComponentType;
                    public class Dc { public DataComponentType<String> t; }
                """.trimIndent()
            )
        )
        assertTrue(dc.totalErrors > 0, "Custom DataComponentType must be rejected")

        val (_, toolDc) = runPipeline(
            mapOf(
                "src/main/java/com/example/ToolDc.java" to """
                    package com.example;
                    import net.minecraft.core.component.DataComponents;
                    public class ToolDc { public Object x = DataComponents.TOOL; }
                """.trimIndent()
            )
        )
        assertTrue(toolDc.totalErrors > 0, "Unproven DataComponents.TOOL must be rejected")

        val (_, payload) = runPipeline(
            mapOf(
                "src/main/java/com/example/Net.java" to """
                    package com.example;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    public interface Net extends CustomPacketPayload {}
                """.trimIndent()
            )
        )
        assertTrue(payload.totalErrors > 0, "CustomPacketPayload must be rejected")

        val (_, mixedBus) = runPipeline(
            mapOf(
                "src/main/java/com/example/Mixed.java" to """
                    package com.example;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
                    import net.neoforged.neoforge.event.server.ServerStartingEvent;
                    @EventBusSubscriber(modid = "x")
                    public class Mixed {
                        @SubscribeEvent public static void a(FMLCommonSetupEvent e) {}
                        @SubscribeEvent public static void b(ServerStartingEvent e) {}
                    }
                """.trimIndent()
            )
        )
        assertTrue(mixedBus.totalErrors > 0, "Mixed MOD/FORGE EventBusSubscriber must be rejected")

        val (_, compRecipe) = runPipeline(
            mapOf(
                "src/main/resources/data/x/recipe/c.json" to """{"type":"minecraft:crafting_shapeless","ingredients":[],"result":{"id":"minecraft:stick","components":{"minecraft:custom_name":"\"hi\""}}}"""
            )
        )
        assertTrue(compRecipe.totalErrors > 0, "Recipe result with components must be rejected")
    }

    @Test
    fun `mod dist guard advancement earn event deferred items proven data components and generic build blocks`() {
        val (project, res) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=sample\nmod_version=1.0.0\nmod_group_id=org.acme.sample\n",
                "settings.gradle" to "rootProject.name = 'sample'\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    java.toolchain.languageVersion = JavaLanguageVersion.of(21)
                    neoForge { version = project.neo_version }
                    sourceSets {
                        customCheck {
                            compileClasspath += sourceSets.main.output
                        }
                    }
                    tasks.register('runCustomCheck', JavaExec) {
                        mainClass = 'org.acme.CustomCheck'
                    }
                    tasks.named('check') { dependsOn tasks.named('runCustomCheck') }
                """.trimIndent(),
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[mods]]
                    modId="sample"
                    version="1.0.0"
                    [[dependencies.sample]]
                    modId="neoforge"
                    type="required"
                    versionRange="[21.1,)"
                    [[dependencies.sample]]
                    modId="minecraft"
                    type="required"
                    versionRange="[1.21.1]"
                """.trimIndent(),
                "src/main/java/org/acme/SampleMod.java" to """
                    package org.acme;
                    import net.minecraft.core.component.DataComponents;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.component.CustomData;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    @Mod(value = SampleMod.ID, dist = Dist.DEDICATED_SERVER)
                    public class SampleMod {
                        public static final String ID = "sample";
                        private final java.nio.file.Path cfgDir;
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ID);
                        public static final DeferredItem<Item> THING = null;
                        public SampleMod() { this.cfgDir = null; }
                        public void onAdv(AdvancementEvent.AdvancementEarnEvent event) {
                            var adv = event.getAdvancement();
                            String id = adv.id().toString();
                            var disp = adv.value().display();
                        }
                        public void onStack(ItemStack stack) {
                            stack.set(DataComponents.CUSTOM_NAME, Component.literal("ok"));
                            stack.remove(DataComponents.CUSTOM_NAME);
                            int d = stack.get(DataComponents.DAMAGE);
                            stack.set(DataComponents.DAMAGE, d + 1);
                            var tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val bg = project.resolve("build.gradle").readText()
        assertTrue("customCheck {" in bg && "org.acme.CustomCheck" in bg && "tasks.named('check')" in bg, bg)
        val java = project.resolve("src/main/java/org/acme/SampleMod.java").readText()
        assertTrue("@Mod(SampleMod.ID)" in java && "FMLEnvironment.dist != net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER" in java && "this.cfgDir = null;" in java, java)
        assertTrue("adv.getId()" in java && "Optional.ofNullable(adv.getDisplay())" in java, java)
        assertTrue("net.minecraft.advancements.Advancement adv = event.getAdvancement();" in java, java)
        val packMcmeta = project.resolve("src/main/resources/pack.mcmeta")
        assertTrue(Files.isRegularFile(packMcmeta), "Expected generated Forge 1.20.1 pack.mcmeta")
        assertTrue("\"pack_format\": 15" in packMcmeta.readText(), packMcmeta.readText())
        assertTrue("RegistryObject<Item>" in java && "ForgeRegistries.ITEMS" in java, java)
        assertTrue("setHoverName" in java && "resetHoverName()" in java && "getDamageValue()" in java && "setDamageValue" in java && "getOrCreateTag().copy()" in java, java)
    }

    @Test
    fun `lowers proven DataComponents TOOL and BLOCK_ENTITY_DATA hurtAndBreak appendHoverText and registerItem`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/MyTool.java" to """
                    package com.example;
                    import net.minecraft.core.component.DataComponents;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.tags.TagKey;
                    import net.minecraft.world.entity.EquipmentSlot;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.TooltipFlag;
                    import net.minecraft.world.item.component.CustomData;
                    import net.minecraft.world.item.component.Tool;
                    import net.minecraft.world.level.block.Block;
                    import java.util.List;
                    public class MyTool extends Item {
                        private static final TagKey<Block> TAG = null;
                        public MyTool(Properties p) {
                            super(p.durability(100).component(DataComponents.TOOL, createTool()));
                        }
                        private static Tool createTool() {
                            return new Tool(List.of(Tool.Rule.minesAndDrops(TAG, 5.0F)), 1.0F, 1);
                        }
                        @Override
                        public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tip, TooltipFlag flag) {
                            var lvl = ctx.level();
                            var beTag = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag();
                            stack.hurtAndBreak(1, (Player) null, EquipmentSlot.MAINHAND);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/MyItems.java" to """
                    package com.example;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    public class MyItems {
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("example");
                        public static final DeferredItem<Item> TOOL = ITEMS.registerItem("my_tool", MyTool::new);
                        public static final DeferredItem<Item> SIMPLE = ITEMS.registerSimpleItem("simple");
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val toolJava = project.resolve("src/main/java/com/example/MyTool.java").readText()
        assertFalse("DataComponents.TOOL" in toolJava, toolJava)
        assertFalse("createTool" in toolJava, toolJava)
        assertTrue("getDestroySpeed(" in toolJava && "isCorrectToolForDrops(" in toolJava && "mineBlock(" in toolJava, toolJava)
        assertTrue("BLOCK_ENTITY_TAG" in toolJava, toolJava)
        assertTrue("@javax.annotation.Nullable net.minecraft.world.level.Level ctx" in toolJava, toolJava)
        assertTrue("var lvl = ctx;" in toolJava, toolJava)
        assertTrue("broadcastBreakEvent(EquipmentSlot.MAINHAND)" in toolJava, toolJava)

        val itemsJava = project.resolve("src/main/java/com/example/MyItems.java").readText()
        assertTrue("ITEMS.register(\"my_tool\", () -> new MyTool(" in itemsJava, itemsJava)
        assertTrue("ITEMS.register(\"simple\", () -> new net.minecraft.world.item.Item(" in itemsJava, itemsJava)
    }

    @Test
    fun `lowers proven CustomPacketPayload and RegisterPayloadHandlersEvent to SimpleChannel and rejects configuration payloads`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/ExMod.java" to """
                    package com.example;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    @Mod("ex")
                    public class ExMod {
                        public ExMod(IEventBus bus) {
                            bus.addListener(ExNet::register);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/ExNet.java" to """
                    package com.example;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    import net.neoforged.neoforge.network.registration.PayloadRegistrar;
                    public class ExNet {
                        public static void register(RegisterPayloadHandlersEvent event) {
                            PayloadRegistrar registrar = event.registrar("ex").versioned("2");
                            registrar.playToServer(PingPacket.TYPE, PingPacket.STREAM_CODEC, PingPacket::handle);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/PingPacket.java" to """
                    package com.example;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.ByteBufCodecs;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public record PingPacket(int value) implements CustomPacketPayload {
                        public static final CustomPacketPayload.Type<PingPacket> TYPE =
                            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("ex", "ping"));
                        public static final StreamCodec<FriendlyByteBuf, PingPacket> STREAM_CODEC =
                            StreamCodec.composite(ByteBufCodecs.VAR_INT, PingPacket::value, PingPacket::new);
                        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        public static void handle(PingPacket msg, IPayloadContext ctx) {
                            ctx.enqueueWork(() -> { var p = ctx.player(); });
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val netJava = project.resolve("src/main/java/com/example/ExNet.java").readText()
        assertTrue("SimpleChannel CHANNEL" in netJava && "NetworkRegistry.newSimpleChannel" in netJava, netJava)
        assertTrue("PLAY_TO_SERVER" in netJava, netJava)
        val pktJava = project.resolve("src/main/java/com/example/PingPacket.java").readText()
        assertFalse("CustomPacketPayload" in pktJava, pktJava)
        assertTrue("public static void modporterEncode(PingPacket msg" in pktJava, pktJava)
        assertTrue("public static PingPacket modporterDecode(" in pktJava, pktJava)
        assertTrue("PingPacket::modporterEncode" in netJava && "PingPacket::modporterDecode" in netJava, netJava)
        assertTrue("ctx.getSender()" in pktJava && "setPacketHandled(true)" in pktJava, pktJava)

        // Configuration-phase payload registration must be rejected loudly.
        val (_, badCfg) = runPipeline(
            mapOf(
                "src/main/java/com/example/BadNet.java" to """
                    package com.example;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    public class BadNet {
                        public static void register(RegisterPayloadHandlersEvent event) {
                            event.registrar("ex").configurationToClient(null, null, null);
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badCfg.totalErrors > 0, "configurationToClient payload must be rejected")
    }

    @Test
    fun `surgical networking preserves nested payload record and sibling helper method with 1-arg registrar and wraps Netty handler`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/ExMod.java" to """
                    package com.example;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    @Mod("ex")
                    public class ExMod {
                        public ExMod(IEventBus bus) {}
                    }
                """.trimIndent(),
                "src/main/java/com/example/NestedNet.java" to """
                    package com.example;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.ByteBufCodecs;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    import net.neoforged.neoforge.network.registration.PayloadRegistrar;
                    @EventBusSubscriber(modid = "ex", bus = EventBusSubscriber.Bus.MOD)
                    public class NestedNet {
                        public record SyncPayload(String data) implements CustomPacketPayload {
                            public static final Type<SyncPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("ex", "sync"));
                            public static final StreamCodec<FriendlyByteBuf, SyncPayload> STREAM_CODEC =
                                StreamCodec.composite(ByteBufCodecs.STRING_UTF8, SyncPayload::data, SyncPayload::new);
                            @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        }
                        @SubscribeEvent
                        public static void registerPayloads(RegisterPayloadHandlersEvent event) {
                            PayloadRegistrar registrar = event.registrar("2");
                            registrar.playToClient(SyncPayload.TYPE, SyncPayload.STREAM_CODEC, NestedNet::handleSync);
                        }
                        private static void handleSync(SyncPayload msg, IPayloadContext ctx) {
                            var p = ctx.player();
                        }
                        public static String siblingHelper() {
                            return "kept";
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val out = project.resolve("src/main/java/com/example/NestedNet.java").readText()
        assertTrue("public static String siblingHelper()" in out, out)
        assertTrue("PROTOCOL_VERSION = \"2\"" in out, out)
        assertTrue("new ResourceLocation(\"ex\", \"main\")" in out, out)
        assertTrue("enqueueWork(() -> {" in out, out)
        assertTrue("Minecraft.getInstance().player" in out, out)
        assertFalse("ctx.getSender()" in out, out)
        assertTrue("public static void modporterEncode(SyncPayload msg" in out, out)
        assertTrue("public static SyncPayload modporterDecode(" in out, out)
        assertFalse("EventBusSubscriber" in out, out)
    }

    @Test
    fun `event bus table rejects ambiguous Block simple name and accepts qualified RegisterColorHandlersEvent Block`() {
        val (_, ambRes) = runPipeline(
            mapOf(
                "src/main/java/com/example/Amb.java" to """
                    package com.example;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    @EventBusSubscriber(modid = "x")
                    public class Amb {
                        @SubscribeEvent public static void onBlock(Block e) {}
                    }
                """.trimIndent()
            )
        )
        assertTrue(ambRes.totalErrors > 0, "Ambiguous simple name 'Block' must be rejected")

        val (project, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/example/Colors.java" to """
                    package com.example;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                    @EventBusSubscriber(modid = "x")
                    public class Colors {
                        @SubscribeEvent public static void onBlockColors(RegisterColorHandlersEvent.Block e) {}
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("Bus.MOD" in project.resolve("src/main/java/com/example/Colors.java").readText())
    }

    @Test
    fun `mixins metadata configures MixinGradle when mixin JSON exists and rejects when missing`() {
        val (project, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=mx\nmod_version=1.0.0\nmod_group_id=com.example.mx\n",
                "settings.gradle" to "rootProject.name = 'mx'\n",
                "build.gradle" to "plugins {\n    id 'java-library'\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n",
                "src/main/resources/mx.mixins.json" to """{"required":true,"package":"com.example.mixin","mixins":[]}""",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[mods]]
                    modId="mx"
                    version="1.0.0"
                    [[mixins]]
                    config="mx.mixins.json"
                    [[dependencies.mx]]
                    modId="neoforge"
                    type="required"
                    versionRange="[21.1,)"
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertFalse("[[mixins]]" in project.resolve("src/main/resources/META-INF/mods.toml").readText())
        val bg = project.resolve("build.gradle").readText()
        assertTrue("org.spongepowered.mixin" in bg && "MixinConfigs" in bg && "mx.mixins.json" in bg, bg)
        assertTrue("repo.spongepowered.org" in project.resolve("settings.gradle").readText())

        val (_, badRes) = runPipeline(
            mapOf(
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[mods]]
                    modId="mx"
                    version="1.0.0"
                    [[mixins]]
                    config="missing.mixins.json"
                """.trimIndent()
            )
        )
        assertTrue(badRes.totalErrors > 0, "Missing mixin JSON must be rejected")
    }

    @Test
    fun `rewrites nested BlockEvent BreakEvent import, hurtAndBreak getSlotForHand, and appendHoverText registries`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/NestedAndHover.java" to """
                    package com.example;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.TooltipFlag;
                    import net.neoforged.neoforge.event.level.BlockEvent.BreakEvent;
                    import java.util.List;
                    public class NestedAndHover extends Item {
                        public NestedAndHover(Properties p) { super(p); }
                        public void onBreak(BreakEvent e, ItemStack stack, Player player, InteractionHand hand) {
                            stack.hurtAndBreak(1, player, LivingEntity.getSlotForHand(hand));
                        }
                        @Override
                        public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tip, TooltipFlag flag) {
                            if (ctx.registries() != null) {
                                var reg = ctx.registries();
                            }
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val out = project.resolve("src/main/java/com/example/NestedAndHover.java").readText()
        assertTrue("import net.minecraftforge.event.level.BlockEvent.BreakEvent;" in out, out)
        assertFalse("net.neoforged.neoforge.event.level.BlockEvent.BreakEvent" in out, out)
        assertTrue("broadcastBreakEvent(hand)" in out, out)
        assertFalse("getSlotForHand" in out, out)
        assertTrue("(ctx != null ? ctx.registryAccess() : null)" in out, out)
    }

    @Test
    fun `synthesizes modporterEncode and modporterDecode for StreamCodec of lambdas, method refs, and anonymous StreamCodec`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/ExNet2.java" to """
                    package com.example;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    import net.neoforged.neoforge.network.registration.PayloadRegistrar;
                    public class ExNet2 {
                        public static void register(RegisterPayloadHandlersEvent event) {
                            PayloadRegistrar r = event.registrar("ex").versioned("1");
                            r.playToClient(LambdaPkt.TYPE, LambdaPkt.STREAM_CODEC, LambdaPkt::handle);
                            r.playToClient(RefPkt.TYPE, RefPkt.STREAM_CODEC, RefPkt::handle);
                            r.playToClient(AnonPkt.TYPE, AnonPkt.STREAM_CODEC, AnonPkt::handle);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/LambdaPkt.java" to """
                    package com.example;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public record LambdaPkt(boolean ok) implements CustomPacketPayload {
                        public static final Type<LambdaPkt> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("ex", "lambda"));
                        public static final StreamCodec<FriendlyByteBuf, LambdaPkt> STREAM_CODEC = StreamCodec.of(
                            (buf, msg) -> buf.writeBoolean(msg.ok),
                            buf -> new LambdaPkt(buf.readBoolean())
                        );
                        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        public static void handle(LambdaPkt p, IPayloadContext c) { c.enqueueWork(() -> {}); }
                    }
                """.trimIndent(),
                "src/main/java/com/example/RefPkt.java" to """
                    package com.example;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public record RefPkt(int n) implements CustomPacketPayload {
                        public static final Type<RefPkt> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("ex", "ref"));
                        public static final StreamCodec<FriendlyByteBuf, RefPkt> STREAM_CODEC = StreamCodec.of(RefPkt::encode, RefPkt::decode);
                        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        private static void encode(FriendlyByteBuf buf, RefPkt pkt) { buf.writeVarInt(pkt.n); }
                        private static RefPkt decode(FriendlyByteBuf buf) { return new RefPkt(buf.readVarInt()); }
                        public static void handle(RefPkt p, IPayloadContext c) { c.enqueueWork(() -> {}); }
                    }
                """.trimIndent(),
                "src/main/java/com/example/AnonPkt.java" to """
                    package com.example;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public record AnonPkt(long v) implements CustomPacketPayload {
                        public static final Type<AnonPkt> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("ex", "anon"));
                        public static final StreamCodec<FriendlyByteBuf, AnonPkt> STREAM_CODEC = new StreamCodec<>() {
                            @Override public AnonPkt decode(FriendlyByteBuf b) { return new AnonPkt(b.readLong()); }
                            @Override public void encode(FriendlyByteBuf b, AnonPkt p) { b.writeLong(p.v); }
                        };
                        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        public static void handle(AnonPkt p, IPayloadContext c) { c.enqueueWork(() -> {}); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val lam = project.resolve("src/main/java/com/example/LambdaPkt.java").readText()
        assertTrue("modporterEncode(LambdaPkt msg, FriendlyByteBuf buf)" in lam, lam)
        assertTrue("buf.writeBoolean(msg.ok);" in lam && "return new LambdaPkt(buf.readBoolean());" in lam, lam)
        val ref = project.resolve("src/main/java/com/example/RefPkt.java").readText()
        assertTrue("RefPkt.encode(buf, msg);" in ref && "return RefPkt.decode(buf);" in ref, ref)
        val anon = project.resolve("src/main/java/com/example/AnonPkt.java").readText()
        assertTrue("modporterEncode(AnonPkt p, FriendlyByteBuf b)" in anon, anon)
        assertTrue("modporterDecode(FriendlyByteBuf b)" in anon, anon)
        val net = project.resolve("src/main/java/com/example/ExNet2.java").readText()
        assertTrue("LambdaPkt::modporterEncode" in net && "RefPkt::modporterEncode" in net && "AnonPkt::modporterEncode" in net, net)
    }

    @Test
    fun `expands mod_id placeholder in mixins metadata and rejects unexpanded placeholder`() {
        val (project, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=exmod\nmod_version=1.0.0\nauthor=org.acme\nmodid=exmod\n",
                "settings.gradle" to "rootProject.name = 'exmod'\n",
                "build.gradle" to "plugins {\n    id 'java-library'\n    id 'net.neoforged.moddev' version '2.0.140'\n}\ngroup = '${'$'}{author}.${'$'}{modid}'\n",
                "src/main/resources/exmod.mixins.json" to """{"required":true,"package":"com.example.mixin","mixins":[]}""",
                "src/main/templates/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[mods]]
                    modId="${'$'}{mod_id}"
                    version="1.0.0"
                    [[mixins]]
                    config="${'$'}{mod_id}.mixins.json"
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val bg = project.resolve("build.gradle").readText()
        assertTrue("exmod.mixins.json" in bg, bg)
        assertTrue("group = 'org.acme.exmod'" in bg, bg)
        assertFalse("\${author}" in bg, bg)
        assertTrue("https://maven.minecraftforge.net/" in bg, bg)

        val (_, badRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\n",
                "src/main/resources/META-INF/neoforge.mods.toml" to """
                    modLoader="javafml"
                    loaderVersion="[4,)"
                    license="MIT"
                    [[mixins]]
                    config="${'$'}{unknown_id}.mixins.json"
                """.trimIndent()
            )
        )
        assertTrue(badRes.totalErrors > 0, "Unexpanded mixin placeholder must be rejected")
    }

    @Test
    fun `drops DeferredHolder registry type arg, deduplicates RegistryObject imports, unwraps stack is DeferredItem, and wraps getHolder ResourceLocation`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/ModReg.java" to """
                    package com.example;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.tags.TagKey;
                    import net.minecraft.world.item.CreativeModeTab;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.neoforged.neoforge.registries.DeferredHolder;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    public class ModReg {
                        public static final DeferredItem<Item> MY_ITEM = null;
                        public static final DeferredHolder<CreativeModeTab, CreativeModeTab> MY_TAB = null;
                        public static final TagKey<Item> MY_TAG = null;
                        public static boolean check(ItemStack stack) {
                            return stack.is(MY_ITEM) && stack.is(ModReg.MY_ITEM) && stack.is(MY_TAG);
                        }
                        public static Object holder() {
                            return BuiltInRegistries.BLOCK.getHolder(ResourceLocation.fromNamespaceAndPath("a", "b"));
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val out = project.resolve("src/main/java/com/example/ModReg.java").readText()
        assertTrue("RegistryObject<CreativeModeTab> MY_TAB" in out, out)
        assertFalse("RegistryObject<CreativeModeTab, CreativeModeTab>" in out, out)
        assertEquals(
            1,
            Regex("""(?m)^import net\.minecraftforge\.registries\.RegistryObject;$""").findAll(out).count(),
            out
        )
        assertTrue("stack.is(MY_ITEM.get())" in out, out)
        assertTrue("stack.is(ModReg.MY_ITEM.get())" in out, out)
        assertTrue("stack.is(MY_TAG)" in out, out)
        assertTrue("BuiltInRegistries.BLOCK.getHolder(net.minecraft.resources.ResourceKey.create(BuiltInRegistries.BLOCK.key(), new ResourceLocation(\"a\", \"b\")))" in out, out)
    }

    @Test
    fun `DataComponents TOOL emits unqualified BlockState when imported so 1_20_1 to 1_21_1 round-trip matches`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/MyTool.java" to """
                    package com.example;
                    import net.minecraft.core.component.DataComponents;
                    import net.minecraft.tags.BlockTags;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.component.Tool;
                    import net.minecraft.world.level.block.state.BlockState;
                    import java.util.List;
                    public class MyTool extends Item {
                        public MyTool(Properties p) {
                            super(p.component(DataComponents.TOOL, new Tool(List.of(Tool.Rule.minesAndDrops(BlockTags.MINEABLE_WITH_PICKAXE, 6.0F)), 1.0F, 1)));
                        }
                        public boolean check(BlockState s) { return s != null; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val out = project.resolve("src/main/java/com/example/MyTool.java").readText()
        assertTrue("public boolean isCorrectToolForDrops(BlockState state)" in out, out)
        assertTrue("public float getDestroySpeed(net.minecraft.world.item.ItemStack stack, BlockState state)" in out, out)
        assertFalse("isCorrectToolForDrops(net.minecraft.world.level.block.state.BlockState state)" in out, out)
    }

    @Test
    fun `unused ModContainer omits ModLoadingContext local, top-level def preserved, and simple API rewrites apply`() {
        val (project, res) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=ex2\nmod_version=1.0.0\nmod_group_id=com.example.ex2\n",
                "settings.gradle" to "rootProject.name = 'ex2'\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    def customInputs = ['a', 'b']
                    tasks.register('myCheck') {
                        inputs.property('items', customInputs)
                    }
                """.trimIndent(),
                "src/main/java/com/example/Ex2Mod.java" to """
                    package com.example;
                    import net.minecraft.core.dispenser.BlockSource;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.pathfinder.PathType;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.client.event.InputEvent;
                    @Mod("ex2")
                    public class Ex2Mod {
                        public Ex2Mod(IEventBus modBus, ModContainer ignored) {}
                        public boolean same(ItemStack a, ItemStack b) { return ItemStack.isSameItemSameComponents(a, b); }
                        public double scroll(InputEvent.MouseScrollingEvent e) { return e.getScrollDeltaY(); }
                        public PathType pt() { return PathType.WATER; }
                        public BlockSource bs(BlockSource s) { return s; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val bg = project.resolve("build.gradle").readText()
        assertTrue("def customInputs = ['a', 'b']" in bg && "tasks.register('myCheck')" in bg, bg)
        val out = project.resolve("src/main/java/com/example/Ex2Mod.java").readText()
        assertFalse("net.minecraftforge.fml.ModLoadingContext" in out, out)
        assertFalse("ModLoadingContext ignored" in out, out)
        assertTrue("ItemStack.isSameItemSameTags(a, b)" in out, out)
        assertTrue("e.getScrollDelta()" in out, out)
        assertTrue("import net.minecraft.world.level.pathfinder.BlockPathTypes;" in out, out)
        assertTrue("import net.minecraft.core.BlockSource;" in out, out)
    }

    @Test
    fun `rewrites Capabilities getCapability, RenderHighlightEvent partialTick, Player registryAccess, and ItemStack NBT save load`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/CapAndNbt.java" to """
                    package com.example;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Level;
                    import net.neoforged.neoforge.capabilities.Capabilities;
                    import net.neoforged.neoforge.client.event.RenderHighlightEvent;
                    public class CapAndNbt {
                        public Object cap(ItemStack stack) { return stack.getCapability(Capabilities.ItemHandler.ITEM); }
                        public boolean capChained(ItemStack stack) { return stack.getCapability(Capabilities.ItemHandler.ITEM).isPresent(); }
                        public float partial(RenderHighlightEvent.Block event) { return event.getDeltaTracker().getGameTimeDeltaPartialTick(false); }
                        public Object reg(Player player, Level level) { return player.registryAccess() != null ? level.registryAccess() : null; }
                        public ItemStack load(HolderLookup.Provider registries, CompoundTag tag) { return ItemStack.parseOptional(registries, tag); }
                        public void save(ItemStack stack, HolderLookup.Provider registries, CompoundTag tag) { stack.save(registries, tag); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val out = project.resolve("src/main/java/com/example/CapAndNbt.java").readText()
        assertTrue("stack.getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER).orElse(null)" in out, out)
        assertTrue("stack.getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER).isPresent()" in out, out)
        assertTrue("event.getPartialTick()" in out, out)
        assertTrue("player.level().registryAccess()" in out, out)
        assertTrue("level.registryAccess()" in out && "level.level().registryAccess()" !in out, out)
        assertTrue("ItemStack.of(tag)" in out, out)
        assertTrue("stack.save(tag)" in out, out)

        val (extCap, extRes) = runPipeline(
            mapOf(
                "src/main/java/com/example/ExtCap.java" to """
                    package com.example;
                    import net.minecraft.world.item.ItemStack;
                    public class ExtCap {
                        public Object cap(ItemStack stack, Object c) { return stack.getCapability(c); }
                        public Object nonStack(String other, Object c) { return other; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, extRes.totalErrors, extRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val extOut = extCap.resolve("src/main/java/com/example/ExtCap.java").readText()
        assertTrue("stack.getCapability(c).orElse(null)" in extOut, extOut)
    }

    @Test
    fun `rewrites CustomRecipe CraftingInput, RecipeProvider RecipeOutput SpecialRecipeBuilder helper, defineSynchedData, and split TickEvents`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/main/java/com/example/MyRecipe.java" to """
                    package com.example;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.crafting.CraftingBookCategory;
                    import net.minecraft.world.item.crafting.CraftingInput;
                    import net.minecraft.world.item.crafting.CustomRecipe;
                    import net.minecraft.world.item.crafting.RecipeSerializer;
                    import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
                    import net.minecraft.world.level.Level;
                    public class MyRecipe extends CustomRecipe {
                        public static final SimpleCraftingRecipeSerializer<MyRecipe> SERIALIZER = new SimpleCraftingRecipeSerializer<>(MyRecipe::new);
                        public MyRecipe(CraftingBookCategory category) { super(category); }
                        @Override public boolean matches(CraftingInput inv, Level level) { return inv.size() > 0; }
                        @Override public ItemStack assemble(CraftingInput inv, HolderLookup.Provider access) { return ItemStack.EMPTY; }
                        @Override public boolean canCraftInDimensions(int w, int h) { return true; }
                        @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
                    }
                """.trimIndent(),
                "src/main/java/com/example/MyRecipes.java" to """
                    package com.example;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.data.PackOutput;
                    import net.minecraft.data.recipes.RecipeOutput;
                    import net.minecraft.data.recipes.RecipeProvider;
                    import net.minecraft.data.recipes.SpecialRecipeBuilder;
                    import net.minecraft.world.item.crafting.CraftingBookCategory;
                    import net.minecraft.world.item.crafting.Recipe;
                    import java.util.concurrent.CompletableFuture;
                    import java.util.function.Function;
                    public class MyRecipes extends RecipeProvider {
                        public MyRecipes(PackOutput out, CompletableFuture<HolderLookup.Provider> lookup) { super(out, lookup); }
                        @Override protected void buildRecipes(RecipeOutput out) { specialRecipe(out, MyRecipe::new, "x"); }
                        private void specialRecipe(RecipeOutput out, Function<CraftingBookCategory, Recipe<?>> f, String id) {
                            SpecialRecipeBuilder.special(f).save(out, id);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/example/TickAndEntity.java" to """
                    package com.example;
                    import net.minecraft.network.syncher.SynchedEntityData;
                    import net.minecraft.world.level.chunk.status.ChunkStatus;
                    import net.minecraft.client.gui.screens.options.OptionsScreen;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.client.event.ClientTickEvent;
                    import net.neoforged.neoforge.event.tick.LevelTickEvent;
                    public class TickAndEntity {
                        protected void defineSynchedData(SynchedEntityData.Builder builder) {
                            builder.define(null, 0);
                        }
                        @SubscribeEvent public static void onClient(ClientTickEvent.Post e) {}
                        @SubscribeEvent public static void onLevel(LevelTickEvent.Post e) { var l = e.getLevel(); }
                        public Object refs(OptionsScreen o) { return ChunkStatus.FULL; }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val rec = project.resolve("src/main/java/com/example/MyRecipe.java").readText()
        assertTrue("CraftingContainer" in rec && "inv.getContainerSize()" in rec, rec)
        assertTrue("ResourceLocation modporterRecipeId, CraftingBookCategory category" in rec, rec)
        assertTrue("super(modporterRecipeId, category);" in rec, rec)
        assertTrue("net.minecraft.core.RegistryAccess access" in rec, rec)
        val gen = project.resolve("src/main/java/com/example/MyRecipes.java").readText()
        assertTrue("super(out);" in gen, gen)
        assertTrue("Consumer<net.minecraft.data.recipes.FinishedRecipe>" in gen, gen)
        assertTrue("com.example.MyRecipe.SERIALIZER" in gen, gen)
        assertTrue("RecipeSerializer<? extends net.minecraft.world.item.crafting.CraftingRecipe>" in gen, gen)
        val te = project.resolve("src/main/java/com/example/TickAndEntity.java").readText()
        assertTrue("protected void defineSynchedData()" in te && "this.entityData.define(null, 0);" in te, te)
        assertTrue("net.minecraftforge.event.TickEvent.ClientTickEvent e" in te && "Phase.END" in te, te)
        assertTrue("net.minecraftforge.event.TickEvent.LevelTickEvent e" in te && "e.level" in te, te)
        assertTrue("import net.minecraft.world.level.chunk.ChunkStatus;" in te, te)
        assertTrue("import net.minecraft.client.gui.screens.OptionsScreen;" in te, te)
    }

    @Test
    fun `reverse-deps emits fg_deobf JEI and Botania only when declared in source build_gradle`() {
        val (withDeps, res1) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=cw\nmod_version=1.0.0\nmod_group_id=com.example.cw\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    dependencies {
                        compileOnly "mezz.jei:jei-1.21.1-common-api:19.21.2.313"
                        compileOnly "vazkii.botania:botania-neoforge-1.21.1:452-SNAPSHOT"
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res1.totalErrors, res1.passResults.flatMap { it.errors }.joinToString("\n"))
        val bg1 = withDeps.resolve("build.gradle").readText()
        assertTrue("https://maven.blamejared.com" in bg1, bg1)
        assertTrue("fg.deobf(\"mezz.jei:jei-1.20.1-common-api:15.2.0.22\")" in bg1, bg1)
        assertTrue("fg.deobf(\"mezz.jei:jei-1.20.1-forge-api:15.2.0.22\")" in bg1, bg1)
        assertTrue("fg.deobf(\"vazkii.botania:Botania:1.20.1-441-FORGE-SNAPSHOT:api\")" in bg1, bg1)

        val (noDeps, res2) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=plain\nmod_version=1.0.0\nmod_group_id=com.example.plain\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    dependencies {
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, res2.totalErrors, res2.passResults.flatMap { it.errors }.joinToString("\n"))
        val bg2 = noDeps.resolve("build.gradle").readText()
        assertFalse("blamejared" in bg2 || "jei-1.20.1" in bg2 || "Botania" in bg2, bg2)
    }

    @Test
    fun `converts 1_21_1 advancement ItemPredicate items and c convention tags to Forge 1_20_1 format`() {
        val (project, res) = runPipeline(
            mapOf(
                "src/generated/resources/data/mod/advancement/recipes/tools/wand.json" to """
                    {
                      "criteria": {
                        "has_iron": {"trigger": "minecraft:inventory_changed", "conditions": {"items": [{"items": "#c:ingots/iron"}]}},
                        "has_stick": {"trigger": "minecraft:inventory_changed", "conditions": {"items": [{"items": "minecraft:stick"}]}},
                        "has_planks": {"trigger": "minecraft:inventory_changed", "conditions": {"items": [{"items": "#minecraft:planks"}]}},
                        "already_arr": {"trigger": "minecraft:inventory_changed", "conditions": {"items": [{"items": ["minecraft:diamond"]}]}}
                      }
                    }
                """.trimIndent(),
                "src/generated/resources/data/mod/recipe/glass.json" to """
                    {"type": "minecraft:crafting_shapeless", "ingredients": [{"tag": "c:glass_blocks/colorless"}], "result": {"id": "minecraft:glass", "count": 1}}
                """.trimIndent()
            )
        )
        assertEquals(0, res.totalErrors, res.passResults.flatMap { it.errors }.joinToString("\n"))
        val adv = project.resolve("src/generated/resources/data/mod/advancements/recipes/tools/wand.json").readText()
        val advCompact = adv.replace(Regex("\\s+"), "")
        assertTrue("\"tag\":\"forge:ingots/iron\"" in advCompact, adv)
        assertTrue("\"items\":[\"minecraft:stick\"]" in advCompact, adv)
        assertTrue("\"tag\":\"minecraft:planks\"" in advCompact, adv)
        assertTrue("\"items\":[\"minecraft:diamond\"]" in advCompact, adv)
        assertFalse("\"#c:" in adv, adv)
        val rec = project.resolve("src/generated/resources/data/mod/recipes/glass.json").readText()
        assertTrue("\"tag\": \"forge:glass/colorless\"" in rec, rec)
        assertTrue("\"item\": \"minecraft:glass\"" in rec, rec)
    }

    @Test
    fun `ModContainer ctor typing and IConfigScreenFactory positive and negative`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/AcmeMod.java" to """
                    package com.acme;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    @Mod("acme")
                    public class AcmeMod {
                        public AcmeMod(IEventBus bus, ModContainer container) {
                            container.registerConfig(ModConfig.Type.COMMON, null);
                            CfgAccess.register(container);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/CfgAccess.java" to """
                    package com.acme;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
                    public final class CfgAccess {
                        public static void register(ModContainer container) {
                            container.registerExtensionPoint(IConfigScreenFactory.class, (c, parent) -> parent);
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val modOut = okProj.resolve("src/main/java/com/acme/AcmeMod.java").readText()
        assertTrue("ModContainer container = ModLoadingContext.get().getActiveContainer();" in modOut, modOut)
        assertTrue("ModLoadingContext.get().registerConfig(" in modOut, modOut)
        val cfgOut = okProj.resolve("src/main/java/com/acme/CfgAccess.java").readText()
        assertTrue("ConfigScreenHandler.ConfigScreenFactory.class" in cfgOut, cfgOut)
        assertTrue("() -> new net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory((c, parent) -> parent)" in cfgOut, cfgOut)
        assertFalse("IConfigScreenFactory" in cfgOut, cfgOut)

        val (_, badRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadCfg.java" to """
                    package com.acme;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
                    public final class BadCfg {
                        public static void register(ModContainer container) {
                            container.registerExtensionPoint(IConfigScreenFactory.class, (c, parent) -> {
                                System.out.println(c.getModId());
                                return parent;
                            });
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badRes.totalErrors > 0, "Expected refusal when IConfigScreenFactory lambda uses ModContainer param")
    }

    @Test
    fun `AdvancementHolder positive and direct construction refusal`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/Adv.java" to """
                    package com.acme;
                    import net.minecraft.advancements.AdvancementHolder;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.level.ServerPlayer;
                    public final class Adv {
                        public static ResourceLocation award(ServerPlayer player, MinecraftServer server, ResourceLocation id) {
                            AdvancementHolder adv = server.getAdvancements().get(id);
                            if (adv != null) player.getAdvancements().award(adv, "done");
                            return adv != null ? adv.id() : null;
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val out = okProj.resolve("src/main/java/com/acme/Adv.java").readText()
        assertTrue("import net.minecraft.advancements.Advancement;" in out, out)
        assertTrue("server.getAdvancements().getAdvancement(id)" in out, out)
        assertTrue("adv.getId()" in out, out)
        assertFalse("AdvancementHolder" in out, out)

        val (_, badRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadAdv.java" to """
                    package com.acme;
                    import net.minecraft.advancements.AdvancementHolder;
                    public final class BadAdv {
                        public static Object mk() { return new AdvancementHolder(null, null); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badRes.totalErrors > 0, "Expected refusal on direct AdvancementHolder construction")
    }

    @Test
    fun `RegisterGuiLayersEvent VanillaGuiLayers LayeredDraw and DeltaTracker positive and negative`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/HudEvents.java" to """
                    package com.acme;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.EventBusSubscriber;
                    import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
                    import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
                    @EventBusSubscriber
                    public final class HudEvents {
                        @SubscribeEvent
                        public static void reg(RegisterGuiLayersEvent event) {
                            event.registerAbove(VanillaGuiLayers.HOTBAR, ResourceLocation.fromNamespaceAndPath("acme", "hud"), new HudLayer());
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/HudLayer.java" to """
                    package com.acme;
                    import net.minecraft.client.DeltaTracker;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.LayeredDraw;
                    public class HudLayer implements LayeredDraw.Layer {
                        @Override
                        public void render(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {
                            float pt = deltaTracker.getGameTimeDeltaPartialTick(false);
                            if (pt < 0) guiGraphics.flush();
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val evOut = okProj.resolve("src/main/java/com/acme/HudEvents.java").readText()
        assertTrue("RegisterGuiOverlaysEvent" in evOut, evOut)
        assertTrue("VanillaGuiOverlay.HOTBAR.id()" in evOut, evOut)
        assertTrue(".getPath()" in evOut, evOut)
        assertTrue("Bus.MOD" in evOut, evOut)
        val layerOut = okProj.resolve("src/main/java/com/acme/HudLayer.java").readText()
        assertTrue("implements net.minecraftforge.client.gui.overlay.IGuiOverlay" in layerOut, layerOut)
        assertTrue("ForgeGui modporterGui, GuiGraphics guiGraphics, float modporterPartialTick, int modporterScreenWidth, int modporterScreenHeight" in layerOut, layerOut)
        assertTrue("float pt = modporterPartialTick;" in layerOut, layerOut)

        val (_, badLayerRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadHud.java" to """
                    package com.acme;
                    import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
                    import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
                    public final class BadHud {
                        public static void reg(RegisterGuiLayersEvent e) {
                            e.registerAbove(VanillaGuiLayers.NONEXISTENT_LAYER, "x", null);
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badLayerRes.totalErrors > 0, "Expected refusal on unverified VanillaGuiLayers constant")
    }

    @Test
    fun `SavedData Factory and HolderLookup save load positive and negative`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/MyData.java" to """
                    package com.acme;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.world.level.saveddata.SavedData;
                    public class MyData extends SavedData {
                        public static MyData load(CompoundTag tag, HolderLookup.Provider p) { return new MyData(); }
                        @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider p) { return tag; }
                        public static Factory<MyData> factory() { return new Factory<>(MyData::new, MyData::load); }
                        public static MyData get(ServerLevel level) {
                            return level.getDataStorage().computeIfAbsent(factory(), "acme_data");
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/InlineData.java" to """
                    package com.acme;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.world.level.saveddata.SavedData;
                    public class InlineData extends SavedData {
                        public static InlineData load(CompoundTag tag, HolderLookup.Provider p) { return new InlineData(); }
                        @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider p) { return tag; }
                        public static InlineData get(ServerLevel level) {
                            return level.getDataStorage().computeIfAbsent(new Factory<>(InlineData::new, InlineData::load), "inline_data");
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val myOut = okProj.resolve("src/main/java/com/acme/MyData.java").readText()
        assertTrue("public static MyData load(CompoundTag tag)" in myOut, myOut)
        assertTrue("public CompoundTag save(CompoundTag tag)" in myOut, myOut)
        assertTrue("computeIfAbsent(MyData::load, MyData::new, \"acme_data\")" in myOut, myOut)
        assertFalse("factory()" in myOut, myOut)
        val inOut = okProj.resolve("src/main/java/com/acme/InlineData.java").readText()
        assertTrue("computeIfAbsent(InlineData::load, InlineData::new, \"inline_data\")" in inOut, inOut)

        val (_, badRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadData.java" to """
                    package com.acme;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.level.saveddata.SavedData;
                    public class BadData extends SavedData {
                        @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider p) {
                            System.out.println(p);
                            return tag;
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badRes.totalErrors > 0, "Expected refusal when SavedData.save uses HolderLookup.Provider")
    }

    @Test
    fun `Model renderToBuffer and CommonListenerCookie and 1_21_1 1to1 rewrites`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/MyModel.java" to """
                    package com.acme;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import com.mojang.blaze3d.vertex.VertexConsumer;
                    import net.minecraft.client.model.EntityModel;
                    import net.minecraft.client.model.geom.ModelPart;
                    import net.minecraft.world.entity.Entity;
                    public class MyModel extends EntityModel<Entity> {
                        private ModelPart root;
                        @Override public void setupAnim(Entity e, float a, float b, float c, float d, float f) {}
                        @Override public void renderToBuffer(PoseStack ps, VertexConsumer vc, int light, int overlay, int color) {
                            root.render(ps, vc, light, overlay, color);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/MyRenderer.java" to """
                    package com.acme;
                    public class MyRenderer {
                        public void draw(MyModel m) { m.renderToBuffer(null, null, 0, 0, 0xFFFFFFFF); }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/PlayerHelper.java" to """
                    package com.acme;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.network.Connection;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.server.network.CommonListenerCookie;
                    public class PlayerHelper {
                        public ServerPlayer mk(net.minecraft.server.MinecraftServer s, net.minecraft.server.level.ServerLevel l, Connection c) {
                            CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(null, "t"), false);
                            ServerPlayer p = new ServerPlayer(s, l, cookie.gameProfile(), cookie.clientInformation());
                            s.getPlayerList().placeNewPlayer(c, p, cookie);
                            return p;
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/SmallApis.java" to """
                    package com.acme;
                    import net.minecraft.core.dispenser.BlockSource;
                    import net.minecraft.world.entity.ai.attributes.AttributeModifier;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    import net.neoforged.bus.api.Event;
                    import net.neoforged.bus.api.ICancellableEvent;
                    public class SmallApis extends Event implements ICancellableEvent {
                        public static Object props(net.minecraft.world.level.block.Block b) { return BlockBehaviour.Properties.ofFullCopy(b); }
                        public static Object op() { return AttributeModifier.Operation.ADD_MULTIPLIED_BASE; }
                        public static Object pos(BlockSource bs) { return bs.pos(); }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val mOut = okProj.resolve("src/main/java/com/acme/MyModel.java").readText()
        assertTrue("float modporterRed, float modporterGreen, float modporterBlue, float modporterAlpha" in mOut, mOut)
        assertTrue("root.render(ps, vc, light, overlay, modporterRed, modporterGreen, modporterBlue, modporterAlpha);" in mOut, mOut)
        val rOut = okProj.resolve("src/main/java/com/acme/MyRenderer.java").readText()
        assertTrue("1.0F, 1.0F, 1.0F, 1.0F" in rOut, rOut)
        val pOut = okProj.resolve("src/main/java/com/acme/PlayerHelper.java").readText()
        assertTrue("com.mojang.authlib.GameProfile cookie =" in pOut, pOut)
        assertTrue("new ServerPlayer(s, l, cookie)" in pOut, pOut)
        assertTrue("placeNewPlayer(c, p)" in pOut, pOut)
        val sOut = okProj.resolve("src/main/java/com/acme/SmallApis.java").readText()
        assertTrue("BlockBehaviour.Properties.copy(b)" in sOut, sOut)
        assertTrue("AttributeModifier.Operation.MULTIPLY_BASE" in sOut, sOut)
        assertTrue("bs.getPos()" in sOut, sOut)
        assertTrue("@Cancelable" in sOut, sOut)
        assertTrue("import net.minecraftforge.eventbus.api.Cancelable;" in sOut, sOut)
        assertFalse("ICancellableEvent" in sOut, sOut)

        val (_, badCookieRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadCookie.java" to """
                    package com.acme;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.server.network.CommonListenerCookie;
                    public class BadCookie {
                        public void mk() {
                            CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(null, "t"), true);
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badCookieRes.totalErrors > 0, "Expected refusal on CommonListenerCookie transferred=true")
    }

    @Test
    fun `TYPE id and StreamCodec roundTrip helper on lowered payloads`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/AcmeMod.java" to """
                    package com.acme;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    @Mod("acme")
                    public class AcmeMod {
                        public AcmeMod(IEventBus bus) {}
                    }
                """.trimIndent(),
                "src/main/java/com/acme/Net.java" to """
                    package com.acme;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    public class Net {
                        public static void register(RegisterPayloadHandlersEvent event) {
                            event.registrar("acme").versioned("1").playToClient(PingPayload.TYPE, PingPayload.STREAM_CODEC, PingPayload::handle);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/PingPayload.java" to """
                    package com.acme;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.ByteBufCodecs;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public record PingPayload(int n) implements CustomPacketPayload {
                        public static final CustomPacketPayload.Type<PingPayload> TYPE = new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("acme", "ping"));
                        public static final StreamCodec<FriendlyByteBuf, PingPayload> STREAM_CODEC = StreamCodec.composite(ByteBufCodecs.INT, PingPayload::n, PingPayload::new);
                        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        public static void handle(PingPayload msg, IPayloadContext ctx) { ctx.enqueueWork(() -> {}); }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/NetTest.java" to """
                    package com.acme;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.StreamCodec;
                    public class NetTest {
                        public static void check() {
                            System.out.println(PingPayload.TYPE.id());
                            PingPayload p = roundTrip(PingPayload.STREAM_CODEC, new PingPayload(7));
                        }
                        private static <T> T roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T packet) {
                            FriendlyByteBuf buf = null;
                            codec.encode(buf, packet);
                            return codec.decode(buf);
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val tOut = okProj.resolve("src/main/java/com/acme/NetTest.java").readText()
        assertTrue("new net.minecraft.resources.ResourceLocation(\"acme\", \"ping\")" in tOut, tOut)
        assertTrue("PingPayload::modporterEncode, PingPayload::modporterDecode" in tOut, tOut)
        assertTrue("java.util.function.BiConsumer<T, FriendlyByteBuf> codecEncode" in tOut, tOut)
        assertTrue("codecEncode.accept(packet, buf)" in tOut, tOut)
        assertTrue("codecDecode.apply(buf)" in tOut, tOut)
        assertFalse("import net.minecraft.network.codec.StreamCodec;" in tOut, tOut)
    }

    @Test
    fun `Enchantments data-driven lowering and holder APIs positive and negative`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/AcmeMod.java" to """
                    package com.acme;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    @Mod("acme")
                    public class AcmeMod {
                        public AcmeMod(IEventBus bus) {}
                    }
                """.trimIndent(),
                "src/main/resources/data/acme/enchantment/perm.json" to """
                    {
                      "description": {"translate": "enchantment.acme.perm"},
                      "supported_items": "#acme:mirrors",
                      "primary_items": "#acme:mirrors",
                      "weight": 2,
                      "max_level": 1,
                      "min_cost": {"base": 25, "per_level_above_first": 0},
                      "max_cost": {"base": 50, "per_level_above_first": 0},
                      "anvil_cost": 8,
                      "slots": ["mainhand"]
                    }
                """.trimIndent(),
                "src/main/resources/data/minecraft/tags/enchantment/non_treasure.json" to """
                    {"values": ["acme:perm"]}
                """.trimIndent(),
                "src/main/java/com/acme/EnchUse.java" to """
                    package com.acme;
                    import net.minecraft.core.Holder;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.enchantment.Enchantment;
                    import net.minecraft.world.item.enchantment.EnchantmentInstance;
                    import net.minecraft.world.item.enchantment.Enchantments;
                    import net.minecraft.world.level.Level;
                    public class EnchUse extends Item {
                        public EnchUse(Properties p) { super(p); }
                        public int eff(Level level, ItemStack stack) {
                            var enchantmentRegistry = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
                            var h = enchantmentRegistry.getOrThrow(Enchantments.EFFICIENCY);
                            new EnchantmentInstance(enchantmentRegistry.getOrThrow(Enchantments.EFFICIENCY), 1);
                            return stack.getEnchantmentLevel(h);
                        }
                        @Override
                        public boolean supportsEnchantment(ItemStack stack, Holder<Enchantment> enchantment) {
                            return enchantment.is(Enchantments.EFFICIENCY);
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val gen = okProj.resolve("src/main/java/com/acme/ModporterBackportEnchantments.java").readText()
        assertTrue("DeferredRegister.create(ForgeRegistries.ENCHANTMENTS, \"acme\")" in gen, gen)
        assertTrue("Enchantment.Rarity.RARE" in gen, gen)
        assertTrue("EquipmentSlot.MAINHAND" in gen, gen)
        assertTrue("ItemTags.create(new ResourceLocation(\"acme\", \"mirrors\"))" in gen, gen)
        assertFalse(okProj.resolve("src/main/resources/data/acme/enchantment/perm.json").toFile().exists())
        val modOut = okProj.resolve("src/main/java/com/acme/AcmeMod.java").readText()
        assertTrue("com.acme.ModporterBackportEnchantments.register(bus);" in modOut, modOut)
        val useOut = okProj.resolve("src/main/java/com/acme/EnchUse.java").readText()
        assertTrue("Enchantments.BLOCK_EFFICIENCY" in useOut, useOut)
        assertTrue("stack.getEnchantmentLevel((h).value())" in useOut, useOut)
        assertTrue("public boolean canApplyAtEnchantingTable(ItemStack stack, net.minecraft.world.item.enchantment.Enchantment modporterEnchantment)" in useOut, useOut)

        val (_, badJsonRes) = runPipeline(
            mapOf(
                "src/main/resources/data/acme/enchantment/fx.json" to """
                    {
                      "description": {"translate": "enchantment.acme.fx"},
                      "supported_items": "#acme:mirrors",
                      "weight": 2,
                      "max_level": 1,
                      "min_cost": {"base": 10, "per_level_above_first": 0},
                      "max_cost": {"base": 20, "per_level_above_first": 0},
                      "slots": ["mainhand"],
                      "effects": {"minecraft:damage": []}
                    }
                """.trimIndent()
            )
        )
        assertTrue(badJsonRes.totalErrors > 0, "Expected refusal on data-driven enchantment with effects")

        val (_, badEnchRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadEnch.java" to """
                    package com.acme;
                    import net.minecraft.world.item.enchantment.Enchantments;
                    public class BadEnch { public static Object x = Enchantments.DENSITY; }
                """.trimIndent()
            )
        )
        assertTrue(badEnchRes.totalErrors > 0, "Expected refusal on 1.21-only Enchantments.DENSITY")
    }

    @Test
    fun `Round 2 networking instanceof, BlockEntity public load, NbtIo, MapCodec, getUseDuration, Mixin check, and nested enchant`() {
        val (okProj, okRes) = runPipeline(
            mapOf(
                "src/main/java/com/acme/AcmeMod.java" to """
                    package com.acme;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.common.Mod;
                    @Mod("acme")
                    public class AcmeMod { public AcmeMod(IEventBus bus) {} }
                """.trimIndent(),
                "src/main/java/com/acme/Net.java" to """
                    package com.acme;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    public class Net {
                        public static void register(RegisterPayloadHandlersEvent event) {
                            event.registrar("acme").versioned("1").playToServer(C2SPayload.TYPE, C2SPayload.STREAM_CODEC, C2SPayload::handle);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/C2SPayload.java" to """
                    package com.acme;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.ByteBufCodecs;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public record C2SPayload(int n) implements CustomPacketPayload {
                        public static final CustomPacketPayload.Type<C2SPayload> TYPE = new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("acme", "c2s"));
                        public static final StreamCodec<FriendlyByteBuf, C2SPayload> STREAM_CODEC = StreamCodec.composite(ByteBufCodecs.INT, C2SPayload::n, C2SPayload::new);
                        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        public static void handle(C2SPayload msg, IPayloadContext ctx) {
                            ctx.enqueueWork(() -> {
                                if (ctx.player() instanceof ServerPlayer sp) {
                                    System.out.println(sp);
                                }
                            });
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/MyBE.java" to """
                    package com.acme;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.level.block.entity.BlockEntity;
                    public class MyBE extends BlockEntity {
                        public MyBE() { super(null, null, null); }
                        @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider p) { super.loadAdditional(tag, p); }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/NbtHelper.java" to """
                    package com.acme;
                    import java.io.IOException;
                    import java.nio.file.Path;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.NbtAccounter;
                    import net.minecraft.nbt.NbtIo;
                    public class NbtHelper {
                        public static CompoundTag rw(Path p) throws IOException {
                            CompoundTag t = NbtIo.readCompressed(p, NbtAccounter.unlimitedHeap());
                            NbtIo.writeCompressed(t, p);
                            return t;
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/MyGen.java" to """
                    package com.acme;
                    import com.mojang.serialization.MapCodec;
                    import com.mojang.serialization.codecs.RecordCodecBuilder;
                    import net.minecraft.world.level.chunk.ChunkGenerator;
                    import net.minecraft.world.level.chunk.ChunkAccess;
                    import net.minecraft.world.level.StructureManager;
                    import net.minecraft.world.level.levelgen.RandomState;
                    import net.minecraft.world.level.levelgen.blending.Blender;
                    import java.util.concurrent.CompletableFuture;
                    public abstract class MyGen extends ChunkGenerator {
                        public static final MapCodec<MyGen> CODEC = RecordCodecBuilder.mapCodec(i -> null);
                        public MyGen() { super(null); }
                        @Override protected MapCodec<? extends ChunkGenerator> codec() { return CODEC; }
                        @Override public CompletableFuture<ChunkAccess> fillFromNoise(Blender b, RandomState r, StructureManager s, ChunkAccess c) { return null; }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/MyBlock.java" to """
                    package com.acme;
                    import com.mojang.serialization.MapCodec;
                    import net.minecraft.world.level.block.BaseEntityBlock;
                    public abstract class MyBlock extends BaseEntityBlock {
                        public static final MapCodec<MyBlock> CODEC = simpleCodec(MyBlock::new);
                        protected MyBlock(Properties p) { super(p); }
                        @Override protected MapCodec<? extends BaseEntityBlock> codec() { return CODEC; }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/UnusedDurItem.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    public class UnusedDurItem extends Item {
                        public UnusedDurItem(Properties p) { super(p); }
                        @Override public int getUseDuration(ItemStack stack, LivingEntity entity) { return 20; }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/OkClientMixin.java" to """
                    package com.acme;
                    import net.minecraft.client.multiplayer.ClientLevel;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(ClientLevel.class)
                    public class OkClientMixin {
                        @Inject(method = "effects", at = @At("HEAD"))
                        private void onEffects(CallbackInfoReturnable<Object> cir) {}
                    }
                """.trimIndent(),
                "src/main/java/com/acme/NestedEnch.java" to """
                    package com.acme;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.enchantment.Enchantments;
                    import net.minecraft.world.level.Level;
                    public class NestedEnch {
                        public static void apply(Level level, ItemStack stack) {
                            var enchantments = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
                            stack.enchant(enchantments.getOrThrow(Enchantments.EFFICIENCY), 2);
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        assertTrue("((net.minecraft.world.entity.player.Player) ctx.getSender()) instanceof ServerPlayer sp" in okProj.resolve("src/main/java/com/acme/C2SPayload.java").readText())
        assertTrue("public void load(CompoundTag tag)" in okProj.resolve("src/main/java/com/acme/MyBE.java").readText())
        val nbtOut = okProj.resolve("src/main/java/com/acme/NbtHelper.java").readText()
        assertTrue("NbtIo.readCompressed((p).toFile())" in nbtOut && "NbtIo.writeCompressed(t, (p).toFile())" in nbtOut, nbtOut)
        val genOut = okProj.resolve("src/main/java/com/acme/MyGen.java").readText()
        assertTrue("Codec<MyGen>" in genOut && "RecordCodecBuilder.create(" in genOut && "java.util.concurrent.Executor modporterExecutor, Blender b" in genOut, genOut)
        val blkOut = okProj.resolve("src/main/java/com/acme/MyBlock.java").readText()
        assertFalse("simpleCodec" in blkOut || "MapCodec" in blkOut, blkOut)
        assertTrue("public int getUseDuration(ItemStack stack)" in okProj.resolve("src/main/java/com/acme/UnusedDurItem.java").readText())
        val enchOut = okProj.resolve("src/main/java/com/acme/NestedEnch.java").readText()
        assertTrue("Enchantments.BLOCK_EFFICIENCY" in enchOut && ".value()" in enchOut, enchOut)

        // Negative 1: bounded NbtAccounter.create(...)
        val (_, badNbt) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadNbt.java" to """
                    package com.acme;
                    import java.io.IOException;
                    import java.nio.file.Path;
                    import net.minecraft.nbt.NbtAccounter;
                    import net.minecraft.nbt.NbtIo;
                    public class BadNbt {
                        public static Object r(Path p) throws IOException { return NbtIo.readCompressed(p, NbtAccounter.create(1024L)); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badNbt.totalErrors > 0, "Expected refusal for bounded NbtAccounter.create")

        // Negative 2: Item#getUseDuration using entity parameter
        val (_, badDur) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadDur.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    public class BadDur extends Item {
                        public BadDur(Properties p) { super(p); }
                        @Override public int getUseDuration(ItemStack s, LivingEntity e) { return e.getId(); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badDur.totalErrors > 0, "Expected refusal for getUseDuration referencing LivingEntity")

        // Negative 3: @Mixin targeting nonexistent method in Forge 1.20.1
        val (_, badMixin) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadMixin.java" to """
                    package com.acme;
                    import net.minecraft.world.level.block.entity.BlockEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(BlockEntity.class)
                    public class BadMixin {
                        @Inject(method = "isValidBlockState", at = @At("HEAD"), cancellable = true)
                        private void bad(CallbackInfoReturnable<Boolean> cir) {}
                    }
                """.trimIndent()
            )
        )
        assertTrue(badMixin.totalErrors > 0, "Expected refusal for @Mixin targeting missing Forge 1.20.1 method")
    }

    @Test
    fun `EG generic rules lower build AT, Jade dep, item particle JSON, custom registries, events, attributes, rendering, and codecs`() {
        val (dir, report) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.77\nmod_id=acme\nmod_version=1.0.0\nmod_group_id=com.acme\n",
                "build.gradle" to """
                    plugins { id 'net.neoforged.moddev' version '2.0.107' }
                    dependencies {
                        implementation "curse.maven:jade-324717:5813144"
                    }
                """.trimIndent(),
                "src/main/resources/META-INF/accesstransformer.cfg" to "public net.minecraft.world.level.block.DispenserBlock f_52661_\n",
                "src/main/resources/data/acme/entries/sample.json" to """
                    {"particle":{"type":"minecraft:item","item":{"id":"minecraft:oak_log","count":1}}}
                """.trimIndent(),
                "src/main/java/com/acme/AcmeReg.java" to """
                    package com.acme;
                    import com.mojang.serialization.Codec;
                    import com.mojang.serialization.MapCodec;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.world.item.Item;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    import net.neoforged.neoforge.registries.RegistryBuilder;
                    public class AcmeReg {
                        public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(BuiltInRegistries.ITEM, "acme");
                        public static final DeferredRegister<MapCodec<? extends AcmeBeh>> BEH = DeferredRegister.create(null, "acme");
                        public static final Registry<MapCodec<? extends AcmeBeh>> BEH_REG = BEH.makeRegistry((RegistryBuilder<MapCodec<? extends AcmeBeh>> b) -> {});
                    }
                """.trimIndent(),
                "src/main/java/com/acme/AcmeBeh.java" to """
                    package com.acme;
                    import com.mojang.serialization.Codec;
                    import com.mojang.serialization.MapCodec;
                    import net.minecraft.advancements.critereon.MinMaxBounds;
                    import net.minecraft.core.Holder;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.network.codec.ByteBufCodecs;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.ai.attributes.Attribute;
                    import net.minecraft.world.entity.ai.attributes.AttributeInstance;
                    import net.minecraft.world.entity.ai.attributes.AttributeModifier;
                    import net.minecraft.world.entity.ai.attributes.Attributes;
                    import net.minecraft.world.entity.npc.Villager;
                    import net.minecraft.world.entity.projectile.ProjectileUtil;
                    import net.minecraft.world.entity.projectile.SmallFireball;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.crafting.RecipeHolder;
                    import net.minecraft.world.item.crafting.RecipeManager;
                    import net.minecraft.world.phys.Vec3;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.common.util.INBTSerializable;
                    import net.neoforged.neoforge.event.EventHooks;
                    import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
                    import net.neoforged.neoforge.event.entity.living.MobSpawnEvent;
                    import net.neoforged.neoforge.event.tick.EntityTickEvent;
                    import java.util.Map;
                    import java.util.Optional;
                    public abstract class AcmeBeh implements INBTSerializable<CompoundTag> {
                        public static final Codec<AcmeBeh> DIRECT_CODEC = Codec.lazyInitialized(() -> AcmeReg.BEH_REG.byNameCodec()).dispatch("type", AcmeBeh::getCodec, c -> c);
                        public static final AttributeModifier MOD = new AttributeModifier(ResourceLocation.fromNamespaceAndPath("acme", "bonus"), 2.0, AttributeModifier.Operation.ADD_VALUE);
                        public abstract MapCodec<? extends AcmeBeh> getCodec();
                        public static Map<Holder<Attribute>, Double> attrs() { return null; }
                        public static void useAll(LivingEntity le, AttributeInstance ai, LivingChangeTargetEvent ev, MobSpawnEvent.PositionCheck sp, RecipeManager rm, ItemStack st, MinMaxBounds.Ints mm) {
                            le.igniteForSeconds(3);
                            le.getAttribute(Attributes.STEP_HEIGHT).setBaseValue(1.0);
                            if (ai.hasModifier(MOD.id())) ai.removeModifier(MOD.id());
                            if (!NeoForge.EVENT_BUS.post(ev).isCanceled() && sp.getResult() != MobSpawnEvent.PositionCheck.Result.FAIL) {
                                sp.setResult(MobSpawnEvent.PositionCheck.Result.FAIL);
                            }
                            Object tgt = ev.getNewAboutToBeSetTarget();
                            ProjectileUtil.getMobArrow(le, st, 1.0F, null);
                            new SmallFireball(le.level(), le, new Vec3(1, 2, 3));
                            EventHooks.finalizeMobSpawn(null, null, null, null, null);
                            Optional<RecipeHolder<?>> r = rm.byKey(null);
                            if (r.isPresent()) r.get().value();
                            mm.min();
                            boolean empty = st.getComponentsPatch().isEmpty();
                            BuiltInRegistries.MOB_EFFECT.holderByNameCodec();
                        }
                        @Override public CompoundTag serializeNBT(HolderLookup.Provider p) { return new CompoundTag(); }
                        @Override public void deserializeNBT(HolderLookup.Provider p, CompoundTag t) {}
                        @SubscribeEvent public static void onTick(EntityTickEvent.Post e) {
                            if (e.getEntity() instanceof Villager v) {}
                        }
                        @SubscribeEvent public static void onScreens(RegisterMenuScreensEvent e) {
                            e.register(null, null);
                        }
                        public static void callNbt(AcmeBeh b) {
                            b.serializeNBT(null);
                            b.deserializeNBT(null, new CompoundTag());
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/AcmePack.java" to """
                    package com.acme;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.server.packs.PackLocationInfo;
                    import net.minecraft.server.packs.PackSelectionConfig;
                    import net.minecraft.server.packs.PackType;
                    import net.minecraft.server.packs.PathPackResources;
                    import net.minecraft.server.packs.repository.Pack;
                    import net.minecraft.server.packs.repository.PackSource;
                    import java.nio.file.Path;
                    import java.util.Optional;
                    public class AcmePack {
                        public static Pack load(Path path) {
                            PackLocationInfo info = new PackLocationInfo("acme:p", Component.literal("p"), PackSource.DEFAULT, Optional.empty());
                            return Pack.readMetaAndCreate(info, new Pack.ResourcesSupplier() {
                                @Override public net.minecraft.server.packs.PackResources openPrimary(PackLocationInfo i) { return new PathPackResources(i, path); }
                                @Override public net.minecraft.server.packs.PackResources openFull(PackLocationInfo i, Pack.Metadata m) { return new PathPackResources(i, path); }
                            }, PackType.SERVER_DATA, new PackSelectionConfig(false, Pack.Position.TOP, false));
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/AcmeClient.java" to """
                    package com.acme;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import com.mojang.blaze3d.vertex.VertexConsumer;
                    import com.mojang.serialization.MapCodec;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.client.model.IronGolemModel;
                    import net.minecraft.client.model.geom.ModelPart;
                    import net.minecraft.client.renderer.entity.EntityRendererProvider;
                    import net.minecraft.client.renderer.entity.MobRenderer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.world.DifficultyInstance;
                    import net.minecraft.world.effect.MobEffectInstance;
                    import net.minecraft.world.entity.MobSpawnType;
                    import net.minecraft.world.entity.SpawnGroupData;
                    import net.minecraft.world.entity.animal.IronGolem;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Explosion;
                    import net.minecraft.world.level.LevelReader;
                    import net.minecraft.world.level.ServerLevelAccessor;
                    import net.minecraft.world.level.block.HorizontalDirectionalBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.storage.loot.LootTable;
                    import net.minecraft.world.level.block.Block;
                    public class AcmeClient {
                        public static class M extends IronGolemModel<IronGolem> {
                            public M(ModelPart r) { super(r); }
                            @Override public void renderToBuffer(PoseStack ps, VertexConsumer vc, int l, int o, int color) {
                                super.renderToBuffer(ps, vc, l, o, color);
                            }
                        }
                        public static class S extends Screen {
                            public S() { super(Component.empty()); }
                            @Override protected void renderBlurredBackground(float pt) {}
                            @Override public void render(GuiGraphics g, int mx, int my, float pt) { renderTransparentBackground(g); }
                            @Override public boolean mouseScrolled(double x, double y, double sx, double sy) { return super.mouseScrolled(x, y, sx, sy); }
                        }
                        public static class B extends HorizontalDirectionalBlock {
                            public static final MapCodec<B> CODEC = simpleCodec(B::new);
                            public B(Block.Properties p) { super(Block.Properties.ofFullCopy(null)); }
                            @Override protected MapCodec<? extends HorizontalDirectionalBlock> codec() { return CODEC; }
                            @Override public ItemStack getCloneItemStack(LevelReader lr, BlockPos pos, BlockState st) { return ItemStack.EMPTY; }
                        }
                        public static class G extends IronGolem {
                            public G() { super(null, null); }
                            @Override public SpawnGroupData finalizeSpawn(ServerLevelAccessor l, DifficultyInstance d, MobSpawnType t, SpawnGroupData s) { return super.finalizeSpawn(l, d, t, s); }
                            @Override protected ResourceKey<LootTable> getDefaultLootTable() { return ResourceKey.create(Registries.LOOT_TABLE, null); }
                            @Override public boolean ignoreExplosion(Explosion e) { return super.ignoreExplosion(e); }
                            @Override public boolean canBeAffected(MobEffectInstance ei) { return ei.getEffect().value() != null; }
                        }
                        public static class R extends MobRenderer<IronGolem, IronGolemModel<IronGolem>> {
                            public R(EntityRendererProvider.Context c) { super(c, null, 0.5F); }
                            @Override protected void setupRotations(IronGolem e, PoseStack ps, float a, float y, float p, float s) {
                                super.setupRotations(e, ps, a, y, p, s);
                            }
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")
        val bg = dir.resolve("build.gradle").readText()
        assertTrue("accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')" in bg, bg)
        assertTrue("curse.maven:jade-324717:6855440" in bg, bg)
        val particleJson = dir.resolve("src/main/resources/data/acme/entries/sample.json").readText()
        assertTrue("\"value\"" in particleJson && "\"Count\": 1" in particleJson, particleJson)
        val regOut = dir.resolve("src/main/java/com/acme/AcmeReg.java").readText()
        assertTrue("BuiltInRegistries.ITEM.key()" in regOut, regOut)
        assertTrue("Supplier<IForgeRegistry<MapCodec<? extends AcmeBeh>>>" in regOut, regOut)
        assertTrue("import net.minecraftforge.registries.IForgeRegistry;" in regOut, regOut)
        assertTrue("RegistryBuilder::new" in regOut, regOut)
        val behOut = dir.resolve("src/main/java/com/acme/AcmeBeh.java").readText()
        assertTrue("ExtraCodecs.lazyInitializedCodec" in behOut, behOut)
        assertTrue("AcmeReg.BEH_REG.get().getCodec()" in behOut, behOut)
        assertTrue("MapCodec::codec" in behOut, behOut)
        assertFalse("ByteBufCodecs" in behOut, behOut)
        assertTrue("setSecondsOnFire(3)" in behOut, behOut)
        assertTrue("setMaxUpStep(1.0F)" in behOut, behOut)
        assertTrue("UUID.nameUUIDFromBytes" in behOut, behOut)
        assertTrue("hasModifier(MOD)" in behOut && "removeModifier(MOD)" in behOut, behOut)
        assertTrue("Event.Result.DENY" in behOut, behOut)
        assertTrue("getNewTarget()" in behOut, behOut)
        assertTrue("getMobArrow(le, st, 1.0F)" in behOut, behOut)
        assertTrue("new SmallFireball(le.level(), le, 1, 2, 3)" in behOut, behOut)
        assertTrue("onFinalizeSpawn" in behOut, behOut)
        assertTrue("Optional.ofNullable(mm.getMin())" in behOut, behOut)
        assertTrue("!(st).hasTag()" in behOut, behOut)
        assertTrue("MOB_EFFECT.byNameCodec()" in behOut, behOut)
        assertTrue("Map<Attribute, Double>" in behOut, behOut)
        assertTrue("serializeNBT()" in behOut && "deserializeNBT(CompoundTag t)" in behOut, behOut)
        assertTrue("b.serializeNBT()" in behOut && "b.deserializeNBT(new CompoundTag())" in behOut, behOut)
        assertTrue("LivingEvent.LivingTickEvent" in behOut, behOut)
        assertTrue("FMLClientSetupEvent" in behOut && "MenuScreens.register" in behOut, behOut)
        assertTrue("MinecraftForge.EVENT_BUS.post(ev)" in behOut, behOut)
        assertFalse(".isCanceled()" in behOut, behOut)
        val packOut = dir.resolve("src/main/java/com/acme/AcmePack.java").readText()
        assertTrue("PathPackResources(modporterPackId, path, true)" in packOut && "PackLocationInfo" !in packOut, packOut)
        val clientOut = dir.resolve("src/main/java/com/acme/AcmeClient.java").readText()
        assertTrue("float modporterRed" in clientOut, clientOut)
        assertFalse("renderBlurredBackground" in clientOut || "renderTransparentBackground" in clientOut, clientOut)
        assertTrue("mouseScrolled(double x, double y, double sy)" in clientOut, clientOut)
        assertFalse("simpleCodec" in clientOut, clientOut)
        assertTrue("Block.Properties.copy(null)" in clientOut, clientOut)
        assertTrue("getCloneItemStack(net.minecraft.world.level.BlockGetter lr" in clientOut, clientOut)
        assertTrue("finalizeSpawn(" in clientOut && "CompoundTag modporterSpawnTag" in clientOut, clientOut)
        assertTrue("ResourceLocation getDefaultLootTable()" in clientOut, clientOut)
        assertTrue("ignoreExplosion()" in clientOut, clientOut)
        assertTrue("ei.getEffect() != null" in clientOut, clientOut)
        assertTrue("setupRotations(IronGolem e, PoseStack ps, float a, float y, float p)" in clientOut, clientOut)
    }

    @Test
    fun `EG generic rules strictly refuse unprovable or lossy constructs`() {
        val (_, badParticle) = runPipeline(
            mapOf("src/main/resources/data/acme/entries/bad.json" to """{"particle":{"type":"minecraft:item","item":{"id":"minecraft:stick","components":{"minecraft:custom_name":"x"}}}}""")
        )
        assertTrue(badParticle.totalErrors > 0, "Expected refusal for minecraft:item particle with components")

        val (_, badSer) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadSer.java" to """
                    package com.acme;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.neoforged.neoforge.common.util.INBTSerializable;
                    public class BadSer implements INBTSerializable<CompoundTag> {
                        @Override public CompoundTag serializeNBT(HolderLookup.Provider p) { p.toString(); return new CompoundTag(); }
                        @Override public void deserializeNBT(HolderLookup.Provider p, CompoundTag t) {}
                    }
                """.trimIndent()
            )
        )
        assertTrue(badSer.totalErrors > 0, "Expected refusal for INBTSerializable using provider")

        val (_, badTick) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadTick.java" to """
                    package com.acme;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.tick.EntityTickEvent;
                    public class BadTick {
                        @SubscribeEvent public static void onTick(EntityTickEvent.Post e) { e.getEntity().tick(); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badTick.totalErrors > 0, "Expected refusal for unproven EntityTickEvent.Post")

        val (_, okLocalTick) = runPipeline(
            mapOf(
                "src/main/java/com/acme/OkLocalTick.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.level.Level;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.tick.EntityTickEvent;
                    public class OkLocalTick {
                        @SubscribeEvent public static void onTick(EntityTickEvent.Post e) {
                            Entity subject = e.getEntity();
                            Level level = subject.level();
                            if (level.isClientSide() || !(subject instanceof LivingEntity le)) return;
                            le.tick();
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okLocalTick.totalErrors, "Expected local-alias LivingEntity guard to pass: ${okLocalTick.passResults.flatMap { it.errors }}")

        val (_, badLocalOrder) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadLocalOrder.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.tick.EntityTickEvent;
                    public class BadLocalOrder {
                        @SubscribeEvent public static void onTick(EntityTickEvent.Post e) {
                            Entity subject = e.getEntity();
                            subject.tick();
                            if (!(subject instanceof LivingEntity)) return;
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badLocalOrder.totalErrors > 0, "Expected refusal when side effect precedes LivingEntity guard")

        val (_, badLocalAnd) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadLocalAnd.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.tick.EntityTickEvent;
                    public class BadLocalAnd {
                        @SubscribeEvent public static void onTick(EntityTickEvent.Post e) {
                            Entity subject = e.getEntity();
                            if (subject.level().isClientSide() && !(subject instanceof LivingEntity)) return;
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badLocalAnd.totalErrors > 0, "Expected refusal when LivingEntity guard is under && instead of ||")

        val (_, badLocalReassign) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadLocalReassign.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.event.tick.EntityTickEvent;
                    public class BadLocalReassign {
                        @SubscribeEvent public static void onTick(EntityTickEvent.Post e) {
                            Entity subject = e.getEntity();
                            subject = null;
                            if (!(subject instanceof LivingEntity)) return;
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badLocalReassign.totalErrors > 0, "Expected refusal when local alias is reassigned before LivingEntity guard")

        val (_, badBlur) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadBlur.java" to """
                    package com.acme;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.network.chat.Component;
                    public class BadBlur extends Screen {
                        public BadBlur() { super(Component.empty()); }
                        @Override protected void renderBlurredBackground(float pt) { super.renderBlurredBackground(pt); }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badBlur.totalErrors > 0, "Expected refusal for non-empty renderBlurredBackground")

        val (_, badScroll) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadScroll.java" to """
                    package com.acme;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.network.chat.Component;
                    public class BadScroll extends Screen {
                        public BadScroll() { super(Component.empty()); }
                        @Override public boolean mouseScrolled(double x, double y, double sx, double sy) { return sx > 0; }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badScroll.totalErrors > 0, "Expected refusal for mouseScrolled using scrollX")

        val (_, badArrow) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadArrow.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.projectile.ProjectileUtil;
                    import net.minecraft.world.item.ItemStack;
                    public class BadArrow {
                        public static Object a(LivingEntity e, ItemStack s, ItemStack w) {
                            return ProjectileUtil.getMobArrow(e, s, 1.0F, w);
                        }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badArrow.totalErrors > 0, "Expected refusal for non-null ProjectileUtil.getMobArrow 4th arg")

        val (_, badExp) = runPipeline(
            mapOf(
                "src/main/java/com/acme/BadExp.java" to """
                    package com.acme;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.Explosion;
                    public abstract class BadExp extends Entity {
                        public BadExp() { super(null, null); }
                        @Override public boolean ignoreExplosion(Explosion e) { return e != null; }
                    }
                """.trimIndent()
            )
        )
        assertTrue(badExp.totalErrors > 0, "Expected refusal for ignoreExplosion using Explosion param")
    }

    @Test
    fun `MinMaxBounds Function lambda and custom Event HasResult enum lowering`() {
        val (dir, report) = runPipeline(
            mapOf(
                "src/main/java/com/acme/AcmeBounds.java" to """
                    package com.acme;
                    import com.mojang.serialization.Codec;
                    import com.mojang.serialization.DataResult;
                    import net.minecraft.advancements.critereon.MinMaxBounds;
                    import java.util.function.Function;
                    public class AcmeBounds {
                        public static void check() {
                            Function<MinMaxBounds.Ints, DataResult<MinMaxBounds.Ints>> fn = (inst) -> {
                                if (inst.min().isPresent() && inst.min().get() < 0) return DataResult.error(() -> "low");
                                if (inst.max().isPresent() && inst.max().get() > 9) return DataResult.error(() -> "high");
                                return DataResult.success(inst);
                            };
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/AcmeResultEvent.java" to """
                    package com.acme;
                    import net.neoforged.neoforge.event.entity.living.LivingEvent;
                    public final class AcmeResultEvent extends LivingEvent {
                        public enum Result { DENY, DEFAULT, ALLOW }
                        private Result result = Result.DEFAULT;
                        public AcmeResultEvent() { super(null); this.setResult(Result.ALLOW); }
                        public Result getResult() { return result; }
                        public void setResult(Result result) { this.result = result; }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/AcmeResultCaller.java" to """
                    package com.acme;
                    public class AcmeResultCaller {
                        public static boolean ok(AcmeResultEvent ev) {
                            return ev.getResult() != AcmeResultEvent.Result.DENY;
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")
        val boundsOut = dir.resolve("src/main/java/com/acme/AcmeBounds.java").readText()
        assertTrue("Optional.ofNullable(inst.getMin())" in boundsOut && "Optional.ofNullable(inst.getMax())" in boundsOut, boundsOut)
        val evOut = dir.resolve("src/main/java/com/acme/AcmeResultEvent.java").readText()
        assertTrue("@Event.HasResult" in evOut && "import net.minecraftforge.eventbus.api.Event;" in evOut, evOut)
        assertFalse("enum Result" in evOut, evOut)
        assertTrue("Event.Result.ALLOW" in evOut, evOut)
        val callerOut = dir.resolve("src/main/java/com/acme/AcmeResultCaller.java").readText()
        assertTrue("Event.Result.DENY" in callerOut && "import net.minecraftforge.eventbus.api.Event;" in callerOut, callerOut)
    }

    @Test
    fun `idiomatic Forge 1_20_1 emission omits dead ModContainer and adds clean imports`() {
        val (dir, report) = runPipeline(
            mapOf(
                "src/main/java/com/acme/AcmeEntry.java" to """
                    package com.acme;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    @Mod("acme")
                    public class AcmeEntry {
                        public AcmeEntry(IEventBus modBus, ModContainer modContainer) {
                            modContainer.registerConfig(ModConfig.Type.COMMON, null);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/net/AcmeNet.java" to """
                    package com.acme.net;
                    import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
                    public class AcmeNet {
                        public static void register(RegisterPayloadHandlersEvent event) {
                            event.registrar("acme").versioned("1").playToServer(Ping.TYPE, Ping.STREAM_CODEC, Ping::handle);
                        }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/net/Ping.java" to """
                    package com.acme.net;
                    import net.minecraft.network.FriendlyByteBuf;
                    import net.minecraft.network.codec.ByteBufCodecs;
                    import net.minecraft.network.codec.StreamCodec;
                    import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                    import net.minecraft.resources.ResourceLocation;
                    import net.neoforged.neoforge.network.handling.IPayloadContext;
                    public record Ping(int x) implements CustomPacketPayload {
                        public static final CustomPacketPayload.Type<Ping> TYPE = new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("acme", "ping"));
                        public static final StreamCodec<FriendlyByteBuf, Ping> STREAM_CODEC = StreamCodec.composite(ByteBufCodecs.INT, Ping::x, Ping::new);
                        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
                        public static void handle(Ping msg, IPayloadContext ctx) { ctx.enqueueWork(() -> {}); }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/AcmeSend.java" to """
                    package com.acme;
                    import com.acme.net.Ping;
                    import net.neoforged.neoforge.network.PacketDistributor;
                    public class AcmeSend {
                        public static void all() { PacketDistributor.sendToAllPlayers(new Ping(1)); }
                    }
                """.trimIndent(),
                "src/main/java/com/acme/AcmeAttr.java" to """
                    package com.acme;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.entity.ai.attributes.AttributeModifier;
                    public class AcmeAttr {
                        public static final AttributeModifier M = new AttributeModifier(ResourceLocation.fromNamespaceAndPath("acme", "m"), 1.0, AttributeModifier.Operation.ADD_VALUE);
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")
        val entryOut = dir.resolve("src/main/java/com/acme/AcmeEntry.java").readText()
        assertFalse("getActiveContainer()" in entryOut, entryOut)
        assertTrue("IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();" in entryOut, entryOut)
        assertTrue("ModLoadingContext.get().registerConfig(" in entryOut, entryOut)
        assertTrue("AcmeNet.register();" in entryOut && "import com.acme.net.AcmeNet;" in entryOut, entryOut)
        val netOut = dir.resolve("src/main/java/com/acme/net/AcmeNet.java").readText()
        assertTrue("public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(" in netOut, netOut)
        assertTrue("import net.minecraftforge.network.simple.SimpleChannel;" in netOut, netOut)
        assertTrue("import net.minecraftforge.network.NetworkDirection;" in netOut, netOut)
        val pingOut = dir.resolve("src/main/java/com/acme/net/Ping.java").readText()
        assertTrue("Supplier<NetworkEvent.Context>" in pingOut && "import net.minecraftforge.network.NetworkEvent;" in pingOut, pingOut)
        assertTrue("modporterEncode(Ping msg, FriendlyByteBuf buf)" in pingOut, pingOut)
        val sendOut = dir.resolve("src/main/java/com/acme/AcmeSend.java").readText()
        assertTrue("AcmeNet.CHANNEL.send(PacketDistributor.ALL.noArg()" in sendOut, sendOut)
        assertTrue("import com.acme.net.AcmeNet;" in sendOut && "import net.minecraftforge.network.PacketDistributor;" in sendOut, sendOut)
        val attrOut = dir.resolve("src/main/java/com/acme/AcmeAttr.java").readText()
        assertTrue("UUID.nameUUIDFromBytes(new ResourceLocation(\"acme\", \"m\").toString()" in attrOut, attrOut)
        assertFalse("((new ResourceLocation" in attrOut || "bytes((new" in attrOut.lowercase(), attrOut)
    }

    @Test
    fun `converts c tag JSON references and files to forge tags for Forge 1_20_1`() {
        val (dir, report) = runPipeline(
            mapOf(
                "src/main/resources/data/demo/tags/item/trade.json" to """
                    {
                      "values": [
                        "#c:stones",
                        "#c:rods/wooden",
                        "#c:ores/netherite_scrap",
                        {"id": "#c:ores", "required": false},
                        "#minecraft:logs",
                        "#demo:custom"
                      ]
                    }
                """.trimIndent(),
                "src/main/resources/data/demo/tags/entity_type/boss.json" to """
                    {"values": ["#c:bosses"]}
                """.trimIndent(),
                "src/main/resources/data/c/tags/item/stones.json" to """
                    {"values": ["minecraft:stone"]}
                """.trimIndent()
            )
        )
        assertEquals(0, report.totalErrors, "Unexpected errors: ${report.passResults.flatMap { it.errors }}")
        val trade = dir.resolve("src/main/resources/data/demo/tags/items/trade.json").readText()
        assertTrue("\"#forge:stone\"" in trade, trade)
        assertTrue("\"#forge:rods/wooden\"" in trade, trade)
        assertTrue("\"#forge:ores/netherite_scrap\"" in trade, trade)
        assertTrue("\"#forge:ores\"" in trade && "\"required\": false" in trade, trade)
        assertTrue("\"#minecraft:logs\"" in trade && "\"#demo:custom\"" in trade, trade)
        assertFalse("#c:" in trade, trade)
        val boss = dir.resolve("src/main/resources/data/demo/tags/entity_types/boss.json").readText()
        assertTrue("\"#forge:bosses\"" in boss, boss)
        assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("src/main/resources/data/forge/tags/items/stone.json")))
        assertFalse(java.nio.file.Files.exists(dir.resolve("src/main/resources/data/c/tags/item/stones.json")))
    }

    @Test
    fun `rewrites separate_transforms loader preserves verified empty source SDK c tag and refuses unbacked tags`() {
        val ctx = context()
        fun writeZip(path: java.nio.file.Path, entries: Map<String, String>) {
            java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(path)).use { zos ->
                for ((k, v) in entries) {
                    zos.putNextEntry(java.util.zip.ZipEntry(k))
                    zos.write(v.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }
        val tmp = java.nio.file.Files.createTempDirectory("mp-tag-contract-")
        val emptySdk = tmp.resolve("empty-sdk.jar")
        writeZip(emptySdk, mapOf("data/c/tags/entity_type/capturing_not_supported.json" to """{"values": []}"""))
        val nonEmptySdk = tmp.resolve("nonempty-sdk.jar")
        writeZip(nonEmptySdk, mapOf("data/c/tags/entity_type/custom_nonempty.json" to """{"values": ["minecraft:cow"]}"""))
        val replaceSdk = tmp.resolve("replace-sdk.jar")
        writeZip(replaceSdk, mapOf("data/c/tags/entity_type/custom_replace.json" to """{"replace": true, "values": []}"""))

        val pass = Neo1211ToForge1201ResourcesPass(
            context = ctx,
            resourceRenamesResource = Neo1211ToForge1201RulePackProvider.RESOURCE_RENAMES_RESOURCE,
            extraSourceSdkJars = listOf(emptySdk, nonEmptySdk, replaceSdk)
        )

        // Positive: separate_transforms loader rewrite + verified empty source SDK tag preserved under c:
        val okDir = tmp.resolve("ok")
        val modelFile = okDir.resolve("src/main/resources/assets/demo/models/item/tool.json")
        java.nio.file.Files.createDirectories(modelFile.parent)
        java.nio.file.Files.writeString(
            modelFile,
            """{"loader":"neoforge:separate_transforms","base":{"parent":"item/generated"},"perspectives":{"gui":{"parent":"item/generated"}}}"""
        )
        val tagFile = okDir.resolve("src/main/resources/data/demo/tags/entity_type/no_pull.json")
        java.nio.file.Files.createDirectories(tagFile.parent)
        java.nio.file.Files.writeString(
            tagFile,
            """{"replace":false,"values":["#c:bosses","#c:capturing_not_supported",{"id":"#c:cows","required":false}]}"""
        )
        val analyzeRes = pass.analyze(okDir)
        assertTrue(analyzeRes.errors.isEmpty(), analyzeRes.errors.joinToString("\n"))
        val okRes = pass.apply(okDir)
        assertTrue(okRes.errors.isEmpty(), okRes.errors.joinToString("\n"))
        val modelOut = java.nio.file.Files.readString(modelFile)
        assertTrue("\"loader\": \"forge:separate_transforms\"" in modelOut, modelOut)
        val tagOut = java.nio.file.Files.readString(okDir.resolve("src/main/resources/data/demo/tags/entity_types/no_pull.json"))
        assertTrue("\"#forge:bosses\"" in tagOut, tagOut)
        assertTrue("\"#c:capturing_not_supported\"" in tagOut, tagOut)
        assertTrue("\"#forge:cows\"" in tagOut && "\"required\": false" in tagOut, tagOut)
        val preservedEmpty = okDir.resolve("src/main/resources/data/c/tags/entity_types/capturing_not_supported.json")
        assertTrue(java.nio.file.Files.isRegularFile(preservedEmpty))
        val emptyText = java.nio.file.Files.readString(preservedEmpty)
        assertTrue("\"replace\": false" in emptyText && "\"values\": []" in emptyText, emptyText)

        // Negatives: unbacked tag, non-empty 1.21.1-only tag, replace=true empty tag -> all fail loudly
        for ((name, tagRef) in listOf(
            "unbacked" to "#c:nonexistent_tag",
            "nonempty" to "#c:custom_nonempty",
            "replace_true" to "#c:custom_replace"
        )) {
            val badDir = tmp.resolve("bad-$name")
            val bf = badDir.resolve("src/main/resources/data/demo/tags/entity_types/t.json")
            java.nio.file.Files.createDirectories(bf.parent)
            java.nio.file.Files.writeString(bf, """{"values":["$tagRef"]}""")
            val res = pass.apply(badDir)
            assertTrue(
                res.errors.any { tagRef in it },
                "Expected fail-closed refusal for $name ($tagRef), got: ${res.errors}"
            )
            assertFalse(
                java.nio.file.Files.exists(badDir.resolve("src/main/resources/data/c/tags/entity_types/${tagRef.removePrefix("#c:")}.json")),
                "Must not fabricate tag file for $name"
            )
        }
    }

    @Test
    fun `build pass enforces no guessed defaults, no silently dropped deps or repos, and refuses Kotlin DSL`() {
        // 1a. Positive: explicit group and version in build.gradle (without gradle.properties mod_group_id/mod_version),
        // mapped reverse-deps dependency + matching BlameJared repo + mavenLocal preserved + commented-out repo ignored.
        val (okDir, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=explicitmod\n",
                "settings.gradle" to """
                    pluginManagement {
                        repositories {
                            mavenLocal()
                            gradlePluginPortal()
                            maven { url = 'https://maven.neoforged.net/releases' }
                        }
                    }
                    rootProject.name = 'explicit-custom-root'
                """.trimIndent(),
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    group = 'org.example.explicit'
                    version = '2.4.1'
                    repositories {
                        mavenLocal()
                        mavenCentral()
                        // maven { url = 'https://ignored.comment.example/' }
                        maven {
                            name = 'BlameJared'
                            url = 'https://maven.blamejared.com/'
                        }
                    }
                    dependencies {
                        compileOnly "mezz.jei:jei-1.21.1-common-api:19.21.2.313"
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val okBg = okDir.resolve("build.gradle").readText()
        assertTrue("group = 'org.example.explicit'" in okBg, okBg)
        assertTrue("version = '2.4.1'" in okBg, okBg)
        assertFalse("1.0.0" in okBg && "com.example" in okBg, okBg)
        assertTrue("mavenLocal()" in okBg, okBg)
        assertTrue("https://maven.blamejared.com" in okBg, okBg)
        assertTrue("fg.deobf(\"mezz.jei:jei-1.20.1-common-api:15.2.0.22\")" in okBg, okBg)
        val okSg = okDir.resolve("settings.gradle").readText()
        assertTrue("mavenLocal()" in okSg && "rootProject.name = 'explicit-custom-root'" in okSg, okSg)

        // 1b. Negative: missing group fails closed without mutating gradle.properties or build.gradle.
        val missingGroupProps = "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=nogroup\nmod_version=1.2.0\n"
        val (noGroupDir, noGroupRes) = runPipeline(
            mapOf(
                "gradle.properties" to missingGroupProps,
                "build.gradle" to "plugins {\n    id 'java-library'\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
            )
        )
        assertTrue(noGroupRes.totalErrors > 0, "Expected explicit refusal when project group cannot be proven")
        assertTrue(
            noGroupRes.passResults.flatMap { it.errors }.any { "group" in it.lowercase() },
            noGroupRes.passResults.flatMap { it.errors }.joinToString("\n")
        )
        assertEquals(missingGroupProps, noGroupDir.resolve("gradle.properties").readText())

        // 1c. Negative: unresolved placeholder in group fails closed (never falls back to com.example).
        val (_, badGroupPlaceholderRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=ph\nmod_version=1.0.0\n",
                "build.gradle" to "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\ngroup = '${'$'}{missing_author}.${'$'}{mod_id}'\n"
            )
        )
        assertTrue(badGroupPlaceholderRes.totalErrors > 0, "Expected refusal for unresolved group placeholder")

        // 1d. Negative: missing version fails closed without guessing 1.0.0 or mutating gradle.properties.
        val missingVerProps = "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=nover\nmod_group_id=org.acme.nover\n"
        val (noVerDir, noVerRes) = runPipeline(
            mapOf(
                "gradle.properties" to missingVerProps,
                "build.gradle" to "plugins {\n    id 'java-library'\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
            )
        )
        assertTrue(noVerRes.totalErrors > 0, "Expected explicit refusal when project version cannot be proven")
        assertTrue(
            noVerRes.passResults.flatMap { it.errors }.any { "version" in it.lowercase() },
            noVerRes.passResults.flatMap { it.errors }.joinToString("\n")
        )
        assertEquals(missingVerProps, noVerDir.resolve("gradle.properties").readText())

        // 2a. Negative: unmapped third-party dependency fails closed instead of silently dropping.
        val (unmappedDepDir, unmappedDepRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=dep\nmod_version=1.0.0\nmod_group_id=org.acme.dep\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    dependencies {
                        compileOnly "mezz.jei:jei-1.21.1-common-api:19.21.2.313"
                        implementation "software.bernie.geckolib:geckolib-neoforge-1.21.1:4.7.0"
                    }
                """.trimIndent()
            )
        )
        assertTrue(unmappedDepRes.totalErrors > 0, "Expected refusal on unmapped third-party dependency")
        assertTrue(
            unmappedDepRes.passResults.flatMap { it.errors }.any { "geckolib" in it },
            unmappedDepRes.passResults.flatMap { it.errors }.joinToString("\n")
        )
        assertTrue("minecraft_version=1.21.1" in unmappedDepDir.resolve("gradle.properties").readText())

        // 2b. Negative: unmapped third-party repository in build.gradle fails closed.
        val (_, unmappedRepoRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=repo\nmod_version=1.0.0\nmod_group_id=org.acme.repo\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    repositories {
                        maven { url = 'https://maven.thirdparty.invalid/releases' }
                    }
                """.trimIndent()
            )
        )
        assertTrue(unmappedRepoRes.totalErrors > 0, "Expected refusal on unmapped third-party repository")
        assertTrue(
            unmappedRepoRes.passResults.flatMap { it.errors }.any { "thirdparty.invalid" in it },
            unmappedRepoRes.passResults.flatMap { it.errors }.joinToString("\n")
        )

        // 2c. Negative: unmapped plugin repository in settings.gradle fails closed.
        val (_, unmappedSettingsRepoRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=srepo\nmod_version=1.0.0\nmod_group_id=org.acme.srepo\n",
                "settings.gradle" to """
                    pluginManagement {
                        repositories {
                            gradlePluginPortal()
                            maven { url = 'https://plugins.thirdparty.invalid/maven' }
                        }
                    }
                """.trimIndent(),
                "build.gradle" to "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\n"
            )
        )
        assertTrue(unmappedSettingsRepoRes.totalErrors > 0, "Expected refusal on unmapped settings.gradle plugin repo")

        // 3. Negative: Kotlin DSL (build.gradle.kts) fails closed with ZERO mutations to gradle.properties.
        val ktsProps = "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=ktsmod\nmod_version=1.0.0\nmod_group_id=org.acme.ktsmod\n"
        val ktsBuild = "plugins {\n    id(\"net.neoforged.moddev\") version \"2.0.140\"\n}\n"
        val (ktsDir, ktsRes) = runPipeline(
            mapOf(
                "gradle.properties" to ktsProps,
                "build.gradle.kts" to ktsBuild
            )
        )
        assertTrue(ktsRes.totalErrors > 0, "Expected explicit refusal on build.gradle.kts project")
        assertTrue(
            ktsRes.passResults.flatMap { it.errors }.any { "build.gradle.kts" in it },
            ktsRes.passResults.flatMap { it.errors }.joinToString("\n")
        )
        assertEquals(ktsProps, ktsDir.resolve("gradle.properties").readText(), "gradle.properties must NOT be mutated on Kotlin DSL refusal")
        assertEquals(ktsBuild, ktsDir.resolve("build.gradle.kts").readText(), "build.gradle.kts must NOT be mutated")
    }

    @Test
    fun `processResources list filesMatching and ModContainer-only constructor getEventBus backport cleanly`() {
        val (okDir, okRes) = runPipeline(
            mapOf(
                "gradle.properties" to "minecraft_version=1.21.1\nneo_version=21.1.230\nmod_id=rtmod\nmod_version=2.3.4\nmod_group_id=org.acme.rtmod\n",
                "build.gradle" to """
                    plugins {
                        id 'java-library'
                        id 'net.neoforged.moddev' version '2.0.140'
                    }
                    tasks.named('processResources', ProcessResources) {
                        filesMatching(['META-INF/neoforge.mods.toml', 'pack.mcmeta']) {
                            expand([mod_version: project.version])
                        }
                    }
                """.trimIndent(),
                "src/main/java/org/acme/rtmod/RtMod.java" to """
                    package org.acme.rtmod;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    @Mod("rtmod")
                    public class RtMod {
                        public RtMod(ModContainer modContainer) {
                            IEventBus modEventBus = modContainer.getEventBus();
                            modContainer.registerConfig(ModConfig.Type.COMMON, null);
                            if (modEventBus == null) throw new IllegalStateException();
                        }
                    }
                """.trimIndent()
            )
        )
        assertEquals(0, okRes.totalErrors, okRes.passResults.flatMap { it.errors }.joinToString("\n"))
        val bgOut = okDir.resolve("build.gradle").readText()
        assertTrue("tasks.named('processResources', ProcessResources)" in bgOut, bgOut)
        assertTrue("filesMatching(['META-INF/mods.toml', 'pack.mcmeta'])" in bgOut, bgOut)
        val javaOut = okDir.resolve("src/main/java/org/acme/rtmod/RtMod.java").readText()
        assertTrue("public RtMod()" in javaOut, javaOut)
        assertTrue("FMLJavaModLoadingContext.get().getModEventBus()" in javaOut, javaOut)
        assertTrue("ModLoadingContext.get().registerConfig(" in javaOut, javaOut)
        assertFalse("modContainer.getEventBus()" in javaOut, javaOut)
        assertFalse("getActiveContainer()" in javaOut, javaOut)

        // Negative: unsupported second parameter alongside ModContainer fails closed.
        val (_, badRes) = runPipeline(
            mapOf(
                "src/main/java/org/acme/rtmod/BadRtMod.java" to """
                    package org.acme.rtmod;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    @Mod("rtmod")
                    public class BadRtMod {
                        public BadRtMod(ModContainer modContainer, String extra) {}
                    }
                """.trimIndent()
            )
        )
        assertTrue(badRes.totalErrors > 0, "Expected explicit refusal on unsupported @Mod constructor parameter")
    }
}
