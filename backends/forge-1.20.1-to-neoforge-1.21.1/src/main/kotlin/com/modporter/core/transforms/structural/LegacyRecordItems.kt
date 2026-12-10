/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.transforms.util.JavaSourceText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.math.ceil

/** Preserves Forge RecordItem metadata while moving it into 1.21.1 jukebox-song data. */
internal object LegacyRecordItems {
    const val RULE_ID = "struct-legacy-record-items"

    private const val RECORD_ITEM = "net.minecraft.world.item.RecordItem"
    private const val ITEM = "net.minecraft.world.item.Item"
    private const val SOUND_EVENT = "net.minecraft.sounds.SoundEvent"
    private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
    private const val RESOURCE_KEY = "net.minecraft.resources.ResourceKey"
    private const val REGISTRIES = "net.minecraft.core.registries.Registries"
    private const val FORGE_DEFERRED_REGISTER = "net.minecraftforge.registries.DeferredRegister"
    private const val NEOFORGE_DEFERRED_REGISTER = "net.neoforged.neoforge.registries.DeferredRegister"
    private const val FORGE_REGISTRY_OBJECT = "net.minecraftforge.registries.RegistryObject"
    private const val NEOFORGE_DEFERRED_HOLDER = "net.neoforged.neoforge.registries.DeferredHolder"
    private const val FORGE_REGISTRIES = "net.minecraftforge.registries.ForgeRegistries"
    private const val BUILT_IN_REGISTRIES = "net.minecraft.core.registries.BuiltInRegistries"
    private const val HELPER_SIMPLE = "LegacyRecordItems"
    private const val HELPER_TEMPLATE = "/compat/LegacyRecordItems.java.template"

    private val json = Json { prettyPrint = true; prettyPrintIndent = "  " }
    private val knownTypes = setOf(
        RECORD_ITEM, ITEM, SOUND_EVENT, RESOURCE_LOCATION, RESOURCE_KEY, REGISTRIES,
        FORGE_DEFERRED_REGISTER, NEOFORGE_DEFERRED_REGISTER, FORGE_REGISTRY_OBJECT,
        NEOFORGE_DEFERRED_HOLDER, FORGE_REGISTRIES, BUILT_IN_REGISTRIES, "java.lang.String"
    )

    data class Result(val changes: List<Change>, val gates: List<String>) {
        companion object { val EMPTY = Result(emptyList(), emptyList()) }
    }

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): Result = try {
        migrateChecked(pass, projectDir, dryRun)
    } catch (abort: AdmissionAbort) {
        Result(emptyList(), listOf(abort.message ?: "Legacy RecordItem admission failed"))
    } catch (failure: Exception) {
        Result(
            emptyList(),
            listOf("Legacy RecordItem migration failed before commit: " +
                (failure.message ?: failure::class.java.simpleName))
        )
    }

    private fun migrateChecked(
        pass: StructuralRefactorPass,
        projectDir: Path,
        dryRun: Boolean
    ): Result {
        val moduleDir = GradleModLayout.modModule(projectDir)
        val javaRoot = moduleDir.resolve("src/main/java")
        if (!Files.isDirectory(javaRoot)) return Result.EMPTY
        val files = JavaSourceText.walkJavaSourceRoots(javaRoot).use { paths ->
            paths.filter { it.isRegularFile() && it.extension == "java" }
                .filter { !it.toString().replace('\\', '/').contains("/com/modporter/generated/") }
                .sorted().toList()
        }
        val sourceTexts = files.associateWith { it.readText() }
        val recordName = Regex("\\b(?:RecordItem|LegacyRecordItems)\\b")
        if (sourceTexts.values.none { recordName.containsMatchIn(JavaSourceText.maskCommentsAndLiterals(it)) }) return Result.EMPTY
        val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
        )
        val sources = files.map { path ->
            val text = sourceTexts.getValue(path)
            val result = parser.parse(text)
            if (!result.isSuccessful || result.result.isEmpty) {
                abort("Legacy RecordItem preflight could not parse $path: " +
                    result.problems.joinToString("; ") { it.verboseMessage })
            }
            SourceFile(path, text, result.result.orElseThrow())
        }
        val index = SourceIndex(sources)
        val helperPackage by lazy { pass.detectRequiredGeneratedCompatPackage(projectDir, "legacy record items") }
        val helperFqn by lazy { "$helperPackage.$HELPER_SIMPLE" }

        val pending = mutableListOf<Pending>()
        sources.forEach { file ->
            file.unit.findAll(ObjectCreationExpr::class.java).forEach { creation ->
                if (creation.type.nameAsString != "RecordItem") return@forEach
                val recordType = index.resolveType(creation.type, file)
                    ?: abort("Ambiguous or unresolved RecordItem construction in ${file.path}")
                if (recordType != RECORD_ITEM) return@forEach
                if (index.sourceOwns(RECORD_ITEM)) abort("Source class shadows native RecordItem in ${file.path}")
                if (creation.anonymousClassBody.isPresent) {
                    abort("Legacy RecordItem refuses anonymous construction in ${file.path}")
                }
                if (creation.arguments.size != 4) {
                    abort("Legacy RecordItem requires the four-argument Forge constructor in ${file.path}")
                }
                pending += Pending(file, creation, creation.arguments.toList(), false)
            }
            file.unit.findAll(MethodCallExpr::class.java).forEach { call ->
                val scope = call.scope.orElse(null)?.toString()
                if (call.nameAsString != "create" || scope == null ||
                    !scope.startsWith("com.modporter.generated.") || !scope.endsWith(".$HELPER_SIMPLE") || scope != helperFqn) {
                    return@forEach
                }
                if (call.arguments.size != 5) {
                    abort("Legacy RecordItem replay helper in ${file.path} must have five arguments")
                }
                pending += Pending(file, call, call.arguments.take(4), true)
            }
        }
        if (pending.isEmpty()) return Result.EMPTY
        val candidates = pending.map { admit(it, index) }
        val duplicateIds = candidates.groupBy { it.songId }.filterValues { it.size > 1 }
        if (duplicateIds.isNotEmpty()) {
            abort("Legacy RecordItem found duplicate song ids: ${duplicateIds.keys.sorted().joinToString()}")
        }

        val outputs = mutableListOf<Output>()
        candidates.filter { !it.replay }.groupBy { it.file }.forEach { (file, owned) ->
            LexicalPreservingPrinter.setup(file.unit)
            owned.forEach { (it.node as ObjectCreationExpr).replace(replacement(it, helperFqn)) }
            val rendered = LexicalPreservingPrinter.print(file.unit).normalized()
            val check = parser.parse(rendered)
            if (!check.isSuccessful || check.result.isEmpty) {
                abort("Legacy RecordItem printed source did not reparse for ${file.path}: " +
                    check.problems.joinToString("; ") { it.verboseMessage })
            }
            outputs += Output(
                file.path, file.text, rendered,
                "Route legacy RecordItem through the metadata-preserving helper"
            )
        }

        val helperPath = javaRoot.resolve(helperPackage.replace('.', '/') + "/$HELPER_SIMPLE.java")
        val helper = loadTemplate().replace("@PACKAGE@", helperPackage).normalized()
        if (!helperPath.exists()) {
            outputs += Output(helperPath, null, helper, "Generate legacy RecordItem preservation helper")
        } else if (helperPath.readText().normalized() != helper) {
            abort("Legacy RecordItem helper path is owned by different source: $helperPath")
        }

        val resources = moduleDir.resolve("src/main/resources")
        candidates.forEach { candidate ->
            val path = resourcePath(resources, candidate)
            val expected = renderSong(candidate)
            if (!path.exists()) {
                outputs += Output(path, null, expected, "Emit jukebox song metadata for ${candidate.songId}")
            } else {
                val actual = runCatching { json.parseToJsonElement(path.readText()) }.getOrElse {
                    abort("Legacy RecordItem song resource is invalid JSON: $path: ${it.message}")
                }
                if (actual != json.parseToJsonElement(expected)) {
                    abort("Legacy RecordItem song resource conflicts with source metadata: $path")
                }
            }
        }
        val changed = outputs.filter { it.before?.normalized() != it.after.normalized() }
        if (!dryRun) writeFamily(changed)
        return Result(changed.map {
            Change(
                it.path, 1, it.description, it.before?.take(200) ?: "(missing file)",
                it.after.take(200), Confidence.HIGH, RULE_ID
            )
        }, emptyList())
    }

    private fun admit(pending: Pending, index: SourceIndex): Candidate {
        val registration = registrationFor(pending.node)
            ?: abort("Legacy RecordItem in ${pending.file.path} is not the complete item registration supplier")
        val itemPath = (registration.arguments[0] as? StringLiteralExpr)?.asString()
            ?: abort("Legacy RecordItem item path must be a string literal in ${pending.file.path}")
        validatePath("item", itemPath)
        val itemRegister = index.resolveRegister(
            pending.file, registration.scope.orElse(null), RegistryKind.ITEM
        )
        val comparator = index.intConstant(pending.arguments[0], pending.file)
            ?: abort("Legacy RecordItem comparator must be a constant int in ${pending.file.path}")
        val ticks = index.intConstant(pending.arguments[3], pending.file)
            ?: abort("Legacy RecordItem duration must be a constant int in ${pending.file.path}")
        if (comparator !in 0..15) abort("Legacy RecordItem comparator $comparator is outside 0..15")
        if (ticks <= 0) abort("Legacy RecordItem duration must be positive; found $ticks")
        val seconds = ticks.toFloat() / 20.0f
        if (!seconds.isFinite() || ceil(seconds * 20.0f).toInt() != ticks) {
            abort("Legacy RecordItem duration $ticks cannot round-trip through length_in_seconds")
        }
        val soundId = index.resolveSound(pending.arguments[1], pending.file)
        val songId = "${itemRegister.namespace}:$itemPath"
        if (pending.replay && !index.matchesKey(
                (pending.node as MethodCallExpr).arguments[4], pending.file,
                itemRegister.namespace, itemPath
            )
        ) abort("Legacy RecordItem replay key does not match $songId")
        return Candidate(
            pending.file, pending.node, pending.arguments, pending.replay,
            itemRegister.namespaceExpression.clone(), itemRegister.namespace,
            itemPath, songId, soundId, comparator, ticks, seconds
        )
    }

    private fun registrationFor(node: Expression): MethodCallExpr? {
        val lambda = node.findAncestor(LambdaExpr::class.java).orElse(null) ?: return null
        val body = lambda.expressionBody.orElse(null)
            ?: (lambda.body as? ExpressionStmt)?.expression ?: return null
        if (body.unwrap() !== node) return null
        val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        return call.takeIf {
            it.nameAsString == "register" && it.arguments.size == 2 && it.arguments[1] === lambda
        }
    }

    private fun replacement(candidate: Candidate, helperFqn: String): MethodCallExpr {
        val parser = JavaParser()
        fun parsed(value: String) = parser.parseExpression<Expression>(value).result.orElseThrow()
        val call = MethodCallExpr(parsed(helperFqn), "create")
        candidate.arguments.forEach { call.addArgument(it.clone()) }
        val location = MethodCallExpr(parsed(RESOURCE_LOCATION), "fromNamespaceAndPath")
            .addArgument(candidate.namespaceExpression.clone())
            .addArgument(StringLiteralExpr(candidate.itemPath))
        val key = MethodCallExpr(parsed(RESOURCE_KEY), "create")
            .addArgument(FieldAccessExpr(parsed(REGISTRIES), "JUKEBOX_SONG"))
            .addArgument(location)
        return call.addArgument(key)
    }

    private fun renderSong(candidate: Candidate): String = json.encodeToString(
        JsonObject.serializer(),
        JsonObject(linkedMapOf(
            "sound_event" to JsonPrimitive(candidate.soundId),
            "description" to JsonObject(mapOf(
                "translate" to JsonPrimitive(
                    "item.${candidate.namespace}.${candidate.itemPath.replace('/', '.')}.desc"
                )
            )),
            "length_in_seconds" to JsonPrimitive(candidate.seconds),
            "comparator_output" to JsonPrimitive(candidate.comparator)
        ))
    ).normalized()

    private fun resourcePath(resources: Path, candidate: Candidate): Path {
        val base = resources.resolve("data").resolve(candidate.namespace).resolve("jukebox_song")
            .toAbsolutePath().normalize()
        val target = base.resolve(candidate.itemPath + ".json").toAbsolutePath().normalize()
        if (!target.startsWith(base)) abort("Legacy RecordItem resource path escapes its namespace")
        return target
    }

    private fun validatePath(kind: String, value: String) {
        if (!Regex("[a-z0-9/._-]+").matches(value) || value.startsWith('/') ||
            value.endsWith('/') || value.split('/').any { it.isBlank() || it == "." || it == ".." }
        ) abort("Legacy RecordItem $kind path is not canonical: $value")
    }

    private fun loadTemplate(): String = LegacyRecordItems::class.java
        .getResourceAsStream(HELPER_TEMPLATE)
        ?.bufferedReader(StandardCharsets.UTF_8)
        ?.use { it.readText() }
        ?.normalized()
        ?: abort("Missing Legacy RecordItem helper template $HELPER_TEMPLATE")

    private fun writeFamily(outputs: List<Output>) {
        val staged = linkedMapOf<Output, Path>()
        val committed = mutableListOf<Output>()
        try {
            outputs.forEach { output ->
                output.path.parent.createDirectories()
                val temp = Files.createTempFile(
                    output.path.parent, ".modporter-legacy-record-items-", ".tmp"
                )
                Files.writeString(temp, output.after, StandardCharsets.UTF_8)
                staged[output] = temp
            }
            staged.forEach { (output, temp) ->
                Files.move(temp, output.path, ATOMIC_MOVE, REPLACE_EXISTING)
                committed += output
            }
        } catch (failure: Exception) {
            committed.asReversed().forEach { output ->
                runCatching {
                    if (output.before == null) Files.deleteIfExists(output.path) else {
                        val rollback = Files.createTempFile(output.path.parent, ".record-rollback-", ".tmp")
                        Files.writeString(rollback, output.before, StandardCharsets.UTF_8)
                        Files.move(rollback, output.path, ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                }.exceptionOrNull()?.let(failure::addSuppressed)
            }
            throw failure
        } finally {
            staged.values.forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun Expression.unwrap(): Expression {
        var value = this
        while (value is EnclosedExpr) value = value.inner
        return value
    }
    private fun String.normalized() = replace("\r\n", "\n").trimEnd() + "\n"
    private fun abort(message: String): Nothing = throw AdmissionAbort(message)
    private class AdmissionAbort(message: String) : RuntimeException(message)

    private data class SourceFile(val path: Path, val text: String, val unit: CompilationUnit) {
        val packageName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
    }
    private data class Pending(
        val file: SourceFile,
        val node: Expression,
        val arguments: List<Expression>,
        val replay: Boolean
    )
    private data class Candidate(
        val file: SourceFile,
        val node: Expression,
        val arguments: List<Expression>,
        val replay: Boolean,
        val namespaceExpression: Expression,
        val namespace: String,
        val itemPath: String,
        val songId: String,
        val soundId: String,
        val comparator: Int,
        val ticks: Int,
        val seconds: Float
    )
    private data class SourceField(
        val file: SourceFile,
        val variable: VariableDeclarator,
        val declaration: FieldDeclaration
    )
    private data class RegisterBinding(
        val namespace: String,
        val namespaceExpression: Expression
    )
    private data class Output(
        val path: Path,
        val before: String?,
        val after: String,
        val description: String
    )
    private enum class RegistryKind { ITEM, SOUND }

    private class SourceIndex(files: List<SourceFile>) {
        private val byFqn = linkedMapOf<String, SourceFile>()
        private val bySimple = linkedMapOf<String, MutableList<String>>()

        init {
            files.forEach { file ->
                file.unit.types.forEach { type ->
                    val fqn = if (file.packageName.isBlank()) type.nameAsString
                        else "${file.packageName}.${type.nameAsString}"
                    if (byFqn.put(fqn, file) != null) abort("Duplicate source type $fqn")
                    bySimple.getOrPut(type.nameAsString) { mutableListOf() } += fqn
                }
            }
        }

        fun resolveType(type: ClassOrInterfaceType, file: SourceFile) =
            resolveTypeName(type.nameWithScope, file)

        fun sourceOwns(name: String): Boolean = name in byFqn

        fun intConstant(expression: Expression, file: SourceFile, seen: Set<VariableDeclarator> = emptySet()): Int? {
            val value = expression.unwrap()
            return when (value) {
                is IntegerLiteralExpr -> runCatching { value.asInt() }.getOrNull()
                is com.github.javaparser.ast.expr.UnaryExpr -> {
                    val operand = intConstant(value.expression, file, seen) ?: return null
                    when (value.operator) {
                        com.github.javaparser.ast.expr.UnaryExpr.Operator.PLUS -> operand
                        com.github.javaparser.ast.expr.UnaryExpr.Operator.MINUS -> -operand
                        com.github.javaparser.ast.expr.UnaryExpr.Operator.BITWISE_COMPLEMENT -> operand.inv()
                        else -> null
                    }
                }
                is com.github.javaparser.ast.expr.BinaryExpr -> {
                    val left = intConstant(value.left, file, seen) ?: return null
                    val right = intConstant(value.right, file, seen) ?: return null
                    runCatching { when (value.operator) {
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS -> left + right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.MINUS -> left - right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.MULTIPLY -> left * right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.DIVIDE -> left / right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.REMAINDER -> left % right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.BINARY_AND -> left and right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.BINARY_OR -> left or right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.XOR -> left xor right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.LEFT_SHIFT -> left shl right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.SIGNED_RIGHT_SHIFT -> left shr right
                        com.github.javaparser.ast.expr.BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT -> left ushr right
                        else -> return null
                    } }.getOrNull()
                }
                is com.github.javaparser.ast.expr.NameExpr, is FieldAccessExpr -> {
                    val field = resolveField(value, file) ?: return null
                    if (!field.declaration.isStatic || !field.declaration.isFinal ||
                        field.variable.type.asString() != "int" || field.variable in seen) return null
                    val initializer = field.variable.initializer.orElse(null) ?: return null
                    intConstant(initializer, field.file, seen + field.variable)
                }
                else -> null
            }
        }

        private fun resolveTypeName(name: String, file: SourceFile): String? {
            if (name.contains('.')) {
                val first = name.substringBefore('.')
                explicitImports(file)[first]?.let { return it + name.removePrefix(first) }
                if (name.first().isLowerCase()) return name
            }
            val simple = name.substringAfterLast('.')
            if (file.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simple }) {
                return if (file.packageName.isBlank()) simple else "${file.packageName}.$simple"
            }
            explicitImports(file)[simple]?.let { return it }
            val local = if (file.packageName.isBlank()) simple else "${file.packageName}.$simple"
            if (local in byFqn) return local
            val wildcards = wildcardImports(file)
            val project = bySimple[simple].orEmpty().filter {
                it.substringBeforeLast('.', "") in wildcards
            }
            if (project.size == 1) return project.single()
            if (project.size > 1) return null
            return knownTypes.singleOrNull {
                it.substringAfterLast('.') == simple && it.substringBeforeLast('.') in wildcards
            } ?: knownTypes.singleOrNull { it == name }
                ?: if (simple == "String") "java.lang.String" else null
        }

        fun resolveRegister(
            file: SourceFile,
            scope: Expression?,
            kind: RegistryKind
        ): RegisterBinding {
            val field = resolveField(scope ?: abort("Registry call has no receiver"), file)
                ?: abort("Registry receiver is not a source field in ${file.path}")
            if (!field.declaration.isStatic || !field.declaration.isFinal) {
                abort("DeferredRegister ${field.variable.nameAsString} must be static final")
            }
            val type = field.variable.type as? ClassOrInterfaceType
                ?: abort("DeferredRegister ${field.variable.nameAsString} has unsupported type")
            val owner = resolveType(type, field.file)
            if (owner !in setOf(FORGE_DEFERRED_REGISTER, NEOFORGE_DEFERRED_REGISTER)) {
                abort("${field.variable.nameAsString} is not a canonical DeferredRegister")
            }
            val element = type.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType
                ?: abort("DeferredRegister ${field.variable.nameAsString} must have one type argument")
            val expected = if (kind == RegistryKind.ITEM) ITEM else SOUND_EVENT
            if (resolveType(element, field.file) != expected) {
                abort("DeferredRegister ${field.variable.nameAsString} is not bound to $expected")
            }
            val create = field.variable.initializer.orElse(null)?.unwrap() as? MethodCallExpr
                ?: abort("DeferredRegister ${field.variable.nameAsString} has no create call")
            if (create.nameAsString != "create" || create.arguments.size != 2 ||
                create.scope.orElse(null)?.let { resolveTypeExpression(it, field.file) } != owner
            ) abort("DeferredRegister ${field.variable.nameAsString} has unsupported initializer")
            if (!isRegistryKey(create.arguments[0], field.file, kind)) {
                abort("DeferredRegister ${field.variable.nameAsString} targets the wrong registry")
            }
            val namespace = stringValue(create.arguments[1], field.file)
                ?: abort("DeferredRegister namespace is not a source string constant")
            if (!Regex("[a-z0-9_.-]+").matches(namespace)) abort("Invalid namespace $namespace")
            return RegisterBinding(namespace, create.arguments[1])
        }

        private fun isRegistryKey(value: Expression, file: SourceFile, kind: RegistryKind): Boolean {
            val field = value.unwrap() as? FieldAccessExpr ?: return false
            val owner = resolveTypeExpression(field.scope, file)
            return if (kind == RegistryKind.ITEM) {
                owner == FORGE_REGISTRIES && field.nameAsString == "ITEMS" ||
                    owner == REGISTRIES && field.nameAsString == "ITEM" ||
                    owner == BUILT_IN_REGISTRIES && field.nameAsString == "ITEM"
            } else {
                owner == FORGE_REGISTRIES && field.nameAsString == "SOUND_EVENTS" ||
                    owner == REGISTRIES && field.nameAsString == "SOUND_EVENT" ||
                    owner == BUILT_IN_REGISTRIES && field.nameAsString == "SOUND_EVENT"
            }
        }

        fun resolveSound(value: Expression, file: SourceFile): String {
            val raw = value.unwrap()
            val reference = if (raw is MethodCallExpr && raw.nameAsString == "get" &&
                raw.arguments.isEmpty() && raw.scope.isPresent
            ) raw.scope.get().unwrap() else raw
            val field = resolveField(reference, file)
                ?: abort("RecordItem sound is not a source-owned registry field in ${file.path}")
            if (!field.declaration.isStatic || !field.declaration.isFinal) {
                abort("Sound holder ${field.variable.nameAsString} must be static final")
            }
            admitSoundHolder(field)
            val initializer = field.variable.initializer.orElse(null)?.unwrap() as? MethodCallExpr
                ?: abort("Sound holder ${field.variable.nameAsString} has no registration initializer")
            val registryReceiver = initializer.scope.orElse(null)?.let { resolveField(it, field.file) }
            val id = if (initializer.nameAsString == "register" && registryReceiver != null) {
                soundRegister(initializer, field.file, emptyMap())
            } else soundHelper(initializer, field)
            return "${id.first}:${id.second}"
        }

        private fun admitSoundHolder(field: SourceField) {
            val type = field.variable.type as? ClassOrInterfaceType
                ?: abort("Sound holder has unsupported type")
            val owner = resolveType(type, field.file)
            val args = type.typeArguments.orElse(null).orEmpty()
                .filterIsInstance<ClassOrInterfaceType>().map { resolveType(it, field.file) }
            val valid = owner == FORGE_REGISTRY_OBJECT && args.singleOrNull() == SOUND_EVENT ||
                owner == NEOFORGE_DEFERRED_HOLDER && args.size == 2 && args.last() == SOUND_EVENT
            if (!valid) abort("Sound holder ${field.variable.nameAsString} is not a SoundEvent handle")
        }

        private fun soundHelper(call: MethodCallExpr, holder: SourceField): Pair<String, String> {
            if (call.scope.isPresent &&
                resolveTypeExpression(call.scope.get(), holder.file) != topLevelFqn(holder.file)
            ) abort("Sound helper owner is not source-local")
            val methods = holder.file.unit.findAll(MethodDeclaration::class.java).filter {
                it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size
            }
            if (methods.size != 1 || !methods.single().isStatic || methods.single().body.isEmpty) {
                abort("Sound helper ${call.nameAsString} is ambiguous or unsupported")
            }
            val method = methods.single()
            val returned = method.body.orElseThrow().statements.singleOrNull() as? ReturnStmt
                ?: abort("Sound helper ${call.nameAsString} must contain one return")
            val register = returned.expression.orElse(null)?.unwrap() as? MethodCallExpr
                ?: abort("Sound helper ${call.nameAsString} does not return registration")
            val env = method.parameters.mapIndexed { i, p -> p.nameAsString to call.arguments[i] }.toMap()
            return soundRegister(register, holder.file, env)
        }

        private fun soundRegister(
            call: MethodCallExpr,
            file: SourceFile,
            env: Map<String, Expression>
        ): Pair<String, String> {
            if (call.nameAsString != "register" || call.arguments.size != 2) {
                abort("Sound holder is not initialized by DeferredRegister.register")
            }
            val register = resolveRegister(file, call.scope.orElse(null), RegistryKind.SOUND)
            val path = stringValue(call.arguments[0], file, env)
                ?: abort("Sound registration path is not source-resolvable")
            validatePath("sound", path)
            validateFactory(call.arguments[1], file, env, register.namespace, path)
            return register.namespace to path
        }

        private fun validateFactory(
            supplier: Expression,
            file: SourceFile,
            env: Map<String, Expression>,
            namespace: String,
            path: String
        ) {
            val lambda = supplier.unwrap() as? LambdaExpr
                ?: abort("Sound registration must use a source-visible lambda")
            val body = lambda.expressionBody.orElse(null)
                ?: (lambda.body as? ExpressionStmt)?.expression
                ?: abort("Sound registration lambda must return one expression")
            val factory = body.unwrap() as? MethodCallExpr
                ?: abort("Sound registration lambda does not call SoundEvent factory")
            if (factory.nameAsString !in setOf("createVariableRangeEvent", "createFixedRangeEvent") ||
                factory.arguments.isEmpty() ||
                factory.scope.orElse(null)?.let { resolveTypeExpression(it, file) } != SOUND_EVENT
            ) abort("Sound registration does not use canonical SoundEvent factory")
            val actual = location(factory.arguments[0], file, env)
                ?: abort("SoundEvent location is not source-resolvable")
            if (actual != namespace to path) {
                abort("SoundEvent location ${actual.first}:${actual.second} differs from $namespace:$path")
            }
        }

        private fun location(
            expression: Expression,
            file: SourceFile,
            env: Map<String, Expression>,
            allowSourceFactory: Boolean = true
        ): Pair<String, String>? {
            val value = expression.unwrap()
            val args = when (value) {
                is ObjectCreationExpr -> {
                    if (resolveType(value.type, file) != RESOURCE_LOCATION || value.arguments.size != 2) {
                        return null
                    }
                    value.arguments
                }
                is MethodCallExpr -> {
                    if (value.nameAsString != "fromNamespaceAndPath" || value.arguments.size != 2 ||
                        value.scope.orElse(null)?.let { resolveTypeExpression(it, file) } != RESOURCE_LOCATION
                    ) return if (allowSourceFactory) sourceLocationFactory(value, file, env) else null
                    value.arguments
                }
                else -> return null
            }
            val namespace = stringValue(args[0], file, env) ?: return null
            val path = stringValue(args[1], file, env) ?: return null
            return namespace to path
        }

        private fun sourceLocationFactory(call: MethodCallExpr, caller: SourceFile, env: Map<String, Expression>): Pair<String, String>? {
            val scope = call.scope.orElse(null) ?: return null
            val owner = resolveTypeExpression(scope, caller) ?: return null
            val declarationFile = byFqn[owner] ?: return null
            val declaringType = declarationFile.unit.types.singleOrNull { it.fullyQualifiedName.orElse(null) == owner } ?: return null
            val method = declaringType.methods.singleOrNull { it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size }
                ?: return null
            val resultType = method.type as? ClassOrInterfaceType ?: return null
            if (!method.isStatic || resolveType(resultType, declarationFile) != RESOURCE_LOCATION) return null
            val parameters = method.parameters.map { parameter ->
                val type = parameter.type as? ClassOrInterfaceType ?: return null
                if (parameter.isVarArgs || resolveType(type, declarationFile) != "java.lang.String") return null
                parameter.nameAsString
            }
            val values = call.arguments.map { argument ->
                StringLiteralExpr(stringValue(argument, caller, env) ?: return null)
            }
            val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) ?: return null
            return location(returned, declarationFile, parameters.zip(values).toMap(), allowSourceFactory = false)
        }

        private fun stringValue(
            expression: Expression,
            file: SourceFile,
            env: Map<String, Expression> = emptyMap(),
            seen: MutableSet<String> = mutableSetOf()
        ): String? {
            val value = expression.unwrap()
            if (value is StringLiteralExpr) return value.asString()
            if (value is com.github.javaparser.ast.expr.NameExpr && value.nameAsString in env) {
                return stringValue(env.getValue(value.nameAsString), file, emptyMap(), seen)
            }
            if (value is MethodCallExpr && value.nameAsString == "toLowerCase" && value.arguments.size == 1) {
                val locale = value.getArgument(0) as? FieldAccessExpr ?: return null
                if (locale.nameAsString != "ROOT" || resolveTypeExpression(locale.scope, file) != "java.util.Locale") return null
                return value.scope.orElse(null)?.let { stringValue(it, file, env, seen) }?.lowercase(java.util.Locale.ROOT)
            }
            val field = resolveField(value, file) ?: return null
            val key = "${topLevelFqn(field.file)}#${field.variable.nameAsString}"
            val type = field.variable.type as? ClassOrInterfaceType ?: return null
            if (!seen.add(key) || !field.declaration.isStatic || !field.declaration.isFinal ||
                resolveType(type, field.file) != "java.lang.String"
            ) return null
            val answer = field.variable.initializer.orElse(null)?.let {
                stringValue(it, field.file, emptyMap(), seen)
            }
            seen.remove(key)
            return answer
        }

        fun matchesKey(
            expression: Expression,
            file: SourceFile,
            namespace: String,
            path: String
        ): Boolean {
            val key = expression.unwrap() as? MethodCallExpr ?: return false
            if (key.nameAsString != "create" || key.arguments.size != 2 ||
                key.scope.orElse(null)?.let { resolveTypeExpression(it, file) } != RESOURCE_KEY
            ) return false
            val registry = key.arguments[0].unwrap() as? FieldAccessExpr ?: return false
            return registry.nameAsString == "JUKEBOX_SONG" &&
                resolveTypeExpression(registry.scope, file) == REGISTRIES &&
                location(key.arguments[1], file, emptyMap()) == namespace to path
        }

        private fun resolveField(expression: Expression, file: SourceFile): SourceField? {
            return when (val value = expression.unwrap()) {
                is com.github.javaparser.ast.expr.NameExpr -> fieldIn(file, value.nameAsString)
                is FieldAccessExpr -> {
                    val owner = resolveTypeExpression(value.scope, file) ?: return null
                    val ownerFile = byFqn[owner] ?: return null
                    fieldIn(ownerFile, value.nameAsString)
                }
                else -> null
            }
        }

        private fun fieldIn(file: SourceFile, name: String): SourceField? = file.unit
            .findAll(VariableDeclarator::class.java)
            .mapNotNull { variable ->
                val declaration = variable.parentNode.orElse(null) as? FieldDeclaration
                    ?: return@mapNotNull null
                if (variable.nameAsString == name) SourceField(file, variable, declaration) else null
            }
            .singleOrNull()

        private fun resolveTypeExpression(expression: Expression, file: SourceFile) =
            resolveTypeName(expression.unwrap().toString(), file)

        private fun explicitImports(file: SourceFile) = file.unit.imports
            .filter { !it.isStatic && !it.isAsterisk }
            .associate { it.name.identifier to it.nameAsString }

        private fun wildcardImports(file: SourceFile) = file.unit.imports
            .filter { !it.isStatic && it.isAsterisk }
            .map { it.nameAsString }.toSet()

        private fun topLevelFqn(file: SourceFile): String? {
            val type = file.unit.types.singleOrNull() ?: return null
            return if (file.packageName.isBlank()) type.nameAsString
                else "${file.packageName}.${type.nameAsString}"
        }
    }
}
