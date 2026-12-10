package mods.battlegear2.recipies;

import java.util.List;
import java.util.ArrayList;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import net.minecraft.item.ItemStack;

/** Immutable preview of the author's whole-stack quiver recipe. Does not touch a player or inventory. */
public final class NativeWholeStackQuiverPlan {
    private final ItemStack result;
    private final int quiverSlot;
    private final List<ItemStack> snapshot;
    private final List<ItemStack> remainders;

    private NativeWholeStackQuiverPlan(ItemStack result,int quiverSlot,List<ItemStack> snapshot,List<ItemStack> remainders) {
        this.result=result.copy(); this.quiverSlot=quiverSlot;
        this.snapshot=snapshot; this.remainders=remainders;
    }

    /**
     * The target quiver adder receives only scratch copies; its null remainder
     * was the author's convention for acceptance of the entire supplied stack.
     * Consumers must apply the plan only at a verified server craft-take boundary,
     * never while asking for an item preview.
     */
    public static NativeWholeStackQuiverPlan compute(List<ItemStack> grid,
            Predicate<ItemStack> isQuiver, Predicate<ItemStack> isArrow,
            ToIntFunction<ItemStack> storedArrows, BiFunction<ItemStack,ItemStack,ItemStack> add) {
        final List<ItemStack> before=new ArrayList<>(grid.size());
        final List<ItemStack> rest=new ArrayList<>(grid.size());
        int slot=-1;
        for (ItemStack item: grid) {
            if (!item.isEmpty() && isQuiver.test(item.copy())) {
                if (slot!=-1 || item.getCount()!=1) return null;
                slot=before.size();
            }
            before.add(item.copy()); rest.add(ItemStack.EMPTY);
        }
        if(slot<0)return null;
        final ItemStack output=before.get(slot).copy();
        final int initial=storedArrows.applyAsInt(output.copy());
        long accepted=0;
        for(int i=0;i<before.size();i++) {
            if(i==slot || before.get(i).isEmpty()) continue;
            final ItemStack input=before.get(i);
            if (!isArrow.test(input.copy())) return null;
            ItemStack left=add.apply(output,input.copy());
            if(left==null || left.isEmpty()) left=ItemStack.EMPTY;
            if(!left.isEmpty() && (!ItemStack.areItemsEqual(input,left)
                    || !ItemStack.areItemStackTagsEqual(input,left) || left.getCount()>input.getCount()))
                throw new IllegalStateException("Quiver add callback returned an unrelated or oversized stack");
            accepted += input.getCount()-left.getCount();
            rest.set(i,left.copy());
        }
        if(!ItemStack.areItemsEqual(output,before.get(slot)) || output.getCount()!=1
                || (long)storedArrows.applyAsInt(output.copy())-initial != accepted)
            throw new IllegalStateException("Quiver add callback did not conserve arrow counts");
        return new NativeWholeStackQuiverPlan(output,slot,before,rest);
    }

    public ItemStack output() { return result.copy(); }
    public int quiverSlot() { return quiverSlot; }
    public int size() { return snapshot.size(); }
    public ItemStack remainder(int slot) { return remainders.get(slot).copy(); }
    public boolean matchesCurrentGrid(List<ItemStack> live) {
        if (live.size()!=snapshot.size()) return false;
        for (int i=0;i<live.size();i++)
            if (!ItemStack.areItemStacksEqual(live.get(i),snapshot.get(i))) return false;
        return true;
    }
    /** Arrows whose native one-per-slot decrement needs an authoritative prep step. */
    public int additionalInputCountBeforeVanillaDecrement(int slot) {
        return slot==quiverSlot || snapshot.get(slot).isEmpty() ? 0 : snapshot.get(slot).getCount()-1;
    }
}
