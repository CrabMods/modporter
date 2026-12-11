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

/** Keep the legacy nullable native axis parsing and scalar semantics. */
internal class Forge1122NativeAxisNamePass(
    private val sourceSetting:String?=System.getenv(SOURCE_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val guavaSetting:String?=System.getenv(GUAVA_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
):ProjectScopedPass {
    override val name="Forge 1.12.2 closed null-preserving native axis name"
    override val order=95
    override val registeredRuleIds=if(targetSetting!=null)setOf(RULE)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val guava:Path,val dependencies:List<PinnedSourceRoots>)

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
                    Path.of(targetSetting),Path.of(requireNotNull(guavaSetting)),PinnedSourceRoots.read(availableRoots))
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
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped null-preserving native axis name source is held"}
                    val p=pins.value.getOrThrow()
                    val plan=NativeAxisNameJavacPair.inspect(listOf(p.old,p.guava),file.fileName.toString(),source,true)
                    val edits=plan.edits().sortedByDescending{it.start()}

                    var ceiling=source.length
                    val staged=StringBuilder(source)
                    for(e in edits) {
                        require(e.end()<=ceiling && source.substring(e.start(),e.end())==e.expected())
                        staged.replace(e.start(),e.end(),e.replacement())
                        ceiling=e.start()
                    }
                    val after=staged.toString()
                    val bound=NativeAxisNameJavacPair.inspect(listOf(p.target,p.guava),file.fileName.toString(),after,false)
                    require(plan.sites()==bound.sites() && plan.surrounding()==bound.surrounding()) {
                        "Target null-preserving native axis name operations or surrounding call bindings differ"
                    }
                    if(write && edits.isNotEmpty()) {
                        verify(p,root)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated null-preserving native axis name source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-native-axis-name-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated null-preserving native axis name source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                    edits.isNotEmpty()
                }
                if(checked.isSuccess) {
                    matched.accept()
                    if(checked.getOrThrow()) changes+=Change(file,1,"Closed ordered null-preserving native axis name",
                        "EnumFacing.Axis.byName",
                        "null-preserving Direction.Axis.byName",Confidence.HIGH,RULE)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed null-preserving native axis name proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        pin(p.guava,GUAVA_SHA)
        val owners=mapOf("net.minecraft.util" to setOf("EnumFacing","Direction"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected null-preserving native axis name ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-axis-name"
        const val TARGET_ENV="MODPORTER_FORGE1122_AXIS_NAME_TARGET_ABI"
        const val SOURCE_ENV="MODPORTER_FORGE1122_AXIS_NAME_SOURCE_ABI"
        const val GUAVA_ENV="MODPORTER_FORGE1122_AXIS_NAME_GUAVA_ABI"
        private const val GUAVA_SHA="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"
        private const val SOURCE_SHA="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        private fun candidate(raw:String) =
            "Axis" in raw && "byName" in raw
    }
}
