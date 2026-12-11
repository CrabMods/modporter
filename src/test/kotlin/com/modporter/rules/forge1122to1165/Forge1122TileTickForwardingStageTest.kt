package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122TileTickForwardingStageTest {
    @TempDir lateinit var tmp:Path

    @Test fun generatedTickCallsSamePublicUpdateInExistingRegistryShape() {
        val oldAbi=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val targetAbi=System.getenv(Forge1122TileTickForwardingStage.TARGET_ENV)
        val targetLibs=System.getenv(Forge1122TileTickForwardingStage.LIBRARIES_ENV)
        assumeTrue(oldAbi != null && targetAbi != null && targetLibs != null)
        val oldProject=tmp.resolve("old")
        val source=oldProject.resolve("src/main/java/proof/Counter.java")
        Files.createDirectories(source.parent)
        val target=tmp.resolve("Counter.java")
        val initial="""
            package proof;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.util.ITickable;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            public class Counter extends TileEntity implements ITickable, java.io.Serializable {
                private int count = 6;
                public Counter() { super(); }
                public static void register() { GameRegistry.registerTileEntity(Counter.class, new ResourceLocation("witness", "test")); }
                @Override public void update() { count = Math.min(22, count + 1); }
            }
        """.trimIndent()
        val prepared="""
            package proof;
            import net.minecraft.block.Blocks;
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.tileentity.TileEntityType;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.ResourceLocation;
            public class Counter extends TileEntity implements java.io.Serializable {
                private static final TileEntityType<Counter> TYPE = TileEntityType.Builder.create(Counter::new, Blocks.STONE).build(null);
                private int count = 6;
                public Counter() { super(TYPE); }
                public static void register() { Registry.register(Registry.BLOCK_ENTITY_TYPE, new ResourceLocation("witness", "test"), TYPE); }
                public void update() { count = Math.min(22, count + 1); }
            }
        """.trimIndent()
        Files.writeString(source,initial)
        Files.writeString(target,prepared)
        val out=tmp.resolve("verified")
        val stage=Forge1122TileTickForwardingStage(target,out,oldAbi,targetAbi,targetLibs)
        assertEquals(1,stage.analyze(oldProject).changes.size)
        assertFalse(Files.exists(out))
        val applied=stage.apply(oldProject)
        assertEquals(1,applied.changes.size,applied.errors.toString())
        assertEquals(initial,Files.readString(source))
        assertEquals(prepared,Files.readString(target))
        val final=Files.readString(out.resolve("src/main/java/proof/Counter.java"))
        assertTrue("java.io.Serializable, net.minecraft.tileentity.ITickableTileEntity" in final)
        assertTrue("public void update() { count = Math.min(22, count + 1); }" in final)
        assertTrue("public void tick() { this.update(); }" in final)
        for ((i,variant) in listOf(
            prepared.replace("count = 6","count = 7"),
            prepared.replace("public void update()", "public synchronized void update()"),
            prepared.replace("\"witness\", \"test\"","\"witness\", \"other\""),
            prepared.replace("public void update()", "public void tick(){} public void update()")
        ).withIndex()) {
            Files.writeString(target,variant)
            val blocked=tmp.resolve("blocked-$i")
            assertTrue(Forge1122TileTickForwardingStage(target,blocked,oldAbi,targetAbi,targetLibs).apply(oldProject).changes.isEmpty())
            assertFalse(Files.exists(blocked))
            assertEquals(variant,Files.readString(target))
        }
    }
}
