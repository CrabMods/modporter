package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Xaero's World Map ships XaeroLib inside the game artifact; javac needs the same bytes as a compile input. */
internal object Neo2612XaeroWorldMap {
    const val MODULE = "curse.maven:xaeros-world-map-317780"
    const val TARGET = "$MODULE:9323204"
    const val BUILD_SCRIPT = "gradle/modporter-xaero-compile.gradle"

    private const val SOURCE_SCREEN = "xaero.map.gui.ScreenBase"
    private const val TARGET_SCREEN = "xaero.lib.client.gui.ScreenBase"
    private const val OWNER = "com.simibubi.create.compat.trainmap.XaeroTrainMap"

    fun buildScript(): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/xaero-compile.gradle.template"))
        .bufferedReader().use { it.readText() }.replace("@WORLDMAP@", TARGET)

    fun plan(unit: CompilationUnit, enabled: Boolean): List<() -> Unit> {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != OWNER) return emptyList()
        val imported = unit.imports.single { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE_SCREEN }
        val references = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameWithScope == "ScreenBase" }
        require(references.isNotEmpty() && references.all { it.resolve().asReferenceType().qualifiedName == SOURCE_SCREEN }) {
            "Create's Xaero screen checks no longer bind the legacy ScreenBase"
        }
        return listOf({ imported.setName(TARGET_SCREEN) })
    }
}
