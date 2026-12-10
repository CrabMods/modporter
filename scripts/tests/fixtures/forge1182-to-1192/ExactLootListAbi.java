import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraftforge.common.loot.LootModifier;

public class ExactLootListAbi {
    private static int oldCall(List<ItemStack> loot) { loot.add(null); return 1; }
    private static int oldCall(ObjectArrayList<ItemStack> loot) { throw new AssertionError("unintended overload"); }

    public static void main(String[] args) throws Exception {
        if (LootModifier.class.getDeclaredMethod("doApply", ObjectArrayList.class, LootContext.class)
                .getReturnType() != ObjectArrayList.class)
            throw new AssertionError("unexpected native hook ABI");
        var modporterNativeLoot = new ObjectArrayList<ItemStack>();
        final List<ItemStack> existing = modporterNativeLoot;
        if (oldCall(existing) != 1 || existing != modporterNativeLoot || modporterNativeLoot.size() != 1)
            throw new AssertionError("List overload or alias identity was lost");
        System.out.println("NATIVE_LOOT_ABI descriptor=1 original_list_overload=1 in_place_identity=1");
    }
}
