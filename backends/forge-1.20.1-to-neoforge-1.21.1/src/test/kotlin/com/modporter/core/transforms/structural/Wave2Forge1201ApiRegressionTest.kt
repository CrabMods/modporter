package com.modporter.core.transforms.structural

import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.mapping.MappingDatabase
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Wave2Forge1201ApiRegressionTest {

    @Test
    fun `fqn tick event and forge registries rules consume full prefix`() {
        val dir = Files.createTempDirectory("wave2-fqn-text")
        try {
            val file = dir.resolve("src/main/java/example/FqnTickAndReg.java")
            file.parent.createDirectories()
            file.writeText(
                """
                package example;

                public class FqnTickAndReg {
                    public static void onPlayerTick(net.minecraftforge.event.TickEvent.PlayerTickEvent event) {}
                    public static void onClientTick(net.neoforged.neoforge.event.TickEvent.ClientTickEvent event) {}
                    public static Object findEntity(net.minecraft.resources.ResourceLocation id) {
                        return net.neoforged.neoforge.registries.ForgeRegistries.ENTITY_TYPES.getValue(id);
                    }
                }
                """.trimIndent()
            )
            val mappings = MappingDatabase.load("/mappings/forge2neo")
            assertTrue(TextReplacementPass(mappings).analyze(dir).errors.isEmpty())
            assertTrue(TextReplacementPass(mappings).apply(dir).errors.isEmpty())
            val result = file.readText()
            assertContains(result, "net.neoforged.neoforge.event.tick.PlayerTickEvent.Post")
            assertContains(result, "net.neoforged.neoforge.client.event.ClientTickEvent.Post")
            assertFalse(result.contains("net.neoforged.neoforge.event.PlayerTickEvent"), result)
            assertContains(result, "BuiltInRegistries.ENTITY_TYPE.get(id)")
            assertFalse(result.contains("net.neoforged.neoforge.registries.BuiltInRegistries"), result)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `fqn enchantment level and component serializer consume package prefix`() {
        val pass = StructuralRefactorPass()
        val enchInput = """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class EnchHelper {
                public int level(LivingEntity target, ItemStack stack) {
                    return net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(
                        net.minecraft.world.item.enchantment.Enchantments.SHARPNESS, stack);
                }
                public static int levelStatic(ItemStack stack) {
                    return net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(
                        net.minecraft.world.item.enchantment.Enchantments.UNBREAKING, stack);
                }
            }
        """.trimIndent()
        val enchOut = pass.migrateLegacyEnchantmentHelperCalls(enchInput)
        assertFalse(enchOut.contains("net.minecraft.world.item.enchantment.target"), enchOut)
        assertContains(enchOut, "target.registryAccess().lookup(net.minecraft.core.registries.Registries.ENCHANTMENT)")
        assertContains(enchOut, "net.neoforged.neoforge.common.CommonHooks.resolveLookup(net.minecraft.core.registries.Registries.ENCHANTMENT).getOrThrow(net.minecraft.world.item.enchantment.Enchantments.UNBREAKING)")

        val compInput = """
            package example;
            public class CompHelper {
                public String encode(net.minecraft.network.chat.Component c) {
                    return net.minecraft.network.chat.Component.Serializer.toJson(c);
                }
            }
        """.trimIndent()
        val compOut = pass.migrateLegacyComponentSerializationSource(compInput)
        assertFalse(compOut.contains("net.minecraft.network.chat.net.minecraft.network.chat"), compOut)
        assertContains(compOut, "net.minecraft.network.chat.ComponentSerialization.CODEC.encodeStart")
    }

    @Test
    fun `tick event phase handlers support or guards wrapping ifs and lambdas`() {
        val pass = StructuralRefactorPass()
        val source = """
            package example;
            import net.neoforged.neoforge.event.tick.PlayerTickEvent;
            import net.neoforged.neoforge.event.tick.ServerTickEvent;
            import net.neoforged.neoforge.client.event.ClientTickEvent;
            import net.neoforged.neoforge.common.NeoForge;
            public class TickGuards {
                public static void onPlayer(PlayerTickEvent.Post event) {
                    if (event.phase != net.neoforged.neoforge.event.TickEvent.Phase.END || event.getEntity() == null) {
                        return;
                    }
                    run();
                }
                public static void onServer(ServerTickEvent.Post event) {
                    if (event.phase != TickEvent.Phase.START || isBusy()) {
                        return;
                    }
                    run();
                }
                public static void hook() {
                    NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> {
                        if (e.phase == net.neoforged.neoforge.event.TickEvent.Phase.END) {
                            run();
                        }
                    });
                }
                private static boolean isBusy() { return false; }
                private static void run() {}
            }
        """.trimIndent()
        val out = pass.migrateUnsplitTickEventHandlers(source)
        assertFalse(out.contains(".phase"), out)
        assertContains(out, "if (event.getEntity() == null)")
        assertContains(out, "net.neoforged.neoforge.event.tick.ServerTickEvent.Pre event")
        assertContains(out, "if (isBusy())")
        assertContains(out, "run();")
    }

    @Test
    fun `nested and sibling simple channel migrates with collision-safe ids and cross file sends`() {
        val dir = Files.createTempDirectory("wave2-net")
        try {
            val netDir = dir.resolve("src/main/java/example/net")
            netDir.createDirectories()
            val channelA = netDir.resolve("AlphaNetworking.java")
            channelA.writeText(
                """
                package example.net;
                import net.minecraft.network.FriendlyByteBuf;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.server.level.ServerPlayer;
                import net.neoforged.neoforge.network.NetworkDirection;
                import net.neoforged.neoforge.network.NetworkRegistry;
                import net.neoforged.neoforge.network.PacketDistributor;
                import net.neoforged.neoforge.network.simple.SimpleChannel;
                import net.neoforged.neoforge.network.handling.IPayloadContext;
                public class AlphaNetworking {
                    private static final String PROTOCOL = "1";
                    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
                        ResourceLocation.fromNamespaceAndPath("example", "alpha"), () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);
                    public static void register() {
                        CHANNEL.registerMessage(0, StatePacket.class, StatePacket::encode, StatePacket::decode, StatePacket::handle);
                        CHANNEL.registerMessage(1, AlphaPackets.PingPacket.class, AlphaPackets.PingPacket::encode, AlphaPackets.PingPacket::decode, AlphaPackets.PingPacket::handle);
                    }
                    public static class StatePacket {
                        public final int value;
                        public StatePacket(int value) { this.value = value; }
                        public static void encode(StatePacket p, FriendlyByteBuf b) { b.writeInt(p.value); }
                        public static StatePacket decode(FriendlyByteBuf b) { return new StatePacket(b.readInt()); }
                        public static void handle(StatePacket p, IPayloadContext ctx) {
                            if (ctx.get().getDirection() != NetworkDirection.PLAY_TO_CLIENT) {
                                return;
                            }
                            ctx.enqueueWork(() -> {});
                        }
                    }
                }
                """.trimIndent()
            )
            val sibling = netDir.resolve("AlphaPackets.java")
            sibling.writeText(
                """
                package example.net;
                import net.minecraft.network.FriendlyByteBuf;
                import net.neoforged.neoforge.network.handling.IPayloadContext;
                public class AlphaPackets {
                    public static class PingPacket {
                        public final int n;
                        public PingPacket(int n) { this.n = n; }
                        public static void encode(PingPacket p, FriendlyByteBuf b) { b.writeInt(p.n); }
                        public static PingPacket decode(FriendlyByteBuf b) { return new PingPacket(b.readInt()); }
                        public static void handle(PingPacket p, IPayloadContext ctx) {
                            ctx.enqueueWork(() -> {});
                        }
                    }
                }
                """.trimIndent()
            )
            val channelB = netDir.resolve("BetaNetworking.java")
            channelB.writeText(
                """
                package example.net;
                import net.minecraft.network.FriendlyByteBuf;
                import net.minecraft.resources.ResourceLocation;
                import net.neoforged.neoforge.network.NetworkDirection;
                import net.neoforged.neoforge.network.NetworkRegistry;
                import net.neoforged.neoforge.network.simple.SimpleChannel;
                import net.neoforged.neoforge.network.handling.IPayloadContext;
                public class BetaNetworking {
                    private static final String PROTOCOL = "1";
                    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
                        ResourceLocation.fromNamespaceAndPath("example", "beta"), () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);
                    public static void register() {
                        CHANNEL.registerMessage(0, StatePacket.class, StatePacket::encode, StatePacket::decode, StatePacket::handle);
                    }
                    public static class StatePacket {
                        public final int value;
                        public StatePacket(int value) { this.value = value; }
                        public static void encode(StatePacket p, FriendlyByteBuf b) { b.writeInt(p.value); }
                        public static StatePacket decode(FriendlyByteBuf b) { return new StatePacket(b.readInt()); }
                        public static void handle(StatePacket p, IPayloadContext ctx) {
                            if (ctx.get().getDirection() != NetworkDirection.PLAY_TO_CLIENT) {
                                return;
                            }
                            ctx.enqueueWork(() -> {});
                        }
                    }
                }
                """.trimIndent()
            )
            val caller = netDir.resolve("Caller.java")
            caller.writeText(
                """
                package example.net;
                import net.minecraft.server.level.ServerPlayer;
                public class Caller {
                    public static void ping() {
                        AlphaNetworking.CHANNEL.sendToServer(new AlphaPackets.PingPacket(1));
                    }
                    public static void sync(ServerPlayer sp) {
                        BetaNetworking.CHANNEL.send(net.neoforged.neoforge.network.PacketDistributor.PLAYER.with(() -> sp), new BetaNetworking.StatePacket(2));
                    }
                }
                """.trimIndent()
            )
            StructuralRefactorPass().migrateKnownNestedSimpleChannelNetworking(dir, dryRun = false)
            val aOut = channelA.readText()
            val bOut = channelB.readText()
            val sOut = sibling.readText()
            val cOut = caller.readText()
            assertContains(aOut, "implements CustomPacketPayload")
            assertContains(aOut, "alpha_networking_state")
            assertContains(bOut, "beta_networking_state")
            assertFalse(aOut.contains("NetworkDirection"), aOut)
            assertFalse(aOut.contains("SimpleChannel"), aOut)
            assertContains(sOut, "implements CustomPacketPayload")
            assertContains(aOut, "AlphaPackets.PingPacket.TYPE")
            assertContains(cOut, "PacketDistributor.sendToServer(new AlphaPackets.PingPacket(1))")
            assertContains(cOut, "PacketDistributor.sendToPlayer(sp, new BetaNetworking.StatePacket(2))")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `mobeffect fqn sound ternary potionutils multiline vertexconsumer setleftpos and negated guard`() {
        val pass = StructuralRefactorPass()

        val effectOut = pass.migrateMobEffectHolderLookups(
            """
            package example;
            public class Eff {
                public void run(net.minecraft.world.entity.LivingEntity e, net.minecraft.resources.ResourceLocation id) {
                    var res = net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.get(id);
                    if (res != null) {
                        e.addEffect(new net.minecraft.world.effect.MobEffectInstance(res, 20, 0));
                    }
                    for (net.minecraft.world.effect.MobEffectInstance inst : e.getActiveEffects()) {
                        net.minecraft.resources.ResourceLocation k = net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getKey(inst.getEffect());
                    }
                }
            }
            """.trimIndent()
        )
        assertContains(effectOut, "MOB_EFFECT.getHolder(id).orElse(null)")
        assertContains(effectOut, "getKey(inst.getEffect().value())")

        val doomedSrc = """
            package example;
            public class Doomed {
                public void purge(net.minecraft.world.entity.LivingEntity e) {
                    java.util.List<net.minecraft.world.effect.MobEffect> doomed = new java.util.ArrayList<>();
                    for (net.minecraft.world.effect.MobEffectInstance inst : e.getActiveEffects()) {
                        net.minecraft.world.effect.MobEffect effect = inst.getEffect();
                        net.minecraft.resources.ResourceLocation k = net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getKey(effect);
                        if (k != null) {
                            doomed.add(effect);
                        }
                    }
                    for (net.minecraft.world.effect.MobEffect effect : doomed) {
                        e.removeEffect(effect);
                    }
                }
            }
        """.trimIndent()
        val doomedStep1 = pass.migrateMobEffectInstanceEffectAssignments(doomedSrc)
        val doomedStep2 = pass.migrateMobEffectEnhancedForHolderVariables(doomedStep1)
        val doomedStep3 = pass.migrateMobEffectHolderMethodBoundaries(doomedStep2, emptySet())
        val doomedOut = pass.migrateMobEffectHolderLookups(doomedStep3)
        assertContains(doomedOut, "java.util.List<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>> doomed")
        assertContains(doomedOut, "net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect = inst.getEffect();")
        assertContains(doomedOut, "getKey(effect.value())")
        assertContains(doomedOut, "for (net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect : doomed)")

        val soundOut = pass.migrateLegacyHolderSoundEventAssignments(
            """
            package example;
            public class Snd {
                public void play(int lvl) {
                    net.minecraft.sounds.SoundEvent snd = lvl >= 3
                        ? net.minecraft.sounds.SoundEvents.TRIDENT_RIPTIDE_3
                        : (lvl == 2 ? net.minecraft.sounds.SoundEvents.TRIDENT_RIPTIDE_2
                                    : net.minecraft.sounds.SoundEvents.TRIDENT_RIPTIDE_1);
                }
            }
            """.trimIndent()
        )
        assertContains(soundOut, "TRIDENT_RIPTIDE_3.value()")
        assertContains(soundOut, "TRIDENT_RIPTIDE_2.value()")
        assertContains(soundOut, "TRIDENT_RIPTIDE_1.value()")

        val potionOut = PotionUtilsStackCalls.migrate(
            """
            package example;
            import net.minecraft.world.item.ItemStack;
            public class Pot {
                public Object get(ItemStack stack) {
                    return net.minecraft.world.item.alchemy.PotionUtils
                        .getPotion(stack);
                }
            }
            """.trimIndent()
        )
        assertContains(potionOut, "DataComponents.POTION_CONTENTS")

        val vcOut = pass.migrateLegacyVertexConsumerImplementations(
            """
            package example.client;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            public class TintVertexConsumer implements VertexConsumer {
                private final VertexConsumer delegate;
                public TintVertexConsumer(VertexConsumer d) { this.delegate = d; }
                @Override public VertexConsumer vertex(double x, double y, double z) { return this; }
                @Override public VertexConsumer color(int r, int g, int b, int a) { return this; }
                @Override public VertexConsumer color(float r, float g, float b, float a) { return this; }
                @Override public VertexConsumer uv(float u, float v) { return this; }
                public VertexConsumer overlayCoords(int u, int v) { this.delegate.overlayCoords(u, v); return this; }
                @Override public VertexConsumer uv2(int u, int v) { return this; }
                @Override public VertexConsumer normal(float x, float y, float z) { return this; }
                public void endVertex() {}
                public void defaultColor(int r, int g, int b, int a) {}
                public void unsetDefaultColor() {}
            }
            """.trimIndent()
        )
        assertContains(vcOut, "addVertex(float x, float y, float z)")
        assertContains(vcOut, "setColor(int r, int g, int b, int a)")
        assertContains(vcOut, "setUv(float u, float v)")
        assertContains(vcOut, "setUv1(int u, int v)")
        assertContains(vcOut, "this.delegate.setUv1(u, v)")
        assertContains(vcOut, "setUv2(int u, int v)")
        assertContains(vcOut, "setNormal(float x, float y, float z)")
        assertFalse(vcOut.contains("endVertex"), vcOut)
        assertFalse(vcOut.contains("defaultColor"), vcOut)

        val listOut = pass.migrateSelectionListSetLeftPosCalls(
            """
            package example.client;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class MyScreen {
                private MyList list;
                public void init(int x) {
                    this.list.setLeftPos(x);
                }
                private static class MyList extends ObjectSelectionList<Object> {
                    MyList() { super(null, 0, 0, 0, 0); }
                }
            }
            """.trimIndent()
        )
        assertContains(listOut, "this.list.setX(x)")

        val toolOut = pass.migrateNegatedInstanceOfIsCorrectToolForDrops(
            """
            package example;
            import net.minecraft.world.item.DiggerItem;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.state.BlockState;
            public class ToolCheck {
                public boolean isSoft(ItemStack pick, BlockState st) {
                    if (pick.isEmpty() || !(pick.getItem() instanceof DiggerItem d)) {
                        return true;
                    }
                    return !d.isCorrectToolForDrops(st);
                }
            }
            """.trimIndent()
        )
        assertContains(toolOut, "!d.isCorrectToolForDrops(pick, st)")

        val arrowOut = pass.migrateArrowItemCreateArrow(
            """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ArrowItem;
            import net.minecraft.world.item.ItemStack;
            public class Bow {
                public void shoot(ItemStack ammo, LivingEntity shooter) {
                    if (ammo.isEmpty() || !(ammo.getItem() instanceof ArrowItem arrowItem)) {
                        return;
                    }
                    arrowItem.createArrow(shooter.level(), ammo, shooter);
                }
            }
            """.trimIndent()
        )
        assertContains(arrowOut, "arrowItem.createArrow(shooter.level(), ammo, shooter, null)")

        val finalizeDir = Files.createTempDirectory("wave2-finalize")
        try {
            val mobFile = finalizeDir.resolve("src/main/java/example/CustomMob.java")
            mobFile.parent.createDirectories()
            mobFile.writeText(
                """
                package example;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.world.DifficultyInstance;
                import net.minecraft.world.entity.MobSpawnType;
                import net.minecraft.world.entity.SpawnGroupData;
                import net.minecraft.world.level.ServerLevelAccessor;
                public class CustomMob {
                    public SpawnGroupData finalizeSpawn(ServerLevelAccessor level, DifficultyInstance difficulty, MobSpawnType type, SpawnGroupData data, CompoundTag tag) {
                        return data;
                    }
                }
                """.trimIndent()
            )
            pass.migrateCommonNeoForge121Apis(finalizeDir, dryRun = false)
            val finalizeOut = mobFile.readText()
            assertEquals(false, finalizeOut.contains("CompoundTag tag"), finalizeOut)
        } finally {
            finalizeDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `attribute modifier fqn 4arg constant name and removePermanentModifier`() {
        val pass = StructuralRefactorPass()
        val src = """
            package example;
            public class AttrMob {
                public static final String MOD_ID = "example";
                private static final java.util.UUID ARMOR_UUID = java.util.UUID.fromString("6c3d6d79-1d54-4a66-9c4b-9f0b0a5d7b31");
                private static final String ARMOR_NAME = "armor";
                public void update(net.minecraft.world.entity.ai.attributes.AttributeInstance attr) {
                    if (attr.removePermanentModifier(ARMOR_UUID)) {
                        attr.removeModifier(ARMOR_UUID);
                    }
                    attr.addTransientModifier(new net.minecraft.world.entity.ai.attributes.AttributeModifier(ARMOR_UUID, ARMOR_NAME, 1.0D, net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADDITION));
                }
            }
        """.trimIndent()
        val out = pass.migrateAttributeModifierResourceLocationIds(src, declaredModClassIdExpression = "AttrMob.MOD_ID")
        assertContains(out, "net.minecraft.resources.ResourceLocation ARMOR_UUID =")
        assertFalse(out.contains("removePermanentModifier"), out)
        assertContains(out, "new net.minecraft.world.entity.ai.attributes.AttributeModifier(ARMOR_UUID, 1.0D,")
    }
}
