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

/** Preserve late random-tick flag updates in closed direct Block subclasses. */
internal class Forge1122NativeLateRandomTickPass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val soundSetting:String?=null,
    private val frictionSetting:String?=null,
):ProjectScopedPass {
    override val name="Forge 1.12.2 closed native late random tick"
    override val order=83
    override val registeredRuleIds=buildSet {
        if(targetSetting!=null)add(RULE)
        if(soundSetting!=null)add(SOUND_RULE)
        if(frictionSetting!=null)add(FRICTION_RULE)
    }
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
            fun pins(target:String,sound:Boolean)=cache.getOrPut(target to sound) { runCatching {
                Pins(Path.of(requireNotNull(sourceSetting)),
                    Path.of(target),PinnedSourceRoots.read(availableRoots))
                    .also { verify(it,root,sound) }
            }}
            val files=Files.walk(root).use{xs->xs.filter{Files.isRegularFile(it,NOFOLLOW_LINKS)&&
                it.fileName.toString().endsWith(".java")}.sorted().toList()}
            for(file in files) {
                require(file.toRealPath()==file)
                val bytes=Files.readAllBytes(file)
                val source=bytes.decodeToString(throwOnInvalidSequence=true)
                val tick=targetSetting!=null&&candidate(source,"setTickRandomly")
                val sound=soundSetting!=null&&candidate(source,"setSoundType")
                val friction=frictionSetting!=null&&"Block" in source&&FRICTION_TOKENS.containsMatchIn(source)
                if(!tick&&!sound&&!friction)continue
                val ruleIds=buildList { if(tick)add(RULE);if(sound)add(SOUND_RULE);if(friction)add(FRICTION_RULE) }
                val matched=ruleIds.map { matches.match(it,file,1) }
                val checked=runCatching {
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped late block source is held"}
                    val targets=listOfNotNull(targetSetting?.takeIf{tick},soundSetting?.takeIf{sound},frictionSetting?.takeIf{friction})
                    val p=pins(targets.first(),sound).getOrThrow()
                    targets.drop(1).forEach { target ->
                        require(p==pins(target,sound).getOrThrow()) { "Paired late block options must bind the same canonical target" }
                    }
                    if(friction) requireFrictionClosure(root,file,p)
                    val plan=NativeLateRandomTickJavacPair.inspect(p.old,file.fileName.toString(),source,true,tick,sound,friction)
                    val edits=plan.edits().sortedByDescending{it.start()}
                    require(edits.isNotEmpty())
                    var ceiling=source.length
                    val staged=StringBuilder(source)
                    for(e in edits) {
                        require(e.end()<=ceiling && source.substring(e.start(),e.end())==e.before())
                        staged.replace(e.start(),e.end(),e.after())
                        ceiling=e.start()
                    }
                    val after=staged.toString()
                    val bound=NativeLateRandomTickJavacPair.inspect(p.target,file.fileName.toString(),after,false,tick,sound,friction)
                    require(plan.sites()==bound.sites() && plan.normal()==bound.normal()) {
                        "Target random tick operations or surrounding symbols differ"
                    }
                    if(write) {
                        verify(p,root,sound)
                        if(friction)requireFrictionClosure(root,file,p)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated native random tick source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-native-late-random-tick-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated native random tick source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.forEach { it.accept() }
                    ruleIds.forEach { rule ->
                        changes+=Change(file,1,when(rule){RULE->"Closed native late random tick";SOUND_RULE->"Closed native late block sound";else->"Closed late block friction"},
                            "Legacy self setter on stock Block",
                            "Native state dispatch preserving original mutation order",Confidence.HIGH,rule)
                    }
                } else matched.forEach { it.refuse(checked.exceptionOrNull()?.message ?: "Closed late block proof failed") }
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    /** Deny sibling use of the removed public Block field or setter rather than claiming external ownership. */
    private fun requireFrictionClosure(root:Path,file:Path,p:Pins) {
        (listOf(root)+p.dependencies.map{it.root}).forEach { sourceRoot ->
            Files.walk(sourceRoot).use { paths -> paths.forEach { sibling ->
                require(!Files.isSymbolicLink(sibling)) { "Unproved symbolic path in friction source scope" }
                if(sibling!=file&&Files.isRegularFile(sibling,NOFOLLOW_LINKS)&&sibling.fileName.toString().endsWith(".java")) {
                    val diff=Files.readString(sibling)
                    require(!FRICTION_TOKENS.containsMatchIn(diff)&&!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(diff)) {
                        "Friction public field may be used in an additional source unit"
                    }
                }
            }}
        }
    }

    private fun verify(p:Pins,root:Path,sound:Boolean) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        val owners=mapOf("net.minecraft.block" to setOf("Block","AbstractBlock","BlockState") + if(sound)setOf("SoundType") else emptySet(),
            "net.minecraft.block.material" to setOf("Material"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected native random tick ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-late-random-tick"
        const val TARGET_ENV="MODPORTER_FORGE1122_LATE_RANDOM_TICK_TARGET_ABI"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        const val FRICTION_RULE="forge1122-1165.native-late-block-friction"
        const val FRICTION_TARGET_ENV="MODPORTER_FORGE1122_LATE_BLOCK_FRICTION_TARGET_ABI"
        private val FRICTION_TOKENS=Regex("""\b(?:slipperiness|setDefaultSlipperiness|getSlipperiness)\b""")
        const val SOUND_RULE="forge1122-1165.native-late-block-sound"
        const val SOUND_TARGET_ENV="MODPORTER_FORGE1122_LATE_BLOCK_SOUND_TARGET_ABI"
        private fun candidate(raw:String,call:String) =
            "Block" in raw && Regex("""\b${call}\b""").containsMatchIn(raw)
    }
}
