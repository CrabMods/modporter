package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.comments.Comment
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Moves a source TamableAnimal's exact 1.21.1 Optional<UUID> owner slot onto the 26.1.2 native
 * EntityReference owner slot. Source UUID accessors remain public adapters; vanilla UUID reads use a helper which
 * reads EntityReference#getUUID without resolving an entity. Anything which could retain a second owner store fails
 * before a planned action mutates an AST.
 */
internal class Neo2612Ownership(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver) {
    private data class FieldKey(val owner: String, val name: String)
    private data class Candidate(
        val unit: CompilationUnit,
        val type: ClassOrInterfaceDeclaration,
        val field: FieldDeclaration,
        val variable: VariableDeclarator,
        val define: ExpressionStmt,
        val getter: MethodDeclaration,
        val setter: MethodDeclaration,
        val comments: List<Comment>
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val printedCommentUnits = IdentityHashMap<CompilationUnit, Boolean>()
    private val owner = Neo2612ModMetadata.supportOwner(project)
    private val pkg get() = "com.modporter.generated.${requireNotNull(owner)}.v2612.entity"
    private var helperUsed = false
    private val candidates = mutableListOf<Candidate>()

    init {
        val classes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        val sourceGetterSignatures = linkedSetOf<String>()

        for (type in classes) {
            val possibleOwnershipSource = type.methods.any { it.nameAsString in setOf(GET_UUID, SET_UUID) } || ownershipFields(type).isNotEmpty()
            val resolution = runCatching { type.resolve() }
            if (resolution.isFailure) {
                if (possibleOwnershipSource) {
                    throw IllegalArgumentException("Cannot bind possible ownership source ${type.nameAsString}", resolution.exceptionOrNull())
                }
                continue
            }
            val resolved = resolution.getOrThrow()
            val tamableCheck = runCatching { isA(resolved, TAMABLE) }
            val isTamable = tamableCheck.getOrElse { failure ->
                if (possibleOwnershipSource) {
                    throw IllegalArgumentException("Cannot bind possible ownership source ${type.nameAsString}", failure)
                }
                ancestorsAcceptingIncomplete(resolved).any { it.qualifiedName == TAMABLE }
            }
            if (!isTamable) continue
            require(type.findAncestor(LocalClassDeclarationStmt::class.java).isEmpty) {
                "Local TamableAnimal ownership owners cannot be migrated source-stably: ${resolved.qualifiedName}"
            }
            val fields = ownershipFields(type)
            val getters = type.methods.filter { it.nameAsString == GET_UUID && it.parameters.isEmpty() }
            val setters = type.methods.filter { it.nameAsString == SET_UUID && it.parameters.size == 1 }
            val ownershipNamed = type.methods.filter { it.nameAsString in setOf(GET_UUID, SET_UUID) }
            if (ownershipNamed.isEmpty()) {
                require(fields.isEmpty()) { "TamableAnimal has an unbound Optional UUID owner slot: ${resolved.qualifiedName}" }
                continue
            }
            require(getters.size == 1 && setters.size == 1 && ownershipNamed.size == 2) {
                "TamableAnimal ownership adapters are ambiguous in ${resolved.qualifiedName}"
            }
            val getter = getters.single()
            val setter = setters.single()
            sourceGetterSignatures += getter.resolve().qualifiedSignature

            val ownGetters = type.methods.filter { it.nameAsString == GET_OWNER && it.parameters.isEmpty() }
            if (fields.isEmpty() && alreadyGetter(getter) && alreadySetter(setter) && ownGetters.singleOrNull()?.let(::alreadyOwner) == true) {
                continue
            }
            require(ownGetters.isEmpty()) { "A source getOwner override prevents a proven player-only ownership bridge in ${resolved.qualifiedName}" }
            require(type.methods.none { it.nameAsString in setOf(GET_REFERENCE, SET_REFERENCE) }) {
                "Source owner-reference methods would compete with the native TamableAnimal owner store in ${resolved.qualifiedName}"
            }
            require(publicUuidGetter(getter) && publicUuidSetter(setter)) {
                "Legacy ownership adapters must be public concrete UUID methods in ${resolved.qualifiedName}"
            }
            val getterField = legacyGetterField(getter)
                ?: throw IllegalArgumentException("Legacy getOwnerUUID is not the canonical field adapter in ${resolved.qualifiedName}")
            val setterField = legacySetterField(setter)
                ?: throw IllegalArgumentException("Legacy setOwnerUUID is not the canonical field adapter in ${resolved.qualifiedName}")
            require(getterField == setterField) { "Legacy ownership accessors use different stores in ${resolved.qualifiedName}" }
            require(fields.size == 1) { "Expected one exact Optional UUID owner slot in ${resolved.qualifiedName}, found ${fields.size}" }
            val variable = fields.single()
            val key = key(variable)
            require(key == getterField) { "Legacy ownership accessors do not bind the declared owner slot in ${resolved.qualifiedName}" }
            val field = variable.parentNode.orElseThrow() as FieldDeclaration
            validateField(type, resolved, field, variable)
            val references = references(units, key)
            val defineRefs = references.filterNot { inside(it, getter.body.orElseThrow()) || inside(it, setter.body.orElseThrow()) }
            require(defineRefs.size == 1) { "Legacy owner slot has aliases or direct uses outside its exact accessors in ${resolved.qualifiedName}" }
            val define = defineRefs.single().findAncestor(ExpressionStmt::class.java).orElse(null)
                ?: throw IllegalArgumentException("Legacy owner slot definition is not a standalone builder statement in ${resolved.qualifiedName}")
            validateDefine(define, variable)
            require(references.all { inside(it, getter.body.orElseThrow()) || inside(it, setter.body.orElseThrow()) || inside(it, define) }) {
                "Legacy owner slot escapes its exact getter, setter, or data definition in ${resolved.qualifiedName}"
            }
            val reflective = units.flatMap { it.findAll(StringLiteralExpr::class.java) }.filter { it.value.contains(variable.nameAsString) }
            require(reflective.isEmpty()) { "Legacy owner slot name is used reflectively and cannot be removed: ${variable.nameAsString}" }
            requireNoSubclassesOrAnonymous(classes, units, type, resolved)

            val removed = listOf<Node>(field, define, getter.body.orElseThrow(), setter.body.orElseThrow()) +
                getter.annotations.filter(::overrideAnnotation) + setter.annotations.filter(::overrideAnnotation)
            val candidate = Candidate(type.findCompilationUnit().orElseThrow(), type, field, variable, define, getter, setter,
                removed.flatMap { node -> listOfNotNull(node.comment.orElse(null)) + node.allContainedComments }.distinctBy(::commentIdentity).map { it.clone() })
            candidates += candidate
        }

        val rewrites = mutableListOf<Pair<CompilationUnit, Pair<MethodCallExpr, Expression>>>()
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != GET_UUID || call.arguments.isNotEmpty()) continue
                val method = runCatching { Neo2612Resolution.method(call, types) }.getOrElse { failure ->
                    throw IllegalArgumentException("Cannot bind ownership UUID call: $call", failure)
                }
                if (method.qualifiedSignature in sourceGetterSignatures) continue
                if (!isA(method.declaringType(), OWNABLE)) continue
                require(method.returnType.describe() == UUID) { "OwnableEntity#getOwnerUUID no longer returns UUID: $call" }
                val receiver = call.scope.orElseGet { ThisExpr() }.clone()
                rewrites += unit to (call to receiver)
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != GET_UUID) continue
                val method = runCatching { reference.resolve() }.getOrElse { failure ->
                    throw IllegalArgumentException("Cannot bind ownership UUID method reference: $reference", failure)
                }
                if (method.qualifiedSignature !in sourceGetterSignatures && isA(method.declaringType(), OWNABLE)) {
                    throw IllegalArgumentException("Vanilla ownership UUID method references need an explicit captured-receiver lambda: $reference")
                }
            }
        }
        if (rewrites.isNotEmpty()) {
            require(owner != null) { "Vanilla owner UUID reads need an owning support package" }
            helperUsed = true
        }

        for (candidate in candidates) {
            add(candidate.unit) {
                candidate.field.remove()
                candidate.define.remove()
                candidate.getter.annotations.filter(::overrideAnnotation).toList().forEach { it.remove() }
                candidate.setter.annotations.filter(::overrideAnnotation).toList().forEach { it.remove() }
                candidate.getter.setBody(StaticJavaParser.parseBlock("""
                    {
                        net.minecraft.world.entity.EntityReference<net.minecraft.world.entity.LivingEntity> owner = this.getOwnerReference();
                        return owner == null ? null : owner.getUUID();
                    }
                """.trimIndent()))
                val parameter = candidate.setter.getParameter(0).nameAsString
                candidate.setter.setBody(StaticJavaParser.parseBlock("""
                    {
                        this.setOwnerReference($parameter == null ? null : net.minecraft.world.entity.EntityReference.<net.minecraft.world.entity.LivingEntity>of($parameter));
                    }
                """.trimIndent()))
            }
            late.getOrPut(candidate.unit) { mutableListOf() } += {
                candidate.type.addMember(StaticJavaParser.parseMethodDeclaration("""
                    @Override
                    public net.minecraft.world.entity.@org.jspecify.annotations.Nullable LivingEntity getOwner() {
                        java.util.UUID owner = this.getOwnerUUID();
                        return owner == null ? null : this.level().getPlayerByUUID(owner);
                    }
                """.trimIndent()))
            }
        }
        for ((unit, rewrite) in rewrites) {
            val (call, receiver) = rewrite
            add(unit) { call.replace(StaticJavaParser.parseExpression<Expression>("$pkg.LegacyOwnerUuid.get($receiver)")) }
        }
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()
    fun printed(unit: CompilationUnit, text: String): String {
        val owned = candidates.filter { it.unit === unit && it.comments.isNotEmpty() }
        if (owned.isEmpty()) return text
        require(printedCommentUnits.put(unit, true) == null) { "Ownership source was printed more than once" }

        data class Insertion(val candidate: Candidate, val at: Int, val indent: String)
        val insertions = owned.map { candidate ->
            val getterText = LexicalPreservingPrinter.print(candidate.getter)
            val found = text.indexOf(getterText)
            require(found >= 0 && text.indexOf(getterText, found + 1) < 0) {
                "Cannot identify the retained getOwnerUUID adapter while moving ownership comments"
            }
            val lineStart = text.lastIndexOf('\n', found - 1) + 1
            val indent = text.substring(lineStart).takeWhile { it == ' ' || it == '\t' }
            Insertion(candidate, lineStart, indent)
        }

        val moved = owned.flatMap { it.comments }
        val baseExpected = plannedCommentCounts(unit, moved.map(::commentIdentity).toSet())
        val relevant = moved.map(::commentKey).toSet()
        val actual = lexicalComments(text).filter { it.key in relevant }.groupBy { it.key }
        val remove = mutableListOf<LexicalComment>()
        for ((key, spans) in actual) {
            var surplus = spans.size - baseExpected.getOrDefault(key, 0)
            if (surplus <= 0) continue
            val available = spans.toMutableList()
            val originalLines = moved.filter { commentKey(it) == key }.mapNotNull { comment ->
                comment.range.orElse(null)?.begin?.line
            }
            for (line in originalLines) {
                if (surplus == 0 || available.isEmpty()) break
                val stranded = available.minWithOrNull(compareBy<LexicalComment>({ kotlin.math.abs(it.line - line) }, { it.start }))
                    ?: break
                remove += stranded
                available.remove(stranded)
                surplus--
            }
            while (surplus > 0 && available.isNotEmpty()) {
                remove += available.removeAt(0)
                surplus--
            }
        }

        val masked = text.toCharArray()
        remove.forEach { comment ->
            for (index in comment.start until comment.endExclusive) {
                if (masked[index] != '\r' && masked[index] != '\n') masked[index] = ' '
            }
        }
        var result = masked.concatToString()
        for (insertion in insertions.sortedByDescending { it.at }) {
            val comments = insertion.candidate.comments.sortedWith(compareBy<Comment>(
                { if (it is com.github.javaparser.ast.comments.JavadocComment) 1 else 0 },
                { it.range.map { range -> range.begin.line }.orElse(Int.MAX_VALUE) },
                { it.range.map { range -> range.begin.column }.orElse(Int.MAX_VALUE) }
            ))
            val rendered = comments.joinToString("\n") { comment ->
                renderComment(comment).lineSequence().joinToString("\n") { insertion.indent + it }
            }
            result = result.substring(0, insertion.at) + rendered + "\n" + result.substring(insertion.at)
            comments.forEach { insertion.candidate.getter.addOrphanComment(it.clone()) }
        }
        return result
    }
    fun generated(): Map<Path, String> = if (!helperUsed) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyOwnerUuid.java") to
            resource("LegacyOwnerUuid.java.template").replace("@PACKAGE@", pkg)
    )
    fun notes(): List<ReportNote> = if (candidates.isEmpty() && !helperUsed) emptyList() else listOf(
        ReportNote("Tamable ownership store",
            "Migrated ${candidates.size} exact source Optional<UUID> owner slot(s) to the NeoForge 26.1.2 TamableAnimal EntityReference store; public UUID adapters remain, and vanilla UUID reads do not resolve an entity. Removing the subclass SynchedEntityData field changes following subclass data-slot ids, so client and server must use the same 26.1.2 build. Native 26.1.2 save/load, synchronization, team and ally behavior remain platform behavior: an absent Owner now clears owner and tame state, unlike 1.21.1 loading which left prior state unchanged. Runtime save/load/sync acceptance is still required."),
        ReportNote("Tamable ownership source pins",
            "Verified source entries in S:/modporter-2612/work/sakura-1211-baseline-current/build/moddev/artifacts/neoforge-21.1.230-sources.jar: OwnableEntity 830c1182abdb6069a130d7a0a4e28bdd5cac1bf63759406455c21202e2ed08cd, TamableAnimal 916cb3531015564b11b4404c8a84b0e19d49db8b5aaf036f8af5ca6e634e1da0, EntityDataSerializers 972886b34d4902b60c2b434c88fe40b49d58316864aa63589f4981156c9a3eec, EntityGetter 6d68587e90d2897e989d78a1735dd9a8c4463219fe0553d9838b13c2bd7efc15; in S:/modporter-2612/reference/sdk-bootstrap/build/moddev/artifacts/minecraft-patched-26.1.2.126-sources.jar: OwnableEntity 09aebb259e174877536daafbbd673eef89ef6b5dd6f15d4860442cff6d8e568c, TamableAnimal 4fab4696aa0fd3e1418a766c783a7edb446cbb49549cc8d3168cb607174c7c76, EntityReference c28528bcb94986909eb6e8defdf487a078a32672180c0750c338c5961de405dd, EntityDataSerializers a25f7332b31da21ef852c771b7ddcd0880f9b29d583f250601f12b0b634a4d56, EntityGetter 650ea61c73c99568248d9369fca0bf692083684e81c77a3fecf553e3d824d6a9.")
    )

    private data class LexicalComment(val key: String, val start: Int, val endExclusive: Int, val line: Int)

    private fun commentKind(comment: Comment) = when (comment) {
        is com.github.javaparser.ast.comments.LineComment -> "LineComment"
        is com.github.javaparser.ast.comments.JavadocComment -> "JavadocComment"
        else -> "BlockComment"
    }
    private fun commentKey(comment: Comment) = "${commentKind(comment)}\u0000${comment.content}"

    private fun renderComment(comment: Comment): String = when (comment) {
        is com.github.javaparser.ast.comments.LineComment -> "//${comment.content}"
        is com.github.javaparser.ast.comments.JavadocComment -> "/**${comment.content}*/"
        else -> "/*${comment.content}*/"
    }
    private fun plannedCommentCounts(unit: CompilationUnit, relocated: Set<String>): Map<String, Int> {
        val ranges = mutableSetOf<String>()
        return unit.allContainedComments.filter { comment ->
            commentIdentity(comment) !in relocated &&
                (comment.range.isEmpty || ranges.add("${comment.range.orElseThrow()}|${comment.javaClass.simpleName}|${comment.content}"))
        }.groupingBy(::commentKey).eachCount()
    }

    /**
     * Locate comment tokens left behind when ownership nodes are removed. The printed hook moves those exact comments
     * after lexical printing, so observer updates cannot duplicate or corrupt the parent token stream.
     */
    private fun lexicalComments(source: String): List<LexicalComment> {
        val result = mutableListOf<LexicalComment>()
        var index = 0
        var line = 1
        fun advance(endExclusive: Int) {
            while (index < endExclusive) {
                if (source[index] == '\n') line++
                index++
            }
        }
        while (index < source.length) {
            when {
                source.startsWith("//", index) -> {
                    val start = index
                    val startLine = line
                    var end = index + 2
                    while (end < source.length && source[end] != '\r' && source[end] != '\n') end++
                    result += LexicalComment("LineComment\u0000${source.substring(start + 2, end)}", start, end, startLine)
                    advance(end)
                }
                source.startsWith("/*", index) -> {
                    val start = index
                    val startLine = line
                    val close = source.indexOf("*/", index + 2)
                    if (close < 0) return result
                    val javadoc = source.startsWith("/**", index)
                    val contentStart = minOf(if (javadoc) start + 3 else start + 2, close)
                    val kind = if (javadoc) "JavadocComment" else "BlockComment"
                    result += LexicalComment("$kind\u0000${source.substring(contentStart, close)}", start, close + 2, startLine)
                    advance(close + 2)
                }
                source.startsWith("\"\"\"", index) -> {
                    advance(index + 3)
                    while (index < source.length) {
                        when {
                            source[index] == '\\' -> advance(minOf(index + 2, source.length))
                            source.startsWith("\"\"\"", index) -> { advance(index + 3); break }
                            else -> advance(index + 1)
                        }
                    }
                }
                source[index] == '\"' || source[index] == '\'' -> {
                    val quote = source[index]
                    advance(index + 1)
                    while (index < source.length) {
                        when {
                            source[index] == '\\' -> advance(minOf(index + 2, source.length))
                            source[index] == quote -> { advance(index + 1); break }
                            else -> advance(index + 1)
                        }
                    }
                }
                else -> advance(index + 1)
            }
        }
        return result
    }
    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
        .bufferedReader().use { it.readText() }

    private fun publicUuidGetter(method: MethodDeclaration): Boolean = method.isPublic && !method.isStatic &&
        !method.isAbstract && method.body.isPresent && method.parameters.isEmpty() && method.type.resolve().describe() == UUID

    private fun publicUuidSetter(method: MethodDeclaration): Boolean = method.isPublic && !method.isStatic &&
        !method.isAbstract && method.body.isPresent && method.type.isVoidType && method.parameters.size == 1 &&
        method.getParameter(0).type.resolve().describe() == UUID

    private fun ownershipFields(type: ClassOrInterfaceDeclaration): List<VariableDeclarator> = type.fields.flatMap { field ->
        field.variables.filter { variable ->
            runCatching { variable.type.resolve().describe() }.getOrNull() == OPTIONAL_UUID_ACCESSOR &&
                runCatching { validateInitializer(type, variable); true }.getOrDefault(false)
        }
    }

    private fun validateField(type: ClassOrInterfaceDeclaration, resolved: ResolvedReferenceTypeDeclaration,
                              field: FieldDeclaration, variable: VariableDeclarator) {
        require(field.variables.size == 1 && (field.isPrivate || field.isProtected) && field.isStatic && field.isFinal) {
            "Legacy owner slot must be one private/protected static final field in ${resolved.qualifiedName}"
        }
        require(variable.type.resolve().describe() == OPTIONAL_UUID_ACCESSOR) {
            "Legacy owner slot has the wrong type in ${resolved.qualifiedName}"
        }
        validateInitializer(type, variable)
    }

    private fun validateInitializer(type: ClassOrInterfaceDeclaration, variable: VariableDeclarator) {
        val call = variable.initializer.orElse(null) as? MethodCallExpr
            ?: throw IllegalArgumentException("Legacy owner slot has no defineId initializer: ${variable.nameAsString}")
        val method = Neo2612Resolution.method(call, types)
        require(call.arguments.size == 2 && method.name == "defineId" && method.declaringType().qualifiedName == SYNCHED_DATA) {
            "Legacy owner slot is not SynchedEntityData#defineId: ${variable.nameAsString}"
        }
        val ownerClass = call.getArgument(0) as? ClassExpr
            ?: throw IllegalArgumentException("Legacy owner slot does not name its declaring class: ${variable.nameAsString}")
        require(ownerClass.type.resolve().describe() == type.resolve().qualifiedName) {
            "Legacy owner slot defineId owner differs from ${type.resolve().qualifiedName}"
        }
        require(staticField(call.getArgument(1), SERIALIZERS, "OPTIONAL_UUID")) {
            "Legacy owner slot does not use EntityDataSerializers.OPTIONAL_UUID: ${variable.nameAsString}"
        }
    }

    private fun legacyGetterField(method: MethodDeclaration): FieldKey? {
        val statements = method.body.orElseThrow().statements
        if (statements.size == 1) {
            val returned = statements[0] as? ReturnStmt ?: return null
            return optionalGet(returned.expression.orElse(null))
        }
        if (statements.size != 2) return null
        val declaration = (statements[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return null
        val local = declaration.variables.singleOrNull() ?: return null
        if (runCatching { local.type.resolve().describe() }.getOrNull() != OPTIONAL_UUID) return null
        val field = dataGet(local.initializer.orElse(null)) ?: return null
        val returned = (statements[1] as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: return null
        if (returned.nameAsString != "orElse" || returned.arguments.size != 1 || !returned.getArgument(0).isNullLiteralExpr) return null
        val scope = returned.scope.orElse(null) as? NameExpr ?: return null
        return field.takeIf { scope.nameAsString == local.nameAsString }
    }

    private fun optionalGet(expression: Expression?): FieldKey? {
        val orElse = expression as? MethodCallExpr ?: return null
        if (orElse.nameAsString != "orElse" || orElse.arguments.size != 1 || !orElse.getArgument(0).isNullLiteralExpr) return null
        return dataGet(orElse.scope.orElse(null))
    }

    private fun dataGet(expression: Expression?): FieldKey? {
        val get = expression as? MethodCallExpr ?: return null
        if (get.nameAsString != "get" || get.arguments.size != 1 || !dataReceiver(get.scope.orElse(null))) return null
        return fieldKey(get.getArgument(0))
    }

    private fun legacySetterField(method: MethodDeclaration): FieldKey? {
        val statements = method.body.orElseThrow().statements
        val call = ((statements.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr) ?: return null
        if (call.nameAsString != "set" || call.arguments.size != 2 || !dataReceiver(call.scope.orElse(null))) return null
        val value = call.getArgument(1) as? MethodCallExpr ?: return null
        if (value.nameAsString != "ofNullable" || value.arguments.size != 1) return null
        val optional = runCatching { Neo2612Resolution.method(value, types) }.getOrNull() ?: return null
        if (optional.declaringType().qualifiedName != "java.util.Optional") return null
        val parameter = value.getArgument(0) as? NameExpr ?: return null
        if (parameter.nameAsString != method.getParameter(0).nameAsString) return null
        return fieldKey(call.getArgument(0))
    }

    private fun dataReceiver(expression: Expression?): Boolean = when (expression) {
        is MethodCallExpr -> expression.nameAsString == "getEntityData" && expression.arguments.isEmpty() &&
            (expression.scope.isEmpty || expression.scope.get().isThisExpr)
        is FieldAccessExpr -> expression.nameAsString == "entityData" && expression.scope.isThisExpr
        else -> false
    }

    private fun validateDefine(statement: ExpressionStmt, variable: VariableDeclarator) {
        val call = statement.expression as? MethodCallExpr
            ?: throw IllegalArgumentException("Legacy owner slot definition is not a method call: $statement")
        require(call.nameAsString == "define" && call.arguments.size == 2 && fieldKey(call.getArgument(0)) == key(variable)) {
            "Legacy owner slot definition has the wrong builder shape: $statement"
        }
        val method = Neo2612Resolution.method(call, types)
        require(method.declaringType().qualifiedName == BUILDER) { "Legacy owner slot is not defined by SynchedEntityData.Builder: $statement" }
        val empty = call.getArgument(1) as? MethodCallExpr
            ?: throw IllegalArgumentException("Legacy owner slot default is not Optional.empty(): $statement")
        val emptyMethod = Neo2612Resolution.method(empty, types)
        require(empty.nameAsString == "empty" && empty.arguments.isEmpty() && emptyMethod.declaringType().qualifiedName == "java.util.Optional") {
            "Legacy owner slot default is not Optional.empty(): $statement"
        }
        val owner = statement.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: throw IllegalArgumentException("Legacy owner slot definition is outside a method: $statement")
        require(owner.nameAsString == "defineSynchedData" && owner.isProtected && owner.type.isVoidType && owner.parameters.size == 1 &&
            owner.getParameter(0).type.resolve().describe() == BUILDER) { "Legacy owner slot is outside the exact defineSynchedData override: $statement" }
        val scope = call.scope.orElse(null) as? NameExpr
        require(scope?.nameAsString == owner.getParameter(0).nameAsString) { "Legacy owner slot is defined through an aliased builder: $statement" }
        val before = owner.body.orElseThrow().statements.takeWhile { it !== statement }
        require(before.any { candidate ->
            val superCall = (candidate as? ExpressionStmt)?.expression as? MethodCallExpr
            superCall?.nameAsString == "defineSynchedData" && superCall.scope.orElse(null)?.isSuperExpr == true &&
                superCall.arguments.singleOrNull()?.let { it is NameExpr && it.nameAsString == owner.getParameter(0).nameAsString } == true
        }) { "Legacy owner slot definition is not after super.defineSynchedData: $statement" }
    }

    private fun alreadyGetter(method: MethodDeclaration): Boolean {
        if (!publicUuidGetter(method)) return false
        val statements = method.body.orElseThrow().statements
        if (statements.size != 2) return false
        val declaration = (statements[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return false
        val local = declaration.variables.singleOrNull() ?: return false
        if (runCatching { local.type.resolve().describe() }.getOrNull() != ENTITY_REFERENCE_LIVING) return false
        val get = local.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (get.nameAsString != GET_REFERENCE || get.arguments.isNotEmpty() ||
            !(get.scope.isEmpty || get.scope.get().isThisExpr)) return false
        val expression = (statements[1] as? ReturnStmt)?.expression?.orElse(null) ?: return false
        val expected = StaticJavaParser.parseExpression<Expression>("${local.nameAsString} == null ? null : ${local.nameAsString}.getUUID()")
        return canonical(expression) == canonical(expected)
    }

    private fun alreadySetter(method: MethodDeclaration): Boolean {
        if (!publicUuidSetter(method)) return false
        val parameter = method.getParameter(0).nameAsString
        val expected = StaticJavaParser.parseBlock("""
            {
                this.setOwnerReference($parameter == null ? null : net.minecraft.world.entity.EntityReference.<net.minecraft.world.entity.LivingEntity>of($parameter));
            }
        """.trimIndent())
        return canonical(method.body.orElseThrow()) == canonical(expected)
    }

    private fun alreadyOwner(method: MethodDeclaration): Boolean {
        if (!method.isPublic || method.isStatic || method.parameters.isNotEmpty() || method.body.isEmpty ||
            runCatching { method.type.resolve().describe() }.getOrNull() != LIVING) return false
        val expected = StaticJavaParser.parseBlock("""
            {
                java.util.UUID owner = this.getOwnerUUID();
                return owner == null ? null : this.level().getPlayerByUUID(owner);
            }
        """.trimIndent())
        return canonical(method.body.orElseThrow()) == canonical(expected)
    }

    private fun canonical(node: Node): String {
        val copy = node.clone()
        copy.allContainedComments.toList().forEach { it.remove() }
        return copy.toString().replace("\r\n", "\n").replace('\r', '\n')
    }

    private fun references(units: List<CompilationUnit>, key: FieldKey): List<Expression> {
        val result = mutableListOf<Expression>()
        for (unit in units) {
            val expressions = unit.findAll(NameExpr::class.java).filter { it.nameAsString == key.name }.map { it as Expression } +
                unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == key.name }
            for (expression in expressions) {
                val resolved = runCatching { resolveValue(expression) }.getOrElse { failure ->
                    throw IllegalArgumentException("Cannot bind a possible legacy owner-slot use: $expression", failure)
                }
                if (resolved != null && resolved.isField && FieldKey(resolved.asField().declaringType().qualifiedName, resolved.name) == key) result += expression
            }
        }
        return result
    }

    private fun resolveValue(expression: Expression): ResolvedValueDeclaration? = when (expression) {
        is NameExpr -> expression.resolve()
        is FieldAccessExpr -> expression.resolve()
        else -> null
    }

    private fun fieldKey(expression: Expression): FieldKey? {
        val value = runCatching { resolveValue(expression) }.getOrNull() ?: return null
        if (!value.isField) return null
        return FieldKey(value.asField().declaringType().qualifiedName, value.name)
    }

    private fun key(variable: VariableDeclarator): FieldKey {
        val field = variable.resolve()
        require(field.isField) { "Ownership slot is not a field: ${variable.nameAsString}" }
        return FieldKey(field.asField().declaringType().qualifiedName, field.name)
    }

    private fun staticField(expression: Expression, owner: String, name: String): Boolean {
        val value = runCatching { resolveValue(expression) }.getOrNull() ?: return false
        return value.isField && value.asField().isStatic && value.name == name && value.asField().declaringType().qualifiedName == owner
    }

    private fun requireNoSubclassesOrAnonymous(classes: List<ClassOrInterfaceDeclaration>, units: List<CompilationUnit>,
                                                type: ClassOrInterfaceDeclaration, owner: ResolvedReferenceTypeDeclaration) {
        for (other in classes) {
            if (other === type) continue
            val resolved = runCatching { other.resolve() }.getOrNull() ?: continue
            require(ancestorsAcceptingIncomplete(resolved).none { it.qualifiedName == owner.qualifiedName }) {
                "Source subclass ${resolved.qualifiedName} could observe removed owner-slot layout from ${owner.qualifiedName}"
            }
        }
        for (creation in units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.filter { it.anonymousClassBody.isPresent }) {
            val resolved = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            require(resolved.qualifiedName != owner.qualifiedName && ancestorsAcceptingIncomplete(resolved).none { it.qualifiedName == owner.qualifiedName }) {
                "Anonymous subclass could observe removed owner-slot layout from ${owner.qualifiedName}: $creation"
            }
        }
    }

    private fun ancestorsAcceptingIncomplete(type: ResolvedReferenceTypeDeclaration): List<ResolvedReferenceTypeDeclaration> {
        val result = mutableListOf<ResolvedReferenceTypeDeclaration>()
        val seen = linkedSetOf(type.qualifiedName)
        val queue = ArrayDeque<ResolvedReferenceTypeDeclaration>()
        queue += type
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val parents = runCatching { current.getAncestors(true) }.getOrDefault(emptyList())
            for (parent in parents) {
                val decl = parent.typeDeclaration.orElse(null) ?: continue
                if (seen.add(decl.qualifiedName)) {
                    result += decl
                    queue += decl
                }
            }
        }
        return result
    }

    private fun inside(node: Node, ancestor: Node): Boolean = generateSequence(node) { it.parentNode.orElse(null) }.any { it === ancestor }
    private fun overrideAnnotation(annotation: AnnotationExpr) = annotation.nameAsString in setOf("Override", "java.lang.Override")
    private fun commentIdentity(comment: Comment) = "${comment.range.orElse(null)}|${commentKind(comment)}|${comment.content}"
    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || type.allAncestors.any { it.qualifiedName == qualified }

    companion object {
        private const val GET_UUID = "getOwnerUUID"
        private const val SET_UUID = "setOwnerUUID"
        private const val GET_OWNER = "getOwner"
        private const val GET_REFERENCE = "getOwnerReference"
        private const val SET_REFERENCE = "setOwnerReference"
        private const val UUID = "java.util.UUID"
        private const val OPTIONAL_UUID = "java.util.Optional<java.util.UUID>"
        private const val OPTIONAL_UUID_ACCESSOR = "net.minecraft.network.syncher.EntityDataAccessor<java.util.Optional<java.util.UUID>>"
        private const val ENTITY_REFERENCE_LIVING = "net.minecraft.world.entity.EntityReference<net.minecraft.world.entity.LivingEntity>"
        private const val LIVING = "net.minecraft.world.entity.LivingEntity"
        private const val TAMABLE = "net.minecraft.world.entity.TamableAnimal"
        private const val OWNABLE = "net.minecraft.world.entity.OwnableEntity"
        private const val SYNCHED_DATA = "net.minecraft.network.syncher.SynchedEntityData"
        private const val BUILDER = "net.minecraft.network.syncher.SynchedEntityData.Builder"
        private const val SERIALIZERS = "net.minecraft.network.syncher.EntityDataSerializers"
        val names = listOf(GET_UUID, SET_UUID, "TamableAnimal", "OwnableEntity", "EntityDataSerializers.OPTIONAL_UUID")
    }
}
