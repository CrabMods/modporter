package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeStaticBoxTopPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeStaticBoxTopPass.TARGET_ENV)
    private val base="static final AxisAlignedBB[] boxes = new AxisAlignedBB[] {new AxisAlignedBB(0D,-0D,1,0,1,0)};"
    private val clip="static final AxisAlignedBB[] clip = new AxisAlignedBB[] {boxes[0].setMaxY(-1.5D)};"
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.util.math.AxisAlignedBB;\nclass Carrier {\n"+body+"\n}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun derivesFreshNormalizedClipOnAdjacentStaticFields() {
        assumeTrue(source!=null&&target!=null)
        val (file,raw)=write(base+clip)
        val pass=Forge1122NativeStaticBoxTopPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("legacyStaticBoxTop(boxes[0], -1.5D)"))
        assertTrue(after.contains("box.minX, box.minY, box.minZ, box.maxX, top, box.maxZ"))
    }
    @Test fun alteredProducerDynamicAccessAndUnsupportedVirtualSitesHoldWholeFile() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeStaticBoxTopPass(source,target,null)
        for(body in listOf(
            base+"static {boxes[0]=null;}"+clip,
            base+clip.replace("boxes[0]","boxes[2]"),
            base+clip.replace("-1.5D","top()")+"static double top(){return 1.5;}",
            base+clip+"AxisAlignedBB f(AxisAlignedBB box){return box.setMaxY(1.5D);}",
            base+clip+"static class Helper extends AxisAlignedBB {Helper(){super(0,0,0,1,1,1);} public AxisAlignedBB setMaxY(double y){return this;}}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun absentAndWrongAbiDoNotWrite() {
        val (f,raw)=write(base+clip)
        assertTrue(Forge1122NativeStaticBoxTopPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeStaticBoxTopPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
