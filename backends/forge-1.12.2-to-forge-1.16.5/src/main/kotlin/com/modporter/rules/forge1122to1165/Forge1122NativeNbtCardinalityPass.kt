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

/** Closed scalar compound cardinality and exact integral native storage. */
internal class Forge1122NativeNbtCardinalityPass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val integralSetting:String?=null,
):ProjectScopedPass {
    override val name=if(integralSetting==null)"Forge 1.12.2 closed native NBT cardinality" else "Forge 1.12.2 closed native scalar NBT storage"
    override val order=84
    override val registeredRuleIds=buildSet { if(targetSetting!=null)add(RULE); if(integralSetting!=null)add(INTEGRAL_RULE) }
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val dependencies:List<PinnedSourceRoots>)

    private fun run(project:Path,write:Boolean):PassResult {
        if(registeredRuleIds.isEmpty())return PassResult(name,emptyList())
        val changes=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        val matches=RuleExecution()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val cache=mutableMapOf<Pair<String,Boolean>,Result<Pins>>()
            fun pins(target:String,integral:Boolean)=cache.getOrPut(target to integral) { runCatching {
                Pins(Path.of(requireNotNull(sourceSetting)),
                    Path.of(target),PinnedSourceRoots.read(availableRoots))
                    .also { verify(it,root,integral) }
            }}
            val files=Files.walk(root).use{xs->xs.filter{Files.isRegularFile(it,NOFOLLOW_LINKS)&&
                it.fileName.toString().endsWith(".java")}.sorted().toList()}
            for(file in files) {
                require(file.toRealPath()==file)
                val bytes=Files.readAllBytes(file)
                val source=bytes.decodeToString(throwOnInvalidSequence=true)
                val count=targetSetting!=null&&candidate(source)
                val integral=integralSetting!=null&&"NBTTagCompound" in source&&INTEGRAL_TOKENS.containsMatchIn(source)
                if(!count&&!integral)continue
                val ids=buildList { if(count)add(RULE); if(integral)add(INTEGRAL_RULE) }
                val matched=ids.map { matches.match(it,file,1) }
                val checked=runCatching {
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped native NBT scalar source is held"}
                    val p=pins(requireNotNull(if(count)targetSetting else integralSetting),integral).getOrThrow()
                    if(count&&integral) require(p==pins(requireNotNull(integralSetting),true).getOrThrow()) {
                        "Paired scalar NBT gates require the same canonical ABI"
                    }
                    val plan=NativeNbtCardinalityJavacPair.inspect(listOf(p.old),file.fileName.toString(),source,true,count,integral)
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
                    val bound=NativeNbtCardinalityJavacPair.inspect(listOf(p.target),file.fileName.toString(),after,false,count,integral)
                    require(plan.sites()==bound.sites() && plan.surrounding()==bound.surrounding()) {
                        "Target native NBT cardinality operations or surrounding call bindings differ"
                    }
                    if(write) {
                        verify(p,root,integral)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated native NBT cardinality source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-native-nbt-cardinality-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated native NBT cardinality source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.forEach { it.accept() }
                    ids.forEach { rule ->
                        changes+=Change(file,1,if(rule==RULE)"Closed ordered native NBT cardinality" else "Closed native integral NBT storage",
                            "Owned stock scalar compound",
                            "Native scalar width and operation order retained",Confidence.HIGH,rule)
                    }
                } else matched.forEach { it.refuse(checked.exceptionOrNull()?.message ?: "Closed native NBT scalar proof failed") }
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path,integral:Boolean) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        val owners=mapOf("net.minecraft.nbt" to setOf("NBTTagCompound","CompoundNBT") + if(integral)setOf("CompressedStreamTools") else emptySet())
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected native NBT cardinality ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-nbt-cardinality"
        const val TARGET_ENV="MODPORTER_FORGE1122_NBT_CARDINALITY_TARGET_ABI"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        const val INTEGRAL_RULE="forge1122-1165.native-nbt-integral"
        const val INTEGRAL_TARGET_ENV="MODPORTER_FORGE1122_NBT_INTEGRAL_TARGET_ABI"
        private val INTEGRAL_TOKENS=Regex("""\b(?:setByte|getByte|setShort|getShort|setLong|getLong)\b""")
        private fun candidate(raw:String) =
            "NBTTagCompound" in raw && Regex("""\b(?:getSize|hasNoTags)\b""").containsMatchIn(raw)
    }
}
