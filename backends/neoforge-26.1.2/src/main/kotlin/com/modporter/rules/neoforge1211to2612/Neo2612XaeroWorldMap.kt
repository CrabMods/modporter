package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Xaero's World Map ships XaeroLib inside the game artifact; javac needs the same bytes as a compile input. */
internal object Neo2612XaeroWorldMap {
    const val MODULE = "curse.maven:xaeros-world-map-317780"
    const val TARGET = "$MODULE:9323204"
    const val BUILD_SCRIPT = "gradle/modporter-xaero-compile.gradle"

    private const val SOURCE_SCREEN = "xaero.map.gui.ScreenBase"
    private const val TARGET_SCREEN = "xaero.lib.client.gui.ScreenBase"

    fun buildScript(): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/xaero-compile.gradle.template"))
        .bufferedReader().use { it.readText() }.replace("@WORLDMAP@", TARGET)

    fun plan(unit: CompilationUnit, enabled: Boolean): List<() -> Unit> {
        if (!enabled) return emptyList()
        val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE_SCREEN }
        if (imported != null) {
            val references = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameWithScope == "ScreenBase" }
            require(references.isNotEmpty() && references.all { it.resolve().asReferenceType().qualifiedName == SOURCE_SCREEN }) {
                "Xaero screen checks no longer bind the legacy ScreenBase"
            }
            return listOf({ imported.setName(TARGET_SCREEN) })
        }
        val qualified = unit.findAll(ClassOrInterfaceType::class.java).filter { it.asString() == SOURCE_SCREEN }
        if (qualified.isEmpty()) return emptyList()
        require(qualified.all { it.resolve().asReferenceType().qualifiedName == SOURCE_SCREEN }) {
            "Xaero screen checks no longer bind the legacy ScreenBase"
        }
        return listOf({
            qualified.forEach { it.replace(StaticJavaParser.parseClassOrInterfaceType(TARGET_SCREEN)) }
        })
    }
}
