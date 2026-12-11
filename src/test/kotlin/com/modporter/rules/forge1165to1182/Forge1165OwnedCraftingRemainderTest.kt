package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedCraftingRemainderTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.item.ItemStack; import net.minecraft.item.Items; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.stockRemainder.mcp" else "modporter.stockRemainder.source")
        val target=System.getProperty("modporter.stockRemainder.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165ItemTagMatchPass.remainderProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165ItemTagMatchPass(marker,remainderOnly=true).apply(project)
    }

    private val body="""boolean owned(){final ItemStack s=new ItemStack(Items.MILK_BUCKET,2);
       return s.hasContainerItem() && s.getContainerItem()!=ItemStack.EMPTY && s.getContainerItem().getCount()==1;}"""

    @Test fun nativeQueriesAndReferenceObservationKeepExactBinding() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body,mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        val out=Files.readString(a)
        assertEquals(out,Files.readString(b))
        assertTrue(out.contains("net.minecraft.world.item.Items.MILK_BUCKET,2"))
        assertTrue(out.contains("s.getContainerItem()!=net.minecraft.world.item.ItemStack.EMPTY"))
    }

    @Test fun borrowedUnsupportedAndDynamicStockAreNotWritten() {
        for((key,s) in mapOf("borrowed" to "boolean f(ItemStack x){return x.hasContainerItem();}",
            "unknown" to body.replace("Items.MILK_BUCKET","Items.WOODEN_AXE"),
            "dynamic" to body.replace("owned()","owned(int n)").replace("MILK_BUCKET,2","MILK_BUCKET,n"))) {
            val (f,r)=run(key,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun escapingOrCapturingRemaindersIsNotAllowed() {
        for((name,s) in mapOf("result" to "Object f(){return new ItemStack(Items.MILK_BUCKET).getContainerItem();}",
            "captured" to "java.util.function.BooleanSupplier f(){final ItemStack s=new ItemStack(Items.MILK_BUCKET);return ()->s.hasContainerItem();}")) {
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
