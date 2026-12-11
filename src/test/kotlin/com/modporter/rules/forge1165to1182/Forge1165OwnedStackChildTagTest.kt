package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedStackChildTagTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.item.ItemStack; import net.minecraft.item.Items; import net.minecraft.nbt.CompoundNBT; class W { "
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.ownedStackChildTag."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165OwnedStackTransferPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165OwnedStackTransferPass.childProfile,old,target,"").joinToString("\n"))
        return Forge1165OwnedStackTransferPass(marker,children=true)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent);Files.writeString(f,code)
        return f
    }
    @Test fun mutateAndReadSameChildWithReadOnlyAnalyze() {
        val code=header+"""int f(int v){ItemStack a=new ItemStack(Items.PAPER,1);CompoundNBT b=a.getOrCreateChildTag("child");b.putInt("n",v);return a.getOrCreateChildTag("child").getInt("n");} }"""
        val f=source(code)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("""net.minecraft.nbt.CompoundTag b=a.getOrCreateTagElement("child");b.putInt("n",v);""" in Files.readString(f))
    }
    @Test fun childAliasCannotEscapeViaIntOperand() {
        val code=header+"""int leak(Object p){return 7;} int f(){ItemStack a=new ItemStack(Items.PAPER,3);CompoundNBT b=a.getOrCreateChildTag("x");b.putInt("n",leak(b));return b.getInt("n");} }"""
        val f=source(code)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
    @Test fun officialWrongTypeReplacementKeepsOperationAndOrder() {
        val code=header+"""int f(int v){ItemStack a=new ItemStack(Items.STICK,2);a.getOrCreateTag().putInt("x",77);a.getOrCreateTagElement("x").putInt("n",v);return a.getOrCreateTagElement("x").getInt("n");} }"""
        val f=source(code)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""a.getOrCreateTag().putInt("x",77);a.getOrCreateTagElement("x").putInt("n",v);""" in Files.readString(f))
    }
    @Test fun wrongPinnedRolesAndNullDoNotWrite() {
        val code=header+"""int f(){ItemStack a=new ItemStack(Items.STICK,1);return a.getOrCreateChildTag(null).getInt("n");} }"""
        val f=source(code)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass().apply(root).skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
