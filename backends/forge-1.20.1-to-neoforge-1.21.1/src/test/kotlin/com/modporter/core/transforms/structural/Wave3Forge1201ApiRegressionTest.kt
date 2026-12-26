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

class Wave3Forge1201ApiRegressionTest {

    @Test
    fun `fqn new ResourceLocation channel migrates with balanced multiline send direction`() {
        val dir = Files.createTempDirectory("wave3-net")
        try {
            val netDir = dir.resolve("src/main/java/example/net")
            netDir.createDirectories()
            val channel = netDir.resolve("SampleNetworking.java")
            channel.writeText(
                """
                package example.net;
                import net.minecraft.network.FriendlyByteBuf;
                import net.neoforged.neoforge.network.NetworkRegistry;
                import net.neoforged.neoforge.network.simple.SimpleChannel;
                import net.neoforged.neoforge.network.handling.IPayloadContext;
                public class SampleNetworking {
                    private static final String PROTOCOL = "1";
                    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
                        new net.minecraft.resources.ResourceLocation("example", "sample"),
                        () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);
                    public static void register() {
                        CHANNEL.registerMessage(0, BigPacket.class, BigPacket::encode, BigPacket::decode, BigPacket::handle);
                    }
                    public static class BigPacket {
                        public final int a;
                        public BigPacket(int a) { this.a = a; }
                        public static void encode(BigPacket p, FriendlyByteBuf b) { b.writeInt(p.a); }
                        public static BigPacket decode(FriendlyByteBuf b) { return new BigPacket(b.readInt()); }
                        public static void handle(BigPacket p, IPayloadContext ctx) { ctx.enqueueWork(() -> {}); }
                    }
                }
                """.trimIndent()
            )
            val sender = netDir.resolve("Sender.java")
            sender.writeText(
                """
                package example.net;
                import net.minecraft.server.level.ServerPlayer;
                import net.neoforged.neoforge.network.PacketDistributor;
                public class Sender {
                    public static void send(ServerPlayer sp) {
                        PacketDistributor.sendToPlayer(sp, new SampleNetworking.BigPacket(Math.max(1, 2)));
                    }
                }
                """.trimIndent()
            )
            StructuralRefactorPass().migrateKnownNestedSimpleChannelNetworking(dir, dryRun = false)
            val out = channel.readText()
            assertContains(out, "implements CustomPacketPayload")
            assertContains(out, "registrar.playToClient(")
            assertFalse(out.contains("SimpleChannel"), out)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `wave3 enchantment food nbt cloud saveddata and attribute rules migrate cleanly`() {
        val pass = StructuralRefactorPass()
        val enchOut = pass.migrateStandaloneEnchantmentDoPostHurtEffects(
            pass.applyWave3Forge1201Migrations(
                """
                package example;
                import net.minecraft.core.registries.BuiltInRegistries;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.enchantment.Enchantment;
                import net.minecraft.world.item.enchantment.EnchantmentHelper;
                public class Ench {
                    private static Enchantment cached;
                    public int run(ItemStack stack, LivingEntity target, LivingEntity attacker, ResourceLocation id) {
                        Enchantment e = BuiltInRegistries.ENCHANTMENT.get(id);
                        cached = BuiltInRegistries.ENCHANTMENT.get(id);
                        EnchantmentHelper.doPostHurtEffects(target, attacker);
                        return EnchantmentHelper.getRiptide(stack);
                    }
                }
                """.trimIndent()
            )
        )
        assertContains(enchOut, "private static net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> cached;")
        assertContains(enchOut, "net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> e = net.neoforged.neoforge.common.CommonHooks.resolveLookup")
        assertContains(enchOut, "EnchantmentHelper.doPostAttackEffects(modporterPostSl, target, target.damageSources().mobAttack(attacker))")
        assertContains(enchOut, "Enchantments.RIPTIDE")

        val miscOut = pass.applyWave3Forge1201Migrations(
            """
            package example;
            import java.io.File;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.NbtAccounter;
            import net.minecraft.nbt.NbtIo;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.entity.AreaEffectCloud;
            import net.minecraft.world.entity.ai.attributes.AttributeModifier;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.DiggerItem;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.saveddata.SavedData;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.item.alchemy.PotionContents;
            import com.mojang.datafixers.util.Pair;
            public class Misc {
                public void check(ItemStack s, FoodProperties fp, File f, BlockState st, AreaEffectCloud cloud, AttributeModifier mod, ServerLevel lvl) throws Exception {
                    boolean ed = s.isEdible();
                    double sat = fp.getSaturationModifier();
                    for (Pair<MobEffectInstance, Float> p : fp.effects()) {
                        if (p.getSecond() > 0) { var inst = p.getFirst(); }
                    }
                    CompoundTag t = NbtIo.readCompressed(f, NbtAccounter.unlimitedHeap());
                    boolean ok = s.getItem() instanceof DiggerItem && ((DiggerItem) s.getItem()).isCorrectToolForDrops(st);
                    cloud.setPotion(s.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY).potion().orElse(null));
                    String n = mod.getName();
                    lvl.getDataStorage().computeIfAbsent(LOADER, SUPPLIER, "data");
                }
                private static final java.util.function.Function<CompoundTag, SavedData> LOADER = null;
                private static final java.util.function.Supplier<SavedData> SUPPLIER = null;
            }
            """.trimIndent()
        )
        assertContains(miscOut, "s.has(net.minecraft.core.component.DataComponents.FOOD)")
        assertContains(miscOut, "fp.saturation()")
        assertContains(miscOut, "FoodProperties.PossibleEffect p")
        assertContains(miscOut, "p.probability()")
        assertContains(miscOut, "p.effect()")
        assertContains(miscOut, "readCompressed(f.toPath()")
        assertContains(miscOut, "s.isCorrectToolForDrops(st)")
        assertContains(miscOut, "cloud.setPotionContents(")
        assertContains(miscOut, "mod.id().toString()")
        assertContains(miscOut, "SavedData.Factory<>")

        val textDir = Files.createTempDirectory("wave3-text")
        try {
            val f = textDir.resolve("src/main/java/example/Txt.java")
            f.parent.createDirectories()
            f.writeText(
                """
                package example;
                public class Txt {
                    public void f(Object a, Object b, net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent e) {
                        var t = net.neoforged.neoforge.registries.ForgeRegistries
                            .ENTITY_TYPES.getValue(null);
                        boolean same = net.neoforged.neoforge.items.ItemHandlerHelper.canItemStacksStack(null, null);
                        e.setShieldTakesDamage(false);
                        CombatManeuver.begin(id);
                    }
                }
                """.trimIndent()
            )
            TextReplacementPass(MappingDatabase.load("/mappings/forge2neo")).apply(textDir)
            val res = f.readText()
            assertContains(res, "BuiltInRegistries.ENTITY_TYPE.get(null)")
            assertContains(res, "ItemStack.isSameItemSameComponents(null, null)")
            assertContains(res, "e.setShieldDamage(0.0F)")
            assertContains(res, "CombatManeuver.begin(id);")
            assertFalse(res.contains("Tesselator.getInstance().begin(id)"), res)
        } finally {
            textDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `paired projectile doPostHurtEffects and doPostDamageEffects defer to paired rule`() {
        val pass = StructuralRefactorPass()
        val src = """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.projectile.AbstractArrow;
            import net.minecraft.world.item.enchantment.EnchantmentHelper;
            public abstract class Spear extends AbstractArrow {
                void afterHit(LivingEntity target, Entity owner) {
                    DamageSource source = this.damageSources().generic();
                    if (owner instanceof LivingEntity) {
                        EnchantmentHelper.doPostHurtEffects(target, owner);
                        EnchantmentHelper.doPostDamageEffects((LivingEntity) owner, target);
                    }
                }
            }
        """.trimIndent()
        assertEquals(src, pass.migrateStandaloneEnchantmentDoPostHurtEffects(pass.applyWave3Forge1201Migrations(src)))
        val pairedOut = pass.migrateLegacyProjectileEnchantmentPostEffectsSource(pass.applyWave3Forge1201Migrations(src))
        assertContains(pairedOut, "EnchantmentHelper.doPostAttackEffectsWithItemSource(")
        assertFalse(pairedOut.contains("doPostDamageEffects"), pairedOut)
    }

    @Test
    fun `migrateEntityEffectParticleArg wraps bare particle args without double wrapping`() {
        val pass = StructuralRefactorPass()
        val src = """
            package example;
            import net.minecraft.core.particles.ColorParticleOption;
            import net.minecraft.core.particles.ParticleType;
            import net.minecraft.core.particles.ParticleTypes;
            import net.minecraft.world.level.Level;
            public class Particles {
                void spawn(Level level, double x, double y, double z, float r, float g, float b, ParticleType<?> type) {
                    level.addParticle(ParticleTypes.ENTITY_EFFECT, x, y, z, 0.0D, 0.0D, 0.0D);
                    level.addParticle(ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, r, g, b), x, y, z, 0.0D, 0.0D, 0.0D);
                    boolean same = type == ParticleTypes.ENTITY_EFFECT;
                    ParticleType<ColorParticleOption> raw = ParticleTypes.ENTITY_EFFECT;
                    String k = getKey(ParticleTypes.ENTITY_EFFECT);
                }
                String getKey(Object o) { return ""; }
            }
        """.trimIndent()
        val out = pass.migrateEntityEffectParticleArg(src)
        assertContains(out, "level.addParticle(net.minecraft.core.particles.ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, -1), x, y, z, 0.0D, 0.0D, 0.0D);")
        assertContains(out, "ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, r, g, b)")
        assertContains(out, "boolean same = type == ParticleTypes.ENTITY_EFFECT;")
        assertContains(out, "ParticleType<ColorParticleOption> raw = ParticleTypes.ENTITY_EFFECT;")
        assertContains(out, "String k = getKey(ParticleTypes.ENTITY_EFFECT);")
    }

    @Test
    fun `legacy api contracts rewrite Entity this_level while preserving anonymous non-Entity subclasses`() {
        val dir = Files.createTempDirectory("legacy-api-anon-level")
        try {
            val f = dir.resolve("src/main/java/example/MyMob.java")
            f.parent.createDirectories()
            f.writeText(
                """
                package example;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.entity.Mob;
                import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
                import net.minecraft.world.entity.ai.navigation.PathNavigation;
                import net.minecraft.world.level.Level;
                public class MyMob extends Mob {
                    protected MyMob() { super(null, null); }
                    boolean clientCheck() {
                        return this.level.isClientSide();
                    }
                    PathNavigation makeNav(Level level) {
                        return new FlyingPathNavigation(this, this.level) {
                            public boolean isStableDestination(BlockPos pos) {
                                return !this.level.getBlockState(pos.below()).isAir();
                            }
                        };
                    }
                }
                """.trimIndent()
            )
            LegacyApiContracts121.migrate(StructuralRefactorPass(), dir, { "example.compat" }, dryRun = false)
            val out = f.readText()
            assertContains(out, "return this.level().isClientSide();")
            assertContains(out, "new FlyingPathNavigation(this, this.level())")
            assertContains(out, "return !this.level.getBlockState(pos.below()).isAir();")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
