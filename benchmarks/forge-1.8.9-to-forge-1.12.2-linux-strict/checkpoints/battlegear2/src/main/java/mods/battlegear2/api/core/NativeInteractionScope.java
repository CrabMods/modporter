package mods.battlegear2.api.core;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHand;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

/**
 * Forge 1.12.2 bridge for Battlegear's click handlers. A Forge click is for one real
 * hand; its counterpart stack always comes from the other physical native hand.
 * Nothing is posted or replayed from here, and client-only empty clicks stay client-only.
 */
public final class NativeInteractionScope {
    public enum Action { LEFT_BLOCK, LEFT_EMPTY, RIGHT_BLOCK, RIGHT_ITEM, RIGHT_EMPTY, ENTITY, ENTITY_SPECIFIC }
    public final PlayerInteractEvent event;
    public final Action action;
    public final EntityPlayer player;
    public final EnumHand hand;

    private NativeInteractionScope(PlayerInteractEvent event, Action action) {
        this.event = event;
        this.action = action;
        this.player = event.getEntityPlayer();
        this.hand = event.getHand();
        if (this.player == null || this.hand == null)
            throw new IllegalArgumentException("Interaction without a native player or hand");
    }

    /** Return null for a future subclass rather than introducing an implicit Battlegear action. */
    public static NativeInteractionScope from(PlayerInteractEvent event) {
        if (event instanceof PlayerInteractEvent.LeftClickBlock) return new NativeInteractionScope(event, Action.LEFT_BLOCK);
        if (event instanceof PlayerInteractEvent.LeftClickEmpty) return new NativeInteractionScope(event, Action.LEFT_EMPTY);
        if (event instanceof PlayerInteractEvent.RightClickBlock) return new NativeInteractionScope(event, Action.RIGHT_BLOCK);
        if (event instanceof PlayerInteractEvent.RightClickItem) return new NativeInteractionScope(event, Action.RIGHT_ITEM);
        if (event instanceof PlayerInteractEvent.RightClickEmpty) return new NativeInteractionScope(event, Action.RIGHT_EMPTY);
        if (event instanceof PlayerInteractEvent.EntityInteractSpecific) return new NativeInteractionScope(event, Action.ENTITY_SPECIFIC);
        if (event instanceof PlayerInteractEvent.EntityInteract) return new NativeInteractionScope(event, Action.ENTITY);
        return null;
    }

    public boolean isOffHand() { return hand == EnumHand.OFF_HAND; }
    public ItemStack held() { return player.getHeldItem(hand); }
    public ItemStack otherHeld() {
        return player.getHeldItem(isOffHand() ? EnumHand.MAIN_HAND : EnumHand.OFF_HAND);
    }

    /**
     * Snapshot only typed block events for the existing hand-listener decision path.
     * An unposted copy prevents native subscriptions from firing for a second time.
     */
    public PlayerInteractEvent copyBlockEvent() {
        if (event instanceof PlayerInteractEvent.LeftClickBlock) {
            PlayerInteractEvent.LeftClickBlock in = (PlayerInteractEvent.LeftClickBlock) event;
            PlayerInteractEvent.LeftClickBlock out =
                    new PlayerInteractEvent.LeftClickBlock(player, in.getPos(), in.getFace(), in.getHitVec());
            out.setCanceled(in.isCanceled());
            out.setUseBlock(in.getUseBlock());
            out.setUseItem(in.getUseItem());
            out.setCancellationResult(in.getCancellationResult());
            return out;
        }
        if (event instanceof PlayerInteractEvent.RightClickBlock) {
            PlayerInteractEvent.RightClickBlock in = (PlayerInteractEvent.RightClickBlock) event;
            PlayerInteractEvent.RightClickBlock out =
                    new PlayerInteractEvent.RightClickBlock(player, hand, in.getPos(), in.getFace(), in.getHitVec());
            out.setCanceled(in.isCanceled());
            out.setUseBlock(in.getUseBlock());
            out.setUseItem(in.getUseItem());
            out.setCancellationResult(in.getCancellationResult());
            return out;
        }
        throw new IllegalStateException("Only native block clicks can be copied for a hand listener");
    }
}
