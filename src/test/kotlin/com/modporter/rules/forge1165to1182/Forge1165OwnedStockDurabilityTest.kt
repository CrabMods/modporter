package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedStockDurabilityTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.item.ItemStack; import net.minecraft.item.Items; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.stockDamage.mcp" else "modporter.stockDamage.source")
        val target=System.getProperty("modporter.stockDamage.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165ItemTagMatchPass.damageProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165ItemTagMatchPass(marker,damageOnly=true).apply(project)
    }

    private val body="""int owned(){final ItemStack s=new ItemStack(Items.FLINT_AND_STEEL,2);
       s.setDamageValue(Integer.MAX_VALUE);
       s.setDamageValue(s.getDamageValue()+1);
       return s.getDamageValue();}"""

    @Test fun exactStockSetterAndNativeIntWrapArePreserved() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace("setDamageValue","setDamage").replace("getDamageValue","getDamage"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        val out=Files.readString(a)
        assertEquals(out,Files.readString(b))
        assertTrue(out.contains("net.minecraft.world.item.Items.FLINT_AND_STEEL,2"))
        assertTrue(out.contains("s.setDamageValue(s.getDamageValue()+1)"))
    }

    @Test fun borrowedAndGlobalEmptyAreNotMutated() {
        for((key,s) in mapOf("borrowed" to "void f(ItemStack x){x.setDamageValue(1);}",
            "global-empty" to "void f(){ItemStack.EMPTY.setDamageValue(1);}")) {
            val (f,r)=run(key,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun dynamicAndEscapingDamageHooksDoNotWrite() {
        for((name,s) in mapOf("dynamic" to body.replace("owned()","owned(int x)").replace("Integer.MAX_VALUE","x"),
            "tag" to body.replace("return s.getDamageValue();","System.out.println(s.getTag());return s.getDamageValue();"))) {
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
