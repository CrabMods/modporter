package com.modporter.compat.forge1192.toolaction;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.HoneycombItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WeatheringCopper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.ToolAction;
import net.minecraftforge.common.ToolActions;

public final class LegacyToolHooks {
    private LegacyToolHooks() {}

    @FunctionalInterface
    public interface OriginalHook {
        BlockState apply(BlockState state, Level level, BlockPos pos, Player player, ItemStack stack, ToolAction action);
    }

    public static BlockState invoke(BlockState state, UseOnContext context, ToolAction action,
                                    boolean simulate, OriginalHook original) {
        BlockState result = original.apply(state, context.getLevel(), context.getClickedPos(),
                                           context.getPlayer(), context.getItemInHand(), action);
        if (result != null || action != ToolActions.HOE_TILL ||
            !context.getItemInHand().canPerformAction(ToolActions.HOE_TILL)) return result;
        Block block = state.getBlock();
        if (block == Blocks.ROOTED_DIRT) {
            if (!simulate && !context.getLevel().isClientSide) {
                Block.popResourceFromFace(context.getLevel(), context.getClickedPos(), context.getClickedFace(),
                                          new ItemStack(Items.HANGING_ROOTS));
            }
            return Blocks.DIRT.defaultBlockState();
        }
        boolean tillable = block == Blocks.GRASS_BLOCK || block == Blocks.DIRT_PATH ||
                           block == Blocks.DIRT || block == Blocks.COARSE_DIRT;
        if (tillable && context.getLevel().getBlockState(context.getClickedPos().above()).isAir()) {
            return (block == Blocks.COARSE_DIRT ? Blocks.DIRT : Blocks.FARMLAND).defaultBlockState();
        }
        return null;
    }

    public static BlockState defaultAction(BlockState state, ItemStack stack, ToolAction action) {
        if (!stack.canPerformAction(action)) return null;
        if (action == ToolActions.AXE_STRIP) return AxeItem.getAxeStrippingState(state);
        if (action == ToolActions.AXE_SCRAPE) return WeatheringCopper.getPrevious(state).orElse(null);
        if (action == ToolActions.AXE_WAX_OFF) {
            Block uncoated = HoneycombItem.WAX_OFF_BY_BLOCK.get().get(state.getBlock());
            return uncoated == null ? null : uncoated.withPropertiesOf(state);
        }
        if (action == ToolActions.SHOVEL_FLATTEN) return ShovelItem.getShovelPathingState(state);
        return null;
    }
}
