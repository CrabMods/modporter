package com.modporter.fixture.bg2;
import mods.battlegear2.api.core.NativeOffhandProjectionScope;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHand;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;

@Mod(modid="modporter_bg2_offhand_projection",version="1",acceptableRemoteVersions="*")
public final class NativeOffhandProjectionFixture {
    private static void req(boolean x,String s){if(!x) throw new AssertionError(s);}
    @Mod.EventHandler public void ready(FMLServerStartedEvent event) {
        EntityPlayer p=FakePlayerFactory.getMinecraft(FMLCommonHandler.instance().getMinecraftServerInstance().getWorld(0));
        ItemStack main=new ItemStack(Items.WOODEN_SWORD),off=new ItemStack(Items.DIAMOND_SWORD);
        p.inventory.currentItem=0;
        p.setHeldItem(EnumHand.MAIN_HAND,main);
        p.setHeldItem(EnumHand.OFF_HAND,off);
        p.getAttributeMap().applyAttributeModifiers(main.getAttributeModifiers(EntityEquipmentSlot.MAINHAND));
        final double mainAttack=p.getEntityAttribute(SharedMonsterAttributes.ATTACK_DAMAGE).getAttributeValue();
        final RuntimeException deliberatelyThrown=new RuntimeException("fixture abort after consuming");
        try {
            NativeOffhandProjectionScope.apply(p,()->{
                req(NativeOffhandProjectionScope.isProjected(p)&&p.getHeldItemMainhand()==off&&p.getHeldItemOffhand()==main,"actual held identities");
                req(p.getEntityAttribute(SharedMonsterAttributes.ATTACK_DAMAGE).getAttributeValue()>mainAttack,"actual temporarily held damage");
                try {NativeOffhandProjectionScope.apply(p,()->true);throw new AssertionError("accepted nested projection");}
                catch(IllegalStateException expected) {req(p.getHeldItemMainhand()==off,"nested condition left state intact");}
                p.setHeldItem(EnumHand.MAIN_HAND,ItemStack.EMPTY);
                throw deliberatelyThrown;
            });
            throw new AssertionError("exception lost");
        } catch(RuntimeException received) {req(received==deliberatelyThrown,"scope retains original failure");}
        req(!NativeOffhandProjectionScope.isProjected(p)&&p.getHeldItemMainhand()==main&&p.getHeldItemOffhand().isEmpty(),"owners restored; no resurrection");
        req(p.getEntityAttribute(SharedMonsterAttributes.ATTACK_DAMAGE).getAttributeValue()==mainAttack,"no attack modifier leak");
        p.getAttributeMap().removeAttributeModifiers(main.getAttributeModifiers(EntityEquipmentSlot.MAINHAND));
        LogManager.getLogger("modporter_bg2_offhand_projection").info("BATTLEGEAR_NATIVE_OFFHAND_PROJECTION_COMPONENT_PASS actual_hand_identity=1 real_attributes=1 exception_safe=1 nested_rejected=1 consumed_not_restored=1");
    }
}
