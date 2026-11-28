package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import kotlin.io.path.*

/** Keep tag values and copy dependencies while dropping only inert obsolete validation parameters. */
class Neo2612TagProviderContracts {
    private var itemTags = false
    private val optionalEntries = mapOf("addOptional" to "optionalElement", "addOptionalTag" to "optionalTag")
    private val legacyGlassTags = linkedSetOf<String>()
    private val commonGlassTags = mapOf("forge:glass" to "c:glass_blocks", "forge:glass_panes" to "c:glass_panes")

    /** Bind the literal IDs in ItemTags.create(ResourceLocation.parse(...)), leaving the Java tag identity intact. */
    private fun collectLegacyGlassTags(unit: CompilationUnit) {
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "create" && it.arguments.size == 1 }) {
            val location = call.getArgument(0) as? MethodCallExpr ?: continue
            if (location.nameAsString != "parse" || location.arguments.size != 1) continue
            val id = (location.getArgument(0) as? StringLiteralExpr)?.asString()?.takeIf { it in commonGlassTags } ?: continue
            val locationOwner = runCatching { location.resolve().declaringType().qualifiedName }.getOrNull()
            if (locationOwner != "net.minecraft.resources.ResourceLocation") continue
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            if (owner == "net.minecraft.tags.ItemTags") legacyGlassTags += id
        }
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        collectLegacyGlassTags(unit)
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
        // 1.21.1 TagsProvider.TagAppender#addOptional(ResourceLocation) and #addOptionalTag(ResourceLocation)
        // wrote TagBuilder#addOptionalElement/#addOptionalTag. The 26.1.2 appender keeps those raw entries
        // only through ITagAppenderExtension#add(TagEntry), whose optional factories write the same entry.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in optionalEntries || call.arguments.size != 1 || !call.scope.isPresent) continue
            val resolved = call.resolve()
            if (resolved.declaringType().qualifiedName != "net.minecraft.data.tags.TagsProvider.TagAppender" ||
                resolved.numberOfParams != 1 || resolved.getParam(0).type.describe() != "net.minecraft.resources.ResourceLocation") continue
            val factory = optionalEntries.getValue(call.nameAsString)
            actions += {
                val entry = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                    "net.minecraft.tags.TagEntry.$factory(${call.getArgument(0)})")
                call.setName("add")
                call.setArgument(0, entry)
            }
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
        val files = linkedMapOf<Path, String>()
        // Expanding the native tag graphs gives the exact same membership: Forge 47.2.20 (18 and 17 items,
        // fd09878e0da99957d3e868270685524876b3c67d6cfd1bd7efca0b1883921868), NeoForge 26.1.2.126
        // (6d480a6b83d279b85b8e8069a05528c4f69e9bee6b67e72358efa035ee47cedf). Authored definitions win.
        for (id in legacyGlassTags) {
            val path = "data/forge/tags/item/${id.substringAfter(':')}.json"
            if (listOf("src/main/resources", "src/generated/resources").any { project.resolve(it).resolve(path).exists() }) continue
            files[project.resolve(Neo2612RetainedResources.ROOT).resolve(path)] =
                "{\n  \"replace\": false,\n  \"values\": [\"#${commonGlassTags.getValue(id)}\"]\n}\n"
        }
        if (!itemTags) return files
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen"
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemTagsProvider.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        files[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemTagsProvider.java")] = text
        return files
    }
}
