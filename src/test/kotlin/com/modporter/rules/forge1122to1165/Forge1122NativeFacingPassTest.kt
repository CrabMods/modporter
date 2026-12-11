
package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider

class Forge1122NativeFacingPassTest {
    @TempDir lateinit var project: Path
    private fun oldOnlyPlan(source: String): Forge1122NativeFacingPass.Plan {
        val legacy=System.getProperty("modporter.test.forge1122.namedJar")
            ?: System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        assumeTrue(legacy!=null,"authentic pinned original Forge SDK is required")
        val old=Forge1122StatePropertiesPass.verifyAbi(legacy)
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            .setSymbolResolver(JavaSymbolSolver(CombinedTypeSolver(JarTypeSolver(old),ReflectionTypeSolver()))))
        return Forge1122NativeFacingPass(legacy,null,null).plan(parser.parse(source).result.orElseThrow())
    }

    @Test fun oldNativeAttributionPlansScalarOperationsWithoutTouchingSource() {
        val src="import net.minecraft.util.EnumFacing; class A { int off(int i) { " +
            "EnumFacing d=EnumFacing.getHorizontal(i); return d.getOpposite().getFrontOffsetZ(); } }"
        val plan=oldOnlyPlan(src)
        assertTrue(plan.held.isEmpty(),plan.toString())
        assertTrue(plan.tokens.any { it.old=="getHorizontal" && it.target=="byHorizontalIndex" })
        assertTrue(plan.tokens.any { it.old=="getFrontOffsetZ" && it.target=="getZOffset" })
    }

    @Test fun oldNativeSharedStorageAndForeignUseAreRejectedBeforeAnyTargetValidation() {
        val examples=listOf(
            "import net.minecraft.util.EnumFacing; class A { public static final EnumFacing[] BOTH=EnumFacing.VALUES; }",
            "import net.minecraft.util.EnumFacing; class A { Object f() { EnumFacing value=EnumFacing.UP; return value; } }",
            "import net.minecraft.util.EnumFacing; class A { Object f() { return EnumFacing.UP.getDirectionVec(); } }",
        )
        for(s in examples) {
            val plan=oldOnlyPlan(s)
            assertTrue(plan.held.isNotEmpty(),plan.toString())
            assertTrue(plan.tokens.isEmpty(),plan.toString())
        }
    }

    private fun pins(): Pair<String,String> {
        val old=System.getProperty("modporter.test.forge1122.namedJar")
            ?: System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val next=System.getProperty("modporter.test.forge1165.stockDirectionNamedJar")
            ?: System.getenv("MODPORTER_FORGE1165_TARGET_ABI")
        assumeTrue(old!=null && next!=null,"authentic old and target mapped Forge SDKs required")
        return requireNotNull(old) to requireNotNull(next)
    }

    private fun sample(text: String, name: String="Probe.java"): Path =
        Files.writeString(Files.createDirectories(project.resolve("src/main/java")).resolve(name),text)

    @Test fun exactScalarEitherSideCompilesAndProducesTheSameNativeResults() {
        val (old,next)=pins()
        val original="""
            import net.minecraft.util.EnumFacing;
            public class Probe {
                public static String run(int index) {
                    EnumFacing h=EnumFacing.getHorizontal(index);
                    EnumFacing o=h.getOpposite();
                    return h.getName()+":"+o.getFrontOffsetX()+":"+o.getFrontOffsetY()+":"+o.getFrontOffsetZ()
                        +":"+h.getIndex()+":"+h.getHorizontalIndex()+":"+EnumFacing.UP.getFrontOffsetY()
                        +":"+EnumFacing.DOWN.getFrontOffsetY()+":"+EnumFacing.NORTH.getFrontOffsetZ()
                        +":"+EnumFacing.SOUTH.getFrontOffsetZ()+":"+EnumFacing.WEST.getFrontOffsetX()
                        +":"+EnumFacing.EAST.getFrontOffsetX();
                }
            }
        """.trimIndent()
        val file=sample(original)
        val pass=Forge1122NativeFacingPass(old,next,null)
        val analyzed=pass.analyze(project)
        assertTrue(analyzed.errors.isEmpty(),analyzed.toString())
        assertTrue(analyzed.refusals.isEmpty(),analyzed.toString())
        assertEquals(original,Files.readString(file))
        assertTrue(analyzed.changes.size>=15,analyzed.toString())
        val oldResults=compiledBehavior(file,old,"old-classes")
        val result=pass.apply(project)
        assertTrue(result.errors.isEmpty(),result.toString())
        assertEquals(analyzed.changes,result.changes)
        assertEquals(1,result.acceptedMatches.size)
        assertTrue(result.fallbacks.isEmpty())
        val generated=Files.readString(file)
        assertFalse("EnumFacing" in generated)
        assertTrue("import net.minecraft.util.Direction;" in generated)
        assertTrue("Direction.byHorizontalIndex(index)" in generated)
        assertEquals(oldResults,compiledBehavior(file,next,"new-classes"))
        assertTrue(pass.apply(project).changes.isEmpty())
        Files.list(file.parent).use { assertEquals(1L,it.count()) }
    }

    private fun compiledBehavior(source: Path, abi: String, dir: String): List<String> {
        val classes=Files.createDirectory(project.resolve(dir))
        val javac=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val replayLibraries=System.getProperty("modporter.test.forge1165.stockDirectionRuntimeClasspath")
            ?: System.getenv("MODPORTER_TEST_FORGE1165_DIRECTION_RUNTIME_CP").orEmpty()
        val nativeLibraries=replayLibraries.split(java.io.File.pathSeparator).filter { it.isNotBlank() }
        val rc=javac.run(null,null,null,"--release","8","-proc:none","-classpath",
            (listOf(abi)+nativeLibraries).joinToString(java.io.File.pathSeparator),"-d",classes.toString(),source.toString())
        assertEquals(0,rc)
        val inputs=(listOf(Int.MIN_VALUE,Int.MAX_VALUE,-1000000007,1000000007)+(-1024..1024))
        val url=(listOf(classes.toString(),abi)+nativeLibraries).map {Path.of(it).toUri().toURL()}.toTypedArray()
        return URLClassLoader(url,ClassLoader.getPlatformClassLoader()).use { l ->
            val run=l.loadClass("Probe").getMethod("run",Int::class.javaPrimitiveType)
            inputs.map { run.invoke(null,it) as String }
        }
    }

    @Test fun sharedStaticArrayIsNotConvertedToACloneOrPartiallyChanged() {
        val (old,next)=pins()
        val text="import net.minecraft.util.EnumFacing; class Probe { public static final EnumFacing[] ALIAS = EnumFacing.VALUES; }"
        val src=sample(text)
        val r=Forge1122NativeFacingPass(old,next,null).apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.refusals.any { "shared array identity" in it.reason },r.toString())
        assertEquals(text,Files.readString(src))
    }

    @Test fun publicTypeAndUnknownNativeVectorAreHeldIndependently() {
        val (old,next)=pins()
        val vector="import net.minecraft.util.EnumFacing; class Probe { Object v() { return EnumFacing.EAST.getDirectionVec(); } }"
        val api="import net.minecraft.util.EnumFacing; class API { public EnumFacing f() { return EnumFacing.UP; } }"
        val v=sample(vector); val e=sample(api,"API.java")
        val r=Forge1122NativeFacingPass(old,next,null).apply(project)
        assertTrue(r.changes.isEmpty())
        assertEquals(2,r.refusals.size,r.toString())
        assertEquals(vector,Files.readString(v))
        assertEquals(api,Files.readString(e))
    }

    @Test fun oldEnumCannotEscapeViaAnObjectOrForeignArgument() {
        val (old,next)=pins()
        val returns="import net.minecraft.util.EnumFacing; class Probe { Object f() { EnumFacing p=EnumFacing.NORTH; return p; } }"
        val passed="import net.minecraft.util.EnumFacing; class Other { void use(Object v){} void f() { use(EnumFacing.UP); } }"
        val v=sample(returns); val e=sample(passed,"Other.java")
        val r=Forge1122NativeFacingPass(old,next,null).apply(project)
        assertTrue(r.changes.isEmpty())
        assertEquals(2,r.refusals.count { "escapes" in it.reason },r.toString())
        assertEquals(returns,Files.readString(v))
        assertEquals(passed,Files.readString(e))
    }

    @Test fun unrelatedUnicodeIsIgnoredButEscapedFacingSyntaxRemainsHeld() {
        val (old,next)=pins()
        val unrelated="""class Plain { String snowman="\u2603"; }"""
        val escaped="""import net.minecraft.util.EnumFac\u0069ng; class Probe { int y(){return EnumFacing.UP.getFrontOffsetY();} }"""
        val a=sample(unrelated,"Plain.java"); val b=sample(escaped)
        val r=Forge1122NativeFacingPass(old,next,null).apply(project)
        assertTrue(r.errors.isEmpty(),r.toString())
        assertTrue(r.changes.isEmpty(),r.toString())
        assertEquals(1,r.refusals.size,r.toString())
        assertTrue(r.refusals.single().file==b,r.toString())
        assertEquals(unrelated,Files.readString(a))
        assertEquals(escaped,Files.readString(b))
    }

    @Test fun inheritedDirectionValueCannotStealTheRewrittenQualifier() {
        val (old,next)=pins()
        val source="import net.minecraft.util.EnumFacing; class Probe extends Parent {" +
            "int f() {return EnumFacing.NORTH.getFrontOffsetX();} }"
        val src=sample(source)
        sample("class Parent { static final Fake Direction=new Fake(); } " +
            "class Fake { final Offset NORTH=new Offset(); } class Offset { int getXOffset(){return 777;} }","Parent.java")
        val result=Forge1122NativeFacingPass(old,next,null).apply(project)
        assertTrue(result.errors.isEmpty(),result.toString())
        assertTrue(result.changes.isEmpty(),result.toString())
        assertTrue(result.refusals.any { "under target attribution" in it.reason },result.toString())
        assertEquals(source,Files.readString(src))
    }

    @Test fun inheritedDirectionTypeCannotStealRewrittenLocalType() {
        val (old,next)=pins()
        val source="import net.minecraft.util.EnumFacing; class Probe extends Parent {" +
            "int f() { EnumFacing face=EnumFacing.NORTH; return face.getFrontOffsetX(); } }"
        val src=sample(source)
        sample("class Parent { static class Direction { static final Direction NORTH=new Direction(); " +
            "int getXOffset(){return 777;} } }","Parent.java")
        val result=Forge1122NativeFacingPass(old,next,null).apply(project)
        assertTrue(result.errors.isEmpty(),result.toString())
        assertTrue(result.changes.isEmpty(),result.toString())
        assertTrue(result.refusals.any { "under target attribution" in it.reason },result.toString())
        assertEquals(source,Files.readString(src))
    }

    @Test fun atomicInstallFailureDoesNotReportUninstalledFileChanges() {
        val (old,next)=pins()
        val sourceA="import net.minecraft.util.EnumFacing; class A { int x(){return EnumFacing.UP.getFrontOffsetY();} }"
        val sourceB="import net.minecraft.util.EnumFacing; class B { int x(){return EnumFacing.DOWN.getFrontOffsetY();} }"
        val a=sample(sourceA,"A.java"); val b=sample(sourceB,"B.java")
        val pass=Forge1122NativeFacingPass(old,next,null) { temp,dst ->
            if (dst==b) throw java.io.IOException("test injected failure before atomic move")
            Files.move(temp,dst,java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        val dry=pass.analyze(project)
        assertEquals(setOf(a,b),dry.changes.map {it.file}.toSet(),dry.toString())
        val result=pass.apply(project)
        assertEquals(setOf(a),result.changes.map {it.file}.toSet(),result.toString())
        assertEquals(1,result.acceptedMatches.size)
        assertEquals(b,result.refusals.single().file)
        assertTrue(result.errors.any { "injected failure" in it },result.toString())
        assertTrue(Files.readString(a).contains("Direction.UP.getYOffset()"))
        assertEquals(sourceB,Files.readString(b))
        Files.list(b.parent).use { assertEquals(2L,it.count()) }
    }

    @Test fun absentOrWrongTargetPinsHaveNoAcceptedOutcomeOrWrite() {
        val (old,_)=pins()
        val body="import net.minecraft.util.EnumFacing; class A { int y(){return EnumFacing.UP.getFrontOffsetY();} }"
        val file=sample(body,"A.java")
        val absent=Forge1122NativeFacingPass(old,null,null).apply(project)
        assertTrue(absent.changes.isEmpty() && absent.errors.isEmpty() && absent.acceptedMatches.isEmpty())
        val wrong=Files.writeString(project.resolve("not-native.jar"),"not a pinned native jar")
        val invalid=Forge1122NativeFacingPass(old,wrong.toString(),null).apply(project)
        assertTrue(invalid.changes.isEmpty() && invalid.acceptedMatches.isEmpty())
        assertTrue(invalid.errors.any { "Unknown target Direction ABI" in it })
        assertEquals(body,Files.readString(file))
    }

    @Test fun authoredOwnerDeniesTransactionBeforeWriting() {
        val (old,next)=pins()
        val source="import net.minecraft.util.EnumFacing; class Probe { int f(){return EnumFacing.UP.getFrontOffsetY();} }"
        val statement=sample(source); sample("package net.minecraft.util; enum Dir\\u0065ction {UP}", "UnrelatedPath.java")
        val r=Forge1122NativeFacingPass(old,next,null).apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.any { "protected native owner" in it },r.toString())
        assertEquals(source,Files.readString(statement))
    }
}

