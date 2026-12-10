package bigtreeprobe;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Random;
import karob.bigtrees.KTreeCfg;
import karob.bigtrees.config.defaults.GreatOakDefaults;
import karob.bigtrees.generators.TreeWorldGenerator;
import karob.bigtrees.generators.WorldGenGreatOak;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldType;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;

@Mod(modid="bigtreeprobe", name="BigTrees Native Shape Probe", version="1.0",
     dependencies="required-after:bigtrees", acceptableRemoteVersions="*")
public final class NativeBigTreesProbe {
    private static final long WORLD_SEED=8675309L, SHAPE_SEED=9512831L;
    private static void need(boolean b,String what){if(!b)throw new IllegalStateException("BIGTREES_NATIVE_PROBE_FAIL "+what);}
    @Mod.EventHandler public void started(FMLServerStartedEvent event) {
        MinecraftServer server=FMLCommonHandler.instance().getMinecraftServerInstance();
        WorldServer world=net.minecraftforge.common.DimensionManager.getWorld(0);
        need(world.getSeed()==WORLD_SEED && world.getWorldType()==WorldType.FLAT,"isolated fixed-seed flat world");
        need(!KTreeCfg.isValidDimension(0),"explicit disabled overworld author config (natural generation negative)");
        need(KTreeCfg.rootsEnable,"authored roots enabled");
        final int x=1024,z=1024,y=16,dx=96;
        // For a new fixture-only world. Terrain basis is native vanilla grass and real chunks;
        // positive calls authored algorithm, not the natural RNG fixture.
        for(int bx=x-36;bx<=x+36;bx++)
            for(int bz=z-36;bz<=z+36;bz++){
                world.setBlockState(new BlockPos(bx,y-1,bz),Blocks.GRASS.getDefaultState(),2);
                need(world.isAirBlock(new BlockPos(bx,y+1,bz)),"already modified fixture area");
            }
        BlockPos begin=new BlockPos(x,y,z);
        new TreeWorldGenerator().generate(new Random(SHAPE_SEED),x>>4,z>>4,world,null,null);
        need(world.isAirBlock(begin),"native wrapper disabled-dimension path");
        WorldGenGreatOak nativeOak=new WorldGenGreatOak(false);
        nativeOak.setTreeConfiguration(new GreatOakDefaults());
        need(nativeOak.generate(world,new Random(SHAPE_SEED),begin),"authored direct Great Oak must grow");
        BlockPos negative=begin.add(dx,0,0);
        world.setBlockState(negative.down(),Blocks.STONE.getDefaultState(),2);
        WorldGenGreatOak refused=new WorldGenGreatOak(false);
        refused.setTreeConfiguration(new GreatOakDefaults());
        need(!refused.generate(world,new Random(SHAPE_SEED),negative)&&world.isAirBlock(negative),"authored unsupported base must not grow");
        int logs=0,leaves=0,maxY=Integer.MIN_VALUE,minY=Integer.MAX_VALUE;
        MessageDigest hash;
        try{hash=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        for(int bx=x-36;bx<=x+36;bx++)for(int bz=z-36;bz<=z+36;bz++)for(int by=1;by<=y+68;by++) {
            IBlockState state=world.getBlockState(new BlockPos(bx,by,bz));
            int kind=state.getBlock()==Blocks.LOG?1:state.getBlock()==Blocks.LEAVES?2:0;
            if(kind==0)continue;
            if(kind==1) logs++; else leaves++;
            minY=Math.min(minY,by);maxY=Math.max(maxY,by);
            hash.update(ByteBuffer.allocate(20).putInt(bx-x).putInt(by-y).putInt(bz-z).putInt(kind)
                .putInt(state.getBlock().getMetaFromState(state)).array());
        }
        need(logs>20&&leaves>90&&maxY-y>=23&&minY<y,"authored giant canopy, wood and root structure");
        StringBuilder hex=new StringBuilder();
        for(byte b:hash.digest())hex.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        System.out.println("BIGTREES_NATIVE_PROBE_PASS fixedSeed="+WORLD_SEED+" shapeSeed="+SHAPE_SEED
            +" logs="+logs+" leaves="+leaves+" bottom="+minY+" top="+maxY+" voxelSha256="+hex
            +" negativeDisabledDimension=1 negativeNonSoil=1");
    }
}
