package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeEntityBlockPosPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeEntityBlockPosPass.TARGET_ENV)
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.entity.Entity;\nimport net.minecraft.util.math.BlockPos;\nclass Carrier {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun localAndParameterBecomeThreeOrderedFinalGettersWithoutResamplingOrigin() {
        assumeTrue(source!=null&&target!=null)
        val (f,raw)=write("""
            static Entity acquire(){return null;}
            static BlockPos local(){Entity actor=acquire();return new BlockPos(actor);}
            static BlockPos param(Entity actor){return new BlockPos(actor);}
        """.trimIndent())
        val pass=Forge1122NativeEntityBlockPosPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("Entity actor=acquire();return new BlockPos(actor.getPosX(), actor.getPosY(), actor.getPosZ());"))
        assertTrue(after.contains("param(Entity actor){return new BlockPos(actor.getPosX(), actor.getPosY(), actor.getPosZ());}"))
        assertFalse(after.contains("getPosition()"))
    }
    @Test fun borrowedExpressionConstructorReferenceAndMixedFileStayUnchanged() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeEntityBlockPosPass(source,target,null)
        for(body in listOf(
            "static Entity sample(){return null;} BlockPos f(){return new BlockPos(sample());}",
            "Entity actor; BlockPos f(){return new BlockPos(this.actor);}",
            "BlockPos f(Entity actor){return new BlockPos(actor){};}",
            "java.util.function.Function<Entity,BlockPos> f(){return BlockPos::new;}",
            "Entity actor; BlockPos f(boolean c,Entity local){return c?new BlockPos(local):new BlockPos(actor);}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty(),body)
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun unrelatedOverloadAndWrongOrUnconfiguredTargetStayUnchanged() {
        val (f,raw)=write("BlockPos f(Entity actor){return new BlockPos(actor);}")
        assertTrue(Forge1122NativeEntityBlockPosPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeEntityBlockPosPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
        if(source!=null&&target!=null){
            val (other,original)=write("BlockPos f(Entity actor){return new BlockPos(1,2,3);}")
            assertTrue(Forge1122NativeEntityBlockPosPass(source,target,null).apply(root).changes.isEmpty())
            assertEquals(original,Files.readString(other))
        }
    }
}
