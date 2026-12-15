package com.modporter.rules.forge1182to1192

import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.WildcardType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Renamed typed handles for the same Forge registry keys. */
internal class ForgeRegistryFieldRenames private constructor(
    private val supported: Set<String>?, entityOwned: Boolean
) : Pass {
    @JvmOverloads constructor(supported: Set<String>? = null) : this(supported, false)

    // Subtract one independently attributed role, not the 1.18.1 common subset.
    // In particular keep fully-qualified owners and the ordinary rule reports.
    internal constructor(owner: ForgeNamedResourceContracts) : this(null, true) {
        require(owner.registeredEntityNames)
    }

    override val name = "Forge registry handle renames"
    override val order = 13
    private val rule = "forge-typed-registry-handle-rename"
    override val registeredRuleIds = if (supported == null) setOf(rule) else emptySet()
    private val registry = "net.minecraftforge.registries.ForgeRegistries"
    private val renames = mapOf("ENTITIES" to "ENTITY_TYPES", "BLOCK_ENTITIES" to "BLOCK_ENTITY_TYPES")
        .filterKeys { (supported == null || it in supported) && (!entityOwned || it != "ENTITIES") }

    // Only the ordinary route opts in. A narrowed route or a pass sharing
    // ownership with an attribution profile must not consume these imports.
    private var importedOutput: ProjectCopy.PortOutput? = null
    private var onDemandLookups = false

    @JvmSynthetic
    internal fun withExplicitImports(output: ProjectCopy.PortOutput) = also {
        check(supported == null && renames.size == 2)
        it.importedOutput = output
        it.onDemandLookups = false
    }

    @JvmSynthetic
    internal fun withOrdinaryImports(output: ProjectCopy.PortOutput) = withExplicitImports(output).also {
        it.onDemandLookups = true
    }

    // A copy writer is not permission to migrate static imports on the common route.
    private var commonOutput: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forCommonOutput(output: ProjectCopy.PortOutput): ForgeRegistryFieldRenames {
        check(supported == setOf("BLOCK_ENTITIES") && importedOutput == null)
        commonOutput = output
        return this
    }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val edits = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        // A declared type or package may bind even when its source spelling differs.
        val owners by lazy {
            sourceDeclaredOwners(project, java)?.mapTo(mutableSetOf()) { it.javaLookupKey() }
        }
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (registry !in text || renames.keys.none { it in text }) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid or unsupported Java"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val sink = importedOutput
                if (sink != null) {
                    val selected = unit.imports.filter {
                        it.isStatic && !it.isAsterisk && it.name.identifier in renames &&
                            it.name.qualifier.orElse(null)?.asString() == registry
                    }
                    val star = if (onDemandLookups && selected.isEmpty()) unit.imports.firstOrNull {
                        it.isStatic && it.isAsterisk && it.nameAsString == registry
                    }?.takeIf {
                        unit.findAll(NameExpr::class.java).any { read -> read.nameAsString in renames }
                    } else null
                    if (selected.isNotEmpty() || star != null) {
                        val plan = importedValues(unit, selected, owners, file, text, star)
                        if (plan == null) {
                            val reason = if (star == null) "unproved explicit Forge registry import or value binding"
                                else "unproved on-demand Forge registry receiver group"
                            skipped += "${project.relativize(file)}: $reason"
                        } else {
                            if (apply) sink.writeString(file, plan.first)
                            edits += plan.second
                        }
                        continue
                    }
                }
                val imported = unit.imports.filter { !it.isAsterisk && it.name.identifier == "ForgeRegistries" }
                    .singleOrNull()?.let { !it.isStatic && it.nameAsString == registry } == true
                val checkedRoots = mutableMapOf<String, Boolean>()
                val changes = mutableListOf<Triple<Int, Int, String>>()
                for (field in unit.findAll(FieldAccessExpr::class.java)) {
                    val previous = field.nameAsString
                    val next = renames[previous] ?: continue
                    val simple = imported && (field.scope as? NameExpr)?.nameAsString == "ForgeRegistries"
                    val qualified = supported == null && qualifiedName(field.scope) == registry
                    if (!simple && !qualified) continue
                    val census = owners
                    val root = if (qualified) "net" else "ForgeRegistries"
                    val reason = when {
                        census == null || sourceOwnsQualifiedType(census, registry) ->
                            "historical or target Forge registry owner is not proved stock"
                        hasUnprovedInheritedQualifier(field) ->
                            "ForgeRegistries may resolve to an inherited member; attributed registry evidence is required"
                        !checkedRoots.getOrPut(root) { unambiguousRoot(unit, text, census, root, qualified) } ->
                            "ForgeRegistries is locally shadowed or the package root is ambiguous"
                        else -> null
                    }
                    if (reason != null) {
                        skipped += "${project.relativize(file)}:${field.begin.orElseThrow().line}: $reason"
                        continue
                    }
                    val start = field.name.begin.orElseThrow()
                    var lineStart = 0
                    repeat(start.line - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
                    val absolute = lineStart + start.column - 1
                    if (!text.startsWith(previous, absolute)) continue
                    changes += Triple(absolute, absolute + previous.length, next)
                    edits += Change(file, start.line, "Rename the handle for the same typed Forge registry",
                        previous, next, Confidence.HIGH, rule)
                }
                if (apply && changes.isNotEmpty()) {
                    val rewritten = changes.sortedByDescending { it.first }.fold(text) {
                        source, (from, until, next) -> source.replaceRange(from, until, next)
                    }
                    val writer = sink ?: commonOutput
                    if (writer == null) Files.writeString(file, rewritten) else writer.writeString(file, rewritten)
                }
            }
        }
        return PassResult(name, edits, skipped = skipped,
            acceptedMatches = if (supported == null) edits.map { rule } else emptyList())
    }

    /**
     * A single static import only supplies a value if a nearer declaration
     * does not win. Require one plain class (no inherited, local or anonymous
     * types), no competing declaration anywhere in the unit, and direct
     * expression-only slots. A mixed or incomplete group is left intact.
     */
    private fun importedValues(
        unit: CompilationUnit, selected: List<ImportDeclaration>, owners: Set<String>?, file: Path, text: String,
        star: ImportDeclaration?,
    ): Pair<String, List<Change>>? {
        if (owners == null || sourceOwnsQualifiedType(owners, registry) ||
            !checkedRoot(unit, text, owners, "net", true, star)) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return null

        if (star != null && (unit.imports.any { it !== star && it.isStatic } ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty())) return null
        val imports = selected.associateBy { it.name.identifier }
        if (imports.size != selected.size) return null
        val relevant = renames.keys + renames.values + "ForgeRegistries"
        // Import/package/annotation names are Name, not SimpleName. Reject
        // competing imports, destination spellings and mixed owner forms.
        for (part in unit.findAll(Name::class.java)) {
            if (part.identifier.javaLookupKey() !in relevant) continue
            if (part !== star?.name && selected.none { it.name === part || it.name.qualifier.orElse(null) === part }) return null
        }
        val uses = mutableListOf<SimpleName>()
        for (token in unit.findAll(SimpleName::class.java)) {
            if (token.identifier.javaLookupKey() !in relevant) continue
            val value = token.parentNode.orElse(null) as? NameExpr ?: return null
            if (star != null) {
                val slot = value.parentNode.orElse(null) as? MethodCallExpr ?: return null
                if (token.identifier !in renames || slot.nameAsString != "getValue" ||
                    !directRegistryLookup(unit, owner, owners, slot, value, onDemand = true)) return null
                uses += token
                continue
            }
            if (token.identifier !in imports) return null
            val direct = when (val slot = value.parentNode.orElse(null)) {
                is ReturnStmt -> slot.expression.orElse(null) === value
                is VariableDeclarator -> slot.initializer.orElse(null) === value
                is MethodCallExpr -> slot.arguments.any { it === value } ||
                    directRegistryLookup(unit, owner, owners, slot, value)
                is ObjectCreationExpr -> directHolderArguments(unit, owner, slot, imports.keys)
                else -> false
            }
            if (!direct) return null
            uses += token
        }
        if (star == null) {
            if (uses.map { it.identifier }.toSet() != imports.keys) return null
        } else {
            // Each accepted read is the entire return of a separate top-level
            // member. Another member would require its own import proof.
            if (uses.isEmpty() || uses.size != owner.members.size) return null
        }

        val offsets = mutableListOf(0)
        text.forEachIndexed { index, ch -> if (ch == '\n') offsets += index + 1 }
        val spans = mutableMapOf<Int, Change>()
        val sites = selected.map { it.name to it.name.identifier } + uses.map { it to it.identifier }
        for ((token, previous) in sites) {
            val end = token.end.orElse(null) ?: return null
            val line = offsets.getOrNull(end.line - 1) ?: return null
            val start = line + end.column - previous.length
            if (start < line || !text.startsWith(previous, start) || start in spans) return null
            spans[start] = Change(file, end.line, "Rename the handle for the same typed Forge registry",
                previous, renames.getValue(previous), Confidence.HIGH, rule)
        }
        val after = StringBuilder(text)
        for ((start, change) in spans.toSortedMap(reverseOrder())) {
            after.replace(start, start + change.before.length, change.after)
        }
        return after.toString() to spans.toSortedMap().values.toList()
    }

    /**
     * Rename only the original receiver. Presence, identifier and optional-key
     * lookups have distinct default/override behavior; do not derive one from another.
     */
    private fun directRegistryLookup(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        call: MethodCallExpr, receiver: NameExpr, onDemand: Boolean = false,
    ): Boolean {
        if (call.scope.orElse(null) !== receiver || call.typeArguments.isPresent) return false
        if (call.nameAsString == "getCodec") {
            // Retain the original static initializer, including its evaluation point.
            val slot = call.parentNode.orElse(null) as? VariableDeclarator ?: return false
            val field = slot.parentNode.orElse(null) as? FieldDeclaration ?: return false
            if (call.arguments.isNotEmpty() || slot.initializer.orElse(null) !== call ||
                field.variables.singleOrNull() !== slot || field.parentNode.orElse(null) !== owner ||
                !field.isStatic || !field.isFinal || field.annotations.isNotEmpty()) return false
            return registryResult(unit, owner, owners, slot.type, call.nameAsString, receiver.nameAsString, null)
        }
        val returned = call.parentNode.orElse(null) as? ReturnStmt ?: return false
        val body = returned.parentNode.orElse(null) as? BlockStmt ?: return false
        val method = body.parentNode.orElse(null) as? MethodDeclaration ?: return false
        if (returned.expression.orElse(null) !== call || body.statements.singleOrNull() !== returned ||
            method.parentNode.orElse(null) !== owner) return false

        if (call.arguments.isEmpty()) {
            return directRegistryView(unit, owner, owners, method, call.nameAsString, receiver.nameAsString, null)
        }
        val argument = call.arguments.singleOrNull() as? NameExpr ?: return false
        val parameter = method.parameters.singleOrNull() ?: return false
        val type = parameter.type as? ClassOrInterfaceType ?: return false
        if (parameter.isVarArgs || parameter.nameAsString != argument.nameAsString || type.scope.isPresent) return false
        if (onDemand && (!method.isStatic || method.receiverParameter.isPresent ||
            method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty() ||
            !registryResult(unit, owner, owners, method.type, call.nameAsString, receiver.nameAsString, type))) return false
        if (call.nameAsString == "getHolder") {
            return directRegistryView(unit, owner, owners, method, call.nameAsString, receiver.nameAsString, type)
        }
        val expected = when (call.nameAsString) {
            "getValue", "containsKey" -> {
                if (type.typeArguments.isPresent) return false
                "net.minecraft.resources.ResourceLocation"
            }
            "containsValue", "getKey", "getResourceKey" -> {
                // The registry's V bound changed. Require the stock value type of
                // this handle, not a raw type or a caller-selected type parameter.
                val wildcard = type.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return false
                if (wildcard.extendedType.isPresent || wildcard.superType.isPresent ||
                    wildcard.annotations.isNotEmpty() || type.annotations.isNotEmpty()) return false
                when (receiver.nameAsString) {
                    "ENTITIES" -> "net.minecraft.world.entity.EntityType"
                    "BLOCK_ENTITIES" -> "net.minecraft.world.level.block.entity.BlockEntityType"
                    else -> return false
                }
            }
            else -> return false
        }
        val simple = expected.substringAfterLast('.')
        if (type.nameAsString != simple) return false
        val imported = unit.imports.singleOrNull {
            !it.isAsterisk && it.name.identifier.javaLookupKey() == simple
        } ?: return false
        return !imported.isStatic && imported.nameAsString == expected && !sourceOwnsQualifiedType(owners, expected) &&
            owner.nameAsString.javaLookupKey() != simple &&
            (owner.typeParameters + method.typeParameters).none { it.nameAsString.javaLookupKey() == simple }
    }

    /** Keep the native lookup or live view; never assemble one from another. */
    private fun directRegistryView(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        method: MethodDeclaration, operation: String, handle: String, input: ClassOrInterfaceType?,
    ): Boolean {
        if (input == null && method.parameters.isNotEmpty()) return false
        if (method.receiverParameter.isPresent || method.typeParameters.isNotEmpty()) return false
        return registryResult(unit, owner, owners, method.type, operation, handle, input)
    }

    private fun registryResult(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        resultType: Type, operation: String, handle: String, input: ClassOrInterfaceType?,
    ): Boolean {
        if (owner.typeParameters.isNotEmpty()) return false
        val payload = when (handle) {
            "ENTITIES" -> "net.minecraft.world.entity.EntityType"
            "BLOCK_ENTITIES" -> "net.minecraft.world.level.block.entity.BlockEntityType"
            else -> return false
        }
        if (sourceOwnsQualifiedType(owners, payload) ||
            sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.IForgeRegistry")) return false
        fun stock(type: ClassOrInterfaceType, name: String): Boolean {
            val simple = name.substringAfterLast('.')
            if (type.scope.isPresent || type.annotations.isNotEmpty() || type.nameAsString != simple ||
                owner.nameAsString.javaLookupKey() == simple || sourceOwnsQualifiedType(owners, name)) return false
            val imported = unit.imports.singleOrNull {
                !it.isAsterisk && it.name.identifier.javaLookupKey() == simple
            } ?: return false
            return !imported.isStatic && imported.nameAsString == name
        }
        fun value(type: ClassOrInterfaceType): Boolean {
            val any = type.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return false
            return stock(type, payload) && any.annotations.isEmpty() &&
                any.extendedType.isEmpty && any.superType.isEmpty
        }
        fun wrapsValue(type: ClassOrInterfaceType, wrapper: String): Boolean {
            val wrapped = type.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
            return stock(type, wrapper) && value(wrapped)
        }
        // Registry metadata belongs to IForgeRegistry itself, not to any value.
        // Keep the native nullable default and the emptiness query unchanged.
        if (operation == "isEmpty") {
            val result = resultType as? PrimitiveType ?: return false
            return result.annotations.isEmpty() && result.type == PrimitiveType.Primitive.BOOLEAN
        }
        val result = resultType as? ClassOrInterfaceType ?: return false
        if (operation == "getValue") return input != null && value(result)
        if (operation == "getRegistryName" || operation == "getDefaultKey") {
            return result.typeArguments.isEmpty && stock(result, "net.minecraft.resources.ResourceLocation")
        }
        val item = result.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
        return when (operation) {
            "getCodec" -> stock(result, "com.mojang.serialization.Codec") && value(item)
            "getRegistryKey" -> stock(result, "net.minecraft.resources.ResourceKey") &&
                wrapsValue(item, "net.minecraft.core.Registry")
            // Name, typed key and value use different native lookup paths.
            // Preserve the precise overload and the Optional, including absence.
            "getHolder" -> {
                if (input == null || !stock(result, "java.util.Optional") ||
                    !wrapsValue(item, "net.minecraft.core.Holder")) return false
                (input.typeArguments.isEmpty && stock(input, "net.minecraft.resources.ResourceLocation")) ||
                    wrapsValue(input, "net.minecraft.resources.ResourceKey") || value(input)
            }
            "getKeys" -> stock(result, "java.util.Set") && stock(item, "net.minecraft.resources.ResourceLocation") &&
                item.typeArguments.isEmpty
            "getValues" -> stock(result, "java.util.Collection") && value(item)
            "getEntries" -> {
                if (!stock(result, "java.util.Set") || item.nameAsString != "Entry" ||
                    item.annotations.isNotEmpty() || sourceOwnsQualifiedType(owners, "java.util.Map.Entry")) return false
                val map = item.scope.orElse(null)
                if (map != null) {
                    if (map.typeArguments.isPresent || !stock(map, "java.util.Map")) return false
                } else if (!stock(item, "java.util.Map.Entry")) return false
                val pair = item.typeArguments.orElse(null) ?: return false
                if (pair.size != 2) return false
                val key = pair[0] as? ClassOrInterfaceType ?: return false
                val member = pair[1] as? ClassOrInterfaceType ?: return false
                val keyed = key.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
                stock(key, "net.minecraft.resources.ResourceKey") && value(keyed) && value(member)
            }
            else -> false
        }
    }

    /**
     * The original imported values are also arguments when a simple generic holder
     * returns a new instance of itself. Require a single unbounded, one-to-one
     * constructor: no overload choice, implicit receiver or mixed argument list.
     */
    private fun directHolderArguments(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, call: ObjectCreationExpr, imports: Set<String>,
    ): Boolean {
        val returned = call.parentNode.orElse(null) as? ReturnStmt ?: return false
        if (returned.expression.orElse(null) !== call || call.scope.isPresent || call.anonymousClassBody.isPresent ||
            call.typeArguments.isPresent || call.type.scope.isPresent || !call.type.isUsingDiamondOperator ||
            call.type.nameAsString != owner.nameAsString || owner.isAbstract) return false

        val constructor = owner.constructors.singleOrNull() ?: return false
        val variables = owner.typeParameters
        if (constructor.nameAsString != owner.nameAsString || constructor.receiverParameter.isPresent ||
            variables.size != imports.size || call.arguments.size != imports.size ||
            constructor.parameters.size != imports.size || unit.findAll(TypeParameter::class.java).size != variables.size)
            return false

        val names = mutableSetOf(owner.nameAsString.javaLookupKey())
        val arguments = mutableSetOf<String>()
        for (i in variables.indices) {
            val variable = variables[i]
            val parameter = constructor.parameters[i]
            val type = parameter.type as? ClassOrInterfaceType ?: return false
            val argument = call.arguments[i] as? NameExpr ?: return false
            if (variable.typeBound.isNotEmpty() || !names.add(variable.nameAsString.javaLookupKey()) ||
                parameter.isVarArgs || type.scope.isPresent || type.typeArguments.isPresent ||
                type.nameAsString != variable.nameAsString ||
                argument.nameAsString !in imports || !arguments.add(argument.nameAsString)) return false
        }
        return true
    }

    /** Only name segments, never evaluated receivers, participate in a fully qualified type use. */
    private fun qualifiedName(expression: Expression): String? {
        var part = expression
        val segments = mutableListOf<String>()
        while (part is FieldAccessExpr) {
            if (part.typeArguments.isPresent || segments.size >= 4) return null
            segments.add(part.nameAsString)
            part = part.scope
        }
        if (part !is NameExpr) return null
        segments.add(part.nameAsString)
        return segments.asReversed().joinToString(".")
    }
}

/** JLS 3.8 compares identifiers after discarding ignorable code points, not after
 * case folding or Unicode normalization. Use this for shadow tests only. Never
 * change an input spelling, authorize an owner or locate a source span with it.
 */
internal fun String.javaLookupKey(): String {
    if (all { !Character.isSurrogate(it) && !Character.isIdentifierIgnorable(it) }) return this
    val source = this
    return buildString(length) {
        var offset = 0
        while (offset < source.length) {
            val cp = source.codePointAt(offset)
            if (!Character.isIdentifierIgnorable(cp)) appendCodePoint(cp)
            offset += Character.charCount(cp)
        }
    }
}

/** A source may declare a nested owner from an enclosing type with a package-like name. */
internal fun sourceOwnsQualifiedType(owners: Set<String>, name: String): Boolean {
    var prefix = name
    while (prefix.isNotEmpty()) {
        if (prefix in owners) return true
        prefix = prefix.substringBeforeLast('.', "")
    }
    return false
}

/** A spelled package prefix is not binding evidence if it can be a type or expression name. */
internal fun unambiguousRoot(unit: CompilationUnit, text: String, owners: Set<String>,
                             root: String, qualified: Boolean): Boolean =
    checkedRoot(unit, text, owners, root, qualified, null)

private fun checkedRoot(unit: CompilationUnit, text: String, owners: Set<String>,
                        root: String, qualified: Boolean, star: ImportDeclaration?): Boolean {
    if (Regex("""\\u+[a-fA-F0-9]{4}""").containsMatchIn(text)) return false
    if (unit.imports.any { (it.isAsterisk && it !== star && (qualified || it.isStatic)) ||
            (!it.isAsterisk && it.name.identifier.javaLookupKey() == root && (qualified || it.isStatic)) }) return false
    if (qualified) {
        val namespace = unit.packageDeclaration.orElse(null)?.nameAsString
        val local = if (namespace == null) root else "$namespace.$root"
        if (local in owners || local.javaLookupKey() in owners) return false
    }
    return unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(EnumConstantDeclaration::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(TypePatternExpr::class.java).none { it.nameAsString.javaLookupKey() == root }
}

/** An inherited value/type may shadow a qualified name used in expression position. */
internal fun hasUnprovedInheritedQualifier(site: Node): Boolean {
    var enclosing: Node? = site.parentNode.orElse(null)
    while (enclosing != null) {
        when (enclosing) {
            is ClassOrInterfaceDeclaration ->
                if (enclosing.extendedTypes.isNotEmpty() || enclosing.implementedTypes.isNotEmpty()) return true
            is EnumDeclaration -> if (enclosing.implementedTypes.isNotEmpty()) return true
            is RecordDeclaration -> if (enclosing.implementedTypes.isNotEmpty()) return true
            is ObjectCreationExpr -> if (enclosing.anonymousClassBody.isPresent) return true
            is EnumConstantDeclaration -> if (enclosing.classBody.isNotEmpty()) return true
        }
        enclosing = enclosing.parentNode.orElse(null)
    }
    return false
}
