package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122To1165RuleContractsTest {
    @TempDir lateinit var temp: Path

    @Test fun `class-renames table binds all reviewed guarded and one-way merge contracts`() {
        val renames = Forge1122TypeAndMemberMap.fqnRenames
        // Guarded 1:1 contracts
        assertEquals("net.minecraft.block.BlockState", renames["net.minecraft.block.state.IBlockState"])
        assertEquals("net.minecraft.nbt.CompoundNBT", renames["net.minecraft.nbt.NBTTagCompound"])
        assertEquals("net.minecraft.nbt.ListNBT", renames["net.minecraft.nbt.NBTTagList"])
        assertEquals("net.minecraftforge.eventbus.api.SubscribeEvent", renames["net.minecraftforge.fml.common.eventhandler.SubscribeEvent"])
        assertEquals("net.minecraftforge.eventbus.api.Event", renames["net.minecraftforge.fml.common.eventhandler.Event"])
        assertEquals("net.minecraftforge.api.distmarker.Dist", renames["net.minecraftforge.fml.relauncher.Side"])
        assertEquals("net.minecraftforge.api.distmarker.OnlyIn", renames["net.minecraftforge.fml.relauncher.SideOnly"])
        assertEquals("net.minecraft.util.Direction", renames["net.minecraft.util.EnumFacing"])
        assertEquals("net.minecraft.util.Hand", renames["net.minecraft.util.EnumHand"])
        assertEquals("net.minecraft.util.ActionResultType", renames["net.minecraft.util.EnumActionResult"])
        assertEquals("net.minecraft.entity.LivingEntity", renames["net.minecraft.entity.EntityLivingBase"])
        assertEquals("net.minecraft.entity.player.PlayerEntity", renames["net.minecraft.entity.player.EntityPlayer"])
        assertEquals("net.minecraft.world.server.ServerWorld", renames["net.minecraft.world.WorldServer"])
        assertEquals("net.minecraft.client.world.ClientWorld", renames["net.minecraft.client.multiplayer.WorldClient"])
        assertEquals("com.mojang.blaze3d.systems.RenderSystem", renames["net.minecraft.client.renderer.GlStateManager"])

        // One-way many-to-one merge contracts
        for (initEvent in listOf(
            "net.minecraftforge.fml.common.event.FMLPreInitializationEvent",
            "net.minecraftforge.fml.common.event.FMLInitializationEvent",
            "net.minecraftforge.fml.common.event.FMLPostInitializationEvent",
        )) {
            assertEquals("net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent", renames[initEvent])
        }
        for (pillar in listOf(
            "net.minecraft.block.BlockLog",
            "net.minecraft.block.BlockOldLog",
            "net.minecraft.block.BlockRotatedPillar",
        )) {
            assertEquals("net.minecraft.block.RotatedPillarBlock", renames[pillar])
        }
        for (fluid in listOf(
            "net.minecraft.block.BlockLiquid",
            "net.minecraft.block.BlockDynamicLiquid",
            "net.minecraft.block.BlockStaticLiquid",
        )) {
            assertEquals("net.minecraft.block.FlowingFluidBlock", renames[fluid])
        }
        for (registry in listOf(
            "net.minecraftforge.fml.common.registry.GameRegistry",
            "net.minecraftforge.fml.common.registry.EntityRegistry",
            "net.minecraftforge.fml.common.registry.ForgeRegistries",
        )) {
            assertEquals("net.minecraftforge.registries.ForgeRegistries", renames[registry])
        }
    }

    @Test fun `typed api pass rewrites owned reviewed types and leaves unrelated user symbols untouched`() {
        val srcDir = Files.createDirectories(temp.resolve("src/main/java/com/example/contracts"))
        val ownedFile = srcDir.resolve("OwnedContracts.java")
        Files.writeString(
            ownedFile,
            """
            package com.example.contracts;

            import net.minecraft.block.state.IBlockState;
            import net.minecraft.entity.EntityLivingBase;
            import net.minecraft.nbt.NBTTagCompound;
            import net.minecraft.nbt.NBTTagList;
            import net.minecraft.util.EnumFacing;
            import net.minecraft.util.EnumHand;
            import net.minecraftforge.fml.relauncher.Side;

            public class OwnedContracts {
                public IBlockState state;
                public NBTTagCompound tag;
                public NBTTagList list;
                public EnumFacing facing;
                public EnumHand hand;
                public EntityLivingBase living;
                public Side side;
            }
            """.trimIndent(),
        )

        val customDir = Files.createDirectories(temp.resolve("src/main/java/com/example/custom"))
        Files.writeString(customDir.resolve("IBlockState.java"), "package com.example.custom; public interface IBlockState {}")
        Files.writeString(customDir.resolve("NBTTagCompound.java"), "package com.example.custom; public class NBTTagCompound {}")
        Files.writeString(customDir.resolve("EnumFacing.java"), "package com.example.custom; public enum EnumFacing { NORTH }")

        val unrelatedFile = srcDir.resolve("UnrelatedContracts.java")
        Files.writeString(
            unrelatedFile,
            """
            package com.example.contracts;

            import com.example.custom.EnumFacing;
            import com.example.custom.IBlockState;
            import com.example.custom.NBTTagCompound;

            public class UnrelatedContracts {
                public IBlockState state;
                public NBTTagCompound tag;
                public EnumFacing facing = EnumFacing.NORTH;
            }
            """.trimIndent(),
        )

        val pass = Forge1122To1165TypedApiPass(null)
        val result = pass.apply(temp)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(Forge1122To1165TypedApiPass.RULE_TYPE_RENAMES in pass.registeredRuleIds)
        assertTrue(result.changes.isNotEmpty(), "Expected typed API changes for owned 1.12.2 contracts")
        assertTrue(result.changes.all { it.ruleId in pass.registeredRuleIds }, result.changes.map { it.ruleId }.toString())

        val ownedAfter = Files.readString(ownedFile)
        assertTrue("import net.minecraft.block.BlockState;" in ownedAfter, ownedAfter)
        assertTrue("import net.minecraft.nbt.CompoundNBT;" in ownedAfter, ownedAfter)
        assertTrue("import net.minecraft.nbt.ListNBT;" in ownedAfter, ownedAfter)
        assertTrue("import net.minecraft.util.Direction;" in ownedAfter, ownedAfter)
        assertTrue("import net.minecraft.util.Hand;" in ownedAfter, ownedAfter)
        assertTrue("import net.minecraft.entity.LivingEntity;" in ownedAfter, ownedAfter)
        assertTrue("import net.minecraftforge.api.distmarker.Dist;" in ownedAfter, ownedAfter)
        assertFalse("NBTTagCompound" in ownedAfter, ownedAfter)
        assertFalse("IBlockState" in ownedAfter, ownedAfter)

        val unrelatedAfter = Files.readString(unrelatedFile)
        assertTrue("import com.example.custom.IBlockState;" in unrelatedAfter, unrelatedAfter)
        assertTrue("import com.example.custom.NBTTagCompound;" in unrelatedAfter, unrelatedAfter)
        assertTrue("import com.example.custom.EnumFacing;" in unrelatedAfter, unrelatedAfter)
        assertFalse("CompoundNBT" in unrelatedAfter, unrelatedAfter)
        assertFalse("net.minecraft.block.BlockState" in unrelatedAfter, unrelatedAfter)
        assertFalse("net.minecraft.util.Direction" in unrelatedAfter, unrelatedAfter)
    }
}
