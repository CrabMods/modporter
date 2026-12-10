import java.util.ArrayList;
import java.util.List;
import com.modporter.compat.forge1192.LegacyToolHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ToolAction;
import net.minecraftforge.common.ToolActions;

public final class ExactLegacyToolContextOrder {
    private static final class RepeatedCapabilityGetter extends RuntimeException {}
    private static final class Context extends UseOnContext {
        final List<String> trace = new ArrayList<>();
        int itemGetters;

        Context() { super(null, null, null, null, null); }
        @Override public Level getLevel() { trace.add("level"); return null; }
        @Override public BlockPos getClickedPos() { trace.add("position"); return null; }
        @Override public Player getPlayer() { trace.add("player"); return null; }
        @Override public ItemStack getItemInHand() {
            trace.add("item");
            if (++itemGetters == 2) throw new RepeatedCapabilityGetter();
            return null;
        }
    }

    public static void main(String[] args) {
        for (boolean simulate : List.of(false, true)) {
            run(ToolActions.AXE_SCRAPE, simulate, false);
            run(ToolActions.HOE_TILL, simulate, true);
        }
        System.out.println("LEGACY_TOOL_CONTEXT_NATIVE_GETTERS cases=4 overrideFirst=true hoeSecondGetter=true");
    }

    private static void run(ToolAction task, boolean simulate, boolean secondItem) {
        Context context = new Context();
        try {
            var result = LegacyToolHooks.invoke(null, context, task, simulate, (state, level, pos, player, stack, action) -> {
                if (action != task || state != null || level != null || pos != null || player != null || stack != null)
                    throw new AssertionError("callback did not get the original bound arguments");
                context.trace.add("override");
                return null;
            });
            if (secondItem || result != null) throw new AssertionError("fallback dispatch changed");
        } catch (RepeatedCapabilityGetter expected) {
            if (!secondItem) throw new AssertionError("unexpected second getter", expected);
        }
        var target = new ArrayList<>(List.of("level", "position", "player", "item", "override"));
        if (secondItem) target.add("item");
        if (!context.trace.equals(target)) throw new AssertionError(context.trace);
    }
}
