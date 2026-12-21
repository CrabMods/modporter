package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeSlotMetadataPassTest {
    @TempDir lateinit var root: Path
    private val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeSlotMetadataPass.TARGET_ENV)
    private val header="import net.minecraft.inventory.EntityEquipmentSlot;\n"
    private fun pins()=assumeTrue(old!=null&&target!=null)
    private fun write(raw:String):Path{
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        return Files.writeString(f,raw)
    }

    @Test fun directSlotsAndNativeNameParserOnlyExposeScalars(){
        pins()
        val raw=header+"""
            class Carrier {
                boolean f(int index){return index==EntityEquipmentSlot.HEAD.getSlotIndex();}
                String g(String key){return EntityEquipmentSlot.fromString(key).getName();}
                int h(){return EntityEquipmentSlot.MAINHAND.getIndex();}
            }
        """.trimIndent()
        val f=write(raw)
        val pass=Forge1122NativeSlotMetadataPass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val generated=Files.readString(f)
        assertTrue(generated.contains("net.minecraft.inventory.EquipmentSlotType.HEAD.getSlotIndex()"))
        assertTrue(generated.contains("net.minecraft.inventory.EquipmentSlotType.fromString(key).getName()"))
        assertTrue(generated.contains("net.minecraft.inventory.EquipmentSlotType.MAINHAND.getIndex()"))
    }

    @Test fun valuesOrdinalOpenSlotsAndStaticImportAreHeld(){
        pins()
        val pass=Forge1122NativeSlotMetadataPass(old,target,null)
        for(body in listOf(
            "class Carrier {int f(){return EntityEquipmentSlot.HEAD.getIndex();} Object g(){return EntityEquipmentSlot.HEAD;}}",
            "class Carrier {int f(){return EntityEquipmentSlot.HEAD.getIndex()+EntityEquipmentSlot.CHEST.ordinal();}}",
            "class Carrier {int f(EntityEquipmentSlot s){return s.getIndex();}}",
            "class Carrier {int f(){return EntityEquipmentSlot.values()[0].getIndex();}}",
            "import static net.minecraft.inventory.EntityEquipmentSlot.HEAD; class Carrier {int f(){return HEAD.getIndex();}}"
        )){
            val text=header+body
            val f=write(text)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(text,Files.readString(f))
        }
    }

    @Test fun wrongAndAbsentTargetDoNotWrite(){
        val text=header+"class Carrier {int f(){return EntityEquipmentSlot.HEAD.getIndex();}}"
        val f=write(text)
        assertTrue(Forge1122NativeSlotMetadataPass(old,null,null).apply(root).changes.isEmpty())
        if(old!=null)assertTrue(Forge1122NativeSlotMetadataPass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(text,Files.readString(f))
    }
}
