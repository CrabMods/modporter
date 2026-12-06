package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import java.nio.file.Path

/** Keep Create's integer placement-helper handles indexed into Catnip's active registry. */
internal class Neo2612CreatePlacementHelpers(private val project: Path, private val enabled: Boolean) {
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val imported = unit.imports.singleOrNull {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.createmod.catnip.placement.PlacementHelpers"
        } ?: return emptyList()
        used = true
        return listOf({ imported.setName("$PACKAGE.PlacementHelpers") })
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val template = requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/CreatePlacementHelpers.java.template"
        )).bufferedReader().use { it.readText() }
        val output = project.resolve("src/main/java/${PACKAGE.replace('.', '/')}/PlacementHelpers.java")
        return mapOf(output to template.replace("@PACKAGE@", PACKAGE))
    }

    private companion object {
        const val PACKAGE = "com.modporter.generated.create.v2612.placement"
    }
}
