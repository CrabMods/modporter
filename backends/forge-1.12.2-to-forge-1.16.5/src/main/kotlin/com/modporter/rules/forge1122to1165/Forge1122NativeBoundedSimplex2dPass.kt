package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/** Closed finite 2-D simplex, routed to an explicitly declared exact compatibility runtime. */
internal class Forge1122NativeBoundedSimplex2dPass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val runtimeSetting:String?=System.getenv(RUNTIME_ENV),
):ProjectScopedPass {
    override val name="Forge 1.12.2 bounded finite legacy 2-D simplex"
    override val order=90
    override val registeredRuleIds=if(targetSetting!=null)setOf(RULE)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val dependencies:List<PinnedSourceRoots>,
        val runtime:Path,val intent:CartesianSharedRuntimeIntent.Intent)

    private fun run(project:Path,write:Boolean):PassResult {
        if(targetSetting==null)return PassResult(name,emptyList())
        val changes=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        val matches=RuleExecution()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val pins=lazy { runCatching {
                val runtime=Path.of(requireNotNull(runtimeSetting))
                Pins(Path.of(requireNotNull(sourceSetting)),Path.of(targetSetting),PinnedSourceRoots.read(availableRoots),
                    runtime,CartesianSharedRuntimeIntent.inspectExternal(project.toRealPath(),runtime,RUNTIME_ENV,RUNTIME_MOD,"1.0.0"))
                    .also { verify(it,root) }
            }}
            val files=Files.walk(root).use{xs->xs.filter{Files.isRegularFile(it,NOFOLLOW_LINKS)&&
                it.fileName.toString().endsWith(".java")}.sorted().toList()}
            for(file in files) {
                require(file.toRealPath()==file)
                val bytes=Files.readAllBytes(file)
                val source=bytes.decodeToString(throwOnInvalidSequence=true)
                if(!candidate(source))continue
                val matched=matches.match(RULE,file,1)
                val checked=runCatching {
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped legacy simplex source is held"}
                    val p=pins.value.getOrThrow()
                    val plan=NativeBoundedSimplex2dJavacPair.inspect(listOf(p.old),file.fileName.toString(),source,true)
                    val edits=plan.edits().sortedByDescending{it.start()}
                    require(edits.isNotEmpty())
                    var ceiling=source.length
                    val staged=StringBuilder(source)
                    for(e in edits) {
                        require(e.end()<=ceiling && source.substring(e.start(),e.end())==e.expected())
                        staged.replace(e.start(),e.end(),e.replacement())
                        ceiling=e.start()
                    }
                    val after=staged.toString()
                    val bound=NativeBoundedSimplex2dJavacPair.inspect(listOf(p.target,p.runtime),file.fileName.toString(),after,false)
                    require(plan.sites()==bound.sites() && plan.surrounding()==bound.surrounding()) {
                        "Target bounded simplex operations or surrounding call bindings differ"
                    }
                    if(write) {
                        verify(p,root)
                        fun unchanged()=p.intent.unchanged()&&file.toRealPath()==file&&Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated bounded simplex source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-simplex2d-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated bounded simplex source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.accept()
                    changes+=Change(file,1,"Closed bounded legacy simplex",
                        "Legacy NoiseGeneratorSimplex.getValue(DD)",
                        "Externally declared exact LegacySimplex2D",Confidence.HIGH,RULE)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed bounded simplex proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        pin(p.runtime,RUNTIME_SHA)
        require(p.intent.unchanged()){"Shared simplex deployment intent changed"}
        val owners=mapOf("net.minecraft.world.gen" to setOf("NoiseGeneratorSimplex"),
            "com.modporter.compat.forge1122.noise" to setOf("LegacySimplex2D"))
        Forge1122NativeOwnerSourceGuard.check(root,owners)
        p.dependencies.forEach{it.verify();Forge1122NativeOwnerSourceGuard.check(it.root,owners)}
    }

    private fun pin(path:Path,wanted:String) {
        require(path.isAbsolute && Files.isRegularFile(path,NOFOLLOW_LINKS) && path.toRealPath()==path)
        val h=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use{ stream->
            val b=ByteArray(65536)
            while(true){val n=stream.read(b);if(n<0)break;if(n>0)h.update(b,0,n)}
        }
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected bounded simplex ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    private fun candidate(raw:String)="NoiseGeneratorSimplex" in raw && "getValue" in raw

    companion object {
        const val RULE="forge1122-1165.native-bounded-simplex2d"
        const val TARGET_ENV="MODPORTER_FORGE1122_BOUNDED_SIMPLEX2D_TARGET_ABI"
        const val RUNTIME_ENV="MODPORTER_FORGE1122_BOUNDED_SIMPLEX2D_RUNTIME_ABI"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        private const val RUNTIME_MOD="modporter_legacy1122_simplex2d"
        private const val RUNTIME_SHA="b3a53dcbf6069045b7f6ae4d14117211c49d4021be236da8df597c6c335c220e"
    }
}
