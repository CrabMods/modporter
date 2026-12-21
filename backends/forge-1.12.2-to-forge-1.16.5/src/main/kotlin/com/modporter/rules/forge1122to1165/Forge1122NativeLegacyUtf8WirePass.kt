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

/** Exact old two-byte-length UTF-8 methods routed to a pinned, separately installed compatibility runtime. */
internal class Forge1122NativeLegacyUtf8WirePass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val runtimeSetting:String?=System.getenv(RUNTIME_ENV),
    private val oldNettySetting:String?=System.getenv(OLD_NETTY_ENV),
    private val targetNettySetting:String?=System.getenv(TARGET_NETTY_ENV),
    private val version:String=System.getenv("MODPORTER_FORGE1122_WIRE_RUNTIME_VERSION") ?: "1.0.0",
):ProjectScopedPass {
    private val varShorts=version=="1.2.0"
    private val varInts=version=="1.1.0"||varShorts
    private val rule=when {
        varShorts -> "forge1122-1165.native-legacy-varshort-bytebuf-wire"
        varInts -> "forge1122-1165.native-legacy-capped-bytebuf-wire"
        else -> RULE
    }
    override val name="Forge 1.12.2 closed legacy UTF-8 ByteBuf wire"
    override val order=105
    override val registeredRuleIds=if(targetSetting!=null)setOf(rule)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val dependencies:List<PinnedSourceRoots>,
        val runtime:Path,val oldNetty:Path,val targetNetty:Path,val intent:CartesianSharedRuntimeIntent.Intent)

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
                    runtime,Path.of(requireNotNull(oldNettySetting)),Path.of(requireNotNull(targetNettySetting)),
                    CartesianSharedRuntimeIntent.inspectExternal(project.toRealPath(),runtime,RUNTIME_ENV,RUNTIME_MOD,version))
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
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped legacy UTF-8 ByteBuf wire source is held"}
                    val p=pins.value.getOrThrow()
                    val plan=NativeLegacyUtf8WireJavacPair.inspect(listOf(p.old,p.oldNetty),file.fileName.toString(),source,true,varInts,varShorts)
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
                    val bound=NativeLegacyUtf8WireJavacPair.inspect(listOf(p.target,p.runtime,p.targetNetty),file.fileName.toString(),after,false,varInts,varShorts)
                    require(plan.sites()==bound.sites() && plan.surrounding()==bound.surrounding()) {
                        "Target legacy UTF-8 ByteBuf wire operations or surrounding call bindings differ"
                    }
                    if(write) {
                        verify(p,root)
                        fun unchanged()=p.intent.unchanged()&&file.toRealPath()==file&&Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated legacy UTF-8 ByteBuf wire source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-legacy-utf8-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated legacy UTF-8 ByteBuf wire source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.accept()
                    changes+=Change(file,1,"Closed ordered legacy UTF-8 ByteBuf wire",
                        "Forge ByteBufUtils legacy UTF-8",
                        "Shared LegacyUtf8 $version",Confidence.HIGH,rule)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed legacy UTF-8 ByteBuf wire proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        pin(p.runtime,when(version) {
            "1.0.0" -> RUNTIME_SHA
            "1.1.0" -> "a78a34164d9122dcb4539279060131a917ba75a3a2051e9482d666f7a424379f"
            "1.2.0" -> "be805d08c89783837d82cac704a35107bdbd8bc424eab11ee1e46bb80f175546"
            else -> error("Unsupported external legacy wire runtime version")
        })
        pin(p.oldNetty,OLD_NETTY_SHA)
        pin(p.targetNetty,TARGET_NETTY_SHA)
        require(p.intent.unchanged()){"Shared wire deployment intent changed"}
        val owners=mapOf("net.minecraftforge.fml.common.network" to setOf("ByteBufUtils"),
            "com.modporter.compat.forge1122.wire" to setOf("LegacyUtf8"),"io.netty.buffer" to setOf("ByteBuf"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected legacy UTF-8 ByteBuf wire ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    private fun candidate(raw:String)=NativeLegacyUtf8WireJavacPair.OLD in raw &&
        ("readUTF8String" in raw || "writeUTF8String" in raw ||
        (version!="1.0.0" && ("readVarInt" in raw || "writeVarInt" in raw)) ||
        (varShorts && ("readVarShort" in raw || "writeVarShort" in raw)))

    companion object {
        const val RULE="forge1122-1165.native-legacy-utf8-wire"
        const val TARGET_ENV="MODPORTER_FORGE1122_LEGACY_UTF8_WIRE_TARGET_ABI"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        const val RUNTIME_ENV="MODPORTER_FORGE1122_LEGACY_UTF8_SHARED_ABI"
        const val OLD_NETTY_ENV="MODPORTER_FORGE1122_LEGACY_UTF8_OLD_NETTY_ABI"
        const val TARGET_NETTY_ENV="MODPORTER_FORGE1122_LEGACY_UTF8_TARGET_NETTY_ABI"
        private const val RUNTIME_MOD="modporter_legacy1122_wire"
        private const val RUNTIME_SHA="4cdd96e221bb6d499998808e70c5f52dbad394e47988b2a29b109642c8cdf1a5"
        private const val OLD_NETTY_SHA="fd5ad66cdd0a496d281b26c699f4511da7c3f95083659ebb7bae22dab876581a"
        private const val TARGET_NETTY_SHA="58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6"


    }
}
