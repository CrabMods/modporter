package com.modporter.compat.loot.forge1192;

import java.util.Set;
import net.minecraft.advancements.critereon.StatePropertiesPredicate;
import net.minecraft.data.loot.BlockLoot;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.ApplyExplosionDecay;
import net.minecraft.world.level.storage.loot.functions.FunctionUserBuilder;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction;
import net.minecraft.world.level.storage.loot.predicates.ConditionUserBuilder;
import net.minecraft.world.level.storage.loot.predicates.ExplosionCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;

/**
 * Instance-scoped block loot helpers for the old writer. No feature-set narrowing,
 * public class migration, provider validation, or named RNG conversion is implied.
 * A source rule must separately prove the reviewed hierarchy, exact original
 * owner/overloads, and all callers of the staged provider.
 */
public abstract class ScopedBlockLoot1192 extends BlockLoot {
    private final Set<Item> explosionResistant;

    protected ScopedBlockLoot1192(Set<Item> explosionResistant) {
        // Native 1.20.1 retains the reference and obtains the Item lazily per callback.
        this.explosionResistant = explosionResistant;
    }

    @Override
    protected final void addTables() {
        generate();
    }

    protected abstract void generate();

    // Intentionally virtual: native composite builders call the instance predicate/decay hooks.
    protected <T extends FunctionUserBuilder<T>> T scopedExplosionDecay(ItemLike item, FunctionUserBuilder<T> builder) {
        return explosionResistant.contains(item.asItem()) ? builder.unwrap()
            : builder.apply(ApplyExplosionDecay.explosionDecay());
    }

    protected <T extends ConditionUserBuilder<T>> T scopedExplosionCondition(ItemLike item, ConditionUserBuilder<T> builder) {
        return explosionResistant.contains(item.asItem()) ? builder.unwrap()
            : builder.when(ExplosionCondition.survivesExplosion());
    }

    public LootTable.Builder scopedSingleItem(ItemLike item) {
        return LootTable.lootTable().withPool(scopedExplosionCondition(item,
            LootPool.lootPool().setRolls(ConstantValue.exactly(1.0F)).add(LootItem.lootTableItem(item))));
    }

    protected LootTable.Builder scopedSingleItem(ItemLike item, NumberProvider count) {
        return LootTable.lootTable().withPool(LootPool.lootPool().setRolls(ConstantValue.exactly(1.0F))
            .add(counted(item, LootItem.lootTableItem(item),SetItemCountFunction.setCount(count))));
    }

    protected LootTable.Builder scopedSlab(Block block) {
        return LootTable.lootTable().withPool(LootPool.lootPool().setRolls(ConstantValue.exactly(1.0F))
            .add(counted(block, LootItem.lootTableItem(block),
                SetItemCountFunction.setCount(ConstantValue.exactly(2.0F)).when(
                    LootItemBlockStatePropertyCondition.hasBlockStateProperties(block).setProperties(
                        StatePropertiesPredicate.Builder.properties().hasProperty(SlabBlock.TYPE, SlabType.DOUBLE))))));
    }

    private <T extends LootPoolSingletonContainer.Builder<T>> T counted(
            ItemLike item, LootPoolSingletonContainer.Builder<T> builder, LootItemFunction.Builder fn) {
        return scopedExplosionDecay(item, builder.apply(fn));
    }

    protected <T extends Comparable<T> & StringRepresentable> LootTable.Builder scopedSingleProperty(
            Block block, Property<T> property, T value) {
        return LootTable.lootTable().withPool(scopedExplosionCondition(block,
            LootPool.lootPool().setRolls(ConstantValue.exactly(1.0F)).add(LootItem.lootTableItem(block)
                .when(LootItemBlockStatePropertyCondition.hasBlockStateProperties(block)
                    .setProperties(StatePropertiesPredicate.Builder.properties().hasProperty(property, value))))));
    }
}
