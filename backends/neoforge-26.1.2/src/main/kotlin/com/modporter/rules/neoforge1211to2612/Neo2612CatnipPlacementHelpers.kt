package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import java.nio.file.Path

/** Keep integer placement-helper handles indexed into Catnip's active registry. */
internal class Neo2612CatnipPlacementHelpers(private val project: Path, private val enabled: Boolean) {
    private val pkg by lazy {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Catnip placement helpers require a mod_id or rootProject.name"
        }
        "com.modporter.generated.$owner.v2612.placement"
    }
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val imported = unit.imports.singleOrNull {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.createmod.catnip.placement.PlacementHelpers"
        } ?: return emptyList()
        used = true
        return listOf({ imported.setName("$pkg.PlacementHelpers") })
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val template = requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyPlacementHelpers.java.template"
        )).bufferedReader().use { it.readText() }
        val output = project.resolve("src/main/java/${pkg.replace('.', '/')}/PlacementHelpers.java")
        return mapOf(output to template.replace("@PACKAGE@", pkg))
    }
}
