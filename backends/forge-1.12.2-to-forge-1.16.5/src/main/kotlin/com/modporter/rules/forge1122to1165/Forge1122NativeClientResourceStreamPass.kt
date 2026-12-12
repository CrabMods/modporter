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

/** A client resource type and singleton binding only, not a reload lifecycle or renderer migration. */
internal class Forge1122NativeClientResourceStreamPass(
    private val originalSetting:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetSetting:String?=System.getenv(TARGET_ENV),
    private val compilerSetting:String?=System.getenv(COMPILER_ENV),
):ProjectScopedPass {
    override val name="Forge 1.12.2 closed native client resource stream"
    override val order=40
    override val registeredRuleIds=if(targetSetting==null) emptySet() else setOf(RULE)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private fun run(project:Path,write:Boolean):PassResult {
        if(targetSetting==null)return PassResult(name,emptyList())
        val result=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        val hits=RuleExecution()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val sources=Files.walk(root).use{xs->xs.filter {it.fileName.toString().endsWith(".java")}.sorted().toList()}
            val candidates=sources.filter { f->
                if(!Files.isRegularFile(f,NOFOLLOW_LINKS) || f.toRealPath()!=f || Files.size(f)>MAX_SOURCE) return@filter false
                val s=Files.readString(f)
                "net.minecraft.client.resources.IResource" in s && "getResourceManager" in s && "getMinecraft" in s
            }
            for(f in candidates){
                val hit=hits.match(RULE,f,1)
                val checked=runCatching{
                    require(candidates.size==1 && sources.size<=8 && sources.sumOf{Files.size(it)}<=524288)
                    val all=sources.associate { file->
                        require(Files.isRegularFile(file,NOFOLLOW_LINKS)&&file.toRealPath()==file)
                        val b=Files.readAllBytes(file)
                        val s=b.decodeToString(throwOnInvalidSequence=true)
                        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(s)) {"Unicode-escaped source is outside the compiled resource proof"}
                        root.relativize(file).toString() to s
                    }
                    val relative=root.relativize(f).toString()
                    val old=Path.of(requireNotNull(originalSetting) { "Missing MODPORTER_FORGE1122_SOURCE_ABI: Forge 14.23.5.2859 named source SDK required" })
                    val target=Path.of(targetSetting)
                    val cp=requireNotNull(compilerSetting) { "Missing pinned client resource stream compiler libraries" }.split('|').map(Path::of)
                    require(cp.size==SHA.size-2)
                    fun verify(){
                        (listOf(old,target)+cp).zip(SHA).forEach{(file,sha)->pin(file,sha)}
                        Forge1122NativeOwnerSourceGuard.check(root,OWNERS)
                    }
                    verify()
                    val before=NativeClientResourceStreamJavacPair.inspect(listOf(old,cp[0],cp[1],cp[3]),all,relative,true)
                    val raw=all.getValue(relative)
                    val emitted=StringBuilder(raw)
                    var until=raw.length
                    for(e in before.edits().sortedByDescending{it.start()}){
                        require(e.end()<=until&&raw.substring(e.start(),e.end())==e.before())
                        emitted.replace(e.start(),e.end(),e.after())
                        until=e.start()
                    }
                    val modified=emitted.toString()
                    val after=NativeClientResourceStreamJavacPair.inspect(
                        listOf(target,cp[0],cp[2],cp[4],cp[5]),all+(relative to modified),relative,false)
                    require(before.reads()==after.reads()&&before.otherCalls()==after.otherCalls()) {
                        "Target resource proof changes surrounding call resolution"
                    }
                    if(write){
                        verify()
                        fun unchanged()=all.all{(name,src)->
                            val path=root.resolve(name)
                            Files.isRegularFile(path,NOFOLLOW_LINKS)&&path.toRealPath()==path&&
                                Files.readAllBytes(path).contentEquals(src.encodeToByteArray())
                        }
                        val observed=Files.walk(root).use{xs->xs.filter{it.fileName.toString().endsWith(".java")}.sorted().toList()}
                        require(observed==sources&&unchanged()) {"Closed source inputs changed"}
                        val temporary=Files.createTempFile(f.parent,".modporter-client-resource-",".stage")
                        try{
                            Files.writeString(temporary,modified)
                            Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(f,NOFOLLOW_LINKS))
                            require(unchanged()) {"Closed source inputs changed before install"}
                            Files.move(temporary,f,ATOMIC_MOVE,REPLACE_EXISTING)
                        }finally{Files.deleteIfExists(temporary)}
                    }
                }
                if(checked.isSuccess){
                    hit.accept()
                    result+=Change(f,1,"Native client resource stream lookup","Minecraft.getMinecraft / old IResource",
                        "Minecraft.getInstance / target IResource",Confidence.HIGH,RULE)
                }else hit.refuse(checked.exceptionOrNull()?.message?:"Closed stock client resource stream proof failed")
            }
        }catch(e:Exception){errors+=e.message?:e.javaClass.simpleName}
        return hits.recordIn(PassResult(name,result,errors=errors))
    }

    private fun pin(path:Path,hash:String){
        require(path.isAbsolute&&Files.isRegularFile(path,NOFOLLOW_LINKS)&&path.toRealPath()==path)
        val digest=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use{it.transferTo(java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(),digest))}
        require(HexFormat.of().formatHex(digest.digest())==hash) {"Unexpected native client resource compiler input"}
        JarFile(path.toFile()).use{require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object{
        const val RULE="forge1122-1165.native-client-resource-stream"
        const val TARGET_ENV="MODPORTER_FORGE1122_CLIENT_RESOURCE_STREAM_TARGET_ABI"
        const val COMPILER_ENV="MODPORTER_FORGE1122_CLIENT_RESOURCE_STREAM_COMPILER_LIBRARIES"
        private const val MAX_SOURCE=131072
        private val OWNERS=mapOf("net.minecraft.client" to setOf("Minecraft"),
            "net.minecraft.util" to setOf("ResourceLocation"),
            "net.minecraft.client.resources" to setOf("IResource","IResourceManager","IReloadableResourceManager"),
            "net.minecraft.resources" to setOf("IResource","IResourceManager","IReloadableResourceManager"))
        // Ordered classpath is part of authorization. SDKs precede the exact dependency variants.
        private val SHA=listOf(
            "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d",
            "895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5",
            "c6221763bd79c4f1c3dc7f750b5f29a0bb38b367b81314c4f71896e340c40825",
            "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480",
            "6db0c3a244c397429c2e362ea2837c3622d5b68bb95105d37c21c36e5bc70abf",
            "1205ab764b1326f7d96d99baa4a4e12614599bf3d735790947748ee116511fa2",
            "c8c33e7e8e05496dae69cf0caac8c3092cffd937a164526e92922d2d566d0a55",
            "a2ea0e7a525de8f060da1f89e34406cc1f401e0c95cc58a9992dab8866534e21")
    }
}
