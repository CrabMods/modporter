package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122CoordinateNbtStageTest {
    @TempDir lateinit var temp:Path
    private val direct="""
        import net.minecraft.nbt.NBTUtil;
        import net.minecraft.util.math.BlockPos;
        class Probe { BlockPos copy(BlockPos p) { return NBTUtil.getPosFromTag(NBTUtil.createPosTag(p)); } }
    """.trimIndent()
    private val outer="""
        import net.minecraft.nbt.NBTUtil;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.util.math.BlockPos;
        class Probe { BlockPos save(BlockPos p) { final NBTTagCompound outer=new NBTTagCompound(); outer.setTag("AnchorPos", NBTUtil.createPosTag(p)); return NBTUtil.getPosFromTag(outer.getCompoundTag("AnchorPos")); } }
    """.trimIndent()

    private fun fixture(name:String,text:String):Pair<Path,Path> {
        val folder=Files.createDirectory(temp.resolve(name))
        val file=Files.createDirectories(folder.resolve("src/main/java")).resolve("Probe.java")
        Files.writeString(file,text)
        return folder to file
    }

    private data class Pins(val old:String,val target:String,val guava:String){
        fun pass(abi:String?=target)=Forge1122NbtCompoundPass(old,null,null,abi,guava)
    }
    private fun pins():Pins {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122CoordinateNbtStage.TARGET_ENV)
        val guava=System.getenv(Forge1122CoordinateNbtStage.GUAVA_ENV)
        assumeTrue(listOf(old,target,guava).all{it!=null},"requires exact two SDKs and Guava")
        return Pins(requireNotNull(old),requireNotNull(target),requireNotNull(guava))
    }

    @Test fun nativeCoordinateCallbacksAndFreshSiblingAreSelectedAsOneTypedChange() {
        val p=pins()
        val pass=p.pass()
        for((index,text) in listOf(direct,outer).withIndex()) {
            val (work,file)=fixture("positive"+index,text)
            assertEquals(1,pass.analyze(work).acceptedMatches.size)
            assertEquals(text,Files.readString(file))
            val proof=pass.apply(work)
            assertEquals(listOf(Forge1122CoordinateNbtStage.RULE),proof.acceptedMatches,proof.toString())
            assertEquals(text.replace("NBTTagCompound","CompoundNBT")
                .replace(".getPosFromTag(",".readBlockPos(").replace(".createPosTag(",".writeBlockPos(")
                .replace(".setTag(",".put(").replace(".getCompoundTag(",".getCompound("),
                Files.readString(file))
        }
    }

    @Test fun escapedTagsEffectsExternalOwnersAndWrongAbiStayByteIdentical() {
        val p=pins()
        val bad=listOf(
            direct.replace("BlockPos copy","Object copy")
                .replace("NBTUtil.getPosFromTag(NBTUtil.createPosTag(p))","NBTUtil.createPosTag(p)"),
            outer.replace("outer.setTag","escape(outer); outer.setTag").replace("class Probe {","class Probe { static void escape(Object x){}"),
            direct.replace("NBTUtil.getPosFromTag","effect().getPosFromTag")
                .replace("class Probe {","class Probe { static NBTUtil effect(){throw new IllegalStateException();}"),
            outer.replace("BlockPos p)","BlockPos p,NBTTagCompound outside)").replace("outer.getCompoundTag","outside.getCompoundTag"),
            outer
        )
        for((index,text) in bad.withIndex()){
            val (work,file)=fixture("bad"+index,text)
            val result=p.pass(if(index==4)p.old else p.target).apply(work)
            assertEquals(1,result.refusals.size,result.toString())
            assertEquals(0,result.changes.size,result.toString())
            assertEquals(text,Files.readString(file))
        }
    }

    @Test fun absentProfileDoesNotEnableNewCoordinateRule() {
        val p=pins()
        val (work,file)=fixture("ordinary-unconfigured",direct)
        val r=p.pass(null).apply(work)
        assertTrue(r.changes.none{it.ruleId==Forge1122CoordinateNbtStage.RULE},r.toString())
        assertTrue(r.refusals.none{it.ruleId==Forge1122CoordinateNbtStage.RULE},r.toString())
        assertEquals(direct,Files.readString(file))
    }
}
