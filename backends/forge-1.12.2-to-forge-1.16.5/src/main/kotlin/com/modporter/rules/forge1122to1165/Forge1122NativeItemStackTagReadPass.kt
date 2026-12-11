
package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.javassistmodel.JavassistMethodDeclaration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.Opcode
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/** Preserves ItemStack's raw nullable compound identity; it never creates, copies, or sets a tag. */
internal class Forge1122NativeItemStackTagReadPass(
    private val oldAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val dependencies: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 native ItemStack raw NBT getter"
    override val order = 96
    override val registeredRuleIds = setOf(RULE)
    override fun analyze(projectDir: Path) = migrate(projectDir,false)
    override fun apply(projectDir: Path) = migrate(projectDir,true)
    override fun finishProject(projectDir: Path) = Unit

    private data class Site(val ordinal: Int,val range: Range)
    private data class Output(
        val file: Path,val before: ByteArray,val after: String,
        val sites: List<Site>,val matches: List<RuleExecution.Match>,
    )

    private fun migrate(project: Path, write: Boolean): PassResult {
        if (oldAbi==null || targetAbi==null) return PassResult(name,emptyList())
        val changes=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        val trace=RuleExecution()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if (!Files.exists(root,NOFOLLOW_LINKS)) return PassResult(name,emptyList())
            require(root.toRealPath()==root && Files.isDirectory(root,NOFOLLOW_LINKS))
            val old=Forge1122StatePropertiesPass.verifyAbi(oldAbi)
            val target=Path.of(targetAbi)
            checkTarget(target)
            NativeItemStackTagAbi.proveBackingRead(old,GET_OLD,"stackTagCompound",OLD_TAG)
            NativeItemStackTagAbi.proveBackingRead(target,GET_NEW,"tag",NEW_TAG)
            val deps=PinnedSourceRoots.read(dependencies)
            require(deps.none { it.root==root })
            val protected=mapOf("net.minecraft.item" to setOf("ItemStack"),
                "net.minecraft.nbt" to setOf("NBTTagCompound","CompoundNBT"))
            Forge1122NativeOwnerSourceGuard.check(root,protected)
            deps.forEach {Forge1122NativeOwnerSourceGuard.check(it.root,protected)}
            fun syntax()=ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            fun parser(abi: Path): JavaParser {
                val solvers=listOf(JarTypeSolver(abi),JavaParserTypeSolver(root,syntax()))+
                    deps.map {JavaParserTypeSolver(it.root,syntax())}+ReflectionTypeSolver()
                return JavaParser(syntax().setSymbolResolver(JavaSymbolSolver(CombinedTypeSolver(solvers))))
            }
            val sourceParser=parser(old)
            val targetParser=parser(target)
            val outputs=mutableListOf<Output>()
            val files=Files.walk(root).use { paths ->
                paths.filter {Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")}.sorted().toList()
            }
            for (file in files) {
                val before=Files.readAllBytes(file)
                val text=before.decodeToString(throwOnInvalidSequence=true)
                if (LEGACY.none {it in text} && !Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(text)) continue
                if (Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(text)) {
                    val decoded=JavaParser(syntax().setPreprocessUnicodeEscapes(true)).parse(text)
                    val unit=decoded.result.orElse(null)
                    if (unit?.findAll(MethodCallExpr::class.java)?.any {it.nameAsString in LEGACY}==true ||
                        unit?.findAll(MethodReferenceExpr::class.java)?.any {it.identifier in LEGACY}==true ||
                        !decoded.isSuccessful && LEGACY.any {it in text})
                        trace.match(RULE,file,1).refuse("escaped legacy ItemStack syntax cannot establish exact source edit ranges")
                    continue
                }
                val parsed=sourceParser.parse(text)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    trace.match(RULE,file,1).refuse("legacy ItemStack candidate did not parse")
                    continue
                }
                val unit=parsed.result.get()
                var blocked=false
                for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                    if (reference.identifier !in LEGACY) continue
                    val resolved=runCatching {reference.resolve()}.getOrNull()
                    if (resolved==null || resolved.declaringType().qualifiedName==STACK) {
                        blocked=true
                        trace.match(RULE,file,reference.begin.orElseThrow().line).refuse("ItemStack tag method reference needs its own target functional-interface proof")
                    }
                }
                val sourceCalls=unit.findAll(MethodCallExpr::class.java)
                val sites=mutableListOf<Site>()
                for ((ordinal,call) in sourceCalls.withIndex()) {
                    val methodName=call.nameAsString
                    if (methodName !in LEGACY) continue
                    val line=call.name.begin.orElseThrow().line
                    val method=runCatching {call.resolve()}.getOrNull()
                    if (method==null) {
                        blocked=true
                        trace.match(RULE,file,line).refuse("legacy tag method lacks an authenticated native owner")
                        continue
                    }
                    if (method.declaringType().qualifiedName!=STACK) continue
                    val targetOfDispatch=call.scope.orElse(null)
                    val exactReceiver=targetOfDispatch!=null &&
                        runCatching {targetOfDispatch.calculateResolvedType().describe()}.getOrNull()==STACK
                    val reason=when {
                        !exactReceiver || method !is JavassistMethodDeclaration -> "legacy tag method native receiver or descriptor is unproved"
                        methodName==HAS_OLD -> "legacy presence includes an empty compound; the target predicate does not"
                        methodName==SET_OLD -> "target setter can normalize durability; assignment-only parity is not proved"
                        !getter(call,GET_OLD,OLD_TAG) -> "legacy raw tag getter descriptor is unproved"
                        !permittedConsumer(call,GET_OLD,OLD_TAG) ->
                            "raw tag read escapes a proved null or native reference identity comparison; Compound/overload flow needs separate proof"
                        else -> null
                    }
                    if (reason!=null) {
                        blocked=true
                        trace.match(RULE,file,line).refuse(reason)
                    } else sites+=Site(ordinal,call.name.range.orElseThrow())
                }
                if (sites.isEmpty()) continue
                val matches=sites.map {trace.match(RULE,file,it.range.begin.line)}
                if (blocked) {
                    matches.forEach {it.refuse("raw read stayed unchanged because this file also uses unproved tag semantics")}
                    continue
                }
                val rewritten=EntityPositionTokenEdits.apply(text,emptyList(),sites.map {
                    Forge1122NativePlayerPositionAlias.Rename(it.range,GET_OLD,GET_NEW)
                })
                val post=targetParser.parse(rewritten)
                val targetCalls=post.result.orElse(null)?.findAll(MethodCallExpr::class.java)
                if (!post.isSuccessful || targetCalls==null || targetCalls.size!=sourceCalls.size ||
                    sites.any {
                        !getter(targetCalls[it.ordinal],GET_NEW,NEW_TAG) ||
                            !permittedConsumer(targetCalls[it.ordinal],GET_NEW,NEW_TAG)
                    }) {
                    matches.forEach {it.refuse("raw ItemStack getter owner or target descriptor is not proved in postimage")}
                    continue
                }
                outputs+=Output(file,before,rewritten,sites,matches)
            }
            if (write) outputs.forEach { out ->
                deps.forEach {it.verify()}
                require(Forge1122StatePropertiesPass.verifyAbi(oldAbi)==old)
                checkTarget(target)
                fun originalUnchanged()=out.file.toRealPath()==out.file && Files.readAllBytes(out.file).contentEquals(out.before)
                require(originalUnchanged()) { "ItemStack source changed before install: "+out.file }
                val temp=Files.createTempFile(out.file.parent,".modporter-item-tag-",".stage")
                try {
                    Files.writeString(temp,out.after)
                    Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(out.file,NOFOLLOW_LINKS))
                    require(originalUnchanged()) { "ItemStack source changed before replacement: "+out.file }
                    Files.move(temp,out.file,ATOMIC_MOVE,REPLACE_EXISTING)
                    out.matches.forEach { it.accept() }
                    out.sites.forEach { changes += change(out.file,it) }
                } finally { Files.deleteIfExists(temp) }
            } else outputs.forEach { out ->
                out.matches.forEach {it.accept()}
                out.sites.forEach {changes+=change(out.file,it)}
            }
        } catch (failure: Exception) {
            errors+=failure.message ?: failure.javaClass.simpleName
        }
        return trace.recordIn(PassResult(name,changes,errors=errors))
    }

    private fun getter(call: MethodCallExpr, name: String, result: String): Boolean = runCatching {
        val method=call.resolve()
        val receiver=call.scope.orElseThrow()
        method is JavassistMethodDeclaration && method.declaringType().qualifiedName==STACK &&
            !method.isStatic && method.accessSpecifier()==com.github.javaparser.ast.AccessSpecifier.PUBLIC &&
            method.name==name && method.numberOfParams==0 && method.returnType.describe()==result &&
            receiver.calculateResolvedType().describe()==STACK
    }.getOrDefault(false)


    /**
     * Do not implicitly retarget surrounding overloads, old Compound consumers, generics or method refs.
     * Reference equality is admitted when both operands' raw native getter shape is established.
     */
    private fun permittedConsumer(call: MethodCallExpr,name: String,tag: String): Boolean = runCatching {
        var expr: Expression=call
        while(expr.parentNode.orElse(null) is EnclosedExpr) expr=expr.parentNode.orElseThrow() as EnclosedExpr
        when (val p=expr.parentNode.orElse(null)) {
            is BinaryExpr -> {
                if(p.operator !in setOf(BinaryExpr.Operator.EQUALS,BinaryExpr.Operator.NOT_EQUALS))
                    return@runCatching false
                var peer=if(p.left===expr) p.right else p.left
                while(peer is EnclosedExpr) peer=peer.inner
                peer is NullLiteralExpr || peer is MethodCallExpr && getter(peer,name,tag)
            }
            else -> false
        }
    }.getOrDefault(false)

    private fun change(file: Path,site: Site)=Change(file,site.range.begin.line,
        "Native ItemStack nullable backing-compound getter",GET_OLD,GET_NEW,Confidence.HIGH,RULE)

    private fun checkTarget(target: Path) {
        require(target.isAbsolute && target.toRealPath()==target && Files.isRegularFile(target,NOFOLLOW_LINKS))
        val digest=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(target,NOFOLLOW_LINKS).use { l ->
            val chunk=ByteArray(65536)
            while(true) {
                val n=l.read(chunk)
                if(n<0) break
                digest.update(chunk,0,n)
            }
        }
        require(HexFormat.of().formatHex(digest.digest())==TARGET_SHA) { "Unknown ItemStack target ABI" }
    }

    companion object {
        const val RULE="forge1122-1165.native-item-stack-raw-nbt"
        const val STACK="net.minecraft.item.ItemStack"
        private const val GET_OLD="getTagCompound"
        private const val GET_NEW="getTag"
        private const val HAS_OLD="hasTagCompound"
        private const val SET_OLD="setTagCompound"
        private const val OLD_TAG="net.minecraft.nbt.NBTTagCompound"
        private const val NEW_TAG="net.minecraft.nbt.CompoundNBT"
        private const val TARGET_SHA="4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8"
        private val LEGACY=setOf(GET_OLD,HAS_OLD,SET_OLD)
    }
}

internal object NativeItemStackTagAbi {
    private const val OWNER = Forge1122NativeItemStackTagReadPass.STACK
    private const val CLASSFILE = "net/minecraft/item/ItemStack.class"

    fun proveBackingRead(jar: Path, getter: String, field: String, valueType: String) {
        val pristine=read(jar)
        val fieldDescriptor="L"+valueType.replace('.','/')+";"
        require(pristine.name==OWNER && pristine.accessFlags and AccessFlag.FINAL!=0) { "native ItemStack owner is not final" }
        val candidates=pristine.methods.filter {it.name==getter && it.descriptor=="()"+fieldDescriptor}
        require(candidates.size==1) { "expected exactly one native raw ItemStack getter descriptor" }
        val method=candidates.single()
        require(method.accessFlags and AccessFlag.PUBLIC!=0 && method.accessFlags and AccessFlag.STATIC==0)
        val attr=requireNotNull(method.codeAttribute)
        val code=attr.code.map {it.toInt() and 255}
        require(code.size==5 && code[0]==Opcode.ALOAD_0 && code[1]==Opcode.GETFIELD && code[4]==Opcode.ARETURN &&
            attr.exceptionTable.size()==0) { "native raw ItemStack getter does not return its backing reference directly" }
        val operand=code[2]*256+code[3]
        require(method.constPool.getFieldrefClassName(operand)==OWNER &&
            method.constPool.getFieldrefName(operand)==field && method.constPool.getFieldrefType(operand)==fieldDescriptor) {
            "native raw ItemStack getter does not load the expected compound field"
        }
        val fieldInfo=pristine.fields.single {it.name==field && it.descriptor==fieldDescriptor}
        require(fieldInfo.accessFlags and AccessFlag.STATIC==0)
    }

    fun read(jar: Path): ClassFile = JarFile(jar.toFile()).use { archive ->
        require(archive.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)
        require(archive.stream().filter {it.name==CLASSFILE}.count()==1L) { "expected one owner of native ItemStack" }
        archive.getInputStream(archive.getJarEntry(CLASSFILE)).use { ClassFile(DataInputStream(it)) }
    }
}

