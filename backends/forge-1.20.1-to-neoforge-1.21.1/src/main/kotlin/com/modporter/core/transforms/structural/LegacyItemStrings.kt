// SPDX-License-Identifier: Apache-2.0
package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import com.modporter.mapping.TargetMembers
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.*

/** The default Item string changed from path to full ID. Convert only source-bound, default-only string contexts. */
internal object LegacyItemStrings {
    const val RULE_ID = "struct-legacy-item-strings"
    private const val ITEM = "net.minecraft.world.item.Item"
    private const val ITEM_LIKE = "net.minecraft.world.level.ItemLike"
    private const val BLOCK = "net.minecraft.world.level.block.Block"
    private const val SIMPLE = "LegacyItemStrings"
    private const val STRING = "java.lang.String"
    private data class Site(val node: Expression, val value: Expression, val mode: String, val union: Boolean)
    private data class Source(val path: Path, val text: String, val unit: CompilationUnit, val sites: List<Site>)
    private fun parser() = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, compatPackageSupplier: () -> String, dryRun: Boolean): List<Change> {
        val root = projectDir.resolve("src/main/java")
        if (!root.isDirectory()) return emptyList()
        val files = JavaSourceText.walkJavaSourceRoots(root).use { paths -> paths.filter { it.extension == "java" &&
            !it.toString().replace('\\', '/').contains("/com/modporter/generated/") }.sorted().toList() }
        val beforeFacts = pass.projectValueFacts; val beforeDeclarations = pass.projectSourceDeclarations
        try {
            pass.projectValueFacts = ProjectValueFacts.collect(pass, files)
            pass.projectSourceDeclarations = ProjectSourceDeclarations.collect(files)
            val sources = files.mapNotNull { path ->
                val text = path.readText()
                if (!text.contains("toString") && !text.contains('+') && !text.contains("valueOf") && !text.contains(SIMPLE)) return@mapNotNull null
                val result = parser().parse(text)
                require(result.isSuccessful) { "Cannot parse possible old Item string context: $path" }
                val unit = result.result.orElseThrow()
                Source(path, text, unit, sites(pass, text, unit))
            }
            val used = sources.any { it.sites.isNotEmpty() }
            val replay = sources.any { it.text.contains("com.modporter.generated.") && it.text.contains(".$SIMPLE.") }
            if (!used && !replay) return emptyList()
            val pkg = compatPackageSupplier(); val helper = "$pkg.$SIMPLE"
            val output = root.resolve(pkg.replace('.', '/')).resolve("$SIMPLE.java")
            val template = helperSource(pkg)
            require(!output.exists() || output.readText() == template) { "Old Item string support collides with an edited input: $output" }
            requireContract()
            if (!used) return emptyList()
            validateDefaultOnly(pass, sources)
            val planned = sources.filter { it.sites.isNotEmpty() }.associate { source ->
                require(source.unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == "com" } &&
                    source.unit.findAll(Parameter::class.java).none { it.nameAsString == "com" }) { "Old Item string helper package is shadowed by com: ${source.path}" }
                val comments = comments(source.unit)
                LexicalPreservingPrinter.setup(source.unit)
                for (site in source.sites.sortedByDescending { depth(it.node) }) {
                    val call = MethodCallExpr(parser().parseExpression<Expression>(helper).result.orElseThrow(), site.mode).addArgument(site.value.clone())
                    check(site.node.replace(call)) { "Old Item string expression lost its source parent" }
                }
                var printed = LexicalPreservingPrinter.print(source.unit)
                if (!equivalent(source.unit, printed, comments)) printed = source.unit.toString()
                check(equivalent(source.unit, printed, comments)) { "Old Item string output differs from its planned AST/comments: ${source.path}" }
                source.path to printed
            }
            check(parser().parse(template).isSuccessful) { "Old Item string support template is invalid" }
            val changes = planned.map { (file, _) -> Change(file, 1, "Retain the default 1.20.1 Item registry-path string and null conversion semantics",
                "Item.toString / string conversion", "$helper.string / concat", Confidence.HIGH, RULE_ID) }.toMutableList()
            if (!output.exists()) changes += Change(output, 1, "Generate default-only Item string support with runtime override refusal", "", helper, Confidence.HIGH, RULE_ID)
            if (!dryRun) {
                planned.forEach { (file, text) -> file.writeText(text) }
                if (!output.exists()) { output.parent.createDirectories(); output.writeText(template) }
            }
            return changes
        } finally {
            pass.projectValueFacts = beforeFacts; pass.projectSourceDeclarations = beforeDeclarations
        }
    }

    /**
     * The build gate may admit this ONE public Object-method declaration query, only in the exact owned helper.
     * No Method escapes or is invoked; changed templates, package impostors and other reflection retain the gate.
     */
    fun reviewedOwnerInspectionOffset(projectDir: Path, file: Path, source: String): Int? {
        if (file.fileName.toString() != "$SIMPLE.java") return null
        val pkg = runCatching { StructuralRefactorPass().detectRequiredGeneratedCompatPackage(projectDir, "old ItemLike string owner inspection") }.getOrNull() ?: return null
        val owned = projectDir.resolve("src/main/java/${pkg.replace('.', '/')}/$SIMPLE.java").toAbsolutePath().normalize()
        if (file.toAbsolutePath().normalize() != owned || source != helperSource(pkg)) return null
        requireContract()
        val unit = parser().parse(source).result.orElse(null) ?: return null
        val lookup = unit.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "getMethod" } ?: return null
        val consumer = lookup.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (lookup.arguments.size != 1 || (lookup.getArgument(0) as? StringLiteralExpr)?.value != "toString" ||
            consumer.nameAsString != "getDeclaringClass" || consumer.arguments.isNotEmpty() || consumer.scope.orElse(null) !== lookup) return null
        return Regex("""\.getMethod\s*\(""").findAll(JavaSourceText.maskCommentsAndLiterals(source)).singleOrNull()?.range?.first
    }

    private fun helperSource(pkg: String) = requireNotNull(javaClass.getResourceAsStream("/compat/$SIMPLE.java.template"))
        .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)

    private fun itemType(pass: StructuralRefactorPass, name: String?) = inherits(pass, name, ITEM)
    private fun blockType(pass: StructuralRefactorPass, name: String?) = inherits(pass, name, BLOCK)
    private fun inherits(pass: StructuralRefactorPass, name: String?, ancestor: String): Boolean {
        if (name == null) return false
        val frontier = ArrayDeque(listOf(name)); val seen = mutableSetOf<String>()
        while (frontier.isNotEmpty()) {
            val current = frontier.removeFirst()
            if (!seen.add(current)) continue
            if (TargetMembers.inheritsFrom(current, ancestor)) return true
            val declaration = pass.projectSourceDeclarations.type(current.replace('$', '.'))
            if (declaration != null) frontier.addAll(pass.projectSourceDeclarations.supertypes(declaration).orEmpty())
            else (pass.projectValueFacts.parents[current] ?: pass.projectValueFacts.parents[current.replace('$', '.')])?.let(frontier::addLast)
        }
        return false
    }

    private fun sites(pass: StructuralRefactorPass, text: String, unit: CompilationUnit): List<Site> {
        val typing = SourceValueTypes(pass, text); val positions = positions(text)
        fun enclosing(node: Node): String? {
            var current = node.parentNode.orElse(null)
            while (current != null) {
                if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent)
                    return typing.typeOf(current.toString(), positions(current))
                if (current is ClassOrInterfaceDeclaration) return current.fullyQualifiedName.orElse(null)
                current = current.parentNode.orElse(null)
            }
            return null
        }
        fun receiverType(value: Expression): String? {
            if (value is ThisExpr && value.typeName.isEmpty || value is SuperExpr && value.typeName.isEmpty) return enclosing(value)
            val qualifier = when (value) { is ThisExpr -> value.typeName.orElse(null); is SuperExpr -> value.typeName.orElse(null); else -> null }
            if (qualifier != null) {
                val named = qualifier.asString()
                val owner = generateSequence(value.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull { it.nameAsString == named || it.fullyQualifiedName.orElse("") == named }
                return owner?.fullyQualifiedName?.orElse(null)
            }
            return typing.typeOf(value.toString(), positions(value))
        }
        fun item(value: Expression): Boolean {
            if (affectedType(pass, receiverType(value))) return true
            return value is FieldAccessExpr && typing.isTypeName(value.scope.toString(), "net.minecraft.world.item.Items") &&
                TargetMembers.fieldDescriptor("net.minecraft.world.item.Items", value.nameAsString) == "Lnet/minecraft/world/item/Item;"
        }
        fun string(value: Expression): Boolean = value is StringLiteralExpr || value is TextBlockLiteralExpr ||
            value is BinaryExpr && value.operator == BinaryExpr.Operator.PLUS && (string(value.left) || string(value.right)) ||
            typing.typeOf(value.toString(), positions(value)) == STRING
        fun staticItem(value: Expression): Boolean {
            if (typing.isTypeName(value.toString(), ITEM) || typing.isTypeName(value.toString(), ITEM_LIKE)) return true
            val imported = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }
            val declared = (pass.projectSourceDeclarations.resolveName(value.toString(), value) as? ProjectSourceDeclarations.TypeRef.Named)?.name
            return (imported + pass.projectValueFacts.types + listOfNotNull(declared) + value.toString()).any { candidate -> affectedType(pass, candidate) && typing.isTypeName(value.toString(), candidate) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "toString" })
            require(!item(reference.scope) && !staticItem(reference.scope)) { "Old Item string method reference needs a capture-preserving transport: $reference" }
        val result = mutableListOf<Site>(); val claimed = java.util.Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
        fun add(node: Expression, value: Expression, mode: String, union: Boolean = likeInterfaceType(pass, receiverType(value))) {
            if (claimed.add(node)) result += Site(node, value, mode, union)
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "toString" && call.arguments.isEmpty()) {
                val scope = call.scope.orElse(null)
                if (scope is SuperExpr && item(scope)) error("Old Item super.toString needs an invokespecial transport: $call")
                if (scope != null && item(scope)) add(call, scope, "string")
                else if (scope == null && affectedType(pass, enclosing(call))) add(call, ThisExpr(), "string", likeInterfaceType(pass, enclosing(call)))
            }
            if (call.nameAsString == "valueOf" && call.arguments.size == 1 && call.scope.map { typing.isTypeName(it.toString(), STRING) }.orElse(false) && item(call.getArgument(0)))
                add(call, call.getArgument(0), "concat")
        }
        for (binary in unit.findAll(BinaryExpr::class.java).filter { it.operator == BinaryExpr.Operator.PLUS && (string(it.left) || string(it.right)) }) {
            for (operand in listOf(binary.left, binary.right)) if (item(operand)) add(operand, operand, "concat")
        }
        return result
    }

    private fun affectedType(pass: StructuralRefactorPass, name: String?): Boolean {
        if (itemType(pass, name)) return true
        return likeInterfaceType(pass, name)
    }
    private fun likeInterfaceType(pass: StructuralRefactorPass, name: String?): Boolean {
        // Only the interface can hide a runtime Item. A statically known Block keeps its original virtual call.
        if (name == null) return false
        val frontier = ArrayDeque(listOf(name)); val seen = mutableSetOf<String>()
        while (frontier.isNotEmpty()) {
            val current = frontier.removeFirst()
            if (!seen.add(current)) continue
            if (current == ITEM_LIKE) return true
            if (TargetMembers.hasClass(current)) continue
            val declaration = pass.projectSourceDeclarations.type(current.replace('$', '.')) as? ClassOrInterfaceDeclaration
            if (declaration?.isInterface == true) frontier.addAll(pass.projectSourceDeclarations.supertypes(declaration).orEmpty())
        }
        return false
    }

    private fun validateDefaultOnly(pass: StructuralRefactorPass, sources: List<Source>) {
        val unionUsed = sources.any { source -> source.sites.any { it.union } }
        val conversionUsed = sources.any { source -> source.sites.any { it.mode == "concat" } }
        for (source in sources) {
            val typing = SourceValueTypes(pass, source.text); val positions = positions(source.text)
            for (type in source.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                require(type.fullyQualifiedName.orElse("") != ITEM && (!unionUsed || type.fullyQualifiedName.orElse("") != BLOCK)) { "Project source shadows a pinned ItemLike default" }
                val declaresString = type.methods.any { it.nameAsString == "toString" && it.parameters.isEmpty() }
                if (itemType(pass, type.fullyQualifiedName.orElse(null))) require(!declaresString) {
                    "Source Item.toString override requires a complete virtual-body transport: ${type.nameAsString}"
                }
                if (unionUsed && blockType(pass, type.fullyQualifiedName.orElse(null))) require(!declaresString) {
                    "Source Block.toString override requires a complete virtual-body transport for ItemLike queries: ${type.nameAsString}"
                }
                if (!type.isInterface && declaresString) require(!opaqueParent(pass, type.fullyQualifiedName.orElse(null))) {
                    "Cannot classify a possible Item.toString override through an opaque linked parent: ${type.nameAsString}"
                }
                val mixin = type.annotations.singleOrNull { it.name.identifier == "Mixin" } ?: continue
                val targets = when (mixin) {
                    is SingleMemberAnnotationExpr -> listOf(mixin.memberValue)
                    is NormalAnnotationExpr -> mixin.pairs.filter { it.nameAsString in setOf("value", "targets") }.map { it.value }
                    else -> emptyList()
                }
                require(targets.isNotEmpty() && targets.all { literal(it, true) }) { "Cannot classify an old Item string Mixin target: ${type.nameAsString}" }
                for (annotation in type.methods.flatMap { it.annotations }.flatMap { it.findAll(NormalAnnotationExpr::class.java) }.filter { it.name.identifier == "At" })
                    require(annotation.pairs.filter { it.nameAsString == "target" }.all { literal(it.value) }) {
                        "Cannot classify a Mixin invocation target while transporting old Item strings"
                    }
                val targetNames = mixin.findAll(ClassExpr::class.java).map { sourceTypeName(pass, source.unit, it.type.toString()) } +
                    mixin.findAll(StringLiteralExpr::class.java).map { it.value.replace('/', '.') }
                val native = targetNames.any { it == null || itemType(pass, it) || unionUsed && blockType(pass, it) || opaqueParent(pass, it) }
                if (native) for (annotation in type.methods.flatMap { it.annotations }.flatMap { it.findAll(AnnotationExpr::class.java) }
                    .filter { it.name.identifier in setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "ModifyExpressionValue", "ModifyReturnValue", "WrapOperation", "WrapWithCondition", "WrapMethod", "Invoker", "Accessor", "Shadow", "At") }) {
                    val selectors = when (annotation) {
                        is SingleMemberAnnotationExpr -> listOf(annotation.memberValue)
                        is NormalAnnotationExpr -> annotation.pairs.filter { it.nameAsString in setOf("value", "method", "target", "prefix", "aliases") }.map { it.value }
                        else -> emptyList()
                    }
                    require(selectors.all { literal(it) }) { "Cannot classify an old Item string Mixin selector: ${type.nameAsString}" }
                }
                if (native) require(type.methods.none { method -> method.nameAsString.substringAfterLast('$') == "toString" ||
                    method.annotations.any { it.name.identifier == "Invoker" } && method.nameAsString in setOf("callToString", "invokeToString") ||
                    method.annotations.any { annotation -> annotation.name.identifier == "Shadow" && (annotation as? NormalAnnotationExpr)?.pairs
                        ?.singleOrNull { it.nameAsString == "prefix" }?.value?.asStringLiteralExpr()?.value
                        ?.let { prefix -> method.nameAsString.startsWith(prefix) && method.nameAsString.removePrefix(prefix) == "toString" } == true } ||
                    method.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }.any { it.value == "toString" || it.value.startsWith("toString(") || it.value.contains(";toString(") } }) {
                    "Source Item string Mixin hook needs a combined transport: ${type.nameAsString}"
                }
            }
            for (creation in source.unit.findAll(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }) {
                val type = typing.typeOf(creation.toString(), positions(creation))
                val kind = when { itemType(pass, type) -> "Item"; unionUsed && blockType(pass, type) -> "Block"; else -> null }
                if (kind != null) require(creation.anonymousClassBody.orElseThrow().filterIsInstance<MethodDeclaration>()
                    .none { it.nameAsString == "toString" && it.parameters.isEmpty() }) { "Anonymous $kind.toString override needs virtual transport: $creation" }
            }
            for (method in source.unit.findAll(MethodDeclaration::class.java)) require(method.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }
                .none { literal ->
                    val value = literal.value.replace('/', '.')
                    val owner = Regex("^L([^;]+);toString\\(").find(value)?.groupValues?.get(1)
                    owner?.let { affectedType(pass, it) || unionUsed && (it == "java.lang.Object" || blockType(pass, it)) } == true ||
                        conversionUsed && value.startsWith("Ljava.lang.String;valueOf(Ljava.lang.Object;)")
                }) { "Source hook at an Item string invocation needs combined transport" }
        }
    }

    private fun sourceTypeName(pass: StructuralRefactorPass, unit: CompilationUnit, name: String): String? {
        // Class literals occupy a type context; a same-named value must not hide their imported type.
        unit.findAll(ClassOrInterfaceDeclaration::class.java).singleOrNull { it.nameAsString == name }
            ?.fullyQualifiedName?.orElse(null)?.let { return it }
        val first = name.substringBefore('.')
        unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == first }
            ?.nameAsString?.let { return it + name.removePrefix(first) }
        if ('.' in name) return name
        val local = unit.packageDeclaration.map { it.nameAsString + "." + name }.orElse(name)
        return local.takeIf { it in pass.projectValueFacts.types }
    }
    private fun opaqueParent(pass: StructuralRefactorPass, name: String?): Boolean {
        var current = name; val seen = mutableSetOf<String>()
        while (current != null && seen.add(current)) {
            if (current.startsWith("java.") || current.startsWith("javax.") || TargetMembers.hasClass(current)) return false
            if (current !in pass.projectValueFacts.types) return true
            current = pass.projectValueFacts.parents[current]
        }
        return current != null
    }

    private fun literal(value: Expression, classes: Boolean = false): Boolean = value is StringLiteralExpr || classes && value is ClassExpr ||
        value is ArrayInitializerExpr && value.values.all { literal(it, classes) }

    private fun requireContract() {
        val data = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/mappings/forge2neo/item-strings-1.20.1-1.21.1.json")).bufferedReader().use { it.readText() }).jsonObject
        require(data.getValue("from").jsonPrimitive.content == "forge@1.20.1" && data.getValue("to").jsonPrimitive.content == "neoforge@1.21.1" &&
            data.getValue("runtimeDeclaringOwner").jsonPrimitive.content == ITEM &&
            TargetMembers.hasClass(ITEM_LIKE) &&
            TargetMembers.inheritedMethod(BLOCK, "toString", "()Ljava/lang/String;")?.access == "public" &&
            TargetMembers.inheritedMethod(ITEM, "toString", "()Ljava/lang/String;")?.access == "public" &&
            TargetMembers.inheritedMethod("net.minecraft.resources.ResourceLocation", "getPath", "()Ljava/lang/String;")?.access == "public") {
            "The pinned Item string migration contract is unavailable"
        }
    }
    private fun depth(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.count()
    private fun positions(text: String): (Node) -> Int {
        val lines = buildList { add(0); text.forEachIndexed { i, c -> if (c == '\n') add(i + 1) } }
        return { node -> node.range.map { lines[it.begin.line - 1] + it.begin.column - 1 }.orElse(0) }
    }
    private fun comments(unit: CompilationUnit) = unit.allContainedComments.distinctBy { "${it.range.orElse(null)}|${it.javaClass.simpleName}|${it.content}" }
        .groupingBy { "${it.javaClass.simpleName}:${it.content}" }.eachCount()
    private fun syntax(unit: CompilationUnit): String = unit.clone().also { clone -> clone.walk { node ->
        node.removeComment(); node.orphanComments.toList().forEach { node.removeOrphanComment(it) }
    } }.toString()
    private fun equivalent(unit: CompilationUnit, printed: String, expectedComments: Map<String, Int>): Boolean {
        val result = parser().parse(printed)
        return result.isSuccessful && result.result.orElse(null)?.let { syntax(it) == syntax(unit) && comments(it) == expectedComments } == true
    }
}
