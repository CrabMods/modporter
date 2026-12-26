package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ServerAndDatagenContracts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612Pass5Batch3Test {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, value: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun runPass(
        apiStubs: Map<String, String>,
        projectFiles: Map<String, String>,
        subDir: String
    ): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val caseDir = temp.resolve(subDir)
        val sdk = caseDir.resolve("sdk")
        val proj = caseDir.resolve("proj")
        put(proj, "gradle.properties", "mod_id=example\n")
        put(proj, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n")
        apiStubs.forEach { (k, v) -> put(sdk, k, v) }
        projectFiles.forEach { (k, v) -> put(proj, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(sdk, config))
        solver.add(JavaParserTypeSolver(proj.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val pass = Neo2612ApiTypesPass(
            context = context,
            configuration = { config },
            types = { solver },
            mixins = Neo2612GeneratedMixins()
        )
        return proj to pass.apply(proj)
    }

    @Test
    fun `bridges Entity lerpMotion, awardKillScore, ServerLevel drops, lastHurtByPlayerTime, and rotOffs`() {
        val api = mapOf(
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
            "net/minecraft/world/entity/EquipmentSlot.java" to "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND }",
            "net/minecraft/world/entity/item/ItemEntity.java" to "package net.minecraft.world.entity.item; public class ItemEntity {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 { public Vec3(double x, double y, double z) {} }",
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.damagesource.DamageSource;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.phys.Vec3;
                public class Entity {
                    public Level level() { return null; }
                    public void lerpMotion(double x, double y, double z) {}
                    public void awardKillScore(Entity e, int s, DamageSource src) {}
                    public Iterable<ItemStack> getArmorSlots() { return null; }
                    public Vec3 getLeashOffset() { return null; }
                }
            """,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.damagesource.DamageSource;
                import net.minecraft.world.item.ItemStack;
                public class LivingEntity extends Entity {
                    protected int lastHurtByPlayerTime;
                    public float rotOffs;
                    protected boolean shouldDropLoot() { return true; }
                    protected void dropFromLootTable(DamageSource s, boolean hit) {}
                    protected void dropEquipment() {}
                    protected void dropExperience(Entity killer) {}
                    public Iterable<ItemStack> getHandSlots() { return null; }
                }
            """,
            "net/minecraft/world/entity/Mob.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.entity.item.ItemEntity;
                public class Mob extends LivingEntity {
                    protected void pickUpItem(ItemEntity item) {}
                    protected float getEquipmentDropChance(EquipmentSlot slot) { return 0.085F; }
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/CustomEntities.java" to """
                    package com.example;
                    import net.minecraft.world.damagesource.DamageSource;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.EquipmentSlot;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.Mob;
                    import net.minecraft.world.entity.item.ItemEntity;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.phys.Vec3;
                    public class CustomEntities {
                        public static class NonEntity {
                            public void lerpMotion(double x, double y, double z) {}
                        }
                        public static class MyMob extends Mob {
                            @Override
                            public void lerpMotion(double x, double y, double z) {
                                super.lerpMotion(x, y, z);
                            }
                            @Override
                            public void awardKillScore(Entity e, int score, DamageSource src) {
                                super.awardKillScore(e, score, src);
                            }
                            @Override
                            protected float getEquipmentDropChance(EquipmentSlot slot) {
                                return slot == EquipmentSlot.MAINHAND ? 0.5F : super.getEquipmentDropChance(slot);
                            }
                            public void dieLogic(DamageSource src, Entity killer, ItemEntity item, LivingEntity other, NonEntity ne) {
                                ne.lerpMotion(1.0, 2.0, 3.0);
                                other.lerpMotion(1.0, 2.0, 3.0);
                                this.rotOffs = 1.0F;
                                if (this.shouldDropLoot() && lastHurtByPlayerTime > 0) {
                                    this.dropFromLootTable(src, true);
                                    this.dropEquipment();
                                    this.dropExperience(killer);
                                    this.pickUpItem(item);
                                }
                                for (ItemStack st : other.getHandSlots()) {}
                            }
                        }
                        public static class MyPart extends Entity {
                            @Override
                            public Iterable<ItemStack> getArmorSlots() { return java.util.List.of(); }
                            @Override
                            public Vec3 getLeashOffset() { return new Vec3(0, 0, 0); }
                        }
                    }
                """
            ),
            "entity-batch3"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/CustomEntities.java").readText()
        assertTrue(out.contains("public void lerpMotion(net.minecraft.world.phys.Vec3 modporterMotion)"), out)
        assertTrue(out.contains("super.lerpMotion(new net.minecraft.world.phys.Vec3(x, y, z))"), out)
        assertTrue(out.contains("other.lerpMotion(new net.minecraft.world.phys.Vec3(1.0, 2.0, 3.0))"), out)
        assertTrue(out.contains("ne.lerpMotion(1.0, 2.0, 3.0)"), out)
        assertTrue(out.contains("public void awardKillScore(net.minecraft.world.entity.Entity modporterVictim, net.minecraft.world.damagesource.DamageSource modporterSource)"), out)
        assertTrue(out.contains("super.awardKillScore(e, src)"), out)
        assertTrue(out.contains("super.getDropChances().byEquipment(slot)"), out)
        assertTrue(out.contains("public net.minecraft.world.entity.DropChances getDropChances()"), out)
        assertTrue(out.contains("lastHurtByPlayerMemoryTime > 0"), out)
        assertFalse(out.contains("this.rotOffs"), out)
        assertTrue(out.contains("this.shouldDropLoot((net.minecraft.server.level.ServerLevel) this.level())"), out)
        assertTrue(out.contains("this.dropFromLootTable((net.minecraft.server.level.ServerLevel) this.level(), src, true)"), out)
        assertTrue(out.contains("this.dropEquipment((net.minecraft.server.level.ServerLevel) this.level())"), out)
        assertTrue(out.contains("this.dropExperience((net.minecraft.server.level.ServerLevel) this.level(), killer)"), out)
        assertTrue(out.contains("this.pickUpItem((net.minecraft.server.level.ServerLevel) this.level(), item)"), out)
        assertTrue(out.contains("LegacyEntityWorldBridge.getHandSlots(other)"), out)
        assertFalse(out.contains("@Override\n            public Iterable<ItemStack> getArmorSlots()"), out)
        assertFalse(out.contains("@Override\n            public Vec3 getLeashOffset()"), out)
    }

    @Test
    fun `bridges NeutralMob callers, TargetingConditions test, getNearbyEntities, CommonHooks, PathNavigation, FollowBoatGoal, Squid, and Player interactOn`() {
        val api = mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraft/world/InteractionHand.java" to "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }",
            "net/minecraft/world/InteractionResult.java" to "package net.minecraft.world; public enum InteractionResult { PASS }",
            "net/minecraft/world/level/EntityGetter.java" to """
                package net.minecraft.world.level;
                import java.util.List;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.ai.targeting.TargetingConditions;
                import net.minecraft.world.phys.AABB;
                public interface EntityGetter {
                    <T extends LivingEntity> List<T> getNearbyEntities(Class<T> c, TargetingConditions t, LivingEntity o, AABB b);
                }
            """,
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level implements EntityGetter { public <T extends net.minecraft.world.entity.LivingEntity> java.util.List<T> getNearbyEntities(Class<T> c, net.minecraft.world.entity.ai.targeting.TargetingConditions t, net.minecraft.world.entity.LivingEntity o, net.minecraft.world.phys.AABB b) { return null; } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/entity/PathfinderMob.java" to "package net.minecraft.world.entity; public class PathfinderMob extends LivingEntity {}",
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player;
                import net.minecraft.world.InteractionHand;
                import net.minecraft.world.InteractionResult;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.entity.LivingEntity;
                public class Player extends LivingEntity {
                    public InteractionResult interactOn(Entity e, InteractionHand h) { return InteractionResult.PASS; }
                }
            """,
            "net/minecraft/world/entity/NeutralMob.java" to """
                package net.minecraft.world.entity;
                public interface NeutralMob {
                    int getRemainingPersistentAngerTime();
                    void setRemainingPersistentAngerTime(int t);
                }
            """,
            "net/minecraft/world/entity/animal/Bee.java" to "package net.minecraft.world.entity.animal; import net.minecraft.world.entity.*; public class Bee extends LivingEntity implements NeutralMob { public int getRemainingPersistentAngerTime() { return 0; } public void setRemainingPersistentAngerTime(int t) {} }",
            "net/minecraft/world/entity/animal/Squid.java" to "package net.minecraft.world.entity.animal; import net.minecraft.world.entity.*; public class Squid extends LivingEntity { public void setMovementVector(float x, float y, float z) {} }",
            "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to """
                package net.minecraft.world.entity.ai.targeting;
                import net.minecraft.world.entity.LivingEntity;
                public class TargetingConditions {
                    public static TargetingConditions forNonCombat() { return new TargetingConditions(); }
                    public boolean test(LivingEntity a, LivingEntity b) { return false; }
                }
            """,
            "net/minecraft/world/entity/ai/goal/Goal.java" to "package net.minecraft.world.entity.ai.goal; public abstract class Goal {}",
            "net/minecraft/world/entity/ai/goal/FollowBoatGoal.java" to "package net.minecraft.world.entity.ai.goal; import net.minecraft.world.entity.PathfinderMob; public class FollowBoatGoal extends Goal { public FollowBoatGoal(PathfinderMob m) {} }",
            "net/minecraft/world/entity/ai/navigation/PathNavigation.java" to "package net.minecraft.world.entity.ai.navigation; public abstract class PathNavigation {}",
            "net/minecraft/world/entity/ai/navigation/GroundPathNavigation.java" to "package net.minecraft.world.entity.ai.navigation; public class GroundPathNavigation extends PathNavigation {}",
            "net/neoforged/neoforge/common/CommonHooks.java" to "package net.neoforged.neoforge.common; import net.minecraft.core.BlockPos; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.level.Level; public class CommonHooks { public static boolean canEntityDestroy(Level l, BlockPos p, LivingEntity e) { return true; } }"
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/AiCases.java" to """
                    package com.example;
                    import java.util.List;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.entity.PathfinderMob;
                    import net.minecraft.world.entity.ai.goal.FollowBoatGoal;
                    import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
                    import net.minecraft.world.entity.ai.navigation.PathNavigation;
                    import net.minecraft.world.entity.ai.targeting.TargetingConditions;
                    import net.minecraft.world.entity.animal.Bee;
                    import net.minecraft.world.entity.animal.Squid;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.phys.AABB;
                    import net.neoforged.neoforge.common.CommonHooks;
                    public class AiCases {
                        private static final TargetingConditions PRED = TargetingConditions.forNonCombat();
                        public static class DirectNav extends PathNavigation {}
                        public static class GroundNav extends GroundPathNavigation {}
                        public void run(Level level, BlockPos pos, Bee bee, Squid squid, PathfinderMob mob, Player player, LivingEntity target, AABB box) {
                            if (bee.getRemainingPersistentAngerTime() > 0) {
                                bee.setRemainingPersistentAngerTime(100);
                            }
                            if (PRED.test(mob, target) && CommonHooks.canEntityDestroy(level, pos, mob)) {
                                List<LivingEntity> found = level.getNearbyEntities(LivingEntity.class, PRED, mob, box);
                                squid.setMovementVector(1.0F, 2.0F, 3.0F);
                                new FollowBoatGoal(mob);
                                player.interactOn(target, InteractionHand.MAIN_HAND);
                            }
                        }
                    }
                """
            ),
            "ai-batch3"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/AiCases.java").readText()
        assertTrue(out.contains("LegacyEntityWorldBridge.getRemainingPersistentAngerTime(bee)"), out)
        assertTrue(out.contains("LegacyEntityWorldBridge.setRemainingPersistentAngerTime(bee, 100)"), out)
        assertTrue(out.contains("LegacyEntityWorldBridge.testTargeting(PRED, mob, target)"), out)
        assertTrue(out.contains("LegacyEntityWorldBridge.canEntityDestroy(level, pos, mob)"), out)
        assertTrue(out.contains("LegacyEntityWorldBridge.getNearbyEntities(level, LivingEntity.class, PRED, mob, box)"), out)
        assertTrue(out.contains("LegacyEntityWorldBridge.setSquidMovementVector(squid, 1.0F, 2.0F, 3.0F)"), out)
        assertTrue(out.contains("new com.modporter.generated.example.v2612.compat.LegacyFollowBoatGoal(mob)"), out)
        assertTrue(out.contains("player.interactOn(target, InteractionHand.MAIN_HAND, net.minecraft.world.phys.Vec3.ZERO)"), out)
        val norm = out.replace("\r\n", "\n")
        assertTrue(norm.contains("DirectNav extends PathNavigation {\n\n        @Override\n        public boolean canNavigateGround()"), out)
        assertFalse(norm.contains("GroundNav extends GroundPathNavigation {\n\n        @Override"), out)
        val bridge = proj.resolve("src/main/java/com/modporter/generated/example/v2612/compat/LegacyEntityWorldBridge.java").readText()
        assertTrue(bridge.contains("LegacySquidMovementAccessor"), bridge)
        assertFalse(bridge.contains("java.lang.reflect"), bridge)
        assertTrue(proj.resolve("src/main/java/com/modporter/generated/example/v2612/compat/LegacyFollowBoatGoal.java").exists())
    }

    @Test
    fun `bridges non-Override block callbacks, hasPostProcess, STABLE_SHAPE, lazy tag Ingredient, NbtUtils BlockPos, and DispensibleContainerItem`() {
        val api = mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; import net.minecraft.world.entity.Entity; public class Player extends Entity {}",
            "net/minecraft/world/phys/BlockHitResult.java" to "package net.minecraft.world.phys; public class BlockHitResult {}",
            "net/minecraft/world/phys/shapes/VoxelShape.java" to "package net.minecraft.world.phys.shapes; public class VoxelShape {}",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
                package net.minecraft.world.level.block.state;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.level.BlockGetter;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.level.block.Block;
                public abstract class BlockBehaviour {
                    public interface StatePredicate { boolean test(BlockState s, BlockGetter g, BlockPos p); }
                    public static class Properties {
                        public static Properties of() { return new Properties(); }
                        public Properties hasPostProcess(StatePredicate p) { return this; }
                    }
                    public BlockBehaviour(Properties p) {}
                    protected void entityInside(BlockState s, Level l, BlockPos p, Entity e) {}
                    protected void neighborChanged(BlockState s, Level l, BlockPos p, Block b, BlockPos f, boolean m) {}
                }
            """,
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; import net.minecraft.world.level.block.state.BlockBehaviour; public class Block extends BlockBehaviour { public Block(Properties p) { super(p); } }",
            "net/minecraft/world/level/block/LiquidBlock.java" to "package net.minecraft.world.level.block; import net.minecraft.world.phys.shapes.VoxelShape; public class LiquidBlock extends Block { public static final VoxelShape STABLE_SHAPE = null; public LiquidBlock(Properties p) { super(p); } }",
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; import net.minecraft.tags.TagKey; import net.minecraft.world.item.Item; public class Ingredient { public static Ingredient of(TagKey<Item> t) { return null; } }",
            "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag {}",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag { public void put(String k, Tag v) {} }",
            "net/minecraft/nbt/NbtUtils.java" to "package net.minecraft.nbt; import java.util.Optional; import net.minecraft.core.BlockPos; public class NbtUtils { public static Optional<BlockPos> readBlockPos(CompoundTag c, String k) { return Optional.empty(); } public static Tag writeBlockPos(BlockPos p) { return null; } }",
            "net/minecraft/world/item/DispensibleContainerItem.java" to """
                package net.minecraft.world.item;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.entity.player.Player;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.phys.BlockHitResult;
                public interface DispensibleContainerItem {
                    boolean emptyContents(Player p, Level l, BlockPos pos, BlockHitResult hit);
                    default void checkExtraContent(Player p, Level l, ItemStack s, BlockPos pos) {}
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/BlockAndItemCases.java" to """
                    package com.example;
                    import java.util.Optional;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.NbtUtils;
                    import net.minecraft.tags.TagKey;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.DispensibleContainerItem;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.crafting.Ingredient;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.LiquidBlock;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.phys.BlockHitResult;
                    import net.minecraft.world.phys.shapes.VoxelShape;
                    public class BlockAndItemCases {
                        public static final TagKey<Item> FOOD_TAG = null;
                        private static final Ingredient TEMPT = Ingredient.of(FOOD_TAG);
                        public Ingredient tempt() { return TEMPT; }
                        public static class SlimeLikeBlock extends Block {
                            public SlimeLikeBlock() {
                                super(BlockBehaviour.Properties.of().hasPostProcess((s, g, p) -> true));
                            }
                            public void entityInside(BlockState s, Level l, BlockPos p, Entity e) {
                                super.entityInside(s, l, p, e);
                            }
                            public void neighborChanged(BlockState s, Level l, BlockPos p, Block b, BlockPos from, boolean m) {
                                super.neighborChanged(s, l, p, b, from, m);
                            }
                        }
                        public static class CustomBucket implements DispensibleContainerItem {
                            @Override
                            public boolean emptyContents(Player p, Level l, BlockPos pos, BlockHitResult hit) { return false; }
                            @Override
                            public void checkExtraContent(Player p, Level l, ItemStack s, BlockPos pos) {}
                        }
                        public VoxelShape shape() { return LiquidBlock.STABLE_SHAPE; }
                        public Optional<BlockPos> io(CompoundTag c, BlockPos p) {
                            c.put("P", NbtUtils.writeBlockPos(p));
                            return NbtUtils.readBlockPos(c, "P");
                        }
                    }
                """
            ),
            "block-item-batch3"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/BlockAndItemCases.java").readText()
        assertTrue(out.contains("LegacyEntityWorldBridge.ingredientOf(FOOD_TAG)"), out)
        assertTrue(out.contains(".postProcess(") && out.contains("BlockBehaviour.StatePredicate"), out)
        assertTrue(out.contains("InsideBlockEffectApplier"), out)
        assertTrue(out.contains("net.minecraft.world.level.redstone.Orientation"), out)
        assertTrue(out.contains("net.minecraft.world.level.block.Block.column(16.0, 0.0, 8.0)"), out)
        assertTrue(out.contains("LegacyNbtUuids.writeBlockPos(p)"), out)
        assertTrue(out.contains("LegacyNbtUuids.readBlockPos(c, \"P\")"), out)
        assertTrue(out.contains("public boolean emptyContents(net.minecraft.world.entity.@org.jspecify.annotations.Nullable LivingEntity"), out)
        assertTrue(out.contains("public void checkExtraContent(net.minecraft.world.entity.@org.jspecify.annotations.Nullable LivingEntity"), out)
        val nbtHelper = proj.resolve("src/main/java/com/modporter/generated/example/v2612/nbt/LegacyNbtUuids.java").readText()
        assertTrue(nbtHelper.contains("readBlockPos(CompoundTag tag, String key)"), nbtHelper)
        assertTrue(nbtHelper.contains("writeBlockPos(net.minecraft.core.BlockPos pos)"), nbtHelper)
    }

    @Test
    fun `MultifaceBlock createBlockStateDefinition deduplicates WATERLOGGED without stripping non-super or custom properties`() {
        val stubs = mapOf(
            "net/minecraft/world/level/block/SimpleWaterloggedBlock.java" to "package net.minecraft.world.level.block; public interface SimpleWaterloggedBlock {}",
            "net/minecraft/world/level/block/state/properties/Property.java" to "package net.minecraft.world.level.block.state.properties; public class Property<T extends Comparable<T>> {}",
            "net/minecraft/world/level/block/state/properties/BooleanProperty.java" to "package net.minecraft.world.level.block.state.properties; public class BooleanProperty extends Property<Boolean> { public static BooleanProperty create(String n) { return new BooleanProperty(); } }",
            "net/minecraft/world/level/block/state/properties/IntegerProperty.java" to "package net.minecraft.world.level.block.state.properties; public class IntegerProperty extends Property<Integer> { public static IntegerProperty create(String n, int min, int max) { return new IntegerProperty(); } }",
            "net/minecraft/world/level/block/state/properties/BlockStateProperties.java" to "package net.minecraft.world.level.block.state.properties; public class BlockStateProperties { public static final BooleanProperty WATERLOGGED = BooleanProperty.create(\"waterlogged\"); public static final IntegerProperty AGE_3 = IntegerProperty.create(\"age\", 0, 3); }",
            "net/minecraft/world/level/block/state/StateDefinition.java" to """
                package net.minecraft.world.level.block.state;
                import net.minecraft.world.level.block.state.properties.Property;
                public class StateDefinition<O, S> {
                    public static class Builder<O, S> {
                        public Builder<O, S> add(Property<?>... properties) { return this; }
                    }
                }
            """.trimIndent(),
            "net/minecraft/world/level/block/MultifaceBlock.java" to """
                package net.minecraft.world.level.block;
                import net.minecraft.world.level.block.state.BlockState;
                import net.minecraft.world.level.block.state.StateDefinition;
                public class MultifaceBlock extends Block implements SimpleWaterloggedBlock {
                    public static final net.minecraft.world.level.block.state.properties.BooleanProperty WATERLOGGED = net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;
                    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {}
                }
            """.trimIndent()
        )
        val fixture = blockMigrationFixture(
            temp,
            "multiface-waterlogged",
            stubs + mapOf(
                "example/SprayMultiface.java" to """
                    package example;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.MultifaceBlock;
                    import net.minecraft.world.level.block.SimpleWaterloggedBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.block.state.StateDefinition;
                    import net.minecraft.world.level.block.state.properties.BlockStateProperties;
                    import net.minecraft.world.level.block.state.properties.BooleanProperty;
                    import net.minecraft.world.level.block.state.properties.IntegerProperty;
                    public class SprayMultiface extends MultifaceBlock implements SimpleWaterloggedBlock {
                        public static final IntegerProperty AGE = BlockStateProperties.AGE_3;
                        private static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;
                        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> definition) {
                            super.createBlockStateDefinition(definition);
                            definition.add(WATERLOGGED, AGE);
                        }
                        public boolean keepField(BooleanProperty p) { return p == WATERLOGGED; }
                    }
                """.trimIndent(),
                "example/SoleAndChainedMultiface.java" to """
                    package example;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.MultifaceBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.block.state.StateDefinition;
                    import net.minecraft.world.level.block.state.properties.BlockStateProperties;
                    import net.minecraft.world.level.block.state.properties.IntegerProperty;
                    public class SoleAndChainedMultiface extends MultifaceBlock {
                        public static final IntegerProperty AGE = BlockStateProperties.AGE_3;
                        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
                            super.createBlockStateDefinition(builder);
                            builder.add(BlockStateProperties.WATERLOGGED);
                            builder.add(BlockStateProperties.WATERLOGGED).add(AGE);
                        }
                    }
                """.trimIndent(),
                "example/PlainWaterloggedBlock.java" to """
                    package example;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.block.state.StateDefinition;
                    import net.minecraft.world.level.block.state.properties.BlockStateProperties;
                    import net.minecraft.world.level.block.state.properties.BooleanProperty;
                    import net.minecraft.world.level.block.state.properties.IntegerProperty;
                    public class PlainWaterloggedBlock extends Block {
                        private static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;
                        public static final IntegerProperty AGE = BlockStateProperties.AGE_3;
                        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
                            builder.add(WATERLOGGED, AGE);
                        }
                    }
                """.trimIndent(),
                "example/NoSuperMultiface.java" to """
                    package example;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.MultifaceBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.block.state.StateDefinition;
                    import net.minecraft.world.level.block.state.properties.BlockStateProperties;
                    import net.minecraft.world.level.block.state.properties.BooleanProperty;
                    public class NoSuperMultiface extends MultifaceBlock {
                        private static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;
                        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
                            builder.add(WATERLOGGED);
                        }
                    }
                """.trimIndent(),
                "example/CustomPropMultiface.java" to """
                    package example;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.MultifaceBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.block.state.StateDefinition;
                    import net.minecraft.world.level.block.state.properties.BooleanProperty;
                    public class CustomPropMultiface extends MultifaceBlock {
                        private static final BooleanProperty CUSTOM = BooleanProperty.create("custom");
                        protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
                            super.createBlockStateDefinition(builder);
                            builder.add(CUSTOM);
                        }
                    }
                """.trimIndent()
            )
        )

        val contracts = Neo2612ServerAndDatagenContracts()
        val exampleUnits = fixture.units.filter { it.packageDeclaration.orElse(null)?.nameAsString == "example" }
        val plainBefore = fixture.printed()[fixture.units.indexOfFirst { "class PlainWaterloggedBlock" in it.toString() }]
        val noSuperBefore = fixture.printed()[fixture.units.indexOfFirst { "class NoSuperMultiface" in it.toString() }]
        val customBefore = fixture.printed()[fixture.units.indexOfFirst { "class CustomPropMultiface" in it.toString() }]

        for (unit in exampleUnits) {
            contracts.plan(fixture.root, unit, fixture.solver).forEach { (_, apply) -> apply() }
        }
        val printed = fixture.printed()
        val sprayUnitIdx = fixture.units.indexOfFirst { "class SprayMultiface" in it.toString() }
        val sprayOut = printed[sprayUnitIdx]
        assertPrintMatches(fixture.units[sprayUnitIdx], sprayOut)
        assertContains(sprayOut, "definition.add(AGE);")
        assertContains(sprayOut, "private static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;")
        assertContains(sprayOut, "return p == WATERLOGGED;")

        val chainedUnitIdx = fixture.units.indexOfFirst { "class SoleAndChainedMultiface" in it.toString() }
        val chainedOut = printed[chainedUnitIdx]
        assertPrintMatches(fixture.units[chainedUnitIdx], chainedOut)
        assertFalse("builder.add(BlockStateProperties.WATERLOGGED)" in chainedOut, chainedOut)
        assertContains(chainedOut, "builder.add(AGE);")

        assertEquals(plainBefore, printed[fixture.units.indexOfFirst { "class PlainWaterloggedBlock" in it.toString() }])
        assertEquals(noSuperBefore, printed[fixture.units.indexOfFirst { "class NoSuperMultiface" in it.toString() }])
        assertEquals(customBefore, printed[fixture.units.indexOfFirst { "class CustomPropMultiface" in it.toString() }])

        // Idempotent rerun produces zero actions and stays byte-stable.
        val rerun = Neo2612ServerAndDatagenContracts()
        for (unit in exampleUnits) {
            assertTrue(rerun.plan(fixture.root, unit, fixture.solver).isEmpty())
        }
        assertEquals(sprayOut, fixture.printed()[sprayUnitIdx])
        assertEquals(chainedOut, fixture.printed()[chainedUnitIdx])
    }

    @Test
    fun `ResourcesPass removes unreferenced non-directory stray files under pack roots and preserves namespaced, licensed, and referenced files`() {
        val proj = temp.resolve("stray-pack-root")
        put(proj, "gradle.properties", "mod_id=example\n")
        put(proj, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n")
        put(proj, "src/main/java/com/example/Reader.java", """
            package com.example;
            class Reader {
                String path() { return "assets/referenced.txt"; }
            }
        """)
        val strayJpg = put(proj, "src/main/resources/assets/stray.jpg", "not-an-image-dir")
        val strayDsStore = put(proj, "src/main/resources/assets/.DS_Store", "ds")
        val strayThumbs = put(proj, "src/main/resources/data/Thumbs.db", "thumbs")
        val assetLicense = put(proj, "src/main/resources/assets/LICENSE.txt", "asset license")
        val dataCopying = put(proj, "src/main/resources/data/COPYING", "copying")
        val referenced = put(proj, "src/main/resources/assets/referenced.txt", "keep-me")
        val namespacedTexture = put(proj, "src/main/resources/assets/example/textures/icon.png", "png")
        val namespacedTag = put(proj, "src/main/resources/data/example/tags/item/test.json", "{\"values\": []}")

        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val pass = Neo2612ResourcesPass(context)

        val analyzed = pass.analyze(proj)
        assertTrue(analyzed.errors.isEmpty(), analyzed.errors.toString())
        assertEquals(3, analyzed.changes.count { it.ruleId == "neo2612-namespace-root-stray-file" })
        assertTrue(strayJpg.exists() && strayDsStore.exists() && strayThumbs.exists())

        val applied = pass.apply(proj)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertEquals(3, applied.changes.count { it.ruleId == "neo2612-namespace-root-stray-file" })
        assertEquals(3, applied.notes.count { it.section == "Resource pack namespace roots" })
        assertFalse(strayJpg.exists())
        assertFalse(strayDsStore.exists())
        assertFalse(strayThumbs.exists())
        assertTrue(assetLicense.exists())
        assertTrue(dataCopying.exists())
        assertTrue(referenced.exists())
        assertTrue(namespacedTexture.exists())
        assertTrue(namespacedTag.exists())

        val rerun = Neo2612ResourcesPass(context).apply(proj)
        assertTrue(rerun.errors.isEmpty(), rerun.errors.toString())
        assertEquals(0, rerun.changes.count { it.ruleId == "neo2612-namespace-root-stray-file" })
    }

    @Test
    fun `BlockEntityContracts migrates DataComponentInput to DataComponentGetter and removeComponentsFromTag to ValueOutput`() {
        val api = mapOf(
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag { public void remove(String k) {} public void putString(String k, String v) {} public boolean isEmpty() { return false; } }",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public class HolderLookup { public interface Provider {} }",
            "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public interface DataComponentType<T> {}",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to """
                package net.minecraft.world.level.block.entity;
                import net.minecraft.core.component.DataComponentType;
                import net.minecraft.nbt.CompoundTag;
                public class BlockEntity {
                    protected void applyImplicitComponents(DataComponentInput input) {}
                    public void removeComponentsFromTag(CompoundTag tag) {}
                    public interface DataComponentInput {
                        <T> T get(DataComponentType<T> type);
                        <T> T getOrDefault(DataComponentType<? extends T> type, T fallback);
                    }
                }
            """
        )
        val okSource = """
            package com.example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.entity.BlockEntity;
            public class PotBE extends BlockEntity {
                @Override
                protected void applyImplicitComponents(BlockEntity.DataComponentInput input) {
                    super.applyImplicitComponents(input);
                }
                @Override
                public void removeComponentsFromTag(CompoundTag tag) {
                    super.removeComponentsFromTag(tag);
                    tag.remove("Inventory");
                }
            }
        """
        val (proj, result) = runPass(
            apiStubs = api,
            projectFiles = mapOf("src/main/java/com/example/PotBE.java" to okSource),
            subDir = "block-entity-components-ok"
        )
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val migrated = proj.resolve("src/main/java/com/example/PotBE.java").readText()
        assertContains(migrated, "import net.minecraft.core.component.DataComponentGetter;")
        assertContains(migrated, "import net.minecraft.world.level.storage.ValueOutput;")
        assertContains(migrated, "protected void applyImplicitComponents(DataComponentGetter input)")
        assertContains(migrated, "public void removeComponentsFromTag(ValueOutput output)")
        assertContains(migrated, "super.removeComponentsFromTag(output);")
        assertContains(migrated, "output.discard(\"Inventory\");")

        // Fail-closed when tag is mutated beyond remove/super delegation.
        val badSource = """
            package com.example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.entity.BlockEntity;
            public class BadBE extends BlockEntity {
                @Override
                public void removeComponentsFromTag(CompoundTag tag) {
                    tag.putString("Extra", "x");
                }
            }
        """
        val (_, badResult) = runPass(
            apiStubs = api,
            projectFiles = mapOf("src/main/java/com/example/BadBE.java" to badSource),
            subDir = "block-entity-components-bad"
        )
        assertTrue(badResult.errors.isNotEmpty(), "Expected fail-closed error on non-remove tag usage")
    }

    @Test
    fun `ServerAndDatagenContracts migrates EventHooks, EffectCures, ConditionalEffect, anonymous BlockItem, tags, sound suppliers, and advancement recipe keys`() {
        val api = mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> { public static <T> ResourceKey<T> create(Object reg, ResourceLocation id) { return null; } }",
            "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static final Object RECIPE = null; }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/world/effect/MobEffectInstance.java" to """
                package net.minecraft.world.effect;
                import java.util.Set;
                import net.neoforged.neoforge.common.EffectCures;
                public class MobEffectInstance { public Set<EffectCures> getCures() { return Set.of(); } }
            """.trimIndent(),
            "net/neoforged/neoforge/common/EffectCures.java" to "package net.neoforged.neoforge.common; public enum EffectCures { MILK, POISON }",
            "net/neoforged/neoforge/event/EventHooks.java" to """
                package net.neoforged.neoforge.event;
                import net.minecraft.world.effect.MobEffectInstance;
                import net.minecraft.world.entity.LivingEntity;
                import net.neoforged.neoforge.common.EffectCures;
                public class EventHooks {
                    public static boolean onEffectRemoved(LivingEntity entity, MobEffectInstance effect, EffectCures cure) { return false; }
                }
            """.trimIndent(),
            "net/minecraft/world/item/enchantment/ConditionalEffect.java" to """
                package net.minecraft.world.item.enchantment;
                public class ConditionalEffect<T> { public static <T> Object codec(Object codec, Object params) { return null; } }
            """.trimIndent(),
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties {} }",
            "net/minecraft/world/item/BlockItem.java" to """
                package net.minecraft.world.item;
                import java.util.Map;
                import net.minecraft.world.level.block.Block;
                public class BlockItem extends Item {
                    public BlockItem(Block b, Properties p) {}
                    public Block getBlock() { return null; }
                    public void removeFromBlockToItemMap(Map<Block, Item> map, Item item) {}
                }
            """.trimIndent(),
            "net/minecraft/tags/BlockTags.java" to "package net.minecraft.tags; public class BlockTags { public static final Object TALL_FLOWERS = null; }",
            "net/minecraft/tags/ItemTags.java" to "package net.minecraft.tags; public class ItemTags { public static final Object TALL_FLOWERS = null; public static final Object SWORD_ENCHANTABLE = null; }",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
            "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public class SoundEvent {}",
            "net/neoforged/neoforge/common/data/SoundDefinitionsProvider.java" to """
                package net.neoforged.neoforge.common.data;
                import net.minecraft.sounds.SoundEvent;
                public abstract class SoundDefinitionsProvider {
                    public void add(SoundEvent e, Object def) {}
                }
            """.trimIndent(),
            "net/minecraft/advancements/critereon/RecipeUnlockedTrigger.java" to """
                package net.minecraft.advancements.critereon;
                import net.minecraft.resources.ResourceLocation;
                public class RecipeUnlockedTrigger { public static Object unlocked(ResourceLocation id) { return null; } }
            """.trimIndent(),
            "net/minecraft/advancements/AdvancementRewards.java" to """
                package net.minecraft.advancements;
                import net.minecraft.resources.ResourceLocation;
                public class AdvancementRewards {
                    public static class Builder { public static Builder recipe(ResourceLocation id) { return null; } }
                }
            """.trimIndent()
        )
        val ok = mapOf(
            "src/main/java/com/example/Sample.java" to """
                package com.example;
                import java.util.Map;
                import java.util.function.Supplier;
                import net.minecraft.advancements.AdvancementRewards;
                import net.minecraft.advancements.critereon.RecipeUnlockedTrigger;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.sounds.SoundEvent;
                import net.minecraft.tags.BlockTags;
                import net.minecraft.tags.ItemTags;
                import net.minecraft.world.effect.MobEffectInstance;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.BlockItem;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.enchantment.ConditionalEffect;
                import net.minecraft.world.level.block.Block;
                import net.neoforged.neoforge.common.EffectCures;
                import net.neoforged.neoforge.common.data.SoundDefinitionsProvider;
                import net.neoforged.neoforge.event.EventHooks;
                public class Sample extends SoundDefinitionsProvider {
                    boolean testEffects(LivingEntity e, MobEffectInstance inst) {
                        if (!inst.getCures().contains(EffectCures.MILK)) return false;
                        return EventHooks.onEffectRemoved(e, inst, EffectCures.MILK);
                    }
                    Object codec() { return ConditionalEffect.codec(null, null); }
                    Item anon(Block b, Item.Properties p) {
                        return new BlockItem(b, p) {
                            @Override
                            public void removeFromBlockToItemMap(Map<Block, Item> map, Item item) {
                                super.removeFromBlockToItemMap(map, item);
                            }
                        };
                    }
                    Object tags() { return new Object[] { BlockTags.TALL_FLOWERS, ItemTags.TALL_FLOWERS, ItemTags.SWORD_ENCHANTABLE }; }
                    void sounds(Supplier<SoundEvent> ev) { this.add(ev, null); }
                    void recipeAdv(ResourceLocation id) {
                        ResourceLocation local = id;
                        RecipeUnlockedTrigger.unlocked(local);
                        AdvancementRewards.Builder.recipe(local);
                    }
                }
            """
        )
        val (proj, res) = runPass(apiStubs = api, projectFiles = ok, subDir = "batch1-edit5-ok")
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/Sample.java").readText()
        assertFalse("EffectCures" in out, out)
        assertContains(out, "if (!true)")
        assertContains(out, "EventHooks.onEffectRemoved(e, inst)")
        assertContains(out, "ConditionalEffect.codec(null)")
        assertContains(out, "map.remove(getBlock());")
        assertContains(out, "BlockTags.FLOWERS")
        assertContains(out, "ItemTags.FLOWERS")
        assertContains(out, "ItemTags.MELEE_WEAPON_ENCHANTABLE")
        assertContains(out, "this.add(ev.get(), null);")
        assertContains(out, "RecipeUnlockedTrigger.unlocked(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, local))")
        assertContains(out, "AdvancementRewards.Builder.recipe(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, local))")

        // Fail loudly on unsupported non-MILK EffectCures.
        val bad = mapOf(
            "src/main/java/com/example/BadCure.java" to """
                package com.example;
                import net.minecraft.world.effect.MobEffectInstance;
                import net.neoforged.neoforge.common.EffectCures;
                class BadCure {
                    boolean check(MobEffectInstance inst) { return inst.getCures().contains(EffectCures.POISON); }
                }
            """
        )
        val (_, badRes) = runPass(apiStubs = api, projectFiles = bad, subDir = "batch1-edit5-bad-cure")
        assertTrue(badRes.errors.isNotEmpty(), "Expected fail-closed error on non-MILK EffectCures")
    }

    @Test
    fun `LegacyData wildcard critereon import renames ItemSubPredicates and JEI category strips Override on getBackground`() {
        val api = mapOf(
            "net/minecraft/advancements/critereon/ItemSubPredicates.java" to "package net.minecraft.advancements.critereon; public class ItemSubPredicates { public static final Object ENCHANTMENTS = null; }",
            "net/minecraft/advancements/critereon/ItemEnchantmentsPredicate.java" to "package net.minecraft.advancements.critereon; public class ItemEnchantmentsPredicate { public static Object enchantments(Object l) { return null; } }",
            "mezz/jei/api/recipe/category/IRecipeCategory.java" to "package mezz.jei.api.recipe.category; public interface IRecipeCategory<T> { default int getWidth() { return 0; } }",
            "mezz/jei/api/gui/drawable/IDrawable.java" to "package mezz.jei.api.gui.drawable; public interface IDrawable { int getWidth(); int getHeight(); }"
        )
        val files = mapOf(
            "src/main/java/com/example/PredUser.java" to """
                package com.example;
                import net.minecraft.advancements.critereon.*;
                public class PredUser {
                    Object key() { return ItemSubPredicates.ENCHANTMENTS; }
                    ItemEnchantmentsPredicate typed() { return null; }
                }
            """,
            "src/main/java/com/example/SizedCategory.java" to """
                package com.example;
                import mezz.jei.api.gui.drawable.IDrawable;
                import mezz.jei.api.recipe.category.IRecipeCategory;
                public class SizedCategory implements IRecipeCategory<Object> {
                    @Override public int getWidth() { return 100; }
                    @Override public int getHeight() { return 50; }
                    @Override public IDrawable getBackground() { return null; }
                }
            """
        )
        val (proj, res) = runPass(apiStubs = api, projectFiles = files, subDir = "wildcard-crit-jei")
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val predOut = proj.resolve("src/main/java/com/example/PredUser.java").readText()
        assertContains(predOut, "import net.minecraft.core.component.predicates.DataComponentPredicates;")
        assertContains(predOut, "import net.minecraft.core.component.predicates.EnchantmentsPredicate;")
        assertContains(predOut, "return DataComponentPredicates.ENCHANTMENTS;")
        assertContains(predOut, "EnchantmentsPredicate typed()")
        val jeiOut = proj.resolve("src/main/java/com/example/SizedCategory.java").readText()
        assertFalse("@Override\n    public IDrawable getBackground" in jeiOut || "@Override public IDrawable getBackground" in jeiOut, jeiOut)
        assertContains(jeiOut, "public IDrawable getBackground()")
    }

    @Test
    fun `RecipeBookContracts migrates EnumProxy, RecipeBookMenu metrics, and ResourcesPass migrates enumextensions json`() {
        val api = mapOf(
            "net/minecraft/client/RecipeBookCategories.java" to "package net.minecraft.client; public enum RecipeBookCategories {}",
            "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; public class HumanoidModel { public enum ArmPose {} }",
            "net/neoforged/neoforge/client/IArmPoseTransformer.java" to "package net.neoforged.neoforge.client; public interface IArmPoseTransformer {}",
            "net/neoforged/fml/common/asm/enumextension/EnumProxy.java" to """
                package net.neoforged.fml.common.asm.enumextension;
                public class EnumProxy<T extends Enum<T>> {
                    public EnumProxy(Class<T> cls, Object... params) {}
                }
            """,
            "net/minecraft/world/inventory/RecipeBookMenu.java" to "package net.minecraft.world.inventory; public abstract class RecipeBookMenu<I, R> {}",
            "net/minecraft/client/gui/screens/recipebook/RecipeBookComponent.java" to """
                package net.minecraft.client.gui.screens.recipebook;
                import net.minecraft.world.inventory.RecipeBookMenu;
                public class RecipeBookComponent {
                    protected RecipeBookMenu<?, ?> menu;
                }
            """
        )
        val files = mapOf(
            "src/main/java/com/example/EnumParameters.java" to """
                package com.example;
                import net.minecraft.client.RecipeBookCategories;
                import net.minecraft.client.model.HumanoidModel;
                import net.neoforged.fml.common.asm.enumextension.EnumProxy;
                public class EnumParameters {
                    public static final EnumProxy<RecipeBookCategories> BOOK = new EnumProxy<>(RecipeBookCategories.class, "cat");
                    public static final EnumProxy<HumanoidModel.ArmPose> POSE = new EnumProxy<>(HumanoidModel.ArmPose.class, false, (Object) null);
                }
            """,
            "src/main/java/com/example/CustomMenu.java" to """
                package com.example;
                import net.minecraft.world.inventory.RecipeBookMenu;
                public abstract class CustomMenu extends RecipeBookMenu<Object, Object> {
                    @Override public int getResultSlotIndex() { return 8; }
                    @Override public int getGridWidth() { return 3; }
                    @Override public int getGridHeight() { return 2; }
                    @Override public int getSize() { return 9; }
                }
            """,
            "src/main/java/com/example/CustomBook.java" to """
                package com.example;
                import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
                public class CustomBook extends RecipeBookComponent {
                    int total() {
                        return this.menu.getGridWidth() * this.menu.getGridHeight() + this.menu.getResultSlotIndex() + this.menu.getSize();
                    }
                }
            """
        )
        val (proj, res) = runPass(apiStubs = api, projectFiles = files, subDir = "recipebook-enumproxy")
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val enumOut = proj.resolve("src/main/java/com/example/EnumParameters.java").readText()
        val guiPkg = "com.modporter.generated.example.v2612.client.gui"
        assertContains(enumOut, "$guiPkg.LegacyRecipeBookCategories.Proxy")
        assertContains(enumOut, "new $guiPkg.LegacyRecipeBookCategories.Proxy($guiPkg.LegacyRecipeBookCategories.class, \"cat\")")
        assertContains(enumOut, "new EnumProxy<>(net.minecraft.client.model.HumanoidModel.ArmPose.class, false, false, (Object) null)")
        assertContains(enumOut, "import net.neoforged.fml.common.asm.enumextension.EnumProxy;")
        val menuOut = proj.resolve("src/main/java/com/example/CustomMenu.java").readText()
        assertContains(menuOut, "$guiPkg.LegacyRecipeBookComponent.MenuMetrics")
        val bookOut = proj.resolve("src/main/java/com/example/CustomBook.java").readText()
        assertContains(bookOut, "LegacyRecipeBookComponent.getGridWidth(this.menu)")
        assertContains(bookOut, "LegacyRecipeBookComponent.getGridHeight(this.menu)")
        assertContains(bookOut, "LegacyRecipeBookComponent.getResultSlotIndex(this.menu)")
        assertContains(bookOut, "LegacyRecipeBookComponent.getSize(this.menu)")

        // ResourcesPass transforms META-INF/enumextensions.json
        val resProj = temp.resolve("enumext-res")
        put(resProj, "gradle.properties", "mod_id=example\n")
        put(resProj, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n")
        val extJson = put(resProj, "src/main/resources/META-INF/enumextensions.json", """
            {
              "entries": [
                {
                  "enum": "net/minecraft/client/RecipeBookCategories",
                  "name": "COOKING",
                  "constructor": "(Ljava/util/List;)V",
                  "parameters": []
                },
                {
                  "enum": "net/minecraft/client/model/HumanoidModel${'$'}ArmPose",
                  "name": "HOLDING",
                  "constructor": "(ZLnet/neoforged/neoforge/client/IArmPoseTransformer;)V",
                  "parameters": [false, "com.example.Holder"]
                }
              ]
            }
        """)
        val rCtx = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val rRes = Neo2612ResourcesPass(rCtx).apply(resProj)
        assertTrue(rRes.errors.isEmpty(), rRes.errors.toString())
        val updatedJson = extJson.readText()
        assertFalse("RecipeBookCategories" in updatedJson, updatedJson)
        assertContains(updatedJson, "(ZZLnet/neoforged/neoforge/client/IArmPoseTransformer;)V")
        assertTrue(Regex("\"parameters\"\\s*:\\s*\\[\\s*false\\s*,\\s*false\\s*,\\s*\"com\\.example\\.Holder\"\\s*\\]").containsMatchIn(updatedJson), updatedJson)
    }

    @Test
    fun `late mixin descriptor remapping moves pure package-moved entity types in WrapOperation`() {
        val api = mapOf(
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
            "com/llamalad7/mixinextras/injector/wrapoperation/WrapOperation.java" to "package com.llamalad7.mixinextras.injector.wrapoperation; import org.spongepowered.asm.mixin.injection.At; public @interface WrapOperation { String[] method(); At at(); }",
            "com/llamalad7/mixinextras/injector/wrapoperation/Operation.java" to "package com.llamalad7.mixinextras.injector.wrapoperation; public interface Operation<T> { T call(Object... args); }",
            "net/minecraft/world/entity/ai/sensing/SecondaryPoiSensor.java" to "package net.minecraft.world.entity.ai.sensing; public class SecondaryPoiSensor {}",
            "net/minecraft/world/entity/npc/Villager.java" to "package net.minecraft.world.entity.npc; public class Villager {}"
        )
        val files = mapOf(
            "src/main/java/com/example/VillagerSensorMixin.java" to """
                package com.example;
                import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
                import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
                import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.At;
                @Mixin(SecondaryPoiSensor.class)
                public class VillagerSensorMixin {
                    @WrapOperation(
                        method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/Villager;)V",
                        at = @At(value = "INVOKE", target = "Lcom/google/common/collect/ImmutableSet;contains(Ljava/lang/Object;)Z")
                    )
                    private boolean wrap(Object set, Object item, Operation<Boolean> original) {
                        return original.call(set, item);
                    }
                }
            """,
            "src/main/java/com/example/CustomMixin.java" to """
                package com.example;
                public @interface CustomMixin { Class<?> value(); }
            """,
            "src/main/java/com/example/CustomWrap.java" to """
                package com.example;
                public @interface CustomWrap { String method(); }
            """,
            "src/main/java/com/example/CustomNote.java" to """
                package com.example;
                public @interface CustomNote { String value(); }
            """,
            "src/main/java/com/example/UnrelatedCustomMixin.java" to """
                package com.example;
                import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
                @CustomMixin(SecondaryPoiSensor.class)
                public class UnrelatedCustomMixin {
                    @CustomWrap(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/Villager;)V")
                    private void custom() {}
                }
            """,
            "src/main/java/com/example/UnrelatedNonMixinAnnotation.java" to """
                package com.example;
                import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
                import org.spongepowered.asm.mixin.Mixin;
                @Mixin(SecondaryPoiSensor.class)
                public class UnrelatedNonMixinAnnotation {
                    @CustomNote("doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/Villager;)V")
                    private void annotated() {}
                }
            """
        )
        val (proj, res) = runPass(apiStubs = api, projectFiles = files, subDir = "late-mixin-pkg-move")
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/VillagerSensorMixin.java").readText()
        assertContains(out, "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/villager/Villager;)V")
        assertContains(out, "Lcom/google/common/collect/ImmutableSet;contains(Ljava/lang/Object;)Z")

        val customMixinOut = proj.resolve("src/main/java/com/example/UnrelatedCustomMixin.java").readText()
        assertContains(customMixinOut, "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/Villager;)V")
        val customNoteOut = proj.resolve("src/main/java/com/example/UnrelatedNonMixinAnnotation.java").readText()
        assertContains(customNoteOut, "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/Villager;)V")

        val badFiles = mapOf(
            "src/main/java/com/example/UnresolvedWrapMixin.java" to """
                package com.example;
                import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
                import org.spongepowered.asm.mixin.Mixin;
                @Mixin(SecondaryPoiSensor.class)
                public class UnresolvedWrapMixin {
                    @WrapOperation(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/Villager;)V")
                    private boolean wrap() { return false; }
                }
            """
        )
        val (_, badRes) = runPass(apiStubs = api, projectFiles = badFiles, subDir = "late-mixin-pkg-move-reject")
        assertTrue(badRes.errors.any { "Unresolved Mixin member annotation" in it }, badRes.errors.toString())
    }
}
