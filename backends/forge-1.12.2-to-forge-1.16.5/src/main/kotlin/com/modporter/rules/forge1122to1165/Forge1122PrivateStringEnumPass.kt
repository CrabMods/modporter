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

/** Native enum-name contract only, with an optional closed private EnumProperty declaration. */
internal class Forge1122PrivateStringEnumPass(
    private val sourceAbi: String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String?=System.getenv(TARGET_ENV),
    private val guavaAbi: String?=System.getenv(GUAVA_ENV),
    private val dependencies: String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV)
) : ProjectScopedPass {
    override val name="Forge 1.12.2 private native serialized enum"
    override val order=98
    override val registeredRuleIds=setOf(RULE)
    override fun finishProject(projectDir: Path)=Unit
    override fun analyze(projectDir: Path)=run(projectDir,false)
    override fun apply(projectDir: Path)=run(projectDir,true)

    private fun run(project:Path,write:Boolean):PassResult {
        val changes=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        val trace=RuleExecution()
        if(sourceAbi==null || targetAbi==null)return PassResult(name,emptyList())
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val files=Files.walk(root).use {stream->
                stream.filter{Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")}.sorted().toList()
            }
            class Authority(val source:Path,val target:Path,val roots:List<PinnedSourceRoots>) {
                fun verify() {
                    require(Forge1122StatePropertiesPass.verifyAbi(source.toString())==source)
                    check(target,TARGET_SHA)
                    guard(root)
                    roots.forEach {it.verify();guard(it.root)}
                }
            }
            val authority=lazy {
                Authority(Path.of(sourceAbi),Path.of(targetAbi),PinnedSourceRoots.read(dependencies)).also {it.verify()}
            }
            val guava=lazy {guavaAbi?.let {Path.of(it).also {jar->check(jar,GUAVA_SHA)}}}
            for(file in files) {
                require(file.toRealPath()==file)
                val original=Files.readAllBytes(file)
                val raw=original.decodeToString(throwOnInvalidSequence=true)
                if(!PrivateStringEnumPlan.mayTouch(raw))continue
                val match=trace.match(RULE,file,1)
                val verified=authority.value
                val planned=runCatching {
                    PrivateStringEnumPlan.inspect(raw,file.fileName.toString(),verified.source,verified.target,
                        if(PrivateStringEnumPlan.OLD_PROPERTY in raw)guava.value else null)
                }
                val output=planned.getOrNull()
                if(output==null) {
                    match.refuse(planned.exceptionOrNull()?.message ?: "unsupported private serialized enum scope")
                    continue
                }
                if(write) {
                    verified.verify()
                    if(PrivateStringEnumPlan.OLD_PROPERTY in raw) guava.value?.let {check(it,GUAVA_SHA)}
                    fun same()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(original)
                    require(same()) {"source changed: $file"}
                    val owned=Files.createTempFile(file.parent,".modporter-native-enum-",".stage")
                    try {
                        Files.writeString(owned,output.text)
                        Files.setPosixFilePermissions(owned,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                        require(same()) {"source changed before atomic replacement: $file"}
                        Files.move(owned,file,ATOMIC_MOVE,REPLACE_EXISTING)
                    } finally {Files.deleteIfExists(owned)}
                }
                match.accept()
                changes+=Change(file,1,"Native private enum name contract",PrivateStringEnumPlan.OLD,PrivateStringEnumPlan.TARGET,Confidence.HIGH,RULE)
            }
        } catch(exc:Exception) {errors+=exc.message ?: exc.javaClass.simpleName}
        return trace.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun guard(root:Path) = Forge1122NativeOwnerSourceGuard.check(root,mapOf(
        "net.minecraft.util" to setOf("IStringSerializable"),
        "net.minecraft.state" to setOf("EnumProperty","Property"),
        "net.minecraft.block.properties" to setOf("PropertyEnum","IProperty"),
        "com.google.common.base" to setOf("Predicate"),
    ))

    private fun check(path:Path, expected:String) {
        require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS))
        val md=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use {input->
            val buffer=ByteArray(65536)
            while(true){val n=input.read(buffer);if(n<0)break;md.update(buffer,0,n)}
        }
        require(HexFormat.of().formatHex(md.digest())==expected) {"unexpected private enum compile artifact: $path"}
        JarFile(path.toFile()).use {jar->require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-private-serialized-enum"
        const val TARGET_ENV="MODPORTER_FORGE1122_PRIVATE_ENUM_TARGET_ABI"
        const val GUAVA_ENV="MODPORTER_FORGE1122_PRIVATE_ENUM_GUAVA_ABI"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        private const val GUAVA_SHA="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"
    }
}
