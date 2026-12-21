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

/** Two-sided native ServerTickEvent phase migration of a closed private consumer graph; not public subscription transport. */
internal class Forge1122NativeServerTickPhasePass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val eventBusSetting:String?=System.getenv(EVENTBUS_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val variant:NativeServerTickPhaseJavacPair.Variant=NativeServerTickPhaseJavacPair.Variant.SERVER,
):ProjectScopedPass {
    private val render=variant==NativeServerTickPhaseJavacPair.Variant.RENDER
    override val name=if(render)"Forge 1.12.2 closed render tick delta" else "Forge 1.12.2 closed server tick phase"
    private val rule=if(render)RENDER_RULE else RULE
    override val order=97
    override val registeredRuleIds=if(targetSetting!=null)setOf(rule)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val eventBus:Path,val dependencies:List<PinnedSourceRoots>)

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
                Pins(Path.of(requireNotNull(sourceSetting)),
                    Path.of(targetSetting),Path.of(requireNotNull(eventBusSetting)),PinnedSourceRoots.read(availableRoots))
                    .also { verify(it,root) }
            }}
            val files=Files.walk(root).use{xs->xs.filter{Files.isRegularFile(it,NOFOLLOW_LINKS)&&
                it.fileName.toString().endsWith(".java")}.sorted().toList()}
            for(file in files) {
                require(file.toRealPath()==file)
                val bytes=Files.readAllBytes(file)
                val source=bytes.decodeToString(throwOnInvalidSequence=true)
                if(!candidate(source))continue
                val matched=matches.match(rule,file,1)
                val checked=runCatching {
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped server tick phase source is held"}
                    val p=pins.value.getOrThrow()
                    val plan=NativeServerTickPhaseJavacPair.inspect(listOf(p.old),file.fileName.toString(),source,true,variant)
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
                    val bound=NativeServerTickPhaseJavacPair.inspect(listOf(p.target,p.eventBus),file.fileName.toString(),after,false,variant)
                    require(plan.operations()==bound.operations() && plan.surrounding()==bound.surrounding()) {
                        "Target server tick phase operations or surrounding call bindings differ"
                    }
                    if(write) {
                        verify(p,root)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated server tick phase source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-server-tick-phase-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated server tick phase source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.accept()
                    changes+=Change(file,1,if(render)"Private RenderTickEvent primitive delta" else "Closed ordered server tick phase",
                        if(render)"Private RenderTickEvent 1.12.2" else "Private ServerTickEvent profile 1.12.2",
                        if(render)"Private RenderTickEvent 1.16.5" else "Private ServerTickEvent profile 1.16.5",Confidence.HIGH,rule)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed server tick phase proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        require(Forge1122StatePropertiesPass.verifyAbi(p.old.toString())==p.old)
        JarFile(p.old.toFile()).use { require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null) }
        pin(p.target,TARGET_SHA)
        pin(p.eventBus,EVENTBUS_SHA)
        val owners=mapOf("net.minecraftforge.fml.common.gameevent" to setOf("TickEvent"),
            "net.minecraftforge.event" to setOf("TickEvent"),"net.minecraftforge.eventbus.api" to setOf("Event"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected server tick phase ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    private fun candidate(raw:String):Boolean =
        NativeServerTickPhaseJavacPair.OLD in raw &&
            if(render)"RenderTickEvent" in raw && "renderTickTime" in raw else "ServerTickEvent" in raw

    companion object {
        const val RULE="forge1122-1165.native-closed-server-tick-phase"
        const val TARGET_ENV="MODPORTER_FORGE1122_SERVER_TICK_PHASE_TARGET_ABI"
        const val EVENTBUS_ENV="MODPORTER_FORGE1122_SERVER_TICK_PHASE_EVENTBUS_ABI"
        private const val TARGET_SHA="e30870c45e9b14e46cd38b4e1c2c0898d1079a4cb4a08046881fd946458c49b9"
        private const val EVENTBUS_SHA="8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e"

        const val RENDER_RULE="forge1122-1165.native-closed-render-tick-delta"
        const val RENDER_TARGET_ENV="MODPORTER_FORGE1122_RENDER_TICK_DELTA_TARGET_ABI"
        const val RENDER_EVENTBUS_ENV="MODPORTER_FORGE1122_RENDER_TICK_DELTA_EVENTBUS_ABI"
    }
}
