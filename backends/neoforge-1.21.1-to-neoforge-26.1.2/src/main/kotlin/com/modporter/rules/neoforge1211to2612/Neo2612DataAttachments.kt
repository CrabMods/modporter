package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * NeoForge 21.1 data attachments of a mod's own `INBTSerializable` types (lead decision, data round 4: option A).
 *
 * NeoForge 26.1.2 removed `INBTSerializable` (common/util) for `ValueIOSerializable`, and `IAttachmentSerializer` reads and
 * writes a `ValueInput`/`ValueOutput` child compound instead of a tag with registries. The project's types keep the 21.1
 * interface as the generated `INBTSerializable` (same methods), and `AttachmentType.serializable(ctor)` becomes the
 * generated `LegacyAttachments.serializable(ctor)`: its serializer stores the compound `serializeNBT` returns as the
 * attachment's child compound under the same id (no entry when null, as 21.1 put none), so the saved data is the 21.1 compound
 * under the same `neoforge:attachments` key, and reads the whole child compound back through `deserializeNBT` with the input's
 * registries after the same default value construction. A 21.1 attachment value always is the compound its type wrote (an
 * `INBTSerializable<CompoundTag>`; another tag type has no 26.1.2 child form and does not compile against the generated
 * bound).
 *
 * Other 21.1 attachment serializer shapes (a project `IAttachmentSerializer<S, T>`, `Builder#serialize(Codec)`) change their
 * saved form and fail closed, as does a wildcard import of the removed package member.
 */
internal class Neo2612DataAttachments(private val projectUnits: List<CompilationUnit> = emptyList()) {
    private val users = mutableSetOf<Path>()
    private val notes = mutableMapOf<Path, MutableSet<ReportNote>>()

    fun notes(project: Path): List<ReportNote> = notes[key(project)].orEmpty().toList()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val text = unit.toString()
        if (!text.contains("INBTSerializable") && !text.contains("AttachmentType") && !text.contains("IAttachmentSerializer")) return
        val pkg = packageName(project)
        for (import in unit.imports) {
            val name = import.nameAsString
            if (import.isStatic) continue
            require(!(import.isAsterisk && name == UTIL && text.contains("INBTSerializable"))) {
                "$CHANGED: a wildcard import of $UTIL names INBTSerializable, which needs a single-type import of its generated form: import $name.*"
            }
            if (!import.isAsterisk && name == SERIALIZABLE) {
                users.add(key(project))
                actions += import to { import.setName("$pkg.INBTSerializable") }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != "INBTSerializable" || !type.scope.isPresent) continue
            if (runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != SERIALIZABLE) continue
            users.add(key(project))
            actions += type to { type.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg)) }
        }
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for (type in declaration.implementedTypes + declaration.extendedTypes) {
                if (type.nameAsString != "IAttachmentSerializer") continue
                require(runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != ATTACHMENT_SERIALIZER) {
                    "$CHANGED: ${declaration.nameAsString} implements the 21.1 IAttachmentSerializer<S, T> (a tag with registries), whose saved form " +
                        "a 26.1.2 ValueOutput child compound does not keep in general: ${declaration.nameAsString}"
                }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "IAttachmentSerializer") continue
            require(runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != ATTACHMENT_SERIALIZER) {
                "$CHANGED: an anonymous 21.1 IAttachmentSerializer<S, T> has no exact 26.1.2 saved form: $creation"
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("serializable", "serialize")) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            // A method reference argument to the Supplier/Function overload pair may not resolve: a static call on the
            // AttachmentType type itself (or chained builder(...).serialize(...)) is still identified by its scope chain.
            val owner = resolved?.declaringType()?.qualifiedName ?: when (call.nameAsString) {
                "serializable" -> call.scope.orElse(null)?.takeIf { it is NameExpr || it is FieldAccessExpr }?.let { scope ->
                    runCatching {
                        val context = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(scope, types)
                        val text = scope.toString()
                        if (context.solveSymbol(text.substringBefore('.')).isSolved) null
                        else context.solveType(text).correspondingDeclaration.asReferenceType().qualifiedName
                    }.getOrNull()
                }?.takeIf { it == ATTACHMENT_TYPE }
                "serialize" -> if (isAttachmentBuilderChain(call, types)) "$ATTACHMENT_TYPE.Builder" else null
                else -> null
            } ?: continue
            when {
                owner == ATTACHMENT_TYPE && call.nameAsString == "serializable" && call.arguments.size == 1 -> {
                    val arguments = call.typeArguments.orElse(null)
                    require(arguments == null || arguments.size == 2 && compound(arguments[0])) {
                        "$CHANGED: only AttachmentType.<CompoundTag, T>serializable keeps its 21.1 compound as a 26.1.2 child compound: $call"
                    }
                    users.add(key(project))
                    note(project, unit, call)
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyAttachments"))
                        call.typeArguments.ifPresent { old -> call.setTypeArguments(NodeList(old[1].clone())) }
                    }
                }
                owner == "$ATTACHMENT_TYPE.Builder" && call.nameAsString == "serialize" -> {
                    val codecArg = call.arguments.firstOrNull()
                    val argType = codecArg?.let { runCatching { it.calculateResolvedType().erasure().describe() }.getOrNull() }
                    if (argType in setOf("com.mojang.serialization.MapCodec", ATTACHMENT_SERIALIZER)) continue
                    if (codecArg != null && call.arguments.size in 1..2 && isProvenRecordMapCodec(codecArg, unit, types)) {
                        actions += codecArg to {
                            val original = codecArg.clone()
                            codecArg.replace(
                                MethodCallExpr(
                                    StaticJavaParser.parseExpression("com.mojang.serialization.MapCodec"),
                                    "assumeMapUnsafe",
                                    NodeList(original)
                                )
                            )
                        }
                        notes.getOrPut(key(project)) { linkedSetOf() } += ReportNote(
                            SECTION,
                            "Adapted proven record-map Codec attachment serializer `$call` via `MapCodec.assumeMapUnsafe(...)` to preserve its 1.21.1 compound keys under NeoForge 26.1.2 `AttachmentType.Builder#serialize(MapCodec)`."
                        )
                        continue
                    }
                    throw IllegalArgumentException(
                        "$CHANGED: 21.1 AttachmentType.Builder#serialize stores the attachment as a tag of its own (a codec's or a serializer's), " +
                            "which 26.1.2 replaced by a child compound written through a MapCodec or IAttachmentSerializer: $call")
                }
            }
        }
    }

    private fun isAttachmentBuilderChain(call: MethodCallExpr, types: TypeSolver): Boolean {
        var cur: Expression? = call.scope.orElse(null)
        while (cur is MethodCallExpr) {
            if (cur.nameAsString == "builder") {
                val base = cur.scope.orElse(null)
                if (base is NameExpr || base is FieldAccessExpr) {
                    val resolvedType = runCatching {
                        val context = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(base, types)
                        val text = base.toString()
                        if (context.solveSymbol(text.substringBefore('.')).isSolved) null
                        else context.solveType(text).correspondingDeclaration.asReferenceType().qualifiedName
                    }.getOrNull()
                    if (resolvedType == ATTACHMENT_TYPE) return true
                }
            }
            cur = cur.scope.orElse(null)
        }
        return false
    }

    private fun isProvenRecordMapCodec(expr: Expression, unit: CompilationUnit, types: TypeSolver, depth: Int = 0): Boolean {
        if (depth > 4) return false
        var unwrapped = expr
        while (unwrapped is EnclosedExpr) unwrapped = unwrapped.inner
        if (unwrapped is MethodCallExpr) {
            val resolved = runCatching { Neo2612Resolution.method(unwrapped, types) }.getOrNull()
            if (unwrapped.nameAsString == "create" && unwrapped.arguments.size == 1) {
                val owner = resolved?.declaringType()?.qualifiedName
                if (owner == "com.mojang.serialization.codecs.RecordCodecBuilder") return true
                val scopeText = unwrapped.scope.orElse(null)?.toString()
                if (scopeText == "RecordCodecBuilder" || scopeText == "com.mojang.serialization.codecs.RecordCodecBuilder") {
                    val hasImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.mojang.serialization.codecs.RecordCodecBuilder" }
                    if (scopeText.contains('.') || hasImport) return true
                }
            }
            if (unwrapped.nameAsString == "codec" && unwrapped.arguments.isEmpty()) {
                val scopeType = unwrapped.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().erasure().describe() }.getOrNull() }
                if (scopeType == "com.mojang.serialization.MapCodec") return true
            }
            return false
        }
        val fieldName = when (unwrapped) {
            is FieldAccessExpr -> unwrapped.nameAsString
            is NameExpr -> unwrapped.nameAsString
            else -> return false
        }
        val ownerFqn = runCatching {
            val decl = when (unwrapped) {
                is FieldAccessExpr -> unwrapped.resolve()
                is NameExpr -> unwrapped.resolve()
                else -> null
            }
            if (decl?.isField == true) decl.asField().declaringType().qualifiedName else null
        }.getOrNull() ?: run {
            if (unwrapped is FieldAccessExpr) {
                val scopeName = unwrapped.scope.toString()
                unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == scopeName }?.nameAsString
                    ?: unit.packageDeclaration.map { "${it.nameAsString}.$scopeName" }.orElse(scopeName)
            } else {
                unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).firstOrNull()?.fullyQualifiedName?.orElse(null)
            }
        } ?: return false
        val searchUnits = if (projectUnits.isNotEmpty()) projectUnits else listOf(unit)
        for (u in searchUnits) {
            for (decl in u.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                if (decl.fullyQualifiedName.orElse(null) != ownerFqn) continue
                for (field in decl.fields) {
                    if (!field.isStatic || !field.isFinal) continue
                    for (variable in field.variables) {
                        if (variable.nameAsString != fieldName) continue
                        val init = variable.initializer.orElse(null) ?: return false
                        return isProvenRecordMapCodec(init, u, types, depth + 1)
                    }
                }
            }
        }
        return false
    }

    private fun compound(type: Type): Boolean = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.nbt.CompoundTag"

    private fun note(project: Path, unit: CompilationUnit, call: MethodCallExpr) {
        val file = unit.storage.map { runCatching { project.relativize(it.path) }.getOrDefault(it.path).toString().replace('\\', '/') }.orElse("?")
        notes.getOrPut(key(project)) { linkedSetOf() } += ReportNote(SECTION, "`$file:${call.begin.map { it.line }.orElse(0)}` `${call.toString().replace(Regex("\\s+"), " ")}`: " +
            "the attachment keeps its 21.1 saved form: LegacyAttachments stores the compound serializeNBT returns as its 26.1.2 child compound under the " +
            "same id (none when null, AttachmentHolder.java:120-137; 21.1 :122-144) and reads the whole child back through the same default value " +
            "construction and deserializeNBT (26.1.2 :144-165; 21.1 :151-172), with the registries of the input and of the output's registry ops " +
            "(the holder's registries every 26.1.2 attachment save is created with, as 21.1 passed them)")
    }

    fun generated(project: Path): Map<Path, String> {
        if (key(project) !in users) return emptyMap()
        val pkg = packageName(project)
        val root = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        return mapOf(
            root.resolve("INBTSerializable.java") to template("LegacyNbtSerializable").replace("@PACKAGE@", pkg),
            root.resolve("LegacyAttachments.java") to template("LegacyAttachments").replace("@PACKAGE@", pkg)
                .replace("@MODID@", Neo2612Datagen().modId(project)))
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing data attachment template $name"
    }.bufferedReader().use { it.readText() }

    private fun packageName(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.attachment"

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    companion object {
        private const val SECTION = "26.1.2 data attachments"
        private const val UTIL = "net.neoforged.neoforge.common.util"
        private const val SERIALIZABLE = "$UTIL.INBTSerializable"
        private const val ATTACHMENT_TYPE = "net.neoforged.neoforge.attachment.AttachmentType"
        private const val ATTACHMENT_SERIALIZER = "net.neoforged.neoforge.attachment.IAttachmentSerializer"
        private const val CHANGED = "NeoForge 26.1.2 removed INBTSerializable and reads and writes data attachments as ValueInput/ValueOutput child compounds"
    }
}
