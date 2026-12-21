package com.modporter.rules.forge1122to1165

import com.modporter.platforms.Gradle214NativeProjectArchiveObserver
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Census
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.ClassOutputRequest
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Classpath
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ConsumerTask
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Module
import com.modporter.platforms.ObservedGradleModuleSelection.Scope
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import com.modporter.platforms.ObservedGradleModuleSelection.SourceSet
import com.modporter.platforms.PlatformCoordinate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ObservedSnowLinkedSelectorPlanTest {
    @TempDir lateinit var temp:Path

    @Test fun actualNativeCallerBindsTheIndependentCompiledChooserAcrossBothGenerations() {
        val oldAbi=System.getenv("MODPORTER_FORGE1122_SOURCE_ABI")
        val newAbi=System.getenv("MODPORTER_FORGE1122_SNOW_TARGET_ABI")
        val guava=System.getenv("MODPORTER_FORGE1122_SNOW_GUAVA_ABI")
        val legacy=System.getenv("MODPORTER_CURRENT_LINK_TEST_GRADLE214")
        val modern=System.getenv("MODPORTER_CURRENT_LINK_TEST_GRADLE681")
        val nativeJdk=System.getenv("MODPORTER_CURRENT_LINK_TEST_JDK8")
        assumeTrue(listOf(oldAbi,newAbi,guava,legacy,modern,nativeJdk).all{it!=null},
            "Requires both exact Forge SDKs, Guava21, two Gradle distributions and JDK8")
        fun path(s:String?)=Path.of(requireNotNull(s)).toRealPath()
        val before=actual(false,path(oldAbi),path(guava),path(legacy),path(nativeJdk))
        val after=actual(true,path(newAbi),path(guava),path(modern),path(nativeJdk))
        val caller="src/main/java/line/Caller.java"
        val good=ObservedSnowLinkedSelectorPlan.analyzeTrusted(before,after,caller,"line.Chooser","choose")
        assertEquals(oldText,Files.readString(before.caller.root.resolve(caller)))
        assertEquals(targetText,Files.readString(after.caller.root.resolve(caller)))
        assertEquals(targetText,good.postimage)
        assertEquals(8,good.editedSites)
        println("NATIVE_LINKED_CHOOSER_MATCH ${good.witnessedSelectorClassSha256} edits=${good.editedSites}")
        val hold=assertThrows(IllegalArgumentException::class.java) {
            // alternate() is independently source-certifiable in the same chosen class; it is
            // nonetheless not what either actual JavaCompile resolved in the caller.
            ObservedSnowLinkedSelectorPlan.analyzeTrusted(before,after,caller,"line.Chooser","alternate")
        }
        assertTrue(hold.message.orEmpty().contains("did not bind to the witnessed producer class"),hold.toString())
        assertEquals(oldText,Files.readString(before.caller.root.resolve(caller)))
        assertEquals(targetText,Files.readString(after.caller.root.resolve(caller)))
        println("NATIVE_LINKED_CHOOSER_WRONG_PRODUCER_METHOD_HELD")
    }

    private val oldText="""
        package line;
        import net.minecraft.block.BlockSnow;
        import net.minecraft.init.Blocks;
        public final class Caller {
            public static Integer read() {
                final Integer choice = Chooser.choose(BlockSnow.LAYERS.getAllowedValues());
                return Blocks.SNOW_LAYER.getDefaultState().withProperty(BlockSnow.LAYERS,choice).getValue(BlockSnow.LAYERS);
            }
        }
    """.trimIndent()+"\n"
    private val targetText=oldText.replace("net.minecraft.block.BlockSnow","net.minecraft.block.SnowBlock")
        .replace("net.minecraft.init.Blocks","net.minecraft.block.Blocks").replace("BlockSnow.LAYERS","SnowBlock.LAYERS")
        .replace("Blocks.SNOW_LAYER","Blocks.SNOW").replace(".withProperty(",".with(").replace(".getValue(",".get(")
    private val chooserBody="""
        package line;
        import java.util.*;
        import com.google.common.base.Preconditions;
        public final class Chooser {
            public static String link() { return Leaf.token(); }
            static final Random random = new Random();
            static <T> T head(Collection<T> items) {
                Preconditions.checkArgument(!items.isEmpty(),"empty");
                return items.iterator().next();
            }
            public static <T> T choose(Collection<T> items) { return select(items,random); }
            public static <T> T alternate(Collection<T> items) { return select(items,random); }
            static <T> T select(Collection<T> items,Random mustNotBeUsed) {
                final int size=items.size();
                Preconditions.checkArgument(size>0,"empty");
                if(size==1)return head(items);
                int chosen=random.nextInt(size);
                int seen=0;
                for(T item:items) {
                    if(seen==chosen)return item;
                    seen=seen+1;
                }
                return null;
            }
        }
    """.trimIndent()+"\n"

    private fun actual(modern:Boolean,sdk:Path,guava:Path,gradle:Path,jdk:Path):ObservedSnowLinkedSelectorPlan.Phase {
        val version=if(modern)"681" else "214"
        val root=Files.createDirectory(temp.resolve("cross-$version")).toRealPath()
        val support=root.resolve("support")
        val leaf=root.resolve("leaf")
        val scratch=Files.createDirectory(temp.resolve("scratch-$version")).toRealPath()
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
        fun hash(p:Path)=ObservedJavaCompileSnapshot.hash(p)
        val settings=put("settings.gradle","rootProject.name='consumer'\ninclude 'leaf', 'support'\n")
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
        fun escaped(path:Path)=path.toString().replace("\\","\\\\").replace("'","\\'")
        fun dep(project:String,transitive:Boolean,external:List<Path>):String {
            val cfg=if(modern)"implementation" else "compile"
            val exact=external.joinToString(","){ "'${escaped(it)}'" }
            val edgeDecl=if(modern)"project(path: '$project', configuration: 'explicitJar')" else "project('$project')"
            return "dependencies { $cfg files($exact); $cfg($edgeDecl) { transitive = $transitive } }\n"
        }
        val callerGradle=put("build.gradle",options+dep(":support",false,listOf(sdk,guava)))
        val chooserGradle=put("support/build.gradle",options+publish+dep(":leaf",true,listOf(guava)))
        val leafGradle=put("leaf/build.gradle",options+publish)
        val leafSource=put("leaf/src/main/java/line/Leaf.java","package line; public class Leaf {public static String token(){return \"edge\";}}")
        val callerSource=put("src/main/java/line/Caller.java",if(modern)targetText else oldText)
        val producerSource=put("support/src/main/java/line/Chooser.java",chooserBody)
        val sealed=listOf(settings,callerGradle,chooserGradle,leafGradle,leafSource,callerSource,producerSource)
        fun inputs()=ObservedJavaCompileSnapshot.sha(sealed.joinToString("|"){hash(it)}.toByteArray())
        val archive=root.resolve(edge.relativeOutput)
        val leafArchive=root.resolve(leafEdge.relativeOutput)
        val destination=support.resolve(if(modern)"build/classes/java/main" else "build/classes/main")
        val verified=Gradle214NativeProjectArchiveObserver.observeVerifiedCompilerPlansWithOutputs(
            root,scratch,selection,mapOf(edge to archive,leafEdge to leafArchive),mapOf(
                consuming to Classpath(listOf(sdk,guava,archive),mapOf(sdk to hash(sdk),guava to hash(guava))),
                producing to Classpath(listOf(guava,leafArchive),mapOf(guava to hash(guava)))),
            ::inputs,55_000,mapOf(consuming to Census(mapOf(callerSource to hash(callerSource))),
                producing to Census(mapOf(producerSource to hash(producerSource)))),if(modern)jdk else null,
            mapOf(producing to ClassOutputRequest(destination,"line.Chooser"))) { launch ->
                val command=if(modern) listOf("/bin/sh",gradle.toString(),"--offline","--no-daemon","--max-workers=1",
                    "-Dorg.gradle.jvmargs=","-Porg.gradle.java.installations.auto-download=false",
                    "-Porg.gradle.java.installations.paths="+jdk)
                else listOf(gradle.toString(),"--offline","--no-daemon","--max-workers=1")
                ProcessBuilder(command+listOf("-g",launch.gradleHome.toString(),"-I",launch.observerInit.toString())+launch.tasks).apply {
                    environment()["JAVA_HOME"]=jdk.toString()
                    environment()["GRADLE_OPTS"]="-Xms24m -Xmx125m -XX:+UseSerialGC -XX:ActiveProcessorCount=2"
                }
            }.associateBy {it.inputs.link.module}
        return ObservedSnowLinkedSelectorPlan.Phase(verified.getValue(":"),verified.getValue(":support"),edge,sdk)
    }
}
