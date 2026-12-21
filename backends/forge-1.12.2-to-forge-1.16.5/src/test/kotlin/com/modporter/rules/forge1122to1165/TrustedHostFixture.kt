package com.modporter.rules.forge1122to1165
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Census
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.Classpath
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.VerifiedCompilerPlan
import com.modporter.platforms.NativeGradleProjectArchiveAttestation.ConsumerTask
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.ObservedGradleModuleSelection.Module
import com.modporter.platforms.ObservedGradleModuleSelection.Scope
import com.modporter.platforms.ObservedGradleModuleSelection.Selection
import com.modporter.platforms.ObservedGradleModuleSelection.SourceSet
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.PlatformProfiles
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

fun main(args: Array<String>) {
    // Fixture scopes below are built by this launcher, not claimed author module layouts.
    val fixture=Path.of(args[0]).toRealPath()
    val oldSdk=Path.of(args[1]).toRealPath()
    val targetSdk=Path.of(args[2]).toRealPath()
    val oldGradle=Path.of(args[3]).toRealPath()
    val targetGradle=Path.of(args[4]).toRealPath()
    val jdk8=Path.of(args[5]).toRealPath()
    val route=requireNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.16.5"))
    val context=MigrationContext(route,PlatformProfiles.get(route.source),PlatformProfiles.get(route.target),emptyList(),true)
    val file="src/main/java/experiment/ReadOnlyConsumer.java"
    val oldText="""
        package experiment;
        import net.minecraft.util.ActionResult;
        import net.minecraft.util.EnumActionResult;
        public class ReadOnlyConsumer {
            public static ActionResult<CharSequence> forward(boolean shouldPass) {
                return ActionResult.newResult(shouldPass?EnumActionResult.PASS:EnumActionResult.SUCCESS,
                    StableProvider.label("scope"));
            }
        }
    """.trimIndent()+"\n"
    val newText=oldText.replace("EnumActionResult","ActionResultType").replace("ActionResult.newResult","new ActionResult<>")
    val edge=Archive(":support",":support:jar","support/build/libs/support.jar")
    val task=ConsumerTask(":","main",":compileJava")
    val sourceDir="src/main/java"
    val carrier=Module(":","","build.gradle",listOf(SourceSet("main",listOf(sourceDir),emptyList(),
        setOf(":support"),listOf(edge))),emptyList())
    val peer=Module(":support","support","support/build.gradle",listOf(SourceSet("main",listOf("support/src/main/java"),
        emptyList(),emptySet(),emptyList())),listOf(edge))
    fun put(root:Path,relative:String,text:String):Path {
        val p=root.resolve(relative)
        Files.createDirectories(p.parent)
        return Files.writeString(p,text)
    }
    fun sha(path:Path):String=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
    check(sha(oldSdk)=="f0c78da010760ecf49df8ccde5d105a2a6a510c7770dc680a4ab1f1707579d2f")
    check(sha(targetSdk)=="4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8")
    data class Phase(val facts: VerifiedCompilerPlan,val selected: Selection,val artifact: Path)
    fun nativePhase(target: Boolean): Phase {
        val side=if(target) "new" else "old"
        val root=Files.createDirectory(fixture.resolve(side))
        val scratch=Files.createDirectory(fixture.resolve("scratch-"+side))
        val sdk=if(target) targetSdk else oldSdk
        val selection=Selection(if(target) route.target else route.source,":",listOf(
            Scope(peer,root.resolve("support"),emptySet()),Scope(carrier,root,setOf(":support"))))
        val settings=put(root,"settings.gradle","rootProject.name='consumer'\ninclude 'support'\n")
        val source=put(root,file,if(target) newText else oldText)
        val supportSource=put(root,"support/src/main/java/experiment/StableProvider.java",
            "package experiment; public class StableProvider { public static CharSequence label(Object s) {return s.toString();} "+
                "public static String label(String s) {return s;} }")
        val sub=put(root,"support/build.gradle","apply plugin: 'java'\nsourceCompatibility=1.8\n"+
            "targetCompatibility=1.8\n"+if(target)
                "configurations { explicitJar { canBeConsumed=true; canBeResolved=false } }\nartifacts { explicitJar(tasks.jar) }\n"
            else "")
        val script=put(root,"build.gradle","apply plugin: 'java'\n"+(if(target)
            "java { toolchain { languageVersion = JavaLanguageVersion.of(8) } }\n"+
                "compileJava.sourceCompatibility='1.8'\ncompileJava.targetCompatibility='1.8'\n"
            else "sourceCompatibility=1.8\ntargetCompatibility=1.8\n")+
            "compileJava.options.encoding='UTF-8'\ncompileJava.options.compilerArgs=['-proc:none']\n"+
            (if(target) "dependencies { implementation files('"+sdk+"'); implementation project(path: ':support', configuration: 'explicitJar') }\n"
              else "dependencies { compile files('"+sdk+"'); compile project(':support') }\n"))
        val compileInput=mapOf(source to sha(source))
        val sealed=listOf(settings,source,supportSource,script,sub)
        fun inputs(): String {
            val combined=sealed.sorted().joinToString("|"){ sha(it) }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(combined.toByteArray()))
        }
        val archive=root.resolve(edge.relativeOutput)
        val cp=Classpath(listOf(sdk,archive),mapOf(sdk to sha(sdk)))
        val receipts=Gradle214NativeProjectArchiveObserver.observeVerifiedCompilerPlans(root,scratch,selection,
            mapOf(edge to archive),mapOf(task to cp),::inputs,48_000,
            mapOf(task to Census(compileInput)),if(target) jdk8 else null) { launch ->
                val command=if(target) listOf("/bin/sh",targetGradle.toString(),"--offline","--no-daemon","--max-workers=1",
                    "-Dorg.gradle.jvmargs=","-Porg.gradle.java.installations.auto-download=false",
                    "-Porg.gradle.java.installations.paths="+jdk8)
                    else listOf(oldGradle.toString(),"--offline","--no-daemon","--max-workers=1")
                ProcessBuilder(command+listOf("-g",launch.gradleHome.toString(),"-I",launch.observerInit.toString())+launch.tasks)
                    .apply {
                        environment()["JAVA_HOME"]=jdk8.toString()
                        environment()["GRADLE_OPTS"]="-Xms24m -Xmx125m -XX:+UseSerialGC -XX:ActiveProcessorCount=2"
                    }
            }
        val plan=receipts.single()
        plan.verifyCurrent()
        check(plan.inputs.link.archives.single().sha256==sha(archive))
        println("ACTUAL_VERIFIED_COMPILER_PLAN_"+side+" "+plan.inputs.link.taskPath)
        return Phase(plan,selection,archive)
    }
    val old=nativePhase(false)
    val target=nativePhase(true)
    val result=ActionResultObservedAnalyze.analyzeTrusted(context,old.selected,":",file,old.facts,target.facts,oldSdk,targetSdk)
    check(result.report.dryRun && result.report.totalChanges==0 && result.report.totalErrors==0 &&
        result.candidate?.calls==1 && result.candidate?.postimage==newText)
    check(Files.readString(old.facts.root.resolve(file))==oldText)
    check(Files.readString(target.facts.root.resolve(file))==newText)
    println("LIVE_NATIVE_COMPILER_PAIR_READONLY_ANALYZE_ACCEPTED")
    Files.delete(target.artifact)
    val incomplete=ActionResultObservedAnalyze.analyzeTrusted(context,old.selected,":",file,old.facts,target.facts,oldSdk,targetSdk)
    check(incomplete.candidate==null && incomplete.report.dryRun && incomplete.report.totalChanges==0 &&
        incomplete.report.totalErrors==1 &&
        incomplete.report.passResults.single().refusals.single().reason.contains("Current project artifact"))
    check(Files.readString(old.facts.root.resolve(file))==oldText)
    check(Files.readString(target.facts.root.resolve(file))==newText)
    println("LIVE_NATIVE_COMPILER_PAIR_INCOMPLETE_EDGE_HELD_NO_SOURCE_WRITES")
}
