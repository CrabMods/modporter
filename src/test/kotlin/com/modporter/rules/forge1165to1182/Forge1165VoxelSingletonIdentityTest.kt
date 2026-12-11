package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165VoxelSingletonIdentityTest {
    @TempDir lateinit var root: Path
    private fun source(body:String)="package test; import net.minecraft.util.math.shapes.VoxelShape; import net.minecraft.util.math.shapes.VoxelShapes; class Probe {$body}"
    private fun run(name:String, body:String, mcp:Boolean=false, reversed:Boolean=false): Pair<Path,com.modporter.core.pipeline.PassResult> {
        val old=System.getProperty(if(mcp)"modporter.voxelSingleton.mcp" else "modporter.voxelSingleton.source")
        val target=System.getProperty("modporter.voxelSingleton.target")
        assumeTrue(old!=null && target!=null, "Requires pinned stock Forge SDKs")
        val project=Files.createDirectory(root.resolve(name))
        val f=project.resolve("src/main/java/test/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,source(body))
        val marker=root.resolve("$name.marker")
        Files.writeString(marker,Forge1165VoxelUnionPass.singletonProfile+"\n"+
            (if(reversed) "$target\n$old" else "$old\n$target")+"\n")
        return f to Forge1165VoxelUnionPass(marker,singletonIdentity=true).apply(project)
    }

    private val body="boolean id(){final VoxelShape s=VoxelShapes.box(0,0,0,1,1,1);return s==VoxelShapes.block() && VoxelShapes.empty()!=s;}"

    @Test fun ownsFreshBoxAndRebindsBothDialectSelectors() {
        val (a,r)=run("official",body)
        val (b,q)=run("mcp",body.replace(".box(", ".create(").replace(".block()", ".fullCube()"),mcp=true)
        assertTrue(r.errors.isEmpty() && r.skipped.isEmpty() && q.errors.isEmpty() && q.skipped.isEmpty())
        assertEquals(1,r.changes.size)
        assertEquals(1,q.changes.size)
        assertEquals(Files.readString(a),Files.readString(b))
        assertTrue(Files.readString(a).contains("s==net.minecraft.world.phys.shapes.Shapes.block() && net.minecraft.world.phys.shapes.Shapes.empty()!=s"))
    }

    @Test fun actualNearGridAndDegenerateIdentityDifferencesRefuse() {
        for((key,s) in mapOf(
            "near" to "boolean f(){return VoxelShapes.box(0,0,0,0x1.fffffffffffffp-1,1,1)==VoxelShapes.block();}",
            "thin" to "boolean f(){return VoxelShapes.box(.5,0,0,.5,1,1)==VoxelShapes.empty();}"
        )) {
            val (f,r)=run(key,s)
            assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
            assertEquals(source(s),Files.readString(f))
        }
    }

    @Test fun externalAndEscapedShapeHandlesAreNotRenamed() {
        for((name,s) in mapOf(
            "external" to "boolean f(VoxelShape s){return s==VoxelShapes.block();}",
            "escape" to body.replace("return s==","System.out.println(s);return s==")
        )) {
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
