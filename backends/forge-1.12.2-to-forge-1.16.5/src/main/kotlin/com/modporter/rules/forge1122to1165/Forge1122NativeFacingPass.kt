package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.javassistmodel.JavassistMethodDeclaration
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Migrates proved enum positions atomically per file; old array identity and unmatched methods are held. */
internal class Forge1122NativeFacingPass(
    private val oldAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val dependencies: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val atomicInstaller: (Path,Path) -> Unit = { temp, dst ->
        Files.move(temp,dst,java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    },
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 typed native facing enum"
    override val order = 97
    override val registeredRuleIds = setOf(RULE_ID)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, produce: Boolean): PassResult {
        if (targetAbi == null || oldAbi == null) return PassResult(name, emptyList())
        val edits = mutableListOf<Change>()
        val execution = RuleExecution()
        val errors = mutableListOf<String>()
        fun refuse(file: Path, source: String, reason: String) {
            val legacy = source.lineSequence().indexOfFirst { "EnumFacing" in it }
            execution.match(RULE_ID,file,if (legacy < 0) 1 else legacy+1).refuse(reason)
        }
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if (!Files.exists(root,NOFOLLOW_LINKS)) return PassResult(name,emptyList())
            require(root.toRealPath()==root && Files.isDirectory(root,NOFOLLOW_LINKS))
            val abi=Path.of(targetAbi)
            require(Files.isRegularFile(abi, NOFOLLOW_LINKS) && abi.isAbsolute && abi.toRealPath()==abi)
            val digest=sha(abi)
            require(digest in PINS) { "Unknown target Direction ABI" }
            val originalAbi=Forge1122StatePropertiesPass.verifyAbi(oldAbi)
            proveStockClassEntry(originalAbi, OLD)
            proveStockClassEntry(abi, NEW)
            val old=CombinedTypeSolver(JarTypeSolver(originalAbi),JdkClassFileTypeSolver())

            val target=CombinedTypeSolver(JarTypeSolver(abi),JdkClassFileTypeSolver())
            val before=old.solveType(OLD).asEnum()
            val after=target.solveType(NEW).asEnum()
            require(before.enumConstants.map { it.name }==CONSTANTS && after.enumConstants.map { it.name }==CONSTANTS)
            for (signature in API) {
                require(before.declaredMethods.count { signature.matches(it) }==1 &&
                    after.declaredMethods.count { signature.matches(it,true) }==1) {
                    "Unproved native facing descriptor pair: "+signature.old
                }
            }
            val deps=PinnedSourceRoots.read(dependencies)
            require(deps.none {it.root==root})
            val ast=ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            val solver=CombinedTypeSolver(listOf(old,JavaParserTypeSolver(root,ast))+deps.map {JavaParserTypeSolver(it.root,ast)}+JdkClassFileTypeSolver())
            val protectedOwners=mapOf("net.minecraft.util" to setOf("EnumFacing","Direction"))
            Forge1122NativeOwnerSourceGuard.check(root,protectedOwners)
            deps.forEach { Forge1122NativeOwnerSourceGuard.check(it.root,protectedOwners) }
            val parser=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
                .setSymbolResolver(JavaSymbolSolver(solver)))
            val targetSolver=CombinedTypeSolver(listOf(JarTypeSolver(abi),JavaParserTypeSolver(root,ast))+
                deps.map {JavaParserTypeSolver(it.root,ast)}+JdkClassFileTypeSolver())
            val targetParser=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
                .setSymbolResolver(JavaSymbolSolver(targetSolver)))
            data class Output(
                val file: Path, val snapshot: ByteArray, val text: String, val changes: List<Change>,
                val match: RuleExecution.Match,
            )
            val outputs=mutableListOf<Output>()
            val files=Files.walk(root).use { fs -> fs.filter { Files.isRegularFile(it,NOFOLLOW_LINKS) &&
                it.fileName.toString().endsWith(".java") }.sorted().toList() }
            for (file in files) {
                val bytes=Files.readAllBytes(file)
                val txt=bytes.decodeToString(throwOnInvalidSequence=true)
                if (!txt.contains("EnumFacing") && !Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(txt)) continue
                if (Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(txt)) {
                    val involvesFacing=Forge1122NativeOwnerSourceGuard.referencesPackage(txt, OLD) ||
                        txt.contains("EnumFacing") &&
                            Forge1122NativeOwnerSourceGuard.referencesPackage(txt, "import net.minecraft.util.*")
                    if (involvesFacing) refuse(file,txt,"native facing token ranges contain Java unicode escapes")
                    continue
                }
                val parsed=parser.parse(txt)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    refuse(file,txt,"enum source syntax is unresolved");continue
                }
                val plan=plan(parsed.result.get())
                if (plan.held.isNotEmpty()) {
                    refuse(file,txt,plan.held.distinct().joinToString(", "))
                    continue
                }
                if (plan.tokens.isEmpty()) continue
                require(file.toRealPath()==file)
                val rewritten=EntityPositionTokenEdits.apply(txt,emptyList(),plan.tokens.distinct())
                val candidate=targetParser.parse(rewritten)
                if (!candidate.isSuccessful || candidate.result.isEmpty || !verifiedTarget(candidate.result.get(),plan)) {
                    refuse(file,txt,"rewritten facing owner or descriptor changes under target attribution")
                    continue
                }
                val fileChanges=plan.tokens.distinct().map { t ->
                    Change(file,t.span.begin.line,"Resolved native facing enum role",t.old,t.target,
                        Confidence.HIGH,RULE_ID)
                }
                outputs += Output(file,bytes,rewritten,fileChanges,
                    execution.match(RULE_ID,file,plan.tokens.first().span.begin.line))
            }
            deps.forEach {it.verify()}
            require(sha(abi)==digest)
            Forge1122StatePropertiesPass.verifyAbi(oldAbi)
            if (produce) {
                for (o in outputs) require(o.file.toRealPath()==o.file && Files.readAllBytes(o.file).contentEquals(o.snapshot))
                for (o in outputs) {
                    deps.forEach { it.verify() }
                    require(sha(abi)==digest && Forge1122StatePropertiesPass.verifyAbi(oldAbi)==originalAbi)
                    val temp=Files.createTempFile(o.file.parent,".modporter-facing-", ".stage")
                    try {
                        Files.writeString(temp,o.text)
                        Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(o.file,NOFOLLOW_LINKS))
                        require(o.file.toRealPath()==o.file && Files.readAllBytes(o.file).contentEquals(o.snapshot))
                        atomicInstaller(temp,o.file)
                        edits += o.changes
                        o.match.accept()
                    } finally { Files.deleteIfExists(temp) }
                }
            } else {
                outputs.forEach { edits += it.changes; it.match.accept() }
            }
        } catch (failure: Exception) {
            errors += failure.message ?: failure.javaClass.simpleName
        }
        return execution.recordIn(PassResult(name,edits,errors=errors))
    }


    internal data class Plan(
        val tokens: List<Forge1122NativePlayerPositionAlias.Rename>,
        val held: List<String>,
        val callCount: Int = 0,
        val methods: Map<Int,AbiMethod> = emptyMap(),
    )
    internal fun plan(unit: CompilationUnit): Plan {
        val tokens=mutableListOf<Forge1122NativePlayerPositionAlias.Rename>()
        val expected=linkedMapOf<Int,AbiMethod>()
        fun edit(span: Range, from: String, to: String){tokens+=Forge1122NativePlayerPositionAlias.Rename(span,from,to)}
        fun hold(reason: String)=Plan(emptyList(),listOf(reason))
        val imported=unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString==OLD }
        if (unit.imports.any { it.nameAsString.startsWith("$OLD.") ||
                it.isAsterisk && it.nameAsString in setOf(OLD,OLD.substringBeforeLast('.')) })
            return hold("legacy facing wildcard, nested or static import has no narrow scalar proof")
        if (imported==null) {
            if (OLD in unit.toString()) return hold("qualified native facing source requires explicit source binding")
            return Plan(emptyList(),emptyList())
        }
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("Direction","EnumFacing") } ||
            unit.imports.any { !it.isAsterisk && it.nameAsString.endsWith(".Direction") } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString=="Direction" } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString=="Direction" })
            return hold("native facing type has a local or existing target name collision")
        if (unit.findAll(StringLiteralExpr::class.java).any {it.asString()==OLD} ||
            unit.findAll(MethodReferenceExpr::class.java).isNotEmpty()) return hold("reflective or referenced facing type requires proof")
        if (unit.findAll(FieldAccessExpr::class.java).any { field ->
                field.nameAsString in SHARED_ARRAYS &&
                    (field.scope.toString() in setOf("EnumFacing",OLD) ||
                        runCatching { field.scope.calculateResolvedType().describe() }.getOrNull()==OLD)
            }) return hold("legacy facing shared array identity escapes; a clone is not equivalent")
        fun localFacing(variable: VariableDeclarator?): Boolean =
            variable?.parentNode?.orElse(null) is VariableDeclarationExpr &&
                runCatching { variable!!.type.resolve().describe() }.getOrNull()==OLD
        fun consumedInCheckedScope(expr: Expression): Boolean {
            var node=expr
            while (node.parentNode.orElse(null) is EnclosedExpr) node=node.parentNode.get() as EnclosedExpr
            val parent=node.parentNode.orElse(null)
            if (parent is VariableDeclarator) return localFacing(parent) && parent.initializer.orElse(null)===node
            if (parent is MethodCallExpr && parent.scope.orElse(null)===node) {
                val resolved=runCatching { parent.resolve() }.getOrNull()
                return resolved is JavassistMethodDeclaration && API.any { it.matches(resolved) }
            }
            return false
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter {it.nameAsString=="EnumFacing"}) {
            val owner=runCatching {type.resolve().asReferenceType().qualifiedName}.getOrNull()
            val variable=type.parentNode.orElse(null) as? VariableDeclarator
            if (owner!=OLD || type.scope.isPresent || variable?.type !== type || !localFacing(variable))
                return hold("native facing type is not a proved unqualified local scalar")
            edit(type.name.range.orElseThrow(),"EnumFacing","Direction")
        }
        for (n in unit.findAll(NameExpr::class.java)) {
            val value=runCatching { n.resolve() }.getOrNull()
            if (n.nameAsString!="EnumFacing") {
                if (runCatching { value?.type?.describe() }.getOrNull()==OLD && !consumedInCheckedScope(n))
                    return hold("native facing value escapes the proved scalar scope")
                continue
            }
            if (value!=null) return hold("an authored value shadows the native facing type name")
            val p=n.parentNode.orElse(null)
            when(p) {
                is FieldAccessExpr -> {
                    if (p.scope!==n || p.nameAsString !in CONSTANTS) {
                        if (p.nameAsString in SHARED_ARRAYS) return hold("legacy facing shared array identity escapes; a clone is not equivalent")
                        return hold("unsupported native facing enum field")
                    }
                    val field=runCatching { p.resolve() }.getOrNull()
                    if (field==null || !field.isEnumConstant || field.type.asReferenceType().qualifiedName!=OLD)
                        return hold("enum field owner could not be proved")
                    if (!consumedInCheckedScope(p)) return hold("native facing enum constant escapes the proved scalar scope")
                }
                is MethodCallExpr -> {
                    val method=runCatching { p.resolve() }.getOrNull()
                    if (p.scope.orElse(null)!==n || method !is JavassistMethodDeclaration ||
                        !method.isStatic || API.none { it.matches(method) })
                        return hold("native facing static method owner or descriptor is unsupported")
                }
                else -> return hold("native facing static qualifier is unsupported")
            }
            edit(n.name.range.orElseThrow(),"EnumFacing","Direction")
        }
        for (f in unit.findAll(FieldAccessExpr::class.java)) {
            if (f.scope.toString()==OLD) return hold("qualified native facing field requires explicit source binding")
            val enumScope=runCatching { f.scope.calculateResolvedType().describe() }.getOrNull()==OLD
            if (enumScope && f.nameAsString in SHARED_ARRAYS)
                return hold("legacy facing shared array identity escapes; a clone is not equivalent")
            if (runCatching { f.calculateResolvedType().describe() }.getOrNull()==OLD && !consumedInCheckedScope(f))
                return hold("native facing field escapes the proved scalar scope")
        }
        val calls=unit.findAll(MethodCallExpr::class.java)
        for ((ordinal,c) in calls.withIndex()) {
            val source=runCatching {c.resolve()}.getOrNull()
            val receiver=c.scope.orElse(null)
            if (receiver?.toString()==OLD) return hold("qualified native facing method requires explicit source binding")
            if (source?.declaringType()?.qualifiedName!=OLD) {
                val receiverOwner=receiver?.let { runCatching {it.calculateResolvedType().describe()}.getOrNull() }
                if (receiverOwner==OLD || runCatching {c.calculateResolvedType().describe()}.getOrNull()==OLD)
                    return hold("unproved call on or producing a native facing receiver")
                continue
            }
            if (source !is JavassistMethodDeclaration) return hold("native facing method is not attributed to the pinned jar")
            val matched=API.singleOrNull {it.matches(source)} ?: return hold("unsupported native enum call: "+source.name)
            if (matched.returns==OLD && !consumedInCheckedScope(c))
                return hold("native facing method result escapes the proved scalar scope")
            expected[ordinal]=matched
            if (matched.old!=matched.target) edit(c.name.range.orElseThrow(),matched.old,matched.target)
        }
        edit(imported.name.range.orElseThrow(),OLD,NEW)
        return Plan(tokens,emptyList(),calls.size,expected)
    }

    private fun verifiedTarget(unit: CompilationUnit, plan: Plan): Boolean {
        // The symbol solver can prefer an explicit import over an inherited nested type, unlike javac.
        // Establish a closed, collision-free lexical hierarchy before trusting individual postimage attributions.
        if (!collisionFreeTargetScope(unit)) return false
        val calls=unit.findAll(MethodCallExpr::class.java)
        if (calls.size!=plan.callCount) return false
        for ((ordinal,expected) in plan.methods) {
            val method=runCatching {calls[ordinal].resolve()}.getOrNull()
            if (method !is JavassistMethodDeclaration || !expected.matches(method,true)) return false
        }
        for (t in unit.findAll(ClassOrInterfaceType::class.java).filter {it.nameAsString=="Direction"}) {
            val bound=runCatching {t.resolve().asReferenceType().typeDeclaration.orElse(null)}.getOrNull()
            if (bound !is com.github.javaparser.symbolsolver.javassistmodel.JavassistEnumDeclaration ||
                bound.qualifiedName!=NEW) return false
        }
        for (n in unit.findAll(NameExpr::class.java).filter {it.nameAsString=="Direction"}) {
            if (runCatching {n.resolve()}.isSuccess) return false
            when (val parent=n.parentNode.orElse(null)) {
                is FieldAccessExpr -> {
                    val field=runCatching {parent.resolve()}.getOrNull()
                    if (field==null || !field.isEnumConstant ||
                        runCatching {field.type.asReferenceType().qualifiedName}.getOrNull()!=NEW) return false
                }
                is MethodCallExpr -> {
                    val method=runCatching {parent.resolve()}.getOrNull()
                    if (method !is JavassistMethodDeclaration || !method.isStatic ||
                        API.none {it.matches(method,true)}) return false
                }
                else -> return false
            }
        }
        return true
    }

    private fun collisionFreeTargetScope(unit: CompilationUnit): Boolean {
        if (unit.imports.any {it.isStatic && it.isAsterisk} ||
            unit.findAll(VariableDeclarator::class.java).any {it.nameAsString=="Direction"} ||
            unit.findAll(com.github.javaparser.ast.body.Parameter::class.java).any {it.nameAsString=="Direction"} ||
            unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any {it.nameAsString=="Direction"} ||
            unit.findAll(ObjectCreationExpr::class.java).any {it.anonymousClassBody.isPresent}) return false
        return runCatching {
            val visited=mutableSetOf<String>()
            val queue=java.util.ArrayDeque<com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration>()
            unit.findAll(TypeDeclaration::class.java).forEach { queue.add(it.resolve()) }
            while (queue.isNotEmpty()) {
                val declaration=queue.removeFirst()
                val owner=declaration.qualifiedName
                if (!visited.add(owner) || owner=="java.lang.Object") continue
                if (declaration.declaredFields.any {it.name=="Direction"} ||
                    declaration.internalTypes().any {it.name=="Direction"}) return false
                declaration.getAncestors(false).forEach { ancestor ->
                    queue.add(ancestor.typeDeclaration.orElseThrow())
                }
            }
            true
        }.getOrDefault(false)
    }

    internal data class AbiMethod(
        val old: String,
        val target: String,
        val static: Boolean,
        val parameters: List<String>,
        val returns: String,
    ) {
        fun matches(method: ResolvedMethodDeclaration, targetSide: Boolean=false): Boolean {
            val newOwner=if(targetSide) NEW else OLD
            fun canonical(label: String)=label.replace(OLD,newOwner)
            return method.declaringType().qualifiedName==newOwner &&
                method.name==(if(targetSide) target else old) && method.isStatic==static &&
                method.accessSpecifier()==com.github.javaparser.ast.AccessSpecifier.PUBLIC &&
                method.numberOfParams==parameters.size &&
                parameters.indices.all { method.getParam(it).type.describe()==canonical(parameters[it]) } &&
                method.returnType.describe()==canonical(returns)
        }
    }


    private fun proveStockClassEntry(path: Path, owner: String) {
        java.util.jar.JarFile(path.toFile()).use { jar ->
            require(jar.manifest?.mainAttributes?.getValue(java.util.jar.Attributes.Name.CLASS_PATH)==null)
            val classFile=owner.replace('.','/')+".class"
            require(jar.stream().filter { it.name==classFile }.count()==1L) {
                "Expected exactly one stock facing owner: $owner"
            }
        }
    }

    private fun sha(p: Path): String {
        val d=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(p,NOFOLLOW_LINKS).use { input ->
            val buf=ByteArray(65536);while (true) {val n=input.read(buf);if(n<0)break;d.update(buf,0,n)}
        }
        return HexFormat.of().formatHex(d.digest())
    }
    private companion object {
        const val RULE_ID="forge1122-1165.facing-enum-native"
        const val OLD="net.minecraft.util.EnumFacing"
        const val NEW="net.minecraft.util.Direction"
        val CONSTANTS=listOf("DOWN","UP","NORTH","SOUTH","WEST","EAST")
        val SHARED_ARRAYS=setOf("VALUES","HORIZONTALS")
        val API=listOf(
            AbiMethod("getFrontOffsetX","getXOffset",false,emptyList(),"int"),
            AbiMethod("getFrontOffsetY","getYOffset",false,emptyList(),"int"),
            AbiMethod("getFrontOffsetZ","getZOffset",false,emptyList(),"int"),
            AbiMethod("getIndex","getIndex",false,emptyList(),"int"),
            AbiMethod("getHorizontalIndex","getHorizontalIndex",false,emptyList(),"int"),
            AbiMethod("getOpposite","getOpposite",false,emptyList(),OLD),
            AbiMethod("getName","getString",false,emptyList(),"java.lang.String"),
            AbiMethod("getHorizontal","byHorizontalIndex",true,listOf("int"),OLD),
        )
        val PINS=setOf("4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8")
    }
}
