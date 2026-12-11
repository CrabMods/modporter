
package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.net.URLClassLoader
import java.util.Random
import javax.tools.ToolProvider

class Forge1122NativeMathHelperRandomPassTest {
    @TempDir lateinit var project: Path

    private fun pins(): Pair<String,String> {
        val old=System.getProperty("modporter.test.forge1122.namedJar")
            ?: System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val next=System.getProperty("modporter.test.forge1165.stockMathHelperNamedJar")
            ?: System.getenv("MODPORTER_FORGE1165_TARGET_ABI")
        assumeTrue(old!=null && next!=null,"genuine older and target Forge ABI inputs required")
        return requireNotNull(old) to requireNotNull(next)
    }

    private fun source(body: String,name: String="Probe.java"): Path =
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve(name),body)

    @Test fun exactStaticRenameLeavesOperandsAndNearestNativeFloatCallUnchanged() {
        val (old,next)=pins()
        val original="""
            import net.minecraft.util.math.MathHelper;
            import java.util.Random;
            public class Probe {
                static int lo(){return -8;}
                static int hi(){return 31;}
                static int take(Random r){return MathHelper.getInt(r, lo(), hi());}
                static float neutral(Random r){return MathHelper.nextFloat(r, lo(), hi());}
                static int other(int getInt){return getInt;}
            }
        """.trimIndent()
        val f=source(original)
        fun compile(abi: String,dir:String) {
            val classes=Files.createDirectory(project.resolve(dir))
            val rc=requireNotNull(ToolProvider.getSystemJavaCompiler()).run(null,null,null,"--release","8","-proc:none","-classpath",abi,
                "-d",classes.toString(),f.toString())
            assertEquals(0,rc)
            assertTrue(Files.exists(classes.resolve("Probe.class")))
        }
        val pass=Forge1122NativeMathHelperRandomPass(old,next,null)
        val dry=pass.analyze(project)
        assertEquals(1,dry.changes.size,dry.toString())
        assertEquals(original,Files.readString(f))
        compile(old,"old-classes")
        val real=pass.apply(project)
        assertTrue(real.errors.isEmpty() && real.refusals.isEmpty(),real.toString())
        assertEquals(1,real.acceptedMatches.size,real.toString())
        assertEquals(original.replace("MathHelper.getInt(","MathHelper.nextInt("),Files.readString(f))
        compile(next,"new-classes")
        assertTrue(pass.apply(project).changes.isEmpty())
        Files.list(f.parent).use {assertEquals(1L,it.count())}
    }

    @Test fun nativeBodyControlFlowAndJavaRandomDispatchAreBothRequired() {
        val (old,next)=pins()
        Forge1122MathHelperRandomAbi.prove(Forge1122StatePropertiesPass.verifyAbi(old),"getInt")
        Forge1122MathHelperRandomAbi.prove(Path.of(next),"nextInt")
        assertThrows(IllegalArgumentException::class.java) {Forge1122MathHelperRandomAbi.prove(Path.of(next),"nextFloat")}
    }

    @Test fun inheritedSameQualifierCannotRetargetToAnAuthoredNextInt() {
        val (old,next)=pins()

        val fixture="import net.minecraft.util.math.MathHelper; import java.util.Random; public class Probe extends Parent { " +
            "public static int f(Random r){ return MathHelper.getInt(r,1,2); }}";
        val parent="class Parent { static class MathHelper { " +
            "public static int getInt(java.util.Random r,int a,int b){return net.minecraft.util.math.MathHelper.getInt(r,a,b);} " +
            "public static int nextInt(java.util.Random r,int a,int b){ return 777; } }}"
        val f=source(fixture)
        val p=source(parent,"Parent.java")
        val result=Forge1122NativeMathHelperRandomPass(old,next,null).apply(project)
        assertTrue(result.errors.isEmpty(),result.toString())
        assertTrue(result.changes.isEmpty(),result.toString())
        assertTrue(result.refusals.any {"qualifier" in it.reason},result.toString())
        assertEquals(fixture,Files.readString(f))

        val unsafe=Files.createDirectory(project.resolve("hypothetical-bad"))
        val bad=Files.writeString(unsafe.resolve("Probe.java"),fixture.replace("MathHelper.getInt(","MathHelper.nextInt("))
        val badParent=Files.writeString(unsafe.resolve("Parent.java"),parent.replace("net.minecraft.util.math.MathHelper.getInt(","net.minecraft.util.math.MathHelper.nextInt("))
        val javac=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val nativeLibraries=System.getenv("MODPORTER_TEST_MATH_NATIVE_LIBRARIES").orEmpty()
            .split(java.io.File.pathSeparator).filter(String::isNotBlank)
        fun run(abi: String, src: Path,parentSource: Path, leaf: String): Int {
            val classes=Files.createDirectory(project.resolve(leaf))
            val cp=(listOf(abi)+nativeLibraries).joinToString(java.io.File.pathSeparator)
            assertEquals(0,javac.run(null,null,null,"--release","8","-proc:none","-classpath",cp,
                "-d",classes.toString(),src.toString(),parentSource.toString()))
            val locations=(listOf(classes.toString(),abi)+nativeLibraries).map {Path.of(it).toUri().toURL()}
            return URLClassLoader(locations.toTypedArray(),ClassLoader.getPlatformClassLoader()).use { loader ->
                val t=loader.loadClass("Probe")
                assertEquals(classes,Path.of(t.protectionDomain.codeSource.location.toURI()))
                t.getMethod("f",Random::class.java).invoke(null,Random(23)) as Int
            }
        }
        assertTrue(run(old,f,p,"native-old-shadow-classes") in 1..2)
        assertEquals(777,run(next,bad,badParent,"unsafe-target-shadow-classes"))
    }

    @Test fun staticImportMethodReferenceAndQualifiedAliasHaveNoInitialRuleAuthorization() {
        val (old,next)=pins()
        val import="import static net.minecraft.util.math.MathHelper.getInt; class StaticUse { int f(java.util.Random r){return getInt(r,1,4);} }"
        val ref="import net.minecraft.util.math.MathHelper; class Reference { interface Draw {int sample(java.util.Random r,int a,int b);} Draw x=MathHelper::getInt; }"
        val qualified="class Qual { int f(java.util.Random r){return net.minecraft.util.math.MathHelper.getInt(r,1,4);} }"
        val two=source(ref,"Reference.java");val one=source(import,"StaticUse.java");val three=source(qualified,"Qual.java")
        val r=Forge1122NativeMathHelperRandomPass(old,next,null).apply(project)
        assertTrue(r.errors.isEmpty() && r.changes.isEmpty(),r.toString())
        assertTrue(r.refusals.any {"static import" in it.reason},r.toString())
        assertTrue(r.refusals.any {"method reference" in it.reason},r.toString())
        assertTrue(r.refusals.any {"explicit directly imported" in it.reason},r.toString())
        assertEquals(ref,Files.readString(two));assertEquals(import,Files.readString(one));assertEquals(qualified,Files.readString(three))
    }

    @Test fun customSameSpellingIsIgnoredAndProtectedOwnerShadowCannotChangeRealSite() {
        val (old,next)=pins()
        val user="class Probe { static class MathHelper { static int getInt(){return 37;} } int f(){ return MathHelper.getInt(); } }"
        val f=source(user)
        val pass=Forge1122NativeMathHelperRandomPass(old,next,null)
        val foreign=pass.apply(project)
        assertTrue(foreign.errors.isEmpty() && foreign.refusals.isEmpty() && foreign.changes.isEmpty(),foreign.toString())
        assertEquals(user,Files.readString(f))
        val legit="import net.minecraft.util.math.MathHelper; class Caller { int f(java.util.Random r){ return MathHelper.getInt(r,1,2); } }"
        val candidate=source(legit,"Caller.java")
        source("""package net.minecraft.util.math; class MathH\u0065lper {}""","Unexpected.java")
        val denied=pass.apply(project)
        assertTrue(denied.changes.isEmpty() && denied.errors.any {"protected native owner" in it},denied.toString())
        assertEquals(legit,Files.readString(candidate))
    }

    @Test fun wrongOrAbsentPinNeverEditsNorRecordsAccepted() {
        val (old,_)=pins()
        val text="import net.minecraft.util.math.MathHelper; class Probe { int f(java.util.Random r){ return MathHelper.getInt(r,1,2); } }"
        val f=source(text)
        val file=Files.writeString(project.resolve("foreign.jar"),"no")
        val absent=Forge1122NativeMathHelperRandomPass(old,null,null).apply(project)
        val wrong=Forge1122NativeMathHelperRandomPass(old,file.toString(),null).apply(project)
        assertTrue(absent.errors.isEmpty() && absent.acceptedMatches.isEmpty() && absent.changes.isEmpty())
        assertTrue(wrong.changes.isEmpty() && wrong.acceptedMatches.isEmpty() && wrong.errors.any {"Unknown MathHelper target ABI" in it})
        assertEquals(text,Files.readString(f))
    }
}

