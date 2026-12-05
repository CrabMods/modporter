package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.ArrayCreationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.IdentityHashMap

/**
 * Transports the exact generated 1.21.1 `PathPackResources` subclass used by mods which expose a directory inside their
 * own [IModFile] as a pack. FML 11 removed `IModFile.findResource`; its public replacement is the mod file's complete
 * `JarContents`. The generated pack adapter addresses that content by prefix and never selects a content root, so a
 * composite/filtered mod file keeps all of its roots and their native precedence.
 *
 * This family is deliberately source-bound. It accepts only the generated compat parent, constructor, dead `resolve`
 * override and construction closure proven below. A source subclass, anonymous subclass, constructor reference,
 * dynamic/non-canonical prefix, inherited `root()`/`resolve()` call, another `IModFile.findResource` use, or any custom
 * path implementation fails before an action mutates an AST. Unrelated fields, metadata overrides and pack behavior in
 * the concrete subclass are retained byte-for-byte by the lexical printer.
 */
internal class Neo2612ModFilePacks(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver) {
    private data class FieldKey(val owner: String, val name: String)
    private data class Candidate(
        val unit: CompilationUnit,
        val type: ClassOrInterfaceDeclaration,
        val qualifiedName: String,
        val constructor: ConstructorDeclaration,
        val invocation: ExplicitConstructorInvocationStmt,
        val legacyCall: MethodCallExpr?,
        val resolve: MethodDeclaration?,
        val modFileParameter: String,
        val sourcePathParameter: String,
        val alreadyTransported: Boolean
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val printed = IdentityHashMap<CompilationUnit, Boolean>()
    private val owner = Neo2612ModMetadata.supportOwner(project)
    private val legacyParent get() = "com.modporter.generated.${requireNotNull(owner)}.compat.PathPackResources"
    private val legacySupplier get() = "com.modporter.generated.${requireNotNull(owner)}.compat.LegacyPackResourcesSupplier"
    private val helper get() = "com.modporter.generated.${requireNotNull(owner)}.v2612.resource.LegacyModFilePackResources"
    private var helperUsed = false
    private val candidates = mutableListOf<Candidate>()

    fun hasCandidates(): Boolean = candidates.isNotEmpty()

    init {
        if (owner != null) {
        val classes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        val declarationsByName = classes.mapNotNull { declaration -> resolved(declaration)?.qualifiedName?.let { it to declaration } }.toMap()
        val source = classes.filter { declaration -> declaration.extendedTypes.singleOrNull()?.let(::qualified) == legacyParent }
        val transported = classes.filter { declaration -> declaration.extendedTypes.singleOrNull()?.let(::qualified) == helper }
        val recognized = (source + transported).toIdentitySet()
        for (declaration in classes) {
            val parent = declaration.extendedTypes.singleOrNull() ?: continue
            if (declaration !in recognized && parent.nameAsString in setOf("PathPackResources", "LegacyModFilePackResources") &&
                declaration.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("findResource", "getContents") }) {
                throw IllegalArgumentException("Cannot bind possible mod-file pack owner ${declaration.nameAsString}")
            }
        }
        require(source.isEmpty() || transported.isEmpty()) { "Legacy and transported mod-file pack resources are both present" }
        if (source.isNotEmpty()) validateLegacyParent(declarationsByName[legacyParent], source)

        source.forEach { declaration -> candidates += bindSource(declaration) }
        transported.forEach { declaration -> candidates += bindTransported(declaration) }
        if (candidates.isNotEmpty()) {
            val candidateNames = candidates.map { it.qualifiedName }.toSet()
            requireNoSubclasses(classes, units, candidateNames)
            validatePinnedSupplierSource(units)
            validateConstructions(units, candidateNames)
            validateTypeClosure(units, candidateNames)
            validatePathApiClosure(units, candidateNames)
            validateFindResourceClosure(units)

            for (candidate in candidates) {
                helperUsed = true
                if (candidate.alreadyTransported) continue
                actions.getOrPut(candidate.unit) { mutableListOf() } += {
                    check(candidate.type.findCompilationUnit().orElse(null) === candidate.unit) {
                        "Mod-file pack owner left its source unit: ${candidate.qualifiedName}"
                    }
                    candidate.type.extendedTypes[0] = StaticJavaParser.parseClassOrInterfaceType(helper)
                    val replacement = MethodCallExpr(NameExpr(candidate.modFileParameter), "getContents")
                    check(candidate.legacyCall!!.replace(replacement)) { "Legacy findResource call left its constructor" }
                    candidate.invocation.arguments.add(NameExpr(candidate.sourcePathParameter))
                    check(candidate.type.members.remove(candidate.resolve!!)) { "Legacy resolve override left its owner" }
                }
            }
        }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()

    fun printed(unit: CompilationUnit, text: String): String {
        val owned = candidates.filter { it.unit === unit }
        if (owned.isEmpty()) return text
        require(printed.put(unit, true) == null) { "Mod-file pack source was printed more than once" }
        val reparsed = StaticJavaParser.parse(text)
        for (candidate in owned) {
            val declaration = reparsed.findAll(ClassOrInterfaceDeclaration::class.java)
                .singleOrNull { it.nameAsString == candidate.type.nameAsString }
                ?: throw IllegalArgumentException("Printed mod-file pack owner is missing: ${candidate.qualifiedName}")
            require(declaration.extendedTypes.singleOrNull()?.toString() == helper) {
                "Printed mod-file pack owner does not extend $helper: ${candidate.qualifiedName}"
            }
            require(declaration.methods.none { it.nameAsString == "resolve" && it.parameters.singleOrNull()?.isVarArgs == true }) {
                "Printed mod-file pack owner retained its obsolete Path resolve override: ${candidate.qualifiedName}"
            }
            require(declaration.findAll(MethodCallExpr::class.java).none { it.nameAsString == "findResource" }) {
                "Printed mod-file pack owner retained IModFile.findResource: ${candidate.qualifiedName}"
            }
            val ctor = declaration.constructors.single { it.parameters.size == 3 }
            val invocation = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                ?: throw IllegalArgumentException("Printed mod-file pack constructor lost its super invocation: ${candidate.qualifiedName}")
            require(invocation.arguments.size == 4 && (invocation.getArgument(2) as? MethodCallExpr)?.nameAsString == "getContents" &&
                (invocation.getArgument(3) as? NameExpr)?.nameAsString == candidate.sourcePathParameter) {
                "Printed mod-file pack constructor does not carry JarContents plus its source prefix: ${candidate.qualifiedName}"
            }
        }
        return text
    }

    fun generated(): Map<Path, String> = if (!helperUsed) emptyMap() else mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            resource("LegacyModFilePackResources.java.template").replace("@PACKAGE@", helper.substringBeforeLast('.'))
    )

    fun notes(): List<ReportNote> = if (!helperUsed) emptyList() else listOf(
        ReportNote(
            "Mod-file pack JarContents transport",
            "Transported ${candidates.size} exact generated PathPackResources subclass(es) from removed IModFile.findResource paths to the complete FML 11 JarContents plus a canonical pack prefix. The referenced LegacyPackResourcesSupplier must match the reviewed SHA-256 after binding its generated package. All other source bytes remain part of the comparison. The adapter visits JarContents directly, retains listed resources, preserves hidden packs and leaves the mod file open. It keeps the 1.21.1 PathPackResources prefix boundary, exact-file listing and invalid-path rejection. Native FML composite/filter precedence and Minecraft pack loading still require runtime acceptance."
        ),
        ReportNote(
            "Mod-file pack source pins",
            "Fixed source ModFilePackResources.java 8f649afef912c769b2d6bff587370201c0571c5331676e6df9783fce05b1cae0, generated PathPackResources.java 2ccba30041399f80cfdb4b24f9ca3bd4fc5a9e4ec996439850d9dcf583f6667e and LegacyPackResourcesSupplier.java 5dc09fdac19539e3ee7042e243f1a25ef64b9d5d24b808d5d294b35e7bb18f5e. Old PathPackResources source entry 2ca816f0f9f344d8a31fef50575cdee598b3ad19f9dfd461dd5c9be0b26b3cea; FML 4.0.42 IModFile.class 88f884a219df3873ea4803311922cb86ba3eff39654be73d69d0783dacabbb8a and ModFile.class e1fcf32e78e15c631ab22ff466a85d4f54d310ab44b9f490ca364e2fe83ef784. Target AbstractPackResources source aeeed4ba4c5863c9f71259db0b813410884a7cc37a2bb0b4df0b7dba4e09a12e, PackResources source dd69b9a9ec77ff697f022e31c5c372e3837edc7dd1cd1f7a310937322128bba2, NeoForge JarContentsPackResources source 7d081c41500a8380d08aa937c5dccd105bd62346ffe04cd558d566e8bcbc291d, FML 11.0.15 IModFile.class 92706f60ebdd81e31f85db6f5ecf8b18971c5ae6bba5927044c7a71d0552c294 and JarContents.class 916766e2b71d30dd5d59bd236065e9218b47591a33d7f8259d23a13cb3b18082."
        )
    )

    private fun bindSource(type: ClassOrInterfaceDeclaration): Candidate {
        val resolved = requireNotNull(resolved(type)) { "Cannot bind possible mod-file pack owner ${type.nameAsString}" }
        require(!type.isInterface && !type.isAbstract && type.extendedTypes.size == 1) {
            "Mod-file pack owner must be one concrete direct PathPackResources subclass: ${resolved.qualifiedName}"
        }
        val constructor = canonicalConstructor(type, resolved)
        val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            ?: throw IllegalArgumentException("Mod-file pack constructor must begin with super(...): ${resolved.qualifiedName}")
        require(!invocation.isThis && invocation.arguments.size == 3 && invocation.getArgument(1) is BooleanLiteralExpr &&
            invocation.getArgument(1).asBooleanLiteralExpr().value) {
            "Mod-file pack constructor must call super(id, true, modFile.findResource(sourcePath)): ${resolved.qualifiedName}"
        }
        val modParameter = constructor.getParameter(1).nameAsString
        val sourceParameter = constructor.getParameter(2).nameAsString
        require((invocation.getArgument(0) as? NameExpr)?.nameAsString == constructor.getParameter(0).nameAsString) {
            "Mod-file pack constructor changes its pack id before super: ${resolved.qualifiedName}"
        }
        val legacyCall = invocation.getArgument(2) as? MethodCallExpr
            ?: throw IllegalArgumentException("Mod-file pack constructor has no findResource call: ${resolved.qualifiedName}")
        require(legacyCall.nameAsString == "findResource" && legacyCall.arguments.size == 1 &&
            (legacyCall.scope.orElse(null) as? NameExpr)?.nameAsString == modParameter &&
            (legacyCall.getArgument(0) as? NameExpr)?.nameAsString == sourceParameter && isModFileFindResource(legacyCall)) {
            "Mod-file pack constructor is not the exact IModFile.findResource(sourcePath) transport: ${resolved.qualifiedName}"
        }
        val fields = canonicalFields(type, resolved, constructor)
        val resolve = type.methods.singleOrNull { it.nameAsString == "resolve" }
            ?: throw IllegalArgumentException("Mod-file pack owner has no single canonical resolve override: ${resolved.qualifiedName}")
        validateResolve(resolve, fields.first, fields.second, resolved)
        require(resolve.allContainedComments.isEmpty() && resolve.comment.isEmpty && resolve.orphanComments.isEmpty()) {
            "Comments on the removed resolve override cannot be relocated source-stably: ${resolved.qualifiedName}"
        }
        return Candidate(type.findCompilationUnit().orElseThrow(), type, resolved.qualifiedName, constructor, invocation, legacyCall,
            resolve, modParameter, sourceParameter, false)
    }

    private fun bindTransported(type: ClassOrInterfaceDeclaration): Candidate {
        val resolved = requireNotNull(resolved(type)) { "Cannot bind transported mod-file pack owner ${type.nameAsString}" }
        require(!type.isInterface && !type.isAbstract && type.extendedTypes.size == 1) {
            "Transported mod-file pack owner must remain one concrete direct helper subclass: ${resolved.qualifiedName}"
        }
        val constructor = canonicalConstructor(type, resolved)
        canonicalFields(type, resolved, constructor)
        val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            ?: throw IllegalArgumentException("Transported mod-file pack constructor must begin with super(...): ${resolved.qualifiedName}")
        val modParameter = constructor.getParameter(1).nameAsString
        val sourceParameter = constructor.getParameter(2).nameAsString
        val contents = invocation.arguments.getOrNull(2) as? MethodCallExpr
        require(!invocation.isThis && invocation.arguments.size == 4 &&
            (invocation.getArgument(0) as? NameExpr)?.nameAsString == constructor.getParameter(0).nameAsString &&
            invocation.getArgument(1) is BooleanLiteralExpr && invocation.getArgument(1).asBooleanLiteralExpr().value &&
            contents != null && contents.nameAsString == "getContents" && contents.arguments.isEmpty() &&
            (contents.scope.orElse(null) as? NameExpr)?.nameAsString == modParameter &&
            (invocation.getArgument(3) as? NameExpr)?.nameAsString == sourceParameter) {
            "Transported mod-file pack constructor differs from super(id, true, modFile.getContents(), sourcePath): ${resolved.qualifiedName}"
        }
        require(type.methods.none { it.nameAsString == "resolve" && it.parameters.singleOrNull()?.isVarArgs == true }) {
            "Transported mod-file pack owner retained a Path resolve override: ${resolved.qualifiedName}"
        }
        return Candidate(type.findCompilationUnit().orElseThrow(), type, resolved.qualifiedName, constructor, invocation, null,
            null, modParameter, sourceParameter, true)
    }

    private fun canonicalConstructor(type: ClassOrInterfaceDeclaration, resolved: ResolvedReferenceTypeDeclaration): ConstructorDeclaration {
        val matching = type.constructors.filter { constructor ->
            constructor.parameters.size == 3 && parameterTypes(constructor) == listOf(STRING, MOD_FILE, STRING)
        }
        require(matching.size == 1 && type.constructors.size == 1) {
            "Mod-file pack owner needs exactly one (String, IModFile, String) constructor: ${resolved.qualifiedName}"
        }
        return matching.single()
    }

    private fun canonicalFields(type: ClassOrInterfaceDeclaration, resolved: ResolvedReferenceTypeDeclaration,
                                constructor: ConstructorDeclaration): Pair<FieldKey, FieldKey> {
        val modFields = type.fields.flatMap { it.variables }.filter { variable -> describe(variable.type) == MOD_FILE }
        val sourceFields = type.fields.flatMap { it.variables }.filter { variable -> describe(variable.type) == STRING }
        require(modFields.size == 1 && sourceFields.size == 1) {
            "Mod-file pack owner needs one IModFile field and one String source-path field: ${resolved.qualifiedName}"
        }
        for (variable in listOf(modFields.single(), sourceFields.single())) {
            val field = variable.parentNode.orElse(null) as? FieldDeclaration
            require(field != null && field.isProtected && field.isFinal && !field.isStatic && field.variables.size == 1 && variable.initializer.isEmpty) {
                "Mod-file pack transport fields must remain protected final instance fields: ${resolved.qualifiedName}.${variable.nameAsString}"
            }
        }
        val modKey = key(modFields.single())
        val sourceKey = key(sourceFields.single())
        val expected = mapOf(modKey to constructor.getParameter(1).nameAsString, sourceKey to constructor.getParameter(2).nameAsString)
        require(constructor.body.statements.size == 3) {
            "Mod-file pack constructor must contain only super plus both transport assignments: ${resolved.qualifiedName}"
        }
        val assignments = constructor.body.statements.drop(1).map { statement ->
            (statement as? ExpressionStmt)?.expression as? AssignExpr
                ?: throw IllegalArgumentException("Mod-file pack constructor has non-canonical transport state: ${resolved.qualifiedName}")
        }
        require(assignments.all { assignment ->
            assignment.operator == AssignExpr.Operator.ASSIGN && fieldKey(assignment.target)?.let { target ->
                (assignment.value as? NameExpr)?.nameAsString == expected[target]
            } == true
        } && assignments.mapNotNull { fieldKey(it.target) }.toSet() == expected.keys) {
            "Mod-file pack constructor does not assign both transport fields directly: ${resolved.qualifiedName}"
        }
        return modKey to sourceKey
    }

    private fun validateResolve(method: MethodDeclaration, modField: FieldKey, sourceField: FieldKey,
                                owner: ResolvedReferenceTypeDeclaration) {
        require(method.isProtected && !method.isStatic && !method.isAbstract && method.type.resolve().describe() == PATH &&
            method.parameters.size == 1 && method.getParameter(0).isVarArgs && describe(method.getParameter(0).type) == STRING &&
            method.annotations.count { it.nameAsString in setOf("Override", "java.lang.Override") } == 1) {
            "Mod-file pack resolve override has the wrong signature: ${owner.qualifiedName}"
        }
        val paths = method.getParameter(0).nameAsString
        val statements = method.body.orElseThrow().statements
        require(statements.size == 4) { "Mod-file pack resolve override is not the canonical four-statement join: ${owner.qualifiedName}" }
        val declaration = (statements[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr
            ?: throw IllegalArgumentException("Mod-file pack resolve has no String[] join buffer: ${owner.qualifiedName}")
        val buffer = declaration.variables.singleOrNull()
            ?: throw IllegalArgumentException("Mod-file pack resolve has an ambiguous join buffer: ${owner.qualifiedName}")
        val creation = buffer.initializer.orElse(null) as? ArrayCreationExpr
        val length = creation?.levels?.singleOrNull()?.dimension?.orElse(null) as? BinaryExpr
        require(describe(buffer.type) == "$STRING[]" && creation?.elementType?.let(::describe) == STRING &&
            length?.operator == BinaryExpr.Operator.PLUS && isLength(length.left, paths) && isOne(length.right)) {
            "Mod-file pack resolve does not allocate paths.length + 1: ${owner.qualifiedName}"
        }
        val prefix = (statements[1] as? ExpressionStmt)?.expression as? AssignExpr
        val prefixTarget = prefix?.target as? ArrayAccessExpr
        require(prefix != null && prefixTarget != null && prefix.operator == AssignExpr.Operator.ASSIGN &&
            (prefixTarget.name as? NameExpr)?.nameAsString == buffer.nameAsString &&
            isZero(prefixTarget.index) && fieldKey(prefix.value) == sourceField) {
            "Mod-file pack resolve does not prepend its source path: ${owner.qualifiedName}"
        }
        val copy = (statements[2] as? ExpressionStmt)?.expression as? MethodCallExpr
        require(copy != null && copy.arguments.size == 5 && isMethod(copy, "arraycopy", SYSTEM) &&
            isName(copy.getArgument(0), paths) && isZero(copy.getArgument(1)) && isName(copy.getArgument(2), buffer.nameAsString) &&
            isOne(copy.getArgument(3)) && isLength(copy.getArgument(4), paths)) {
            "Mod-file pack resolve does not append path segments with System.arraycopy: ${owner.qualifiedName}"
        }
        val returned = (statements[3] as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
        require(returned != null && returned.nameAsString == "findResource" && returned.arguments.size == 1 &&
            fieldKey(returned.scope.orElse(null)) == modField && isName(returned.getArgument(0), buffer.nameAsString) &&
            isModFileFindResource(returned)) {
            "Mod-file pack resolve does not return modFile.findResource(joinedPaths): ${owner.qualifiedName}"
        }
    }

    private fun validateLegacyParent(parent: ClassOrInterfaceDeclaration?, users: List<ClassOrInterfaceDeclaration>) {
        require(parent != null && !parent.isInterface && !parent.isAbstract &&
            parent.extendedTypes.singleOrNull()?.let(::qualified) == VANILLA_PATH_PACK) {
            "Cannot bind the generated PathPackResources parent of ${users.first().nameAsString}"
        }
        val resolved = requireNotNull(resolved(parent)) { "Cannot resolve generated parent $legacyParent" }
        require(resolved.qualifiedName == legacyParent) { "Generated PathPackResources owner differs from $legacyParent" }
        require(parent.members.none { it is InitializerDeclaration }) {
            "Generated $legacyParent adds initializer behavior which the transport would bypass"
        }

        val fields = parent.fields.flatMap { it.variables }
        require(fields.size == 2 && fields.count { describe(it.type) == "boolean" } == 1 &&
            fields.count { describe(it.type) == PATH } == 1) {
            "Generated $legacyParent no longer has exactly its canonical hidden/path state"
        }
        for (variable in fields) {
            val declaration = variable.parentNode.orElse(null) as? FieldDeclaration
            require(declaration != null && declaration.isPrivate && declaration.isFinal && !declaration.isStatic &&
                declaration.variables.size == 1 && variable.initializer.isEmpty) {
                "Generated $legacyParent state must remain private final uninitialized instance state"
            }
        }
        val hiddenKey = key(fields.single { describe(it.type) == "boolean" })
        val rootKey = key(fields.single { describe(it.type) == PATH })

        require(parent.constructors.size == 3) { "Generated $legacyParent no longer has its three canonical constructors" }
        val stringConstructor = parent.constructors.singleOrNull {
            parameterTypes(it) == listOf(STRING, "boolean", PATH)
        } ?: throw IllegalArgumentException("Generated $legacyParent lost its (String, boolean, Path) constructor")
        val locationConstructor = parent.constructors.singleOrNull {
            parameterTypes(it) == listOf(PACK_LOCATION_INFO, PATH)
        } ?: throw IllegalArgumentException("Generated $legacyParent lost its (PackLocationInfo, Path) constructor")
        val terminalConstructor = parent.constructors.singleOrNull {
            parameterTypes(it) == listOf(PACK_LOCATION_INFO, "boolean", PATH)
        } ?: throw IllegalArgumentException("Generated $legacyParent lost its terminal constructor")
        validateParentStringConstructor(stringConstructor)
        validateParentLocationConstructor(locationConstructor)
        validateParentTerminalConstructor(terminalConstructor, hiddenKey, rootKey)

        require(parent.methods.map { it.nameAsString }.sorted() == listOf("isHidden", "resolve", "root")) {
            "Generated $legacyParent adds inherited behavior which a JarContents transport cannot preserve"
        }
        val hidden = parent.methods.single { it.nameAsString == "isHidden" }
        require(hidden.isPublic && hidden.parameters.isEmpty() && describe(hidden.type) == "boolean" &&
            hidden.annotations.count { it.nameAsString in setOf("Override", "java.lang.Override") } == 1 &&
            returnsField(hidden, hiddenKey)) {
            "Generated $legacyParent has a non-canonical hidden-pack override"
        }
        val root = parent.methods.single { it.nameAsString == "root" }
        require(root.isPublic && root.parameters.isEmpty() && describe(root.type) == PATH && returnsField(root, rootKey)) {
            "Generated $legacyParent has a non-canonical root() surface"
        }
        validateParentResolve(parent.methods.single { it.nameAsString == "resolve" }, rootKey, resolved)
    }

    private fun validateParentStringConstructor(constructor: ConstructorDeclaration) {
        val parameters = constructor.parameters
        val invocation = constructor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt
        val location = invocation?.arguments?.getOrNull(0) as? ObjectCreationExpr
        val title = location?.arguments?.getOrNull(1) as? MethodCallExpr
        val source = location?.arguments?.getOrNull(2) as? FieldAccessExpr
        val known = location?.arguments?.getOrNull(3) as? MethodCallExpr
        require(constructor.isPublic && invocation != null && invocation.isThis && invocation.arguments.size == 3 &&
            location != null && qualified(location.type) == PACK_LOCATION_INFO && location.arguments.size == 4 &&
            isName(location.getArgument(0), parameters[0].nameAsString) &&
            title != null && isMethod(title, "literal", COMPONENT) && title.arguments.singleOrNull()?.let {
                isName(it, parameters[0].nameAsString)
            } == true &&
            source != null && source.nameAsString == "BUILT_IN" && source.scope.toString() == "PackSource" &&
            known != null && isMethod(known, "empty", OPTIONAL) && known.arguments.isEmpty() &&
            isName(invocation.getArgument(1), parameters[1].nameAsString) &&
            isName(invocation.getArgument(2), parameters[2].nameAsString)) {
            "Generated $legacyParent (String, boolean, Path) constructor is not the canonical PackLocationInfo delegation"
        }
    }

    private fun validateParentLocationConstructor(constructor: ConstructorDeclaration) {
        val invocation = constructor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt
        require(constructor.isPublic && invocation != null && invocation.isThis && invocation.arguments.size == 3 &&
            isName(invocation.getArgument(0), constructor.getParameter(0).nameAsString) &&
            invocation.getArgument(1) is BooleanLiteralExpr && !invocation.getArgument(1).asBooleanLiteralExpr().value &&
            isName(invocation.getArgument(2), constructor.getParameter(1).nameAsString)) {
            "Generated $legacyParent (PackLocationInfo, Path) constructor is not the canonical false-hidden delegation"
        }
    }

    private fun validateParentTerminalConstructor(constructor: ConstructorDeclaration, hiddenField: FieldKey, rootField: FieldKey) {
        val statements = constructor.body.statements
        val invocation = statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        val hidden = (statements.getOrNull(1) as? ExpressionStmt)?.expression as? AssignExpr
        val root = (statements.getOrNull(2) as? ExpressionStmt)?.expression as? AssignExpr
        require(constructor.isPublic && statements.size == 3 && invocation != null && !invocation.isThis &&
            invocation.arguments.size == 2 && isName(invocation.getArgument(0), constructor.getParameter(0).nameAsString) &&
            isName(invocation.getArgument(1), constructor.getParameter(2).nameAsString) &&
            hidden != null && hidden.operator == AssignExpr.Operator.ASSIGN && fieldKey(hidden.target) == hiddenField &&
            isName(hidden.value, constructor.getParameter(1).nameAsString) &&
            root != null && root.operator == AssignExpr.Operator.ASSIGN && fieldKey(root.target) == rootField &&
            isName(root.value, constructor.getParameter(2).nameAsString)) {
            "Generated $legacyParent terminal constructor no longer initializes only canonical parent state"
        }
    }

    private fun returnsField(method: MethodDeclaration, field: FieldKey): Boolean {
        val returned = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        return fieldKey(returned.expression.orElse(null)) == field
    }

    private fun validateParentResolve(method: MethodDeclaration, rootField: FieldKey, owner: ResolvedReferenceTypeDeclaration) {
        require(method.isProtected && !method.isStatic && !method.isAbstract && describe(method.type) == PATH &&
            method.parameters.size == 1 && method.getParameter(0).isVarArgs && describe(method.getParameter(0).type) == STRING) {
            "Generated $legacyParent has a non-canonical resolve surface"
        }
        val paths = method.getParameter(0).nameAsString
        val statements = method.body.orElseThrow().statements
        val declaration = (statements.getOrNull(0) as? ExpressionStmt)?.expression as? VariableDeclarationExpr
        val resolvedPath = declaration?.variables?.singleOrNull()
        val loop = statements.getOrNull(1) as? ForEachStmt
        val loopVariable = loop?.variable?.variables?.singleOrNull()
        val block = loop?.body as? BlockStmt
        val assignment = (block?.statements?.singleOrNull() as? ExpressionStmt)?.expression as? AssignExpr
        val resolveCall = assignment?.value as? MethodCallExpr
        val returned = (statements.getOrNull(2) as? ReturnStmt)?.expression?.orElse(null)
        require(statements.size == 3 && resolvedPath != null && describe(resolvedPath.type) == PATH &&
            fieldKey(resolvedPath.initializer.orElse(null)) == rootField &&
            loop != null && loopVariable != null && describe(loopVariable.type) == STRING && isName(loop.iterable, paths) &&
            assignment != null && assignment.operator == AssignExpr.Operator.ASSIGN &&
            isName(assignment.target, resolvedPath.nameAsString) && resolveCall != null &&
            isMethod(resolveCall, "resolve", PATH) &&
            (resolveCall.scope.orElse(null) as? NameExpr)?.nameAsString == resolvedPath.nameAsString &&
            resolveCall.arguments.singleOrNull()?.let { isName(it, loopVariable.nameAsString) } == true &&
            isName(returned, resolvedPath.nameAsString)) {
            "Generated ${owner.qualifiedName} resolve body is not the canonical root-segment walk"
        }
    }

    private fun validateConstructions(units: List<CompilationUnit>, candidateNames: Set<String>) {
        val candidateSimpleNames = candidates.map { it.type.nameAsString }.toSet()
        val constructions = mutableMapOf<String, Int>().withDefault { 0 }
        for (creation in units.flatMap { it.findAll(ObjectCreationExpr::class.java) }) {
            val resolvedOwner = runCatching { creation.resolve().declaringType().qualifiedName }
            val owner = resolvedOwner.getOrNull() ?: if (creation.type.nameAsString in candidateSimpleNames) {
                pinnedSupplierConstructionOwner(creation, candidateNames, resolvedOwner.exceptionOrNull())
            } else {
                null
            }
            if (owner !in candidateNames) continue
            require(creation.anonymousClassBody.isEmpty) { "Anonymous mod-file pack subclasses are not source-stable: $creation" }
            require(creation.arguments.size == 3) { "Mod-file pack construction has the wrong arity: $creation" }
            val prefix = creation.getArgument(2) as? StringLiteralExpr
                ?: throw IllegalArgumentException("Mod-file pack source prefix must be a literal: $creation")
            require(validPrefix(prefix.asString())) { "Mod-file pack source prefix is not canonical: ${prefix.asString()}" }
            validateCanonicalCaller(creation)
            val candidateOwner = requireNotNull(owner)
            constructions[candidateOwner] = constructions.getValue(candidateOwner) + 1
        }
        for (candidate in candidates) {
            if (constructions.getValue(candidate.qualifiedName) > 0) continue
            val name = candidate.type.nameAsString
            // A standalone library class can retain its constructor without inventing a supplier call.
            val referenced = units.any { unit ->
                unit.findAll(ClassOrInterfaceType::class.java).any { type ->
                    type.nameAsString == name && !isInsideType(type, candidate.qualifiedName) &&
                        qualified(type).let { it == null || it == candidate.qualifiedName }
                }
            }
            require(!referenced) {
                "Referenced mod-file pack owner has no proven canonical LegacyPackResourcesSupplier construction: ${candidate.qualifiedName}"
            }
        }
        for (reference in units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.filter { it.identifier == "new" }) {
            val scope = reference.scope as? com.github.javaparser.ast.expr.TypeExpr ?: continue
            val owner = runCatching { scope.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            require(owner !in candidateNames) { "Mod-file pack constructor references are not source-stable: $reference" }
        }
    }

    private fun pinnedSupplierConstructionOwner(creation: ObjectCreationExpr, candidateNames: Set<String>,
                                                  failure: Throwable?): String {
        require(failure is UnsupportedOperationException && failure.message == "Unknown node type: ObjectCreationExpr") {
            "Cannot bind possible mod-file pack construction: $creation"
        }
        require(creation.arguments.size == 3) { "Mod-file pack construction has the wrong arity: $creation" }
        val owner = qualified(creation.type)
            ?: throw IllegalArgumentException("Cannot bind possible mod-file pack construction type: $creation", failure)
        require(owner in candidateNames) { "Possible mod-file pack construction resolves to unexpected owner $owner: $creation" }
        val candidate = candidates.singleOrNull { it.qualifiedName == owner }
            ?: throw IllegalArgumentException("Possible mod-file pack construction has no unique bound owner $owner: $creation")
        require(candidate.type.constructors.singleOrNull() === candidate.constructor &&
            parameterTypes(candidate.constructor) == listOf(STRING, MOD_FILE, STRING)) {
            "Pinned supplier fallback lost the unique (String, IModFile, String) constructor proof: $creation"
        }
        validateCanonicalCaller(creation)
        val lambda = creation.findAncestor(LambdaExpr::class.java).orElse(null)
        val parameter = lambda?.parameters?.singleOrNull()
        require(parameter != null && parameter.type.isUnknownType && !parameter.isVarArgs && parameter.annotations.isEmpty()) {
            "Pinned supplier fallback requires one implicit unannotated Function<String, ...> parameter: $creation"
        }
        val modFileType = runCatching { creation.getArgument(1).calculateResolvedType().describe() }.getOrNull()
        require(modFileType == MOD_FILE) {
            "Pinned supplier fallback cannot prove the constructor's IModFile argument: $creation"
        }
        return owner
    }

    private fun validateCanonicalCaller(creation: ObjectCreationExpr) {
        val lambda = creation.findAncestor(LambdaExpr::class.java).orElse(null)
        val parameter = lambda?.parameters?.singleOrNull()
        val supplier = lambda?.parentNode?.orElse(null) as? ObjectCreationExpr
        val call = supplier?.parentNode?.orElse(null) as? MethodCallExpr
        require(lambda != null && lambda.expressionBody.orElse(null) === creation && parameter != null &&
            isName(creation.getArgument(0), parameter.nameAsString) && supplier != null &&
            qualified(supplier.type) == legacySupplier && supplier.arguments.singleOrNull() === lambda &&
            call != null && call.arguments.getOrNull(1) === supplier && isMethod(call, "readMetaAndCreate", PACK)) {
            "Mod-file pack construction is outside the proven LegacyPackResourcesSupplier/Pack.readMetaAndCreate closure: $creation"
        }
    }

    private fun validatePinnedSupplierSource(units: List<CompilationUnit>) {
        val expectedPackage = legacySupplier.substringBeforeLast('.')
        val expectedName = legacySupplier.substringAfterLast('.')
        val matching = units.filter { unit ->
            unit.packageDeclaration.map { it.nameAsString }.orElse("") == expectedPackage &&
                unit.types.any { it.nameAsString == expectedName }
        }
        require(matching.size == 1) {
            "The used $legacySupplier must have exactly one current source unit; found ${matching.size}"
        }
        val storage = matching.single().storage.orElse(null)
            ?: throw IllegalArgumentException("The used $legacySupplier has no bound source storage")
        val path = storage.path
        val bytes = runCatching { Files.readAllBytes(path) }.getOrElse { failure ->
            throw IllegalArgumentException("Cannot read the bound source bytes for $legacySupplier at $path", failure)
        }
        val packagePrefix = "package $expectedPackage;".toByteArray(Charsets.UTF_8)
        require(bytes.size >= packagePrefix.size && bytes.copyOfRange(0, packagePrefix.size).contentEquals(packagePrefix)) {
            "The used $legacySupplier source bytes differ from its generated package prefix"
        }
        // The first-hop generator changes only this package declaration for each owning mod.
        val reviewedPrefix = "package $PINNED_LEGACY_SUPPLIER_PACKAGE;".toByteArray(Charsets.UTF_8)
        val reviewedBytes = reviewedPrefix + bytes.copyOfRange(packagePrefix.size, bytes.size)
        val digest = MessageDigest.getInstance("SHA-256").digest(reviewedBytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        require(digest == PINNED_LEGACY_SUPPLIER_SHA256) {
            "The used $legacySupplier source bytes differ from the reviewed pin: $digest"
        }
        val declaration = matching.single().types.singleOrNull { it.nameAsString == expectedName } as? RecordDeclaration
        val factory = declaration?.parameters?.singleOrNull()
        require(declaration != null && factory != null && factory.nameAsString == "factory" &&
            factory.type.toString() == PINNED_SUPPLIER_FACTORY_TYPE &&
            declaration.implementedTypes.singleOrNull()?.toString() == "Pack.ResourcesSupplier") {
            "The pinned $legacySupplier no longer exposes the exact Function<String, ? extends PackResources> descriptor"
        }
    }
    private fun validateTypeClosure(units: List<CompilationUnit>, candidateNames: Set<String>) {
        val sensitive = setOf(legacyParent, VANILLA_PATH_PACK)
        for (type in units.flatMap { it.findAll(ClassOrInterfaceType::class.java) }) {
            val qualified = qualified(type)
            val enclosing = type.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val enclosingName = enclosing?.let(::resolved)?.qualifiedName
            val directSuper = enclosing?.extendedTypes?.any { it === type } == true
            val allowed = isInsideType(type, legacyParent) ||
                directSuper && enclosingName in candidateNames && qualified == legacyParent ||
                directSuper && enclosingName == legacyParent && qualified == VANILLA_PATH_PACK
            if (qualified in sensitive) {
                require(allowed) { "Source type observes removed PathPackResources inheritance: $type" }
            } else if (qualified == null && type.nameAsString == "PathPackResources") {
                require(allowed) { "Cannot bind unresolved possible PathPackResources type use: $type" }
            }
        }
        for (literal in units.flatMap { it.findAll(ClassExpr::class.java) }) {
            val name = describe(literal.type)
            require(name !in candidateNames && name !in sensitive) {
                "Class literal could reflect removed PathPackResources inheritance: $literal"
            }
        }
        for (call in units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { it.nameAsString in REFLECTION_METHODS }) {
            val declaration = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            val methodOwner = declaration?.declaringType()?.qualifiedName
            require(declaration != null && methodOwner !in REFLECTION_OWNERS) {
                "Reflection prevents proving the complete mod-file pack construction closure: $call"
            }
        }
    }

    private fun isInsideType(node: Node, qualifiedName: String): Boolean {
        var current = node.parentNode.orElse(null)
        while (current != null) {
            if (current is ClassOrInterfaceDeclaration && resolved(current)?.qualifiedName == qualifiedName) return true
            current = current.parentNode.orElse(null)
        }
        return false
    }

    private fun validatePathApiClosure(units: List<CompilationUnit>, candidateNames: Set<String>) {
        val owners = candidateNames + legacyParent + VANILLA_PATH_PACK
        for (reference in units.flatMap { it.findAll(MethodReferenceExpr::class.java) }
            .filter { it.identifier in setOf("root", "resolve") }) {
            val owner = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull()
            val unrelated = if (owner != null) owner !in owners else Neo2612Resolution.cannotBeOwnedBy(reference, owners, types)
            require(unrelated) { "Method reference could observe removed PathPackResources behavior: $reference" }
        }
        for (call in units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { it.nameAsString in setOf("root", "resolve") }) {
            val declaration = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            val owner = declaration?.declaringType()?.qualifiedName
            require(owner !in candidateNames && owner != legacyParent) {
                "Source call observes the removed PathPackResources ${call.nameAsString} surface: $call"
            }
            if (declaration == null && call.scope.isPresent && call.scope.get().toString() in candidates.map { it.type.nameAsString }) {
                throw IllegalArgumentException("Cannot bind possible mod-file pack path call: $call")
            }
        }
    }

    private fun validateFindResourceClosure(units: List<CompilationUnit>) {
        val allowed = candidates.mapNotNull { it.legacyCall }.toIdentitySet() +
            candidates.mapNotNull { it.resolve }.flatMap { it.findAll(MethodCallExpr::class.java) }.filter(::isModFileFindResource).toIdentitySet()
        for (call in units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { it.nameAsString == "findResource" }) {
            if (isModFileFindResource(call)) {
                require(allowed.any { it === call }) { "IModFile.findResource remains outside the canonical mod-file pack transport: $call" }
            } else if (runCatching { call.resolve() }.isFailure) {
                throw IllegalArgumentException("Cannot bind possible IModFile.findResource call: $call")
            }
        }
    }

    private fun requireNoSubclasses(classes: List<ClassOrInterfaceDeclaration>, units: List<CompilationUnit>, names: Set<String>) {
        val simpleNames = candidates.map { it.type.nameAsString }.toSet()
        for (type in classes) {
            val resolved = resolved(type)
            if (resolved == null) {
                require(type.extendedTypes.none { it.nameAsString in simpleNames }) {
                    "Cannot bind unresolved possible mod-file pack subclass ${type.nameAsString}"
                }
                continue
            }
            if (resolved.qualifiedName in names) continue
            require(resolved.allAncestors.none { it.qualifiedName in names }) {
                "Source subclass ${resolved.qualifiedName} could observe removed PathPackResources behavior"
            }
        }
        for (creation in units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.filter { it.anonymousClassBody.isPresent }) {
            val owner = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
            require(owner != null && owner.qualifiedName !in names && owner.allAncestors.none { it.qualifiedName in names } ||
                owner == null && creation.type.nameAsString !in simpleNames) {
                "Anonymous subclass could observe removed PathPackResources behavior: $creation"
            }
        }
    }

    private fun parameterTypes(constructor: ConstructorDeclaration) = constructor.parameters.map { describe(it.type) }
    private fun describe(type: Type): String? = runCatching { type.resolve().describe() }.getOrNull()
    private fun qualified(type: ClassOrInterfaceType): String? = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
    private fun resolved(type: ClassOrInterfaceDeclaration): ResolvedReferenceTypeDeclaration? = runCatching { type.resolve() }.getOrNull()
    private fun isName(expression: Expression?, name: String) = (expression as? NameExpr)?.nameAsString == name
    private fun isZero(expression: Expression?) = (expression as? IntegerLiteralExpr)?.asInt() == 0
    private fun isOne(expression: Expression?) = (expression as? IntegerLiteralExpr)?.asInt() == 1
    private fun isLength(expression: Expression?, name: String) = expression is FieldAccessExpr && expression.nameAsString == "length" &&
        (expression.scope as? NameExpr)?.nameAsString == name
    private fun validPrefix(prefix: String) = prefix.isNotEmpty() && !prefix.startsWith('/') && !prefix.endsWith('/') &&
        prefix.split('/').all { segment -> segment.isNotEmpty() && segment != "." && segment != ".." && segment.matches(Regex("[-._a-z0-9]+")) }

    private fun isMethod(call: MethodCallExpr, name: String, owner: String): Boolean {
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        return method.name == name && method.declaringType().qualifiedName == owner
    }

    private fun isModFileFindResource(call: MethodCallExpr): Boolean = isMethod(call, "findResource", MOD_FILE)

    private fun key(variable: VariableDeclarator): FieldKey {
        val field = variable.resolve()
        require(field.isField) { "Mod-file pack state is not a field: ${variable.nameAsString}" }
        return FieldKey(field.asField().declaringType().qualifiedName, field.name)
    }

    private fun fieldKey(expression: Expression?): FieldKey? {
        val value = runCatching { resolveValue(expression ?: return null) }.getOrNull() ?: return null
        return value.takeIf { it.isField }?.asField()?.let { FieldKey(it.declaringType().qualifiedName, it.name) }
    }

    private fun resolveValue(expression: Expression): ResolvedValueDeclaration = when (expression) {
        is NameExpr -> expression.resolve()
        is FieldAccessExpr -> expression.resolve()
        else -> throw IllegalArgumentException("Not a value reference: $expression")
    }

    private fun <T : Any> Iterable<T>.toIdentitySet(): Set<T> = java.util.Collections.newSetFromMap(IdentityHashMap<T, Boolean>()).also { it.addAll(this) }
    private fun resource(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
        .bufferedReader().use { it.readText() }

    companion object {
        private const val STRING = "java.lang.String"
        private const val PATH = "java.nio.file.Path"
        private const val MOD_FILE = "net.neoforged.neoforgespi.locating.IModFile"
        private const val VANILLA_PATH_PACK = "net.minecraft.server.packs.PathPackResources"
        private const val PACK_LOCATION_INFO = "net.minecraft.server.packs.PackLocationInfo"
        private const val PACK = "net.minecraft.server.packs.repository.Pack"
        private const val COMPONENT = "net.minecraft.network.chat.Component"
        private const val OPTIONAL = "java.util.Optional"
        private const val SYSTEM = "java.lang.System"
        private const val PINNED_LEGACY_SUPPLIER_PACKAGE = "com.modporter.generated.smc.compat"
        private const val PINNED_LEGACY_SUPPLIER_SHA256 = "5dc09fdac19539e3ee7042e243f1a25ef64b9d5d24b808d5d294b35e7bb18f5e"
        private const val PINNED_SUPPLIER_FACTORY_TYPE = "Function<String, ? extends PackResources>"
        private val REFLECTION_METHODS = setOf("forName", "loadClass", "getConstructor", "getDeclaredConstructor", "newInstance")
        private val REFLECTION_OWNERS = setOf("java.lang.Class", "java.lang.ClassLoader", "java.lang.reflect.Constructor")
        val names = listOf("findResource", "PathPackResources", "IModFile", "getContents", "JarContents")
    }
}
