package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeVectorNormPassTest {
    @TempDir lateinit var temp:Path
    private val integral="""
        import net.minecraft.util.math.Vec3d;
        class Probe {
         double whole(int x,long y,short z) {return new Vec3d(x,y,z).lengthVector();}
        }
    """.trimIndent()
    private val guarded="""
        import net.minecraft.util.math.Vec3d;
        class Probe {
         double watched(double x,double y,double z) {
          if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return -1;
          Vec3d value=new Vec3d(x,y,z);
          return value.lengthVector()+value.lengthSquared();
         }
        }
    """.trimIndent()
    private val conjunction="""
        import net.minecraft.util.math.Vec3d;
        class Probe {
         double watched(double x,double y,double z) {
          if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) {return -1;}
          return new Vec3d((double)x, y, z).lengthSquared();
         }
        }
    """.trimIndent()
    private data class Pins(val old:String,val target:String,val guava:String){
        fun pass(pin:String?=target)=Forge1122NativeVectorNormPass(old,pin,guava,null)
    }
    private fun pins():Pins {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeVectorNormPass.TARGET_ENV)
        val guava=System.getenv(Forge1122NativeVectorNormPass.GUAVA_ENV)
        assumeTrue(listOf(old,target,guava).all{it!=null},"requires exact two SDKs and Guava")
        return Pins(requireNotNull(old),requireNotNull(target),requireNotNull(guava))
    }
    private fun fixture(name:String,body:String):Pair<Path,Path> {
        val work=Files.createDirectory(temp.resolve(name))
        val file=Files.createDirectories(work.resolve("src/main/java")).resolve("Probe.java")
        Files.writeString(file,body)
        return work to file
    }

    @Test fun typedIntegralAndGuardedFiniteInputsProduceOnlyScalarLengthEdits() {
        val pass=pins().pass()
        for((i,test) in listOf(integral,guarded,conjunction).withIndex()){
            val (work,file)=fixture("closed"+i,test)
            val read=pass.analyze(work)
            assertEquals(listOf(Forge1122NativeVectorNormPass.RULE),read.acceptedMatches,read.toString())
            assertEquals(test,Files.readString(file))
            val modified=pass.apply(work)
            assertEquals(listOf(Forge1122NativeVectorNormPass.RULE),modified.acceptedMatches,modified.toString())
            val expected=test.replace("net.minecraft.util.math.Vec3d","net.minecraft.util.math.vector.Vector3d")
                .replace("Vec3d","Vector3d").replace(".lengthVector()",".length()")
            assertEquals(expected,Files.readString(file))
        }
    }

    @Test fun typedNonfiniteUnknownAliasedWrongBranchAndWrongAbiCannotInstall() {
        val p=pins()
        val held=listOf(
            integral.replace("int x,long y,short z","double x,double y,double z"),
            integral.replace("new Vec3d(x,y,z)","new Vec3d(x,Double.NaN,z)"),
            integral.replace("new Vec3d(x,y,z)","new Vec3d(x,Double.POSITIVE_INFINITY,z)"),
            guarded.replace("  Vec3d value","  x=Double.NaN; Vec3d value"),
            integral.replace("new Vec3d(x,y,z).lengthVector()","new Vec3d(x,y,z).x"),
            integral.replace("double whole","Object whole").replace(".lengthVector()",""),
            integral.replace(".lengthVector()",".subtract(new Vec3d(1,2,3)).lengthVector()"),
            guarded.replace("double watched","java.util.function.DoubleSupplier watched").replace("return -1;","return ()->-1;")
                .replace("return value.lengthVector()+value.lengthSquared();","return ()->value.lengthVector();"),
            guarded.replace("return -1;","return new Vec3d(x,y,z).lengthVector();"),
            integral
        )
        for((i,body) in held.withIndex()){
            val (work,file)=fixture("held"+i,body)
            // The profile is not expected to select unrelated Vec3d code without a norm
            // spelling; confirm that it still produces no write for field and Object escapes.
            val result=p.pass(if(i==9)p.old else p.target).apply(work)
            if(i!=4&&i!=5)assertEquals(1,result.refusals.size,result.toString())
            assertEquals(0,result.changes.size,result.toString())
            assertEquals(body,Files.readString(file))
        }
    }

    @Test fun profileAbsentDoesNotReadOrChangeTheInput() {
        val (work,file)=fixture("disabled",guarded)
        val result=Forge1122NativeVectorNormPass(null,null,null,null).apply(work)
        assertTrue(result.changes.isEmpty() && result.refusals.isEmpty())
        assertEquals(guarded,Files.readString(file))
    }
}
