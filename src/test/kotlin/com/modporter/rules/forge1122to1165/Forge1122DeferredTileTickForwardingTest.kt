package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122DeferredTileTickForwardingTest {
    @TempDir lateinit var tmp:Path

    @Test fun preservesTheExactDeferredHolderAndNativeModBusSource() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122TileTickForwardingStage.TARGET_ENV)
        val libs=System.getenv(Forge1122TileTickForwardingStage.LIBRARIES_ENV)
        val bus=System.getenv(Forge1122TileTickForwardingStage.EVENTBUS_ENV)
        assumeTrue(old!=null&&target!=null&&libs!=null&&bus!=null)
        val project=tmp.resolve("project")
        val source=project.resolve("src/main/java/proof/Counter.java")
        val input=tmp.resolve("Counter.java")
        Files.createDirectories(source.parent)
        val legacy="""
            package proof;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.ITickable;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            public class Counter extends TileEntity implements ITickable {
                private int count;
                public Counter() { super(); }
                public static void register() { GameRegistry.registerTileEntity(Counter.class, new ResourceLocation("witness", "step")); }
                @Override public void update() { count++; }
            }
        """.trimIndent()
        val prepared="""
            package proof;
            import net.minecraft.block.Blocks;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraftforge.fml.RegistryObject;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public class Counter extends TileEntity {
                private static final DeferredRegister<TileEntityType<?>> TILES = DeferredRegister.create(ForgeRegistries.TILE_ENTITIES, "witness");
                private static final RegistryObject<TileEntityType<Counter>> TYPE = TILES.register("step",
                    () -> TileEntityType.Builder.create(Counter::new, Blocks.STONE).build(null));
                private int count;
                public Counter() { super(TYPE.get()); }
                public static void register() { TILES.register(FMLJavaModLoadingContext.get().getModEventBus()); }
                public void update() { count++; }
            }
        """.trimIndent()
        Files.writeString(source,legacy)
        Files.writeString(input,prepared)
        val output=tmp.resolve("bridge")
        val stage=Forge1122TileTickForwardingStage(input,output,old,target,libs)
        val result=stage.apply(project)
        assertEquals(1,result.changes.size,result.errors.toString())
        val artifact=Files.readString(output.resolve("src/main/java/proof/Counter.java"))
        assertTrue("super(TYPE.get())" in artifact && "TILES.register(FMLJavaModLoadingContext.get().getModEventBus())" in artifact)
        assertTrue("void tick() { this.update(); }" in artifact && "void update() { count++; }" in artifact)
        assertTrue("registry_shape\tforge-deferred" in Files.readString(output.resolve("TILE-TICK-FORWARDING.tsv")))
        assertEquals(legacy,Files.readString(source))
        assertEquals(prepared,Files.readString(input))
        for ((i,candidate) in listOf(
            prepared.replace("TILES.register(\"step\"","TILES.register(\"other\""),
            prepared.replace("FMLJavaModLoadingContext.get().getModEventBus()", "net.minecraftforge.common.MinecraftForge.EVENT_BUS"),
            prepared.replace("public void update()", "public Object steal(){ return TYPE; } public void update()"),
            prepared.replace("public void update()", "public Object steal(){ return TILES; } public void update()")
        ).withIndex()) {
            Files.writeString(input,candidate)
            val out=tmp.resolve("held-$i")
            val denied=Forge1122TileTickForwardingStage(input,out,old,target,libs).apply(project)
            assertTrue(denied.errors.isNotEmpty())
            assertFalse(Files.exists(out))
            assertEquals(candidate,Files.readString(input))
        }
    }
}
