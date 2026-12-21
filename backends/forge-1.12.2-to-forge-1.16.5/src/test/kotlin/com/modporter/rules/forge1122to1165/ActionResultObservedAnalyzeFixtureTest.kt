package com.modporter.rules.forge1122to1165
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Classpath
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.CompilerPlan
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.LinkReceipt
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.LinkedArchive
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Module
import com.modporter.platforms.ObservedGradleModuleSelection.Scope
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import com.modporter.platforms.ObservedGradleModuleSelection.SourceSet
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.platforms.PlatformProfiles
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ActionResultObservedAnalyzeFixtureTest {
  @TempDir lateinit var temp: Path

  @Test
  fun actualPipelineHoldsWithoutLiveFacts() {
    val root=temp.toRealPath()
    val src=PlatformCoordinate.parse("forge@1.12.2")
    val dst=PlatformCoordinate.parse("forge@1.16.5")
    val route=requireNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.16.5"))
    val selected=MigrationContext(route,PlatformProfiles.get(src),PlatformProfiles.get(dst),emptyList(),true)
    val module=Module(":","","build.gradle",emptyList(),emptyList())
    val graph=Selection(src,":",listOf(Scope(module,root,emptySet())))
    val input=root.resolve("Probe.java")
    Files.writeString(input,"class Probe {}")
    val result=ActionResultObservedAnalyze.analyze(root,selected,graph,":","Probe.java",null)
    check(result.candidate==null && result.report.dryRun && result.report.totalChanges==0 &&
        result.report.totalErrors==1 && result.report.passResults.single().refusals.single().reason.contains("not provided"))
    check(Files.readString(input)=="class Probe {}")
  }

  @Test
  fun directJavacFixtureOnlyExercisesReadOnlyAnalyze() {
    val sandbox=temp.toRealPath()
    val original=System.getenv("MODPORTER_TEST_FORGE_1122_NAMED_JAR")
    val proposed=System.getenv("MODPORTER_TEST_FORGE_1165_NAMED_JAR")
    assumeTrue(original!=null && proposed!=null,"requires two exact named Forge test SDK pins")
    val originalSdk=Path.of(requireNotNull(original)).toRealPath()
    val proposedSdk=Path.of(requireNotNull(proposed)).toRealPath()
    val javaBin=Path.of(System.getProperty("java.home"),"bin").toRealPath()
    val sourceRoot=Files.createDirectory(sandbox.resolve("old"))
    val targetRoot=Files.createDirectory(sandbox.resolve("target"))
    val tamperedRoot=Files.createDirectory(sandbox.resolve("negative"))
    val site="src/main/java/check/Probe.java"
    val oldText="""
        package check;
        import net.minecraft.util.ActionResult;
        import net.minecraft.util.EnumActionResult;
        public final class Probe {
            static ActionResult<CharSequence> build(boolean enabled) {
                return ActionResult.newResult(enabled?EnumActionResult.PASS:EnumActionResult.FAIL,Peer.select("go"));
            }
        }
    """.trimIndent()+"\n"
    val post=oldText.replace("EnumActionResult","ActionResultType").replace("ActionResult.newResult","new ActionResult<>")
    val different=post.replace("Peer.select(\"go\")","Peer.select(new Object())")
    val edge=Archive(":support",":support:jar","support/build/libs/peer.jar")
    val src=PlatformCoordinate.parse("forge@1.12.2")
    val dst=PlatformCoordinate.parse("forge@1.16.5")
    val route=requireNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.16.5"))
    val selected=MigrationContext(route,PlatformProfiles.get(src),PlatformProfiles.get(dst),emptyList(),true)
    val rootModule=Module(":","","build.gradle",listOf(SourceSet("main",listOf("src/main/java"),
        emptyList(),setOf(":support"),listOf(edge))),emptyList())
    val graph=Selection(src,":",listOf(Scope(rootModule,sourceRoot,setOf(":support"))))
    val flags=listOf("1.8","1.8","UTF-8","-proc:none")

    fun sha(path: Path)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
    fun put(dir:Path,path:String,contents:String):Path {
        val file=dir.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file,contents)
    }
    fun run(tool:String,vararg args:String) {
        val p=ProcessBuilder(listOf(javaBin.resolve(tool).toString())+args.toList()).redirectErrorStream(true).start()
        val trace=p.inputStream.bufferedReader().use{it.readText()}
        check(p.waitFor()==0){trace}
    }
    fun fixture(root:Path,sdk:Path,text:String,coord:PlatformCoordinate): ActionResultObservedReadOnlyPlan.CurrentPhase {
        val peer=put(root,"support/src/main/java/check/Peer.java",
            "package check; public class Peer { public static String select(String x){return x;} "+
                "public static CharSequence select(Object x){return x.toString();} }")
        val peerClasses=Files.createDirectories(root.resolve("support/build/classes"))
        run("javac","--release","8","-proc:none","-d",peerClasses.toString(),peer.toString())
        val jar=root.resolve(edge.relativeOutput)
        Files.createDirectories(jar.parent)
        run("jar","cf",jar.toString(),"-C",peerClasses.toString(),".")
        val f=put(root,site,text)
        val out=Files.createDirectories(root.resolve("consumer-classes"))
        run("javac","--release","8","-proc:none","-cp",sdk.toString()+java.io.File.pathSeparator+jar,
            "-d",out.toString(),f.toString())
        val input=mapOf(f to sha(f))
        val sdkSha=sha(sdk)
        val jarSha=sha(jar)
        val before= input+mapOf(sdk to sdkSha,jar to jarSha,peer to sha(peer))
        val compile=CompilerPlan(LinkReceipt(":","main",":compileJava",listOf(LinkedArchive(edge,Files.size(jar),jarSha))),
            input,Classpath(listOf(sdk,jar),mapOf(sdk to sdkSha)),flags)
        // Test-only trusted in-process phase, populated by fresh actual javac. Not a Gradle host receipt.
        return ActionResultObservedReadOnlyPlan.CurrentPhase(coord,root,sdk,compile) {
            require(before.all { (p,d) -> sha(p)==d })
        }
    }
    val aPhase=fixture(sourceRoot,originalSdk,oldText,src)
    val bPhase=fixture(targetRoot,proposedSdk,post,dst)
    val bad=fixture(tamperedRoot,proposedSdk,different,dst)
    val good=ActionResultObservedAnalyze.analyze(sourceRoot,selected,graph,":",site,
        ActionResultObservedAnalyze.LivePair(aPhase,bPhase))
    val wrong=ActionResultObservedAnalyze.analyze(sourceRoot,selected,graph,":",site,
        ActionResultObservedAnalyze.LivePair(aPhase,bad))
    val absent=ActionResultObservedAnalyze.analyze(sourceRoot,selected,graph,":",site,null)
    check(good.candidate?.calls==1 && good.candidate?.postimage==post)
    check(good.report.dryRun && good.report.totalChanges==0 && good.report.totalErrors==0 && good.report.passResults.single().acceptedMatches.size==1)
    check(wrong.report.dryRun && wrong.report.totalErrors==1 && wrong.report.totalChanges==0 && wrong.report.passResults.single().refusals.single().reason.contains("exact planned postimage"))
    check(absent.report.dryRun && absent.report.totalErrors==1 && absent.report.totalChanges==0 && absent.report.passResults.single().refusals.single().reason.contains("not provided"))
    check(wrong.candidate==null && absent.candidate==null)
    check(Files.readString(sourceRoot.resolve(site))==oldText)
    check(Files.readString(targetRoot.resolve(site))==post && Files.readString(tamperedRoot.resolve(site))==different)
  }
}
