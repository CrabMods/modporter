package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165FluidStackNbtTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.fluidStackNbt."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165FluidStackNbtPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165FluidStackNbtPass.profile,old,target,"").joinToString("\n"))
        return Forge1165FluidStackNbtPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.fluid.Fluids; import net.minecraft.nbt.CompoundNBT; import net.minecraftforge.fluids.FluidStack; class W { "+code+" }")
        return f
    }

    @Test fun preservesSignedAmountAndRevivesExactNativeWaterStack() {
        val f=source("int f(int n){return FluidStack.loadFluidStackFromNBT(new FluidStack(Fluids.WATER,n).writeToNBT(new CompoundNBT())).getAmount();}")
        val before=Files.readString(f)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        assertTrue("new FluidStack(net.minecraft.world.level.material.Fluids.WATER,n).writeToNBT(new net.minecraft.nbt.CompoundTag())" in Files.readString(f))
    }

    @Test fun preservesSourceFluidNameSchemaWithOfficialOldSdk() {
        val f=source("""String f(int n){return new FluidStack(Fluids.LAVA,n).writeToNBT(new CompoundNBT()).getString("FluidName");}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""net.minecraft.world.level.material.Fluids.LAVA,n).writeToNBT(new net.minecraft.nbt.CompoundTag()).getString("FluidName")""" in Files.readString(f))
    }

    @Test fun unsupportedAliasedTagRefusesTheWholeCohort() {
        val f=source("""int f(CompoundNBT tag){return FluidStack.loadFluidStackFromNBT(tag).getAmount();}
            int g(){return new FluidStack(Fluids.WATER,1).writeToNBT(new CompoundNBT()).getInt("Amount");}""")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("""int f(){return new FluidStack(Fluids.WATER,1).writeToNBT(new CompoundNBT()).getInt("Amount");}""")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
