package com.modporter.fixture.bg2;

import mods.battlegear2.items.arrows.LegacyArrowLaunch;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.entity.projectile.EntityTippedArrow;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import org.apache.logging.log4j.LogManager;

@Mod(modid="modporter_bg2_arrow_launch",version="1",acceptableRemoteVersions="*")
public final class NativeVanillaArrowLaunchFixture {
    private static void req(boolean x,String s){if(!x) throw new AssertionError(s);}
    private static boolean near(double x,double y){return Math.abs(x-y)<0.0001;}
    @Mod.EventHandler public void ready(FMLServerStartedEvent event) {
        WorldServer w=FMLCommonHandler.instance().getMinecraftServerInstance().getWorld(0);
        EntityPlayer owner=FakePlayerFactory.getMinecraft(w);
        float[][] inputs={{0,0,.25F},{90,0,1F},{180,45,2F},{-90,-35,.5F}};
        for(float[] row:inputs) {
            owner.setPositionAndRotation(25.5D,80.25D,-14.75D,row[0],row[1]);
            owner.motionX=0.25D;owner.motionY=-0.1D;owner.motionZ=0.35D;
            EntityArrow arrow=((net.minecraft.item.ItemArrow)Items.ARROW).createArrow(w,new ItemStack(Items.ARROW),owner);
            req(arrow instanceof EntityTippedArrow && arrow.shootingEntity==owner,"real stock arrow owner/factory");
            req(LegacyArrowLaunch.prepare(arrow,owner,row[2])==arrow,"preserve arrow identity");
            double y=Math.toRadians(row[0]),p=Math.toRadians(row[1]);
            req(near(arrow.posX,owner.posX-Math.cos(y)*.16) &&
                near(arrow.posY,owner.posY+owner.getEyeHeight()-.10) &&
                near(arrow.posZ,owner.posZ-Math.sin(y)*.16),"original directional muzzle geometry");
            double vx=-Math.sin(y)*Math.cos(p), vy=-Math.sin(p), vz=Math.cos(y)*Math.cos(p);
            double speed=Math.sqrt(arrow.motionX*arrow.motionX+arrow.motionY*arrow.motionY+arrow.motionZ*arrow.motionZ);
            req(Math.abs(speed-row[2]*1.5D)<row[2]*0.1D &&
                    (arrow.motionX*vx+arrow.motionY*vy+arrow.motionZ*vz)/speed>.99D,
                    "legacy aim/charge independent of newer shooter motion boost");
            req(arrow.pickupStatus==EntityArrow.PickupStatus.ALLOWED,"author survival arrow pickup");
        }
        LogManager.getLogger("modporter_bg2_arrow_launch").info("BATTLEGEAR_NATIVE_ARROW_LAUNCH_COMPONENT_PASS native_stock_class=1 geometry_samples=4 moving_owner=1 pickup=1");
    }
}
