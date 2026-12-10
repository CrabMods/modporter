package mods.battlegear2.api.core;

import mods.battlegear2.api.IHandListener;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHand;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.common.eventhandler.Event;

/**
 * Native-only decision bridge for the author's IHandListener contract.
 * Registration, battlemode gating, and animation are the caller's responsibilities.
 * It routes existing Forge callbacks; it never sends or fakes a second click packet.
 */
public final class NativeHandListenerRouter {
    private NativeHandListenerRouter() { }

    public static Event.Result routeMainLeftBlock(PlayerInteractEvent.LeftClickBlock nativeClick) {
        if (nativeClick.isCanceled()) return Event.Result.DENY;
        NativeInteractionScope hand = NativeInteractionScope.from(nativeClick);
        ItemStack main = hand.player.getHeldItemMainhand();
        ItemStack off = hand.player.getHeldItemOffhand();
        if (main.isEmpty() || !(main.getItem() instanceof IHandListener)) return Event.Result.DEFAULT;
        PlayerInteractEvent.LeftClickBlock decision = (PlayerInteractEvent.LeftClickBlock) hand.copyBlockEvent();
        decision.setUseItem(Event.Result.DENY); // same default as the old authored left-click path
        Event.Result swing = ((IHandListener) main.getItem()).onClickBlock(decision, main, off, false);
        if (swing == Event.Result.DENY) nativeClick.setCanceled(true);
        else {
            nativeClick.setUseBlock(decision.getUseBlock());
            nativeClick.setUseItem(decision.getUseItem());
        }
        return swing; // ALLOW suppresses authored swing only; it is not a native activation override.
    }

    public static Event.Result routeOffRightBlock(PlayerInteractEvent.RightClickBlock nativeClick,
            boolean prioritizesUse) {
        if (nativeClick.getHand() != EnumHand.OFF_HAND)
            throw new IllegalArgumentException("Offhand router used for a native main-hand event");
        if (nativeClick.isCanceled()) return Event.Result.DENY;
        NativeInteractionScope hand = NativeInteractionScope.from(nativeClick);
        ItemStack main = hand.player.getHeldItemMainhand();
        ItemStack off = hand.player.getHeldItemOffhand();
        if (off.isEmpty() || !(off.getItem() instanceof IHandListener)) return Event.Result.DEFAULT;
        PlayerInteractEvent.RightClickBlock decision = (PlayerInteractEvent.RightClickBlock) hand.copyBlockEvent();
        if (!prioritizesUse) {
            decision.setUseItem(Event.Result.DENY);
            decision.setUseBlock(Event.Result.DENY);
        }
        Event.Result swing = ((IHandListener) off.getItem()).onClickBlock(decision, main, off, true);
        if (swing == Event.Result.DENY) nativeClick.setCanceled(true);
        else {
            nativeClick.setUseBlock(decision.getUseBlock());
            nativeClick.setUseItem(decision.getUseItem());
        }
        return swing;
    }
}
