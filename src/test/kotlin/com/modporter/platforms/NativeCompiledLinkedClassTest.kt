package com.modporter.platforms

import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Census
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.ClassOutputRequest
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Classpath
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
import java.util.jar.JarFile
import javax.tools.ToolProvider

class NativeCompiledLinkedClassTest {
    @TempDir lateinit var temp:Path

    private fun sha(raw:ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun sha(p:Path)=sha(Files.readAllBytes(p))

    @Test fun genuineGradle214CompilerOutputMatchesTheArchiveAndRefusesRepackaging() {
        requiredNativeGradle(false)
    }

    @Test fun genuineGradle681CompilerOutputMatchesTheArchiveAndRefusesRepackaging() {
        requiredNativeGradle(true)
    }

    private fun requiredNativeGradle(modern:Boolean) {
        val gradleSetting=System.getenv(if(modern)"MODPORTER_CURRENT_LINK_TEST_GRADLE681" else "MODPORTER_CURRENT_LINK_TEST_GRADLE214")
        val jdkSetting=System.getenv("MODPORTER_CURRENT_LINK_TEST_JDK8")
        assumeTrue(gradleSetting!=null && jdkSetting!=null,"Requires genuine selected Gradle and JDK 8")
        val gradle=Path.of(requireNotNull(gradleSetting)).toRealPath()
        val jdk=Path.of(requireNotNull(jdkSetting)).toRealPath()
        actual(modern,false,gradle,jdk)
        actual(modern,true,gradle,jdk)
    }

    private fun actual(modern:Boolean,repack:Boolean,gradle:Path,jdk:Path) {
        val version=if(modern)"681" else "214"
        val suffix=if(repack)"replacement" else "real"
        val root=Files.createDirectory(temp.resolve("native-$version-$suffix")).toRealPath()
        val support=root.resolve("support")
        val leaf=root.resolve("leaf")
        val scratch=Files.createDirectory(temp.resolve("scratch-$version-$suffix")).toRealPath()
        val edge=Archive(":support",":support:jar","support/build/libs/support.jar")
        val leafEdge=Archive(":leaf",":leaf:jar","leaf/build/libs/leaf.jar")
        val consuming=ConsumerTask(":","main",":compileJava")
        val producing=ConsumerTask(":support","main",":support:compileJava")
        val selection=Selection(PlatformCoordinate("forge",if(modern)"1.16.5" else "1.12.2"),":",listOf(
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

        val options=if(modern) """
            apply plugin: 'java'
            java { toolchain { languageVersion = JavaLanguageVersion.of(8) } }
            compileJava.sourceCompatibility='1.8'
            compileJava.targetCompatibility='1.8'
            compileJava.options.encoding='UTF-8'
            compileJava.options.compilerArgs=['-proc:none']
        """.trimIndent()+"\n" else """
            apply plugin: 'java'
            sourceCompatibility=1.8
            targetCompatibility=1.8
            compileJava.options.encoding='UTF-8'
            compileJava.options.compilerArgs=['-proc:none']
        """.trimIndent()+"\n"
        val publish=if(modern) """
            configurations { explicitJar { canBeConsumed=true; canBeResolved=false } }
            artifacts { explicitJar(tasks.jar) }
        """.trimIndent()+"\n" else ""
        fun dependency(id:String,transitive:Boolean):String=if(modern)
            "dependencies { implementation(project(path: '$id', configuration: 'explicitJar')) { transitive = $transitive } }\n"
            else "dependencies { compile(project('$id')) { transitive = $transitive } }\n"
        val replacements=mutableListOf<Path>()
        val repackHook=if(repack) {
            val source=put("replacing/line/Selector.java",
                "package line; public final class Selector { public static String token(){return \"substituted same name\";} }")
            val out=Files.createDirectories(support.resolve("repacked"))
            val compiler=ToolProvider.getSystemJavaCompiler()
            check(compiler.run(null,null,null,"--release","8","-proc:none","-d",out.toString(),source.toString())==0)
            replacements.add(source)
            replacements.add(out.resolve("line/Selector.class"))
            """
                jar {
                    from('repacked') { include 'line/Selector.class' }
                    eachFile { f ->
                        if (f.path == 'line/Selector.class' &&
                            f.file.canonicalFile != file('repacked/line/Selector.class').canonicalFile) f.exclude()
                    }
                }
            """.trimIndent()+"\n"
        } else ""
        val controls=listOf(
            put("settings.gradle","rootProject.name='consumer'\ninclude 'leaf', 'support'\n"),
            put("build.gradle",options+dependency(":support",false)),
            put("support/build.gradle",options+publish+dependency(":leaf",true)+repackHook),
            put("leaf/build.gradle",options+publish),
            put("leaf/src/main/java/line/Leaf.java","package line; public class Leaf {public static String token(){return \"fresh\";}}")
        )
        val producer=put("support/src/main/java/line/Selector.java",
            "package line; public final class Selector { public static String token() { return Leaf.token(); } }")
        val consumer=put("src/main/java/line/Caller.java",
            "package line; public class Caller { public static String run() { return Selector.token(); } }")
        fun fingerprint()=sha((controls+replacements+listOf(producer,consumer)).joinToString("|"){sha(it)}.toByteArray())
        val artifact=root.resolve(edge.relativeOutput)
        val leafArtifact=root.resolve(leafEdge.relativeOutput)
        val destination=support.resolve(if(modern)"build/classes/java/main" else "build/classes/main")
        val output=destination.resolve("line/Selector.class")
        val plans=Gradle214NativeProjectArchiveObserver.observeVerifiedCompilerPlansWithOutputs(
            root,scratch,selection,mapOf(edge to artifact,leafEdge to leafArtifact),
            mapOf(consuming to Classpath(listOf(artifact),emptyMap()),producing to Classpath(listOf(leafArtifact),emptyMap())),
            ::fingerprint,48_000,mapOf(consuming to Census(mapOf(consumer to sha(consumer))),
                producing to Census(mapOf(producer to sha(producer)))),if(modern)jdk else null,
            mapOf(producing to ClassOutputRequest(destination,"line.Selector"))) { launch ->
                val command=if(modern) listOf("/bin/sh",gradle.toString(),"--offline","--no-daemon","--max-workers=1",
                    "-Dorg.gradle.jvmargs=","-Porg.gradle.java.installations.auto-download=false",
                    "-Porg.gradle.java.installations.paths="+jdk)
                else listOf(gradle.toString(),"--offline","--no-daemon","--max-workers=1")
                ProcessBuilder(command+listOf("-g",launch.gradleHome.toString(),"-I",launch.observerInit.toString())+launch.tasks).apply {
                    environment()["JAVA_HOME"]=jdk.toString()
                    environment()["GRADLE_OPTS"]="-Xms24m -Xmx125m -XX:+UseSerialGC -XX:ActiveProcessorCount=2"
                }
            }.associateBy{it.inputs.link.module}
        val binary=Gradle214NativeProjectArchiveObserver.verifyLinkedCompilerClass(
            plans.getValue(":"),plans.getValue(":support"),edge,"line.Selector")
        val actual=Files.readAllBytes(output)
        val packaged=JarFile(artifact.toFile()).use { jar ->
            jar.getInputStream(jar.getJarEntry("line/Selector.class")).use { it.readBytes() }
        }
        assertArrayEquals(packaged,binary.readCurrent())
        if(repack) {
            assertFalse(actual.contentEquals(packaged))
            assertArrayEquals(Files.readAllBytes(replacements.last()),packaged)
            val held=assertThrows(IllegalArgumentException::class.java) {
                Gradle214NativeProjectArchiveObserver.verifyCompiledLinkedClass(
                    plans.getValue(":"),plans.getValue(":support"),edge,"line.Selector")
            }
            assertTrue(held.message.orEmpty().contains("differs from the witnessed JavaCompile output"),held.toString())
            println("NATIVE_COMPILE_PACKAGING_HELD $version emitted=${sha(actual)} packaged=${sha(packaged)}")
        } else {
            val witnessed=Gradle214NativeProjectArchiveObserver.verifyCompiledLinkedClass(
                plans.getValue(":"),plans.getValue(":support"),edge,"line.Selector")
            assertEquals(sha(actual),witnessed.classSha256)
            assertArrayEquals(actual,packaged)
            assertArrayEquals(actual,witnessed.readCurrent())
            println("NATIVE_COMPILE_PACKAGING_MATCH $version sha=${sha(actual)}")
            Files.delete(output)
            assertThrows(Exception::class.java){witnessed.readCurrent()}
        }
    }
}
