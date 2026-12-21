package com.modporter.platforms

import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Census
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Classpath
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.VerifiedCompilerPlan
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ConsumerTask
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Module
import com.modporter.platforms.ObservedGradleModuleSelection.Scope
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import com.modporter.platforms.ObservedGradleModuleSelection.SourceSet
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

class NativeLinkedCompilerClassTest {
    @TempDir lateinit var temp:Path

    private fun sha(raw:ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun sha(p:Path)=sha(Files.readAllBytes(p))

    @Test fun genuineLegacyCompilerLinksCurrentNominalOwnerButNeverMixesNativeRuns() {
        val gradleSetting=System.getenv("MODPORTER_CURRENT_LINK_TEST_GRADLE214")
        val jdkSetting=System.getenv("MODPORTER_CURRENT_LINK_TEST_JDK8")
        assumeTrue(gradleSetting!=null && jdkSetting!=null,"Requires genuine Gradle 2.14 and JDK 8")
        val gradle=Path.of(requireNotNull(gradleSetting)).toRealPath()
        val jdk=Path.of(requireNotNull(jdkSetting)).toRealPath()
        val root=Files.createDirectory(temp.resolve("true-native")).toRealPath()
        val support=root.resolve("support")
        val leaf=root.resolve("leaf")
        val scratch=Files.createDirectory(temp.resolve("true-scratch")).toRealPath()
        val edge=Archive(":support",":support:jar","support/build/libs/support.jar")
        val leafEdge=Archive(":leaf",":leaf:jar","leaf/build/libs/leaf.jar")
        val consuming=ConsumerTask(":","main",":compileJava")
        val producing=ConsumerTask(":support","main",":support:compileJava")
        val selection=Selection(PlatformCoordinate("forge","1.12.2"),":",listOf(
            Scope(Module(":leaf","leaf","leaf/build.gradle",
                listOf(SourceSet("main",listOf("leaf/src/main/java"),emptyList(),emptySet(),emptyList())),listOf(leafEdge)),
                leaf,emptySet()),
            Scope(Module(":support","support","support/build.gradle",
                listOf(SourceSet("main",listOf("support/src/main/java"),emptyList(),setOf(":leaf"),listOf(leafEdge))),listOf(edge)),
                support,setOf(":leaf")),
            Scope(Module(":","","build.gradle",
                listOf(SourceSet("main",listOf("src/main/java"),emptyList(),setOf(":support"),listOf(edge))),emptyList()),
                root,setOf(":support"))))
        fun put(rel:String,text:String):Path {
            val file=root.resolve(rel)
            Files.createDirectories(file.parent)
            return Files.writeString(file,text)
        }
        val options="""
            apply plugin: 'java'
            sourceCompatibility = 1.8
            targetCompatibility = 1.8
            compileJava.options.encoding='UTF-8'
            compileJava.options.compilerArgs=['-proc:none']
        """.trimIndent()+"\n"
        val settings=put("settings.gradle","rootProject.name='consumer'\ninclude 'leaf', 'support'\n")
        val rootBuild=put("build.gradle",options+"dependencies { compile(project(':support')) { transitive = false } }\n")
        val producerBuild=put("support/build.gradle",options+"dependencies { compile project(':leaf') }\n")
        val leafBuild=put("leaf/build.gradle",options)
        val leafSource=put("leaf/src/main/java/line/Leaf.java",
            "package line; public final class Leaf { public static String token() { return \"linked\"; } }")
        val producerSource=put("support/src/main/java/line/Selector.java",
            "package line; public final class Selector { public static String value() { return Leaf.token(); } }")
        val consumerSource=put("src/main/java/line/Caller.java",
            "package line; public class Caller { public static String run() { return Selector.value(); } }")
        fun fingerprint()=sha(listOf(settings,rootBuild,producerBuild,leafBuild,leafSource,producerSource,consumerSource).joinToString("|"){sha(it)}.toByteArray())
        val artifact=root.resolve(edge.relativeOutput)
        val leafArtifact=root.resolve(leafEdge.relativeOutput)
        fun observe():Map<String,VerifiedCompilerPlan> {
            return Gradle214NativeProjectArchiveObserver.observeVerifiedCompilerPlans(root,scratch,selection,
                mapOf(edge to artifact,leafEdge to leafArtifact),
                mapOf(consuming to Classpath(listOf(artifact),emptyMap()),producing to Classpath(listOf(leafArtifact),emptyMap())),
                ::fingerprint,48_000,mapOf(
                    consuming to Census(mapOf(consumerSource to sha(consumerSource))),
                    producing to Census(mapOf(producerSource to sha(producerSource)))),null) { launch ->
                ProcessBuilder(listOf(gradle.toString(),"--offline","--no-daemon","--max-workers=1",
                    "-g",launch.gradleHome.toString(),"-I",launch.observerInit.toString())+launch.tasks).apply {
                    environment()["JAVA_HOME"]=jdk.toString()
                    environment()["GRADLE_OPTS"]="-Xms24m -Xmx125m -XX:+UseSerialGC -XX:ActiveProcessorCount=2"
                }
            }.associateBy{it.inputs.link.module}
        }
        val first=observe()
        assertEquals(setOf(":",
            ":support"),first.keys)
        val official=Gradle214NativeProjectArchiveObserver.verifyLinkedCompilerClass(
            first.getValue(":"),first.getValue(":support"),edge,"line.Selector")
        val raw=JarFile(artifact.toFile()).use { jar -> jar.getInputStream(jar.getJarEntry("line/Selector.class")).use { it.readBytes() } }
        assertEquals(artifact,official.artifactPath)
        assertEquals(sha(raw),official.classSha256)
        assertArrayEquals(raw,official.readCurrent())
        assertThrows(IllegalArgumentException::class.java) {
            Gradle214NativeProjectArchiveObserver.verifyLinkedCompilerClass(
                first.getValue(":"),first.getValue(":support"),edge.copy(taskPath=":support:otherJar"),"line.Selector")
        }
        assertThrows(IllegalArgumentException::class.java) {
            Gradle214NativeProjectArchiveObserver.verifyLinkedCompilerClass(
                first.getValue(":"),first.getValue(":support"),edge,"line.Caller")
        }
        Files.delete(artifact)
        assertThrows(Exception::class.java){official.readCurrent()}
        // Delete only this test's own generated outputs, so Gradle cannot return UP-TO-DATE.
        for (dir in listOf(root.resolve("build"),support.resolve("build"),leaf.resolve("build"))) {
            if(Files.isDirectory(dir))Files.walk(dir).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
        val second=observe()
        val denied=assertThrows(IllegalArgumentException::class.java) {
            Gradle214NativeProjectArchiveObserver.verifyLinkedCompilerClass(
                second.getValue(":"),first.getValue(":support"),edge,"line.Selector")
        }
        assertTrue(denied.message.orEmpty().contains("same native run"),denied.toString())
        assertEquals(sha(raw),Gradle214NativeProjectArchiveObserver.verifyLinkedCompilerClass(
            second.getValue(":"),second.getValue(":support"),edge,"line.Selector").classSha256)
    }

    @Test fun binaryArchiveOwnerIsUniqueIntrinsicAndNotRedirectedByManifest() {
        val base="com.modporter.platforms.NativeLinkedCompilerClassTest"
        val name=base.replace('.','/')+".class"
        val data=javaClass.classLoader.getResourceAsStream(name)!!.use { it.readBytes() }
        fun jar(name:String,entry:String,manifestClasspath:Boolean=false):Path {
            val p=temp.resolve(name)
            val m=Manifest()
            m.mainAttributes[Attributes.Name.MANIFEST_VERSION]="1.0"
            if(manifestClasspath)m.mainAttributes[Attributes.Name.CLASS_PATH]="not-observed.jar"
            JarOutputStream(Files.newOutputStream(p),m).use {
                it.putNextEntry(JarEntry(entry));it.write(data);it.closeEntry()
            }
            return p
        }
        val correct=jar("correct.jar",name)
        val duplicate=jar("duplicate.jar",name)
        val redirect=jar("redirect.jar","unused.class",true)
        val version=jar("version.jar","META-INF/versions/17/"+name)
        val forged=jar("forged.jar","fixture/Forged.class")
        val proof=ObservedArchiveClassIdentity.inspect(listOf(correct),correct,base)
        assertEquals(sha(data),proof.sha256())
        val bytes=proof.bytes();bytes[0]=0
        assertArrayEquals(data,proof.bytes())
        assertThrows(IllegalArgumentException::class.java){ObservedArchiveClassIdentity.inspect(listOf(correct,duplicate),correct,base)}
        assertThrows(IllegalArgumentException::class.java){ObservedArchiveClassIdentity.inspect(listOf(correct,redirect),correct,base)}
        assertThrows(IllegalArgumentException::class.java){ObservedArchiveClassIdentity.inspect(listOf(correct,version),correct,base)}
        assertThrows(IllegalArgumentException::class.java){ObservedArchiveClassIdentity.inspect(listOf(forged),forged,"fixture.Forged")}
    }
}
