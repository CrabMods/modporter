package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * The packed-light statics of 1.21.1 net.minecraft.client.renderer.LightTexture, which 26.1.2 removed with the class.
 * FULL_BRIGHT (15728880), FULL_SKY (15728640) and pack(block, sky) = block << 4 | sky << 20 are the same in 26.1.2
 * net.minecraft.util.LightCoordsUtil (1.21.1 LightTexture.java:20-21,186-188; 26.1.2 LightCoordsUtil.java:4-5,8-10).
 * FULL_BLOCK (240) has no 26.1.2 constant and is its literal, which javac inlined anyway. block and sky differ in
 * 26.1.2 for packed values outside 0..15 (1.21.1 NeoForge: (packed & 0xFFFF) >> 4 and packed >> 20 & 65535; 26.1.2:
 * & 15), so their 1.21.1 expressions are written out. World light queries also preserve the 1.21.1 order of
 * brightness reads, the comparison against block emission, and the final packing of raw brightness.
 */
internal class Neo2612LightCoords(private val project: Path, private val types: TypeSolver) {
    private val worldLight by lazy {
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.render.LegacyWorldLight"
    }
    private var worldLightUsed = false

    private fun lightField(expression: Expression): String? {
        val name = when (expression) {
            is FieldAccessExpr -> expression.nameAsString
            is NameExpr -> expression.nameAsString
            else -> return null
        }
        if (name !in FIELDS) return null
        val declaration = runCatching { when (expression) { is FieldAccessExpr -> expression.resolve(); is NameExpr -> expression.resolve(); else -> null } }.getOrNull() ?: return null
        if (!declaration.isField || declaration.name !in FIELDS) return null
        return declaration.name.takeIf { runCatching { declaration.asField().declaringType().qualifiedName }.getOrNull() == LIGHT }
    }

    private fun replacement(name: String): Expression =
        if (name == "FULL_BLOCK") IntegerLiteralExpr("240") else StaticJavaParser.parseExpression("$TARGET.$name")

    fun plan(unit: CompilationUnit, reprints: MutableList<Expression>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val staticImports = unit.imports.filter { it.isStatic && it.nameAsString.startsWith("$LIGHT.") }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val name = lightField(access) ?: continue
            actions += { access.replace(replacement(name)) }
        }
        for (name in unit.findAll(NameExpr::class.java)) {
            val field = lightField(name) ?: continue
            actions += { name.replace(replacement(field)) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getLightColor" && call.arguments.size in 2..3) {
                val resolved = try {
                    Neo2612Resolution.method(call, types)
                } catch (failure: RuntimeException) {
                    if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(LEVEL_RENDERER), types)) continue
                    throw failure
                }
                if (!resolved.isStatic || resolved.declaringType().qualifiedName != LEVEL_RENDERER) continue
                call.scope.ifPresent { qualifier ->
                    val name = qualifier.toString()
                    require(name in setOf("LevelRenderer", LEVEL_RENDERER) &&
                        !JavaParserFactory.getContext(qualifier, types).solveSymbol(name.substringBefore('.')).isSolved) {
                        "Legacy world light query has an evaluated renderer receiver: $call"
                    }
                }
                worldLightUsed = true
                actions += { call.setScope(StaticJavaParser.parseExpression(worldLight)) }
                continue
            }
            if (call.nameAsString !in setOf("pack", "block", "sky")) continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != LIGHT) continue
            when (call.nameAsString) {
                "pack" -> {
                    require(call.arguments.size == 2) { "LightTexture.pack of an unknown shape: $call" }
                    actions += { call.setScope(StaticJavaParser.parseExpression(TARGET)) }
                }
                else -> {
                    require(call.arguments.size == 1) { "LightTexture.${call.nameAsString} of an unknown shape: $call" }
                    val packed = EnclosedExpr(call.getArgument(0).clone())
                    val value = if (call.nameAsString == "block")
                        BinaryExpr(EnclosedExpr(BinaryExpr(packed, IntegerLiteralExpr("0xFFFF"), BinaryExpr.Operator.BINARY_AND)), IntegerLiteralExpr("4"), BinaryExpr.Operator.SIGNED_RIGHT_SHIFT)
                    else BinaryExpr(BinaryExpr(packed, IntegerLiteralExpr("20"), BinaryExpr.Operator.SIGNED_RIGHT_SHIFT), IntegerLiteralExpr("65535"), BinaryExpr.Operator.BINARY_AND)
                    actions += { call.replace(EnclosedExpr(value)) }
                }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getLightColor" }) {
            if (Neo2612Resolution.cannotBeOwnedBy(reference, setOf(LEVEL_RENDERER), types)) continue
            val resolved = reference.resolve()
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != LEVEL_RENDERER) continue
            require(reference.scope is TypeExpr) { "Legacy world light reference needs a type qualifier: $reference" }
            worldLightUsed = true
            actions += { reference.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(worldLight))) }
            reprints += reference
        }
        for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString == "$LEVEL_RENDERER.getLightColor" }) {
            actions += { imported.remove() }
        }
        val stripUnusedImport: () -> Unit = {
            // The class is gone in 26.1.2: its imports go once nothing names it.
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "LightTexture" } &&
                unit.findAll(NameExpr::class.java).none { it.nameAsString == "LightTexture" }) {
                unit.imports.filter { !it.isStatic && it.nameAsString == LIGHT }.toList().forEach { it.remove() }
            }
            staticImports.filter { imported -> imported.nameAsString.substringAfterLast('.') in FIELDS + setOf("pack", "block", "sky") }.forEach { it.remove() }
        }
        val needsUnusedLightImportCleanup = unit.imports.any { !it.isStatic && it.nameAsString == LIGHT } &&
            unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "LightTexture" } &&
            unit.findAll(NameExpr::class.java).none { it.nameAsString == "LightTexture" }
        if (actions.isEmpty() && !needsUnusedLightImportCleanup) return actions
        actions += stripUnusedImport
        return actions
    }

    fun generated(): Map<Path, String> {
        if (!worldLightUsed) return emptyMap()
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyWorldLight.java.template"))
            .bufferedReader().use { it.readText() }
        val output = project.resolve("src/main/java/${worldLight.replace('.', '/')}.java")
        return mapOf(output to template.replace("@PACKAGE@", worldLight.substringBeforeLast('.')))
    }

    private companion object {
        const val LIGHT = "net.minecraft.client.renderer.LightTexture"
        const val TARGET = "net.minecraft.util.LightCoordsUtil"
        const val LEVEL_RENDERER = "net.minecraft.client.renderer.LevelRenderer"
        val FIELDS = setOf("FULL_BRIGHT", "FULL_SKY", "FULL_BLOCK")
    }
}
