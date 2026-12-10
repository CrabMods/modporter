package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Same native IInventory func_70300_a descriptor; change only its named source declaration. */
internal class ForgeInventoryUsableCallbackPass : Pass {
    override val name = "Forge native inventory usability callback"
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
                        else skipped += "Unparsed Java prevents inventory usability owner resolution: $p"
                    }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        if (sources.any { source ->
                source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in protectedNames } ||
                    source.unit.findAll(TypeParameter::class.java).any { it.nameAsString in protectedNames } ||
                    source.unit.findAll(MethodCallExpr::class.java).any { it.nameAsString in callbacks } ||
                    source.unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in callbacks } ||
                    source.unit.findAll(StringLiteralExpr::class.java).any { it.asString() in callbacks } ||
                    source.unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == targetName }
            }) return PassResult(name, emptyList())
        val edits = mutableListOf<Edit>()
        for (s in sources) {
            val callbacks = s.unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == oldName }
            if (callbacks.isEmpty()) continue
            val fn = callbacks.singleOrNull() ?: return PassResult(name, emptyList())
            if (!isNativeDirectOverride(s, fn)) return PassResult(name, emptyList())
            val range = fn.name.range.orElse(null) ?: return PassResult(name, emptyList())
            val offset = s.offset(range, oldName) ?: return PassResult(name, emptyList())
            edits += Edit(offset, Change(s.path, range.begin.line,
                "Rename the unchanged native IInventory player-usability override",
                oldName, targetName, Confidence.HIGH, rule))
        }
        val changes = mutableListOf<Change>()
        val inputByPath = sources.associateBy { it.path }
        for ((offset, c) in edits) {
            if (write) {
                try {
                    val s = inputByPath.getValue(c.file)
                    Files.writeString(s.path, s.text.replaceRange(offset, offset + c.before.length, c.after))
                } catch (failure: Exception) {
                    errors += "Could not update ${c.file}: ${failure.message}"
                    continue
                }
            }
            changes += c
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun isNativeDirectOverride(s: Source, fn: MethodDeclaration): Boolean {
        val unit = s.unit
        if (unit.types.size != 1 || unit.imports.any { it.isAsterisk || it.isStatic }) return false
        val clazz = unit.types.single() as? ClassOrInterfaceDeclaration ?: return false
        if (clazz.isInterface || clazz.extendedTypes.isNotEmpty() || clazz.implementedTypes.size != 1 ||
            !simple(clazz.implementedTypes.single(), "IInventory") || fn.parentNode.orElse(null) !== clazz)
            return false
        val imports = unit.imports.groupBy { it.name.identifier }
        if (imports["IInventory"]?.singleOrNull()?.nameAsString != inventory ||
            imports["EntityPlayer"]?.singleOrNull()?.nameAsString != player) return false
        val param = fn.parameters.singleOrNull() ?: return false
        val arg = param.type as? ClassOrInterfaceType ?: return false
        val result = fn.type as? PrimitiveType ?: return false
        return result.type == PrimitiveType.Primitive.BOOLEAN && !param.isVarArgs && simple(arg, "EntityPlayer") &&
            fn.isPublic && !fn.isStatic && fn.typeParameters.isEmpty() && fn.thrownExceptions.isEmpty()
    }

    private fun simple(type: ClassOrInterfaceType, name: String): Boolean =
        !type.scope.isPresent && !type.typeArguments.isPresent && type.annotations.isEmpty() && type.nameAsString == name

    private companion object {
        const val inventory = "net.minecraft.inventory.IInventory"
        const val player = "net.minecraft.entity.player.EntityPlayer"
        const val oldName = "isUseableByPlayer"
        const val targetName = "isUsableByPlayer"
        const val rule = "forge189-native-inventory-usability-callback"
        val callbacks = setOf(oldName, targetName)
        val protectedNames = setOf("IInventory", "EntityPlayer")
        val ignored = setOf(".git", ".gradle", "build")
    }
}
