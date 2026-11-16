package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import kotlin.io.path.*

/** Keep tag values and copy dependencies while dropping only inert obsolete validation parameters. */
class Neo2612TagProviderContracts {
    private var itemTags = false
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemTagsProvider" &&
                it.resolve().asReferenceType().qualifiedName == "net.minecraft.data.tags.ItemTagsProvider" }) itemTags = true
        val providers = setOf("net.neoforged.neoforge.common.data.BlockTagsProvider", "net.minecraft.data.tags.FluidTagsProvider",
            "net.minecraft.data.tags.BiomeTagsProvider", "net.minecraft.data.tags.EntityTypeTagsProvider", "net.minecraft.data.tags.TagsProvider",
            "net.minecraft.data.tags.IntrinsicHolderTagsProvider")
        for (call in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis) continue
            val base = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.extendedTypes?.singleOrNull()
            if (base == null || base.resolve().asReferenceType().qualifiedName !in providers) continue
            val resolved = call.resolve()
            if (resolved.declaringType().qualifiedName !in providers) continue
            if (resolved.numberOfParams == 0 || resolved.getParam(resolved.numberOfParams - 1).type.describe() != "net.neoforged.neoforge.common.data.ExistingFileHelper") continue
            val helper = call.arguments.last()
            val parameter = if (helper.isNameExpr) call.findAncestor(ConstructorDeclaration::class.java).orElseThrow()
                .parameters.singleOrNull { it.nameAsString == helper.asNameExpr().nameAsString } else null
            require(helper.isNullLiteralExpr || parameter?.type?.resolve()?.describe() == "net.neoforged.neoforge.common.data.ExistingFileHelper") {
                "Obsolete tag validation helper has evaluation effects needing explicit transport: $call"
            }
            require(call.arguments.size == resolved.numberOfParams)
            actions += { call.arguments.removeLast() }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for (base in type.extendedTypes) {
                if (base.resolve().asReferenceType().qualifiedName != "net.minecraft.data.tags.TagsProvider") continue
                actions += {
                    val target = base.clone().setName("KeyTagProvider").setScope(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.data.tags"))
                    base.replace(StaticJavaParser.parseClassOrInterfaceType(target.toString()))
                }
            }
        }
        return actions
    }
    fun generated(project: Path): Map<Path, String> {
        if (!itemTags) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen"
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemTagsProvider.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemTagsProvider.java") to text)
    }
}
