package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165OwnedKeyViewNbtTest {
    @TempDir lateinit var root: Path
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.ownedKeyViewNbt.mcp" else "modporter.ownedKeyViewNbt.source")
        val target=System.getProperty("modporter.ownedKeyViewNbt.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165ClosedNbtPass.keyViewProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165ClosedNbtPass(marker,stringsOnly=false,keyViewOnly=true).apply(project)
    }
    private fun source(body:String)="package test; import net.minecraft.nbt.CompoundNBT; import java.util.Set; class Probe {$body}"
    private val fresh="final CompoundNBT n=new CompoundNBT();"
    private val witness="int seen(){${fresh}final Set<String> view=n.getAllKeys();n.putInt(\"gone\",7);view.remove(\"gone\");return n.getInt(\"gone\")+view.size();}"

    @Test fun bothDialectsKeepTheSameLiveView() {
        val (a,r)=run("official",witness)
        val (b,q)=run("mcp",witness.replace("getAllKeys","keySet"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("view.remove(\"gone\")"))
    }

    @Test fun iterationOrIdentityEscapeIsNeverChanged() {
        for((name,body) in mapOf("iterate" to "int members(){${fresh}int i=0;for(String key:n.getAllKeys()){i+=key.length();}return i;}",
            "escape" to "Set<String> view(){${fresh}return n.getAllKeys();}")) {
            val (f,r)=run(name,body)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(body),Files.readString(f))
        }
    }

    @Test fun borrowedAndDynamicKeyAreNotChanged() {
        for((name,body) in mapOf("borrowed" to "int size(CompoundNBT n){return n.getAllKeys().size();}",
            "dynamic" to "boolean has(String key){${fresh}return n.getAllKeys().contains(key);}")) {
            val (f,r)=run(name,body)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(body),Files.readString(f))
        }
    }

    @Test fun inverseAuthorityCannotWrite() {
        val (f,r)=run("reverse",witness,reversed=true)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(source(witness),Files.readString(f))
    }
}
