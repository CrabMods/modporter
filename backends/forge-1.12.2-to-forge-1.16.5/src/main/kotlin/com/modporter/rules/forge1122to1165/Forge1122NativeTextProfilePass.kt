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

/** Preserve the old Authlib profile text UUID and recursive vanilla data shape in a fresh compound. */
internal class Forge1122NativeTextProfilePass(
    private val sourceSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val availableRoots:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val oldAuthSetting:String?=System.getenv(OLD_AUTH_ENV),
    private val targetAuthSetting:String?=System.getenv(TARGET_AUTH_ENV),
    private val guavaSetting:String?=System.getenv(GUAVA_ENV),
):ProjectScopedPass {
    override val name="Forge 1.12.2 closed legacy text GameProfile compound"
    override val order=84
    override val registeredRuleIds=if(targetSetting!=null)setOf(RULE)else emptySet()
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Pins(val old:Path,val target:Path,val dependencies:List<PinnedSourceRoots>,val oldAuth:Path,val targetAuth:Path,val guava:Path)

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
                    Path.of(targetSetting),PinnedSourceRoots.read(availableRoots),Path.of(requireNotNull(oldAuthSetting)),
                    Path.of(requireNotNull(targetAuthSetting)),Path.of(requireNotNull(guavaSetting)))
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
                    require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source)) {"Escaped legacy text GameProfile compound source is held"}
                    val p=pins.value.getOrThrow()
                    val plan=NativeTextProfileJavacPair.inspect(listOf(p.old,p.oldAuth,p.guava),file.fileName.toString(),source,true)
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
                    val bound=NativeTextProfileJavacPair.inspect(listOf(p.target,p.targetAuth,p.guava),file.fileName.toString(),after,false)
                    require(plan.sites()==bound.sites() && plan.surrounding()==bound.surrounding()) {
                        "Target legacy text GameProfile compound operations or surrounding call bindings differ"
                    }
                    if(write) {
                        verify(p,root)
                        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                        require(unchanged()){"Original validated legacy text GameProfile compound source changed"}
                        val temporary=Files.createTempFile(file.parent,".modporter-native-text-profile-",".stage")
                        try {
                            Files.writeString(temporary,after)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                            require(unchanged()){"Original validated legacy text GameProfile compound source changed before install"}
                            Files.move(temporary,file,ATOMIC_MOVE,REPLACE_EXISTING)
                        } finally {Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess) {
                    matched.accept()
                    changes+=Change(file,1,"Closed ordered legacy text GameProfile compound",
                        "NBTUtil.writeGameProfile and readGameProfileFromNBT",
                        "Stock legacy text GameProfile codec",Confidence.HIGH,RULE)
                } else matched.refuse(checked.exceptionOrNull()?.message ?: "Closed legacy text GameProfile compound proof failed")
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun verify(p:Pins,root:Path) {
        pin(p.old,SOURCE_SHA)
        pin(p.target,TARGET_SHA)
        pin(p.oldAuth,OLD_AUTH_SHA)
        pin(p.targetAuth,TARGET_AUTH_SHA)
        pin(p.guava,GUAVA_SHA)
        val owners=mapOf("net.minecraft.nbt" to setOf("NBTUtil", "NBTTagCompound", "CompoundNBT", "ListNBT", "NBTTagList"),
                         "net.minecraft.util" to setOf("StringUtils"), "com.mojang.authlib" to setOf("GameProfile"),
                         "com.mojang.authlib.properties" to setOf("Property","PropertyMap"),
                         "com.google.common.collect" to setOf("ForwardingMultimap"))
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
        require(HexFormat.of().formatHex(h.digest())==wanted) {"Unexpected legacy text GameProfile compound ABI bytes"}
        JarFile(path.toFile()).use {require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-text-profile"
        const val TARGET_ENV="MODPORTER_FORGE1122_TEXT_PROFILE_TARGET_ABI"
        const val OLD_AUTH_ENV="MODPORTER_FORGE1122_TEXT_PROFILE_OLD_AUTHLIB"
        const val TARGET_AUTH_ENV="MODPORTER_FORGE1122_TEXT_PROFILE_TARGET_AUTHLIB"
        const val GUAVA_ENV="MODPORTER_FORGE1122_TEXT_PROFILE_GUAVA"
        private const val OLD_AUTH_SHA="c8a095123be93c59d4ac29e4a0616495b3d479ac65913cb719a81ee583e9dfcd"
        private const val TARGET_AUTH_SHA="bae2283ec6afde9806142cd877b786123143ae50686fdd138ddb281b3de81d59"
        private const val GUAVA_SHA="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"
        private const val SOURCE_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"

        private fun candidate(raw:String) =
            "NBTUtil" in raw && ("writeGameProfile" in raw || "readGameProfileFromNBT" in raw)
    }
}
