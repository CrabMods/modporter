package proof.zen;
import ca.teamdman.zensummoning.common.Registrar;
import ca.teamdman.zensummoning.common.summoning.SummoningDirector;
import ca.teamdman.zensummoning.common.tiles.TileAltar;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.CapabilityItemHandler;

@Mod("zen_native_fixture")
public final class RitualProof {
 public RitualProof(){MinecraftForge.EVENT_BUS.addListener(this::run);}
 private static void req(boolean ok,String label){if(!ok)throw new AssertionError(label);}
 private void run(ServerStartedEvent e) {
  try {
   req(SummoningDirector.getSummonInfos().size()==2,"exact old-style CT registrations");
   req(SummoningDirector.getStackLimit()==1,"stack limit from scripts");
   ServerLevel level=e.getServer().overworld();
   BlockPos p=level.getSharedSpawnPos().above(12);
   var block=Registrar.ALTAR_BLOCK.get();
   if (level.getBlockState(p).getBlock()!=block) req(level.setBlockAndUpdate(p,block.defaultBlockState()),"native altar placement");
   req(level.getBlockEntity(p) instanceof TileAltar,"actual altar block entity");
   TileAltar tile=(TileAltar)level.getBlockEntity(p);
   IItemHandler inventory=tile.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY,null).orElseThrow(()->new AssertionError("no item capability"));
   req(inventory.getSlots()==1,"slot count");
   var keep=new ItemStack(Items.STICK);
   req(!tile.attemptSummon(keep,null).isSuccess() && keep.getCount()==1,"missing-reagent failure");
   req(inventory.insertItem(0,new ItemStack(Items.STONE,2),false).isEmpty(),"effective ingredient insert");
   var denied=new ItemStack(Items.BLAZE_ROD);
   var no=tile.attemptSummon(denied,null);
   req(!no.isSuccess() && no.getMessage().equals("zen_native_fixture.denied"),"script mutator denial");
   req(denied.getCount()==1 && inventory.getStackInSlot(0).getCount()==2,"denied attempt preserves items");
   var before=level.getEntitiesOfClass(Chicken.class,new AABB(p).inflate(5)).size();
   req(tile.attemptSummon(keep,null).isSuccess() && tile.isSummoning(),"normal ritual starts");
   req(keep.getCount()==1 && inventory.getStackInSlot(0).isEmpty(),"two reagents consumed, catalyst retained");
   req(!tile.attemptSummon(keep,null).isSuccess(),"busy altar refuses");
   for(int i=0;i<99;i++){
    TileAltar.onTick(level,p,block.defaultBlockState(),tile);
    if(i==36){
     CompoundTag saved=tile.saveWithoutMetadata();
     req(saved.getInt("summonCountdown")==63,"native NBT countdown");
     tile.load(saved);
     req(tile.isSummoning(),"native NBT restores in-flight ritual");
    }
   }
   req(tile.isSummoning() && level.getEntitiesOfClass(Chicken.class,new AABB(p).inflate(5)).size()==before,"no spawn after 99 calls");
   TileAltar.onTick(level,p,block.defaultBlockState(),tile);
   req(!tile.isSummoning() && level.getEntitiesOfClass(Chicken.class,new AABB(p).inflate(5)).size()==before+1,"one native spawn on 100th call");
   TileAltar.onTick(level,p,block.defaultBlockState(),tile);
   req(level.getEntitiesOfClass(Chicken.class,new AABB(p).inflate(5)).size()==before+1,"no duplicate next tick");
   System.out.println("ZEN_NATIVE_RITUAL_FIXTURE_OK");
  } catch(Throwable t){
   System.out.println("ZEN_NATIVE_RITUAL_FIXTURE_FAIL "+t);t.printStackTrace();
  }
 }
}
