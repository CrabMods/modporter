package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ForgeClosedGradleJavaPreviewTest {
    @TempDir lateinit var temp: Path

    @Test fun readsRealDefaultJavaPluginAndTwoUnrelatedFilesWithoutWrites() {
        val root=project()
        val build=write(root,"build.gradle","plugins { id 'java' }")
        val settings=write(root,"settings.gradle","rootProject.name = 'groovy-default'")
        val a=write(root,"src/main/java/proof/first/A.java","package proof.first; public class A { public Object read(){ return net.minecraft.init.Items.gold_ingot; } }")
        val b=write(root,"src/main/java/proof/second/B.java","package proof.second; public class B { public Object read(){ return net.minecraft.init.Items.cooked_porkchop; } }")
        val before=listOf(a,b,build,settings).associateWith(Files::readString)
        val pass=pass()
        val result=pass.analyze(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(2,result.changeCount)
        assertEquals(2,result.acceptedMatches.size)
        assertEquals(before,before.keys.associateWith(Files::readString))
        assertTrue(pass.apply(root).errors.any { "Gradle is preview only" in it })
        assertEquals(before,before.keys.associateWith(Files::readString))
    }

    @Test fun literalKotlinSourceSetsCompileTogetherAndIgnoreNoDeclaredRoots() {
        val root=project()
        val cfg=write(root,"build.gradle.kts","""
            plugins { java }
            sourceSets {
                named("main"){
                    java.setSrcDirs(listOf("src/main/java", "src/additional/java"))
                }
            }
        """)
        val hook=write(root,"src/additional/java/other/Hook.java","package other; public final class Hook { public static Object take(Object o){return o;} }")
        val source=write(root,"src/main/java/main/A.java","package main; class A { Object read(){ return other.Hook.take(net.minecraft.init.Items.gold_ingot); } }")
        val before=listOf(cfg,hook,source).associateWith(Files::readString)
        val result=pass().analyze(root)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(1,result.changeCount)
        assertEquals(source,result.changes.single().file)
        assertEquals(before,before.keys.associateWith(Files::readString))
    }

    @Test fun rejectsDynamicExternalAndDuplicateSourceTopology() {
        fun blocked(before: String, expected: String) {
            val root=project()
            write(root,"build.gradle.kts",before)
            val result=assertFailsWith<IllegalArgumentException> { topology(root) }
            assertTrue(expected in result.message.orEmpty(),result.toString())
        }
        blocked("""plugins { java }
            sourceSets { named("main") { java.setSrcDirs(listOf(System.getenv("EXTERNAL"))) } }
        ""","literal strings")
        blocked("""plugins { java }
            sourceSets { named("main") { java.setSrcDirs(listOf("../elsewhere")) } }
        ""","External or noncanonical")
        blocked("""plugins { java }
            sourceSets { named("main") { java.setSrcDirs(listOf("src/main/java","src/main/java")) } }
        ""","Duplicate or overlapping")
        val root=project()
        write(root,"build.gradle","plugins { id 'java' }")
        write(root,"build.gradle.kts","plugins { java }")
        assertTrue("Duplicate" in assertFailsWith<IllegalArgumentException> { topology(root) }.message.orEmpty())
    }

    @Test fun refusesAnInternalAliasAndAnExternalLink() {
        val root=project()
        val dest=project()
        write(root,"build.gradle.kts","""
            plugins { java }
            sourceSets { named("main") { java.setSrcDirs(listOf("src/owned/java")) } }
        """)
        val src=root.resolve("src/owned/java")
        Files.createDirectories(src.parent)
        val actual=Files.createDirectories(root.resolve("empty"))
        val links=runCatching { Files.createSymbolicLink(src,actual) }
        assumeTrue(links.isSuccess,"symbolic link fixture unsupported")
        assertTrue("linked" in assertFailsWith<IllegalArgumentException> { topology(root) }.message.orEmpty())
        Files.delete(src)
        Files.createSymbolicLink(src,dest)
        assertTrue("linked" in assertFailsWith<IllegalArgumentException> { topology(root) }.message.orEmpty())
    }

    @Test fun doesNotAllowAHiddenDirectiveAfterCarriageReturnOrEscape() {
        val root=project()
        val gr=write(root,"build.gradle","plugins { id 'java' } // comment\r includeBuild('bad')")
        assertFailsWith<IllegalArgumentException> { topology(root) }
        Files.writeString(gr,"plugins { id 'java' } // \\u000a includeBuild('bad')")
        assertFailsWith<IllegalArgumentException> { topology(root) }
    }

    private fun pass(): ForgeTypedItemsFieldPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact named SDKs not configured")
        val input=Files.createTempFile(temp,"profile-",".txt")
        Files.writeString(input,"${ForgeTypedItemsFieldPass.profile}\n$old\n$target\n")
        return ForgeTypedItemsFieldPass(input)
    }
    private fun project()=Files.createTempDirectory(temp,"project-").toRealPath()
    private fun write(root:Path,name:String,text:String)=root.resolve(name).also {
        Files.createDirectories(it.parent)
        Files.writeString(it,text.trimIndent())
    }
    private fun topology(root:Path)=ForgePhysicalJavaTopology.resolve(root){file,limit->
        require(Files.size(file)<=limit)
        Files.readString(file)
    }
}
