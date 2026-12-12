package com.modporter.rules.legacy

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ReturnStmt

/** Only exact Minecraft constraints change. Other version strings may identify a mod, dependency, or protocol. */
internal object LegacyMinecraftVersionPins {
    private const val parser = "cpw.mods.fml.common.versioning.VersionParser"
    private const val plugin = "cpw.mods.fml.relauncher.IFMLLoadingPlugin"
    private const val artifactVersion = "cpw.mods.fml.common.versioning.DefaultArtifactVersion"

    fun replacement(literal: StringLiteralExpr): String? {
        val target = when (literal.value) {
            "1.7.10" -> "1.8.9"
            "[1.7.10]" -> "[1.8.9]"
            else -> return null
        }
        val parent = literal.parentNode.orElse(null)
        val minecraft = runCatching {
            when (parent) {
                is SingleMemberAnnotationExpr -> parent.resolve().qualifiedName == "$plugin.MCVersion"
                is MemberValuePair -> {
                    val annotation = parent.parentNode.orElse(null) as? AnnotationExpr ?: return null
                    when (annotation.resolve().qualifiedName) {
                        "cpw.mods.fml.common.Mod" -> parent.nameAsString == "acceptedMinecraftVersions"
                        "$plugin.MCVersion" -> parent.nameAsString == "value"
                        else -> false
                    }
                }
                is MethodCallExpr -> isContainerRange(parent) || isRangeArgument(parent, literal)
                else -> false
            }
        }.getOrDefault(false)
        return target.takeIf { minecraft }
    }

    private fun isContainerRange(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "parseRange" || call.arguments.size != 1 || call.parentNode.orElse(null) !is ReturnStmt) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        return method.nameAsString == "acceptableMinecraftVersionRange" && method.parameters.isEmpty() &&
            call.resolve().declaringType().qualifiedName == parser &&
            method.resolve().declaringType().allAncestors.any { it.qualifiedName == "cpw.mods.fml.common.ModContainer" }
    }

    /** Follow an exact range through a helper that compares it to the FML-injected Minecraft version. */
    private fun isRangeArgument(call: MethodCallExpr, literal: StringLiteralExpr): Boolean {
        val declaration = call.resolve()
        if (!declaration.isStatic) return false
        val helper = declaration.toAst(MethodDeclaration::class.java).orElse(null) ?: return false
        val index = call.arguments.indexOfFirst { it === literal }
        val parameter = helper.parameters.getOrNull(index) ?: return false
        val use = helper.findAll(NameExpr::class.java).singleOrNull { it.nameAsString == parameter.nameAsString } ?: return false
        if (!use.resolve().isParameter) return false
        val range = use.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (range.nameAsString != "parseRange" || range.arguments.singleOrNull() !== use ||
            range.resolve().declaringType().qualifiedName != parser) return false
        val check = range.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (check.nameAsString != "containsVersion" || check.scope.orElse(null) !== range) return false
        val version = check.arguments.singleOrNull() as? ObjectCreationExpr ?: return false
        if (version.resolve().declaringType().qualifiedName != artifactVersion) return false
        val name = version.arguments.singleOrNull() as? NameExpr ?: return false
        val local = helper.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name.nameAsString } ?: return false
        val initializer = local.initializer.orElse(null) as? CastExpr ?: return false
        val access = initializer.expression as? ArrayAccessExpr ?: return false
        val injection = access.name as? MethodCallExpr ?: return false
        if (access.index.toString() != "4" || injection.nameAsString != "data" || injection.arguments.isNotEmpty() ||
            injection.resolve().declaringType().qualifiedName != "cpw.mods.fml.relauncher.FMLInjectionData") return false
        return helper.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).none { it.target == name }
    }
}
