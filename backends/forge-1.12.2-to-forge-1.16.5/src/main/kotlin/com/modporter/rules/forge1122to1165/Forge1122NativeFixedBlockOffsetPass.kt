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

/** Keep the the old fixed unit step when the new native direction shares a mutable vector. */
internal class Forge1122NativeFixedBlockOffsetPass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
):ProjectScopedPass {
    override val name="Forge 1.12.2 closed BlockPos fixed direction offset"
    override val order=95
    override val registeredRuleIds=if(targetSetting!=null)setOf(RULE)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val dependencies:List<PinnedSourceRoots>)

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
                    Path.of(targetSetting),PinnedSourceRoots.read(availableRoots))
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
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped BlockPos fixed direction offset source is held"}
                    val p=pins.value.getOrThrow()
                    val plan=NativeFixedBlockOffsetJavacPair.inspect(listOf(p.old),file.fileName.toString(),source,true)
                    val edits=plan.edits().sortedByDescending{it.start()}

                    var ceiling=source.length
                    val staged=StringBuilder(source)
                    for(e in edits) {
                        require(e.end()<=ceiling && source.substring(e.start(),e.end())==e.expected())
                        staged.replace(e.start(),e.end(),e.replacement())
                        ceiling=e.start()
                    }
                    val after=staged.toString()
                    val bound=NativeFixedBlockOffsetJavacPair.inspect(listOf(p.target),file.fileName.toString(),after,false)
                    require(plan.sites()==bound.sites() && plan.surrounding()==bound.surrounding()) {
                        "Target BlockPos fixed direction offset operations or surrounding call bindings differ"
                    }
                    if(write && edits.isNotEmpty()) {
                        verify(p,root)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated BlockPos fixed direction offset source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-native-fixed-block-offset-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated BlockPos fixed direction offset source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                    edits.isNotEmpty()
                }
                if(checked.isSuccess) {
                    matched.accept()
                    if(checked.getOrThrow()) changes+=Change(file,1,"Closed ordered BlockPos fixed direction offset",
                        "BlockPos.offset(EnumFacing)",
                        "fixed native BlockPos step",Confidence.HIGH,RULE)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed BlockPos fixed direction offset proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        val owners=mapOf("net.minecraft.util.math" to setOf("BlockPos", "Vec3i"),
            "net.minecraft.util" to setOf("EnumFacing", "Direction"),
            "net.minecraft.util.math.vector" to setOf("Vector3i"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected BlockPos fixed direction offset ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-fixed-block-offset"
        const val TARGET_ENV="MODPORTER_FORGE1122_FIXED_BLOCK_OFFSET_TARGET_ABI"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        private fun candidate(raw:String) =
            "EnumFacing" in raw && "BlockPos" in raw && "offset" in raw
    }
}
