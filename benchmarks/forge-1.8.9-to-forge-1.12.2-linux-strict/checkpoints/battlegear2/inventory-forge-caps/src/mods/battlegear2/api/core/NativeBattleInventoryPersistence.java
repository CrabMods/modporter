package mods.battlegear2.api.core;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/**
 * Register only a separately versioned Forge entity payload. The stock inventory
 * retains ownership of its NBT Slot 150; unmarked old data is never guessed.
 */
@Mod.EventBusSubscriber(modid="battlegear2")
public final class NativeBattleInventoryPersistence {
    private static final ResourceLocation KEY=new ResourceLocation("battlegear2","battle_inventory");
    private NativeBattleInventoryPersistence() { }

    @SubscribeEvent public static void attach(AttachCapabilitiesEvent<Entity> event) {
        if(event.getObject() instanceof EntityPlayer)
            event.addCapability(KEY,new State((EntityPlayer)event.getObject()));
    }

    private static final class State implements ICapabilitySerializable<NBTTagCompound> {
        private final EntityPlayer owner;
        private NBTTagCompound pending;
        private State(EntityPlayer owner) {this.owner=owner;}
        @Override public boolean hasCapability(Capability<?> requested,EnumFacing facing) {return false;}
        @Override public <T> T getCapability(Capability<T> requested,EnumFacing facing) {return null;}

        @Override public NBTTagCompound serializeNBT() {
            if(pending!=null)return pending.copy();
            if(!(owner.inventory instanceof InventoryPlayerBattle))return new NBTTagCompound();
            return ((InventoryPlayerBattle)owner.inventory).captureOwnerImage(new NBTTagList())
                    .getCompoundTag("Battlegear");
        }
        @Override public void deserializeNBT(NBTTagCompound raw) {
            if(raw.hasNoTags())return;
            pending=raw.copy();
            if(owner.inventory instanceof InventoryPlayerBattle) {
                try {
                    ((InventoryPlayerBattle)owner.inventory).readBattleImage(raw);
                    pending=null;
                } catch(IllegalArgumentException | IllegalStateException unresolvedVersionOrItem) {
                    // Keep unknown authoritative records, never silently replace the saved payload.
                }
            }
        }
    }
}
