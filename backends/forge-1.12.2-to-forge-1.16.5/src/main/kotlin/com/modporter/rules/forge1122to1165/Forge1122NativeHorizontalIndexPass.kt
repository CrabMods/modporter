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

/** Preserve the actual signed horizontal index lookup within closed switch and int consumers. */
internal class Forge1122NativeHorizontalIndexPass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val stableSetting:String?=System.getenv(STABLE_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
):ProjectScopedPass {
    override val name="Forge 1.12.2 closed native horizontal index"
    override val order=94
    override val registeredRuleIds=if(targetSetting!=null)setOf(RULE)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val stable:Path?,val dependencies:List<PinnedSourceRoots>)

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
                    Path.of(targetSetting),stableSetting?.let { Path.of(it) },PinnedSourceRoots.read(availableRoots))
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
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped native horizontal index source is held"}
                    val p=pins.value.getOrThrow()
                    val sourceLibraries=p.stable?.let { listOf(it,p.old) } ?: listOf(p.old)
                    val plan=NativeHorizontalIndexJavacPair.inspect(sourceLibraries,file.fileName.toString(),source,true,p.stable!=null)
                    require(plan.edits().isNotEmpty())
                    var ceiling=source.length
                    val staged=StringBuilder(source)
                    for(e in plan.edits()) {
                        require(e.end() <= ceiling && source.substring(e.start(),e.end())==e.text())
                        staged.replace(e.start(),e.end(),e.to())
                        ceiling=e.start()
                    }
                    val after=staged.toString()
                    val target=NativeHorizontalIndexJavacPair.inspect(listOf(p.target),file.fileName.toString(),after,false,false)
                    require(plan.sites()==target.sites() && plan.otherBindings()==target.otherBindings()) {
                        "Target horizontal role, switch labels or surrounding call bindings changed"
                    }
                    if(write) {
                        verify(p,root)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated native horizontal index source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-native-horizontal-index-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated native horizontal index source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.accept()
                    changes+=Change(file,1,"Closed signed native horizontal lookup",
                        "EnumFacing horizontal index (I)",
                        "Direction.byHorizontalIndex(I)",Confidence.HIGH,RULE)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed native horizontal index proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        p.stable?.let { pin(it,STABLE_SHA) }
        val owners=mapOf("net.minecraft.util" to setOf("EnumFacing", "Direction"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected native horizontal index ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-horizontal-index"
        const val TARGET_ENV="MODPORTER_FORGE1122_HORIZONTAL_INDEX_TARGET_ABI"
        const val STABLE_ENV="MODPORTER_FORGE1122_HORIZONTAL_INDEX_STABLE39_CLASS"
        // Exact one-class official 1.9.0 SpecialSource remap: stable_39-1.12 func_176731_b(I).
        private const val STABLE_SHA="67024b63b44294a6933ffe1213591bfbb4f0e5412d2561a6a4e83d09398755b0"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        private fun candidate(raw:String) =
            "EnumFacing" in raw && (Regex("""\b(?:getHorizontal|byHorizontalIndex)\s*\(""").containsMatchIn(raw) ||
                Regex("""::\s*(?:getHorizontal|byHorizontalIndex)\b""").containsMatchIn(raw))
    }
}
