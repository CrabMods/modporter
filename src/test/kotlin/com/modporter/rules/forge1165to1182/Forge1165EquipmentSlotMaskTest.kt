package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165EquipmentSlotMaskTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.inventory.EquipmentSlotType; import java.util.EnumSet; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.equipmentMask.mcp" else "modporter.equipmentMask.source")
        val target=System.getProperty("modporter.equipmentMask.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165EquipmentIndexPass.maskProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165EquipmentIndexPass(marker,slotMask=true).apply(project)
    }

    private val body="""int size(){
        final String[] flags=new String[]{"ignored","True","false",null,"TRUE",""," true"};
        final EnumSet<EquipmentSlotType> slots=EnumSet.noneOf(EquipmentSlotType.class);
        for(int i=0;i<EquipmentSlotType.values().length;++i)
            if(Boolean.parseBoolean(flags[i+1])) slots.add(EquipmentSlotType.values()[i]);
        return slots.size();
    }"""

    @Test fun preservesNativeLoopAndMaskAcrossPinnedDialects() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body,mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("if(Boolean.parseBoolean(flags[i+1])) slots.add(net.minecraft.world.entity.EquipmentSlot.values()[i]);"))
    }

    @Test fun shortOrDynamicallyIndexedFlagsDoNotWrite() {
        for((key,s) in mapOf("short" to body.replace(",\" true\"",""),"off" to body.replace("flags[i+1]","flags[i+2]"))) {
            val (f,r)=run(key,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun exposedSetAndReorderedSlotSemanticsDoNotWrite() {
        for((name,s) in mapOf("exposed" to body.replace("return slots.size()", "System.out.println(slots);return slots.size()"),
            "reordered" to body.replace("values()[i]","values()[5-i]"))) {
            val (f,r)=run(name,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun inverseSdkAuthorityDoesNotWrite() {
        val (f,r)=run("reverse",body,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(body),Files.readString(f))
    }
}
