package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr

/**
 * CubeMap() allocates a GPU buffer in 26.1.2. Cumulus constructs its registered screens on the mod
 * loading worker. Its panorama factory already owns that resource, so retire the unreferenced
 * eager duplicate when the registry's screen and panorama can both be identified.
 */
internal object Neo2612CumulusCubeMap {
    private const val CUBE_MAP = "net.minecraft.client.renderer.CubeMap"
    private const val MENU = "com.aetherteam.cumulus.api.Menu"

    fun plan(unit: CompilationUnit, project: Collection<CompilationUnit>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (screen in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            val owner = screen.fullyQualifiedName.orElse(null) ?: continue
            for (field in screen.fields.filter { it.isFinal && !it.isStatic && it.annotations.isEmpty() }) {
                val variable = field.variables.singleOrNull() ?: continue
                val eager = variable.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                if (!names(unit, variable.typeAsString, CUBE_MAP) || !names(unit, eager.typeAsString, CUBE_MAP)) continue
                if (eager.anonymousClassBody.isPresent || eager.arguments.size != 1) continue
                val fieldName = variable.nameAsString
                if (project.any { source ->
                    source.findAll(NameExpr::class.java).any { it.nameAsString == fieldName } ||
                        source.findAll(FieldAccessExpr::class.java).any { it.nameAsString == fieldName }
                }) continue

                val menus = project.filter { source -> source.imports.any { it.nameAsString == MENU } }
                    .flatMap { source -> source.findAll(ObjectCreationExpr::class.java).filter { menu ->
                        names(source, menu.typeAsString, MENU) && menu.findAncestor(FieldDeclaration::class.java).map { it.isStatic }.orElse(false) &&
                            (menu.arguments.getOrNull(2) as? ObjectCreationExpr)?.let { names(source, it.typeAsString, owner) } == true
                    } }
                if (menus.isEmpty() || menus.any { menu ->
                    val panorama = menu.arguments.getOrNull(3)?.findAll(MethodCallExpr::class.java)?.singleOrNull { it.nameAsString == "panorama" }
                    val factory = panorama?.arguments?.singleOrNull() as? ObjectCreationExpr
                    val registry = menu.findCompilationUnit().orElseThrow()
                    factory == null || !names(registry, factory.typeAsString, CUBE_MAP) ||
                        factory.arguments.singleOrNull()?.toString() != eager.arguments.single().toString()
                }) continue
                actions += { field.remove() }
            }
        }
        return actions
    }

    private fun names(unit: CompilationUnit, syntax: String, qualified: String): Boolean =
        syntax == qualified || syntax == qualified.substringAfterLast('.') &&
            (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified } ||
                unit.packageDeclaration.map { it.nameAsString + "." + syntax == qualified }.orElse(false))
}
