package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ForEachStmt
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

/** One retired lazy list product; only direct enhanced-for call sites are eligible. */
internal class Forge1122SharedCartesianForeachPass(
    private val sourceAbi:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi:String?=System.getenv(TARGET_ENV),
    private val sharedAbi:String?=System.getenv(CartesianSharedRuntimeIntent.RUNTIME_ENV),
    private val guavaAbi:String?=System.getenv(GUAVA_ENV),
    private val sourceDependencies:String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV)
):ProjectScopedPass {
    override val name="Forge 1.12.2 shared native Cartesian foreach"
    override val order=99
    override val registeredRuleIds=setOf(RULE)
    override fun finishProject(projectDir:Path)=Unit
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Supply(
        val source:Path,val target:Path,val shared:Path,val guava:Path,
        val roots:List<PinnedSourceRoots>,val intent:CartesianSharedRuntimeIntent.Intent
    )

    private fun run(project:Path,write:Boolean):PassResult {
        val matches=RuleExecution()
        val changes=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        if(targetAbi==null)return PassResult(name,emptyList())
        try {
            val base=project.toRealPath()
            val root=base.resolve("src/main/java")
            if(!Files.isDirectory(root,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val files=Files.walk(root).use {xs->xs.filter{
                Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
            }.sorted().toList()}
            val syntax=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
            val supply=lazy {runCatching {
                if(sourceAbi==null || sharedAbi==null || guavaAbi==null)null
                else {
                    val rt=Path.of(sharedAbi)
                    val original=Path.of(sourceAbi)
                    val target=Path.of(targetAbi)
                    val guava=Path.of(guavaAbi)
                    val intent=CartesianSharedRuntimeIntent.inspect(base,rt)
                    Supply(original,target,rt,guava,PinnedSourceRoots.read(sourceDependencies),intent).also {guard(it,root)}
                }
            }}
            for(file in files) {
                require(file.toRealPath()==file)
                val bytes=Files.readAllBytes(file)
                val raw=bytes.decodeToString(throwOnInvalidSequence=true)
                if(CartesianForeachJavacPair.LEGACY_OWNER !in raw || OLD !in raw)continue
                val hit=matches.match(RULE,file,1)
                val authorized=supply.value
                val need=authorized.getOrNull()
                if(need==null) {
                    hit.refuse(authorized.exceptionOrNull()?.message ?: "verified independent shared runtime and native inputs required")
                    continue
                }
                if(Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)){
                    hit.refuse("escaped native Cartesian tokens cannot be changed atomically")
                    continue
                }
                val parse=syntax.parse(raw)
                val unit=parse.result.orElse(null)
                val edits=if(parse.isSuccessful && unit!=null)plan(unit)else null
                if(edits==null){hit.refuse("native Cartesian is not a closed one-argument enhanced-for");continue}
                val after=runCatching {EntityPositionTokenEdits.apply(raw,emptyList(),edits.first)}.getOrNull()
                if(after==null){hit.refuse("exact Cartesian token spelling is not proved");continue}
                val comparison=runCatching {
                    val one=CartesianForeachJavacPair.inspect(listOf(need.source,need.guava),file.fileName.toString(),raw,true,edits.second)
                    val two=CartesianForeachJavacPair.inspect(listOf(need.target,need.shared,need.guava),file.fileName.toString(),after,false,edits.second)
                    require(one==two) {"changed type or surrounding binding"}
                }
                if(comparison.isFailure){hit.refuse(comparison.exceptionOrNull()?.message ?: "native/shared caller compile proof failed");continue}
                if(write) {
                    guard(need,root)
                    fun equal()=need.intent.unchanged() && file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                    require(equal()) {"source or shared-runtime declaration changed"}
                    val owned=Files.createTempFile(file.parent,".modporter-cartesian-",".stage")
                    try {
                        Files.writeString(owned,after)
                        Files.setPosixFilePermissions(owned,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                        require(equal()) {"source/runtime declaration changed before install"}
                        Files.move(owned,file,ATOMIC_MOVE,REPLACE_EXISTING)
                    } finally {Files.deleteIfExists(owned)}
                }
                hit.accept()
                changes+=Change(file,1,"One shared lazy Cartesian enhanced-for runtime",OLD,NEW,Confidence.HIGH,RULE)
            }
        } catch(failure:Exception) {errors+=failure.message ?: failure.javaClass.simpleName}
        return matches.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun plan(unit:CompilationUnit):Pair<List<Forge1122NativePlayerPositionAlias.Rename>,Int>? {
        val oldType=CartesianForeachJavacPair.LEGACY_OWNER
        val newType=CartesianForeachJavacPair.SHARED_OWNER
        val imported=unit.imports.singleOrNull {!it.isStatic && !it.isAsterisk && it.nameAsString==oldType} ?: return null
        if(unit.imports.any {it!==imported && (it.nameAsString.startsWith("$oldType.") ||
                it.nameAsString.endsWith(".LegacyCartesian") || it.isStatic && it.nameAsString==oldType)})return null
        val calls=unit.findAll(MethodCallExpr::class.java).filter{c->c.nameAsString==OLD &&
            (c.scope.orElse(null) as? NameExpr)?.nameAsString=="Cartesian"}
        if(calls.isEmpty() || calls.any{it.arguments.size!=1 ||
                (it.parentNode.orElse(null) as? ForEachStmt)?.iterable!==it})return null
        val names=calls.map{(it.scope.orElseThrow() as NameExpr).name}
        val tokens=unit.findAll(SimpleName::class.java)
        if(tokens.any{it.identifier=="LegacyCartesian"} ||
            tokens.filter{it.identifier=="Cartesian"}.let{l->l.size!=names.size || l.any{x->names.none{it===x}}})return null
        fun edit(n:com.github.javaparser.ast.Node,old:String,after:String)=
            Forge1122NativePlayerPositionAlias.Rename(n.range.orElseThrow(),old,after)
        val out=mutableListOf(edit(imported.name,oldType,newType))
        for(i in calls.indices) {
            out+=edit(names[i],"Cartesian","LegacyCartesian")
            out+=edit(calls[i].name,OLD,NEW)
        }
        return out to calls.size
    }

    private fun guard(s:Supply,root:Path) {
        require(Forge1122StatePropertiesPass.verifyAbi(s.source.toString())==s.source)
        pin(s.target,TARGET_SHA)
        pin(s.shared,SHARED_SHA)
        pin(s.guava,GUAVA_SHA)
        require(s.intent.unchanged())
        val protected=mapOf(
            "net.minecraft.util.math" to setOf("Cartesian"),
            "com.modporter.compat.forge1122" to setOf("LegacyCartesian","LegacyRuntimeMod"),
        )
        Forge1122NativeOwnerSourceGuard.check(root,protected)
        s.roots.forEach{it.verify();Forge1122NativeOwnerSourceGuard.check(it.root,protected)}
    }

    private fun pin(path:Path,expected:String) {
        require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS))
        val md=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use {input->
            val bytes=ByteArray(65536)
            while(true){val n=input.read(bytes);if(n<0)break;md.update(bytes,0,n)}
        }
        require(HexFormat.of().formatHex(md.digest())==expected) {"unexpected Cartesian native/shared dependency bytes"}
        JarFile(path.toFile()).use {jar->require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.native-shared-cartesian-foreach"
        const val TARGET_ENV="MODPORTER_FORGE1122_CARTESIAN_TARGET_ABI"
        const val GUAVA_ENV="MODPORTER_FORGE1122_CARTESIAN_GUAVA_ABI"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        private const val SHARED_SHA="fb421934be3faad781ce7aec174c03c7c9b9ac0d6b305929f3d8e1c1fed75cb1"
        private const val GUAVA_SHA="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"
        private const val OLD="cartesianProduct"
        private const val NEW="tuples"
    }
}
