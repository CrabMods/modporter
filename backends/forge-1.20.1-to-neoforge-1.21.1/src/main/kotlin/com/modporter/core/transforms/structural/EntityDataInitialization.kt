package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/**
 * In 1.21 Entity calls defineSynchedData(builder) before assigning its entityData.
 * Keep all builder declarations in the callback. A trailing, receiver-only initializer
 * that reads entityData must run after super returns. An instance initializer at the
 * start of the class runs once even when the constructors delegate to each other.
 */
internal fun StructuralRefactorPass.deferEntityDataInitialization(source: String, index: JavaInheritanceIndex): String {
    if ("SynchedEntityData" !in source || ("defineSynchedData" !in source && "defineId" !in source)) return source
    val normalized = migrateSubclassSynchedDataDefineIdOwners(source, index)
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
    val unit = parser.parse(normalized).result.orElse(null) ?: return normalized
    val sync = "net.minecraft.network.syncher.SynchedEntityData"
    val imported = unit.imports.any { !it.isStatic && it.nameAsString == sync && !it.isAsterisk }
    val roots = javaEntityBaseTypes() + "PartEntity"
    val readers = setOf("getEntityData", "setInvisible", "getPose", "setPose", "setSharedFlag", "refreshDimensions")
    fun receiverCall(call: MethodCallExpr) = call.scope.orElse(null)?.isThisExpr != false

    fun touchesData(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration, seen: MutableSet<String>): Boolean {
        if (!seen.add(method.nameAsString)) return false
        val body = method.body.orElse(null) ?: return false
        if (body.findAll(FieldAccessExpr::class.java).any { it.scope.isThisExpr && it.nameAsString == "entityData" }) return true
        if (body.findAll(NameExpr::class.java).any { it.nameAsString == "entityData" }) return true
        return body.findAll(MethodCallExpr::class.java).any { call ->
            if (!receiverCall(call)) return@any false
            val called = owner.getMethodsByName(call.nameAsString).singleOrNull { it.parameters.size == call.arguments.size }
            if (called == null) call.nameAsString in readers else touchesData(owner, called, seen)
        }
    }

    var changed = false
    LexicalPreservingPrinter.setup(unit)
    for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        val base = owner.extendedTypes.singleOrNull() ?: continue
        if (!index.inherits(base.nameWithScope, roots)) continue
        // The target builder also requires a default for every reserved accessor ID.
        // Infer absence only where the source explicitly round-trips null through Optional.
        if (owner.getMethodsByName("defineSynchedData").isEmpty() && imported &&
            index.inherits(base.nameWithScope, javaLivingEntityBaseTypes())) {
            val slots = nullableEntitySlots(owner)
            if (slots.isNotEmpty()) {
                val definitions = slots.joinToString("\n") { "builder.define($it, java.util.Optional.empty());" }
                val code = """
                    @Override
                    protected void defineSynchedData($sync.Builder builder) {
                        super.defineSynchedData(builder);
                        $definitions
                    }
                """.trimIndent()
                owner.addMember(parser.parseMethodDeclaration(code).result.orElseThrow())
                changed = true
            }
            continue
        }
        val method = owner.getMethodsByName("defineSynchedData").singleOrNull { candidate ->
            candidate.isAnnotationPresent("Override") && !candidate.isStatic && candidate.type.isVoidType &&
                candidate.parameters.singleOrNull()?.type?.asString()?.let {
                    it == "$sync.Builder" || (imported && it == "SynchedEntityData.Builder")
                } == true
        } ?: continue
        val body = method.body.orElse(null) ?: continue
        val tail = body.statements.takeLastWhile { statement ->
            val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@takeLastWhile false
            if (call.arguments.isNotEmpty() || !receiverCall(call)) return@takeLastWhile false
            val helper = owner.getMethodsByName(call.nameAsString).singleOrNull { it.parameters.isEmpty() && !it.isStatic }
                ?: return@takeLastWhile false
            touchesData(owner, helper, mutableSetOf())
        }
        if (tail.isEmpty()) continue
        val init = BlockStmt()
        for (stmt in tail) init.addStatement(stmt.clone())
        repeat(tail.size) { body.statements.removeAt(body.statements.lastIndex) }
        owner.members.addFirst(InitializerDeclaration(false, init))
        changed = true
    }
    return if (changed) LexicalPreservingPrinter.print(unit) else normalized
}

/**
 * In NeoForge 1.21.1, SynchedEntityData.Builder allocates a dense array sized to the class ID pool
 * passed to `SynchedEntityData.defineId(Owner.class, serializer)`. When a subclass calls
 * `defineId(SuperClass.class, ...)` for an accessor that it defines in its own `defineSynchedData`,
 * plain instances of `SuperClass` crash with "has not defined synched data value <id>".
 * Rewrite the owner argument to `<DeclaringSubclass>.class` using exact offset edits.
 */
internal fun migrateSubclassSynchedDataDefineIdOwners(source: String, index: JavaInheritanceIndex): String {
    if ("SynchedEntityData" !in source || "defineId" !in source || "defineSynchedData" !in source) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val lineStarts = buildList {
        add(0)
        source.forEachIndexed { idx, ch -> if (ch == '\n') add(idx + 1) }
    }
    fun offsetRange(node: com.github.javaparser.ast.Node): IntRange? = node.range.map {
        (lineStarts[it.begin.line - 1] + it.begin.column - 1)..(lineStarts[it.end.line - 1] + it.end.column - 1)
    }.orElse(null)

    val syncScopes = setOf("SynchedEntityData", "net.minecraft.network.syncher.SynchedEntityData")
    val builderTypes = setOf("SynchedEntityData.Builder", "net.minecraft.network.syncher.SynchedEntityData.Builder")
    val accessorTypes = setOf("EntityDataAccessor", "net.minecraft.network.syncher.EntityDataAccessor")
    val edits = mutableListOf<Pair<IntRange, String>>()

    for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
        val base = owner.extendedTypes.singleOrNull() ?: continue
        val method = owner.getMethodsByName("defineSynchedData").singleOrNull { candidate ->
            !candidate.isStatic && candidate.type.isVoidType &&
                candidate.parameters.singleOrNull()?.type?.asString() in builderTypes
        } ?: continue
        val builderName = method.parameters[0].nameAsString
        val body = method.body.orElse(null) ?: continue
        val definedFields = mutableSetOf<String>()
        for (call in body.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "define" || call.arguments.size < 2) continue
            val scope = call.scope.orElse(null)
            if (scope !is NameExpr || scope.nameAsString != builderName) continue
            when (val arg0 = call.getArgument(0)) {
                is NameExpr -> definedFields += arg0.nameAsString
                is FieldAccessExpr -> if (arg0.scope.toString() == owner.nameAsString) definedFields += arg0.nameAsString
            }
        }
        if (definedFields.isEmpty()) continue

        val baseSimple = base.nameAsString
        val baseWithScope = base.nameWithScope
        val ownerSimple = owner.nameAsString
        val ownerFqn = owner.fullyQualifiedName.orElse(null)

        for (field in owner.fields) {
            if (!field.isStatic || !field.isFinal) continue
            for (variable in field.variables) {
                if (variable.nameAsString !in definedFields) continue
                val varType = variable.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: continue
                if (varType.nameWithScope !in accessorTypes) continue
                val init = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "defineId" || init.arguments.size != 2) continue
                if (init.scope.orElse(null)?.toString() !in syncScopes) continue
                val arg0 = init.getArgument(0) as? ClassExpr ?: continue
                val targetTypeName = arg0.type.asString()
                val targetSimple = targetTypeName.substringAfterLast('.')
                if (targetSimple == ownerSimple || (ownerFqn != null && targetTypeName == ownerFqn)) continue
                val isSuper = targetSimple == baseSimple ||
                    targetTypeName == baseWithScope ||
                    index.inherits(baseWithScope, setOf(targetSimple, targetTypeName))
                if (!isSuper) continue
                val range = offsetRange(arg0) ?: continue
                edits += range to "$ownerSimple.class"
            }
        }
    }

    if (edits.isEmpty()) return source
    val ordered = edits.distinctBy { it.first }.sortedBy { it.first.first }
    if (ordered.zipWithNext().any { (l, r) -> l.first.last >= r.first.first }) return source
    var result = source
    for ((range, replacement) in ordered.asReversed()) {
        result = result.replaceRange(range, replacement)
    }
    return result
}

private fun nullableEntitySlots(owner: ClassOrInterfaceDeclaration): List<String> {
    val imports = owner.findCompilationUnit().orElseThrow().imports.filterNot { it.isStatic || it.isAsterisk }
        .map { it.nameAsString }.toSet()
    if (!imports.containsAll(setOf("java.util.Optional", "net.minecraft.network.syncher.EntityDataAccessor",
            "net.minecraft.network.syncher.EntityDataSerializers"))) return emptyList()
    val result = mutableListOf<String>()
    for (field in owner.fields) {
        if (!field.isStatic || !field.isPrivate || !field.isFinal) continue
        val slot = field.variables.singleOrNull() ?: continue
        val type = slot.type.takeIf { it.isClassOrInterfaceType }?.asClassOrInterfaceType() ?: continue
        if (type.nameWithScope != "EntityDataAccessor" ||
            type.typeArguments.orElse(null)?.singleOrNull()?.asString()?.startsWith("Optional<") != true) continue
        val declaration = slot.initializer.orElse(null) as? MethodCallExpr ?: continue
        if (declaration.nameAsString != "defineId" || declaration.scope.orElse(null)?.toString() != "SynchedEntityData" ||
            declaration.arguments.size != 2 || declaration.getArgument(0).toString() != owner.nameAsString + ".class") continue
        val serializer = declaration.getArgument(1) as? FieldAccessExpr ?: continue
        if (serializer.scope.toString() != "EntityDataSerializers" || !serializer.nameAsString.startsWith("OPTIONAL_")) continue
        val refs = owner.findAll(NameExpr::class.java).filter { it.nameAsString == slot.nameAsString }
        if (refs.isEmpty() || owner.findAll(FieldAccessExpr::class.java).any { it.nameAsString == slot.nameAsString }) continue
        val reads = mutableSetOf<String>()
        for (ref in refs) {
            val access = ref.parentNode.orElse(null) as? MethodCallExpr ?: break
            if (access.arguments.firstOrNull() !== ref ||
                access.scope.orElse(null)?.toString() !in setOf("this.getEntityData()", "getEntityData()", "this.entityData", "entityData")) break
            if (access.nameAsString == "get" && access.arguments.size == 1) {
                val unwrap = access.parentNode.orElse(null) as? MethodCallExpr ?: break
                if (unwrap.nameAsString != "orElse" || unwrap.arguments.singleOrNull()?.isNullLiteralExpr != true) break
                reads += "get"
            } else if (access.nameAsString == "set" && access.arguments.size == 2) {
                val wrap = access.getArgument(1) as? MethodCallExpr ?: break
                if (wrap.nameAsString != "ofNullable" || wrap.scope.orElse(null)?.toString() != "Optional") break
                reads += "set"
            } else break
            if (ref === refs.last() && reads.size == 2) result += slot.nameAsString
        }
    }
    return result
}
