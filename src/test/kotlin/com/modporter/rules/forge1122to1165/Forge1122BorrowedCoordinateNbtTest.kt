package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122BorrowedCoordinateNbtTest {
    @TempDir lateinit var temp:Path
    private val borrowed="""
        import net.minecraft.item.ItemStack;
        import net.minecraft.nbt.NBTUtil;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.util.math.BlockPos;
        import net.minecraftforge.common.util.Constants;
        class Probe {
         public BlockPos recover(ItemStack stack) {
          NBTTagCompound tag = stack.getTagCompound();
          if (tag == null || !tag.hasKey("saved", Constants.NBT.TAG_COMPOUND)) { return null; }
          return NBTUtil.getPosFromTag(tag.getCompoundTag("saved"));
         }
        }
    """.trimIndent()

    private data class Pins(val src:String,val target:String,val guava:String) {
        fun pass(path:String?=target)=Forge1122NbtCompoundPass(src,null,null,null,null,path,guava)
    }
    private fun pins():Pins {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122CoordinateNbtStage.BORROWED_TARGET_ENV)
        val guava=System.getenv(Forge1122CoordinateNbtStage.BORROWED_GUAVA_ENV)
        assumeTrue(listOf(old,target,guava).all{it!=null},"requires exact two SDKs and Guava")
        return Pins(requireNotNull(old),requireNotNull(target),requireNotNull(guava))
    }
    private fun fixture(name:String,raw:String):Pair<Path,Path> {
        val module=Files.createDirectory(temp.resolve(name))
        val file=Files.createDirectories(module.resolve("src/main/java")).resolve("Probe.java")
        Files.writeString(file,raw)
        return module to file
    }

    @Test fun ownedLocalBorrowNeverAllocatesOrMutatesAnItemStackTag() {
        val pass=pins().pass()
        for((i,original) in listOf(borrowed,borrowed.replace("Constants.NBT.TAG_COMPOUND","10")).withIndex()){
            val (work,file)=fixture("yes"+i,original)
            val preview=pass.analyze(work)
            assertEquals(listOf(Forge1122CoordinateNbtStage.BORROWED_RULE),preview.acceptedMatches,preview.toString())
            assertEquals(original,Files.readString(file))
            val apply=pass.apply(work)
            assertEquals(listOf(Forge1122CoordinateNbtStage.BORROWED_RULE),apply.acceptedMatches,apply.toString())
            val expected=original.replace("NBTTagCompound","CompoundNBT").replace("getTagCompound()","getTag()")
                .replace(".hasKey(",".contains(").replace(".getCompoundTag(",".getCompound(").replace(".getPosFromTag(",".readBlockPos(")
            assertEquals(expected,Files.readString(file))
            assertFalse(expected.contains("setTag")||expected.contains("getOrCreate"))
        }
    }

    @Test fun writerOrBoundaryPolicyDriftAndWrongAbiAreNeverInstalled() {
        val p=pins()
        val refused=listOf(
            borrowed.replace("tag == null || ",""),
            borrowed.replace("Constants.NBT.TAG_COMPOUND","99"),
            borrowed.replace("getCompoundTag(\"saved\")","getCompoundTag(\"other\")"),
            borrowed.replace("return NBTUtil","stack.setTagCompound(tag); return NBTUtil"),
            borrowed.replace("class Probe {","class Probe { static void x(Object o){}").replace("  return NBTUtil","  x(tag); return NBTUtil"),
            borrowed
        )
        for((index,raw) in refused.withIndex()) {
            val (work,file)=fixture("hold"+index,raw)
            val result=p.pass(if(index==5)p.src else p.target).apply(work)
            assertEquals(1,result.refusals.size,result.toString())
            assertEquals(0,result.changes.size,result.toString())
            assertEquals(raw,Files.readString(file))
        }
    }

    @Test fun absentProfileNeverSelectsTheBorrowedReaderPass() {
        val p=pins()
        val (work,file)=fixture("off",borrowed)
        val proof=p.pass(null).apply(work)
        assertTrue(proof.changes.none { it.ruleId==Forge1122CoordinateNbtStage.BORROWED_RULE })
        assertTrue(proof.refusals.none { it.ruleId==Forge1122CoordinateNbtStage.BORROWED_RULE })
        assertFalse(".readBlockPos(" in Files.readString(file))
    }
}
