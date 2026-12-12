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

/** Preserve native homogeneous compound list reads, append, and alias behavior. */
internal class Forge1122NativeCompoundListPass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val holdWhenUnselected:Boolean=false,
    private val savedFrames: Forge1122ProjectResourcesPass? = null,
):ProjectScopedPass {
    override val name="Forge 1.12.2 native compound list"
    override val order=84
    override val registeredRuleIds=if (targetSetting!=null) setOf(RULE) else if (holdWhenUnselected) setOf(HOLD) else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val dependencies:List<PinnedSourceRoots>)

    private fun run(project:Path,write:Boolean):PassResult {
        if(targetSetting==null&&!holdWhenUnselected)return PassResult(name,emptyList())
        val changes=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        val matches=RuleExecution()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val pins=lazy { runCatching {
                Pins(Path.of(requireNotNull(sourceSetting)),
                    Path.of(requireNotNull(targetSetting)),PinnedSourceRoots.read(availableRoots))
                    .also { verify(it,root) }
            }}
            val files=Files.walk(root).use{xs->xs.filter{Files.isRegularFile(it,NOFOLLOW_LINKS)&&
                it.fileName.toString().endsWith(".java")}.sorted().toList()}
            // A reference to the same final transaction, not an environment switch.
            // Preview every participating source and both target projections once.
            // A failed preview, or a list in any other file, still hits this boundary.
            val preview by lazy { savedFrames?.analyze(project) }
            for(file in files) {
                require(file.toRealPath()==file)
                val bytes=Files.readAllBytes(file)
                val source=bytes.decodeToString(throwOnInvalidSequence=true)
                if(!candidate(source))continue
                if(targetSetting==null){
                    if (NativeCompoundListJavacPair.explicitLegacyBoundary(file.fileName.toString(), source)) {
                        val proof = preview
                        if (proof == null || !savedOwner(file, proof) || !Files.readAllBytes(file).contentEquals(bytes)) {
                            val reason = proof?.refusals?.firstOrNull()?.reason?.let { ": $it" }.orEmpty()
                            matches.match(HOLD, file, 1).refuse(
                                "Native compound/list transaction requires one selected typed profile; " +
                                    "a partial CompoundNBT rewrite would leave legacy list calls" + reason)
                        }
                    }
                    continue
                }
                val matched=matches.match(RULE,file,1)
                val checked=runCatching {
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped native compound list source is held"}
                    val p=pins.value.getOrThrow()
                    val plan=NativeCompoundListJavacPair.inspect(listOf(p.old),file.fileName.toString(),source,true)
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
                    val bound=NativeCompoundListJavacPair.inspect(listOf(p.target),file.fileName.toString(),after,false)
                    require(plan.sites()==bound.sites() && plan.surrounding()==bound.surrounding()) {
                        "Target native compound list operations or surrounding call bindings differ"
                    }
                    if(write) {
                        verify(p,root)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated native compound list source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-native-compound-list-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated native compound list source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.accept()
                    changes+=Change(file,1,"Closed ordered native compound list",
                        "NBTTagList and NBTTagCompound",
                        "ListNBT and CompoundNBT",Confidence.HIGH,RULE)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed native compound list proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun savedOwner(file: Path, proof: PassResult): Boolean {
        if (proof.errors.isNotEmpty() || proof.refusals.isNotEmpty() || proof.skipped.isNotEmpty()) return false
        val edits = proof.changes.filter { it.file == file }
        if (edits.any { it.ruleId != Forge1122StableProducerPass.INTEGRAL || it.confidence != Confidence.HIGH }) return false
        fun one(before: String, after: String) = edits.count { it.before == before && it.after == after } == 1
        return one("readFromNBT", "read") && one("writeToNBT", "write") &&
            one("net.minecraft.nbt.NBTTagList", "net.minecraft.nbt.ListNBT") &&
            one("net.minecraft.nbt.NBTTagCompound", "net.minecraft.nbt.CompoundNBT")
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        val owners=mapOf("net.minecraft.nbt" to setOf("NBTTagList","NBTTagCompound","ListNBT","CompoundNBT","NBTBase","INBT"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected native compound list ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-compound-list"
        private const val HOLD="forge1122-1165.native-compound-list-boundary"
        const val TARGET_ENV="MODPORTER_FORGE1122_COMPOUND_LIST_TARGET_ABI"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        private fun candidate(raw:String) = "NBTTagList" in raw &&
            Regex("""\bgetCompoundTagAt\b""").containsMatchIn(raw) &&
            Regex("""\bnew\s+(?:net\.minecraft\.nbt\.)?NBTTagList\s*\(""").containsMatchIn(raw)
    }
}
