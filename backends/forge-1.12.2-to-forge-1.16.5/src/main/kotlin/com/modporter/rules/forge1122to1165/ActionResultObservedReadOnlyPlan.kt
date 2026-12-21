package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.CompilerPlan
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Path

/**
 * Internal consumer of current normal Gradle compiler hooks; intentionally no file/JSON API.
 * The authorized launcher must supply phases only from the corresponding successful native callbacks,
 * and retain its verified build/source-control seal until this read-only proof returns.
 */
internal object ActionResultObservedReadOnlyPlan {
    data class CurrentPhase(
        val route: PlatformCoordinate,
        val root: Path,
        val sdk: Path,
        val compiler: CompilerPlan,
        val recheckAuthorizedLaunch: () -> Unit,
    )
    data class Candidate(val module: String,val sourceSet: String,val relativePath: String,
        val originalSha256: String,val postimage: String,val calls: Int)

    fun plan(old: CurrentPhase,target: CurrentPhase,relativePath: String): Candidate {
        require(old.route==PlatformCoordinate("forge","1.12.2") && target.route==PlatformCoordinate("forge","1.16.5"))
        require(old.root!=target.root && old.compiler.link.module==target.compiler.link.module &&
            old.compiler.link.sourceSet=="main" && target.compiler.link.sourceSet=="main")
        ActionResultNativeAbi.provePair(old.sdk,target.sdk)
        val before=ObservedJavaCompileSnapshot.capture(old.root,old.sdk,old.compiler,old.recheckAuthorizedLaunch)
        val after=ObservedJavaCompileSnapshot.capture(target.root,target.sdk,target.compiler,target.recheckAuthorizedLaunch)
        require(before.units.keys==after.units.keys &&
            before.units.filterKeys {it!=relativePath}==after.units.filterKeys {it!=relativePath}) {
            "Only one observed source postimage may differ"
        }
        val input=before.units.getValue(relativePath)
        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(input))
        val parser=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val unit=parser.parse(input).also {require(it.isSuccessful)}.result.orElseThrow()
        require(unit.findAll(StringLiteralExpr::class.java).none {
            it.asString() in setOf("newResult","EnumActionResult","net.minecraft.util.EnumActionResult","ActionResultType")
        })
        val edits=requireNotNull(ActionResultFactoryTokenPlan.forDirectReturns(unit,{true},{true})) {
            "Unproved ActionResult source shape"
        }
        val postimage=EntityPositionTokenEdits.apply(input,emptyList(),
            edits.edits.map {Forge1122NativePlayerPositionAlias.Rename(it.range,it.old,it.replacement)})
        require(after.units.getValue(relativePath)==postimage) {
            "Current target JavaCompile source was not the exact planned postimage"
        }
        val affected=setOf(relativePath)
        val scopedBefore=ActionResultJavacPair.checkObservedGraph(before.classpath,before.units,affected,true)
        val scopedAfter=ActionResultJavacPair.checkObservedGraph(after.classpath,after.units,affected,false)
        require(scopedBefore==scopedAfter && scopedBefore.getValue(relativePath).size==edits.calls) {
            "Native generic return, enum or operand binding differs across actual compiler plans"
        }
        for ((phase,snapshot) in listOf(old to before,target to after)) {
            phase.recheckAuthorizedLaunch()
            require(snapshot.digests.all {(file,digest)->ObservedJavaCompileSnapshot.hash(file)==digest}) {
                "Actual compiler input changed after attribution"
            }
        }
        return Candidate(old.compiler.link.module,old.compiler.link.sourceSet,relativePath,
            ObservedJavaCompileSnapshot.sha(input.toByteArray(Charsets.UTF_8)),postimage,edits.calls)
    }
}
