package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Retain the old fixed-height list hooks when a project defines both its widget and its entry. */
internal class Neo2612ObjectSelectionLists(private val project: Path, units: Collection<CompilationUnit>) {
    private val declarations = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
    private val typesByName = declarations.mapNotNull { declaration ->
        declaration.fullyQualifiedName.orElse(null)?.let { it to declaration }
    }.toMap()
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gui" }
    private val actions = mutableMapOf<CompilationUnit, MutableList<() -> Unit>>()
    private val retargeted = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())

    init {
        for (list in declarations) {
            val listParent = list.extendedTypes.singleOrNull() ?: continue
            if (listParent.nameAsString != "ObjectSelectionList" || qualified(listParent) != LIST) continue
            val itemType = listParent.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: continue
            val entryName = qualified(itemType) ?: continue
            val entry = typesByName[entryName] ?: continue
            val entryParent = entry.extendedTypes.singleOrNull() ?: continue
            if (entryParent.nameAsString != "Entry" || qualified(entryParent) != "$LIST.Entry") continue
            if (entry.methods.none { it.nameAsString == "render" && it.parameters.size == 10 }) continue
            val unsupported = list.methods.firstOrNull { it.nameAsString in UNSUPPORTED_HOOKS }
                ?: list.findAll(MethodCallExpr::class.java).firstOrNull { it.nameAsString == "setRenderHeader" }
            require(unsupported == null) {
                "Legacy fixed-height object list needs a separate layout contract for $unsupported"
            }
            retarget(listParent, "LegacyObjectSelectionList")
            retarget(entryParent, "LegacyObjectSelectionList.Entry")
        }
    }

    private fun qualified(type: ClassOrInterfaceType): String? =
        runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    private fun retarget(parent: ClassOrInterfaceType, name: String) {
        if (!retargeted.add(parent)) return
        val unit = parent.findCompilationUnit().orElseThrow()
        actions.getOrPut(unit) { mutableListOf() } += {
            val arguments = parent.typeArguments.map { args -> args.joinToString(", ", "<", ">") }.orElse("")
            check(parent.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.$name$arguments"))) {
                "Legacy object list parent was detached: $parent"
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = if (actions.isEmpty()) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyObjectSelectionList.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyObjectSelectionList.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    )

    private companion object {
        const val LIST = "net.minecraft.client.gui.components.ObjectSelectionList"
        val UNSUPPORTED_HOOKS = setOf("renderHeader", "clickedHeader", "renderListItems", "renderItem", "updateScrollingState")
    }
}
