package com.modporter.rules.forge1122to1165

import com.modporter.platforms.Gradle214NativeProjectArchiveObserver
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.VerifiedCompilerPlan
import com.modporter.platforms.ObservedGradleModuleSelection.Archive
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Path

/** Read-only link between actual caller/producer compiles. Not a CLI stage or receipt input. */
internal object ObservedSnowLinkedSelectorPlan {
    data class Phase(val caller:VerifiedCompilerPlan,val producer:VerifiedCompilerPlan,
        val archive:Archive,val sdk:Path)
    data class Candidate(val relativeSource:String,val originalSha256:String,val postimage:String,
        val witnessedSelectorClassSha256:String,val editedSites:Int)

    private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
    private const val GUAVA_SHA="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"

    fun analyzeTrusted(old:Phase,target:Phase,relativeSource:String,selectorOwner:String,selectorMethod:String):Candidate {
        require(old.caller.coordinate==PlatformCoordinate("forge","1.12.2") &&
            target.caller.coordinate==PlatformCoordinate("forge","1.16.5") && old.caller.root!=target.caller.root &&
            old.caller.inputs.link.module==target.caller.inputs.link.module &&
            old.producer.inputs.link.module==target.producer.inputs.link.module)
        require(Forge1122StatePropertiesPass.verifyAbi(old.sdk.toString())==old.sdk &&
            ObservedJavaCompileSnapshot.hash(target.sdk)==TARGET_SHA)
        val rel=Path.of(relativeSource)
        require(!rel.isAbsolute && rel.normalize()==rel && !rel.startsWith("..") && relativeSource.endsWith(".java"))
        val oldClass=Gradle214NativeProjectArchiveObserver.verifyCompiledLinkedClass(old.caller,old.producer,old.archive,selectorOwner)
        val newClass=Gradle214NativeProjectArchiveObserver.verifyCompiledLinkedClass(target.caller,target.producer,target.archive,selectorOwner)
        val bytes=oldClass.readCurrent()
        require(bytes.contentEquals(newClass.readCurrent())) {"Selected producer class changed across the two native compiler runs"}

        fun snap(plan:VerifiedCompilerPlan,sdk:Path?)=
            ObservedJavaCompileSnapshot.capture(plan.root,sdk,plan.inputs,plan::verifyCurrent)
        fun producerSnapshot(phase:Phase):ObservedJavaCompileSnapshot.PhaseInput {
            val external=phase.producer.inputs.classpath.approvedExternalSha256
            require(external.values.count {it==GUAVA_SHA}==1) {"Native selector body requires the verified Guava API"}
            return snap(phase.producer,phase.sdk.takeIf {it in external})
        }
        val p=producerSnapshot(old)
        val q=producerSnapshot(target)
        require(p.units==q.units) {"Producer source census changed across the native compiler plans"}
        val before=snap(old.caller,old.sdk)
        val after=snap(target.caller,target.sdk)
        require(before.units.keys==after.units.keys &&
            before.units.filterKeys {it!=relativeSource}==after.units.filterKeys {it!=relativeSource}) {
            "Only the selected caller source postimage may change"
        }

        val selectorOld=ObservedCollectionSelector.certifyProducer(p.classpath,p.units,selectorOwner,selectorMethod,bytes)
        val selectorNew=ObservedCollectionSelector.certifyProducer(q.classpath,q.units,selectorOwner,selectorMethod,bytes)
        val input=before.units.getValue(relativeSource)
        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(input))
        val proof=SnowStateJavacPair.inspectLinked(before.classpath,before.units,relativeSource,true,selectorOld)
        require(proof.edits().isNotEmpty())
        var last=input.length
        val rewritten=StringBuilder(input)
        for (edit in proof.edits().sortedByDescending {it.start()}) {
            require(edit.end()<=last && input.substring(edit.start(),edit.end())==edit.expected())
            rewritten.replace(edit.start(),edit.end(),edit.replacement())
            last=edit.start()
        }
        val planned=rewritten.toString()
        require(after.units.getValue(relativeSource)==planned) {"Fresh target compiler did not consume the exact caller postimage"}
        val verified=SnowStateJavacPair.inspectLinked(after.classpath,after.units,relativeSource,false,selectorNew)
        require(proof.unchangedCalls()==verified.unchangedCalls() && proof.nativeSites()==verified.nativeSites()) {
            "Caller selector or surrounding bindings changed under the verified native compiler plan"
        }
        for (state in listOf(p,q,before,after)) {
            require(state.digests.all { (file,digest) -> ObservedJavaCompileSnapshot.hash(file)==digest }) {
                "Native compiler inputs changed after attribution"
            }
        }
        require(bytes.contentEquals(oldClass.readCurrent()) && bytes.contentEquals(newClass.readCurrent()))
        return Candidate(relativeSource,ObservedJavaCompileSnapshot.sha(input.toByteArray(Charsets.UTF_8)),
            planned,oldClass.classSha256,proof.edits().size)
    }
}
