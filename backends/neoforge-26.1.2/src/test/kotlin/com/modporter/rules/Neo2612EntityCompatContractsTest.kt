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
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612EntityCompatContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    @Test
    fun `fuel queries that already have a context plan receive exactly one fuel argument`() {
        val project = temp.resolve("fuel-mod")
        val stubs = temp.resolve("fuel-api")
        put(project, "gradle.properties", "mod_id=example\n")
        mapOf(
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to """
                package net.minecraft.world.level.block.entity;
                public class BlockEntity { protected net.minecraft.world.level.Level level; }
            """,
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public class ItemStack { public int getBurnTime(net.minecraft.world.item.crafting.RecipeType<?> type) { return 0; } }
            """,
            "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T> {}"
        ).forEach { (name, source) -> put(stubs, name, source.trimIndent()) }
        val block = put(project, "src/main/java/example/FuelBlock.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.entity.BlockEntity;
            class FuelBlock extends BlockEntity {
                int fuelTicks(ItemStack stack) { return stack.getBurnTime(null); }
            }
        """.trimIndent())
        val train = put(project, "src/main/java/example/RailFuel.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            class RailFuel {
                ItemStack first, second;
                int burnFuel() { return first.getBurnTime(null) + second.getBurnTime(null); }
            }
            class FuelCaller {
                int tick(RailFuel rail, Level level) { return rail.burnFuel(); }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val parser = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, parser))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), parser))
        solver.add(ReflectionTypeSolver())
        val source = PlatformCoordinate("neoforge", "1.21.1")
        val target = PlatformCoordinate("neoforge", "26.1.2")
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(source, target), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { parser }, { solver }).apply(project)
        assertEquals(0, result.errorCount, (result.errors + result.refusals).joinToString())
        assertContains(block.readText(), "stack.getBurnTime(null, this.level.fuelValues())")
        val output = train.readText()
        val owner = com.github.javaparser.StaticJavaParser.parse(output).getClassByName("RailFuel").orElseThrow()
        assertEquals(listOf("modporterFuelValues"), owner.getMethodsByName("burnFuel").single().parameters.map { it.nameAsString })
        assertContains(output, "first.getBurnTime(null, modporterFuelValues) + second.getBurnTime(null, modporterFuelValues)")
        assertContains(output, "rail.burnFuel(level.fuelValues())")
    }

    @Test
    fun `migrates Mob isSunBurnTick, canAttackType, wantsToPickUp, InventoryCarrier, getNearbyEntities, NeutralMob, Snowball, burnTime, Ingredient of, and INSTANT_EFFECT`() {
        val project = temp.resolve("proj-ent")
        val api = temp.resolve("api-ent")
        put(project, "gradle.properties", "mod_id=example\n")
        mapOf(
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                import java.util.List;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.ai.targeting.TargetingConditions;
                import net.minecraft.world.phys.AABB;
                public class Level implements EntityGetter {
                    @Override public <T extends LivingEntity> List<T> getNearbyEntities(Class<T> c, TargetingConditions cond, LivingEntity src, AABB box) { return List.of(); }
                }
            """.trimIndent(),
            "net/minecraft/world/level/EntityGetter.java" to """
                package net.minecraft.world.level;
                import java.util.List;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.entity.ai.targeting.TargetingConditions;
                import net.minecraft.world.phys.AABB;
                public interface EntityGetter {
                    <T extends LivingEntity> List<T> getNearbyEntities(Class<T> c, TargetingConditions cond, LivingEntity src, AABB box);
                }
            """.trimIndent(),
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to "package net.minecraft.world.entity.ai.targeting; public class TargetingConditions {}",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public java.util.UUID getUUID() { return null; } public net.minecraft.world.level.Level level() { return null; } public EntityType<?> getType() { return null; } }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public boolean canAttackType(EntityType<?> type) { return true; } public boolean canAttack(LivingEntity target) { return true; } }",
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity { protected boolean isSunBurnTick() { return false; } public boolean wantsToPickUp(net.minecraft.world.item.ItemStack s) { return false; } }",
            "net/minecraft/world/entity/NeutralMob.java" to "package net.minecraft.world.entity; public interface NeutralMob { void setPersistentAngerTarget(java.util.UUID target); void setRemainingPersistentAngerTime(int ticks); }",
            "net/minecraft/world/entity/item/ItemEntity.java" to "package net.minecraft.world.entity.item; public class ItemEntity {}",
            "net/minecraft/world/entity/npc/InventoryCarrier.java" to "package net.minecraft.world.entity.npc; public interface InventoryCarrier { static void pickUpItem(net.minecraft.world.entity.Mob m, InventoryCarrier c, net.minecraft.world.entity.item.ItemEntity i) {} }",
            "net/minecraft/world/entity/projectile/Snowball.java" to "package net.minecraft.world.entity.projectile; public class Snowball { public Snowball(net.minecraft.world.level.Level l, net.minecraft.world.entity.LivingEntity e) {} }",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public int getBurnTime(net.minecraft.world.item.crafting.RecipeType<?> rt) { return 0; } }",
            "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T> { RecipeType<?> SMELTING = null; }",
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
            "net/minecraft/core/HolderSet.java" to "package net.minecraft.core; import java.util.List; public class HolderSet<T> { public EitherLike<net.minecraft.tags.TagKey<T>, List<Holder<T>>> unwrap() { return null; } public interface EitherLike<L, R> { <X> X map(java.util.function.Function<? super L, ? extends X> l, java.util.function.Function<? super R, ? extends X> r); } }",
            "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient { public static Ingredient of(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> t) { return null; } public static Ingredient of(net.minecraft.world.item.Item... items) { return null; } }",
            "net/minecraft/core/particles/ParticleOptions.java" to "package net.minecraft.core.particles; public interface ParticleOptions {}",
            "net/minecraft/core/particles/ParticleType.java" to "package net.minecraft.core.particles; public class ParticleType<T extends ParticleOptions> {}",
            "net/minecraft/core/particles/SimpleParticleType.java" to "package net.minecraft.core.particles; public class SimpleParticleType extends ParticleType<SimpleParticleType> implements ParticleOptions {}",
            "net/minecraft/core/particles/ParticleTypes.java" to "package net.minecraft.core.particles; public class ParticleTypes { public static final SimpleParticleType INSTANT_EFFECT = new SimpleParticleType(); }"
        ).forEach { (p, s) -> put(api, p, s) }

        val mobSrc = put(project, "src/main/java/example/ExampleMob.java", """
            package example;
            import net.minecraft.core.HolderSet;
            import net.minecraft.core.particles.ParticleOptions;
            import net.minecraft.core.particles.ParticleTypes;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.NeutralMob;
            import net.minecraft.world.entity.item.ItemEntity;
            import net.minecraft.world.entity.npc.InventoryCarrier;
            import net.minecraft.world.entity.projectile.Snowball;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.RecipeType;
            import net.minecraft.world.phys.AABB;

            public abstract class ExampleMob extends Mob implements InventoryCarrier {
                public boolean testSun() { return this.isSunBurnTick(); }
                @Override
                public boolean canAttackType(EntityType<?> type) { return super.canAttackType(type); }
                @Override
                public boolean wantsToPickUp(ItemStack stack) { return !stack.isEmpty(); }
                protected void pickUp(ItemEntity item) { InventoryCarrier.pickUpItem(this, this, item); }
                public void helpers(Mob other, ItemStack stack, LivingEntity target, NeutralMob nm, HolderSet<Item> hs) {
                    boolean a = other.canAttackType(target.getType());
                    boolean p = other.wantsToPickUp(stack);
                    int burn = stack.getBurnTime(RecipeType.SMELTING);
                    var near = this.level().getNearbyEntities(LivingEntity.class, null, this, new AABB());
                    nm.setPersistentAngerTarget(target.getUUID());
                    nm.setRemainingPersistentAngerTime(0);
                    Snowball sb = new Snowball(this.level(), this);
                    Ingredient ing = hs.unwrap().map(Ingredient::of, l -> Ingredient.of());
                    spawnFx(ParticleTypes.INSTANT_EFFECT);
                }
                public void spawnFx(ParticleOptions opts) {}
            }
        """.trimIndent())

        val solver = CombinedTypeSolver(
            ReflectionTypeSolver(false),
            JavaParserTypeSolver(api),
            JavaParserTypeSolver(project.resolve("src/main/java"))
        )
        val config = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        val mixins = Neo2612GeneratedMixins()
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())

        val out = mobSrc.readText()
        assertTrue(out.contains("LegacyMobSunBurnInvoker"), out)
        assertTrue(out.contains("implements InventoryCarrier, com.modporter.generated.example.v2612.entity.LegacyCanAttackType") ||
            out.contains("LegacyCanAttackType"), out)
        assertTrue(out.contains("LegacyEntityCompat.superCanAttackType(this, type)"), out)
        assertTrue(out.contains("public boolean canAttack(net.minecraft.world.entity.LivingEntity modporterTarget)"), out)
        assertTrue(out.contains("public boolean wantsToPickUp(net.minecraft.server.level.ServerLevel modporterLevel"), out)
        assertTrue(out.contains("LegacyEntityCompat.pickUpItem(this, this, item)"), out)
        assertTrue(out.contains("LegacyEntityCompat.canAttackType(other, target.getType())"), out)
        assertTrue(out.contains("LegacyEntityCompat.wantsToPickUp(other, stack)"), out)
        assertTrue(out.contains("stack.getBurnTime(RecipeType.SMELTING, other.level().fuelValues())"), out)
        assertTrue(out.contains("LegacyEntityCompat.getNearbyEntities(this.level(), LivingEntity.class, null, this, new AABB())"), out)
        assertTrue(out.contains("LegacyEntityCompat.angerTarget(target.getUUID())"), out)
        assertTrue(out.contains("LegacyEntityCompat.setRemainingPersistentAngerTime(nm, 0)"), out)
        assertTrue(out.contains("new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL)"), out)
        assertTrue(out.contains("BuiltInRegistries.ITEM.getOrThrow("), out)
        assertTrue(out.contains("SpellParticleOption.create(net.minecraft.core.particles.ParticleTypes.INSTANT_EFFECT, -1, 1.0F)"), out)

        val genRoot = project.resolve("src/main/java/com/modporter/generated/example/v2612/entity")
        assertTrue(genRoot.resolve("LegacyCanAttackType.java").exists())
        assertTrue(genRoot.resolve("LegacyEntityCompat.java").exists())
        assertTrue(mixins.registered(project).any { it.name == "LegacyMobSunBurnInvoker" })
    }
}
