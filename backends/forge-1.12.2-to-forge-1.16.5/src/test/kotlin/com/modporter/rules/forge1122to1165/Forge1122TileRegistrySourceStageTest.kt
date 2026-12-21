package com.modporter.rules.forge1122to1165

import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class Forge1122TileRegistrySourceStageTest {
    @Test fun joinsDifferentNamedHoldersUsingCompilerIssuedRegistryKeys() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122TileTickForwardingStage.TARGET_ENV)
        val libraries=System.getenv(Forge1122TileTickForwardingStage.LIBRARIES_ENV)
        val bus=System.getenv(Forge1122TileTickForwardingStage.EVENTBUS_ENV)
        assumeTrue(old!=null&&target!=null&&libraries!=null&&bus!=null)
        val source=mapOf(
            "Actor.java" to """
                package proof; import net.minecraft.tileentity.TileEntity;
                public class Actor extends TileEntity { public Actor(){super();} }
            """.trimIndent(),
            "Hatch.java" to """
                package proof; import net.minecraft.block.BlockContainer; import net.minecraft.block.material.Material;
                import net.minecraft.tileentity.TileEntity; import net.minecraft.world.World;
                public class Hatch extends BlockContainer {
                    public Hatch(){super(Material.WOOD);}
                    @Override public TileEntity createNewTileEntity(World w,int j){return new Actor();}
                }
            """.trimIndent(),
            "OldBlocks.java" to """
                package proof; import java.lang.reflect.Field; import java.util.Locale; import net.minecraft.block.Block;
                public class OldBlocks {
                    public static final Block HATCH = new Hatch();
                    public static void setup() {
                        try {
                            for(Field f:OldBlocks.class.getDeclaredFields()) {
                                Object o=f.get(null);
                                if(o instanceof Block) {
                                    Block b=(Block)o;
                                    String id=f.getName().toLowerCase(Locale.ENGLISH);
                                    issue(id,b);
                                }
                            }
                        } catch(IllegalAccessException e) { throw new IllegalStateException(e); }
                    }
                    private static void issue(String id,Block block){block.setRegistryName("witness",id);}
                }
            """.trimIndent(),
            "OldTiles.java" to """
                package proof; import net.minecraft.tileentity.TileEntity; import net.minecraft.util.ResourceLocation;
                import net.minecraftforge.fml.common.registry.GameRegistry;
                public class OldTiles {
                    public static void setup(){issue(Actor.class,"tile");}
                    private static void issue(Class<? extends TileEntity> type,String key) {
                        GameRegistry.registerTileEntity(type,new ResourceLocation("witness",key));
                    }
                }
            """.trimIndent())
        val current=mapOf(
            "Actor.java" to """
                package proof; import net.minecraft.tileentity.TileEntity; import net.minecraft.tileentity.TileEntityType;
                public class Actor extends TileEntity { public Actor(TileEntityType<?> type){super(type);} }
            """.trimIndent(),
            "Hatch.java" to """
                package proof; import net.minecraft.block.AbstractBlock; import net.minecraft.block.Block; import net.minecraft.block.material.Material;
                public class Hatch extends Block { public Hatch(){super(AbstractBlock.Properties.create(Material.WOOD));} }
            """.trimIndent(),
            "CurrentBlocks.java" to """
                package proof; import net.minecraft.block.Block; import net.minecraftforge.fml.RegistryObject;
                import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
                import net.minecraftforge.registries.DeferredRegister; import net.minecraftforge.registries.ForgeRegistries;
                public class CurrentBlocks {
                    private static final DeferredRegister<Block> BLOCKS=DeferredRegister.create(ForgeRegistries.BLOCKS,"witness");
                    public static final RegistryObject<Block> RENAMED=BLOCKS.register("hatch",Hatch::new);
                    public static void bind(){BLOCKS.register(FMLJavaModLoadingContext.get().getModEventBus());}
                }
            """.trimIndent())
        val graph=NativeLegacyTileRegistrationGraph.read(listOf(Path.of(old)),source)
        assertEquals("witness:hatch",graph.blockId())
        assertEquals("witness:tile",graph.tileId())
        val cp=listOf(Path.of(target),Path.of(libraries),Path.of(bus))
        val plan=NativeTargetTileRegistrationSource.generate(cp,current,graph)
        assertEquals("proof.CurrentBlocks.RENAMED",plan.targetBlockHolder())
        assertTrue("proof.CurrentBlocks.RENAMED.get()" in plan.source())
        assertTrue("TYPES.register(\"tile\"" in plan.source())
        val wrong=current.toMutableMap().apply {
            computeIfPresent("CurrentBlocks.java"){_,s->s.replace("RENAMED","HATCH").replace("register(\"hatch\"","register(\"not_hatch\"")}
        }
        assertFailsWith<IllegalArgumentException>{NativeTargetTileRegistrationSource.generate(cp,wrong,graph)}
        val alias=source.toMutableMap().apply {
            computeIfPresent("OldBlocks.java"){_,s->s.replace("public static void setup()", "public static final Block ALIAS=HATCH; public static void setup()")}
        }
        assertFailsWith<IllegalArgumentException>{NativeLegacyTileRegistrationGraph.read(listOf(Path.of(old)),alias)}
        val existing=current.toMutableMap().apply {
            computeIfPresent("CurrentBlocks.java"){_,src->src.replace("public static void bind()", """
                private static final DeferredRegister<net.minecraft.tileentity.TileEntityType<?>> EXISTING =
                    DeferredRegister.create(ForgeRegistries.TILE_ENTITIES,"witness");
                public static void bind()
            """.trimIndent())}
        }
        assertFailsWith<IllegalArgumentException>{NativeTargetTileRegistrationSource.generate(cp,existing,graph)}
    }
}
