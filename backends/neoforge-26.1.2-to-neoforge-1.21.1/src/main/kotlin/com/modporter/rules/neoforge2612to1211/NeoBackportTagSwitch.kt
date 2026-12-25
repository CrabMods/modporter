package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * A 26.1.2 native Tag is closed. When all 13 concrete kinds are covered javac synthesizes
 * a MatchException(null, null) arm. The old Tag interface is open. Preserve the arm, not
 * an arbitrary END/empty value, while letting the switch itself handle null as before.
 * This does not infer any ListTag representation or item conversion.
 */
internal object NeoBackportTagSwitch {
    const val SECTION = "backport-native-tag-switch"
    const val POLICY = "Keep all thirteen unguarded native Tag arms and implicit null handling; " +
        "emit the same unmatched MatchException(null, null) on the open 1.21.1 interface. " +
        "For ordinary, unmodified source owners only; not a conversion of compound/list contents " +
        "or a guarantee about external subtype behavior, runtime weaving or serialized data."
    private const val PKG = "net.minecraft.nbt."
    private val concrete = setOf(
        "EndTag", "ByteTag", "ShortTag", "IntTag", "LongTag", "FloatTag", "DoubleTag",
        "ByteArrayTag", "StringTag", "ListTag", "CompoundTag", "IntArrayTag", "LongArrayTag"
    )
    private val required = concrete + "Tag"
    fun candidate(source: String) = "switch" in source && "case" in source && PKG in source &&
        "\\u" !in source && required.all { PKG + it in source }

    fun edits(root: Path, file: Path, source: String, unit: CompilationUnit, starts: List<Int>,
              sources: () -> Map<Path, CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        if (!candidate(source) || unit.imports.any { it.isAsterisk || it.isStatic }) return emptyList()
        if (unit.findAll(SimpleName::class.java).any { it.asString() == "MatchException" } ||
            unit.findAll(Name::class.java).any { it.identifier == "MatchException" }) return emptyList()
        val imports = unit.imports.groupBy { it.name.identifier }
        if (required.any { imports[it]?.singleOrNull()?.nameAsString != PKG + it }) return emptyList()
        // Declare an explicit java.lang import: even a namesake in the user's package must
        // not capture our fallback. Existing simple-name or wildcard use is not rewritten.
        val outer = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (outer.isInterface || !outer.isFinal || outer.annotations.isNotEmpty() || outer.extendedTypes.isNotEmpty() || outer.implementedTypes.isNotEmpty() ||
            outer.nameAsString in required || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            unit.packageDeclaration.map {
                it.nameAsString == "net.minecraft" || it.nameAsString.startsWith("net.minecraft.")
            }.orElse(false)) return emptyList()

        val nl = if ("\r\n" in source) "\r\n" else if ('\n' in source) "\n" else if ('\r' in source) "\r" else " "
        val out = mutableListOf<NeoBackportItemPredicateOwner.Edit>()
        for (method in outer.methods) {
            val parameter = method.parameters.singleOrNull() ?: continue
            if (!method.isStatic || method.receiverParameter.isPresent || method.annotations.isNotEmpty() ||
                parameter.annotations.isNotEmpty() || parameter.typeAsString != "Tag" || parameter.isVarArgs) continue
            val statement = method.body.orElse(null)?.statements?.singleOrNull() ?: continue
            if (!statement.isReturnStmt) continue
            val expression = statement.asReturnStmt().expression.orElse(null) ?: continue
            if (!expression.isSwitchExpr) continue
            val sw = expression.asSwitchExpr()
            if (!sw.selector.isNameExpr || sw.selector.asNameExpr().nameAsString != parameter.nameAsString ||
                sw.entries.size != concrete.size) continue
            val covered = sw.entries.mapNotNull { entry ->
                if (entry.isDefault || entry.guard.isPresent || entry.type != SwitchEntry.Type.EXPRESSION)
                    return@mapNotNull null
                val label = entry.labels.singleOrNull() as? TypePatternExpr ?: return@mapNotNull null
                if (label.modifiers.isNotEmpty()) return@mapNotNull null
                label.type.asString()
            }.toSet()
            if (covered != concrete) continue
            val close = sw.end.orElseThrow()
            val position = starts[close.line - 1] + close.column - 1
            require(source.getOrNull(position) == '}') { "Native Tag switch extent changed" }
            val indentation = source.substring(starts[close.line - 1], position)
            val arm = "default -> throw new MatchException(null, null);"
            val text = if (indentation.isBlank()) "    " + arm + nl + indentation + "}" else " " + arm + " }"
            out += NeoBackportItemPredicateOwner.Edit(position, "}", text)
        }
        if (out.isEmpty()) return emptyList()
        NeoBackportTagScalar.verifyOwners(root, file, source, outer.nameAsString, sources(),
            required + "MatchException")
        val first = imports.getValue("Tag").single().begin.orElseThrow()
        val at = starts[first.line - 1] + first.column - 1
        require(source.startsWith("import", at)) { "Native Tag import position changed" }
        out += NeoBackportItemPredicateOwner.Edit(at, "import", "import java.lang.MatchException;" + nl + "import")
        return out
    }
}
