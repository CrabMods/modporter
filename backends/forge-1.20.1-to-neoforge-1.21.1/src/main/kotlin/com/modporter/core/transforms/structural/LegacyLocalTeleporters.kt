package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import java.nio.file.Path
import kotlin.io.path.readText

/** A local ITeleporter is usable only when both the implementation and its only use are known. */
internal class LegacyLocalTeleporters(private val pass: StructuralRefactorPass, private val files: List<Path>) {
    private val parser by lazy { JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)) }
    private val implementations = mutableMapOf<String, Boolean>()
    private val interfaces = setOf("net.minecraftforge.common.util.ITeleporter", "net.neoforged.neoforge.common.util.ITeleporter")

    private fun qualified(unit: CompilationUnit, type: String): String {
        if ('.' in type) return type
        return unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == type }?.nameAsString
            ?: unit.packageDeclaration.map { it.nameAsString + "." + type }.orElse(type)
    }

    private fun proven(name: String): Boolean = implementations.getOrPut(name) {
        val path = files.singleOrNull { it.endsWith(name.replace('.', '/') + ".java") } ?: return@getOrPut false
        val text = path.readText()
        val unit = parser.parse(text).result.orElse(null) ?: return@getOrPut false
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return@getOrPut false
        if (owner.fullyQualifiedName.orElse("") != name || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.none { qualified(unit, it.nameWithScope) in interfaces } ||
            owner.getMethodsByName("placeEntity").isNotEmpty()) return@getOrPut false
        val method = owner.getMethodsByName("getPortalInfo").singleOrNull() ?: return@getOrPut false
        if (method.parameters.size != 3 || !method.isPublic || method.isStatic ||
            qualified(unit, method.getParameter(0).typeAsString) != "net.minecraft.world.entity.Entity" ||
            qualified(unit, method.getParameter(1).typeAsString) != "net.minecraft.server.level.ServerLevel" ||
            qualified(unit, method.typeAsString) != "net.minecraft.world.level.portal.PortalInfo") return@getOrPut false
        val fallback = method.getParameter(2).nameAsString
        if (method.findAll(NameExpr::class.java).any { it.nameAsString == fallback }) return@getOrPut false
        val sound = owner.getMethodsByName("playTeleportSound").singleOrNull() ?: return@getOrPut false
        if (sound.body.orElse(null)?.statements?.singleOrNull()?.toString() != "return false;") return@getOrPut false
        val target = parser.parse(pass.migrateLegacyITeleporterDimensionTransitions(text))
        if (!target.isSuccessful) return@getOrPut false
        val converted = target.result.orElseThrow().findAll(MethodDeclaration::class.java)
            .singleOrNull { it.nameAsString == "getPortalInfo" } ?: return@getOrPut false
        val returns = converted.findAll(ReturnStmt::class.java)
        converted.parameters.size == 2 && converted.typeAsString == "DimensionTransition" && returns.isNotEmpty() &&
            returns.all { (it.expression.orElse(null) as? ObjectCreationExpr)?.type?.nameAsString == "DimensionTransition" }
    }

    fun rewrite(text: String): String {
        if ("ITeleporter" !in text || "changeDimension" !in text) return text
        val unit = parser.parse(text).result.orElse(null) ?: return text
        val imported = unit.imports.singleOrNull { it.nameAsString in interfaces } ?: return text
        LexicalPreservingPrinter.setup(unit)
        var changed = false
        for (local in unit.findAll(VariableDeclarator::class.java)) {
            if (local.typeAsString != "ITeleporter") continue
            val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
            if (declaration.variables.size != 1) continue
            val creation = local.initializer.orElse(null) as? ObjectCreationExpr ?: continue
            if (creation.anonymousClassBody.isPresent || !proven(qualified(unit, creation.type.nameWithScope))) continue
            val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: continue
            val block = statement.parentNode.orElse(null) as? BlockStmt ?: continue
            val index = block.statements.indexOfFirst { it === statement }
            val next = block.statements.getOrNull(index + 1) as? ExpressionStmt ?: continue
            val call = next.expression as? MethodCallExpr ?: continue
            if (call.nameAsString != "changeDimension" || call.arguments.size != 2) continue
            val receiver = call.scope.orElse(null) as? NameExpr ?: continue
            val dest = call.getArgument(0) as? NameExpr ?: continue
            val reference = call.getArgument(1) as? NameExpr ?: continue
            val method = block.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (reference.nameAsString != local.nameAsString ||
                method.findAll(NameExpr::class.java).singleOrNull { it.nameAsString == local.nameAsString } !== reference) continue
            val entity = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: continue
            if (qualified(unit, entity.typeAsString) != "net.minecraft.world.entity.Entity") continue
            val destinationTypes = method.parameters.filter { it.nameAsString == dest.nameAsString }.map { it.typeAsString } +
                method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == dest.nameAsString }.map { it.typeAsString }
            if (qualified(unit, destinationTypes.singleOrNull() ?: continue) != "net.minecraft.server.level.ServerLevel") continue
            local.setType(creation.type.clone())
            call.setArguments(com.github.javaparser.ast.NodeList(
                MethodCallExpr(reference.clone(), "getPortalInfo").addArgument(receiver.clone()).addArgument(dest.clone())))
            changed = true
        }
        if (!changed) return text
        if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ITeleporter" } &&
            unit.findAll(NameExpr::class.java).none { it.nameAsString == "ITeleporter" }) imported.remove()
        return LexicalPreservingPrinter.print(unit).also { check(parser.parse(it).isSuccessful) { "Invalid local teleporter migration" } }
    }
}
