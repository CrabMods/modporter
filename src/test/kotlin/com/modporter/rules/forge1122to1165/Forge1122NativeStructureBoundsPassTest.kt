package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeStructureBoundsPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeStructureBoundsPass.TARGET_ENV)
    private val header="import net.minecraft.world.gen.structure.StructureBoundingBox;\n"
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw=header+"class Carrier {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun exactFreshArrayAndSixArgumentConstructionKeepClosedScalarFields() {
        assumeTrue(source!=null&&target!=null)
        val (f,raw)=write("""
            static int step(int value) {return value;}
            int observe(int[] input){
                StructureBoundingBox b = new StructureBoundingBox(input);
                return b.maxZ + new StructureBoundingBox(step(8),step(7),step(5),step(2),step(1),step(-9)).minX;
            }
        """.trimIndent())
        val pass=Forge1122NativeStructureBoundsPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("MutableBoundingBox(input)"))
        assertTrue(after.contains("MutableBoundingBox(step(8),step(7),step(5),step(2),step(1),step(-9)).minX"))
        assertFalse(after.contains("StructureBoundingBox"))
    }
    @Test fun outwardIdentityAlternateConstructorAndBorrowedBoxesStayUnchanged() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeStructureBoundsPass(source,target,null)
        for(body in listOf(
            "Object f(int[] a){StructureBoundingBox b=new StructureBoundingBox(a);int x=b.minX;return b;}",
            "int f(StructureBoundingBox b){return b.minY;}",
            "int f(int[] a){StructureBoundingBox b=new StructureBoundingBox(a){};return b.minY;}",
            "int f(){return new StructureBoundingBox().minY;}",
            "int f(int[] a){StructureBoundingBox b=new StructureBoundingBox(a); b=new StructureBoundingBox(a);return b.minY;}",
            "String f(int[] a){StructureBoundingBox b=new StructureBoundingBox(a);return b.getClass().getName()+b.minY;}",
            "int f(int[] a){StructureBoundingBox b=new StructureBoundingBox(a);return b.minY+StructureBoundingBox.class.getName().length();}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty(),body)
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun wrongAndMissingTargetStayUnchanged() {
        val (f,raw)=write("int f(int[] a){return new StructureBoundingBox(a).minX;}")
        assertTrue(Forge1122NativeStructureBoundsPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeStructureBoundsPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
