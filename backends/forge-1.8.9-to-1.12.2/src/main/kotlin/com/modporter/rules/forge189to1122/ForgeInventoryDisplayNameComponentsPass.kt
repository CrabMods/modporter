package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The original and target native inventory default display-name bodies have the same mapped operations. */
internal class ForgeInventoryDisplayNameComponentsPass : Pass {
    override val name = "Forge native inventory display-name components"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val lineStarts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            return lineStarts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1)
                ?.takeIf { text.startsWith(token, it) }
        }
    }
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { p -> Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                    project.relativize(p).none { it.toString() in ignored } }
                    .sorted().forEach { p ->
                        val text = Files.readString(p)
                        val parsed = parser.parse(text)
                        val unit = parsed.result.orElse(null)
                        if (parsed.isSuccessful && unit != null) sources += Source(p, text, unit)
                        else skipped += "Unparsed Java prevents display-name component use closure: $p"
                    }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        if (sources.any { source ->
                source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in protectedNames } ||
                    source.unit.findAll(TypeParameter::class.java).any { it.nameAsString in protectedNames } ||
                    source.unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == callback } ||
                    source.unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == callback }
            }) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        for (s in sources) {
            val types = match(s) ?: continue
            val edits = mutableListOf<Edit>()
            fun add(range: Range?, before: String, after: String): Boolean {
                range ?: return false
                val offset = s.offset(range, before) ?: return false
                edits += Edit(offset, Change(s.path, range.begin.line,
                    "Relocate the native inventory display-name interface and exact no-style component branches",
                    before, after, Confidence.HIGH, rule))
                return true
            }
            if (!relocations.all { (old, new) ->
                    val fullOld = "$oldPackage.$old"
                    val fullNew = "$targetPackage.$new"
                    val imported = s.unit.imports.single { it.nameAsString == fullOld }
                    add(imported.name.range.orElse(null), fullOld, fullNew)
                } || !types.all { type ->
                    add(type.name.range.orElse(null), type.nameAsString, relocations.getValue(type.nameAsString))
                }) continue
            if (write) {
                try {
                    var result = s.text
                    for ((offset, c) in edits.sortedByDescending { it.offset }) {
                        result = result.replaceRange(offset, offset + c.before.length, c.after)
                    }
                    Files.writeString(s.path, result)
                } catch (failure: Exception) {
                    errors += "Could not update ${s.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun match(s: Source): List<ClassOrInterfaceType>? {
        val unit = s.unit
        if (unit.types.size != 1 || unit.imports.any { it.isAsterisk || it.isStatic }) return null
        val clazz = unit.types.single() as? ClassOrInterfaceDeclaration ?: return null
        if (clazz.isInterface || clazz.extendedTypes.isNotEmpty() || clazz.implementedTypes.size != 1 ||
            !simple(clazz.implementedTypes.single(), "IInventory")) return null
        val imports = unit.imports.groupBy { it.name.identifier }
        if (imports["IInventory"]?.singleOrNull()?.nameAsString != inventory ||
            imports["Object"].orEmpty().any { it.nameAsString != "java.lang.Object" } ||
            relocations.any { (old, new) ->
                imports[old]?.singleOrNull()?.nameAsString != "$oldPackage.$old" || new in imports
            }) return null
        val fn = clazz.getMethodsByName(callback).singleOrNull() ?: return null
        if (unit.findAll(MethodDeclaration::class.java).count { it.nameAsString == callback } != 1 ||
            !fn.isPublic || fn.isStatic || fn.parameters.isNotEmpty() || fn.typeParameters.isNotEmpty() ||
            fn.thrownExceptions.isNotEmpty() || !fn.isAnnotationPresent("Override") || "Override" in imports) return null
        val actualTypes = mutableListOf<ClassOrInterfaceType>()
        fun record(type: ClassOrInterfaceType, name: String): Boolean {
            if (!simple(type, name)) return false
            actualTypes += type
            return true
        }
        val ret = fn.type as? ClassOrInterfaceType ?: return null
        if (!record(ret, "IChatComponent")) return null
        val statement = fn.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        var body = unwrap(statement.expression.orElse(null) ?: return null)
        if (body is CastExpr) {
            val castType = body.type as? ClassOrInterfaceType ?: return null
            if (!record(castType, "IChatComponent")) return null
            body = unwrap(body.expression)
        }
        val expression = body as? ConditionalExpr ?: return null
        if (!exactThisCall(expression.condition, "hasCustomName")) return null
        val yes = unwrap(expression.thenExpr) as? ObjectCreationExpr ?: return null
        val no = unwrap(expression.elseExpr) as? ObjectCreationExpr ?: return null
        if (!recordCtor(yes, "ChatComponentText", 1, ::record) ||
            !recordCtor(no, "ChatComponentTranslation", 2, ::record)) return null
        val arg = unwrap(no.arguments[1]) as? ArrayCreationExpr ?: return null
        val obj = arg.elementType as? ClassOrInterfaceType ?: return null
        val dimension = arg.levels.singleOrNull()?.dimension?.orElse(null) as? IntegerLiteralExpr ?: return null
        if (!simple(obj, "Object") || dimension.value != "0" ||
            arg.initializer.isPresent || arg.levels.single().annotations.isNotEmpty()) return null
        val closed = unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString in relocations || it.nameAsString in relocations.values
        }
        if (closed.size != actualTypes.size || closed.any { t -> actualTypes.none { it === t } }) return null
        if (unit.findAll(NameExpr::class.java).any { it.nameAsString in relocations || it.nameAsString in relocations.values })
            return null
        return actualTypes
    }

    private fun recordCtor(c: ObjectCreationExpr, name: String, parameters: Int,
        record: (ClassOrInterfaceType, String) -> Boolean): Boolean =
        !c.scope.isPresent && !c.typeArguments.isPresent && !c.anonymousClassBody.isPresent &&
            c.arguments.size == parameters && exactThisCall(c.arguments[0], "getName") && record(c.type, name)

    private fun exactThisCall(expr: Expression, name: String): Boolean {
        val call = unwrap(expr) as? MethodCallExpr ?: return false
        val receiver = call.scope.orElse(null) as? ThisExpr ?: return false
        return !receiver.typeName.isPresent && !call.typeArguments.isPresent &&
            call.nameAsString == name && call.arguments.isEmpty()
    }

    private fun unwrap(expr: Expression): Expression =
        if (expr is EnclosedExpr) unwrap(expr.inner) else expr

    private fun simple(type: ClassOrInterfaceType, name: String): Boolean =
        !type.scope.isPresent && !type.typeArguments.isPresent && type.annotations.isEmpty() && type.nameAsString == name

    private companion object {
        const val oldPackage = "net.minecraft.util"
        const val targetPackage = "net.minecraft.util.text"
        const val inventory = "net.minecraft.inventory.IInventory"
        const val callback = "getDisplayName"
        const val rule = "forge189-native-inventory-display-name-components"
        val relocations = mapOf("IChatComponent" to "ITextComponent", "ChatComponentText" to "TextComponentString",
            "ChatComponentTranslation" to "TextComponentTranslation")
        val protectedNames = relocations.keys + relocations.values + setOf("Override", "IInventory", "Object")
        val ignored = setOf(".git", ".gradle", "build")
    }
}
