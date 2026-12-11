
package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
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
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/** Changes only a verified static invocation name; original Random expression, bound evaluation and dispatch remain. */
internal class Forge1122NativeMathHelperRandomPass(
    private val oldAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val dependencies: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
) : ProjectScopedPass {
    override val name="Forge 1.12.2 native MathHelper inclusive random int"
    override val order=95
    override val registeredRuleIds=setOf(RULE)
    override fun analyze(projectDir: Path)=rewrite(projectDir,false)
    override fun apply(projectDir: Path)=rewrite(projectDir,true)
    override fun finishProject(projectDir: Path)=Unit

    private data class Site(val ordinal: Int, val span: Range,val match: RuleExecution.Match)
    private data class Output(val path: Path,val before: ByteArray,val text: String,val sites: List<Site>)

    private fun rewrite(project: Path, write: Boolean): PassResult {
        if (oldAbi==null || targetAbi==null) return PassResult(name,emptyList())
        val changed=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        val trace=RuleExecution()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if (!Files.exists(root,NOFOLLOW_LINKS)) return PassResult(name,emptyList())
            require(root.toRealPath()==root && Files.isDirectory(root,NOFOLLOW_LINKS))
            val old=Forge1122StatePropertiesPass.verifyAbi(oldAbi)
            val target=Path.of(targetAbi)
            checkTarget(target)
            Forge1122MathHelperRandomAbi.prove(old,OLD)
            Forge1122MathHelperRandomAbi.prove(target,NEW)
            val sourceRoots=PinnedSourceRoots.read(dependencies)
            require(sourceRoots.none { it.root==root })
            val protected=mapOf("net.minecraft.util.math" to setOf("MathHelper"))
            Forge1122NativeOwnerSourceGuard.check(root,protected)
            sourceRoots.forEach {Forge1122NativeOwnerSourceGuard.check(it.root,protected)}
            fun syntax()=ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            fun parser(abi: Path)=JavaParser(syntax().setSymbolResolver(JavaSymbolSolver(CombinedTypeSolver(
                listOf(JarTypeSolver(abi),JavaParserTypeSolver(root,syntax()))+
                    sourceRoots.map {JavaParserTypeSolver(it.root,syntax())}+ReflectionTypeSolver()
            ))))
            val sourceParser=parser(old)
            val targetParser=parser(target)
            val outputs=mutableListOf<Output>()
            val files=Files.walk(root).use { p ->
                p.filter {Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")}.sorted().toList()
            }
            for (file in files) {
                val bytes=Files.readAllBytes(file)
                val before=bytes.decodeToString(throwOnInvalidSequence=true)
                val escaped=Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(before)
                if (!escaped && OLD !in before) continue
                if (escaped) {
                    val decoded=JavaParser(syntax().setPreprocessUnicodeEscapes(true)).parse(before)
                    val unit=decoded.result.orElse(null)
                    val hasNativeName=unit?.imports?.any { it.nameAsString==OWNER || it.nameAsString.startsWith("$OWNER.")}==true ||
                        unit?.findAll(MethodCallExpr::class.java)?.any {
                            it.nameAsString==OLD && it.scope.orElse(null)?.toString()==OWNER
                        }==true
                    if (hasNativeName && (unit?.findAll(MethodCallExpr::class.java)?.any { it.nameAsString==OLD }==true ||
                                unit?.findAll(MethodReferenceExpr::class.java)?.any { it.identifier==OLD }==true ||
                                unit?.imports?.any { it.nameAsString=="$OWNER.$OLD" }==true))
                        trace.match(RULE,file,1).refuse("escaped native MathHelper use cannot establish raw token ranges")
                    continue
                }
                val parsed=sourceParser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    if (OWNER in before) trace.match(RULE,file,1).refuse("native MathHelper candidate did not parse")
                    continue
                }
                val unit=parsed.result.get()
                val imported=unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString==OWNER }
                val staticImported=unit.imports.any { it.isStatic && (it.nameAsString=="$OWNER.$OLD" ||
                    it.isAsterisk && it.nameAsString==OWNER) }
                val sourceCalls=unit.findAll(MethodCallExpr::class.java)
                val sourceClosed=imported && noSourceCollision(unit)
                var refusing=false
                fun refuse(line: Int, detail: String) {
                    trace.match(RULE,file,line).refuse(detail)
                    refusing=true
                }
                if (staticImported) refuse(1,"legacy MathHelper static import requires separate closed binding proof")
                if (imported && unit.findAll(StringLiteralExpr::class.java).any {it.asString()==OLD})
                    refuse(1,"legacy MathHelper method-name observation is not proved equivalent")
                for (r in unit.findAll(MethodReferenceExpr::class.java)) {
                    if (r.identifier==OLD && (r.scope.toString()==OWNER || imported && r.scope.toString()=="MathHelper"))
                        refuse(r.begin.orElseThrow().line,"legacy MathHelper method reference requires a functional-interface proof")
                }
                val sites=mutableListOf<Site>()
                for ((ordinal,call) in sourceCalls.withIndex()) {
                    if (call.nameAsString!=OLD) continue
                    val scope=call.scope.orElse(null)
                    if (scope==null && !staticImported) continue
                    if (imported && scope?.toString()=="MathHelper" && !sourceClosed) {
                        refuse(call.name.begin.orElseThrow().line,"proof of the explicit native MathHelper qualifier is blocked by source scope")
                        continue
                    }
                    val method=runCatching {call.resolve()}.getOrNull()
                    if (method==null) {
                        if (scope?.toString()==OWNER || imported && scope?.toString()=="MathHelper" || staticImported && scope==null)
                            refuse(call.name.begin.orElseThrow().line,"legacy static MathHelper owner is unresolved")
                        continue
                    }
                    if (method.declaringType().qualifiedName!=OWNER) continue
                    if (!signature(method,OLD) || !directQualifier(call,imported)) {
                        refuse(call.name.begin.orElseThrow().line,"native MathHelper requires an explicit directly imported class qualifier")
                        continue
                    }
                    val range=call.name.range.orElseThrow()
                    sites+=Site(ordinal,range,trace.match(RULE,file,range.begin.line))
                }
                if (sites.isEmpty()) continue
                if (refusing || !sourceClosed) {
                    sites.forEach {it.match.refuse("explicit native qualifier scope is not closed or this file has unproved MathHelper uses")}
                    continue
                }
                val after=EntityPositionTokenEdits.apply(before,emptyList(),sites.map {
                    Forge1122NativePlayerPositionAlias.Rename(it.span,OLD,NEW)
                })
                val result=targetParser.parse(after)
                val targetUnit=result.result.orElse(null)
                val targetCalls=targetUnit?.findAll(MethodCallExpr::class.java)
                if (!result.isSuccessful || targetCalls==null || targetCalls.size!=sourceCalls.size ||
                    !noSourceCollision(targetUnit) ||
                    sites.any { site ->
                        val c=targetCalls[site.ordinal]
                        !directQualifier(c,imported) || !signature(runCatching {c.resolve()}.getOrNull(),NEW)
                    }) {
                    sites.forEach {it.match.refuse("postimage native MathHelper owner or Random(int,int) descriptor is unproved")}
                    continue
                }
                outputs+=Output(file,bytes,after,sites)
            }
            for (out in outputs) {
                if(write) {
                    sourceRoots.forEach {it.verify()}
                    require(Forge1122StatePropertiesPass.verifyAbi(oldAbi)==old)
                    checkTarget(target)
                    fun sameInput()=out.path.toRealPath()==out.path && Files.readAllBytes(out.path).contentEquals(out.before)
                    require(sameInput()) {"source changed: "+out.path}
                    val temp=Files.createTempFile(out.path.parent,".modporter-native-random-",".stage")
                    try {
                        Files.writeString(temp,out.text)
                        Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(out.path,NOFOLLOW_LINKS))
                        require(sameInput()) {"source changed before atomic replacement: "+out.path}
                        Files.move(temp,out.path,ATOMIC_MOVE,REPLACE_EXISTING)
                    } finally {
                        Files.deleteIfExists(temp)
                    }
                }
                out.sites.forEach {
                    it.match.accept()
                    changed+=Change(out.path,it.span.begin.line,"Native MathHelper inclusive Random dispatch",OLD,NEW,Confidence.HIGH,RULE)
                }
            }
        } catch(failure:Exception) {
            errors+=failure.message ?: failure.javaClass.simpleName
        }
        return trace.recordIn(PassResult(name,changed,errors=errors))
    }

    private fun directQualifier(call: MethodCallExpr,imported: Boolean): Boolean {
        val scope=call.scope.orElse(null) as? NameExpr ?: return false
        return imported && scope.nameAsString=="MathHelper" && runCatching {scope.resolve()}.isFailure
    }

    private fun signature(m: ResolvedMethodDeclaration?,name: String): Boolean = runCatching {
        m is JavassistMethodDeclaration && m.declaringType().qualifiedName==OWNER &&
            m.isStatic && m.name==name && m.accessSpecifier()==com.github.javaparser.ast.AccessSpecifier.PUBLIC &&
            m.numberOfParams==3 && m.getParam(0).type.describe()=="java.util.Random" &&
            m.getParam(1).type.describe()=="int" && m.getParam(2).type.describe()=="int" && m.returnType.describe()=="int"
    }.getOrDefault(false)

    private fun noSourceCollision(unit: CompilationUnit): Boolean {
        if (unit.imports.any { it.isStatic && it.isAsterisk || it.isStatic && it.nameAsString.endsWith(".MathHelper") } ||
            unit.findAll(VariableDeclarator::class.java).any {it.nameAsString=="MathHelper"} ||
            unit.findAll(Parameter::class.java).any {it.nameAsString=="MathHelper"} ||
            unit.findAll(TypeParameter::class.java).any {it.nameAsString=="MathHelper"} ||
            unit.findAll(TypeDeclaration::class.java).any {it.nameAsString=="MathHelper"} ||
            unit.findAll(ObjectCreationExpr::class.java).any {it.anonymousClassBody.isPresent}) return false
        return runCatching {
            val queue=ArrayDeque<ResolvedReferenceTypeDeclaration>()
            unit.findAll(TypeDeclaration::class.java).forEach {queue.add(it.resolve())}
            val seen=mutableSetOf<String>()
            while (queue.isNotEmpty()) {
                val declaration=queue.removeFirst()
                if (!seen.add(declaration.qualifiedName) || declaration.qualifiedName=="java.lang.Object") continue
                if (declaration.declaredFields.any {it.name=="MathHelper"} ||
                    declaration.internalTypes().any {it.name=="MathHelper"}) return false
                declaration.getAncestors(false).forEach {queue.add(it.typeDeclaration.orElseThrow())}
            }
            true
        }.getOrDefault(false)
    }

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
        require(HexFormat.of().formatHex(digest.digest())==TARGET_SHA) {"Unknown MathHelper target ABI"}
    }

    companion object {
        const val RULE="forge1122-1165.native-mathhelper-random-int"
        const val OWNER="net.minecraft.util.math.MathHelper"
        const val OLD="getInt"
        const val NEW="nextInt"
        private const val TARGET_SHA="4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8"
    }
}

internal object Forge1122MathHelperRandomAbi {
    private const val DESC="(Ljava/util/Random;II)I"
    private val original=intArrayOf(27,28,161,0,5,27,172,42,28,27,100,4,96,182,0,0,27,96,172)

    fun prove(path: Path, name: String) {
        val owner=Forge1122NativeMathHelperRandomPass.OWNER
        val entry=owner.replace('.','/')+".class"
        val cls=JarFile(path.toFile()).use { jar ->
            require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)
            require(jar.stream().filter {it.name==entry}.count()==1L) {"native MathHelper class owner is ambiguous"}
            jar.getInputStream(jar.getJarEntry(entry)).use {ClassFile(DataInputStream(it))}
        }
        require(cls.name==owner)
        val native=requireNotNull(cls.methods.singleOrNull {it.name==name && it.descriptor==DESC}) {
            "native MathHelper inclusive Random descriptor is missing or ambiguous"
        }
        require(native.accessFlags and (AccessFlag.STATIC or AccessFlag.PUBLIC)==(AccessFlag.STATIC or AccessFlag.PUBLIC))
        val attr=requireNotNull(native.codeAttribute)
        val code=attr.code.map {it.toInt() and 255}
        require(code.size==original.size && attr.exceptionTable.size()==0 &&
            original.indices.all {it==14 || it==15 || code[it]==original[it]}) {
            "native MathHelper random control flow is not the proved inclusive implementation"
        }
        val reference=code[14]*256+code[15]
        require(native.constPool.getMethodrefClassName(reference)=="java.util.Random" &&
            native.constPool.getMethodrefName(reference)=="nextInt" &&
            native.constPool.getMethodrefType(reference)=="(I)I") {
            "native MathHelper Random final invocation descriptor differs"
        }
    }
}

