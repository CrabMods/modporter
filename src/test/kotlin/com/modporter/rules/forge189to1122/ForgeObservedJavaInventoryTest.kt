package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeObservedJavaInventoryTest {
    @TempDir lateinit var temp: Path

    @Test fun exactReceiptEnablesOnlyDryPreviewOfACompleteExternalCohort() {
        val p = project()
        val a = write(p,"src/main/java/a/A.java","package a; public final class A { public Object value(net.minecraft.client.Minecraft m){ return m.theWorld; } }")
        val b = write(p,"src/feature/java/b/B.java","package b; public final class B { public Object value(net.minecraft.inventory.Slot slot){ return slot.yDisplayPosition; } }")
        val g = write(p,"build.gradle","throw new GradleException('This untrusted fixture is not executed by Analyze')")
        val wrapper = p.resolve("gradle/wrapper/gradle-wrapper.jar")
        Files.createDirectories(wrapper.parent)
        Files.write(wrapper, byteArrayOf(0x00,0x01,0x02))
        val inventory = receipt(p,listOf("src/main/java","src/feature/java"),listOf(a,b),listOf(g,wrapper))
        val (pass, _) = setup(inventory)
        val before = listOf(a,b,g,wrapper).associateWith { Files.readAllBytes(it).toList() }
        val result = pass.analyze(p)
        assertEquals(0,result.errorCount,result.toString())
        assertEquals(2,result.changeCount)
        assertEquals(2,result.acceptedMatches.size)
        assertEquals(before,before.keys.associateWith { Files.readAllBytes(it).toList() })
        assertTrue(pass.apply(p).errors.any { "Analyze-only" in it })
        assertEquals(before,before.keys.associateWith { Files.readAllBytes(it).toList() })
    }

    @Test fun callerCannotHideAnExistingPhysicalJavaUnit() {
        val p = project()
        val a = write(p,"src/main/java/a/A.java","package a; final class A { Object value(net.minecraft.client.Minecraft m){ return m.theWorld; } }")
        val g = write(p,"build.gradle","apply plugin: 'java'")
        val inventory = receipt(p,listOf("src/main/java"),listOf(a),listOf(g))
        write(p,"src/hidden/java/foreign/Other.java","package foreign; class Other {}")
        val (pass,_) = setup(inventory)
        assertTrue(pass.analyze(p).errors.any { "complete independently found" in it })
    }

    @Test fun validatesReceiptDigestAndUnchangedFileBytesIndependently() {
        val p = project()
        val a = write(p,"src/main/java/a/A.java","package a; final class A { Object value(net.minecraft.client.Minecraft m){ return m.theWorld; } }")
        val g = write(p,"build.gradle","apply plugin: 'java'")
        val inventory = receipt(p,listOf("src/main/java"),listOf(a),listOf(g))
        val (pass, path) = setup(inventory)
        val (runFresh,_) = setup(inventory)
        Files.writeString(path, Files.readString(path) + "\n")
        assertTrue(pass.analyze(p).errors.any { "digest mismatch" in it })
        Files.writeString(g, Files.readString(g) + " // changed")
        assertTrue(runFresh.analyze(p).errors.any { "preimage changed" in it })
    }

    private fun receipt(p: Path, roots: List<String>, sources:List<Path>, controls:List<Path>): String =
        "modporter.observed-java-inputs.v1\n" + (
            roots.map { "root\t$it" } +
                sources.map { "unit\t${digest(it)}\t${p.relativize(it).toString().replace('\\','/')}" } +
                controls.map { "build\t${digest(it)}\t${p.relativize(it).toString().replace('\\','/')}" }
        ).sorted().joinToString("\n",postfix="\n")

    private fun digest(file: Path) = ForgeObservedJavaInventory.sha256(Files.readAllBytes(file))
    private fun project() = Files.createTempDirectory(temp,"observed-").toRealPath()
    private fun write(root:Path,name:String,source:String):Path=root.resolve(name).also {
        Files.createDirectories(it.parent)
        Files.writeString(it,source)
    }
    private fun setup(receipt:String): Pair<ForgeTypedClientFieldUnionPass,Path> {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"two exact named SDKs required")
        val path=Files.createTempFile(temp,"observed-java-",".txt")
        Files.writeString(path,receipt)
        val manifest=Files.createTempFile(temp,"profile-",".txt")
        Files.writeString(manifest,"${ForgeTypedClientFieldUnionPass.profile}\n$old\n$target\n$path\n${digest(path)}\n")
        return ForgeTypedClientFieldUnionPass(manifest) to path
    }
}
