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

/** Move a closed registry subscriber and its ObjectHolder slots as a single transaction. */
internal class Forge1122NativeEventInjectedRegistryPass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val eventBusSetting:String?=System.getenv(Forge1122NativeEventAnnotationPass.EVENTBUS_ABI_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val companionSetting:String?=System.getenv(NativeRegistryCompanionProjection.ENV),
):ProjectScopedPass {
    override val name="Forge 1.12.2 native joined registry and ObjectHolder"
    override val order=83
    override val registeredRuleIds=if(targetSetting!=null)setOf(RULE)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Span(val start:Int,val end:Int,val expected:String,val replacement:String)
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
                if(!owns(source)||!legacyNativeSpelling(source))continue
                val matched=matches.match(RULE,file,1)
                val checked=runCatching {
                    require(!opaqueTokens(source)) {"Escaped native joined registry and ObjectHolder source is held"}
                    val p=pins.value.getOrThrow()
                    NativeRegistryCompanionProjection.open(companionSetting,project.toRealPath(),root,file,source).use { support ->
                        val legacyRegistry=NativeRegistrationBusJavacPair.inspect(support.classpath(listOf(p.old)),file.fileName.toString(),source,true,true,support.scope)
                        val legacyHolder=NativeObjectHolderJavacPair.inspect(support.classpath(listOf(p.old)),file.fileName.toString(),source,true,true,support.scope)
                        require(linked(legacyRegistry,legacyHolder)){"Native holder and registry subscriber do not share one exact owner"}
                        require(p.dependencies.isEmpty()){"External subscriber references have not been closed"}
                        val shared=legacyRegistry.owner()==legacyHolder.holder()
                        val ref=Regex("(?<![\\w$])"+Regex.escape(legacyRegistry.subscriber())+"(?![\\w$])")
                        val readable=legacyHolder.slots().map{it.field()}.toSet()
                        val slotRead=Regex("^\\s*\\.\\s*([A-Za-z_$][A-Za-z0-9_$]*)")
                        fun closedReferences()=Files.walk(root).use { siblings ->
                            siblings.filter { it!=file && it.fileName.toString().endsWith(".java") }
                                .noneMatch {
                                    require(Files.isRegularFile(it,NOFOLLOW_LINKS) && it.toRealPath()==it)
                                    val sibling=Files.readString(it)
                                    opaqueTokens(sibling) || ref.findAll(sibling).any { use ->
                                        !shared || slotRead.find(sibling.substring(use.range.last+1))?.groupValues?.get(1) !in readable
                                    }
                                }
                        }
                        require(closedReferences()) {"Other source may register or consume the subscriber outside proven holder fields"}
                        val edits=(legacyRegistry.edits().map{Span(it.start(),it.end(),it.expected(),it.replacement())}+
                            legacyHolder.edits().map{Span(it.start(),it.end(),it.expected(),it.replacement())}).sortedByDescending{it.start}
                        require(edits.isNotEmpty())
                        var ceiling=source.length
                        val staged=StringBuilder(source)
                        for(e in edits) {
                            require(e.end<=ceiling && source.substring(e.start,e.end)==e.expected)
                            staged.replace(e.start,e.end,e.replacement)
                            ceiling=e.start
                        }
                        val after=staged.toString()
                        val targetClasspath=support.classpath(listOf(p.target,p.eventBus))
                        val targetRegistry=NativeRegistrationBusJavacPair.inspect(targetClasspath,file.fileName.toString(),after,false,true,support.scope)
                        val targetHolder=NativeObjectHolderJavacPair.inspect(targetClasspath,file.fileName.toString(),after,false,true,support.scope)
                        require(linked(targetRegistry,targetHolder)&&legacyRegistry.owner()==targetRegistry.owner()&&
                            legacyRegistry.roleMethods()==targetRegistry.roleMethods()&&legacyRegistry.modId()==targetRegistry.modId()&&
                            legacyHolder.holder()==targetHolder.holder()&&legacyHolder.slots()==targetHolder.slots()) {
                            "Target joined registry role, named injected slots or native owner changed"
                        }
                        if(write) {
                            verify(p,root)
                            support.verifyUnchanged()
                            fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                            require(unchanged()){"Original validated native joined registry and ObjectHolder source changed"}
                            val temporary=Files.createTempFile(file.parent,".modporter-native-event-injected-registry-",".stage")
                            try {
                                Files.writeString(temporary,after)
                                Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                                require(unchanged()){"Original validated native joined registry and ObjectHolder source changed before install"}
                                require(closedReferences()) {"Subscriber references changed before install"}
                                support.verifyUnchanged()
                                Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                            } finally {Files.deleteIfExists(temporary)}
                        }
                    }
                }
                if(checked.isSuccess) {
                    matched.accept()
                    changes+=Change(file,1,"Closed native joined registry and ObjectHolder",
                        "old native registry and ObjectHolder ABI",
                        "explicit mod bus and unchanged ObjectHolder identities",Confidence.HIGH,RULE)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed native joined registry and ObjectHolder proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        pin(p.eventBus,EVENTBUS_SHA)
        val owners=mapOf("net.minecraft.block" to setOf("Block"),"net.minecraft.item" to setOf("Item"),
            "net.minecraftforge.fml.common" to setOf("Mod"),"net.minecraftforge.event" to setOf("RegistryEvent"),
            "net.minecraftforge.fml.common.eventhandler" to setOf("SubscribeEvent"),"net.minecraftforge.eventbus.api" to setOf("SubscribeEvent"),
            "net.minecraftforge.fml.common.registry" to setOf("GameRegistry"),"net.minecraftforge.registries" to setOf("ObjectHolder"),
            "net.minecraft.util" to setOf("SoundEvent"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected native joined registry and ObjectHolder ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-event-injected-registry"
        const val TARGET_ENV="MODPORTER_FORGE1122_EVENT_INJECTED_REGISTRY_TARGET_ABI"
        private const val EVENTBUS_SHA="8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        private fun opaqueTokens(raw:String)=Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw) ||
            raw.any { Character.isIdentifierIgnorable(it) }
        internal fun owns(raw:String) =
            "ObjectHolder" in raw && "EventBusSubscriber" in raw && "SubscribeEvent" in raw &&
                ("RegistryEvent" in raw || ".Register" in raw)
        private fun legacyNativeSpelling(raw:String)=
            "GameRegistry.ObjectHolder" in raw || "net.minecraftforge.fml.common.eventhandler" in raw
        private fun linked(registry:NativeRegistrationBusJavacPair.Proof,holder:NativeObjectHolderJavacPair.Proof)=
            registry.modId()==holder.namespace()&&(registry.owner()==holder.holder()||
                registry.owner()==holder.holder()+"."+registry.subscriber())
    }
}
