package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122SharedCartesianForeachPassTest {
    @TempDir lateinit var root:Path

    private data class Pins(val old:String,val target:String,val shared:String,val guava:String) {
        fun pass(shared:String?=this.shared)=Forge1122SharedCartesianForeachPass(old,target,shared,guava,null)
    }

    private fun inputs():Pins {
        val a=System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val b=System.getenv(Forge1122SharedCartesianForeachPass.TARGET_ENV)
        val c=System.getenv(CartesianSharedRuntimeIntent.RUNTIME_ENV)
        val d=System.getenv(Forge1122SharedCartesianForeachPass.GUAVA_ENV)
        assumeTrue(listOf(a,b,c,d).all {it!=null},"exact legacy, canonical target, Shared ABI, and Guava compile inputs")
        return Pins(requireNotNull(a),requireNotNull(b),requireNotNull(c),requireNotNull(d))
    }

    private val original="""
        import java.util.*;
        import net.minecraft.util.math.Cartesian;
        class Probe {
            List<String> f(List<List<String>> axes){
                List<String> out=new ArrayList<>();
                for(List<String> row:Cartesian.cartesianProduct(axes)) out.add(row.get(0));
                return out;
            }
        }
    """.trimIndent()

    private fun fixture(dir:String,body:String=original,extent:String="compileOnly",dep:Boolean=true):Pair<Path,Path>{
        val project=Files.createDirectory(root.resolve(dir))
        Files.writeString(project.resolve("build.gradle"),"""
            apply plugin: 'net.minecraftforge.gradle.forge'
            minecraft { version = "1.12.2-14.23.4.2859" }
            dependencies { $extent files(System.getenv("${CartesianSharedRuntimeIntent.RUNTIME_ENV}")) }
        """.trimIndent())
        val meta=Files.createDirectories(project.resolve("src/main/resources/META-INF")).resolve("mods.toml")
        Files.writeString(meta,"""
            modLoader="javafml"
            loaderVersion="[36,37)"
            license="Apache-2.0"
            [[mods]]
            modId="cartesian_probe"
            version="1.0.0"
            displayName="Fixture"
        """.trimIndent()+if(dep)"""
            |
            |[[dependencies.cartesian_probe]]
            |modId="modporter_legacy1122_compat"
            |mandatory=true
            |versionRange="[1.0.0]"
            |ordering="AFTER"
            |side="BOTH"
        """.trimMargin() else "")
        val source=Files.createDirectories(project.resolve("src/main/java")).resolve("Probe.java")
        Files.writeString(source,body)
        return project to source
    }

    @Test fun absentExplicitTargetNeverChangesAnyOutput() {
        val (dir,file)=fixture("default")
        val r=Forge1122SharedCartesianForeachPass(null,null,null,null,null).apply(dir)
        assertEquals(original,Files.readString(file))
        assertTrue(r.changes.isEmpty())
    }

    @Test fun oneVersionedRuntimeArtifactCanAuthorizeTwoSeparateConsumerProjects() {
        val p=inputs()
        for(id in listOf("first","second")){
            val (project,file)=fixture(id)
            val before=Files.readAllBytes(project.resolve("src/main/resources/META-INF/mods.toml"))
            val pass=p.pass()
            assertEquals(1,pass.analyze(project).changes.size)
            assertEquals(original,Files.readString(file))
            val r=pass.apply(project)
            assertTrue(r.errors.isEmpty() && r.refusals.isEmpty(),r.toString())
            assertEquals(1,r.acceptedMatches.size,r.toString())
            assertEquals(original.replace("net.minecraft.util.math.Cartesian","com.modporter.compat.forge1122.LegacyCartesian")
                .replace("Cartesian.cartesianProduct","LegacyCartesian.tuples"),Files.readString(file))
            assertArrayEquals(before,Files.readAllBytes(project.resolve("src/main/resources/META-INF/mods.toml")))
            Files.walk(project).use {paths->assertFalse(paths.anyMatch {it.fileName.toString()=="LegacyCartesian.java" || it.fileName.toString().endsWith(".jar")})}
        }
    }

    @Test fun missingOrBundledRuntimeAndIterableEscapeStayUntouched(){
        val p=inputs()
        val escaped="import java.util.*; import net.minecraft.util.math.Cartesian; class Probe { Iterable<List<String>> f(List<List<String>> axes){return Cartesian.cartesianProduct(axes);} }"
        val all=listOf(
            Triple(fixture("missing"),p.pass(null),original),
            Triple(fixture("bundled",extent="implementation"),p.pass(),original),
            Triple(fixture("undeclared",dep=false),p.pass(),original),
            Triple(fixture("escape",escaped),p.pass(),escaped)
        )
        for((pair,pass,text) in all) {
            val (project,file)=pair
            val r=pass.apply(project)
            assertTrue(r.errors.isEmpty() && r.changes.isEmpty(),r.toString())
            assertEquals(1,r.refusals.size,r.toString())
            assertEquals(text,Files.readString(file))
        }
    }
}
