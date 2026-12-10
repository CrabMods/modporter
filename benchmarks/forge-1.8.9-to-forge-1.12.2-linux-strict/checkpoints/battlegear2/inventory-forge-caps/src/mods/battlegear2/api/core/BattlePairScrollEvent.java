package mods.battlegear2.api.core;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.event.entity.player.PlayerEvent;
/** Native local scroll intent; actual pair selection remains server-authoritative. */
public final class BattlePairScrollEvent extends PlayerEvent {
    private final int pair;
    public BattlePairScrollEvent(EntityPlayer player,int pair) {
        super(player);
        this.pair=pair;
    }
    public int requestedPair() {return pair;}
}
